//! Debug-only synthetic JSON provider used by the server and Android contract tests.
//! The URL, credentials and redirects supplied by the simulated provider are never followed.
use crate::transport::Provider;
use anyhow::{Result, ensure};
use reqwest::{Client, header::HeaderMap, redirect::Policy};
use serde_json::{Value, json};
use std::{collections::BTreeMap, env, time::Duration};

pub async fn reply(
    p: &Provider,
    path: &str,
    headers: &HeaderMap,
    body: Option<&str>,
) -> Result<Value> {
    let test_db = url::Url::parse(&env::var("NUVORA_TEST_DATABASE_URL")?)?;
    ensure!(test_db.host_str() == Some("127.0.0.1") && test_db.path() == "/nuvora_test");
    let port: u16 = env::var("NUVORA_TEST_PROVIDER_PORT")?.parse()?;
    let key = env::var("NUVORA_TEST_PROVIDER_KEY")?;
    ensure!(key.len() == 64 && port > 0);
    let headers: BTreeMap<_, _> = headers
        .iter()
        .map(|(k, v)| Ok((k.as_str(), v.to_str()?)))
        .collect::<Result<_>>()?;
    let request = json!({
        "provider":{"kind":p.kind,"endpoint":p.endpoint,"lan":p.lan},
        "path":path,
        "options":{"headers":headers,"body":body}
    });
    Ok(Client::builder()
        .no_proxy()
        .redirect(Policy::none())
        .timeout(Duration::from_secs(12))
        .build()?
        .post(format!("http://127.0.0.1:{port}/fixture"))
        .bearer_auth(key)
        .json(&request)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?)
}
