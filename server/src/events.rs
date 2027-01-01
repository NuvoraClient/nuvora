//! Sockets only carry invalidations. Clients must re-authorize every data pull.
use crate::{Shared, api::*, auth::access};
use axum::{
    extract::{
        State,
        ws::{Message, WebSocket, WebSocketUpgrade},
    },
    http::HeaderMap,
};
use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, Mutex},
};
use tokio::sync::watch;

#[derive(Clone)]
struct Listener {
    digest: String,
    profile: i32,
    sender: watch::Sender<bool>,
}
#[derive(Default)]
pub struct Events(Mutex<HashMap<uuid::Uuid, Listener>>);
impl Events {
    pub fn stop(&self) {
        if let Ok(mut sockets) = self.0.lock() {
            sockets.clear();
        }
    }
}
struct Subscription {
    events: Arc<Events>,
    id: uuid::Uuid,
}
impl Drop for Subscription {
    fn drop(&mut self) {
        if let Ok(mut sockets) = self.events.0.lock() {
            sockets.remove(&self.id);
        }
    }
}
pub fn notification(app: &Shared, h: &HeaderMap, method: &str, path: &str) -> Option<String> {
    if app.signals.0.lock().ok()?.is_empty()
        || matches!(method, "GET" | "HEAD")
        || path.starts_with("/api/watch-parties")
        || matches!(path, "/api/sync/lease" | "/api/library/matches")
        || path
            .split('/')
            .any(|s| matches!(s, "playback" | "refresh" | "login" | "pairing"))
    {
        return None;
    }
    Some(access(h))
}
pub async fn notify(app: &Shared, digest: &str, path: &str) {
    let all = [
        "admin",
        "profiles",
        "users",
        "groups",
        "settings/defaults",
        "appearance-templates",
        "settings-templates",
        "backups",
    ]
    .iter()
    .any(|p| path.starts_with(&format!("/api/{p}")));
    let target = if all {
        None
    } else {
        match sqlx::query_scalar::<_, Option<i32>>("SELECT profile FROM sessions WHERE digest=$1")
            .bind(digest)
            .fetch_optional(&app.db)
            .await
        {
            Ok(Some(Some(id))) => Some(id),
            _ => None,
        }
    };
    let listeners: Vec<_> = match app.signals.0.lock() {
        Ok(sockets) => sockets
            .values()
            .filter(|client| target.is_none_or(|id| client.profile == id))
            .cloned()
            .collect(),
        Err(_) => return,
    };
    if listeners.is_empty() {
        return;
    }
    let digests: HashSet<_> = listeners
        .iter()
        .map(|client| client.digest.as_str())
        .collect();
    let valid:HashMap<_,_>=sqlx::query_as::<_,(String,i32)>("SELECT s.digest,s.profile FROM sessions s JOIN accounts a ON a.id=s.account
        JOIN profile_access x ON x.profile=s.profile AND x.account=a.id WHERE s.digest=ANY($1::text[]) AND NOT a.disabled AND s.expires>now() AND s.access_expires>now()")
        .bind(digests.into_iter().collect::<Vec<_>>()).fetch_all(&app.db).await.unwrap_or_default().into_iter().collect();
    for client in listeners {
        let authorized = valid.get(&client.digest) == Some(&client.profile);
        client.sender.send_if_modified(|active| {
            let was_active = *active;
            *active &= authorized;
            was_active
        });
    }
}
async fn owner(app: &Shared, digest: &str) -> ApiResult<i32> {
    sqlx::query_scalar("SELECT s.profile FROM sessions s JOIN accounts a ON a.id=s.account JOIN profile_access x ON x.profile=s.profile AND x.account=a.id
        WHERE s.digest=$1 AND NOT a.disabled AND s.expires>now() AND s.access_expires>now()")
        .bind(digest).fetch_optional(&app.db).await?.ok_or(SIGN_IN)
}
pub async fn upgrade(State(app): State<Shared>, h: HeaderMap, ws: WebSocketUpgrade) -> ApiResult {
    let digest = access(&h);
    let profile = owner(&app, &digest).await?;
    let (sender, rx) = watch::channel(true);
    let id = uuid::Uuid::new_v4();
    let subscription = Subscription {
        events: app.signals.clone(),
        id,
    };
    app.signals.0.lock().map_err(|_| INTERNAL)?.insert(
        id,
        Listener {
            sender,
            digest,
            profile,
        },
    );
    Ok(ws
        .max_message_size(256)
        .max_frame_size(256)
        .on_upgrade(move |socket| serve(socket, rx, subscription)))
}
async fn serve(mut socket: WebSocket, mut rx: watch::Receiver<bool>, _subscription: Subscription) {
    loop {
        let send = socket.send(Message::Text("sync".into()));
        if !matches!(
            tokio::time::timeout(std::time::Duration::from_secs(5), send).await,
            Ok(Ok(()))
        ) {
            return;
        }
        loop {
            tokio::select! {
                received=socket.recv()=>match received{
                    Some(Ok(Message::Close(_)))|None|Some(Err(_))=>return,_=>continue
                },
                event=rx.changed()=>{
                    if event.is_err()||!*rx.borrow_and_update(){return}
                    break
                }
            }
        }
    }
}
