use anyhow::{Context, Result, bail, ensure};
use ipnet::IpNet;
use reqwest::{Client, Method, RequestBuilder, Response, header::HeaderMap};
use serde_json::{Value, json};
use std::{net::IpAddr, sync::LazyLock, time::Duration};
use url::Url;

// One cache per catalog download. Each request still validates every DNS
// answer and reuses the pool only for the exact validated destination.
type Pinned = (url::Origin, std::net::SocketAddr, Client);
tokio::task_local! {static POOL:std::cell::RefCell<Option<Pinned>>;}
pub async fn with_pool<T>(work: impl Future<Output = T>) -> T {
    POOL.scope(Default::default(), work).await
}

#[derive(Debug)]
pub struct Status(pub u16);
#[derive(Debug)]
pub(crate) struct RetryAfter(pub u64);
impl std::fmt::Display for RetryAfter {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Provider requested backoff")
    }
}
impl std::fmt::Display for Status {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "Provider rejected request")
    }
}
impl std::error::Error for Status {}
#[derive(Clone)]
pub struct Provider {
    pub media: Option<Value>,
    pub kind: String,
    pub endpoint: Value,
    pub lan: bool,
}

fn permitted(ip: IpAddr, local: bool) -> bool {
    static RESERVED: LazyLock<Vec<IpNet>> = LazyLock::new(|| {
        [
            "0.0.0.0/8",
            "100.64.0.0/10",
            "127.0.0.0/8",
            "169.254.0.0/16",
            "192.0.0.0/24",
            "192.0.2.0/24",
            "192.88.99.0/24",
            "198.18.0.0/15",
            "198.51.100.0/24",
            "203.0.113.0/24",
            "224.0.0.0/3",
            "2001::/23",
            "2001:db8::/32",
            "2002::/16",
            "3fff::/20",
        ]
        .iter()
        .map(|s| s.parse().unwrap())
        .collect()
    });
    let ip = ip.to_canonical();
    if super::share::private(ip) {
        return local;
    }
    if let IpAddr::V6(v) = ip
        && v.octets()[0] & 0xe0 != 0x20
    {
        return false;
    }
    !RESERVED.iter().any(|network| network.contains(&ip))
}
pub fn media_header(kind: &str, device: &str) -> String {
    let name = if kind == "emby" {
        "Emby"
    } else {
        "MediaBrowser"
    };
    format!(r#"{name} Client="Nuvora", Device="Nuvora Server", DeviceId="{device}", Version="1.0""#)
}
impl Provider {
    pub fn field(&self, name: &str) -> &str {
        self.endpoint[name].as_str().unwrap_or("")
    }
    pub fn root(&self) -> Result<Url> {
        Ok(Url::parse(self.field("url"))?)
    }
    pub fn address(&self, link: &str) -> Result<(Url, bool)> {
        let target = nuvora_iptv::direct(link).context("Invalid address")?;
        ensure!(target.fragment().is_none() && target.port() != Some(0));
        let configured = ["url", "guide", "playlist"]
            .iter()
            .any(|name| Url::parse(self.field(name)).is_ok_and(|u| u.origin() == target.origin()));
        ensure!(configured || target.scheme() == "https");
        Ok((target, configured && self.lan))
    }
    fn authorize(&self, mut req: RequestBuilder, target: &Url) -> Result<RequestBuilder> {
        if target.origin() != self.root()?.origin() {
            return Ok(req);
        }
        let key = self.field("key");
        let device = self.field("device");
        if self.kind == "webdav" && !self.field("username").is_empty() {
            return Ok(req.basic_auth(self.field("username"), Some(self.field("password"))));
        }
        if key.is_empty() {
            return Ok(req);
        }
        Ok(match self.kind.as_str() {
            "omdb" | "tvdb" | "stalker" | "m3u" | "xtream" => req,
            "fanart" => req.header("api-key", key),
            "plex" => {
                if !device.is_empty() {
                    req = req.header("X-Plex-Client-Identifier", device);
                }
                req.header("X-Plex-Token", key)
            }
            "jellyfin" if !device.is_empty() => req.header(
                "authorization",
                format!(r#"{}, Token="{key}""#, media_header(&self.kind, device)),
            ),
            "jellyfin" | "emby" => {
                if !device.is_empty() {
                    req = req.header("X-Emby-Authorization", media_header(&self.kind, device));
                }
                req.header("X-Emby-Token", key)
            }
            _ => req.bearer_auth(key),
        })
    }
    pub async fn get(&self, link: &str, range: Option<&str>) -> Result<Response> {
        self.send(link, Method::GET, range, None, None).await
    }
    pub async fn list(&self, link: &str) -> Result<Response> {
        self.send(link, Method::from_bytes(b"PROPFIND")?, None, None, None)
            .await
    }
    pub async fn caption_stream(&self, link: &str) -> Result<Response> {
        self.send(link, Method::GET, None, Some(HeaderMap::new()), None)
            .await
    }
    pub async fn caption(&self, link: &str) -> Result<Vec<u8>> {
        tokio::time::timeout(Duration::from_secs(10), async {
            bounded(self.caption_stream(link).await?, 1 << 20).await
        })
        .await?
    }
    #[cfg(feature = "test-fixture")]
    pub async fn api(&self, path: &str, headers: HeaderMap, body: Option<String>) -> Result<Value> {
        crate::test_fixture::reply(self, path, &headers, body.as_deref()).await
    }
    #[cfg(not(feature = "test-fixture"))]
    pub async fn api(&self, path: &str, headers: HeaderMap, body: Option<String>) -> Result<Value> {
        let url = self.root()?.join(path)?;
        ensure!(url.origin() == self.root()?.origin());
        let method = if body.is_some() {
            Method::POST
        } else {
            Method::GET
        };
        tokio::time::timeout(
            Duration::from_secs(if self.kind == "addon" && path.starts_with("stream/") {
                20
            } else {
                12
            }),
            async {
                let res = self
                    .send(url.as_str(), method, None, Some(headers), body)
                    .await?;
                if res.status().as_u16() == 204 {
                    return Ok(Value::Null);
                }
                Ok(serde_json::from_slice(&bounded(res, 8 << 20).await?)?)
            },
        )
        .await?
    }
    pub async fn login(&self, device: &str) -> Result<Value> {
        let emby = self.kind == "emby";
        let mut headers = HeaderMap::new();
        headers.insert(
            if emby {
                "x-emby-authorization"
            } else {
                "authorization"
            },
            media_header(&self.kind, device).parse()?,
        );
        headers.insert("content-type", "application/json".parse()?);
        let path = if emby {
            "/emby/Users/AuthenticateByName"
        } else {
            "/Users/AuthenticateByName"
        };
        let data = self
            .api(
                path,
                headers,
                Some(
                    json!({"Username":self.field("username"),"Pw":self.field("password")})
                        .to_string(),
                ),
            )
            .await?;
        let user = data["User"]["Id"].as_str().context("Expected user")?;
        let key = data["AccessToken"].as_str().context("Expected token")?;
        ensure!(
            (1..=128).contains(&user.len())
                && user
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b))
        );
        ensure!(
            (1..=2048).contains(&key.len())
                && key
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"._~+=/-".contains(&b))
        );
        Ok(json!({"url":self.field("url"),"username":user,"key":key,"device":device}))
    }
    pub(crate) async fn portal(
        &self,
        action: &str,
        cmd: Option<&str>,
        token: Option<&str>,
    ) -> Result<Response> {
        ensure!(
            self.kind == "stalker" && super::endpoint("stalker", "full", &self.endpoint).is_ok()
        );
        let mut url = self.root()?;
        let kind = if matches!(action, "handshake" | "get_profile") {
            "stb"
        } else {
            "itv"
        };
        url.query_pairs_mut()
            .append_pair("type", kind)
            .append_pair("action", action);
        if let Some(cmd) = cmd {
            url.query_pairs_mut().append_pair("cmd", cmd);
        }
        url.query_pairs_mut().append_pair("JsHttpRequest", "1-xml");
        let mut headers = HeaderMap::new();
        headers.insert("cookie", format!("mac={}", self.field("mac")).parse()?);
        if let Some(token) = token {
            headers.insert("authorization", format!("Bearer {token}").parse()?);
        }
        self.send(url.as_str(), Method::GET, None, Some(headers), None)
            .await
    }
    async fn send(
        &self,
        link: &str,
        method: Method,
        range: Option<&str>,
        headers: Option<HeaderMap>,
        body: Option<String>,
    ) -> Result<Response> {
        self.request(link, method, range, headers, body, None).await
    }
    pub(crate) async fn conditional(&self, link: &str, tag: Option<&str>) -> Result<Response> {
        self.request(link, Method::GET, None, None, None, Some(tag))
            .await
    }
    async fn request(
        &self,
        link: &str,
        method: Method,
        range: Option<&str>,
        headers: Option<HeaderMap>,
        body: Option<String>,
        catalog: Option<Option<&str>>,
    ) -> Result<Response> {
        let mut current = link.to_owned();
        let mut anonymous = false;
        for hop in 0..=3 {
            let (target, local) = self.address(&current)?;
            let host = target
                .host_str()
                .context("Missing host")?
                .trim_matches(['[', ']']);
            let port = target.port_or_known_default().context("Missing port")?;
            let mut answers = tokio::time::timeout(
                Duration::from_secs(8),
                tokio::net::lookup_host((host, port)),
            )
            .await??;
            let first = answers.next().context("Missing address")?;
            ensure!(
                permitted(first.ip(), local) && answers.all(|a| permitted(a.ip(), local)),
                "Address unavailable"
            );
            let client = if let Some(client) = POOL
                .try_with(|p| {
                    p.borrow()
                        .as_ref()
                        .filter(|(origin, addr, _)| *origin == target.origin() && *addr == first)
                        .map(|(_, _, c)| c.clone())
                })
                .ok()
                .flatten()
            {
                client
            } else {
                let client = Client::builder()
                    .no_proxy()
                    .redirect(reqwest::redirect::Policy::none())
                    .connect_timeout(Duration::from_secs(12))
                    .read_timeout(Duration::from_secs(20))
                    .resolve(host, first)
                    .pool_max_idle_per_host(2)
                    .build()?;
                let _ =
                    POOL.try_with(|p| p.replace(Some((target.origin(), first, client.clone()))));
                client
            };
            let mut req = client
                .request(method.clone(), target.clone())
                .header(
                    "accept-encoding",
                    if catalog.is_some() {
                        "gzip"
                    } else {
                        "identity"
                    },
                )
                .header("user-agent", "Nuvora/1");
            if hop == 0
                && let Some(tag) = catalog.flatten()
            {
                req = req.header("if-none-match", tag);
            }
            if !anonymous {
                req = self.authorize(req, &target)?;
                if let Some(h) = &self.media
                    && h["origin"] == target.origin().ascii_serialization()
                    && let Some(values) = h["request"].as_object()
                {
                    let mut extra = HeaderMap::new();
                    for (key, value) in values {
                        let name = reqwest::header::HeaderName::from_bytes(key.as_bytes())?;
                        ensure!(matches!(
                            name.as_str(),
                            "accept-language" | "user-agent" | "origin" | "referer"
                        ));
                        extra.insert(name, value.as_str().context("Invalid header")?.parse()?);
                    }
                    req = req.headers(extra);
                }
            }
            if let Some(extra) = &headers {
                req = req
                    .header("accept", "application/json")
                    .headers(extra.clone());
            }
            if let Some(body) = &body {
                req = req.body(body.clone());
            }
            if method.as_str() == "PROPFIND" {
                req = req.header("depth", "1");
            }
            if let Some(r) = range
                && r.strip_prefix("bytes=")
                    .and_then(|s| s.split_once('-'))
                    .is_some_and(|(a, b)| {
                        [a, b]
                            .iter()
                            .all(|s| s.len() <= 18 && s.bytes().all(|b| b.is_ascii_digit()))
                    })
            {
                req = req.header("range", r);
            }
            let response = req.send().await?;
            let status = response.status().as_u16();
            if matches!(status, 429 | 503)
                && let Some(retry) = response
                    .headers()
                    .get("retry-after")
                    .and_then(|h| h.to_str().ok())
            {
                let seconds = retry
                    .parse()
                    .ok()
                    .or_else(|| {
                        httpdate::parse_http_date(retry).ok().map(|t| {
                            t.duration_since(std::time::SystemTime::now())
                                .unwrap_or_default()
                                .as_secs()
                                + 1
                        })
                    })
                    .unwrap_or(1);
                return Err(anyhow::Error::new(Status(status)).context(RetryAfter(seconds)));
            }
            if status == 304 && hop == 0 && catalog.flatten().is_some() {
                return Ok(response);
            }
            if hop < 3
                && method == Method::GET
                && headers.is_none()
                && matches!(status, 301 | 302 | 303 | 307 | 308)
            {
                let next = target.join(
                    response
                        .headers()
                        .get("location")
                        .context("Missing location")?
                        .to_str()?,
                )?;
                let changed = target.origin() != next.origin();
                ensure!(
                    !changed || next.scheme() == "https",
                    "Unsafe provider redirect"
                );
                anonymous |= changed;
                current = next.to_string();
                continue;
            }
            ensure!(
                match method.as_str() {
                    "PROPFIND" => status == 207,
                    "POST" => matches!(status, 200 | 201 | 204),
                    _ => matches!(status, 200 | 206),
                },
                Status(status)
            );
            return Ok(response);
        }
        bail!("Too many redirects")
    }
}
pub async fn bounded(mut res: Response, limit: usize) -> Result<Vec<u8>> {
    let mut data = Vec::new();
    while let Some(chunk) = res.chunk().await? {
        ensure!(
            data.len() + chunk.len() <= limit,
            "Provider response too large"
        );
        data.extend_from_slice(&chunk);
    }
    Ok(data)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn protected_targets() {
        for ip in [
            "127.0.0.1",
            "0.0.0.0",
            "::1",
            "::",
            "169.254.169.254",
            "::ffff:127.0.0.1",
            "fe80::1",
            "100.64.1.2",
            "192.0.2.1",
            "2001:db8::1",
            "239.0.0.1",
        ] {
            assert!(!permitted(ip.parse().unwrap(), true), "{ip}");
        }
        for ip in ["192.168.0.1", "10.0.0.1", "172.16.0.1", "fd00::1"] {
            assert!(!permitted(ip.parse().unwrap(), false));
            assert!(permitted(ip.parse().unwrap(), true));
        }
        let p = Provider {
            media: None,
            kind: "m3u".into(),
            endpoint: json!({"url":"http://source.test/list"}),
            lan: true,
        };
        assert!(!p.address("https://elsewhere.test/").unwrap().1);
        assert!(p.address("http://elsewhere.test/").is_err());
        assert!(p.address("http://source.test/segment").unwrap().1);
    }
}
