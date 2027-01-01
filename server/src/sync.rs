use crate::{
    Shared,
    api::*,
    auth::{access, admin, scoped},
    security::digest,
};
use axum::{
    Json,
    extract::{DefaultBodyLimit, MatchedPath, Path, Query, State},
    http::HeaderMap,
    response::IntoResponse,
    routing::{get, post, put},
};
use nuvora_core::sync::{portable, uuid, valid_record};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sqlx::{PgConnection, Postgres, Transaction};
use std::collections::HashSet;
use uuid::Uuid;

pub fn register(r: &mut Routes) {
    r.add("/api/sync/snapshot", "get", get(read));
    r.add("/api/sync/changes", "get", get(read));
    r.add(
        "/api/sync/push",
        "post",
        post(push).layer(DefaultBodyLimit::max(524288)),
    );
    r.add("/api/sync/lease", "post", post(lease));
    r.add("/api/sync/devices", "get", get(devices));
    r.add("/api/users/{id}/sync", "get", get(locks));
    r.add("/api/users/{id}/sync", "put", put(set_lock));
}
const RELOAD: Error = Error(409, "Reload snapshot");
const INVALID_EDIT: Error = Error(400, "Invalid sync edit");
struct Session {
    tx: Transaction<'static, Postgres>,
    owner: i32,
    device: i32,
    locked: bool,
    sources: bool,
    settings: bool,
}
impl Session {
    async fn begin(app: &Shared, h: &HeaderMap, reading: bool) -> ApiResult<Self> {
        let owner = scoped(app, h).await?.0;
        let mut tx = app.db.begin().await?;
        let (theme, sources, settings, device) =
            sqlx::query_as::<_, (Option<String>, bool, bool, i32)>(if reading {
                // Reads change only this device's timestamp. Keep its grant
                // stable and allow unrelated imports to lock the profile.
                concat!(
                    include_str!("sql/sync-authorize.sql"),
                    " FOR UPDATE OF s FOR SHARE OF x"
                )
            } else {
                concat!(
                    include_str!("sql/sync-authorize.sql"),
                    " FOR UPDATE OF p,s,x"
                )
            })
            .bind(owner)
            .bind(access(h))
            .fetch_optional(&mut *tx)
            .await?
            .ok_or(SIGN_IN)?;
        Ok(Self {
            tx,
            owner,
            device,
            locked: theme.is_some(),
            sources,
            settings,
        })
    }
    async fn head(&mut self) -> ApiResult<(Uuid, i32)> {
        sqlx::query("INSERT INTO sync_state(owner) VALUES($1) ON CONFLICT DO NOTHING")
            .bind(self.owner)
            .execute(&mut *self.tx)
            .await?;
        Ok(
            sqlx::query_as("SELECT epoch,cursor FROM sync_state WHERE owner=$1 FOR UPDATE")
                .bind(self.owner)
                .fetch_one(&mut *self.tx)
                .await?,
        )
    }
    async fn finish(self, result: Value) -> ApiResult {
        self.tx.commit().await?;
        Ok(Json(result).into_response())
    }
}
pub async fn effective(conn: &mut PgConnection, owner: i32) -> ApiResult<(Value, Value)> {
    sqlx::query_as(include_str!("sql/settings-policy.sql"))
        .bind(owner)
        .fetch_optional(conn)
        .await?
        .ok_or(Error(404, "Unknown profile"))
}
#[derive(Deserialize)]
struct Cursor {
    #[serde(default)]
    after: i64,
    epoch: Option<String>,
}
async fn read(
    State(app): State<Shared>,
    h: HeaderMap,
    path: MatchedPath,
    Query(q): Query<Cursor>,
) -> ApiResult {
    if q.after < 0 || q.epoch.as_deref().is_some_and(|v| !uuid(v)) {
        return Err(Error(400, "Invalid synchronization cursor"));
    }
    let mut s = Session::begin(&app, &h, true).await?;
    // Concurrent snapshots can share an epoch lock. Only the initial
    // request for a new profile needs to create its sync state.
    let (epoch, mut cursor) =
        match sqlx::query_as("SELECT epoch,cursor FROM sync_state WHERE owner=$1 FOR SHARE")
            .bind(s.owner)
            .fetch_optional(&mut *s.tx)
            .await?
        {
            Some(head) => head,
            None => s.head().await?,
        };
    if q.after > i64::from(cursor)
        || (path.as_str().ends_with("/changes") && q.epoch != Some(epoch.to_string()))
    {
        return Err(RELOAD);
    }
    let mut records=sqlx::query_scalar::<_,Value>("SELECT row_to_json(r) FROM (SELECT name,data AS value,revision FROM sync_records WHERE owner=$1 AND revision>$2 ORDER BY revision LIMIT 51) r").bind(s.owner).bind(q.after as i32).fetch_all(&mut *s.tx).await?;
    let version = crate::connections::schedule_version(&h);
    if version < 3 {
        for row in &mut records {
            if row["name"]
                .as_str()
                .is_some_and(|n| n.starts_with("refresh:"))
            {
                crate::connections::legacy(&mut row["value"], true, version);
            }
        }
    }
    let more = records.len() > 50;
    if more {
        records.pop();
        cursor = records[49]["revision"].as_i64().ok_or(INTERNAL)? as i32;
    }
    sqlx::query("UPDATE sessions SET synced=now() WHERE id=$1")
        .bind(s.device)
        .execute(&mut *s.tx)
        .await?;
    let (defaults, locks) = effective(&mut s.tx, s.owner).await?;
    s.finish(json!({"epoch":epoch.to_string(),"syncVersion":8,"cursor":cursor,"records":records,"more":more,"defaults":defaults,"locks":locks})).await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Batch {
    #[serde(default, deserialize_with = "optional")]
    writer: Option<String>,
    #[serde(default, deserialize_with = "optional")]
    sequence: Option<i32>,
    epoch: String,
    edits: Vec<Edit>,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Edit {
    id: String,
    name: String,
    base: i64,
    value: Value,
    #[serde(
        default,
        deserialize_with = "optional",
        skip_serializing_if = "Option::is_none"
    )]
    seed: Option<bool>,
}
// Beta 4 fingerprints Zod's parsed field order, including nested ECMAScript
// array-index property ordering and the shortest JS number representation.
fn js(value: &Value, out: &mut String) {
    match value {
        Value::Number(n) => out.push_str(ryu_js::Buffer::new().format(n.as_f64().unwrap())),
        Value::Array(a) => {
            out.push('[');
            for (i, v) in a.iter().enumerate() {
                if i > 0 {
                    out.push(',')
                }
                js(v, out)
            }
            out.push(']');
        }
        Value::Object(o) => {
            let mut entries: Vec<_> = o.iter().collect();
            entries.sort_by_key(|(k, _)| {
                k.parse::<u32>()
                    .ok()
                    .filter(|n| n.to_string() == **k)
                    .unwrap_or(u32::MAX)
            });
            out.push('{');
            for (i, (k, v)) in entries.into_iter().enumerate() {
                if i > 0 {
                    out.push(',')
                }
                out.push_str(&serde_json::to_string(k).unwrap());
                out.push(':');
                js(v, out)
            }
            out.push('}');
        }
        _ => out.push_str(&value.to_string()),
    }
}
fn fingerprint(edits: &[Edit]) -> String {
    let mut encoded = String::new();
    js(&json!(edits), &mut encoded);
    digest(&encoded)
}
async fn push(State(app): State<Shared>, h: HeaderMap, Body(body): Body<Value>) -> ApiResult {
    let input: Batch = serde_json::from_value(body).map_err(|_| INVALID_EDIT)?;
    let mut ids = HashSet::new();
    if !uuid(&input.epoch)
        || !(1..=50).contains(&input.edits.len())
        || input.writer.is_some() != input.sequence.is_some()
        || input.sequence.is_some_and(|n| n <= 0)
        || input.writer.as_deref().is_some_and(|v| !uuid(v))
        || input.edits.iter().any(|e| {
            !uuid(&e.id)
                || e.name.encode_utf16().count() > 160
                || !(0..=9007199254740991).contains(&e.base)
                || (input.writer.is_some() && !ids.insert(&e.id))
        })
    {
        return Err(INVALID_EDIT);
    }
    let mut s = Session::begin(&app, &h, false).await?;
    let (epoch, mut cursor) = s.head().await?;
    if epoch.to_string() != input.epoch {
        return Err(RELOAD);
    }
    let writer = if let (Some(writer), Some(seq)) = (input.writer, input.sequence) {
        let writer = Uuid::parse_str(&writer).map_err(|_| INVALID_EDIT)?;
        let fp = fingerprint(&input.edits);
        let last=sqlx::query_as::<_,(i32,String,Value)>("SELECT sequence,fingerprint,results FROM sync_writers WHERE owner=$1 AND epoch=$2 AND writer=$3")
            .bind(s.owner).bind(epoch).bind(writer).fetch_optional(&mut *s.tx).await?;
        let mut previous = 0;
        if let Some((number, old, results)) = last {
            if seq == number && fp == old {
                return s.finish(json!({"results":results})).await;
            }
            previous = number;
        }
        if seq - 1 != previous {
            return Err(Error(409, "Unexpected sync batch sequence"));
        }
        Some((writer, seq, fp))
    } else {
        None
    };
    if input.edits.iter().any(|e| !valid_record(&e.name, &e.value)) {
        return Err(Error(
            if writer.is_some() { 422 } else { 400 },
            "Invalid sync edit",
        ));
    }
    let (_, locks) = effective(&mut s.tx, s.owner).await?;
    let mut results = Vec::new();
    for e in input.edits {
        let operation = Uuid::parse_str(&e.id).map_err(|_| INVALID_EDIT)?;
        if writer.is_none()
            && let Some(seen) = sqlx::query_scalar::<_, Value>(
                "SELECT result FROM sync_receipts WHERE owner=$1 AND operation=$2",
            )
            .bind(s.owner)
            .bind(operation)
            .fetch_optional(&mut *s.tx)
            .await?
        {
            results.push(seen);
            continue;
        }
        let result = s
            .apply(
                &e,
                &locks,
                &mut cursor,
                crate::connections::schedule_version(&h),
            )
            .await?;
        if writer.is_none() {
            sqlx::query("INSERT INTO sync_receipts(owner,operation,result) VALUES($1,$2,$3)")
                .bind(s.owner)
                .bind(operation)
                .bind(&result)
                .execute(&mut *s.tx)
                .await?;
        }
        results.push(result);
    }
    if let Some((writer, seq, fp)) = writer {
        sqlx::query(include_str!("sql/sync-writer.sql"))
            .bind(s.owner)
            .bind(epoch)
            .bind(writer)
            .bind(seq)
            .bind(fp)
            .bind(sqlx::types::Json(&results))
            .execute(&mut *s.tx)
            .await?;
    }
    sqlx::query("UPDATE sync_state SET cursor=$1 WHERE owner=$2")
        .bind(cursor)
        .bind(s.owner)
        .execute(&mut *s.tx)
        .await?;
    s.finish(json!({"results":results})).await
}

