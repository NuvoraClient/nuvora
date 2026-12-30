//! Compare transport costs for the same 19 typed columns and destination.
//! Only temporary tables on the isolated test database are touched.
use anyhow::{Result, ensure};
use sqlx::{Connection, PgConnection};
use std::{env, time::Instant};

const COLUMNS: usize = 19;
const TEXT: usize = 14;
const ROWS: usize = 100_000;

fn copy_frame(rows: usize, fields: &[Option<String>]) -> Vec<u8> {
    let mut data = b"PGCOPY\n\xff\r\n\0\0\0\0\0\0\0\0\0".to_vec();
    for _ in 0..rows {
        data.extend_from_slice(&(COLUMNS as i16).to_be_bytes());
        for field in fields {
            if let Some(value) = field {
                data.extend_from_slice(&(value.len() as i32).to_be_bytes());
                data.extend_from_slice(value.as_bytes());
            } else {
                data.extend_from_slice(&(-1i32).to_be_bytes());
            }
        }
        data.extend_from_slice(&4i32.to_be_bytes());
        data.extend_from_slice(&60i32.to_be_bytes());
        for _ in TEXT + 1..COLUMNS {
            data.extend_from_slice(&(-1i32).to_be_bytes());
        }
    }
    data.extend_from_slice(&(-1i16).to_be_bytes());
    data
}
#[tokio::main]
async fn main() -> Result<()> {
    let url = env::var("NUVORA_TEST_DATABASE_URL")?;
    let name = url::Url::parse(&url)?;
    ensure!(
        env::var("NUVORA_DATABASE_URL")? == url
            && name.host_str() == Some("127.0.0.1")
            && name.path() == "/nuvora_test"
            && name.scheme() == "postgresql"
            && name.query().is_none()
    );
    let mut db = PgConnection::connect(&url).await?;
    let fields =
        [64, 140, 64, 18, 3, 6, 2, 0, 0, 0, 0, 0, 0, 0].map(|n| (n > 0).then(|| "x".repeat(n)));
    let columns = (0..COLUMNS)
        .map(|i| format!("c{i} {}", if i < TEXT { "text" } else { "integer" }))
        .collect::<Vec<_>>()
        .join(",");
    let binds = (1..=COLUMNS)
        .map(|n| format!("${n}::{}[]", if n <= TEXT { "text" } else { "integer" }))
        .collect::<Vec<_>>()
        .join(",");
    let typed = format!("INSERT INTO output SELECT * FROM unnest({binds})");
    sqlx::query(&format!("CREATE TEMP TABLE output({columns})"))
        .execute(&mut db)
        .await?;
    sqlx::query("CREATE TEMP TABLE stage(LIKE output)")
        .execute(&mut db)
        .await?;
    for trial in 1..=3 {
        for size in [1000, 4096, 8192] {
            for copy in [trial == 2, trial != 2] {
                let mut tx = db.begin().await?;
                let start = Instant::now();
                for offset in (0..ROWS).step_by(size) {
                    let count = usize::min(size, ROWS - offset);
                    if copy {
                        let frame = copy_frame(count, &fields);
                        let mut sink = tx
                            .copy_in_raw("COPY stage FROM STDIN (FORMAT BINARY)")
                            .await?;
                        sink.send(frame).await?;
                        ensure!(sink.finish().await? == count as u64);
                        sqlx::query("INSERT INTO output SELECT * FROM stage")
                            .execute(&mut *tx)
                            .await?;
                        sqlx::query("TRUNCATE pg_temp.stage")
                            .execute(&mut *tx)
                            .await?;
                    } else {
                        let mut statement = sqlx::query(&typed);
                        for value in &fields {
                            statement = statement.bind(vec![value.as_deref(); count]);
                        }
                        for i in TEXT..COLUMNS {
                            statement = statement.bind(vec![(i == TEXT).then_some(60i32); count]);
                        }
                        statement.execute(&mut *tx).await?;
                    }
                }
                let ms = start.elapsed().as_millis();
                let rows: i64 = sqlx::query_scalar(
                    "SELECT count(*) FROM output WHERE length(c0)=64 AND c14=60 AND c18 IS NULL",
                )
                .fetch_one(&mut *tx)
                .await?;
                ensure!(rows == ROWS as i64);
                tx.rollback().await?;
                println!("trial={trial} rows={rows} batch={size} copy={copy} ms={ms}");
            }
        }
    }
    Ok(())
}
