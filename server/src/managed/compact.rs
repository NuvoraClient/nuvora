//! Build an unpublished managed video catalog, then attach all authorized
//! profiles in one transaction. Live channels retain physical guide keys.
use super::{
    Service, Target,
    manifest::{self, Changes, Manifest},
    snapshot::{self, Snapshot},
};
use crate::{
    Shared,
    api::*,
    imports::timer,
    ingest::{self, Batch},
    playlists,
};
use axum::http::HeaderMap;
use serde_json::Value;
use sqlx::PgConnection;
use std::sync::atomic::Ordering::Relaxed;

const STALE: Error = Error(409, "The catalog changed. Refresh again.");
pub(super) const LARGE: usize = 100_000;
pub(crate) const HEADER: &[u8] = b"PGCOPY\n\xff\r\n\0\0\0\0\0\0\0\0\0";

fn field(out: &mut Vec<u8>, v: Option<&[u8]>) {
    if let Some(bytes) = v {
        out.extend_from_slice(&(bytes.len() as i32).to_be_bytes());
        out.extend_from_slice(bytes);
    } else {
        out.extend_from_slice(&(-1i32).to_be_bytes());
    }
}
fn int(out: &mut Vec<u8>, n: i32) {
    field(out, Some(&n.to_be_bytes()));
}
fn text(out: &mut Vec<u8>, s: Option<&str>) {
    field(out, s.map(str::as_bytes));
}

pub(crate) enum Source {
    Managed(i32, String, Option<String>),
    Personal(i32),
}

impl Source {
    pub(crate) fn managed(service: &Service) -> Self {
        let origin = if service.kind == "xtream" {
            service.endpoint["url"]
                .as_str()
                .and_then(|s| url::Url::parse(s).ok())
                .map(|url| url.origin().ascii_serialization())
        } else {
            None
        };
        Self::Managed(service.id, service.kind.clone(), origin)
    }
}

// Generated Xtream movie links repeat the same normalized origin. Only skip
// URL parsing when the path is already canonical and has exactly two account
// segments. All other forms use the normal provider-independent key.
fn movie_key(origin: &str, link: &str, row: &Value) -> Option<[u8; 32]> {
    let path = link.strip_prefix(origin)?.strip_prefix("/movie/")?;
    let mut parts = path.split('/');
    for field in [parts.next()?, parts.next()?] {
        if field.is_empty()
            || matches!(field, "." | "..")
            || !field
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.'))
        {
            return None;
        }
    }
    let file = parts.next()?;
    let (number, ext) = file.split_once('.')?;
    if parts.next().is_some()
        || number.is_empty()
        || !number.bytes().all(|b| b.is_ascii_digit())
        || ext.is_empty()
        || !ext.bytes().all(|b| b.is_ascii_alphanumeric())
    {
        return None;
    }
    Some(ingest::resource_key(
        "xtream",
        (origin, format!("/movie/{file}")),
        row,
    ))
}

#[test]
fn generated_movie_keys_survive_provider_relink() {
    let base = "https://example.invalid:8443";
    let row = serde_json::json!({"kind":"vod","title":"Title (2020)","providerId":""});
    let url = format!("{base}/movie/user/pass/42.mp4");
    assert_eq!(
        movie_key(base, &url, &row),
        Some(ingest::source_key("xtream", &url, &row))
    );
    for suffix in [
        "../pass/42.mp4",
        "name/key/42.mp4?query",
        "name/pass/a/42.mp4",
    ] {
        assert!(movie_key(base, &format!("{base}/movie/{suffix}"), &row).is_none());
    }
}

