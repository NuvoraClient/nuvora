//! An independent, unpublished COPY destination lets index workers read the
//! same committed input without ever exposing a partially indexed catalog.
use super::compact::{self, Source};
use crate::{Shared, api::*, imports::timer};
use sqlx::{PgConnection, postgres::PgPoolCopyExt};
use tokio::sync::OwnedMutexGuard;

pub(crate) struct Stage {
    pub id: i32,
    _permit: OwnedMutexGuard<()>,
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
        }))
    }
    pub(crate) async fn attach(&self, app: &Shared, db: &mut PgConnection) -> ApiResult<()> {
        let _time = timer(&app.imports.index);
        let id = self.id;
        let mut defs = definitions(db, id).await?;
        // Pair expensive builds first. Both workers together stay within the
        // configured maintenance memory and cannot recruit nested workers.
        defs.sort_by_key(|s| {
            std::cmp::Reverse(if s.contains("catalog_key") || s.contains("to_tsvector") {
                3
            } else if s.contains("gin_trgm_ops") || s.contains("catalog_show") {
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
        let parallel =
            budget >= 1024 && std::thread::available_parallelism().is_ok_and(|n| n.get() >= 4);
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
                if workers == 2 { budget } else { budget * 2 },
            ));
            if workers == 1 {
                running.try_next().await?;
            }
        }
        while running.try_next().await?.is_some() {}
        sqlx::query("DELETE FROM catalog_builds WHERE id=$1 RETURNING id")
            .bind(id)
            .fetch_one(&mut *db)
            .await?;
        attach(db, id).await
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
    sqlx::query(&format!("ALTER TABLE catalog_entries ATTACH PARTITION catalog_part_{id} FOR VALUES FROM ({id}) TO ({})",id.checked_add(1).ok_or(INTERNAL)?)).persistent(false).execute(db).await?;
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

// One writer, bounded backpressure. Dropping the sender cancels COPY if the
// provider fails before the final count is known.
pub(crate) struct Copy {
    stage: Stage,
    count: i32,
    data: Vec<u8>,
    send: tokio::sync::mpsc::Sender<Vec<u8>>,
    task: tokio::task::JoinHandle<ApiResult<u64>>,
}
impl Copy {
    pub fn new(stage: Stage, app: &Shared) -> Self {
        let (send, mut recv) = tokio::sync::mpsc::channel::<Vec<u8>>(2);
        let metrics = app.clone();
        let db = app.db.clone();
        let id = stage.id;
        let task = tokio::spawn(async move {
            let _time = timer(&metrics.imports.build);
            let mut sink = db
                .copy_in_raw(&format!(
                    "COPY catalog_part_{id} FROM STDIN (FORMAT binary)"
                ))
                .await?;
            while let Some(chunk) = recv.recv().await {
                if chunk.is_empty() {
                    return Ok(sink.finish().await?);
                }
                sink.send(&chunk[..]).await?;
            }
            sink.abort("Interrupted catalog").await?;
            Err(INTERNAL)
        });
        Self {
            stage,
            count: 0,
            data: compact::HEADER.to_vec(),
            send,
            task,
        }
    }
    pub async fn push(
        &mut self,
        app: &Shared,
        source: Source<'_>,
        row: &serde_json::Value,
        key: Option<[u8; 32]>,
    ) -> ApiResult<()> {
        self.count = self.count.checked_add(1).ok_or(INTERNAL)?;
        compact::encode(
            app,
            source,
            row,
            self.stage.id,
            self.count,
            &mut self.data,
            key,
        )?;
        if self.data.len() >= 512 * 1024 {
            app.imports.pace(app).await;
            self.send
                .send(std::mem::take(&mut self.data))
                .await
                .map_err(|_| INTERNAL)?;
        }
        Ok(())
    }
    pub async fn finish(mut self) -> ApiResult<(Stage, i32)> {
        self.data.extend_from_slice(&(-1i16).to_be_bytes());
        self.send.send(self.data).await.map_err(|_| INTERNAL)?;
        self.send.send(vec![]).await.map_err(|_| INTERNAL)?;
        if self.task.await.map_err(|_| INTERNAL)?? != self.count as u64 {
            return Err(INTERNAL);
        }
        Ok((self.stage, self.count))
    }
}
