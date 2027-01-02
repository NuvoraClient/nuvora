use crate::{
    Shared,
    api::*,
    auth::scoped,
    ingest::{lock, owner, require_text},
    security::token,
};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{get, put},
};
use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

pub fn register(r: &mut Routes) {
    r.add("/api/playlists/{id}/guide", "put", put(import));
    r.add("/api/playlists/{id}/guide/{media}", "get", get(settings));
    r.add("/api/playlists/{id}/guide/{media}", "put", put(save));
    r.add("/api/guide/artwork", "get", get(artwork));
    r.add("/api/guide/groups", "get", get(groups));
    r.add("/api/guide/channels", "get", get(channels));
    r.add("/api/guide/search", "get", get(search));
}

const BAD_GUIDE: Error = Error(422, "Incomplete or invalid guide");
const STALE: Error = Error(409, "Review the playlist again");
const LAST: i64 = 253402300799;
fn valid(s: &str, max: usize) -> bool {
    !s.contains('\0') && s.encode_utf16().count() <= max
}
fn tag(owner: i32, id: i32, start: i64, channel: &str) -> String {
    format!("art:{}:", json!([owner, id, start, channel]))
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Programme {
    channel: String,
    start: i64,
    stop: i64,
    title: String,
    description: String,
    #[serde(default, deserialize_with = "optional")]
    artwork: Option<String>,
    #[serde(skip_deserializing)]
    art_key: Option<String>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct End {
    end: i32,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Import {
    revision: i32,
    #[serde(default)]
    keep_unmatched: bool,
}

struct Stage<'a> {
    app: &'a Shared,
    owner: i32,
    id: i32,
    upload: String,
    batch: Vec<Programme>,
    count: i32,
    done: bool,
}
impl Stage<'_> {
    async fn spill(&mut self, file: &mut tokio::fs::File) -> ApiResult<()> {
        use tokio::io::AsyncWriteExt;
        if !self.batch.is_empty() {
            let data = serde_json::to_string(&self.batch).map_err(|_| INTERNAL)?;
            file.write_all(self.app.vault.seal(&data)?.as_bytes())
                .await?;
            file.write_all(b"\n").await?;
            self.batch.clear();
        }
        Ok(())
    }
    async fn flush(&mut self) -> ApiResult<()> {
        if self.batch.is_empty() {
            return Ok(());
        }
        // These rows are already validated and typed. Avoid serializing
        // each batch back to JSON for PostgreSQL to parse a second time.
        let rows = &self.batch;
        sqlx::query(
            "INSERT INTO guide_stage(upload,channel,starts,ends,title,description,artwork,art_key)
             SELECT $1,channel,starts,ends,title,description,artwork,decode(art_key,'hex')
             FROM unnest($2::text[],$3::bigint[],$4::bigint[],$5::text[],$6::text[],$7::text[],$8::text[])
               AS x(channel,starts,ends,title,description,artwork,art_key)
             ON CONFLICT DO NOTHING",
        )
            .bind(&self.upload)
            .bind(rows.iter().map(|r| r.channel.as_str()).collect::<Vec<_>>())
            .bind(rows.iter().map(|r| r.start).collect::<Vec<_>>())
            .bind(rows.iter().map(|r| r.stop).collect::<Vec<_>>())
            .bind(rows.iter().map(|r| r.title.as_str()).collect::<Vec<_>>())
            .bind(rows.iter().map(|r| r.description.as_str()).collect::<Vec<_>>())
            .bind(rows.iter().map(|r| r.artwork.as_deref()).collect::<Vec<_>>())
            .bind(rows.iter().map(|r| r.art_key.as_deref()).collect::<Vec<_>>())
            .execute(&self.app.db)
            .await?;
        self.batch.clear();
        Ok(())
    }
    async fn record(&mut self, bytes: &[u8]) -> ApiResult<()> {
        if self.done
            || std::str::from_utf8(bytes)
                .map_err(|_| BAD_GUIDE)?
                .encode_utf16()
                .count()
                > 8192
        {
            return Err(BAD_GUIDE);
        }
        let mut row = match serde_json::from_slice::<Programme>(bytes) {
            Ok(row) => row,
            Err(_) => {
                let marker: End = serde_json::from_slice(bytes).map_err(|_| BAD_GUIDE)?;
                if marker.end != self.count || marker.end <= 0 {
                    return Err(BAD_GUIDE);
                }
                self.done = true;
                return Ok(());
            }
        };
        if row.start < 0
            || row.stop > LAST
            || row.stop <= row.start
            || row.stop - row.start > 604800
            || row.channel.trim().is_empty()
            || row.title.trim().is_empty()
            || !valid(&row.channel, 256)
            || !valid(&row.title, 256)
            || !valid(&row.description, 512)
        {
            return Err(BAD_GUIDE);
        }
        if let Some(raw) = row.artwork.take() {
            if !valid(&raw, 2048) {
                return Err(BAD_GUIDE);
            }
            if let Some(url) = nuvora_iptv::direct(&raw)
                && url.scheme() == "https"
                && url.port() != Some(0)
                && !raw.contains('#')
                && url.as_str().len() <= 2048
            {
                row.art_key = Some(crate::security::digest(url.as_str()));
                row.artwork =
                    Some(self.app.vault.seal(
                        &(tag(self.owner, self.id, row.start, &row.channel) + url.as_str()),
                    )?);
            }
        }
        self.count += 1;
        self.batch.push(row);
        if self.batch.len() == 500 {
            self.flush().await?
        }
        Ok(())
    }
    async fn receive(&mut self, body: axum::body::Body) -> ApiResult<()> {
        let mut stream = body.into_data_stream();
        let mut size = 0;
        let mut line = Vec::new();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|_| BAD_GUIDE)?;
            size += chunk.len();
            if size > 512 * 1024 * 1024 {
                return Err(Error(413, "Playlist exceeds 512 MiB"));
            }
            for part in chunk.split_inclusive(|b| *b == b'\n') {
                if line.len() + part.len() > 32769 {
                    return Err(BAD_GUIDE);
                }
                line.extend_from_slice(part);
                if part.ends_with(b"\n") {
                    line.pop();
                    self.record(&line).await?;
                    line.clear();
                }
            }
        }
        if !line.is_empty() || !self.done {
            return Err(BAD_GUIDE);
        }
        self.flush().await
    }
    async fn publish(&self, h: &HeaderMap, q: Import) -> ApiResult<Value> {
        let mut tx = self.app.db.begin().await?;
        lock(&mut tx, self.owner, h).await?;
        sqlx::query("UPDATE playlists SET revision=revision+1,guide_digest=NULL WHERE id=$1 AND owner=$2 AND revision=$3 RETURNING id")
            .bind(self.id).bind(self.owner).bind(q.revision).fetch_optional(&mut *tx).await?.ok_or(STALE)?;
        let processed = publish_guide(&mut tx, self.id, &self.upload, q.keep_unmatched).await?;
        if processed == 0 {
            return Err(Error(422, "No matching guide entries"));
        }
        tx.commit().await?;
        Ok(json!({"processed":processed,"skipped":self.count-processed}))
    }
}

