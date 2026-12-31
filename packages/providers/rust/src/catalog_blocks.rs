//! A validated span includes the delimiter after its last title. This makes
//! an appended row visible even when the previous last block was full.
//! Lengths are hints only. A mismatch starts the normal scanner at the
//! previous verified boundary, without discarding any bytes.
use super::catalog::{Catalog, LIMIT, bounded, valid};
use anyhow::Result;
use futures_util::{Stream, StreamExt};
use serde_json::Value;
use sha2::{Digest, Sha256};
use tokio_util::bytes::{Buf, Bytes, BytesMut};

const ROWS: usize = 256;
const TARGET: usize = 1024 * 1024;

pub struct Block {
    raw: Bytes,
    pub(crate) digest: String,
    pub(crate) count: usize,
    ends: Vec<usize>,
}

impl Block {
    pub fn bytes(&self) -> &[u8] {
        &self.raw
    }

    // Replay only authenticated frames from this refresh. Recompute all
    // boundaries because a full parse must decode even the skipped titles.
    pub fn replay(raw: &[u8]) -> Result<Self> {
        let mut scan = Scanner::default();
        valid(scan.advance(raw)? == Some(raw.len()))?;
        Ok(scan.block(Bytes::copy_from_slice(raw)))
    }

    pub(crate) fn rows(&self) -> Result<impl Iterator<Item = &[u8]>> {
        valid(self.ends.len() == self.count)?;
        let mut start = 0;
        Ok(self.ends.iter().map(move |&end| {
            let row = &self.raw[start..end];
            start = end + 1;
            row
        }))
    }
}

#[derive(Default)]
struct Scanner {
    position: usize,
    depth: usize,
    quoted: bool,
    escaped: bool,
    ends: Vec<usize>,
}

impl Scanner {
    fn advance(&mut self, data: &[u8]) -> Result<Option<usize>> {
        let mut start = self.ends.last().map_or(0, |n| n + 1);
        for (index, &b) in data[self.position..].iter().enumerate() {
            let i = index + self.position;
            valid(i - start <= LIMIT)?;
            if self.quoted {
                if self.escaped {
                    self.escaped = false;
                } else if b == b'\\' {
                    self.escaped = true;
                } else if b == b'"' {
                    self.quoted = false;
                }
                continue;
            }
            match b {
                b'"' => self.quoted = true,
                b'{' | b'[' => {
                    self.depth += 1;
                    valid(self.depth <= 128)?;
                }
                b'}' | b']' if self.depth > 0 => self.depth -= 1,
                b',' | b']' if self.depth == 0 => {
                    self.ends.push(i);
                    if b == b']' || self.ends.len() == ROWS || i + 1 - self.ends.len() >= TARGET {
                        return Ok(Some(i + 1));
                    }
                    start = i + 1;
                }
                _ => (),
            }
        }
        self.position = data.len();
        Ok(None)
    }
    fn block(self, raw: Bytes) -> Block {
        Block {
            digest: hex::encode(Sha256::digest(&raw)),
            count: self.ends.len(),
            raw,
            ends: self.ends,
        }
    }
}

struct Expected {
    digest: String,
    size: usize,
    count: usize,
}
impl Expected {
    fn matches(&self, buffer: &[u8]) -> bool {
        let Some(slice) = buffer.get(..self.size) else {
            return false;
        };
        matches!(slice.last(), Some(b',' | b']'))
            && hex::encode(Sha256::digest(slice)) == self.digest
    }

    fn read(entry: &Value) -> Option<Self> {
        let digest = entry[0].as_str()?;
        entry[1].as_str()?;
        let size = usize::try_from(entry[2].as_u64()?).ok()?;
        let count = usize::try_from(entry[3].as_u64()?).ok()?;
        if digest.len() != 64
            || !(1..=TARGET + LIMIT + ROWS).contains(&size)
            || !(1..=ROWS).contains(&count)
        {
            return None;
        }
        Some(Self {
            digest: digest.into(),
            size,
            count,
        })
    }
}

pub(crate) fn blocks(
    res: reqwest::Response,
    previous: Option<&Value>,
) -> impl Stream<Item = Result<Block>> + use<> {
    let hints = previous
        .and_then(Value::as_array)
        .map(|list| list.iter().map(Expected::read).collect())
        .unwrap_or_default();
    async_stream::try_stream! {
        let input = tokio_util::io::ReaderStream::with_capacity(crate::feeds::body(res, false)?, 65536);
        let mut parsed = std::pin::pin!(parse(input, hints));
        while let Some(block) = parsed.next().await {
            yield block?;
        }
    }
}

fn whitespace(bytes: &[u8]) -> usize {
    bytes
        .iter()
        .take_while(|b| matches!(b, b' ' | b'\t' | b'\n' | b'\r'))
        .count()
}

