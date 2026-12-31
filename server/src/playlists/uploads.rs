//! A named M3U upload is validated before the destination is known. Keep
//! encrypted frames until the single-use token is claimed under the profile
//! lock. Only changed addresses then need per-item encryption and staging.
use super::*;
use crate::{
    ingest::{self, Batch},
    managed::manifest::Manifest,
};
use sha2::{Digest, Sha256};

pub(crate) fn identity(owner: i32, row: &Value) -> ApiResult<[u8; 32]> {
    Ok(Sha256::digest(format!("{owner}|{}", ingest::address(row)?)).into())
}

pub(super) async fn frame(app: &Shared, upload: &str, n: i32) -> ApiResult<String> {
    let body = sqlx::query_scalar::<_, Vec<u8>>(
        "SELECT body FROM upload_frames WHERE upload=$1 AND frame=$2",
    )
    .bind(upload)
    .bind(n)
    .fetch_optional(&app.db)
    .await?
    .ok_or(Error(409, "Choose the playlist again"))?;
    String::from_utf8(app.vault.open_bytes(body)?).map_err(|_| INTERNAL)
}

// Raw frame equality avoids decrypting and parsing unaffected rows twice.
// Before applying a sparse edit, verify the exact ordered identities and
// group positions. A change of membership always takes the full comparison.
fn shape(hash: &mut Sha256, key: &[u8; 32], row: &Value) {
    hash.update(key);
    for k in [
        "kind",
        "group",
        "categoryId",
        "groupOrder",
        "archiveDays",
        "archiveZone",
        "showRef",
    ] {
        let value = &row[k];
        if let Some(s) = value.as_str() {
            hash.update((s.len() as u64).to_be_bytes());
            hash.update(s.as_bytes());
        } else {
            hash.update(u64::MAX.to_be_bytes());
            if value.is_null() {
                hash.update([0]);
            } else {
                hash.update([1]);
                hash.update(value.to_string().as_bytes());
                hash.update([0]);
            }
        }
    }
}
type Stamps = Vec<(String, String)>;