// Match the physical column order of catalog_entries. Do not send provider
// URLs or image URLs to PostgreSQL in plaintext, including temporary tables.
pub(crate) fn encode(
    app: &Shared,
    source: &Source,
    v: &Value,
    generation: i32,
    slot: i32,
    out: &mut Vec<u8>,
    prepared: Option<[u8; 32]>,
) -> ApiResult<()> {
    let _time = timer(&app.imports.encode);
    let key = if let Some(key) = prepared {
        key
    } else {
        match source {
            Source::Managed(id, ..) => manifest::identity(0, *id, v)?,
            Source::Personal(owner) => crate::playlists::private_identity(*owner, v)?,
        }
    };
    let group = v["group"].as_str().ok_or(INTERNAL)?;
    let code = v["categoryId"]
        .as_str()
        .map(|n| format!("i:{n}"))
        .unwrap_or_else(|| format!("n:{group}"));
    let reference = v["showRef"].as_str();
    out.extend_from_slice(&20i16.to_be_bytes());
    int(out, generation);
    int(out, slot);
    field(out, Some(&key));
    if reference.is_some() {
        field(out, None);
        field(out, None);
    } else if let Source::Managed(_, kind, origin) = source {
        let address = ingest::address(v)?;
        text(out, Some(&app.vault.seal(&address)?));
        let link = v["url"].as_str().ok_or(INTERNAL)?;
        let content = origin
            .as_deref()
            .and_then(|base| movie_key(base, link, v))
            .unwrap_or_else(|| ingest::source_key(kind, link, v));
        field(out, Some(&content));
    } else {
        let address = ingest::address(v)?;
        text(out, Some(&app.vault.seal(&address)?));
        use sha2::{Digest, Sha256};
        field(out, Some(&Sha256::digest(format!("personal|{address}"))));
    }
    for s in [
        v["title"].as_str(),
        v["kind"].as_str(),
        Some(group),
        Some(&code),
        Some(v["providerId"].as_str().unwrap_or_default()),
    ] {
        text(out, s);
    }
    if let Some(logo) = v["logo"].as_str() {
        use sha2::{Digest, Sha256};
        let value = if matches!(source, Source::Managed(..)) {
            format!("managed-art:{logo}")
        } else {
            format!("logo:{logo}")
        };
        text(out, Some(&app.vault.seal(&value)?));
        field(out, Some(&Sha256::digest(value.as_bytes())));
    } else {
        field(out, None);
        field(out, None);
    }
    for k in ["showRef", "modified", "series"] {
        if k == "series"
            && let Source::Personal(owner) = source
            && let Some(s) = v[k].as_str()
        {
            text(out, Some(&crate::security::digest(&format!("{owner}|{s}"))));
        } else {
            text(out, v[k].as_str());
        }
    }
    for k in ["season", "episode", "duration", "connections"] {
        if let Some(n) = v[k].as_i64() {
            int(out, n.try_into().map_err(|_| INVALID)?);
        } else {
            field(out, None);
        }
    }
    text(out, fast_key(v).as_deref());
    Ok(())
}

// Only copy cases with the same grammar and bytewise folding as catalog_key.
// SQL handles Unicode, episodes, mixed punctuation and all ambiguous years.
fn fast_key(v: &Value) -> Option<String> {
    if v["kind"] != "vod" || v["showRef"].is_string() {
        return None;
    }
    let provider = v["providerId"].as_str().unwrap_or_default();
    if !provider.is_empty() {
        let n = provider.strip_prefix("tmdb:")?;
        return ((1..=9).contains(&n.len())
            && !n.starts_with('0')
            && n.bytes().all(|b| b.is_ascii_digit()))
        .then(|| provider.to_owned());
    }
    let (name, year) = v["title"].as_str()?.strip_suffix(')')?.rsplit_once(" (")?;
    if year.len() != 4
        || !year.bytes().all(|b| b.is_ascii_digit())
        || !matches!(year.parse::<u16>(), Ok(1880..=2099))
        || name
            .split(' ')
            .any(|part| part.is_empty() || !part.bytes().all(|b| b.is_ascii_alphanumeric()))
    {
        return None;
    }
    Some(format!(
        "name:{}:{year}",
        name[..name.len().min(256)].to_ascii_lowercase()
    ))
}

async fn load(
    app: &Shared,
    db: &mut PgConnection,
    feed: &mut Snapshot,
    service: &Service,
    change: &Changes,
    generation: i32,
    table: &str,
) -> ApiResult<i32> {
    let _time = timer(&app.imports.build);
    let repeated = feed.repeated;
    let destination = if repeated {
        sqlx::query("CREATE TEMP TABLE repeated_video (LIKE catalog_entries) ON COMMIT DROP")
            .execute(&mut *db)
            .await?;
        "repeated_video"
    } else {
        table
    };
    let mut sink = db
        .copy_in_raw(&format!("COPY {destination} FROM STDIN (FORMAT binary)"))
        .await?;
    let mut data = HEADER.to_vec();
    let mut count = 0i32;
    let source = Source::managed(service);
    use futures_util::TryStreamExt;
    let mut rows = std::pin::pin!(feed.videos(app, service, change));
    while let Some(row) = rows.try_next().await? {
        count = count.checked_add(1).ok_or(INTERNAL)?;
        encode(app, &source, &row, generation, count, &mut data, None)?;
        if data.len() >= 512 * 1024 {
            app.imports.pace(app).await;
            sink.send(&data[..]).await?;
            data.clear();
        }
    }
    data.extend_from_slice(&(-1i16).to_be_bytes());
    sink.send(&data[..]).await?;
    if sink.finish().await? != count as u64 {
        return Err(INTERNAL);
    }
    if repeated {
        sqlx::query("ANALYZE repeated_video")
            .execute(&mut *db)
            .await?;
        let saved =
            sqlx::query(&include_str!("../sql/catalog-repeated.sql").replace("{table}", table))
                .persistent(false)
                .execute(&mut *db)
                .await?
                .rows_affected();
        app.imports
            .alternate
            .fetch_add(count as u64 - saved, Relaxed);
        count = saved.try_into().map_err(|_| INTERNAL)?;
    }
    Ok(count)
}

