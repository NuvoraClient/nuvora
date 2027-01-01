mod accounts;
mod addons;
mod api;
mod appearance;
mod art;
mod auth;
mod backups;
mod catalog;
mod channels;
mod connections;
mod devices;
mod diagnostics;
mod direct;
mod events;
mod guide;
mod imports;
mod ingest;
mod library;
mod managed;
mod owner;
mod parties;
mod playback;
mod playlists;
mod plex;
mod profiles;
mod relay;
mod security;
mod settings;
mod sync;
mod tracks;

use anyhow::{Context, Result, ensure};
use api::{ApiResult, Budgets};
use axum::{
    Json, Router,
    extract::State,
    response::{IntoResponse, Response},
    routing::get,
};
use futures_util::future::{FutureExt, try_join_all};
use nuvora_database::{Mode, connect};
use serde_json::{Value, json};
use std::{env, net::SocketAddr, sync::Arc};
use tokio::net::TcpListener;

struct App {
    db: sqlx::PgPool,
    code: Option<String>,
    origin: Option<url::Url>,
    manifests: addons::Cache,
    art: art::Tickets,
    grants: relay::Grants,
    budgets: Budgets,
    vault: security::Vault,
    backups: backups::Storage,
    lookups: catalog::Lookups,
    guide_reads: library::GuideReads,
    imports: imports::Imports,
    home: std::path::PathBuf,
    metrics: diagnostics::Metrics,
    signals: Arc<events::Events>,
    parties: Arc<parties::Parties>,
    slow_ms: f64,
    spec: Value,
}
type Shared = Arc<App>;

