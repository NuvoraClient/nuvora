//! Interactive source resolution. Each caller authenticates independently.
//! Only concurrent requests for identical inputs in the same profile share a read.
use crate::{Shared, api::*, auth::profile_id, diagnostics};
use axum::{Json, extract::State, http::HeaderMap, response::IntoResponse, routing::post};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{
    Connection, PgConnection, Postgres, pool::PoolConnection, postgres::PgArguments,
    query::QueryScalar,
};
use std::{
    collections::HashMap,
    sync::{
        Arc, Mutex, Weak,
        atomic::{AtomicU64, Ordering::Relaxed},
    },
    time::{Duration, Instant},
};
use tokio::sync::OnceCell;

pub fn register(routes: &mut Routes) {
    routes.add("/api/library/matches", "post", post(matches));
}

#[derive(Clone, Deserialize, Eq, PartialEq, Hash)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Lookup {
    kind: String,
    title: String,
    year: Option<i32>,
    season: Option<i32>,
    episode: Option<i32>,
    playlist: Option<i32>,
    #[serde(default)]
    after: i32,
    #[serde(default)]
    after_ref: String,
    #[serde(default)]
    providers: Vec<String>,
    #[serde(default)]
    exclude: Vec<i32>,
    #[serde(default)]
    corrected: Vec<i32>,
}

impl Lookup {
    fn validate(&self) -> ApiResult<()> {
        let episode = self.kind == "episode";
        let series = self.kind == "series";
        if !matches!(self.kind.as_str(), "series" | "vod" | "episode")
            || self.title.trim().is_empty()
            || self.title.contains('\0')
            || self.title.encode_utf16().count() > 512
            || self.year.is_some_and(|v| !(1000..=9999).contains(&v))
            || self.playlist.is_some_and(|v| v <= 0)
            || self.after < 0
            || self.after_ref.len() > 256
            || self.after_ref.contains('\0')
            || (series
                && (self.playlist.is_none() || self.after != 0 || !self.corrected.is_empty()))
            || (!series && !self.after_ref.is_empty())
            || (episode
                && !(matches!(self.season, Some(0..=9999))
                    && matches!(self.episode, Some(0..=99999))))
            || (!episode && (self.season.is_some() || self.episode.is_some()))
            || self.providers.len() > 12
            || self.providers.iter().any(|v| {
                v.is_empty()
                    || v.len() > 64
                    || !v
                        .bytes()
                        .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b':')
            })
            || self.exclude.len() > 256
            || (self.playlist.is_some() && !self.exclude.is_empty())
            || self.corrected.len() > 200
            || self.exclude.iter().chain(&self.corrected).any(|v| *v <= 0)
        {
            return Err(INVALID);
        }
        Ok(())
    }
    async fn query(&self, app: &Shared, owner: i32) -> ApiResult<Value> {
        let combined;
        let query = if self.kind == "series" {
            sqlx::query_scalar(include_str!("sql/matching-shows.sql"))
                .bind(owner)
                .bind(self.playlist)
                .bind(&self.after_ref)
                .bind(&self.providers)
                .bind(&self.title)
        } else {
            let suffix = match (self.season, self.episode) {
                (Some(s), Some(e)) => format!(":{s}:{e}"),
                _ => String::new(),
            };
            let classic = include_str!("sql/matches.sql");
            combined = format!(
                "SELECT payload FROM (({classic}) UNION ALL ({})) AS merged(payload) ORDER BY (payload->>'id')::integer LIMIT 200",
                include_str!("sql/compact-matches.sql")
            );
            sqlx::query_scalar(&combined)
                .bind(owner)
                .bind(self.after)
                .bind(&self.kind)
                .bind(&self.providers)
                .bind(self.year)
                .bind(&self.title)
                .bind(suffix)
                .bind(self.playlist)
                .bind(&self.exclude)
                .bind(&self.corrected)
        };
        let mut items: Vec<Value> = interactive(app, async move |conn| {
            let _timer = Measurement(&app.lookups.match_us, Instant::now());
            Ok(query.fetch_all(conn).await?)
        })
        .await?;
        if self.kind != "series" {
            for item in &mut items {
                if item["connection"].is_null() {
                    for key in ["connection", "connectionKind", "mode"] {
                        item.as_object_mut().unwrap().remove(key);
                    }
                }
            }
        }
        Ok(json!({"items":items}))
    }
}