// Construct indexes on the private child first. A matching validated CHECK
// avoids a second full scan under the partition attachment lock.
pub(crate) async fn attach(app: &Shared, db: &mut PgConnection, id: i32) -> ApiResult<()> {
    let _time = timer(&app.imports.index);
    let exclusive = app.imports.index_gate.try_lock().ok();
    if exclusive.is_none() {
        sqlx::query("SELECT set_config('max_parallel_maintenance_workers','0',true),
            set_config('maintenance_work_mem',greatest(1024,pg_size_bytes(current_setting('maintenance_work_mem'))/2048)||'kB',true)").execute(&mut *db).await?;
    }
    for sql in super::stage::definitions(db, id).await? {
        if !app.imports.spare(app) {
            sqlx::query("SET LOCAL max_parallel_maintenance_workers=0")
                .execute(&mut *db)
                .await?;
        }
        app.imports.pace(app).await;
        sqlx::query(&sql)
            .persistent(false)
            .execute(&mut *db)
            .await?;
    }
    super::stage::attach(db, id).await
}
pub(crate) async fn summarize(db: &mut PgConnection, id: i32, high: i32) -> ApiResult<()> {
    sqlx::query("WITH counts AS (
        INSERT INTO catalog_groups SELECT generation,kind,code,category,count(*)::int
        FROM catalog_entries WHERE generation=$1 GROUP BY generation,kind,code,category RETURNING kind,entries
    ), totals AS (SELECT coalesce(sum(entries) FILTER(WHERE kind='vod'),0)::int movies,
        coalesce(sum(entries) FILTER(WHERE kind='episode'),0)::int episodes,
        (SELECT count(*)::int FROM catalog_entries WHERE generation=$1 AND ref IS NOT NULL) shows FROM counts)
        UPDATE catalog_generations g SET high_slot=$2,movies=t.movies,episodes=t.episodes-t.shows,shows=t.shows
        FROM totals t WHERE g.id=$1").bind(id).bind(high).execute(db).await?;
    Ok(())
}

async fn build(
    app: &Shared,
    db: &mut PgConnection,
    service: &Service,
    feed: &mut Snapshot,
    old: Option<i32>,
) -> ApiResult<i32> {
    if let Some((stage, _)) = feed.ready.take() {
        let id = stage.id;
        sqlx::query("INSERT INTO catalog_generations(id,connection,revision) VALUES($1,$2,$3)")
            .bind(id)
            .bind(service.id)
            .bind(service.catalog_revision)
            .execute(&mut *db)
            .await?;
        stage.attach(db).await?;
        return Ok(id);
    }
    let next: i32 = sqlx::query_scalar("SELECT nextval('catalog_generation_seq')::integer")
        .fetch_one(&mut *db)
        .await?;
    let id = if feed.received >= LARGE { next } else { -next };
    let table = if id > 0 {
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
    sqlx::query("INSERT INTO catalog_generations(id,connection,revision) VALUES($1,$2,$3)")
        .bind(id)
        .bind(service.id)
        .bind(service.catalog_revision)
        .execute(&mut *db)
        .await?;
    let all = Changes {
        full: snapshot::ALL,
        ..Default::default()
    };
    let high = if old.is_none() {
        load(app, db, feed, service, &all, id, &table).await?
    } else {
        sqlx::query("CREATE TEMP TABLE incoming_video (LIKE catalog_entries) ON COMMIT DROP")
            .execute(&mut *db)
            .await?;
        load(app, db, feed, service, &all, id, "incoming_video").await?;
        sqlx::query("ANALYZE incoming_video")
            .execute(&mut *db)
            .await?;
        let high =
            sqlx::query_scalar::<_, i32>("SELECT high_slot FROM catalog_generations WHERE id=$1")
                .bind(old)
                .fetch_optional(&mut *db)
                .await?
                .unwrap_or(0);
        sqlx::query_scalar::<_,i32>(&format!("WITH assigned AS (
          SELECT i.*,coalesce(e.slot,($2+count(*) FILTER(WHERE e.slot IS NULL) OVER(ORDER BY i.slot))::int) AS assigned
          FROM incoming_video i LEFT JOIN catalog_entries e ON e.generation=$1 AND e.identity=i.identity
        ), saved AS (INSERT INTO {table} SELECT generation,assigned,identity,address,content_ref,title,kind,category,code,provider,logo,art_key,ref,modified,series,season,episode,duration,connections,match_key FROM assigned RETURNING slot)
        SELECT greatest($2,max(slot)) FROM saved")).bind(old).bind(high).fetch_one(&mut *db).await?
    };
    if id > 0 {
        attach(app, db, id).await?;
    } else if feed.received >= ingest::BULK_ROWS {
        sqlx::query("ANALYZE catalog_small")
            .execute(&mut *db)
            .await?;
    }
    summarize(db, id, high).await?;
    Ok(id)
}

async fn edit(
    app: &Shared,
    db: &mut PgConnection,
    service: &Service,
    feed: &mut Snapshot,
    id: i32,
    changes: &Changes,
) -> ApiResult<()> {
    let keys = changes.keys[1..]
        .iter()
        .flatten()
        .map(|v| v.to_vec())
        .collect::<Vec<_>>();
    if keys.is_empty() {
        return Ok(());
    }
    sqlx::query("CREATE TEMP TABLE incoming_video (LIKE catalog_entries) ON COMMIT DROP")
        .execute(&mut *db)
        .await?;
    sqlx::query("DELETE FROM catalog_alternates WHERE generation=$1 AND identity=ANY($2)")
        .bind(id)
        .bind(&keys)
        .execute(&mut *db)
        .await?;
    load(app, db, feed, service, changes, id, "incoming_video").await?;
    sqlx::query("ANALYZE incoming_video")
        .execute(&mut *db)
        .await?;
    sqlx::query(include_str!("../sql/catalog-edit.sql"))
        .bind(id)
        .bind(keys)
        .persistent(false)
        .execute(db)
        .await?;
    Ok(())
}

async fn expire(db: &mut PgConnection, id: i32) -> ApiResult<()> {
    // Only expanded shows have a profile row. No statement walks the whole
    // episode catalog when the provider omits a modification stamp.
    sqlx::query("CREATE TEMP TABLE stale_shows ON COMMIT DROP AS SELECT s.ref,s.series FROM playlist_shows s WHERE s.playlist=$1 AND (s.modified IS NULL OR NOT EXISTS(
        SELECT FROM catalog_series_rows n WHERE n.playlist=$1 AND n.ref=s.ref AND n.modified=s.modified AND
        (n.title,n.code,n.category,n.provider,n.source_revision,n.art_key) IS NOT DISTINCT FROM (s.title,s.code,s.category,s.provider,s.source_revision,s.art_key) OFFSET 0))")
        .bind(id).execute(&mut *db).await?;
    sqlx::query("INSERT INTO affected SELECT i.media FROM stale_shows s JOIN playlist_items i ON i.playlist=$1 AND i.series=s.series AND i.kind='episode' ON CONFLICT DO NOTHING")
        .bind(id).execute(&mut *db).await?;
    sqlx::query("WITH lost AS (SELECT m.id FROM affected a JOIN media m ON m.id=a.media WHERE m.favorite OR m.progress_updated IS NOT NULL OR m.seconds>0 OR m.completed)
        INSERT INTO retained_activity(owner,content_ref,title,kind,favorite,seconds,completed,progress_updated,live_watched)
        SELECT owner,content_ref,title,kind,favorite,seconds,completed,progress_updated,live_watched FROM media WHERE id IN(SELECT id FROM lost) AND content_ref IS NOT NULL ON CONFLICT DO NOTHING").execute(&mut *db).await?;
    for sql in [
        "DELETE FROM lineup i USING affected a WHERE i.playlist=$1 AND i.media=a.media",
        "DELETE FROM playlist_items i USING affected a WHERE i.playlist=$1 AND i.media=a.media",
        "DELETE FROM playlist_shows i USING stale_shows s WHERE i.playlist=$1 AND i.ref=s.ref",
    ] {
        sqlx::query(sql).bind(id).execute(&mut *db).await?;
    }
    sqlx::query("DROP TABLE pg_temp.stale_shows")
        .execute(db)
        .await?;
    Ok(())
}

pub(crate) async fn pins(
    db: &mut PgConnection,
    id: i32,
    owner: i32,
    slots: Option<&[i32]>,
) -> ApiResult<()> {
    // A small edit must not revisit every favorite or repeated category.
    let touched=sqlx::query("CREATE TEMP TABLE touched_pins ON COMMIT DROP AS SELECT * FROM catalog_pins WHERE playlist=$1 AND ($2::int[] IS NULL OR slot=ANY($2))")
        .bind(id).bind(slots).persistent(false).execute(&mut *db).await?.rows_affected();
    if touched == 0 {
        sqlx::query("DROP TABLE pg_temp.touched_pins")
            .execute(db)
            .await?;
        return Ok(());
    }
    sqlx::query("ANALYZE touched_pins")
        .execute(&mut *db)
        .await?;
    // Keep activity, revision and playback ids, changing only provider fields.
    sqlx::query("INSERT INTO affected SELECT media FROM touched_pins WHERE playlist=$1 ON CONFLICT DO NOTHING").bind(id).execute(&mut *db).await?;
    let removed = sqlx::query_scalar::<_, i32>(
        "SELECT k.media FROM touched_pins k WHERE k.playlist=$1 AND NOT EXISTS(
        SELECT 1 FROM catalog_video v WHERE v.playlist=k.playlist AND v.slot=k.slot OFFSET 0)",
    )
    .bind(id)
    .fetch_all(&mut *db)
    .await?;
    if !removed.is_empty() {
        sqlx::query(include_str!("../sql/connection-retain.sql"))
            .bind(&removed)
            .execute(&mut *db)
            .await?;
        sqlx::query("DELETE FROM lineup WHERE playlist=$1 AND media=ANY($2)")
            .bind(id)
            .bind(&removed)
            .execute(&mut *db)
            .await?;
        sqlx::query("DELETE FROM playlist_items WHERE playlist=$1 AND media=ANY($2)")
            .bind(id)
            .bind(&removed)
            .execute(&mut *db)
            .await?;
        sqlx::query("DELETE FROM catalog_pins WHERE playlist=$1 AND media=ANY($2)")
            .bind(id)
            .bind(&removed)
            .execute(&mut *db)
            .await?;
        sqlx::query("DELETE FROM media WHERE owner=$1 AND id=ANY($2) AND NOT EXISTS(SELECT FROM playlist_items i WHERE i.media=media.id)")
            .bind(owner)
            .bind(removed)
            .execute(&mut *db)
            .await?;
    }
    sqlx::query("UPDATE playlist_items i SET title=v.title,kind=v.kind,category=v.category,provider=v.provider,
        duration=v.duration,logo=v.logo,art_key=v.art_key,series=v.series,season=v.season,episode=v.episode,connections=v.connections,usable=v.usable
        FROM touched_pins k CROSS JOIN LATERAL (SELECT * FROM catalog_video WHERE playlist=$1 AND slot=k.slot LIMIT 1) v
        WHERE k.playlist=$1 AND i.playlist=$1 AND i.media=k.media AND
          (i.title,i.kind,i.category,i.provider,i.duration,i.art_key,i.series,i.season,i.episode,i.connections,i.usable)
          IS DISTINCT FROM (v.title,v.kind,v.category,v.provider,v.duration,v.art_key,v.series,v.season,v.episode,v.connections,v.usable)")
        .bind(id).execute(&mut *db).await?;
    sqlx::query(
        "UPDATE media m SET content_ref=v.content_ref FROM touched_pins k CROSS JOIN LATERAL
        (SELECT content_ref FROM catalog_video WHERE playlist=$1 AND slot=k.slot LIMIT 1) v
        WHERE k.playlist=$1 AND m.id=k.media AND m.content_ref IS DISTINCT FROM v.content_ref",
    )
    .bind(id)
    .execute(&mut *db)
    .await?;
    // Collapse previous alternate groups before changing the canonical code.
    sqlx::query("DELETE FROM lineup l USING touched_pins k WHERE k.playlist=$1 AND l.playlist=$1 AND k.media=l.media
        AND EXISTS(SELECT FROM lineup b WHERE b.playlist=$1 AND b.media=l.media AND (b.kind,b.code)<(l.kind,l.code))")
        .bind(id).execute(&mut *db).await?;
    sqlx::query("UPDATE lineup l SET kind=v.kind,code=v.code,category=v.category FROM touched_pins k CROSS JOIN LATERAL
        (SELECT kind,code,category FROM catalog_video WHERE playlist=$1 AND slot=k.slot LIMIT 1) v WHERE k.playlist=$1 AND l.playlist=$1 AND l.media=k.media
        AND (l.kind,l.code,l.category) IS DISTINCT FROM (v.kind,v.code,v.category)").bind(id).execute(&mut *db).await?;
    sqlx::query("DROP TABLE pg_temp.touched_pins")
        .execute(db)
        .await?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
pub(super) async fn publish(
    app: &Shared,
    service: &Service,
    targets: &[Target],
    feed: &mut Snapshot,
    mut manifest: Manifest,
    stamp: Vec<String>,
    validator: Option<String>,
    current: Option<(i32, i32)>,
    skipped: bool,
    patch: Option<Changes>,
) -> ApiResult<()> {
    let metrics = &app.imports;
    let compare = timer(&metrics.compare);
    let old = current.map(|(_, generation)| generation);
    let primary = targets
        .iter()
        .find(|t| t.id == current.map(|x| x.0))
        .unwrap_or(&targets[0]);
    let changed = if patch.is_some() {
        [false; 3]
    } else {
        snapshot::changed(primary.catalog.as_deref(), Some(&stamp))
    };
    if !skipped && old.is_some() && changed.contains(&true) {
        let Some(repeated) = manifest.video_repeats().await? else {
            drop(compare);
            return duplicates(app, service, targets, feed).await;
        };
        feed.repeated = repeated;
    }
    // A single key can now span multiple raw blocks. Compare the complete
    // ordered set until the provider returns a unique catalog again.
    let validator = if feed.repeated { None } else { validator };
    let mut changes = if let Some(patch) = patch {
        patch
    } else if skipped || old.is_none() {
        Changes::default()
    } else {
        manifest.compare(app, primary, changed).await?
    };
    let replace = !skipped && (old.is_none() || changes.full[1] || changes.full[2]);
    let edited = changes.keys[1..].iter().any(|v| !v.is_empty());
    if replace {
        changes.full = snapshot::ALL;
    }
    drop(compare);
    let live= !skipped && (changes.full[0]||changed[0]||targets.iter().any(|t|t.id.is_none())) &&
        (manifest.total([true,false,false])>0||sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM playlist_stats s JOIN playlists p ON p.id=s.playlist WHERE p.connection=$1 AND (s.live>0 OR s.radio>0 OR EXISTS(SELECT FROM playlist_items i WHERE i.playlist=p.id AND i.kind='live' LIMIT 1)))").bind(service.id).fetch_one(&app.db).await?);
    let incremental_live = live
        && !changes.full[0]
        && changes.removed == 0
        && targets.iter().all(|t| t.generation.is_some());
    if live {
        let h = HeaderMap::new();
        let mut live_change = Changes {
            full: [!incremental_live, false, false],
            ..Default::default()
        };
        if incremental_live {
            live_change.keys[0] = changes.keys[0].clone();
            live_change.frames.clone_from(&changes.frames);
        }
        for t in targets {
            let mut batch =
                Batch::managed(app, &h, t.owner, &t.upload, 9, service.id, &service.kind);
            feed.replay(
                app,
                std::slice::from_mut(&mut batch),
                &[&live_change],
                service,
                &[t],
            )
            .await?;
            batch.finish().await?;
        }
    }
    let _writer = if replace
        || live
        || changes.keys.iter().map(|s| s.len()).sum::<usize>() >= ingest::BULK_ROWS
    {
        Some(metrics.bulk().await)
    } else {
        None
    };
    let mut tx = app.db.begin().await?;
    let write = timer(&metrics.publish);
    let mut touched = None;
    let mut changed_keys = None;
    // Index workers only read the committed staging table. Reserve the new
    // assignments and persist their block map on our unpublished transaction
    // while they work. Both branches must finish before the partition attaches.
    let mut prepared = Vec::new();
    if replace && let Some((stage, high)) = &feed.ready {
        tokio::try_join!(stage.prepare(app), async {
            if old.is_none() && targets.iter().all(|t| t.id.is_none()) {
                for t in targets {
                    let (id, _) =
                        playlists::initial(&mut tx, service, t.owner, &stamp, &feed.groups).await?;
                    sqlx::query("SELECT catalog_allocate($1,1,$2)")
                        .bind(id)
                        .bind(high)
                        .execute(&mut *tx)
                        .await?;
                    prepared.push(id);
                }
                manifest
                    .publish(
                        &mut tx,
                        *prepared.last().ok_or(INTERNAL)?,
                        service.catalog_revision,
                        &changes,
                    )
                    .await?;
            }
            Ok::<(), Error>(())
        })?;
    }
    let generation = if replace {
        build(app, &mut tx, service, feed, old).await?
    } else {
        let id = old.ok_or(INTERNAL)?;
        if edited {
            let keys = changes.keys[1]
                .iter()
                .map(|k| k.to_vec())
                .collect::<Vec<_>>();
            let slots = sqlx::query_scalar::<_, i32>(
                "SELECT slot FROM catalog_entries WHERE generation=$1 AND identity=ANY($2)",
            )
            .bind(id)
            .bind(&keys)
            .fetch_all(&mut *tx)
            .await?;
            touched = Some(slots);
            changed_keys = Some(keys);
            edit(app, &mut tx, service, feed, id, &changes).await?;
        }
        id
    };
    let high: i32 = sqlx::query_scalar(
        "SELECT high_slot FROM catalog_generations WHERE id=$1 AND connection=$2",
    )
    .bind(generation)
    .bind(service.id)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(STALE)?;
    if targets
        .iter()
        .any(|t| t.id.is_some() && t.generation.is_none())
    {
        // The upgrade can run before autovacuum ever sees the restored rows.
        sqlx::query("ANALYZE playlist_items(playlist,media,kind,series),media(id,owner),playlist_shows(playlist,series)")
            .execute(&mut *tx).await?;
        super::rebuild::prepare(app, &mut tx, targets, high).await?;
    }
    let mut anchor = None;
    for (index, t) in targets.iter().enumerate() {
        sqlx::query("CREATE TEMP TABLE affected(media integer PRIMARY KEY) ON COMMIT DROP")
            .execute(&mut *tx)
            .await?;
        let id = if let Some(id) = prepared.get(index) {
            *id
        } else if let Some(id) = t.id {
            let enabled = playlists::assignment(&mut tx, service, t.owner).await?;
            sqlx::query("UPDATE playlists SET revision=revision+1,handle=gen_random_uuid(),parts=$1,enabled=$2,catalog_digest=$3
             WHERE id=$4 AND owner=$5 AND connection=$6 AND revision=$7 AND generation IS NOT DISTINCT FROM $8 AND catalog_digest IS NOT DISTINCT FROM $9 RETURNING id")
            .bind(service.parts).bind(enabled).bind(&stamp).bind(id).bind(t.owner).bind(service.id).bind(t.revision).bind(t.generation).bind(&t.catalog)
            .fetch_optional(&mut *tx).await?.ok_or(STALE)?;
            id
        } else {
            playlists::initial(&mut tx, service, t.owner, &stamp, &feed.groups)
                .await?
                .0
        };
        if anchor.is_none() || t.id == current.map(|x| x.0) {
            anchor = Some(id);
        }
        // The encrypted block map can be hundreds of KiB. Avoid writing
        // a new TOAST value and WAL for every unchanged assignment.
        if t.generation != Some(generation) || t.validator != validator {
            sqlx::query("UPDATE playlists SET generation=$1,feed_validator=$2 WHERE id=$3")
                .bind(generation)
                .bind(&validator)
                .bind(id)
                .execute(&mut *tx)
                .await?;
        }
        if t.id.is_some() && t.generation.is_none() {
            super::rebuild::replace(app, &mut tx, id, t.owner, service.id, generation).await?;
        } else if prepared.is_empty() {
            sqlx::query("SELECT catalog_allocate($1,coalesce((SELECT max(hi) FROM catalog_ranges WHERE playlist=$1),0)+1,$2)").bind(id).bind(high).execute(&mut *tx).await?;
        }
        if t.id.is_some() {
            expire(&mut tx, id).await?;
            if !skipped && (t.generation.is_none() || changed.contains(&true)) {
                playlists::refresh_groups(&mut tx, id, &feed.groups, &["vod", "episode"]).await?;
            }

            if edited || replace || t.generation.is_none() {
                let slots = if t.generation.is_none() {
                    None
                } else {
                    touched.as_deref()
                };
                if slots.is_none_or(|s| !s.is_empty()) {
                    pins(&mut tx, id, t.owner, slots).await?;
                }
            }
        }
        if edited || replace || t.generation.is_none() || changed[1] {
            let keys = if t.generation.is_none() || replace {
                None
            } else {
                Some(changed_keys.as_deref().unwrap_or_default())
            };
            alternates(&mut tx, id, generation, keys).await?;
        }
        if live {
            playlists::publish_live(&mut tx, t, id, &feed.groups, incremental_live).await?;
        }
        // The new lineup must still serve any active item, including a
        // removed live channel or an expired Xtream expansion. Roll back
        // before reconcile can release the media reference on a lease.
        if t.id.is_some() && t.generation.is_none() && sqlx::query(
            "SELECT FROM playbacks b JOIN affected a ON a.media=b.media WHERE b.expires>now()
             AND NOT EXISTS(SELECT FROM playlist_items i WHERE i.media=b.media AND i.playlist=$1 AND i.usable) LIMIT 1")
            .bind(id).fetch_optional(&mut *tx).await?.is_some(){
            return Err(Error(409, "Retry after active playback finishes"));
        }
        playlists::reconcile(&mut tx).await?;
        super::storage::reconnect(&mut tx, t.owner, id).await?;
        sqlx::query("DROP TABLE pg_temp.affected")
            .execute(&mut *tx)
            .await?;
    }
    if !skipped {
        if targets.iter().any(|t| t.generation.is_none()) {
            sqlx::query("DELETE FROM refresh_buckets b USING playlists p WHERE p.generation=$1 AND p.id<>$2 AND p.id=b.playlist").bind(generation).bind(anchor).execute(&mut *tx).await?;
        }
        if prepared.is_empty() {
            manifest
                .publish(
                    &mut tx,
                    anchor.ok_or(INTERNAL)?,
                    service.catalog_revision,
                    &changes,
                )
                .await?;
        }
        sqlx::query("UPDATE playlists SET refresh_revision=$1 WHERE generation=$2 AND refresh_revision IS DISTINCT FROM $1").bind(service.catalog_revision).bind(generation).execute(&mut *tx).await?;
    }
    drop(write);
    let commit = timer(&metrics.commit);
    tx.commit().await?;
    drop(commit);
    if replace {
        metrics.generations.fetch_add(1, Relaxed);
    }
    metrics.shared.fetch_add(
        targets
            .iter()
            .filter(|t| t.id.is_none())
            .count()
            .saturating_sub(usize::from(old.is_none())) as u64,
        Relaxed,
    );
    if old.is_none() {
        metrics.added.fetch_add(feed.received as u64, Relaxed);
    } else if replace {
        metrics.rebuilt.fetch_add(feed.received as u64, Relaxed);
    } else {
        metrics.added.fetch_add(changes.added, Relaxed);
        metrics.modified.fetch_add(changes.modified, Relaxed);
        metrics.removed.fetch_add(changes.removed, Relaxed);
        metrics.unchanged.fetch_add(
            (feed.received as u64).saturating_sub(changes.modified + changes.added),
            Relaxed,
        );
    }
    Ok(())
}

pub(super) async fn alternates(
    db: &mut PgConnection,
    list: i32,
    generation: i32,
    keys: Option<&[Vec<u8>]>,
) -> ApiResult<()> {
    if !sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(SELECT FROM catalog_alternates WHERE generation=$1)",
    )
    .bind(generation)
    .fetch_one(&mut *db)
    .await?
    {
        return Ok(());
    }
    if keys.is_none() {
        sqlx::query("ANALYZE catalog_alternates")
            .execute(&mut *db)
            .await?;
    }
    if keys.is_none_or(|v| !v.is_empty()) {
        sqlx::query(include_str!("../sql/catalog-alternates.sql"))
            .bind(list)
            .bind(generation)
            .bind(keys)
            .persistent(false)
            .execute(&mut *db)
            .await?;
    }
    sqlx::query("ANALYZE affected").execute(&mut *db).await?;
    if sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT FROM affected OFFSET 250)")
        .fetch_one(&mut *db)
        .await?
    {
        // After the first bulk insert the planner can still estimate a
        // single row. Refresh join keys before choosing among categories.
        sqlx::query("ANALYZE lineup(playlist,media,kind,code),playlist_items(playlist,media,kind,usable),media(id)")
            .execute(&mut *db).await?;
        sqlx::query(include_str!("../sql/selection.sql"))
            .bind(list)
            .bind(["vod", "episode"])
            .persistent(false)
            .execute(db)
            .await?;
    } else {
        sqlx::query(include_str!("../sql/changed-selection.sql"))
            .bind(list)
            .persistent(false)
            .execute(db)
            .await?;
    }
    Ok(())
}

// Alternate memberships cannot be collapsed by identity. Replay the verified
// snapshot through the existing many-to-many publisher in the same transaction.
async fn duplicates(
    app: &Shared,
    service: &Service,
    targets: &[Target],
    feed: &mut Snapshot,
) -> ApiResult<()> {
    let changes = Changes {
        full: snapshot::ALL,
        ..Default::default()
    };
    let h = HeaderMap::new();
    for t in targets {
        let mut batch = Batch::managed(
            app,
            &h,
            t.owner,
            &t.upload,
            service.parts as u8,
            service.id,
            &service.kind,
        );
        feed.replay(
            app,
            std::slice::from_mut(&mut batch),
            &[&changes],
            service,
            &[t],
        )
        .await?;
        batch.finish().await?;
    }
    let _writer = app.imports.bulk().await;
    let mut tx = app.db.begin().await?;
    super::storage::flatten(&mut tx, &app.vault, Some(service.id), None, None).await?;
    for t in targets {
        let id = playlists::managed(
            &mut tx,
            service,
            t,
            playlists::Publication::Refresh(None, &changes, None),
        )
        .await?;
        sqlx::query("UPDATE playlists SET refresh_revision=NULL,refresh_counts=NULL,feed_validator=NULL WHERE id=$1").bind(id).execute(&mut *tx).await?;
        sqlx::query("DELETE FROM refresh_buckets WHERE playlist=$1")
            .bind(id)
            .execute(&mut *tx)
            .await?;
        sqlx::query("DROP TABLE pg_temp.affected,pg_temp.incoming_groups,pg_temp.incoming_shows")
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(())
}
