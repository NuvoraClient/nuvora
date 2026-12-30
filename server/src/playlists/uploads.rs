//! A named M3U upload is validated before the destination is known. Keep
//! encrypted frames until the single-use token is claimed under the profile
//! lock. Only changed addresses then need per-item encryption and staging.
use super::*;
use crate::{
    ingest::{self, Batch},
    managed::manifest::Manifest,
};
use sha2::{Digest, Sha256};

fn identity(owner: i32, row: &Value) -> ApiResult<[u8; 32]> {
    Ok(Sha256::digest(format!("{owner}|{}", ingest::address(row)?)).into())
}

async fn frame(app: &Shared, upload: &str, n: i32) -> ApiResult<String> {
    let body = sqlx::query_scalar::<_, String>(
        "SELECT body FROM upload_frames WHERE upload=$1 AND frame=$2",
    )
    .bind(upload)
    .bind(n)
    .fetch_optional(&app.db)
    .await?
    .ok_or(Error(409, "Choose the playlist again"))?;
    app.vault.open(&body)
}

#[allow(clippy::too_many_arguments)]
pub(super) async fn apply(
    app: &Shared,
    db: &mut PgConnection,
    owner: i32,
    id: i32,
    upload: &str,
    frames: i32,
    append: bool,
    hash: &str,
) -> ApiResult<()> {
    let scan = timer(&app.imports.compare);
    let mut manifest = Manifest::new(app, true)?;
    let mut groups = Groups::new();
    let mut count = 0;
    let mut shows = false;
    for n in 0..frames {
        for line in frame(app, upload, n).await?.lines() {
            let row: Value = serde_json::from_str(line).map_err(|_| INTERNAL)?;
            count += 1;
            shows |= row["showRef"].is_string();
            let kind = row["kind"].as_str().ok_or(INTERNAL)?;
            let group = row["group"].as_str().ok_or(INTERNAL)?;
            let pos = row["groupOrder"].as_i64().unwrap_or(10001 + count as i64);
            groups
                .entry((kind.to_owned(), group.to_owned()))
                .and_modify(|p| *p = (*p).min(pos))
                .or_insert(pos);
            manifest
                .record(
                    0,
                    identity(owner, &row)?,
                    &Sha256::digest(line).into(),
                    n as u32,
                )
                .await?;
        }
    }
    if count == 0 {
        return Err(INVALID);
    }
    let (revision,counts,enabled)=sqlx::query_as::<_,(Option<i32>,Option<Vec<i32>>,bool)>("SELECT refresh_revision,refresh_counts,enabled FROM playlists WHERE id=$1 AND owner=$2 AND connection IS NULL")
        .bind(id).bind(owner).fetch_optional(&mut *db).await?.ok_or(INVALID)?;
    let comparable = !append && !shows && revision == Some(1);
    let target = Target {
        generation: None,
        owner,
        id: Some(id),
        revision: None,
        upload: upload.to_owned(),
        catalog: None,
        validator: None,
        comparable,
        counts: counts.unwrap_or_default(),
    };
    let mut changes = manifest.compare(app, &target, [true, false, false]).await?;
    if changes.full[0] {
        changes.full = snapshot::ALL;
    }
    let full = changes.full == snapshot::ALL;
    // A personal title can also be in a different playlist. Only use the
    // insert-only path when no existing owner media could share an address.
    let direct=full&&!append&&!shows&&enabled&&
        !sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM media WHERE owner=$1) OR EXISTS(SELECT FROM lineup_selection WHERE playlist=$2) OR EXISTS(SELECT FROM playlist_shows WHERE playlist=$2)")
            .bind(owner).bind(id).fetch_one(&mut *db).await?&&manifest.unique().await?;
    drop(scan);
    let h = HeaderMap::new();
    let batch = Batch::new(app, &h, owner, Some(upload), 15);
    if direct {
        let (sender, receiver) = tokio::sync::mpsc::channel(1);
        let mut batch = batch.initial(sender);
        let produce = async {
            for n in 0..frames {
                for line in frame(app, upload, n).await?.lines() {
                    batch
                        .push(serde_json::from_str(line).map_err(|_| INTERNAL)?)
                        .await?;
                }
            }
            batch.finish().await
        };
        tokio::try_join!(
            produce,
            ingest::initial_batches(app, db, None, owner, id, true, receiver)
        )?;
        refresh_groups(db, id, &groups, ALL_KINDS).await?;
        analyze_initial(db, count).await?;
        sqlx::query("DELETE FROM playlist_uploads WHERE token=$1")
            .bind(upload)
            .execute(&mut *db)
            .await?;
    } else {
        let mut batch = batch.stage_on(db);
        for n in 0..frames {
            if !full && !changes.frames.contains(&(n as u32)) {
                continue;
            }
            for line in frame(app, upload, n).await?.lines() {
                let row = serde_json::from_str(line).map_err(|_| INTERNAL)?;
                if full || changes.keys[0].contains(&identity(owner, &row)?) {
                    batch.push(row).await?;
                }
            }
        }
        batch.finish().await?;
        if !append {
            if full {
                sqlx::query(
                    "INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=$1",
                )
                .bind(id)
                .execute(&mut *db)
                .await?;
            } else {
                sqlx::query(include_str!("../sql/refresh-changes.sql"))
                    .bind(owner)
                    .bind(id)
                    .bind(changes.names(0))
                    .bind(Vec::<String>::new())
                    .execute(&mut *db)
                    .await?;
            }
        }
        let patch = Patch {
            changes: &changes,
            groups: &groups,
            fresh: false,
        };
        publish(
            db,
            owner,
            id,
            upload,
            append,
            ALL_KINDS,
            (!full).then_some(&patch),
        )
        .await?;
    }
    if append || shows {
        sqlx::query("DELETE FROM refresh_buckets WHERE playlist=$1")
            .bind(id)
            .execute(&mut *db)
            .await?;
        sqlx::query("UPDATE playlists SET refresh_revision=NULL,refresh_counts=NULL WHERE id=$1")
            .bind(id)
            .execute(&mut *db)
            .await?;
    } else {
        manifest.publish(db, id, 1, &changes).await?;
    }
    sqlx::query("UPDATE playlists SET catalog_digest=$2 WHERE id=$1")
        .bind(id)
        .bind((!append).then_some(vec![hash]))
        .execute(db)
        .await?;
    Ok(())
}