#[derive(Eq, PartialEq, Hash)]
enum Check {
    Matches(Lookup),
    Episodes(i32, String),
    Tracks(crate::tracks::TrackKey),
}
type Reading = OnceCell<ApiResult<Value>>;
#[derive(Default)]
pub struct Lookups {
    pending: Mutex<HashMap<(i32, Check), Weak<Reading>>>,
    metadata: Mutex<std::collections::VecDeque<(Instant, crate::tracks::TrackKey, Value)>>,
    publication_us: AtomicU64,
    reconciliation_us: AtomicU64,
    match_us: AtomicU64,
    reads: AtomicU64,
    appends: AtomicU64,
    shared: AtomicU64,
    wait_us: AtomicU64,
    database_us: AtomicU64,
    provider_us: AtomicU64,
    expansion_wait_us: AtomicU64,
    busy: AtomicU64,
    timeouts: AtomicU64,
    interrupted: AtomicU64,
}
pub const TRACK_LIMIT: usize = 512;
pub struct Measurement<'a>(&'a AtomicU64, Instant);
impl Drop for Measurement<'_> {
    fn drop(&mut self) {
        self.0
            .fetch_add(self.1.elapsed().as_micros() as u64, Relaxed);
    }
}
impl Lookups {
    pub fn remember(&self, key: crate::tracks::TrackKey, info: Value) {
        if let Ok(mut cache) = self.metadata.lock() {
            if cache.len() >= TRACK_LIMIT {
                cache.pop_front();
            }
            cache.push_back((Instant::now(), key, info));
        }
    }
    pub async fn tracks(
        &self,
        owner: i32,
        key: crate::tracks::TrackKey,
        fetch: impl AsyncFnOnce() -> ApiResult<Value>,
    ) -> ApiResult<Value> {
        let read = self.acquire(owner, Check::Tracks(key.clone()))?;
        let result = read
            .get_or_init(|| async {
                {
                    let mut cache = self.metadata.lock().map_err(|_| INTERNAL)?;
                    while cache
                        .front()
                        .is_some_and(|(at, _, _)| at.elapsed() >= Duration::from_secs(120))
                    {
                        cache.pop_front();
                    }
                    if let Some((_, _, info)) = cache.iter().rev().find(|(_, k, _)| k == &key) {
                        return Ok(info.clone());
                    }
                }
                let _timer = self.provider();
                let info = fetch().await?;
                self.remember(key, info.clone());
                Ok(info)
            })
            .await;
        result.as_ref().cloned().map_err(|e| Error(e.0, e.1))
    }
    pub fn publication(&self) -> Measurement<'_> {
        Measurement(&self.publication_us, Instant::now())
    }
    pub fn reconciliation(&self) -> Measurement<'_> {
        Measurement(&self.reconciliation_us, Instant::now())
    }

    pub fn provider(&self) -> Measurement<'_> {
        Measurement(&self.provider_us, Instant::now())
    }
    pub fn expansion_wait(&self) -> Measurement<'_> {
        Measurement(&self.expansion_wait_us, Instant::now())
    }

    pub fn counters(&self) -> Value {
        json!({"reads":self.reads.load(Relaxed),"appends":self.appends.load(Relaxed),"shared":self.shared.load(Relaxed),
            "publicationMs":self.publication_us.load(Relaxed)/1000,
            "reconciliationMs":self.reconciliation_us.load(Relaxed)/1000,
            "matchSqlUs":self.match_us.load(Relaxed),
            "databaseMs":self.database_us.load(Relaxed)/1000,"providerMs":self.provider_us.load(Relaxed)/1000,
            "expansionWaitMs":self.expansion_wait_us.load(Relaxed)/1000,
            "poolWaitMs":self.wait_us.load(Relaxed)/1000,"busy":self.busy.load(Relaxed),
            "timeouts":self.timeouts.load(Relaxed),"interrupted":self.interrupted.load(Relaxed)})
    }
    fn acquire(&self, owner: i32, lookup: Check) -> ApiResult<Arc<Reading>> {
        let mut map = self.pending.lock().map_err(|_| INTERNAL)?;
        map.retain(|_, v| v.strong_count() != 0);
        let key = (owner, lookup);
        if let Some(reading) = map.get(&key).and_then(Weak::upgrade)
            && !reading.initialized()
        {
            self.shared.fetch_add(1, Relaxed);
            return Ok(reading);
        }
        if map.len() >= 256 {
            self.busy.fetch_add(1, Relaxed);
            return Err(Error(503, "Source checks are busy"));
        }
        let reading = Arc::new(Reading::new());
        map.insert(key, Arc::downgrade(&reading));
        Ok(reading)
    }
}

