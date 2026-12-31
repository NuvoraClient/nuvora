//! Private video catalogs use the same partition and slot allocator as
//! managed sources. An owner-scoped address may belong to several lists.
use super::*;
use crate::managed::compact;

async fn create(db: &mut PgConnection, list: i32, large: bool) -> ApiResult<(i32, String)> {
    let seq: i32 = sqlx::query_scalar("SELECT nextval('catalog_generation_seq')::int")
        .fetch_one(&mut *db)
        .await?;
    let id = if large { seq } else { -seq };
    sqlx::query("INSERT INTO catalog_generations(id,personal,revision) VALUES($1,$2,1)")
        .bind(id)
        .bind(list)
        .execute(&mut *db)
        .await?;
    let table = if large {
        let name = format!("catalog_part_{id}");
        sqlx::query(&format!(
            "CREATE TABLE {name} (LIKE catalog_entries INCLUDING DEFAULTS, CHECK(generation={id}))"
        ))
        .execute(&mut *db)
        .await?;
        name
    } else {
        "catalog_small".into()
    };
    Ok((id, table))
}

async fn complete(
    app: &Shared,
    db: &mut PgConnection,
    list: i32,
    id: i32,
    count: i32,
    stage: Option<crate::managed::stage::Stage>,
) -> ApiResult<()> {
    let counted = stage.is_some();
    if let Some(prepared) = stage {
        prepared.prepare(app).await?;
        prepared.attach(db).await?;
    } else if id > 0 {
        compact::attach(app, db, id).await?;
    }
    if !counted {
        compact::summarize(db, id, count).await?;
    }
    sqlx::query("UPDATE playlists SET generation=$2 WHERE id=$1")
        .bind(list)
        .bind(id)
        .execute(db)
        .await?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
pub(super) async fn save(
    app: &Shared,
    db: &mut PgConnection,
    owner: i32,
    list: i32,
    upload: &str,
    frames: i32,
    count: usize,
    changes: &Changes,
    old: Option<i32>,
    copy: Option<crate::managed::stage::Copy>,
) -> ApiResult<bool> {
    if old.is_none() && (count<BULK_ROWS || sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM playlist_items WHERE playlist=$1) OR EXISTS(SELECT FROM playlist_shows WHERE playlist=$1)").bind(list).fetch_one(&mut *db).await?) {return Ok(false)}
    if old.is_some() && changes.full[0] {
        return Ok(false);
    }
    let _build = timer(&app.imports.build);
    sqlx::query("SAVEPOINT private_import")
        .execute(&mut *db)
        .await?;
    let mut stage = None;
    let (id, table, slot) = if let Some(copy) = copy {
        let (built, slot) = copy.finish().await?;
        let id = built.id;
        stage = Some(built);
        sqlx::query("INSERT INTO catalog_generations(id,personal,revision) VALUES($1,$2,1)")
            .bind(id)
            .bind(list)
            .execute(&mut *db)
            .await?;
        (id, format!("catalog_part_{id}"), slot)
    } else {
        let (id, table) = if let Some(id) = old {
            sqlx::query("CREATE TEMP TABLE incoming_video (LIKE catalog_entries) ON COMMIT DROP")
                .execute(&mut *db)
                .await?;
            (id, "incoming_video".to_owned())
        } else {
            create(db, list, count >= 100_000).await?
        };
        let mut sink = db
            .copy_in_raw(&format!("COPY {table} FROM STDIN (FORMAT binary)"))
            .await?;
        let mut bytes = compact::HEADER.to_vec();
        let mut slot = 0;
        for n in 0..frames {
            if old.is_some() && !changes.frames.contains(&(n as u32)) {
                continue;
            }
            for line in uploads::frame(app, upload, n).await?.lines() {
                let v = serde_json::from_str(line).map_err(|_| INTERNAL)?;
                if old.is_some() && !changes.keys[0].contains(&private_identity(owner, &v)?) {
                    continue;
                }
                slot += 1;
                compact::encode(
                    app,
                    &compact::Source::Personal(owner),
                    &v,
                    id,
                    slot,
                    &mut bytes,
                    None,
                )?;
                if bytes.len() >= 512 * 1024 {
                    sink.send(&bytes[..]).await?;
                    bytes.clear();
                    app.imports.pace(app).await;
                }
            }
        }
        bytes.extend_from_slice(&(-1i16).to_be_bytes());
        sink.send(&bytes[..]).await?;
        if sink.finish().await? != slot as u64 {
            return Err(INTERNAL);
        }
        (id, table, slot)
    };
    // Only a newly introduced identity can collide with another playlist.
    let check = (old.is_none() || changes.added > 0)
        && sqlx::query_scalar::<_, bool>(
            "SELECT EXISTS(SELECT FROM playlists WHERE owner=$1 AND id<>$2 AND connection IS NULL)",
        )
        .bind(owner)
        .bind(list)
        .fetch_one(&mut *db)
        .await?;
    if check {
        // The new COPY destination has no index yet. INTERSECT bounds this
        // comparison even if PostgreSQL has no statistics for either list.
        let overlap=sqlx::query_scalar::<_,bool>(&format!(
            "SELECT EXISTS(
                SELECT identity FROM {table} WHERE generation=$1
                INTERSECT (
                    SELECT decode(m.fingerprint,'hex')
                    FROM playlists p JOIN playlist_items i ON i.playlist=p.id JOIN media m ON m.id=i.media
                    WHERE p.owner=$2 AND p.id<>$3 AND p.connection IS NULL AND m.fingerprint ~ '^[0-9a-f]{{64}}$'
                    UNION ALL
                    SELECT e.identity FROM playlists p JOIN catalog_entries e ON e.generation=p.generation
                    WHERE p.owner=$2 AND p.id<>$3 AND p.connection IS NULL
                )
            )"))
            .bind(id).bind(owner).bind(list).persistent(false).fetch_one(&mut *db).await?;
        if overlap {
            sqlx::query("ROLLBACK TO SAVEPOINT private_import")
                .execute(&mut *db)
                .await?;
            return Ok(false);
        }
    }
    if old.is_some() {
        let keys = changes.keys[0]
            .iter()
            .map(|k| k.to_vec())
            .collect::<Vec<_>>();
        if !keys.is_empty() {
            // Resolve existing slots before deletion. A metadata-only patch
            // should never walk every favorite or playback reservation.
            let slots = sqlx::query_scalar::<_, i32>(
                "SELECT slot FROM catalog_entries WHERE generation=$1 AND identity=ANY($2)",
            )
            .bind(id)
            .bind(&keys)
            .fetch_all(&mut *db)
            .await?;
            sqlx::query(include_str!("../sql/catalog-edit.sql"))
                .bind(id)
                .bind(keys)
                .persistent(false)
                .execute(&mut *db)
                .await?;
            if !slots.is_empty() {
                compact::pins(db, list, owner, Some(&slots)).await?;
            }
        }
    } else {
        if slot as usize != count {
            return Err(INTERNAL);
        }
        complete(app, db, list, id, slot, stage).await?;
    }
    sqlx::query("SELECT catalog_allocate($1,coalesce((SELECT max(hi) FROM catalog_ranges WHERE playlist=$1),0)+1,high_slot) FROM catalog_generations WHERE id=$2")
        .bind(list).bind(id).execute(&mut *db).await?;
    crate::backups::personal::reconnect(db, owner).await?;
    sqlx::query("RELEASE SAVEPOINT private_import")
        .execute(&mut *db)
        .await?;
    Ok(true)
}

// A local file has no reusable provider URL. Copy its already encrypted
// records and retain the original public ids, including gaps between imports.
pub(crate) async fn convert_personal(app: &Shared, list: i32) -> ApiResult<()> {
    let _writer = app.imports.bulk().await;
    let mut tx = app.db.begin().await?;
    let Some((owner,rev))=sqlx::query_as::<_,(i32,i32)>("SELECT owner,revision FROM playlists WHERE id=$1 AND generation IS NULL AND connection IS NULL AND NOT quick")
        .bind(list).fetch_optional(&mut *tx).await? else{return Ok(())};
    let count: i32 = sqlx::query_scalar(
        "SELECT count(*)::int FROM playlist_items WHERE playlist=$1 AND kind IN ('vod','episode')",
    )
    .bind(list)
    .fetch_one(&mut *tx)
    .await?;
    if count==0||sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM playlist_items WHERE playlist=$1 AND kind NOT IN ('vod','episode')) OR EXISTS(SELECT FROM playlist_shows WHERE playlist=$1) OR EXISTS(
      SELECT FROM playlist_items i JOIN media m ON i.media=m.id WHERE i.playlist=$1 AND i.kind IN ('vod','episode')
      AND (m.fingerprint !~ '^[0-9a-f]{64}$' OR i.archive_days IS NOT NULL OR i.archive_zone IS NOT NULL
      OR EXISTS(SELECT FROM playlist_items j WHERE j.media=i.media AND j.playlist<>$1)
      OR (SELECT count(*) FROM lineup l WHERE l.playlist=$1 AND l.media=i.media)<>1))").bind(list).fetch_one(&mut *tx).await?{return Ok(())}
    let (id, table) = create(&mut tx, list, count >= 100_000).await?;
    sqlx::query("CREATE TEMP TABLE prior_slots ON COMMIT DROP AS SELECT media,row_number() OVER(ORDER BY media)::int slot FROM playlist_items WHERE playlist=$1 AND kind IN ('vod','episode')").bind(list).execute(&mut *tx).await?;
    sqlx::query("ANALYZE prior_slots").execute(&mut *tx).await?;
    let saved=sqlx::query(&format!("INSERT INTO {table} SELECT $1,t.slot,decode(m.fingerprint,'hex'),m.address,NULL,i.title,i.kind,i.category,l.code,i.provider,i.logo,
       decode(i.art_key,'hex'),NULL,NULL,i.series,i.season,i.episode,i.duration,i.connections FROM prior_slots t
       JOIN media m ON m.id=t.media AND m.owner=$3 JOIN playlist_items i ON i.playlist=$2 AND i.media=t.media
       JOIN lineup l ON l.playlist=$2 AND l.media=t.media AND l.kind=i.kind")).bind(id).bind(list).bind(owner).execute(&mut *tx).await?;
    if saved.rows_affected() != count as u64 {
        return Err(STALE);
    }
    sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR NO KEY UPDATE")
        .bind(owner)
        .execute(&mut *tx)
        .await?;
    sqlx::query(
        "SELECT id FROM playlists WHERE id=$1 AND revision=$2 AND generation IS NULL FOR UPDATE",
    )
    .bind(list)
    .bind(rev)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(STALE)?;
    complete(app, &mut tx, list, id, count, None).await?;
    sqlx::query("INSERT INTO catalog_ranges SELECT $1,min(slot),max(slot),media-slot FROM prior_slots GROUP BY media-slot").bind(list).execute(&mut *tx).await?;
    crate::managed::storage::retire(&mut tx, list).await?;
    tx.commit().await?;
    Ok(())
}