// Both writers already hold the playlist revision lock. For a new guide
// the staging primary key and distinct eligible channels guarantee unique
// rows, so the initial insert needs neither a diff nor conflict probes.
async fn publish_guide(
    db: &mut sqlx::PgConnection,
    list: i32,
    upload: &str,
    keep_unmatched: bool,
) -> ApiResult<i32> {
    let existing =
        sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT FROM programmes WHERE playlist=$1)")
            .bind(list)
            .fetch_one(&mut *db)
            .await?;
    if !existing {
        let rows = sqlx::query(concat!(
            include_str!("sql/guide-accepted.sql"),
            "INSERT INTO programmes(playlist,channel,starts,ends,title,description,artwork,art_key)
             SELECT $1,a.* FROM accepted a"
        ))
        .bind(list)
        .bind(upload)
        .bind(keep_unmatched)
        .execute(db)
        .await?;
        return i32::try_from(rows.rows_affected()).map_err(|_| INTERNAL);
    }
    Ok(sqlx::query_scalar(concat!(
        include_str!("sql/guide-accepted.sql"),
        include_str!("sql/guide-publish.sql")
    ))
    .bind(list)
    .bind(upload)
    .bind(keep_unmatched)
    .fetch_one(db)
    .await?)
}

async fn import(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Query(q): Query<Import>,
    body: axum::body::Body,
) -> ApiResult {
    let owner = owner(&app, &h).await?;
    if id <= 0 || q.revision <= 0 {
        return Err(INVALID);
    }
    sqlx::query("SELECT 1 FROM playlists WHERE id=$1 AND owner=$2 AND revision=$3")
        .bind(id)
        .bind(owner)
        .bind(q.revision)
        .fetch_optional(&app.db)
        .await?
        .ok_or(STALE)?;
    require_text(&h)?;
    sqlx::query("DELETE FROM guide_stage WHERE expires<=now()")
        .execute(&app.db)
        .await?;
    let mut stage = Stage {
        app: &app,
        owner,
        id,
        upload: token(),
        batch: Vec::with_capacity(500),
        done: false,
        count: 0,
    };
    let result = match stage.receive(body).await {
        Ok(()) => stage.publish(&h, q).await,
        Err(e) => Err(e),
    };
    sqlx::query("DELETE FROM guide_stage WHERE upload=$1")
        .bind(stage.upload)
        .execute(&app.db)
        .await?;
    Ok(Json(result?).into_response())
}