async fn matches(State(app): State<Shared>, h: HeaderMap, Body(lookup): Body<Lookup>) -> ApiResult {
    lookup.validate()?;
    let owner = profile_id(&app, &h).await?;
    let reading = app.lookups.acquire(owner, Check::Matches(lookup.clone()))?;
    let result = reading.get_or_init(|| lookup.query(&app, owner)).await;
    Ok(Json(result.as_ref().map_err(|e| Error(e.0, e.1))?).into_response())
}

// Share only the in-flight read. Each request has authenticated its profile
// before joining, and an expired entry must recheck the current grants.
pub(super) async fn cached_episodes(
    app: &Shared,
    owner: i32,
    list: i32,
    key: &str,
) -> ApiResult<Option<Value>> {
    let read = app
        .lookups
        .acquire(owner, Check::Episodes(list, key.to_owned()))?;
    let outcome = read
        .get_or_init(|| async {
            let query = sqlx::query_scalar(include_str!("sql/cached-episodes.sql"))
                .bind(list)
                .bind(owner)
                .bind(key);
            Ok(rows(app, query).await?.pop().unwrap_or(Value::Null))
        })
        .await;
    let value = outcome.as_ref().map_err(|e| Error(e.0, e.1))?;
    Ok((!value.is_null()).then(|| value.clone()))
}

// Dropping an SQLx query alone can leave PostgreSQL running it while the
// pool drains pending replies. Close the socket only on an interrupted read.
struct Interactive<'a> {
    counters: &'a Lookups,
    connection: PoolConnection<Postgres>,
    pending: bool,
}
impl Drop for Interactive<'_> {
    fn drop(&mut self) {
        if self.pending {
            self.connection.close_on_drop();
            self.counters.interrupted.fetch_add(1, Relaxed);
            diagnostics::cancelled();
        }
    }
}
// The guard and the legacy substring query share a snapshot. A replacement
// between statements must not send a legacy client into a sequential scan.
pub async fn substring_rows(
    app: &Shared,
    owner: i32,
    playlist: Option<i32>,
    query: QueryScalar<'_, Postgres, Value, PgArguments>,
) -> ApiResult<Vec<Value>> {
    transaction(app,&app.lookups.reads,true,async move |conn|{

        if sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM catalog_access p JOIN catalog_index_jobs j ON j.generation=p.generation WHERE p.owner=$1 AND p.enabled AND ($2::int IS NULL OR p.id=$2) AND j.trigram)").bind(owner).bind(playlist).fetch_one(&mut *conn).await?{
            return Err(INDEXING);
        }
        Ok(query.fetch_all(conn).await?)
    }).await
}

pub async fn rows(
    app: &Shared,
    query: QueryScalar<'_, Postgres, Value, PgArguments>,
) -> ApiResult<Vec<Value>> {
    interactive(app, async move |conn| Ok(query.fetch_all(conn).await?)).await
}

