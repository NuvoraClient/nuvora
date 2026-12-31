//! Replace disposable provider data, retaining only references that have a
//! life outside this feed. The exclusion list and the new generation become
//! visible together. No provider call happens while activity is locked.
use super::*;
use crate::imports::timer;
use sqlx::PgConnection;
use std::sync::atomic::Ordering::Relaxed;

pub(crate) async fn activity(db: &mut PgConnection, owner: i32) -> ApiResult<()> {
    sqlx::query("SELECT pg_advisory_xact_lock_shared(779320,$1)")
        .bind(owner)
        .execute(db)
        .await?;
    Ok(())
}

pub(super) async fn prepare(
    app: &Shared,
    db: &mut PgConnection,
    targets: &[Target],
    high: i32,
) -> ApiResult<()> {
    let _time = timer(&app.imports.rebuild);
    let mut lists = Vec::new();
    let mut owners = Vec::new();
    for t in targets {
        if let (Some(id), None) = (t.id, t.generation) {
            lists.push(id);
            owners.push(t.owner);
        }
    }
    // Expanded Xtream episodes retain their physical memberships. Expiration
    // still checks the new show metadata before accepting the cached episodes.
    sqlx::query("CREATE TEMP TABLE retiring ON COMMIT DROP AS
        SELECT i.playlist,i.media,i.kind FROM playlist_items i WHERE i.playlist=ANY($1) AND i.kind IN ('vod','episode')
        AND NOT EXISTS (SELECT FROM playlist_shows s WHERE s.playlist=i.playlist AND s.series=i.series)")
        .bind(&lists).execute(&mut *db).await?;
    sqlx::query("ANALYZE retiring").execute(&mut *db).await?;
    // A shared physical row cannot be retired. Detach only this membership
    // if its address no longer exists in the provider response.
    sqlx::query(
        "CREATE TEMP TABLE shared_rows ON COMMIT DROP AS SELECT t.playlist,t.media FROM retiring t
        WHERE EXISTS(SELECT FROM playlist_items j WHERE j.media=t.media AND j.playlist<>t.playlist)",
    )
    .execute(&mut *db)
    .await?;
    sqlx::query("ANALYZE shared_rows").execute(&mut *db).await?;
    // Form exact bounded batches before taking the short activity fence.
    sqlx::query(
        "CREATE TEMP TABLE drop_batches ON COMMIT DROP AS
        SELECT playlist,kind,range_agg(int4range(media,media,'[]')) AS ids,count(*)::int AS entries
        FROM (SELECT playlist,media,kind,(row_number() OVER(PARTITION BY playlist ORDER BY media)-1)/4096 AS batch FROM retiring) t
        GROUP BY playlist,batch,kind ORDER BY playlist,batch",
    )
    .execute(&mut *db)
    .await?;
    // Sequence allocation can be expensive with many assignments. New ranges
    // are private to this transaction and disappear if revision checks fail.
    for &list in &lists {
        sqlx::query("SELECT catalog_allocate($1,1,$2)")
            .bind(list)
            .bind(high)
            .execute(&mut *db)
            .await?;
    }
    // Take all fences in profile order, ahead of assignment and connection
    // row locks. Playback acquires the shared fence before connection locks.
    owners.sort_unstable();
    for owner in owners {
        sqlx::query("SELECT pg_advisory_xact_lock(779320,$1)")
            .bind(owner)
            .execute(&mut *db)
            .await?;
    }
    Ok(())
}

pub(super) async fn replace(
    app: &Shared,
    db: &mut PgConnection,
    list: i32,
    owner: i32,
    service: i32,
    generation: i32,
) -> ApiResult<()> {
    let _time = timer(&app.imports.rebuild);
    sqlx::query("DELETE FROM playlist_shows s WHERE s.playlist=$1 AND NOT EXISTS(
        SELECT FROM playlist_items i WHERE i.playlist=$1 AND i.series=s.series AND i.kind='episode')")
        .bind(list).execute(&mut *db).await?;
    // Read the latest state *after* the fence. The only plaintext addresses
    // needed are for this sparse set, never the million untouched rows.
    // Archive merges bump revisions even for untouched provider rows.
    // A reset to zero still has progress_updated and keeps its original ID.
    let keep=sqlx::query_as::<_,(i32,String)>("WITH protected AS MATERIALIZED (
        SELECT id FROM media WHERE owner=$1 AND favorite
        UNION SELECT id FROM media WHERE owner=$1 AND (progress_updated IS NOT NULL OR seconds>0 OR completed)
        UNION SELECT media FROM playbacks WHERE media IS NOT NULL AND expires>now()
        UNION SELECT media FROM shared_rows WHERE playlist=$2)
        SELECT m.id,m.address
        FROM protected a JOIN media m USING(id) WHERE m.owner=$1
         AND a.id <@ (SELECT range_agg(ids) FROM drop_batches WHERE playlist=$2)")
        .bind(owner).bind(list).fetch_all(&mut *db).await?;
    let mut ids = Vec::with_capacity(keep.len());
    let mut keys = Vec::with_capacity(keep.len());
    for (id, sealed) in keep {
        ids.push(id);
        keys.push(crate::security::digest(&format!(
            "0|{service}|{}",
            app.vault.open(&sealed)?
        )));
    }
    app.imports.mapped.fetch_add(ids.len() as u64, Relaxed);
    if !ids.is_empty() {
        sqlx::query("CREATE TEMP TABLE saved ON COMMIT DROP AS
            SELECT k.media,k.key,e.slot FROM unnest($1::int[],$2::text[]) k(media,key)
            LEFT JOIN catalog_entries e ON e.generation=$3 AND e.identity=decode(k.key,'hex') AND e.ref IS NULL")
            .bind(&ids).bind(keys).bind(generation).execute(&mut *db).await?;
        sqlx::query("ANALYZE saved").execute(&mut *db).await?;
        let missing = sqlx::query_scalar::<_, i32>("SELECT media FROM saved WHERE slot IS NULL")
            .fetch_all(&mut *db)
            .await?;
        if !missing.is_empty() {
            sqlx::query(include_str!("../sql/connection-retain.sql"))
                .bind(&missing)
                .execute(&mut *db)
                .await?;
            sqlx::query("INSERT INTO affected SELECT unnest($1::int[]) ON CONFLICT DO NOTHING")
                .bind(&missing)
                .execute(&mut *db)
                .await?;
            for table in ["lineup", "playlist_items"] {
                sqlx::query(&format!(
                    "DELETE FROM {table} WHERE playlist=$1 AND media=ANY($2)"
                ))
                .bind(list)
                .bind(&missing)
                .execute(&mut *db)
                .await?;
            }
        }
        sqlx::query(
            "INSERT INTO catalog_pins SELECT $1,slot,media FROM saved WHERE slot IS NOT NULL",
        )
        .bind(list)
        .execute(&mut *db)
        .await?;
        sqlx::query("UPDATE media m SET fingerprint=s.key FROM saved s WHERE s.slot IS NOT NULL AND m.id=s.media")
            .execute(&mut *db).await?;
        sqlx::query("WITH skip AS (SELECT range_agg(int4range(media,media,'[]')) ids FROM saved)
            UPDATE drop_batches d SET ids=d.ids-s.ids,entries=d.entries-(SELECT count(*) FROM saved WHERE media <@ d.ids)
            FROM skip s WHERE d.playlist=$1 AND d.ids && s.ids").bind(list).execute(&mut *db).await?;
        sqlx::query("DROP TABLE pg_temp.saved")
            .execute(&mut *db)
            .await?;
    }
    sqlx::query("INSERT INTO catalog_retired(playlist,kind,ids,entries) SELECT $1,kind,ids,entries FROM drop_batches WHERE playlist=$1 AND entries>0")
        .bind(list).execute(&mut *db).await?;
    Ok(())
}

// Also used offline before recreating the original profile fingerprints.
pub(super) async fn prune(db: &mut PgConnection, list: Option<i32>) -> Result<u64, sqlx::Error> {
    let row=sqlx::query_as::<_,(i64,i32,Vec<i32>)>("SELECT batch,playlist,ARRAY(
      SELECT generate_series(lower(r),upper(r)-1) FROM unnest(ids) r)
      FROM catalog_retired WHERE ($1::int IS NULL OR playlist=$1) ORDER BY batch LIMIT 1 FOR UPDATE")
        .bind(list).fetch_optional(&mut *db).await?;
    let Some((batch, playlist, ids)) = row else {
        return Ok(0);
    };
    // Most old profiles occupy a contiguous run. Avoid thousands of
    // repeated B-tree probes, but never bridge a pin or an interleaved ID.
    let contiguous = ids
        .first()
        .copied()
        .filter(|_| ids.windows(2).all(|w| w[0].checked_add(1) == Some(w[1])));
    for (table, field, extra) in [
        ("lineup", "media", "playlist=$1"),
        ("playlist_items", "media", "playlist=$1"),
        (
            "media m",
            "m.id",
            "m.owner=(SELECT owner FROM playlists WHERE id=$1) AND NOT EXISTS(SELECT FROM playlist_items WHERE media=m.id)",
        ),
    ] {
        let predicate = if contiguous.is_some() {
            "BETWEEN $2 AND $3"
        } else {
            "=ANY($2)"
        };
        let sql = format!("DELETE FROM {table} WHERE {extra} AND {field} {predicate}");
        let query = sqlx::query(&sql).bind(playlist).persistent(false);
        let query = if let Some(first) = contiguous {
            query.bind(first).bind(ids.last().unwrap())
        } else {
            query.bind(&ids)
        };
        query.execute(&mut *db).await?;
    }
    sqlx::query("DELETE FROM catalog_retired WHERE batch=$1")
        .bind(batch)
        .execute(db)
        .await?;
    Ok(ids.len() as u64)
}

async fn step(app: &Shared) -> ApiResult<u64> {
    let mut tx = app.db.begin().await?;
    sqlx::query("SET LOCAL lock_timeout='50ms'")
        .execute(&mut *tx)
        .await?;
    let _time = timer(&app.imports.cleanup);
    let count = prune(&mut tx, None).await?;
    tx.commit().await?;
    Ok(count)
}

pub(crate) async fn reclaim(app: Shared) {
    loop {
        let wait = if !app.imports.spare(&app) {
            app.imports.pace(&app).await;
            250
        } else {
            match step(&app).await {
                Ok(0) => 5000,
                Ok(count) => {
                    app.imports.cleaned.fetch_add(count, Relaxed);
                    if count == 4096 && app.imports.spare(&app) {
                        5
                    } else {
                        25
                    }
                }
                Err(_) => {
                    tracing::warn!(event = "catalog_reclamation_deferred");
                    5000
                }
            }
        };
        tokio::time::sleep(Duration::from_millis(wait)).await;
    }
}