fn parse(
    input: impl Stream<Item = std::io::Result<Bytes>>,
    hints: Vec<Option<Expected>>,
) -> impl Stream<Item = Result<Block>> {
    async_stream::try_stream! {
        let (max_bytes, max_rows) = Catalog::Titles.limits();
        let (mut bytes, mut rows) = (0, 0);
        let mut source = std::pin::pin!(input);
        let mut buffer = BytesMut::new();
        let mut scan = Scanner::default();
        let (mut opened, mut closed) = (false, false);
        let mut hints = hints.into_iter();
        let mut hint = hints.next().flatten();
        loop {
            let chunk = source.next().await.transpose()?;
            let eof = chunk.is_none();
            if let Some(chunk) = chunk {
                bytes += chunk.len();
                bounded(bytes, max_bytes)?;
                buffer.extend_from_slice(&chunk);
            }
            while !buffer.is_empty() {
                if !opened || closed {
                    buffer.advance(whitespace(&buffer));
                    if buffer.is_empty() { break }
                    valid(!closed && buffer[0] == b'[')?;
                    buffer.advance(1);
                    opened = true;
                    continue;
                }
                // A shortened final block still needs scanning at EOF.
                if !eof && hint.as_ref().is_some_and(|h| buffer.len() < h.size) {
                    break;
                }
                let block = if let Some(h) = hint.take().filter(|h| h.matches(&buffer)) {
                    Block {
                        raw: buffer.split_to(h.size).freeze(),
                        digest: h.digest,
                        count: h.count,
                        ends: Vec::new(),
                    }
                } else {
                    let Some(size) = scan.advance(&buffer)? else { break };
                    let raw = buffer.split_to(size).freeze();
                    if rows == 0 && raw.last() == Some(&b']') && whitespace(&raw) == size - 1 {
                        closed = true;
                        continue;
                    }
                    std::mem::take(&mut scan).block(raw)
                };
                closed = block.raw.last() == Some(&b']');
                rows += block.count;
                bounded(rows, max_rows)?;
                yield block;
                hint = hints.next().flatten();
            }
            if eof { break }
        }
        valid(closed)?;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use futures_util::{TryStreamExt, stream};

    fn hints(old: &[Block]) -> Vec<Option<Expected>> {
        old.iter()
            .map(|block| {
                Some(Expected {
                    digest: block.digest.clone(),
                    size: block.bytes().len(),
                    count: block.count,
                })
            })
            .collect()
    }
    async fn read(text: &str, width: usize, old: &[Block]) -> Result<Vec<Block>> {
        let chunks = text
            .as_bytes()
            .chunks(width)
            .map(|c| Ok(Bytes::copy_from_slice(c)));
        parse(stream::iter(chunks), hints(old)).try_collect().await
    }
    #[tokio::test]
    async fn split_reads_match_complete_spans_and_replay_nested_strings() -> Result<()> {
        let row = r#"{"title":"nested ] , \" [","parts":[1,{"id":7}]}"#;
        let data = format!(" [ {} ] \r\n", vec![row; 529].join(", "));
        let first = read(&data, 3, &[]).await?;
        assert_eq!(
            first.iter().map(|b| b.count).collect::<Vec<_>>(),
            [256, 256, 17]
        );
        let second = read(&data, 509, &first).await?;
        for (old, matched) in first.iter().zip(second.iter()) {
            assert!(matched.rows().is_err());
            let replay = Block::replay(matched.bytes())?;
            assert_eq!(old.digest, replay.digest);
            for bytes in replay.rows()? {
                let value: Value = serde_json::from_slice(bytes)?;
                assert_eq!(value["parts"][1]["id"], 7);
            }
        }
        Ok(())
    }
    #[tokio::test]
    async fn changed_lengths_resynchronize_and_never_mask_truncation() -> Result<()> {
        let data = format!("[{}]", vec![r#"{"id":123}"#; 512].join(","));
        let first = read(&data, 521, &[]).await?;
        for id in ["1", "456", "123456789"] {
            let changed = read(&data.replacen("123", id, 1), 39, &first).await?;
            assert_eq!(changed[0].rows()?.count(), 256);
            assert!(changed[1].rows().is_err());
        }
        let shorter = read("[1]", 1, &first).await?;
        assert_eq!(shorter[0].rows()?.next(), Some(&b"1"[..]));
        assert!(read("[ ]", 1, &first).await?.is_empty());
        let prefix = &data[..data.len() - 1];
        assert!(read(prefix, 17, &first).await.is_err());
        assert!(read(&format!("{data} ignored"), 5, &first).await.is_err());
        let added = read(&format!("{prefix},2]"), 67, &first).await?;
        assert!(added[0].rows().is_err());
        assert_eq!(added[1].rows()?.count(), 256);
        assert_eq!(added[2].rows()?.count(), 1);
        Ok(())
    }
    #[tokio::test]
    async fn oversized_or_invalid_hints_fall_back_to_scanning() -> Result<()> {
        assert!(Expected::read(&serde_json::json!(["0".repeat(64), "x", u64::MAX, 1])).is_none());
        assert!(Expected::read(&serde_json::json!(["0".repeat(64), "x", 4, 257])).is_none());
        let oversized = format!("[{}]", "x".repeat(LIMIT + 1));
        assert!(read(&oversized, 4096, &[]).await.is_err());
        assert!(read(&"[".repeat(132), 1, &[]).await.is_err());
        Ok(())
    }
}
