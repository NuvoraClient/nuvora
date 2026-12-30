//! Offline compatibility, profile assignment and reclamation for shared catalogs.
use crate::{
    Shared,
    api::*,
    imports::timer,
    security::{Vault, digest},
};
use sqlx::PgConnection;
use std::sync::atomic::Ordering::Relaxed;

// An unchanged video-only connection needs neither a provider read nor a
// per-title copy when another profile is granted access. Live and radio
// assignments still need a physical channel import and guide publication.
pub(crate) async fn assign(db: &mut PgConnection, connection: i32) -> ApiResult<i64> {
    let Some((source,generation,high))=sqlx::query_as::<_,(i32,i32,i32)>(
        "SELECT p.id,g.id,g.high_slot FROM playlists p JOIN catalog_generations g ON g.id=p.generation
         JOIN connections c ON c.id=p.connection AND c.id=g.connection
         WHERE c.id=$1 AND c.mode<>'direct' AND NOT EXISTS(SELECT FROM playlist_items i WHERE i.playlist=p.id AND i.kind IN ('live','radio')) AND g.revision=coalesce(c.catalog_revision,c.revision)
           AND p.refresh_revision=g.revision AND p.catalog_digest IS NOT NULL
         ORDER BY p.id LIMIT 1 FOR SHARE OF p,c,g")
        .bind(connection).fetch_optional(&mut *db).await? else{return Ok(0)};
    let lists=sqlx::query_as::<_,(i32,i32)>(
        "INSERT INTO playlists(owner,name,connection,enabled,parts,catalog_digest,canonical_search,generation,refresh_revision,feed_validator)
         SELECT x.profile,p.name,x.connection,x.enabled,p.parts,p.catalog_digest,true,$2,p.refresh_revision,p.feed_validator
         FROM profile_connections x JOIN playlists p ON p.id=$1 AND p.connection=x.connection
         WHERE NOT EXISTS(SELECT FROM playlists a WHERE a.owner=x.profile AND a.connection=x.connection)
         ON CONFLICT DO NOTHING RETURNING id,owner")
        .bind(source).bind(generation).fetch_all(&mut *db).await?;
    for &(id, owner) in &lists {
        sqlx::query("INSERT INTO group_order SELECT $1,kind,category,position FROM group_order WHERE playlist=$2").bind(id).bind(source).execute(&mut *db).await?;
        sqlx::query("SELECT catalog_allocate($1,1,$2)")
            .bind(id)
            .bind(high)
            .execute(&mut *db)
            .await?;
        sqlx::query("CREATE TEMP TABLE affected(media int PRIMARY KEY) ON COMMIT DROP")
            .execute(&mut *db)
            .await?;
        super::compact::alternates(db, id, generation, None).await?;
        crate::playlists::reconcile(db).await?;
        reconnect(db, owner, id).await?;
        sqlx::query("DROP TABLE pg_temp.affected")
            .execute(&mut *db)
            .await?;
    }
    Ok(lists.len() as i64)
}

pub(super) async fn reconnect(db: &mut PgConnection, owner: i32, id: i32) -> ApiResult<()> {
    if sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT FROM retained_activity WHERE owner=$1)")
        .bind(owner)
        .fetch_one(&mut *db)
        .await?
    {
        sqlx::query("WITH linked AS MATERIALIZED (SELECT v.id,a.content_ref FROM retained_activity a CROSS JOIN LATERAL
                  (SELECT id FROM catalog_available v WHERE v.owner=$1 AND v.enabled AND v.usable AND v.content_key=decode(a.content_ref,'hex') LIMIT 2) v
                  WHERE a.owner=$1), matched AS MATERIALIZED (SELECT min(id) id FROM linked GROUP BY content_ref HAVING count(*)=1)
                  SELECT catalog_pin($1,id) FROM matched").bind(owner).execute(&mut *db).await?;
        sqlx::query("INSERT INTO affected SELECT media FROM catalog_pins WHERE playlist=$1 ON CONFLICT DO NOTHING").bind(id).execute(&mut *db).await?;
        sqlx::query(include_str!("../sql/connection-reconnect.sql"))
            .bind(owner)
            .execute(db)
            .await?;
    }
    Ok(())
}

// Recover the exact schema 54 fingerprints with the installation key. Keep
// the original numeric ids, expanded episodes and all existing activity.
pub(crate) async fn flatten(
    db: &mut PgConnection,
    vault: &Vault,
    connection: Option<i32>,
    profile: Option<i32>,
    only: Option<i32>,
) -> ApiResult<()> {
    let lists=sqlx::query_as::<_,(i32,i32,Option<i32>,i32)>("SELECT p.id,p.owner,p.connection,g.high_slot FROM playlists p JOIN catalog_generations g ON p.generation=g.id
      WHERE ($1::int IS NULL OR p.connection=$1) AND ($2::int IS NULL OR p.owner=$2) AND ($3::int IS NULL OR p.id=$3)
      ORDER BY p.id FOR UPDATE OF p").bind(connection).bind(profile).bind(only).fetch_all(&mut *db).await?;
    for (id, owner, service, high) in lists {
        sqlx::query("INSERT INTO playlist_shows(playlist,ref,title,code,category,poster,provider,series,source_revision,modified,art_key)
              SELECT * FROM catalog_series_rows WHERE playlist=$1 ON CONFLICT DO NOTHING").bind(id).execute(&mut *db).await?;
        for lo in (1..=high).step_by(4096) {
            let hi = lo.saturating_add(4095);
            let rows = sqlx::query_as::<_, (i32, String)>(
                "SELECT id,address FROM catalog_video WHERE playlist=$1 AND slot BETWEEN $2 AND $3",
            )
            .bind(id)
            .bind(lo)
            .bind(hi)
            .fetch_all(&mut *db)
            .await?;
            let mut ids = Vec::with_capacity(rows.len());
            let mut keys = Vec::with_capacity(rows.len());
            for (media, sealed) in rows {
                ids.push(media);
                keys.push(digest(&format!(
                    "{owner}|{}{}",
                    service.map(|id| format!("{id}|")).unwrap_or_default(),
                    vault.open(&sealed)?
                )));
            }
            sqlx::query("UPDATE media m SET fingerprint=f.key FROM unnest($1::int[],$2::text[]) f(id,key) WHERE m.id=f.id AND m.owner=$3").bind(&ids).bind(&keys).bind(owner).execute(&mut *db).await?;
            // Resolve the slot window once before joining the restored keys.
            sqlx::query("WITH batch AS MATERIALIZED (
                SELECT id,owner,address,content_ref,title,kind,category,provider,duration,enabled,usable
                FROM catalog_available WHERE playlist=$1 AND slot BETWEEN $2 AND $3)
                INSERT INTO media(id,owner,fingerprint,address,content_ref,title,kind,category,provider,duration,visible)
                SELECT v.id,v.owner,f.key,v.address,v.content_ref,v.title,v.kind,v.category,v.provider,v.duration,v.enabled AND v.usable
                FROM batch v JOIN unnest($4::int[],$5::text[]) f(id,key) USING(id)")
                .bind(id).bind(lo).bind(hi).bind(&ids).bind(&keys).execute(&mut *db).await?;
            for sql in [
              "INSERT INTO playlist_items(playlist,media,title,kind,category,provider,duration,logo,series,season,episode,connections,art_key,usable,uses_media_text)
                SELECT playlist,id,title,kind,category,provider,duration,logo,series,season,episode,connections,art_key,usable,connection IS NOT NULL FROM catalog_available WHERE playlist=$1 AND slot BETWEEN $2 AND $3",
              "INSERT INTO lineup SELECT playlist,id,kind,code,category FROM catalog_available WHERE playlist=$1 AND slot BETWEEN $2 AND $3"
            ] { sqlx::query(sql).bind(id).bind(lo).bind(hi).execute(&mut *db).await?; }
        }
        for sql in [
            "DELETE FROM catalog_pins WHERE playlist=$1",
            "DELETE FROM catalog_ranges WHERE playlist=$1",
            "DELETE FROM refresh_buckets WHERE playlist=$1",
            "UPDATE playlists SET generation=NULL,catalog_digest=NULL,refresh_revision=NULL,refresh_counts=NULL,feed_validator=NULL WHERE id=$1",
        ] {
            sqlx::query(sql).bind(id).execute(&mut *db).await?;
        }
    }
    Ok(())
}

pub async fn offline(url: &str) -> anyhow::Result<()> {
    use sqlx::{Connection, PgConnection};
    let mut conn = PgConnection::connect(url).await?;
    let mut tx = conn.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(779319)")
        .execute(&mut *tx)
        .await?;
    let ledger = sqlx::query_scalar::<_, i32>("SELECT version FROM migrations ORDER BY version")
        .fetch_all(&mut *tx)
        .await?;
    if matches!(ledger.len(), 55 | 56)
        && ledger.iter().copied().eq(1..=ledger.len() as i32)
        && sqlx::query_scalar::<_, bool>(
            "SELECT EXISTS(SELECT FROM playlists WHERE generation IS NOT NULL)",
        )
        .fetch_one(&mut *tx)
        .await?
    {
        let vault = Vault::new(&std::env::var("NUVORA_MEDIA_KEY")?)?;
        flatten(&mut tx, &vault, None, None,None).await.map_err(|_| {
            anyhow::anyhow!(
                "Could not expand shared catalogs. Verify the media key and available disk space."
            )
        })?;
    }
    tx.commit().await?;
    Ok(())
}

// Never queue a partition drop behind an active reader. The next scheduler
// tick retries any generation that could not be reclaimed.
pub(super) async fn cleanup(app: &Shared) -> ApiResult<()> {
    let mut tx = app.db.begin().await?;
    let ids=sqlx::query_scalar::<_,i32>("SELECT id FROM catalog_generations g WHERE NOT EXISTS(SELECT FROM playlists WHERE generation=g.id) ORDER BY id LIMIT 4 FOR UPDATE SKIP LOCKED")
        .fetch_all(&mut *tx).await?;
    if ids.is_empty() {
        tx.commit().await?;
        return Ok(());
    }
    let _timer = timer(&app.imports.cleanup);
    sqlx::query("SET LOCAL lock_timeout='50ms'")
        .execute(&mut *tx)
        .await?;
    for id in ids {
        if id > 0 {
            sqlx::query(&format!("DROP TABLE catalog_part_{id}"))
                .execute(&mut *tx)
                .await?;
        } else {
            sqlx::query("DELETE FROM catalog_small WHERE generation=$1")
                .bind(id)
                .execute(&mut *tx)
                .await?;
        }
        sqlx::query("DELETE FROM catalog_generations WHERE id=$1")
            .bind(id)
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(())
}
pub async fn assign_profiles(
    app: &Shared,
    db: &mut PgConnection,
    connection: i32,
) -> ApiResult<()> {
    let count = assign(db, connection).await?;
    app.imports.shared.fetch_add(count as u64, Relaxed);
    Ok(())
}

// One-time conversion of an existing managed assignment. Match by the exact
// decrypted stream identity, never by a title, display position or provider
// number. The mapping table holds only digests and local ids.
pub(super) async fn adopt(
    db: &mut PgConnection,
    list: i32,
    generation: i32,
    high: i32,
) -> ApiResult<()> {
    sqlx::query("CREATE TEMP TABLE prior_titles(media integer NOT NULL, identity bytea NOT NULL) ON COMMIT DROP").execute(&mut *db).await?;
    sqlx::query(
        "INSERT INTO prior_titles SELECT u.* FROM catalog_prior p CROSS JOIN LATERAL unnest(p.media,p.identities) u WHERE p.playlist=$1",
    )
    .bind(list)
    .execute(&mut *db)
    .await?;
    sqlx::query("DELETE FROM catalog_checkpoint WHERE playlist=$1 AND complete RETURNING playlist")
        .bind(list)
        .fetch_optional(&mut *db)
        .await?
        .ok_or(INTERNAL)?;
    sqlx::query("CREATE UNIQUE INDEX ON prior_titles(media)")
        .execute(&mut *db)
        .await?;
    sqlx::query("ANALYZE prior_titles")
        .execute(&mut *db)
        .await?;
    sqlx::query("CREATE TEMP TABLE prior_slots ON COMMIT DROP AS SELECT t.media,e.slot FROM prior_titles t LEFT JOIN catalog_entries e ON e.generation=$1 AND e.identity=t.identity").bind(generation).execute(&mut *db).await?;
    sqlx::query("ANALYZE prior_slots").execute(&mut *db).await?;
    // Keep every previous public id. Fill only genuinely new slots from the
    // sequence, including gaps where the provider inserted a title.
    sqlx::query("INSERT INTO catalog_ranges SELECT $1,min(slot),max(slot),delta FROM (
        SELECT slot,media-slot delta,slot-row_number() OVER(PARTITION BY media-slot ORDER BY slot) island
        FROM prior_slots WHERE slot IS NOT NULL) q GROUP BY delta,island").bind(list).execute(&mut *db).await?;
    sqlx::query("SELECT catalog_allocate($1,lo,hi) FROM (
        SELECT 1+lag(hi,1,0) OVER(ORDER BY lo) lo,lo-1 hi FROM catalog_ranges WHERE playlist=$1) gaps WHERE lo<=hi")
        .bind(list).execute(&mut *db).await?;
    sqlx::query("SELECT catalog_allocate($1,1+coalesce(max(hi),0),$2) FROM catalog_ranges WHERE playlist=$1")
        .bind(list).bind(high).execute(&mut *db).await?;
    retire(db, list).await?;
    sqlx::query("UPDATE media m SET fingerprint=encode(t.identity,'hex') FROM catalog_pins k JOIN prior_titles t USING(media) WHERE k.playlist=$1 AND k.media=m.id")
        .bind(list).execute(&mut *db).await?;
    sqlx::query("DROP TABLE pg_temp.prior_titles,pg_temp.prior_slots")
        .execute(db)
        .await?;
    Ok(())
}

pub(crate) async fn retire(db: &mut PgConnection, list: i32) -> ApiResult<()> {
    // Lock before inspecting activity, so a concurrent favorite can never
    // vanish between discovery and deletion.
    sqlx::query(
        "SELECT count(*) FROM (SELECT m.id FROM media m JOIN prior_slots s ON s.media=m.id ORDER BY m.id FOR UPDATE OF m) locked",
    )
    .execute(&mut *db)
    .await?;
    sqlx::query("INSERT INTO catalog_pins SELECT $1,s.slot,m.id FROM prior_slots s JOIN media m ON m.id=s.media
        WHERE s.slot IS NOT NULL AND (m.favorite OR m.progress_updated IS NOT NULL OR m.seconds>0 OR m.completed OR m.revision>0
        OR EXISTS(SELECT FROM playlist_items i WHERE i.media=m.id AND i.playlist<>$1) OR EXISTS(SELECT FROM playbacks b WHERE b.media=m.id))").bind(list).execute(&mut *db).await?;
    let lost=sqlx::query_scalar::<_,i32>("SELECT s.media FROM prior_slots s JOIN media m ON m.id=s.media WHERE s.slot IS NULL AND (m.favorite OR m.progress_updated IS NOT NULL OR m.seconds>0 OR m.completed)").fetch_all(&mut *db).await?;
    if !lost.is_empty() {
        sqlx::query(include_str!("../sql/connection-retain.sql"))
            .bind(lost)
            .execute(&mut *db)
            .await?;
    }
    sqlx::query("DELETE FROM playlist_shows s WHERE s.playlist=$1 AND NOT EXISTS(SELECT FROM playlist_items i WHERE i.playlist=$1 AND i.series=s.series AND i.kind='episode')").bind(list).execute(&mut *db).await?;
    // Delete memberships in sets before removing the originals so cascading
    // foreign keys do not publish one statement-level stats update per title.
    for table in ["lineup", "playlist_items"] {
        sqlx::query(&format!("DELETE FROM {table} i USING prior_slots t WHERE i.playlist=$1 AND i.media=t.media AND NOT EXISTS(SELECT FROM catalog_pins k WHERE k.playlist=$1 AND k.media=t.media)"))
            .bind(list).execute(&mut *db).await?;
    }
    sqlx::query("DELETE FROM media m USING prior_slots t WHERE m.id=t.media AND NOT EXISTS(SELECT FROM playlist_items i WHERE i.media=t.media)").execute(&mut *db).await?;

    Ok(())
}
