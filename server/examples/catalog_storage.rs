//! Compare publication work only, using a fresh disposable database for each strategy.
//! Feed validation and network costs are covered separately by bench:managed.
use aes_gcm::{Aes256Gcm, KeyInit, Nonce, aead::Aead};
use anyhow::{Result, ensure};
use base64::{Engine, engine::general_purpose::STANDARD};
use sha2::{Digest, Sha256};
use sqlx::{Connection, PgConnection};
use std::{env, time::Instant};

const INDEXES: &str = r"
CREATE UNIQUE INDEX ON candidate(generation,slot);
CREATE UNIQUE INDEX ON candidate(generation,identity);
CREATE INDEX ON candidate(generation,kind,slot);
CREATE INDEX ON candidate(generation,group_id);
CREATE INDEX ON candidate(generation,content_ref) WHERE content_ref IS NOT NULL;
CREATE INDEX ON candidate(generation,series,season,episode) WHERE series IS NOT NULL;
CREATE INDEX ON candidate(generation,ref) WHERE ref IS NOT NULL;
CREATE INDEX ON candidate(generation,provider) WHERE ref IS NOT NULL;
CREATE INDEX ON candidate(generation,catalog_show(title),ref) WHERE ref IS NOT NULL;
CREATE INDEX ON candidate(generation,catalog_key(title,provider,kind,season,episode)) WHERE ref IS NULL;
CREATE INDEX ON candidate USING gin(to_tsvector('simple',title || ' ' || category)) WHERE ref IS NULL;
CREATE INDEX ON candidate USING gin(lower(title) gin_trgm_ops);
CREATE INDEX ON candidate(guide_art_title(title)) WHERE logo IS NOT NULL;
";
struct Row {
    slot: i32,
    fields: [Option<String>; 14],
}
fn generate(n: i32, size: i32, cipher: &Aes256Gcm) -> Result<Row> {
    let movies = size - size / 10;
    let show = n > movies;
    let id = if show { n - movies } else { n };
    let url = if show {
        format!("nuvora-show:{id}")
    } else {
        format!("https://fixture.invalid/movie/example/synthetic-password-for-local-test/{id}.mp4")
    };
    let title = if show {
        format!("Series {id} (2024)")
    } else if id == movies {
        "It (2017)".into()
    } else if id % 10 == 0 {
        format!("Star {id} (2025)")
    } else {
        format!("Movie {id} (2025)")
    };
    let mut nonce = [0u8; 12];
    getrandom::fill(&mut nonce).map_err(|_| anyhow::anyhow!("randomness unavailable"))?;
    let encrypted = cipher
        .encrypt(Nonce::from_slice(&nonce), url.as_bytes())
        .map_err(|_| anyhow::anyhow!("encryption failed"))?;
    let digest = |input: &str| hex::encode(Sha256::digest(input.as_bytes()));
    Ok(Row {
        slot: n,
        fields: [
            Some(digest(&format!("1|1|{url}"))),
            Some(STANDARD.encode([nonce.as_slice(), &encrypted].concat())),
            Some(digest(&format!("{title}|{url}"))),
            Some(title),
            Some(if show { "episode" } else { "vod" }.into()),
            Some("Demo".into()),
            Some("1".into()),
            Some(if show {
                format!("tmdb:{}", 1000000 + id)
            } else {
                String::new()
            }),
            None,
            None,
            show.then(|| id.to_string()),
            show.then(|| "1700000000".into()),
            None,
            None,
        ],
    })
}
fn bytes(out: &mut Vec<u8>, val: Option<&[u8]>) {
    out.extend_from_slice(&val.map_or(-1i32, |s| s.len() as i32).to_be_bytes());
    if let Some(s) = val {
        out.extend_from_slice(s);
    }
}
async fn insert(db: &mut PgConnection, rows: &[Row], legacy: bool) -> Result<()> {
    let sql = if legacy {
        include_str!("../src/sql/initial-library.sql")
    } else {
        "INSERT INTO candidate SELECT 1,slot,decode(fp,'hex'),address,decode(content,'hex'),title,kind,category,code::int,provider,logo,art,ref,modified,zone,series,duration,days,season,episode,connections FROM unnest($1::int[],$2::text[],$3::text[],$4::text[],$5::text[],$6::text[],$7::text[],$8::text[],$9::text[],$10::text[],$11::text[],$12::text[],$13::text[],$14::text[],$15::text[],$16::int[],$17::int[],$18::int[],$19::int[],$20::int[]) x(slot,fp,address,content,title,kind,category,code,provider,logo,art,ref,modified,zone,series,duration,days,season,episode,connections)"
    };
    let mut q = sqlx::query(sql);
    q = if legacy {
        q.bind(1i32).bind(1i32).bind(true).bind(1i32).bind(1i32)
    } else {
        q.bind(rows.iter().map(|r| r.slot).collect::<Vec<_>>())
    };
    for i in 0..14 {
        q = q.bind(
            rows.iter()
                .map(|r| r.fields[i].as_deref())
                .collect::<Vec<_>>(),
        );
    }
    for _ in 0..5 {
        q = q.bind(vec![None::<i32>; rows.len()]);
    }
    q.execute(db).await?;
    Ok(())
}
#[tokio::main]
async fn main() -> Result<()> {
    let url = env::var("NUVORA_TEST_DATABASE_URL")?;
    let parsed = url::Url::parse(&url)?;
    ensure!(
        env::var("NUVORA_DATABASE_URL")? == url
            && parsed.host_str() == Some("127.0.0.1")
            && parsed.path() == "/nuvora_test"
            && parsed.query().is_none()
            && parsed.scheme() == "postgresql"
    );
    let mode = env::args().nth(1).unwrap_or_default();
    ensure!(matches!(mode.as_str(), "legacy" | "typed" | "copy"));
    let size = env::args()
        .nth(2)
        .unwrap_or("100000".into())
        .parse::<i32>()?;
    ensure!((10_000..=1_000_000).contains(&size));
    let legacy = mode == "legacy";
    let copy = mode == "copy";
    let pool = nuvora_database::connect(&url, nuvora_database::Mode::Upgrade).await?;
    let mut db = pool.acquire().await?;
    sqlx::raw_sql("INSERT INTO accounts(username,password,admin) VALUES('example','unused',true); INSERT INTO profiles(id,name) VALUES (1,'Example'); INSERT INTO playlists(owner,name) VALUES(1,'Example');").execute(&mut *db).await?;
    let cipher = Aes256Gcm::new_from_slice(&hex::decode(env::var("NUVORA_MEDIA_KEY")?)?)
        .map_err(|_| anyhow::anyhow!("invalid test key"))?;
    let lsn: String = sqlx::query_scalar("SELECT pg_current_wal_insert_lsn()::text")
        .fetch_one(&mut *db)
        .await?;
    let start = Instant::now();
    let mut tx = db.begin().await?;
    if !legacy {
        sqlx::query("CREATE TABLE candidate(generation integer NOT NULL,slot integer NOT NULL,identity bytea NOT NULL,address text,content_ref bytea,title text NOT NULL,kind text NOT NULL,category text NOT NULL,group_id integer NOT NULL,provider text,logo text,art text,ref text,modified text,zone text,series text,duration int,days int,season int,episode int,connections int)").execute(&mut *tx).await?;
        if !copy {
            sqlx::raw_sql(INDEXES).execute(&mut *tx).await?;
        }
    }
    let batch = |offset: i32| {
        (offset + 1..=size.min(offset + 1000))
            .map(|n| generate(n, size, &cipher))
            .collect::<Result<Vec<_>>>()
    };
    if copy {
        let mut sink = tx
            .copy_in_raw("COPY candidate FROM STDIN (FORMAT binary)")
            .await?;
        let mut buf = b"PGCOPY\n\xff\r\n\0\0\0\0\0\0\0\0\0".to_vec();
        for offset in (0..size).step_by(1000) {
            for row in batch(offset)? {
                buf.extend_from_slice(&21i16.to_be_bytes());
                bytes(&mut buf, Some(&1i32.to_be_bytes()));
                bytes(&mut buf, Some(&row.slot.to_be_bytes()));
                for (i, v) in row.fields.iter().enumerate() {
                    match (i, v) {
                        (0 | 2, Some(s)) => bytes(&mut buf, Some(&hex::decode(s)?)),
                        (6, _) => bytes(&mut buf, Some(&1i32.to_be_bytes())),
                        _ => bytes(&mut buf, v.as_deref().map(str::as_bytes)),
                    }
                }
                for _ in 0..5 {
                    bytes(&mut buf, None);
                }
            }
            sink.send(&buf[..]).await?;
            buf.clear();
        }
        sink.send(&(-1i16).to_be_bytes()[..]).await?;
        ensure!(sink.finish().await? == size as u64);
    } else {
        for offset in (0..size).step_by(1000) {
            insert(&mut tx, &batch(offset)?, legacy).await?;
        }
    }
    let load = start.elapsed().as_millis();
    if copy {
        sqlx::raw_sql(INDEXES).execute(&mut *tx).await?;
    }
    let indexed = start.elapsed().as_millis();
    if legacy {
        sqlx::query(include_str!("../src/sql/analyze-media.sql"))
            .execute(&mut *tx)
            .await?;
        sqlx::query("ANALYZE playlist_items,lineup,playlist_shows")
            .execute(&mut *tx)
            .await?;
    } else {
        sqlx::query("ANALYZE candidate").execute(&mut *tx).await?;
    }
    tx.commit().await?;
    let total = start.elapsed().as_millis();
    let (wal,disk):(i64,i64)=sqlx::query_as("SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),$1::text::pg_lsn)::bigint,pg_database_size(current_database())").bind(&lsn).fetch_one(&mut *db).await?;
    let from = if legacy {
        "playlist_items"
    } else {
        "candidate"
    };
    let hits:i64=sqlx::query_scalar(&format!("SELECT count(*) FROM {from} WHERE catalog_key(title,provider,kind,season,episode)='name:it:2017' AND {}",if legacy{"usable AND kind IN ('episode','vod')"}else{"ref IS NULL"})).fetch_one(&mut *db).await?;
    ensure!(hits == 1);
    let count: i64 = sqlx::query_scalar(if legacy {
        "SELECT items+shows FROM playlist_stats WHERE playlist=1"
    } else {
        "SELECT count(*) FROM candidate"
    })
    .fetch_one(&mut *db)
    .await?;
    ensure!(count == size as i64);
    println!(
        "strategy={mode} rows={size} totalMs={total} loadMs={load} indexMs={} walBytes={wal} dbBytes={disk}",
        indexed - load
    );
    Ok(())
}
