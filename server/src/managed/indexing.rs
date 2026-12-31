//! Durable, per-partition search builds. A generation is already readable when
//! this worker sees it. PostgreSQL concurrent builds also capture later edits.
use crate::{Shared, imports::timer};
use std::{sync::atomic::Ordering::Relaxed, time::Duration};

async fn build(app: &Shared, id: i32, text_ready: bool, trigram: bool) -> Result<(), sqlx::Error> {
    let _time = timer(&app.imports.background_index);
    let mut db = app.db.acquire().await?;
    // CONCURRENTLY cannot run in a transaction. Never leak session settings.
    db.close_on_drop();
    sqlx::query("SELECT set_config('max_parallel_maintenance_workers','0',false),set_config('lock_timeout','2s',false),
            set_config('maintenance_work_mem',greatest(1024,pg_size_bytes(current_setting('maintenance_work_mem'))/2048)||'kB',false)").execute(&mut *db).await?;
    let (suffix, body) = if text_ready {
        ("trgm", "(lower(title) gin_trgm_ops)")
    } else {
        (
            "text",
            "(to_tsvector('simple',title || ' ' || category)) WHERE ref IS NULL",
        )
    };
    let name = format!("catalog_search_{id}_{suffix}");
    let valid=sqlx::query_scalar::<_,bool>("SELECT indisvalid FROM pg_index WHERE indexrelid=to_regclass($1) AND indrelid=to_regclass($2)")
        .bind(&name).bind(format!("catalog_part_{id}")).fetch_optional(&mut *db).await?;
    if valid == Some(false) {
        sqlx::query(&format!("DROP INDEX CONCURRENTLY IF EXISTS {name}"))
            .persistent(false)
            .execute(&mut *db)
            .await?;
    }
    if valid != Some(true) {
        sqlx::query(&format!(
            "CREATE INDEX CONCURRENTLY {name} ON catalog_part_{id} USING gin {body}"
        ))
        .persistent(false)
        .execute(&mut *db)
        .await?;
    }
    let sql = if !text_ready && trigram {
        "UPDATE catalog_index_jobs SET text_ready=true,attempts=0 WHERE generation=$1"
    } else {
        "DELETE FROM catalog_index_jobs WHERE generation=$1"
    };
    sqlx::query(sql).bind(id).execute(&mut *db).await?;
    Ok(())
}

pub(crate) async fn run(app: Shared) {
    loop {
        tokio::select! {
            _=tokio::time::sleep(Duration::from_secs(2))=>(),
            _=app.imports.index_wake.notified()=>()
        }
        while app.imports.spare(&app) {
            let job = sqlx::query_as::<_, (i32, bool, bool)>(
                "SELECT generation,text_ready,trigram FROM catalog_index_jobs j
                WHERE due<=now() AND EXISTS(SELECT FROM playlists WHERE generation=j.generation)
                ORDER BY text_ready,due,generation LIMIT 1",
            )
            .fetch_optional(&app.db)
            .await;
            let Ok(Some((id, text_ready, trigram))) = job else {
                break;
            };
            // Foreground publication has priority. If it starts while this
            // build is running it can use the remaining half of the budget.
            let Ok(_gate) = app.imports.index_gate.try_lock() else {
                break;
            };
            if !app.imports.spare(&app) {
                break;
            }
            if let Err(error) = build(&app, id, text_ready, trigram).await {
                app.imports.index_errors.fetch_add(1, Relaxed);
                crate::diagnostics::database_error(&error);
                tracing::warn!(event = "catalog_index_deferred");
                let _=sqlx::query("UPDATE catalog_index_jobs SET attempts=attempts+1,due=now()+make_interval(secs=>least(300,5*power(2,least(attempts,6)))) WHERE generation=$1")
                   .bind(id).execute(&app.db).await;
                break;
            }
        }
    }
}