impl Session {
    async fn apply(
        &mut self,
        e: &Edit,
        locks: &Value,
        cursor: &mut i32,
        version: u8,
    ) -> ApiResult<Value> {
        let owner = self.owner;
        let name = e.name.as_str();
        let value = &e.value;
        let old = sqlx::query_as::<_, (i32, bool)>(
            "SELECT revision,data IS NULL FROM sync_records WHERE owner=$1 AND name=$2",
        )
        .bind(owner)
        .bind(name)
        .fetch_optional(&mut *self.tx)
        .await?;
        let (mut revision, deleted) = old.unwrap_or_default();
        let (kind, key) = name.split_once(':').unwrap_or((name, ""));
        let personal = matches!(
            kind,
            "watch"
                | "episode"
                | "dismissed"
                | "pick"
                | "collection"
                | "favorite"
                | "progress"
                | "providers"
                | "vault"
                | "refresh"
        );
        let mut locked = (!self.sources && matches!(kind, "providers" | "vault" | "refresh"))
            || (!self.settings && !personal)
            || locks.get(name).is_some()
            || (kind == "theme" && self.locked);
        if !locked && kind == "refresh" {
            locked = sqlx::query("SELECT 1 FROM playlists WHERE id=$1 AND owner=$2")
                .bind(key.parse::<i32>().map_err(|_| INVALID_EDIT)?)
                .bind(owner)
                .fetch_optional(&mut *self.tx)
                .await?
                .is_none();
            if version < 3 && !locked && old.is_some() {
                let previous:Value=sqlx::query_scalar("SELECT coalesce(data,'null'::jsonb) FROM sync_records WHERE owner=$1 AND name=$2")
                    .bind(owner).bind(name).fetch_one(&mut *self.tx).await?;
                locked = crate::connections::unsupported(&previous, version);
            }
        }
        let compare = deleted
            || matches!(kind, "vault" | "watch" | "episode" | "dismissed")
            || (kind == "collection" && value.is_null());
        let mut status = "ok";
        if locked {
            status = "locked"
        } else if old.is_some() && e.seed == Some(true)
            || compare && e.base != i64::from(revision)
            || kind == "pick"
                && !key.starts_with("watchlist:")
                && !value.is_null()
                && sqlx::query(
                    "SELECT 1 FROM sync_records WHERE owner=$1 AND name=$2 AND data IS NOT NULL",
                )
                .bind(owner)
                .bind(format!("collection:{}", key.split(':').next().unwrap()))
                .fetch_optional(&mut *self.tx)
                .await?
                .is_none()
        {
            status = "stale"
        } else if matches!(kind, "favorite" | "progress") {
            let media = key.parse::<i32>().map_err(|_| INVALID_EDIT)?;
            sqlx::query("SELECT catalog_pin($1,$2)")
                .bind(owner)
                .bind(media)
                .execute(&mut *self.tx)
                .await?;
            if let Some(fav) = value.as_bool() {
                if sqlx::query("UPDATE current_media SET favorite=$1 WHERE id=$2 AND owner=$3 AND visible RETURNING id")
                    .bind(fav).bind(media).bind(owner).fetch_optional(&mut *self.tx).await?.is_none(){status="stale"}
            } else if let Some(seconds) = value["seconds"].as_f64()
                && let Some(watched) = value["watched"].as_bool()
                && (!watched || seconds == 0.)
                && let Some(base) = value["revision"]
                    .as_i64()
                    .and_then(|n| i32::try_from(n).ok())
                && let Some(saved) =
                    sqlx::query_scalar::<_, i32>(include_str!("sql/sync-progress.sql"))
                        .bind(seconds)
                        .bind(media)
                        .bind(owner)
                        .bind(base)
                        .bind(watched)
                        .fetch_optional(&mut *self.tx)
                        .await?
            {
                revision = saved;
            } else {
                status = "stale"
            }
        } else {
            if kind == "theme" {
                sqlx::query("UPDATE profiles SET preferred_theme=$1 WHERE id=$2")
                    .bind(value.as_str())
                    .bind(owner)
                    .execute(&mut *self.tx)
                    .await?;
            }
            if kind == "collection" && value.is_null() {
                sqlx::query("DELETE FROM sync_records WHERE owner=$1 AND name LIKE $2")
                    .bind(owner)
                    .bind(format!("pick:{key}:%"))
                    .execute(&mut *self.tx)
                    .await?;
            }
            *cursor = cursor.checked_add(1).ok_or(INTERNAL)?;
            revision = *cursor;
            sqlx::query(include_str!("sql/sync-record.sql"))
                .bind(owner)
                .bind(name)
                .bind(revision)
                .bind((!value.is_null()).then_some(value))
                .execute(&mut *self.tx)
                .await?;
        }
        Ok(json!({"id":e.id,"status":status,"revision":revision}))
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Lease {
    playlist: i32,
    kind: String,
    action: String,
    hours: i32,
    #[serde(default, deserialize_with = "optional")]
    scheduled: Option<i64>,
    #[serde(default, rename = "intervalMinutes", deserialize_with = "optional")]
    interval_minutes: Option<i32>,
}
async fn lease(State(app): State<Shared>, h: HeaderMap, Body(v): Body<Value>) -> ApiResult {
    let bad = || Error(400, "Invalid refresh request");
    let q: Lease = serde_json::from_value(v).map_err(|_| bad())?;
    if q.playlist < 1
        || !matches!(q.kind.as_str(), "guide" | "playlist")
        || !matches!(q.action.as_str(), "claim" | "done" | "release")
        || !(0..=24).contains(&q.hours)
        || q.interval_minutes
            .is_some_and(|m| !(15..=43200).contains(&m) || q.scheduled.is_some())
        || q.scheduled
            .is_some_and(|n| !(0..=253402300799).contains(&n))
    {
        return Err(bad());
    }
    let mut s = Session::begin(&app, &h, false).await?;
    if !s.sources
        || sqlx::query("SELECT 1 FROM playlists WHERE id=$1 AND owner=$2 AND enabled")
            .bind(q.playlist)
            .bind(s.owner)
            .fetch_optional(&mut *s.tx)
            .await?
            .is_none()
    {
        return Err(Error(403, "Playlist unavailable"));
    }
    if q.action != "claim" {
        sqlx::query("UPDATE refresh_leases SET expires=NULL, holder=NULL, updated=CASE WHEN $4 THEN now() ELSE updated END WHERE playlist=$1 AND kind=$2 AND holder=$3")
            .bind(q.playlist).bind(q.kind).bind(s.device).bind(q.action=="done").execute(&mut *s.tx).await?;
        return s.finish(json!({"granted":false})).await;
    }
    let key = if q.kind == "guide" {
        "guideSchedule"
    } else {
        "schedule"
    };
    let saved = sqlx::query_scalar::<_, Value>(
        "SELECT data->$3::text FROM sync_records WHERE owner=$1 AND name=$2 AND data ? $3::text",
    )
    .bind(s.owner)
    .bind(format!("refresh:{}", q.playlist))
    .bind(key)
    .fetch_optional(&mut *s.tx)
    .await?;
    if let Some(plan) = saved.filter(|p| crate::connections::required(p) > 1)
        && (crate::connections::required(&plan) > crate::connections::schedule_version(&h)
            || plan.get("intervalMinutes").is_none() != q.scheduled.is_some()
            || plan["intervalMinutes"].as_i64() != q.interval_minutes.map(i64::from))
    {
        return s.finish(json!({"granted":false})).await;
    }
    // Wall-clock claims are deduplicated by occurrence. A late completion
    // covers missed slots but must not suppress the next distinct slot.
    let minutes = if q.scheduled.is_some() && crate::connections::schedule_version(&h) >= 2 {
        0
    } else {
        q.interval_minutes.unwrap_or(q.hours * 60)
    };
    let granted = sqlx::query(include_str!("sql/sync-lease.sql"))
        .bind(q.playlist)
        .bind(&q.kind)
        .bind(s.device)
        .bind(minutes)
        .bind(q.scheduled)
        .fetch_optional(&mut *s.tx)
        .await?
        .is_some();
    let updated=sqlx::query_scalar::<_,Option<i64>>("SELECT floor(extract(epoch from updated))::bigint FROM refresh_leases WHERE playlist=$1 AND kind=$2").bind(q.playlist).bind(q.kind).fetch_one(&mut *s.tx).await?;
    s.finish(json!({"granted":granted,"updated":updated})).await
}
async fn devices(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    admin(&app, &h).await?;
    let devices = sqlx::query_scalar::<_, Value>(concat!(
        "SELECT row_to_json(t) FROM (",
        include_str!("sql/sync-devices.sql"),
        ") t"
    ))
    .fetch_all(&app.db)
    .await?;
    Ok(Json(devices).into_response())
}
async fn policy(conn: &mut PgConnection, id: i32) -> ApiResult<Value> {
    Ok(sqlx::query_scalar(
        "SELECT COALESCE(jsonb_object_agg(name,data),'{}') FROM sync_policy WHERE owner=$1",
    )
    .bind(id)
    .fetch_one(conn)
    .await?)
}
async fn locks(State(app): State<Shared>, h: HeaderMap, Path(id): Path<i32>) -> ApiResult {
    admin(&app, &h).await?;
    let locks = policy(&mut *app.db.acquire().await?, id).await?;
    Ok(Json(json!({"locks":locks})).into_response())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Policy {
    name: String,
    value: Value,
}
pub async fn set_policy(
    conn: &mut PgConnection,
    id: i32,
    name: &str,
    value: Option<&Value>,
) -> ApiResult<()> {
    if let Some(v) = value {
        sqlx::query("INSERT INTO sync_policy VALUES($1,$2,$3) ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data").bind(id).bind(name).bind(v).execute(conn).await?;
    } else {
        sqlx::query("DELETE FROM sync_policy WHERE owner=$1 AND name=$2")
            .bind(id)
            .bind(name)
            .execute(conn)
            .await?;
    }
    Ok(())
}
async fn set_lock(
    State(app): State<Shared>,
    h: HeaderMap,
    Path(id): Path<i32>,
    Body(q): Body<Policy>,
) -> ApiResult {
    let actor = admin(&app, &h).await?;
    if !portable(&q.name) || q.name == "theme" || !valid_record(&q.name, &q.value) {
        return Err(Error(400, "Invalid policy"));
    }
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT 1 FROM accounts WHERE id=$1 AND NOT admin FOR UPDATE")
        .bind(id)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or(Error(404, "User not found"))?;
    set_policy(
        &mut tx,
        id,
        &q.name,
        (!q.value.is_null()).then_some(&q.value),
    )
    .await?;
    crate::accounts::audit(&mut tx, actor, "sync_policy", id, None).await?;
    let locks = policy(&mut tx, id).await?;
    tx.commit().await?;
    Ok(Json(json!({"locks":locks})).into_response())
}