#[tokio::main]
async fn main() -> Result<()> {
    diagnostics::init();
    let args: Vec<_> = env::args().skip(1).collect();
    let port: u16 = env::var("NUVORA_PORT")
        .unwrap_or_else(|_| "8787".into())
        .parse()?;
    if args == ["healthcheck"] {
        let status = reqwest::Client::builder()
            .no_proxy()
            .timeout(std::time::Duration::from_secs(4))
            .build()?
            .get(format!("http://127.0.0.1:{port}/health"))
            .send()
            .await?
            .status();
        ensure!(status.is_success(), "Health check failed");
        return Ok(());
    }
    let url = env::var("NUVORA_DATABASE_URL").context("Set NUVORA_DATABASE_URL for PostgreSQL")?;
    if args == ["rollback-lookup"]
        || args == ["rollback-indexes"]
        || args == ["rollback-schedule"]
        || args == ["rollback-progress"]
        || args == ["rollback-recovery"]
        || args == ["rollback-search"]
        || args == ["rollback-keys"]
        || args == ["rollback-rebuild"]
        || args == ["rollback-upgrade"]
        || args == ["rollback-storage"]
        || args == ["rollback-catalog"]
        || args == ["rollback-refresh"]
        || args == ["rollback-imports"]
    {
        if args != ["rollback-lookup"]
            && args != ["rollback-indexes"]
            && args != ["rollback-schedule"]
            && args != ["rollback-progress"]
            && args != ["rollback-recovery"]
            && args != ["rollback-search"]
            && args != ["rollback-keys"]
        {
            managed::storage::offline(&url).await?;
        }
        let target = if args == ["rollback-lookup"] {
            63
        } else if args == ["rollback-indexes"] {
            62
        } else if args == ["rollback-schedule"] {
            61
        } else if args == ["rollback-progress"] {
            60
        } else if args == ["rollback-recovery"] {
            59
        } else if args == ["rollback-search"] {
            58
        } else if args == ["rollback-keys"] {
            57
        } else if args == ["rollback-rebuild"] {
            56
        } else if args == ["rollback-upgrade"] {
            55
        } else if args == ["rollback-storage"] {
            54
        } else if args == ["rollback-imports"] {
            53
        } else if args == ["rollback-refresh"] {
            52
        } else {
            51
        };
        nuvora_database::rollback_catalog(&url, target)
            .await
            .map_err(|_| {
                anyhow::anyhow!(
                    "Catalog rollback failed. Check database permissions and schema version."
                )
            })?;
        println!("Database schema {target} is ready for the previous server.");
        return Ok(());
    }
    if !args.is_empty() {
        return owner::run(&url, &args).await;
    }
    let host = env::var("NUVORA_HOST").unwrap_or_else(|_| "127.0.0.1".into());
    let code = env::var("NUVORA_SETUP_CODE").ok().filter(|v| !v.is_empty());
    let origin = env::var("NUVORA_ORIGIN")
        .ok()
        .map(|s| url::Url::parse(&s))
        .transpose()?;
    if let Some(o) = &origin {
        ensure!(
            matches!(o.scheme(), "http" | "https")
                && o.username().is_empty()
                && o.password().is_none()
                && o.path() == "/"
                && o.query().is_none()
                && o.fragment().is_none(),
            "Invalid NUVORA_ORIGIN"
        );
    }
    ensure!(
        host == "127.0.0.1" || (origin.is_some() && code.as_ref().is_some_and(|s| s.len() >= 24)),
        "Set NUVORA_ORIGIN and a strong NUVORA_SETUP_CODE before binding externally"
    );
    let slow_ms = env::var("NUVORA_SLOW_QUERY_MS")
        .unwrap_or_else(|_| "250".into())
        .parse::<f64>()?;
    ensure!(
        slow_ms.is_finite() && slow_ms >= 0.,
        "Set NUVORA_SLOW_QUERY_MS to a non-negative number"
    );
    let home = env::var_os("NUVORA_HOME")
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|| ".nuvora".into());
    let mut dirs = std::fs::DirBuilder::new();
    #[cfg(unix)]
    std::os::unix::fs::DirBuilderExt::mode(&mut dirs, 0o700);
    dirs.recursive(true).create(&home)?;
    let vault =
        security::Vault::new(&env::var("NUVORA_MEDIA_KEY").context("Set NUVORA_MEDIA_KEY")?)?;
    let db = connect(&url, Mode::Upgrade).await.map_err(|e| {
        tracing::error!(
            event = "startup_failed",
            cause = if e.is::<sqlx::Error>() {
                "database unavailable or migration failed"
            } else {
                "unsupported schema"
            }
        );
        anyhow::anyhow!("Unable to initialize database")
    })?;
    let mut routes = api::Routes::new();
    routes.add("/health", "get", get(health));
    routes.add("/api/status", "get", get(status));
    auth::register(&mut routes);
    backups::register(&mut routes);
    addons::register(&mut routes);
    tracks::register(&mut routes);
    plex::register(&mut routes);
    art::register(&mut routes);
    relay::register(&mut routes);
    managed::register(&mut routes);
    direct::register(&mut routes);
    connections::register(&mut routes);
    settings::register(&mut routes);
    sync::register(&mut routes);
    playback::register(&mut routes);
    parties::register(&mut routes);
    guide::register(&mut routes);
    channels::register(&mut routes);
    playlists::register(&mut routes);
    catalog::register(&mut routes);
    library::register(&mut routes);
    ingest::register(&mut routes);
    diagnostics::register(&mut routes);
    appearance::register(&mut routes);
    devices::register(&mut routes);
    accounts::register(&mut routes);
    profiles::register(&mut routes);
    let signals = Arc::new(events::Events::default());
    let parties = Arc::new(parties::Parties::default());
    let state = Arc::new(App {
        slow_ms,
        db: db.clone(),
        origin,
        code,
        manifests: addons::Cache::default(),
        art: art::Tickets::default(),
        grants: relay::Grants::default(),
        budgets: Budgets::default(),
        vault,
        backups: backups::Storage::new(home.join("backups"))?,
        lookups: catalog::Lookups::default(),
        guide_reads: library::GuideReads::default(),
        imports: imports::Imports::default(),
        home: home.clone(),
        metrics: diagnostics::Metrics::new(home),
        signals: signals.clone(),
        parties: parties.clone(),
        spec: routes.spec,
    });
    let backup = tokio::spawn(backups::schedule(state.clone()));
    let sweeper = tokio::spawn(relay::sweep(state.clone()));
    let party_sweep = tokio::spawn(parties::sweep(state.clone()));
    let scheduler = state.clone();
    let router: Router = routes
        .router
        .route("/api/sync/events", get(events::upgrade))
        .route("/api/watch-parties/events", get(parties::upgrade))
        .route("/api/openapi.json", get(spec))
        .method_not_allowed_fallback(|| async { api::Error(404, "Not found") })
        .fallback_service(
            tower_http::services::ServeDir::new("dist/web")
                .precompressed_br()
                .precompressed_gzip(),
        )
        .layer(axum::extract::DefaultBodyLimit::max(8192))
        .layer(axum::middleware::from_fn_with_state(
            state.clone(),
            api::guard,
        ))
        .with_state(state);
    let listener = TcpListener::bind((host.as_str(), port)).await?;
    let address = listener.local_addr()?;
    let mut listeners = vec![listener];
    // Keep local clients on loopback without binding every network interface.
    if env::var("NUVORA_ALSO_LOOPBACK").as_deref() == Ok("1") {
        ensure!(
            matches!(address, SocketAddr::V4(addr) if addr.ip().is_private()),
            "A private IPv4 host is required for the additional loopback listener"
        );
        listeners.push(TcpListener::bind(("127.0.0.1", address.port())).await?);
    }
    managed::upgrade::register(&scheduler).await?;
    let indexing = tokio::spawn(managed::indexing::run(scheduler.clone()));
    let reclaim = tokio::spawn(managed::rebuild::reclaim(scheduler.clone()));
    let refresh = tokio::spawn(managed::schedule(scheduler));
    println!(
        "{}",
        json!({"service":"nuvora-server","address":format!("http://{address}")})
    );
    let stop = async move {
        shutdown().await;
        signals.stop();
        party_sweep.abort();
        parties.stop();
        sweeper.abort();
        refresh.abort();
        indexing.abort();
        reclaim.abort();
        backup.abort();
    }
    .shared();
    try_join_all(listeners.into_iter().map(|listener| {
        axum::serve(
            listener,
            router
                .clone()
                .into_make_service_with_connect_info::<SocketAddr>(),
        )
        .with_graceful_shutdown(stop.clone())
        .into_future()
    }))
    .await?;
    db.close().await;
    Ok(())
}
async fn shutdown() {
    #[cfg(unix)]
    {
        let mut term = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
            .expect("SIGTERM");
        tokio::select! {_=term.recv()=>{},_=tokio::signal::ctrl_c()=>{}}
    }
    #[cfg(not(unix))]
    let _ = tokio::signal::ctrl_c().await;
}
async fn health(State(app): State<Shared>) -> ApiResult {
    sqlx::query("SELECT 1").execute(&app.db).await?;
    Ok(Json(json!({"status":"ok"})).into_response())
}
async fn status(State(app): State<Shared>) -> ApiResult {
    let setup: bool = sqlx::query_scalar("SELECT NOT EXISTS (SELECT 1 FROM accounts WHERE admin)")
        .fetch_one(&app.db)
        .await?;
    let mut info = nuvora_core::compatibility();
    info["setupRequired"] = json!(setup);
    info["codeRequired"] = json!(app.code.is_some());
    Ok(Json(info).into_response())
}
async fn spec(State(app): State<Shared>) -> Response {
    Json(&app.spec).into_response()
}