pub(super) async fn patch_frames(
    app: &Shared,
    owner: i32,
    id: i32,
    upload: &str,
    digests: &[String],
    validator: &str,
) -> ApiResult<Option<(Manifest, Changes, Stamps)>> {
    let Ok(mut stamps) = serde_json::from_str::<Stamps>(&app.vault.open(validator)?) else {
        return Ok(None);
    };
    if stamps.len() != digests.len()
        || stamps
            .iter()
            .zip(digests)
            .filter(|((a, _), b)| a != *b)
            .count()
            > 8
    {
        return Ok(None);
    }
    let mut manifest = Manifest::new(app, true)?;
    for (n, ((digest, expected), next)) in stamps.iter_mut().zip(digests).enumerate() {
        if digest == next {
            continue;
        }
        let mut actual = Sha256::new();
        for line in frame(app, upload, n as i32).await?.lines() {
            let row = serde_json::from_str(line).map_err(|_| INTERNAL)?;
            let key = identity(owner, &row)?;
            shape(&mut actual, &key, &row);
            manifest
                .record(0, key, &Sha256::digest(line).into(), n as u32)
                .await?;
        }
        if hex::encode(actual.finalize()) != *expected {
            return Ok(None);
        }
        digest.clone_from(next);
    }
    Ok(manifest
        .patch(app, id)
        .await?
        .map(|changes| (manifest, changes, stamps)))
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
    let (old,validator)=sqlx::query_as::<_,(Option<i32>,Option<String>)>("SELECT generation,feed_validator FROM playlists WHERE id=$1 AND owner=$2 AND connection IS NULL")
        .bind(id).bind(owner).fetch_optional(&mut *db).await?.ok_or(INVALID)?;
    let digests=sqlx::query_scalar::<_,String>("SELECT coalesce(encode(digest,'hex'),'') FROM upload_frames WHERE upload=$1 ORDER BY frame")
        .bind(upload).fetch_all(&mut *db).await?;
    if digests.len() != frames as usize {
        return Err(Error(409, "Choose the playlist again"));
    }
    let sparse = if old.is_some()
        && !append
        && let Some(tag) = validator
    {
        patch_frames(app, owner, id, upload, &digests, &tag).await?
    } else {
        None
    };
    let mut stamps = Vec::new();
    let mut manifest = Manifest::new(app, true)?;
    let mut groups = Groups::new();
    // Most frames contain 1,024 records. Large private uploads can feed
    // COPY while verifying each encrypted frame and building the manifest.
    use crate::managed::{compact::Source, stage};
    let mut copy = if old.is_none() && !append && frames >= 98 {
        stage::Stage::start(app)
            .await?
            .map(|s| stage::Copy::new(s, app, Source::Personal(owner)))
    } else {
        None
    };
    let mut count = 0;
    let mut shows = false;
    let mut video = true;
    let partial = sparse.is_some();
    let mut changes = if let Some((updated, delta, checked)) = sparse {
        stamps = checked;
        manifest = updated;
        delta
    } else {
        for n in 0..frames {
            let mut ordered = Sha256::new();
            for line in frame(app, upload, n).await?.lines() {
                let row: Value = serde_json::from_str(line).map_err(|_| INTERNAL)?;
                count += 1;
                shows |= row["showRef"].is_string();
                let kind = row["kind"].as_str().ok_or(INTERNAL)?;
                video &= matches!(kind, "vod" | "episode")
                    && row["archiveDays"].is_null()
                    && row["archiveZone"].is_null();
                let group = row["group"].as_str().ok_or(INTERNAL)?;
                let pos = row["groupOrder"].as_i64().unwrap_or(10001 + count as i64);
                groups
                    .entry((kind.to_owned(), group.to_owned()))
                    .and_modify(|p| *p = (*p).min(pos))
                    .or_insert(pos);
                let key = identity(owner, &row)?;
                if !video || shows {
                    copy = None;
                }
                shape(&mut ordered, &key, &row);
                if let Some(c) = copy.as_mut() {
                    c.push(row, Some(key)).await?;
                }
                manifest
                    .record(0, key, &Sha256::digest(line).into(), n as u32)
                    .await?;
            }
            stamps.push((digests[n as usize].clone(), hex::encode(ordered.finalize())));
        }
        if count == 0 {
            return Err(INVALID);
        }
        let (revision,counts)=sqlx::query_as::<_,(Option<i32>,Option<Vec<i32>>)>("SELECT refresh_revision,refresh_counts FROM playlists WHERE id=$1 AND owner=$2 AND connection IS NULL")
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
        manifest.compare(app, &target, [true, false, false]).await?
    };
    let enabled = sqlx::query_scalar::<_, bool>("SELECT enabled FROM playlists WHERE id=$1")
        .bind(id)
        .fetch_one(&mut *db)
        .await?;
    if changes.full[0] {
        changes.full = snapshot::ALL;
    }
    if video && !append && !shows && manifest.unique().await? {
        drop(scan);
        if personal::save(
            app,
            db,
            owner,
            id,
            upload,
            frames,
            count,
            &changes,
            old,
            copy.take(),
        )
        .await?
        {
            if !partial {
                refresh_groups(db, id, &groups, ALL_KINDS).await?;
            }
            manifest.publish(db, id, 1, &changes).await?;
            sqlx::query(
                "UPDATE playlists SET catalog_digest=$2,feed_validator=$3,
                comparison=(SELECT comparison FROM playlist_uploads WHERE token=$4) WHERE id=$1",
            )
            .bind(id)
            .bind(vec![hash])
            .bind(
                app.vault
                    .seal(&serde_json::to_string(&stamps).map_err(|_| INTERNAL)?)?,
            )
            .bind(upload)
            .execute(&mut *db)
            .await?;
            sqlx::query("DELETE FROM playlist_uploads WHERE token=$1")
                .bind(upload)
                .execute(db)
                .await?;
            return Ok(());
        }
    } else {
        drop(scan);
    }
    drop(copy);
    if partial {
        return Err(INTERNAL);
    }
    if old.is_some() {
        crate::managed::storage::flatten(db, &app.vault, None, Some(owner), Some(id)).await?;
        changes.full = snapshot::ALL;
    }
    let full = changes.full == snapshot::ALL;
    // A personal title can also be in a different playlist. Only use the
    // insert-only path when no existing owner media could share an address.
    let direct=full&&!append&&!shows&&enabled&&
        !sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM media WHERE owner=$1) OR EXISTS(SELECT FROM playlists WHERE owner=$1 AND connection IS NULL AND generation IS NOT NULL) OR EXISTS(SELECT FROM lineup_selection WHERE playlist=$2) OR EXISTS(SELECT FROM playlist_shows WHERE playlist=$2)")
            .bind(owner).bind(id).fetch_one(&mut *db).await?&&manifest.unique().await?;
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
        super::overlaps(db, owner, upload).await?;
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
