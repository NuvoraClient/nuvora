//! Request-scoped database timing and redacted failure reports. Never log SQL,
//! parameter values, driver messages, provider addresses or request headers.
use axum::{http::Method, response::Response};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{cell::RefCell, time::Instant};

#[derive(Default)]
struct Report {
    timing: bool,
    count: u64,
    total: f64,
    pool_ms: f64,
    cancellations: u32,
    slowest: Query,
    failure: Value,
}
tokio::task_local! { static REPORT:RefCell<Report>; }

#[derive(Default)]
struct Query {
    elapsed: f64,
    sql: String,
}
impl tracing::field::Visit for Query {
    fn record_f64(&mut self, field: &tracing::field::Field, value: f64) {
        if field.name() == "elapsed_secs" {
            self.elapsed = value * 1000.;
        }
    }
    fn record_str(&mut self, field: &tracing::field::Field, value: &str) {
        if (field.name() == "summary" && self.sql.is_empty())
            || (field.name() == "db.statement" && !value.is_empty())
        {
            self.sql.clear();
            self.sql.push_str(value.trim());
        }
    }
    fn record_debug(&mut self, _: &tracing::field::Field, _: &dyn std::fmt::Debug) {}
}
impl Query {
    fn describe(&self) -> Value {
        let operation = self
            .sql
            .split_ascii_whitespace()
            .next()
            .unwrap_or("")
            .to_ascii_uppercase();
        let verb = match operation.as_str() {
            op @ ("SELECT" | "UPDATE" | "INSERT" | "DELETE" | "WITH" | "SET" | "CREATE"
            | "ANALYZE" | "COPY") => op,
            _ => "OTHER",
        };
        let mut info = json!({"operation":verb,"queryId":hex::encode(&Sha256::digest(self.sql.as_bytes())[..6])});
        for label in [
            "guide.schedule",
            "guide.search",
            "guide.heads",
            "guide.groups",
            "guide.ties",
            "guide.totals",
            "guide.summary",
            "guide.channels",
            "guide.previous",
            "library.versions",
            "catalog.matches",
            "catalog.shows",
            "catalog.episodes",
            "playlist.append",
            "playlist.episodes",
            "playlist.reconcile",
            "playlist.selection",
            "playlist.publish",
            "library.page",
            "playlist.shows",
        ] {
            if self.sql.contains(&format!("/* {label} */")) {
                info["label"] = json!(label);
                break;
            }
        }
        info
    }
}
struct QueryLayer;
impl<S: tracing::Subscriber> tracing_subscriber::Layer<S> for QueryLayer {
    fn on_event(&self, event: &tracing::Event<'_>, _: tracing_subscriber::layer::Context<'_, S>) {
        if event.metadata().target() != "sqlx::query" {
            return;
        }
        let _ = REPORT.try_with(|state| {
            let mut report = state.borrow_mut();
            if !report.timing {
                return;
            }
            let mut query = Query::default();
            event.record(&mut query);
            report.count += 1;
            report.total += query.elapsed;
            if query.elapsed > report.slowest.elapsed {
                report.slowest = query;
            }
        });
    }
}
pub fn init() {
    use tracing_subscriber::{filter::filter_fn, prelude::*};
    tracing_subscriber::registry()
        .with(QueryLayer.with_filter(filter_fn(|m| m.target() == "sqlx::query")))
        .with(
            tracing_subscriber::fmt::layer()
                .json()
                .with_target(false)
                .with_filter(filter_fn(|m| {
                    m.target().starts_with("nuvora_") && *m.level() <= tracing::Level::INFO
                })),
        )
        .init()
}

fn cause(code: &str) -> &'static str {
    match code {
        "08006" => "Database connection lost",
        "22001" => "Value exceeds column length",
        "22003" => "Numeric value out of range",
        "22P02" => "Invalid database input syntax",
        "23502" => "Required column is null",
        "23503" => "Foreign key violation",
        "23505" => "Unique constraint violation",
        "23514" => "Check constraint violation",
        "28P01" => "Database authentication failed",
        "40001" => "Serialization failure",
        "40P01" => "Database deadlock",
        "42501" => "Insufficient database privileges",
        "42601" => "SQL syntax error",
        "42703" => "Undefined column",
        "42P01" => "Undefined table",
        "42883" => "Undefined function or operator",
        "53100" => "Database disk full",
        "53200" => "Database out of memory",
        "53300" => "Too many database connections",
        "55P03" => "Database lock unavailable",
        "57014" => "Query cancelled or timed out",
        "57P01" => "Database shutting down",
        _ => "Unexpected database failure (message withheld)",
    }
}
#[track_caller]
pub fn database_error(error: &sqlx::Error) {
    use sqlx::postgres::{PgDatabaseError, PgErrorPosition};
    let mut info = json!({"type":"DatabaseError","message":cause("")});
    let location = std::panic::Location::caller();
    if location.file().starts_with("server/src/") {
        info["frames"] = json!([location.to_string()]);
    }
    if let Some(db) = error
        .as_database_error()
        .and_then(|e| e.try_downcast_ref::<PgDatabaseError>())
    {
        let code = db.code();
        if code.len() == 5
            && code
                .bytes()
                .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit())
        {
            info["code"] = json!(code);
            info["message"] = json!(cause(code));
        }
        for (field, raw) in [
            ("column", db.column()),
            ("table", db.table()),
            ("constraint", db.constraint()),
        ] {
            if let Some(name) = raw
                && (1..=63).contains(&name.len())
                && name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
            {
                info[field] = json!(name);
            }
        }
        if let Some(PgErrorPosition::Original(pos)) = db.position() {
            info["position"] = json!(pos);
        }
    }
    if REPORT.try_with(|r| r.borrow_mut().failure = info).is_err() {
        tracing::error!(event = "database_error");
    }
}
pub fn provider_error(error: &anyhow::Error) {
    if let Some(nuvora_providers::transport::Status(code)) = error.downcast_ref() {
        let info = json!({
            "type":"ProviderError",
            "message":"Provider rejected request",
            "cause":{"providerStatus":code}
        });
        let _ = REPORT.try_with(|r| r.borrow_mut().failure = info);
    }
}

