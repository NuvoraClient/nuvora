use super::*;
use crate::security::{Vault, token};
use serde::de::{DeserializeSeed, Deserializer, Error as DeError, MapAccess, SeqAccess, Visitor};
use std::io::{BufReader, Read, Seek, SeekFrom, Write};
use std::sync::atomic::{AtomicUsize, Ordering::Relaxed};

// serde_json can allocate a complete string before calling the visitor.
// Bound bytes consumed by metadata plus the current block, even when an
// authenticated but malformed archive contains one enormous token.
struct Budget<R>(R, Arc<AtomicUsize>);
impl<R: Read> Read for Budget<R> {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        let n = self.0.read(buf)?;
        if self.1.fetch_add(n, Relaxed) + n > INLINE_LIMIT {
            return Err(std::io::ErrorKind::InvalidData.into());
        }
        Ok(n)
    }
}

pub struct Archive {
    pub data: Value,
    pub fingerprint: String,
    pub store: Store,
}
#[derive(Default)]
struct Index {
    blocks: Vec<(u64, usize)>,
    count: usize,
}
pub struct Store {
    file: File,
    vault: Vault,
    fields: HashMap<(usize, String), Index>,
    nodes: usize,
    buffered: Arc<AtomicUsize>,
}
impl Store {
    fn flush(&mut self, i: usize, field: &str, rows: &mut Vec<Value>) -> ApiResult<()> {
        if rows.is_empty() {
            return Ok(());
        }
        let block = self
            .vault
            .seal(&serde_json::to_string(rows).map_err(|_| INVALID)?)?;
        let index = self.fields.entry((i, field.to_owned())).or_default();
        index
            .blocks
            .push((self.file.stream_position()?, block.len()));
        self.file.write_all(block.as_bytes())?;
        index.count += rows.len();
        rows.clear();
        Ok(())
    }
    pub fn count(&self, i: usize, field: &str) -> usize {
        self.fields
            .get(&(i, field.to_owned()))
            .map_or(0, |f| f.count)
    }
    pub fn batches(
        &mut self,
        i: usize,
        field: &str,
    ) -> impl Iterator<Item = ApiResult<Vec<Value>>> + '_ {
        let rows = self.fields.get(&(i, field.to_owned()));
        rows.into_iter()
            .flat_map(|r| r.blocks.iter())
            .map(|&(pos, len)| {
                let mut buffer = vec![0; len];
                self.file.seek(SeekFrom::Start(pos))?;
                self.file.read_exact(&mut buffer)?;
                let raw = self
                    .vault
                    .open(std::str::from_utf8(&buffer).map_err(|_| INTERNAL)?)?;
                serde_json::from_str(&raw).map_err(|_| INVALID)
            })
    }
}

enum At {
    Root,
    Accounts,
    Member(usize),
    Tables(usize),
    Bulk(usize, String),
    Other,
}
struct Seed<'a>(&'a mut Store, At);
impl<'de> DeserializeSeed<'de> for Seed<'_> {
    type Value = Value;
    fn deserialize<D: Deserializer<'de>>(self, d: D) -> Result<Value, D::Error> {
        self.0.nodes += 1;
        if self.0.nodes > 1_000_000 {
            return Err(D::Error::custom("Oversize metadata"));
        }
        d.deserialize_any(self)
    }
}
impl<'de> Visitor<'de> for Seed<'_> {
    type Value = Value;
    fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str("archive")
    }
    fn visit_bool<E>(self, v: bool) -> Result<Value, E> {
        Ok(v.into())
    }
    fn visit_u64<E>(self, v: u64) -> Result<Value, E> {
        Ok(v.into())
    }
    fn visit_i64<E>(self, v: i64) -> Result<Value, E> {
        Ok(v.into())
    }
    fn visit_f64<E>(self, v: f64) -> Result<Value, E> {
        Ok(v.into())
    }
    fn visit_str<E>(self, v: &str) -> Result<Value, E> {
        Ok(v.into())
    }
    fn visit_unit<E>(self) -> Result<Value, E> {
        Ok(Value::Null)
    }
    fn visit_map<M: MapAccess<'de>>(self, mut map: M) -> Result<Value, M::Error> {
        let mut out = serde_json::Map::new();
        while let Some(key) = map.next_key::<String>()? {
            if out.contains_key(&key) {
                return Err(M::Error::custom("Duplicate field"));
            }
            let at = match (&self.1, key.as_str()) {
                (At::Root, "accounts") => At::Accounts,
                (At::Member(i), "tables") => At::Tables(*i),
                (At::Member(i), "records" | "direct" | "retained" | "personal") => {
                    At::Bulk(*i, key.clone())
                }
                (At::Tables(i), _) => At::Bulk(*i, format!("tables/{key}")),
                _ => At::Other,
            };
            out.insert(key, map.next_value_seed(Seed(self.0, at))?);
        }
        Ok(Value::Object(out))
    }
    fn visit_seq<S: SeqAccess<'de>>(self, mut seq: S) -> Result<Value, S::Error> {
        let mut out = vec![];
        let base = self.0.nodes;
        let retained = self.0.buffered.load(Relaxed);
        let mut bytes = 0;
        loop {
            let at = if matches!(self.1, At::Accounts) {
                At::Member(out.len())
            } else {
                At::Other
            };
            let Some(row) = seq.next_element_seed(Seed(self.0, at))? else {
                break;
            };
            if let At::Bulk(i, ref field) = self.1 {
                bytes += row.to_string().len();
                out.push(row);
                if bytes >= 512 * 1024 || out.len() == 512 {
                    self.0
                        .flush(i, field, &mut out)
                        .map_err(|_| S::Error::custom("Stage failed"))?;
                    bytes = 0;
                    self.0.nodes = base;
                    self.0.buffered.store(retained, Relaxed);
                }
            } else {
                out.push(row)
            }
        }
        if let At::Bulk(i, field) = self.1 {
            self.0
                .flush(i, &field, &mut out)
                .map_err(|_| S::Error::custom("Stage failed"))?;
            self.0.nodes = base;
            self.0.buffered.store(retained, Relaxed);
        }
        Ok(Value::Array(out))
    }
}
pub fn parse(reader: impl Read, folder: &Path, fingerprint: String) -> anyhow::Result<Archive> {
    let buffered = Arc::new(AtomicUsize::new(0));
    let mut d = serde_json::Deserializer::from_reader(BufReader::with_capacity(
        65536,
        Budget(reader, buffered.clone()),
    ));
    let mut store = Store {
        file: tempfile::tempfile_in(folder)?,
        vault: Vault::new(&token())?,
        fields: HashMap::new(),
        nodes: 0,
        buffered,
    };
    let mut data = Seed(&mut store, At::Root).deserialize(&mut d)?;
    d.end()?;
    validate::check(&mut data, &mut store)?;
    Ok(Archive {
        data,
        store,
        fingerprint,
    })
}
