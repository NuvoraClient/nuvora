//! An independent, unpublished COPY destination lets index workers read the
//! same committed input without ever exposing a partially indexed catalog.
use super::compact::{self, Source};
use crate::{Shared, api::*, imports::timer};
use sqlx::{PgConnection, postgres::PgPoolCopyExt};
use tokio::sync::OwnedMutexGuard;

#[derive(Default)]
struct Totals {
    groups: std::collections::HashMap<(String, String, String), i32>,
    last: Option<(String, String, Option<String>, i32)>,
    shows: i32,
    movies: i32,
    episodes: i32,
}
impl Totals {
    fn flush(&mut self) {
        if let Some((kind, category, category_id, n)) = self.last.take() {
            let code = category_id.map_or_else(|| format!("n:{category}"), |v| format!("i:{v}"));
            *self.groups.entry((kind, code, category)).or_default() += n;
        }
    }
    fn add(&mut self, row: &serde_json::Value) -> ApiResult<()> {
        let kind = row["kind"].as_str().ok_or(INTERNAL)?;
        let category = row["group"].as_str().ok_or(INTERNAL)?;
        let id = row["categoryId"].as_str();
        match self.last.as_mut() {
            Some((k, g, c, n)) if k == kind && g == category && c.as_deref() == id => *n += 1,
            _ => {
                self.flush();
                self.last = Some((
                    kind.to_owned(),
                    category.to_owned(),
                    id.map(str::to_owned),
                    1,
                ));
            }
        }
        if row["showRef"].is_string() {
            self.shows += 1
        } else if kind == "vod" {
            self.movies += 1
        } else if kind == "episode" {
            self.episodes += 1
        }
        Ok(())
    }
}
pub(crate) struct Stage {
    pub id: i32,
    _permit: OwnedMutexGuard<()>,
    totals: Totals,
}
impl Stage {
    pub(crate) async fn start(app: &Shared) -> ApiResult<Option<Self>> {
        if !app.imports.spare(app) {
            return Ok(None);
        }
        let Ok(permit) = app.imports.stage_gate.clone().try_lock_owned() else {
            return Ok(None);
        };
        let mut tx = app.db.begin().await?;
        let id: i32 = sqlx::query_scalar(
            "INSERT INTO catalog_builds SELECT nextval('catalog_generation_seq') RETURNING id",
        )
        .fetch_one(&mut *tx)
        .await?;
        sqlx::query(&format!("CREATE TABLE catalog_part_{id} (LIKE catalog_entries INCLUDING DEFAULTS,CHECK(generation={id}))"))
            .persistent(false).execute(&mut *tx).await?;
        tx.commit().await?;
        Ok(Some(Self {
            id,
            _permit: permit,
            totals: Totals::default(),
        }))
    }
    pub(crate) async fn prepare(&self, app: &Shared) -> ApiResult<()> {
        let mut connection = app.db.acquire().await?;
        let db = &mut *connection;
        let _time = timer(&app.imports.index);
        let id = self.id;
        let mut defs = definitions(db, id).await?;
        // Pair expensive builds first. Both workers together stay within the
        // configured maintenance memory and cannot recruit nested workers.
        defs.sort_by_key(|s| {
            std::cmp::Reverse(if s.contains("identity") || s.contains("content_ref") {
                3
            } else if s.contains("catalog_key")
                || s.contains("catalog_show")
                || s.contains("kind, slot")
            {
                2
            } else {
                1
            })
        });
        let budget: i64 = sqlx::query_scalar(
            "SELECT pg_size_bytes(current_setting('maintenance_work_mem'))/2048",
        )
        .fetch_one(&mut *db)
        .await?;
        drop(connection);
        let exclusive = app.imports.index_gate.try_lock().ok();
        let parallel = exclusive.is_some()
            && budget >= 1024
            && std::thread::available_parallelism().is_ok_and(|n| n.get() >= 4);
        use futures_util::{TryStreamExt, stream::FuturesUnordered};
        let mut running = FuturesUnordered::new();
        for sql in &defs {
            app.imports.pace(app).await;
            let workers = if parallel && app.imports.spare(app) {
                2
            } else {
                1
            };
            while running.len() >= workers {
                running.try_next().await?;
            }
            running.push(index(
                app,
                sql,
                if workers == 2 || exclusive.is_none() {
                    budget.max(1024)
                } else {
                    budget * 2
                },
            ));
            if workers == 1 {
                running.try_next().await?;
            }
        }
        while running.try_next().await?.is_some() {}
        Ok(())
    }
    pub(crate) async fn attach(&self, db: &mut PgConnection) -> ApiResult<()> {
        let id = self.id;
        sqlx::query("DELETE FROM catalog_builds WHERE id=$1 RETURNING id")
            .bind(id)
            .fetch_one(&mut *db)
            .await?;
        attach(db, id).await?;
        let t = &self.totals;
        let mut groups = t.groups.iter();
        loop {
            let (mut kinds, mut codes, mut categories, mut counts) =
                (vec![], vec![], vec![], vec![]);
            for ((kind, code, category), count) in groups.by_ref().take(1024) {
                kinds.push(kind);
                codes.push(code);
                categories.push(category);
                counts.push(*count);
            }
            if kinds.is_empty() {
                break;
            }
            sqlx::query("INSERT INTO catalog_groups SELECT $1,* FROM unnest($2::text[],$3::text[],$4::text[],$5::int[])")
                .bind(id).bind(kinds).bind(codes).bind(categories).bind(counts).execute(&mut *db).await?;
        }
        sqlx::query("UPDATE catalog_generations SET high_slot=$2+$3+$4,movies=$2,episodes=$3,shows=$4 WHERE id=$1")
            .bind(id).bind(t.movies).bind(t.episodes).bind(t.shows).execute(db).await?;
        Ok(())
    }
}
async fn index(app: &Shared, sql: &str, kb: i64) -> ApiResult<()> {
    let mut tx = app.db.begin().await?;
    sqlx::query("SET LOCAL max_parallel_maintenance_workers=0")
        .execute(&mut *tx)
        .await?;
    sqlx::query("SELECT set_config('maintenance_work_mem',$1,true)")
        .bind(format!("{kb}kB"))
        .execute(&mut *tx)
        .await?;
    sqlx::query(sql).persistent(false).execute(&mut *tx).await?;
    tx.commit().await?;
    Ok(())
}
pub(super) async fn definitions(db: &mut PgConnection, id: i32) -> ApiResult<Vec<String>> {
    let defs=sqlx::query_as::<_,(bool,String)>("SELECT indisunique,pg_get_indexdef(indexrelid) FROM pg_index WHERE indrelid='catalog_entries'::regclass ORDER BY indexrelid").fetch_all(db).await?;
    defs.into_iter()
        .map(|(unique, def)| {
            let (_, body) = def.split_once(" USING ").ok_or(INTERNAL)?;
            let kind = if unique { "UNIQUE" } else { "" };
            Ok(format!(
                "CREATE {kind} INDEX ON catalog_part_{id} USING {body}"
            ))
        })
        .collect()
}
pub(super) async fn attach(db: &mut PgConnection, id: i32) -> ApiResult<()> {
    sqlx::query(&format!("ANALYZE catalog_part_{id}"))
        .persistent(false)
        .execute(&mut *db)
        .await?;
    sqlx::query(&format!("ALTER TABLE catalog_entries ATTACH PARTITION catalog_part_{id} FOR VALUES FROM ({id}) TO ({})",id.checked_add(1).ok_or(INTERNAL)?)).persistent(false).execute(&mut *db).await?;
    sqlx::query("INSERT INTO catalog_index_jobs(generation,trigram) VALUES($1,EXISTS(SELECT FROM pg_extension WHERE extname='pg_trgm'))")
        .bind(id).execute(db).await?;
    Ok(())
}
pub(super) async fn sweep(app: &Shared) -> ApiResult<()> {
    let Ok(_guard) = app.imports.stage_gate.try_lock() else {
        return Ok(());
    };
    let mut tx = app.db.begin().await?;
    sqlx::query("SET LOCAL lock_timeout='50ms'")
        .execute(&mut *tx)
        .await?;
    let ids = sqlx::query_scalar::<_, i32>(
        "SELECT id FROM catalog_builds ORDER BY id LIMIT 4 FOR UPDATE SKIP LOCKED",
    )
    .fetch_all(&mut *tx)
    .await?;
    for id in ids {
        sqlx::query(&format!("DROP TABLE catalog_part_{id}"))
            .persistent(false)
            .execute(&mut *tx)
            .await?;
        sqlx::query("DELETE FROM catalog_builds WHERE id=$1")
            .bind(id)
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(())
}

// Move normalized rows into the encoder. Hashing and snapshot writes can
// continue on the producer while this worker seals URLs and feeds COPY.
// Only an explicit finish marker publishes a count. On cancellation COPY
// aborts and the private table stays eligible for the orphan sweep.
type Row = (serde_json::Value, Option<[u8; 32]>);
const BATCH: usize = 256;
pub(crate) struct Copy {
    stage: Stage,
    count: i32,
    rows: Vec<Row>,
    send: tokio::sync::mpsc::Sender<Vec<Row>>,
    task: tokio::task::JoinHandle<ApiResult<(u64, Totals)>>,
}
impl Copy {
    pub fn new(stage: Stage, app: &Shared, source: Source) -> Self {
        let (send, mut recv) = tokio::sync::mpsc::channel::<Vec<Row>>(2);
        let app = app.clone();
        let id = stage.id;
        let task = tokio::spawn(async move {
            let _time = timer(&app.imports.build);
            let mut sink = app
                .db
                .copy_in_raw(&format!(
                    "COPY catalog_part_{id} FROM STDIN (FORMAT binary)"
                ))
                .await?;
            let mut data = compact::HEADER.to_vec();
            let mut slot = 0;
            let mut totals = Totals::default();
            while let Some(batch) = recv.recv().await {
                if batch.is_empty() {
                    data.extend_from_slice(&(-1i16).to_be_bytes());
                    sink.send(&data[..]).await?;
                    totals.flush();
                    return Ok((sink.finish().await?, totals));
                }
                for (row, key) in batch {
                    slot += 1;
                    totals.add(&row)?;
                    compact::encode(&app, &source, &row, id, slot, &mut data, key)?;
                    if data.len() >= 512 * 1024 {
                        app.imports.pace(&app).await;
                        sink.send(&data[..]).await?;
                        data.clear();
                    }
                }
            }
            sink.abort("Interrupted catalog").await?;
            Err(INTERNAL)
        });
        Self {
            stage,
            count: 0,
            rows: Vec::with_capacity(BATCH),
            send,
            task,
        }
    }
    pub async fn push(&mut self, row: serde_json::Value, key: Option<[u8; 32]>) -> ApiResult<()> {
        self.count = self.count.checked_add(1).ok_or(INTERNAL)?;
        self.rows.push((row, key));
        if self.rows.len() == BATCH {
            let batch = std::mem::replace(&mut self.rows, Vec::with_capacity(BATCH));
            if self.send.send(batch).await.is_err() {
                // Report the encoder or database failure to the caller.
                (&mut self.task).await.map_err(|_| INTERNAL)??;
                return Err(INTERNAL);
            }
        }
        Ok(())
    }
    pub async fn finish(mut self) -> ApiResult<(Stage, i32)> {
        if self.rows.is_empty() || self.send.send(self.rows).await.is_ok() {
            // The task's result also covers a closed receiver.
            let _ = self.send.send(vec![]).await;
        }
        let (count, totals) = self.task.await.map_err(|_| INTERNAL)??;
        self.stage.totals = totals;
        if count != self.count as u64
            || self.count
                != self.stage.totals.movies + self.stage.totals.episodes + self.stage.totals.shows
        {
            return Err(INTERNAL);
        }
        Ok((self.stage, self.count))
    }
}