#[derive(Deserialize, Default)]
#[serde(default, deny_unknown_fields)]
struct Ids {
    after: String,
    q: String,
}
async fn settings(
    State(app): State<Shared>,
    h: HeaderMap,
    Path((id, media)): Path<(i32, i32)>,
    Query(q): Query<Ids>,
) -> ApiResult {
    if id <= 0 || media <= 0 || !valid(&q.after, 256) || !valid(&q.q, 256) {
        return Err(INVALID);
    }
    let owner = owner(&app, &h).await?;
    let mut result = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/guide-settings.sql"),
        ") t"
    ))
    .bind(id)
    .bind(owner)
    .bind(media)
    .fetch_optional(&app.db)
    .await?
    .ok_or(Error(404, "Live channel not found"))?;
    let mut ids = sqlx::query_scalar::<_, String>(include_str!("sql/guide-ids.sql"))
        .bind(id)
        .bind(owner)
        .bind(q.after)
        .bind(q.q)
        .fetch_all(&app.db)
        .await?;
    result["more"] = json!(ids.len() > 50);
    ids.truncate(50);
    result["ids"] = json!(ids);
    Ok(Json(result).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Change {
    revision: i32,
    minutes: i32,
    #[serde(deserialize_with = "crate::channels::nullable")]
    channel: Option<String>,
}
async fn save(
    State(app): State<Shared>,
    h: HeaderMap,
    Path((id, media)): Path<(i32, i32)>,
    Body(q): Body<Change>,
) -> ApiResult {
    if id <= 0 || media <= 0 || q.revision <= 0 || !(-1440..=1440).contains(&q.minutes) {
        return Err(INVALID);
    }
    if q.channel
        .as_ref()
        .is_some_and(|s| s.trim().is_empty() || !valid(s, 256))
    {
        return Err(Error(400, "Invalid guide channel ID"));
    }
    let owner = owner(&app, &h).await?;
    let mut tx = app.db.begin().await?;
    lock(&mut tx, owner, &h).await?;
    let revision: i32 = sqlx::query_scalar(include_str!("sql/guide-revise.sql"))
        .bind(id)
        .bind(owner)
        .bind(q.revision)
        .bind(media)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(Error(409, "Review the channel again"))?;
    if q.channel.is_none() && q.minutes == 0 {
        sqlx::query("DELETE FROM guide_settings WHERE playlist=$1 AND media=$2")
            .bind(id)
            .bind(media)
            .execute(&mut *tx)
            .await?;
    } else {
        sqlx::query(include_str!("sql/guide-save.sql"))
            .bind(id)
            .bind(media)
            .bind(q.channel)
            .bind(q.minutes)
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(Json(json!({"revision":revision})).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Art {
    media: i32,
    playlist: Option<i32>,
    start: i64,
    library: Option<String>,
}
async fn artwork(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Art>) -> ApiResult {
    if q.media <= 0
        || q.playlist.is_some_and(|id| id <= 0)
        || !(-86400..=LAST + 86400).contains(&q.start)
        || !matches!(q.library.as_deref(), None | Some("1"))
    {
        return Err(INVALID);
    }
    let owner = scoped(&app, &h).await?.0;
    let unavailable = || Error(404, "Programme artwork unavailable");
    let (list,channel,starts,stop,title,cipher)=sqlx::query_as::<_,(i32,String,i64,i64,String,Option<String>)>(concat!(include_str!("sql/guide-source.sql"),
        "SELECT g.playlist,g.channel,g.starts,g.ends+s.delta,g.title,g.artwork FROM source s JOIN programmes g ON g.playlist=s.playlist AND g.channel=s.channel WHERE g.starts=$3::bigint-s.delta"))
        .bind(owner).bind(q.media).bind(q.start).bind(q.playlist).fetch_optional(&app.db).await?.ok_or_else(unavailable)?;
    let url = if q.library.is_some() {
        let matches = sqlx::query_as::<_, (i32, String)>(include_str!("sql/guide-poster.sql"))
            .bind(owner)
            .bind(&title)
            .fetch_all(&app.db)
            .await?;
        if matches.len() == 1 {
            crate::art::issue(&app, &h, matches[0].0, &matches[0].1)?
        } else {
            None
        }
    } else {
        let cipher = cipher.ok_or_else(unavailable)?;
        let value = app.vault.open(&cipher)?;
        if value.starts_with("managed-art:") {
            crate::art::issue(&app, &h, list, &cipher)?
        } else {
            Some(
                value
                    .strip_prefix(&tag(owner, list, starts, &channel))
                    .ok_or_else(unavailable)?
                    .to_owned(),
            )
        }
    };
    Ok(Json(json!({"title":title,"stop":stop,"url":url})).into_response())
}
#[derive(Deserialize, Default)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Groups {
    playlist: Option<i32>,
    #[serde(default)]
    favorites: bool,
    after_group: Option<String>,
    #[serde(default)]
    q: String,
}
async fn groups(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Groups>) -> ApiResult {
    if q.playlist.is_some_and(|n| n <= 0)
        || !valid(&q.q, 120)
        || q.after_group.as_ref().is_some_and(|s| !valid(s, 256))
    {
        return Err(INVALID);
    }
    let owner = scoped(&app, &h).await?.0;
    let channels = if q.favorites {
        include_str!("sql/guide-favorites.sql")
    } else {
        include_str!("sql/guide-categories.sql")
    };
    let sql = include_str!("sql/guide-groups.sql").replace("{channels}", channels);
    let mut rows = sqlx::query_scalar::<_, String>(&sql)
        .bind(owner)
        .bind(q.playlist)
        .bind(q.after_group)
        .bind(q.q)
        .fetch_all(&app.db)
        .await?;
    let more = rows.len() > 50;
    rows.truncate(50);
    Ok(Json(json!({"groups":rows,"more":more})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Search {
    playlist: Option<i32>,
    #[serde(default)]
    favorites: bool,
    custom_group: Option<i32>,
    group: Option<String>,
    q: String,
    after: Option<i32>,
    after_channel: Option<i32>,
    after_start: Option<i64>,
}
impl Search {
    fn check(&self) -> ApiResult<()> {
        if self.playlist.is_some_and(|v| v <= 0)
            || self.custom_group.is_some_and(|v| v <= 0)
            || self.group.as_ref().is_some_and(|s| !valid(s, 256))
            || self.q.is_empty()
            || !valid(&self.q, 120)
        {
            return Err(INVALID);
        }
        Ok(())
    }
}
fn results(mut items: Vec<Value>) -> ApiResult {
    let more = items.len() > 50;
    items.truncate(50);
    Ok(Json(json!({"items":items,"more":more})).into_response())
}
async fn channels(
    State(app): State<Shared>,
    h: HeaderMap,
    Query(mut q): Query<Search>,
) -> ApiResult {
    q.q = q.q.trim().to_owned();
    q.check()?;
    if q.after_start.is_some() || q.after_channel.is_some() || q.after.is_some_and(|n| n < 0) {
        return Err(INVALID);
    }
    let owner = scoped(&app, &h).await?.0;
    let all = "(SELECT * FROM media WHERE $3::int IS NULL) all_media";
    let sources: &[&str] = if q.playlist.is_some() {
        &crate::library::PLAYLIST_SEARCH
    } else {
        &[all]
    };
    let edited = if q.playlist.is_some() {
        crate::library::source(true, false)
    } else {
        all.into()
    };
    let filter = format!("owner=$1 AND visible AND kind='live' AND id>$7 AND {}
        AND (NOT $4::boolean OR favorite) AND ($5::text IS NULL OR category=$5)
        AND ($6::int IS NULL OR id IN (SELECT cm.media FROM channel_group_members cm JOIN channel_groups cg ON cg.id=cm.group_id WHERE cg.owner=$1 AND cg.id=$6))",crate::library::SHOWN);
    let originals = sources
        .iter()
        .map(|s| {
            format!(
                "(SELECT id,{title} AS channel FROM {s}
         WHERE {filter} AND lower(title) LIKE lower($2) ESCAPE '!'
         ORDER BY id LIMIT (SELECT 51))",
                title = crate::library::TITLE
            )
        })
        .collect::<Vec<_>>()
        .join(" UNION ALL ");
    let sql = include_str!("sql/guide-channels.sql")
        .replace("{originals}", &originals)
        .replace("{edited}", &edited)
        .replace("{title}", crate::library::TITLE)
        .replace("{filter}", &filter);
    results(
        sqlx::query_scalar::<_, Value>(&sql)
            .persistent(false)
            .bind(owner)
            .bind(crate::library::pattern(&q.q))
            .bind(q.playlist)
            .bind(q.favorites)
            .bind(q.group)
            .bind(q.custom_group)
            .bind(q.after.unwrap_or_default())
            .fetch_all(&app.db)
            .await?,
    )
}
async fn search(State(app): State<Shared>, h: HeaderMap, Query(q): Query<Search>) -> ApiResult {
    q.check()?;
    if q.after.is_some()
        || q.after_start.is_some_and(|v| !(0..=LAST).contains(&v))
        || q.after_channel.is_some_and(|n| n <= 0)
    {
        return Err(INVALID);
    }
    let owner = scoped(&app, &h).await?.0;
    static WORDS: std::sync::LazyLock<regex::Regex> =
        std::sync::LazyLock::new(|| regex::Regex::new(r"[\p{L}\p{N}]+").unwrap());
    let words: Vec<_> = WORDS
        .find_iter(&q.q)
        .map(|v| format!("{}:*", v.as_str()))
        .collect();
    if words.is_empty() || q.after_start.is_some() != q.after_channel.is_some() {
        return Err(Error(400, "Enter a programme title and a valid cursor"));
    }
    let query = words.join(" & ");
    let mut tx = app.db.begin().await?;
    // JIT compilation can dominate these short, parameterized page probes.
    sqlx::query("SET LOCAL jit=off").execute(&mut *tx).await?;
    // Probe bounded prefixes before the full-text join for frequent titles.
    let mut extend = false;
    for (enabled, sql, window) in [
        (true, include_str!("sql/guide-ties.sql"), 0),
        (words.len() == 1, include_str!("sql/guide-heads.sql"), 0),
        (
            q.after_start.is_some(),
            include_str!("sql/guide-window.sql"),
            3600,
        ),
        (
            q.after_start.is_some(),
            include_str!("sql/guide-window.sql"),
            21600,
        ),
        (true, include_str!("sql/guide-search.sql"), -1),
    ] {
        // A six-hour scan only pays off when the first hour nearly
        // supplies a page at that density. Sparse matches use the GIN index.
        if !enabled || (window == 21600 && !extend) {
            continue;
        }
        let full = window < 0;
        if window != 0 {
            sqlx::query("SET LOCAL enable_nestloop = off")
                .execute(&mut *tx)
                .await?;
        }
        let sql = sql.replace("{seconds}", &window.to_string());
        let sql = format!(
            "SELECT row_to_json(t) FROM ({} {sql}) t",
            include_str!("sql/guide-candidates.sql")
        );
        let rows = sqlx::query_scalar::<_, Value>(&sql)
            .bind(owner)
            .bind(&query)
            .bind(q.playlist)
            .bind(q.favorites)
            .bind(&q.group)
            .bind(q.custom_group)
            .bind(q.after_start)
            .bind(q.after_channel)
            .persistent(false)
            .fetch_all(&mut *tx)
            .await?;
        extend = window == 3600 && rows.len() >= 9;
        if full || rows.len() == 51 {
            tx.commit().await?;
            return results(rows);
        }
    }
    Err(INTERNAL)
}

// A provider guide is parsed once and committed for all assigned playlists together.
pub async fn managed(
    app: &Shared,
    connection: i32,
    owners: &[i32],
    provider: &nuvora_providers::transport::Provider,
    url: &url::Url,
) -> ApiResult<()> {
    let lists=sqlx::query_as::<_,(i32,i32,i32)>("SELECT owner,id,revision FROM playlists WHERE connection=$1 AND owner=ANY($2::int[]) ORDER BY owner")
        .bind(connection).bind(owners).fetch_all(&app.db).await?;
    let Some(&(owner, id, _)) = lists.first() else {
        return Ok(());
    };
    sqlx::query("DELETE FROM guide_stage WHERE expires<=now()")
        .execute(&app.db)
        .await?;
    let mut stage = Stage {
        app,
        owner,
        id,
        upload: token(),
        batch: Vec::with_capacity(500),
        count: 0,
        done: false,
    };
    // Hash the complete validated stream before touching the database.
    // Spill only authenticated ciphertext, independent of provider chunk sizes.
    use sha2::{Digest, Sha256};
    use tokio::io::{AsyncBufReadExt, AsyncSeekExt};
    let mut spool = tokio::fs::File::from_std(tempfile::tempfile_in(&app.home)?);
    let mut hash = Sha256::new();
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(600);
    let result=tokio::time::timeout_at(deadline,async{
        let input=nuvora_providers::feeds::feed(provider,url).await.map_err(|_|Error(502,"Refresh failed. Check credentials, endpoint and network access."))?;
        let mut rows=std::pin::pin!(nuvora_iptv::xmltv::parse(input));
        let malformed=||Error(502,"The XMLTV guide is empty or malformed.");
        while let Some(row)=rows.next().await{
            let row=row.map_err(|err|match err.to_string().as_str(){
                "DTD disabled"=>Error(502,"The guide contains an unsupported document type."),
                "Guide too large"=>Error(502,"The XMLTV guide exceeded 512 MiB."),
                _=>malformed()
            })?;
            if row.stop>LAST{return Err(malformed())}
            let image=row.artwork.as_deref().and_then(nuvora_iptv::direct);
            let art_key=image.as_ref().map(|url|crate::security::digest(url.as_str()));
            let mut programme=Programme{channel:row.channel,title:row.title,description:row.description,start:row.start,stop:row.stop,artwork:None,art_key};
            hash.update(serde_json::to_vec(&programme).map_err(|_|INTERNAL)?);
            programme.artwork=image.map(|url|app.vault.seal(&format!("managed-art:{url}"))).transpose()?;
            stage.batch.push(programme);
            stage.count+=1;
            if stage.batch.len()>=500{stage.spill(&mut spool).await?;}
        }
        if stage.count==0{return Err(BAD_GUIDE)}
        stage.spill(&mut spool).await?;
        let digest=hash.finalize().to_vec();
        let ids=lists.iter().map(|r|r.1).collect::<Vec<_>>();
        let skip=sqlx::query_scalar::<_,bool>("SELECT count(*)=cardinality($1::int[]) AND bool_and((guide_digest=$2 AND guide_lineup=sha256(convert_to(catalog_digest[1],'UTF8'))) IS TRUE) FROM playlists WHERE id=ANY($1)")
            .bind(&ids).bind(&digest).fetch_one(&app.db).await?;
        if !skip {
            spool.rewind().await?;
            let mut lines=tokio::io::BufReader::new(&mut spool).lines();
            while let Some(line)=lines.next_line().await? {
                let data=app.vault.open(&line)?;
                sqlx::query(include_str!("sql/guide-stage.sql")).bind(&stage.upload)
                    .bind(serde_json::from_str::<Value>(&data).map_err(|_|INTERNAL)?).execute(&app.db).await?;
                app.imports.pace(app).await;
            }
        }
        let mut tx=app.db.begin().await?;
        for (profile,list,revision) in lists{
            // A dropped SQL future does not stop an executing PostgreSQL statement.
            // Bound both lock acquisition and publication by the remaining budget.
            guide_timeout(&mut tx, deadline).await?;
            // Serialize writers without blocking the foreign keys on new sessions.
            sqlx::query("SELECT id FROM profiles WHERE id=$1 FOR NO KEY UPDATE").bind(profile).fetch_optional(&mut *tx).await?.ok_or(STALE)?;
            sqlx::query("UPDATE playlists SET revision=revision+1 WHERE id=$1 AND owner=$2 AND revision=$3 AND connection=$4 RETURNING id")
                .bind(list).bind(profile).bind(revision).bind(connection).fetch_optional(&mut *tx).await?.ok_or(STALE)?;

            if skip{continue}
            sqlx::query("UPDATE playlists SET guide_digest=$2,guide_lineup=sha256(convert_to(catalog_digest[1],'UTF8')) WHERE id=$1")
                .bind(list).bind(&digest).execute(&mut *tx).await?;
            guide_timeout(&mut tx, deadline).await?;
            let count=publish_guide(&mut tx, list, &stage.upload, false).await?;
            if count==0{return Err(Error(422,"No matching guide entries"))}
        }
        tx.commit().await?;
        if skip{app.imports.guide_skips.fetch_add(1,std::sync::atomic::Ordering::Relaxed);}
        Ok(())
    }).await.unwrap_or(Err(Error(502,"Refresh failed. Check credentials, endpoint and network access.")));
    sqlx::query("DELETE FROM guide_stage WHERE upload=$1")
        .bind(&stage.upload)
        .execute(&app.db)
        .await?;
    result
}

async fn guide_timeout(
    db: &mut sqlx::PgConnection,
    deadline: tokio::time::Instant,
) -> ApiResult<()> {
    // PostgreSQL treats a zero timeout as unlimited.
    let ms = deadline
        .saturating_duration_since(tokio::time::Instant::now())
        .as_millis()
        .max(1);
    sqlx::query("SELECT set_config('statement_timeout',$1,true)")
        .bind(ms.to_string())
        .execute(db)
        .await?;
    Ok(())
}