pub fn pool_wait(elapsed: std::time::Duration) {
    let _ = REPORT.try_with(|r| r.borrow_mut().pool_ms += elapsed.as_secs_f64() * 1000.);
}
pub fn cancelled() {
    let _ = REPORT.try_with(|r| r.borrow_mut().cancellations += 1);
}
pub async fn measure(
    threshold: f64,
    method: &Method,
    route: &str,
    id: &str,
    request: impl Future<Output = Response>,
) -> Response {
    let start = Instant::now();
    let state = RefCell::new(Report {
        timing: threshold > 0.,
        ..Default::default()
    });
    REPORT
        .scope(state, async {
            let response = request.await;
            REPORT.with(|state| {
                state
                    .borrow()
                    .finish(threshold, method, route, id, &response, start);
            });
            response
        })
        .await
}

impl Report {
    fn finish(
        &self,
        threshold: f64,
        method: &Method,
        route: &str,
        id: &str,
        response: &Response,
        start: Instant,
    ) {
        let slow = self.timing && self.total + self.pool_ms >= threshold;
        let failure = response.status().is_server_error()
            && !response
                .headers()
                .get("x-nuvora-error")
                .is_some_and(|value| value == "SEARCH_INDEXING");
        if !slow && !failure {
            return;
        }
        let method = match method.as_str() {
            m @ ("GET" | "POST" | "DELETE" | "PUT" | "HEAD" | "PATCH" | "OPTIONS") => m,
            _ => "OTHER",
        };
        let mut context = json!({
            "requestId": id,
            "method": method,
            "route": route,
            "status": response.status().as_u16(),
            "pickerPoolWaitMs":self.pool_ms.round() as u64,
            "pickerCancellations":self.cancellations,
            "durationMs": start.elapsed().as_millis() as u64
        });
        if slow {
            let mut warning = context.clone();
            warning["event"] = json!("slow_database");
            warning["databaseMs"] = json!(self.total.round() as u64);
            warning["queryCount"] = json!(self.count);
            warning["slowestMs"] = json!(self.slowest.elapsed.round() as u64);
            warning["query"] = self.slowest.describe();
            eprintln!("{warning}");
        }
        if failure {
            context["event"] = json!("server_error");
            if let Some(info) = self.failure.as_object() {
                context.as_object_mut().unwrap().extend(info.clone());
                if self.count == 1 && info["type"] == "DatabaseError" {
                    context["query"] = self.slowest.describe();
                }
            } else {
                context["message"] = json!("Unexpected failure (message withheld)");
            }
            eprintln!("{context}");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn upstream_status_is_preserved_without_the_error_chain() {
        REPORT
            .scope(RefCell::new(Report::default()), async {
                let failure = anyhow::Error::new(nuvora_providers::transport::Status(403))
                    .context("private upstream request");
                provider_error(&failure);
                REPORT.with(|r| {
                    let report = r.borrow();
                    assert_eq!(report.failure["cause"]["providerStatus"], 403);
                    assert!(!report.failure.to_string().contains("private"));
                });
            })
            .await
    }
    #[test]
    fn statement_metadata_is_bounded() {
        let query = Query {
            elapsed: 1.,
            sql: "WITH RECURSIVE /* guide.groups */ secret(x) AS (SELECT 'private') SELECT * FROM secret".into(),
        };
        let brief = query.describe();
        assert_eq!(brief["operation"], "WITH");
        assert_eq!(brief["label"], "guide.groups");
        assert_eq!(brief["queryId"].as_str().unwrap().len(), 12);
        assert!(!brief.to_string().contains("secret") && !brief.to_string().contains("private"));
    }
}
