use anyhow::{Result, ensure};
use sqlx::{PgPool, postgres::PgPoolOptions};

pub const SCHEMA: i32 = 65;
const MIGRATIONS: [&str; SCHEMA as usize] = [
    include_str!("../../migrations/001.sql"),
    include_str!("../../migrations/002.sql"),
    include_str!("../../migrations/003.sql"),
    include_str!("../../migrations/004.sql"),
    include_str!("../../migrations/005.sql"),
    include_str!("../../migrations/006.sql"),
    include_str!("../../migrations/007.sql"),
    include_str!("../../migrations/008.sql"),
    include_str!("../../migrations/009.sql"),
    include_str!("../../migrations/010.sql"),
    include_str!("../../migrations/011.sql"),
    include_str!("../../migrations/012.sql"),
    include_str!("../../migrations/013.sql"),
    include_str!("../../migrations/014.sql"),
    include_str!("../../migrations/015.sql"),
    include_str!("../../migrations/016.sql"),
    include_str!("../../migrations/017.sql"),
    include_str!("../../migrations/018.sql"),
    include_str!("../../migrations/019.sql"),
    include_str!("../../migrations/020.sql"),
    include_str!("../../migrations/021.sql"),
    include_str!("../../migrations/022.sql"),
    include_str!("../../migrations/023.sql"),
    include_str!("../../migrations/024.sql"),
    include_str!("../../migrations/025.sql"),
    include_str!("../../migrations/026.sql"),
    include_str!("../../migrations/027.sql"),
    include_str!("../../migrations/028.sql"),
    include_str!("../../migrations/029.sql"),
    include_str!("../../migrations/030.sql"),
    include_str!("../../migrations/031.sql"),
    include_str!("../../migrations/032.sql"),
    include_str!("../../migrations/033.sql"),
    include_str!("../../migrations/034.sql"),
    include_str!("../../migrations/035.sql"),
    include_str!("../../migrations/036.sql"),
    include_str!("../../migrations/037.sql"),
    include_str!("../../migrations/038.sql"),
    include_str!("../../migrations/039.sql"),
    include_str!("../../migrations/040.sql"),
    include_str!("../../migrations/041.sql"),
    include_str!("../../migrations/042.sql"),
    include_str!("../../migrations/043.sql"),
    include_str!("../../migrations/044.sql"),
    include_str!("../../migrations/045.sql"),
    include_str!("../../migrations/046.sql"),
    include_str!("../../migrations/047.sql"),
    include_str!("../../migrations/048.sql"),
    include_str!("../../migrations/049.sql"),
    include_str!("../../migrations/050.sql"),
    include_str!("../../migrations/051.sql"),
    include_str!("../../migrations/052.sql"),
    include_str!("../../migrations/053.sql"),
    include_str!("../../migrations/054.sql"),
    include_str!("../../migrations/055.sql"),
    include_str!("../../migrations/056.sql"),
    include_str!("../../migrations/057.sql"),
    include_str!("../../migrations/058.sql"),
    include_str!("../../migrations/059.sql"),
    include_str!("../../migrations/060.sql"),
    include_str!("../../migrations/061.sql"),
    include_str!("../../migrations/062.sql"),
    include_str!("../../migrations/063.sql"),
    include_str!("../../migrations/064.sql"),
    include_str!("../../migrations/065.sql"),
];

#[derive(PartialEq, Eq)]
pub enum Mode {
    Upgrade,
    Existing,
}

pub async fn connect(url: &str, mode: Mode) -> Result<PgPool> {
    let db = PgPoolOptions::new().max_connections(8).connect(url).await?;
    let mut tx = db.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(779319)")
        .execute(&mut *tx)
        .await?;
    if mode == Mode::Upgrade {
        sqlx::query("CREATE TABLE IF NOT EXISTS migrations (version integer primary key)")
            .execute(&mut *tx)
            .await?;
    }
    let applied = sqlx::query_scalar::<_, i32>("SELECT version FROM migrations ORDER BY version")
        .fetch_all(&mut *tx)
        .await?;
    ensure!(
        applied.len() <= MIGRATIONS.len() && applied.iter().copied().eq(1..=applied.len() as i32),
        "Unsupported database version"
    );
    ensure!(
        mode == Mode::Upgrade || applied.len() == MIGRATIONS.len(),
        "Database upgrade required"
    );
    for (i, sql) in MIGRATIONS.iter().enumerate().skip(applied.len()) {
        // Pass complete scripts to PostgreSQL, including dollar-quoted DO blocks.
        sqlx::raw_sql(sql).execute(&mut *tx).await?;
        sqlx::query("INSERT INTO migrations(version) VALUES ($1)")
            .bind(i as i32 + 1)
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(db)
}

/// Return to a supported schema with the same lock and version checks as startup.
pub async fn rollback_catalog(url: &str, target: i32) -> Result<()> {
    let db = PgPoolOptions::new().max_connections(1).connect(url).await?;
    let mut tx = db.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(779319)")
        .execute(&mut *tx)
        .await?;
    let applied = sqlx::query_scalar::<_, i32>("SELECT version FROM migrations ORDER BY version")
        .fetch_all(&mut *tx)
        .await?;
    let version = applied.len() as i32;
    ensure!(
        matches!(target, 51..=64)
            && version > target
            && version <= SCHEMA
            && applied.iter().copied().eq(1..=version),
        "Unsupported catalog rollback"
    );
    if version >= 65 {
        sqlx::raw_sql(include_str!("../../migrations/065-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 64 && target < 64 {
        sqlx::raw_sql(include_str!("../../migrations/064-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 63 && target < 63 {
        sqlx::raw_sql(include_str!("../../migrations/063-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 62 && target < 62 {
        sqlx::raw_sql(include_str!("../../migrations/062-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 61 && target < 61 {
        sqlx::raw_sql(include_str!("../../migrations/061-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 60 && target < 60 {
        sqlx::raw_sql(include_str!("../../migrations/060-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 59 && target < 59 {
        sqlx::raw_sql(include_str!("../../migrations/059-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 58 && target < 58 {
        sqlx::raw_sql(include_str!("../../migrations/058-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 57 && target < 57 {
        sqlx::raw_sql(include_str!("../../migrations/057-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 56 && target < 56 {
        sqlx::raw_sql(include_str!("../../migrations/056-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 55 && target < 55 {
        sqlx::raw_sql(include_str!("../../migrations/055-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 54 && target < 54 {
        sqlx::raw_sql(include_str!("../../migrations/054-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if version >= 53 && target < 53 {
        sqlx::raw_sql(include_str!("../../migrations/053-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if target == 51 {
        sqlx::raw_sql(include_str!("../../migrations/052-down.sql"))
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(())
}
