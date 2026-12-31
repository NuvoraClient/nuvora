//! A raw block ends at a parsed URL. Replaying a block therefore starts with
//! an empty parser, even when the provider uses EXTGRP or KODIPROP. Never
//! infer membership or a catalog digest from client-provided hashes.
use super::*;
use crate::{ingest, security::token};
use base64::{Engine, engine::general_purpose::STANDARD};
use sha2::{Digest, Sha256};

#[derive(serde::Serialize, Deserialize)]
struct Block {
    lines: usize,
    bytes: usize,
    digest: String,
    rows: usize,
}
#[derive(Default)]
pub(crate) struct Comparison {
    blocks: Vec<Block>,
    lines: usize,
    bytes: usize,
    processed: usize,
    hash: Sha256,
}
impl Comparison {
    pub fn line(&mut self, line: &[u8], newline: bool) {
        self.hash.update(line);
        if newline {
            self.hash.update(b"\n");
        }
        self.lines += 1;
        self.bytes += line.len() + usize::from(newline);
    }
    pub fn close(&mut self, processed: usize) {
        self.blocks.push(Block {
            lines: self.lines,
            bytes: self.bytes,
            digest: hex::encode(self.hash.finalize_reset()),
            rows: processed - self.processed,
        });
        self.lines = 0;
        self.bytes = 0;
        self.processed = processed;
    }
    pub fn seal(
        mut self,
        app: &Shared,
        processed: usize,
        frames: Option<i32>,
    ) -> ApiResult<Option<String>> {
        if self.bytes != 0 {
            self.close(processed);
        }
        if processed < BULK_ROWS
            || self.blocks.len() > 4096
            || frames != Some(self.blocks.len() as i32)
            || self
                .blocks
                .iter()
                .any(|b| b.rows == 0 || b.bytes > 1024 * 1024)
        {
            return Ok(None);
        }
        Ok(Some(app.vault.seal(
            &serde_json::to_string(&self.blocks).map_err(|_| INTERNAL)?,
        )?))
    }
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Request {
    revision: i32,
    changes: Option<Vec<Change>>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Change {
    frame: usize,
    data: String,
}
fn full() -> axum::response::Response {
    Json(json!({"full":true})).into_response()
}

fn parse(input: &[u8], last: bool, block: &Block) -> Option<Vec<u8>> {
    if input.is_empty() || input.len() > 1024 * 1024 || (!last && !input.ends_with(b"\n")) {
        return None;
    }
    let mut parser = nuvora_iptv::Playlist::new(false, false);
    let mut bytes = vec![];
    let mut lines = 0;
    let mut rows = 0;
    let mut boundary = false;
    for raw in input.split_inclusive(|b| *b == b'\n') {
        lines += 1;
        let line = raw.strip_suffix(b"\n").unwrap_or(raw);
        if line.len() > 65536 {
            return None;
        }
        let parsed = parser.line(line).ok()?;
        boundary = parsed.is_some();
        if let Some(row) = parsed {
            if !ingest::included(&row, 15).ok()? {
                return None;
            }
            serde_json::to_writer(&mut bytes, &row).ok()?;
            bytes.push(b'\n');
            rows += 1;
        }
    }
    if (!last && !boundary)
        || parser.finish().ok()? != 0
        || rows != block.rows
        || lines != block.lines
    {
        return None;
    }
    Some(bytes)
}

pub(super) async fn compare(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(input): Body<Request>,
) -> ApiResult {
    let owner = owner(&app, &h).await?;
    let row=sqlx::query_as::<_,(Option<String>,Option<String>,Option<i32>,i32)>(
        "SELECT comparison,feed_validator,generation,parts FROM playlists WHERE owner=$1 AND id=$2 AND revision=$3 AND connection IS NULL AND NOT quick")
        .bind(owner).bind(id).bind(input.revision).fetch_optional(&app.db).await?;
    let Some((Some(sealed), Some(validator), Some(generation), 15)) = row else {
        return Ok(full());
    };
    let Some(mut blocks) = app
        .vault
        .open(&sealed)
        .ok()
        .and_then(|s| serde_json::from_str::<Vec<Block>>(&s).ok())
    else {
        return Ok(full());
    };
    let Some(changes) = input.changes else {
        return Ok(Json(json!({"blocks":blocks})).into_response());
    };
    if changes.len() > 8 {
        return Ok(full());
    }
    let Some(stamps) = app
        .vault
        .open(&validator)
        .ok()
        .and_then(|s| serde_json::from_str::<Vec<(String, String)>>(&s).ok())
    else {
        return Ok(full());
    };
    if stamps.len() != blocks.len() {
        return Ok(full());
    }
    let mut digests: Vec<_> = stamps.into_iter().map(|s| s.0).collect();
    let mut seen = HashSet::new();
    let mut staged = vec![];
    let mut saved = 0;
    for change in changes {
        let n = change.frame;
        if n >= blocks.len() || !seen.insert(n) {
            return Err(INVALID);
        }
        let raw = STANDARD.decode(change.data).map_err(|_| INVALID)?;
        let Some(bytes) = parse(&raw, n + 1 == blocks.len(), &blocks[n]) else {
            return Ok(full());
        };
        blocks[n].digest = hex::encode(Sha256::digest(&raw));
        blocks[n].bytes = raw.len();
        let digest = Sha256::digest(&bytes);
        digests[n] = hex::encode(digest);
        staged.push((n as i32, app.vault.seal_bytes(bytes)?, digest));
    }
    let mut total = 0;
    let mut processed = 0;
    for (n, block) in blocks.iter().enumerate() {
        total += block.bytes;
        processed += block.rows;
        if !seen.contains(&n) {
            saved += block.bytes;
        }
    }
    if total > 512 * 1024 * 1024 {
        return Err(Error(413, "Playlist exceeds 512 MiB"));
    }
    let upload = token();
    // Reuse the existing authenticated frame reader and sparse manifest path.
    // Only the server knows this token. Expiry covers a disconnected client.
    sqlx::query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)")
        .bind(owner)
        .bind(&upload)
        .execute(&app.db)
        .await?;
    let result = async {
        for (n, body, digest) in staged {
            sqlx::query("INSERT INTO upload_frames VALUES($1,$2,$3,$4)")
                .bind(&upload)
                .bind(n)
                .bind(body)
                .bind(digest.as_slice())
                .execute(&app.db)
                .await?;
        }
        let _bulk = app.imports.bulk().await;
        let Some((mut manifest, patch, stamps)) =
            uploads::patch_frames(&app, owner, id, &upload, &digests, &validator).await?
        else {
            return Ok(full());
        };
        let mut tx = editing(&app, &h, owner, id, input.revision, true).await?;
        sqlx::query("SELECT id FROM playlists WHERE id=$1 AND generation=$2 AND comparison=$3 AND feed_validator=$4 AND parts=15 FOR UPDATE")
            .bind(id)
            .bind(generation)
            .bind(&sealed)
            .bind(&validator)
            .fetch_optional(&mut *tx)
            .await?
            .ok_or(STALE)?;
        if !patch.frames.is_empty() {
            let applied = personal::save(
                &app, &mut tx, owner, id, &upload, blocks.len() as i32, processed, &patch, Some(generation), None,
            ).await?;
            if !applied {
                return Ok(full());
            }
            manifest.publish(&mut tx, id, 1, &patch).await?;
            reconcile(&mut tx).await?;
        }
        if !seen.is_empty() {
            // A sparse replacement cannot attest to a complete file SHA.
            let next = app.vault.seal(&serde_json::to_string(&blocks).map_err(|_| INTERNAL)?)?;
            let tag = app.vault.seal(&serde_json::to_string(&stamps).map_err(|_| INTERNAL)?)?;
            sqlx::query("UPDATE playlists SET comparison=$2,feed_validator=$3,catalog_digest=NULL WHERE id=$1")
                .bind(id).bind(next).bind(tag).execute(&mut *tx).await?;
        }
        let handle = sqlx::query_scalar::<_, String>(
            "UPDATE playlists SET revision=revision+1,handle=gen_random_uuid() WHERE id=$1 RETURNING handle::text",
        ).bind(id).fetch_one(&mut *tx).await?;
        tx.commit().await?;
        app.imports.delta_bytes.fetch_add(saved as u64, std::sync::atomic::Ordering::Relaxed);
        Ok(Json(json!({"handle":handle,"processed":processed,"skipped":0})).into_response())
    }.await;
    if sqlx::query("DELETE FROM playlist_uploads WHERE token=$1")
        .bind(&upload)
        .execute(&app.db)
        .await
        .is_err()
    {
        tracing::warn!(event = "upload_cleanup_deferred");
    }
    result
}