// Scope every statement deadline to this transaction. No connection is held
// while waiting on the provider, and a full catalog refresh is never timed
// like an interactive read or a small episode append.
pub async fn interactive<T>(
    app: &Shared,
    work: impl AsyncFnOnce(&mut PgConnection) -> ApiResult<T>,
) -> ApiResult<T> {
    transaction(app, &app.lookups.reads, false, work).await
}
pub async fn append<T>(
    app: &Shared,
    work: impl AsyncFnOnce(&mut PgConnection) -> ApiResult<T>,
) -> ApiResult<T> {
    transaction(app, &app.lookups.appends, false, work).await
}

async fn transaction<T>(
    app: &Shared,
    attempts: &AtomicU64,
    snapshot: bool,
    work: impl AsyncFnOnce(&mut PgConnection) -> ApiResult<T>,
) -> ApiResult<T> {
    let start = Instant::now();
    let acquired = tokio::time::timeout(Duration::from_secs(2), app.db.acquire()).await;
    let elapsed = start.elapsed();
    diagnostics::pool_wait(elapsed);
    app.imports.feedback(elapsed);
    let counters = &app.lookups;
    counters
        .wait_us
        .fetch_add(elapsed.as_micros() as u64, Relaxed);
    let connection = acquired.map_err(|_| {
        counters.busy.fetch_add(1, Relaxed);
        Error(503, "Source checks are busy")
    })??;
    attempts.fetch_add(1, Relaxed);
    let mut read = Interactive {
        counters,
        connection,
        pending: true,
    };
    let _elapsed = Measurement(&counters.database_us, Instant::now());
    let mut tx = read.connection.begin().await?;
    if snapshot {
        sqlx::query("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
            .execute(&mut *tx)
            .await?;
    }
    // Cache the parsed statement on this connection. Keep parameter-specific
    // plans for partial indexes, playlist filters and generation pruning.
    // JIT compilation alone can exceed the entire interactive page budget.
    sqlx::query("SELECT set_config('plan_cache_mode','force_custom_plan',true), set_config('jit','off',true), set_config('statement_timeout',
        CASE WHEN current_setting('statement_timeout')::interval > interval '0 seconds' AND current_setting('statement_timeout')::interval < interval '3 seconds'
            THEN current_setting('statement_timeout') ELSE '3s' END,true),
        set_config('client_connection_check_interval','250ms',true)")
        .execute(&mut *tx).await?;
    let query_start = Instant::now();
    let result = work(&mut tx).await;
    if query_start.elapsed() >= Duration::from_millis(50) {
        app.imports.feedback(query_start.elapsed());
    }
    if result.is_ok() {
        tx.commit().await?
    } else {
        tx.rollback().await?
    }
    read.pending = false;
    match result {
        Err(Error(504, _)) => {
            counters.timeouts.fetch_add(1, Relaxed);
            diagnostics::cancelled();
            Err(Error(504, "Source check timed out"))
        }
        other => other,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tracks::TrackKey;

    #[tokio::test]
    async fn simultaneous_tracks_share_a_fetch_and_new_revisions_miss() {
        let checks = Lookups::default();
        let key = TrackKey {
            playlist: 1,
            version: 2,
            revision: 3,
            fingerprint: "one".into(),
        };
        let fetch = async || {
            tokio::task::yield_now().await;
            Ok(json!({"video":{"height":720}}))
        };
        let miss = async || Err(INTERNAL);
        let (a, b) = tokio::join!(biased; checks.tracks(1,key.clone(),fetch),checks.tracks(1,key.clone(),miss));
        assert_eq!(a.unwrap(), b.unwrap());
        assert_eq!(checks.shared.load(Relaxed), 1);
        assert!(checks.tracks(1, key.clone(), miss).await.is_ok());
        for changed in [
            TrackKey {
                version: 4,
                ..key.clone()
            },
            TrackKey {
                revision: 4,
                ..key.clone()
            },
            TrackKey {
                playlist: 2,
                ..key.clone()
            },
        ] {
            assert!(checks.tracks(1, changed, miss).await.is_err());
        }
        for version in 10..10 + TRACK_LIMIT as i32 {
            checks.remember(
                TrackKey {
                    version,
                    ..key.clone()
                },
                json!({}),
            );
        }
        assert!(checks.tracks(1, key, miss).await.is_err());
    }
}
