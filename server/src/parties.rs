//! Short-lived rooms on the serving process. Only REST returns private state.
use crate::{Shared, api::*, auth};
use axum::{
    Json,
    extract::{
        State,
        ws::{Message, WebSocketUpgrade},
    },
    http::{HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{delete, get, post, put},
};
use nuvora_core::party::Timeline;
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::{
    sync::{Mutex, MutexGuard},
    time::{Duration, Instant},
};
use tokio::sync::watch;
use uuid::Uuid;

pub fn register(r: &mut Routes) {
    r.add("/api/watch-parties", "post", post(create));
    r.add("/api/watch-parties/join", "post", post(join));
    r.add("/api/watch-parties/current", "get", get(current));
    r.add("/api/watch-parties/current", "delete", delete(leave));
    r.add("/api/watch-parties/current/status", "put", put(status));
    r.add("/api/watch-parties/current/control", "post", post(control));
    r.add("/api/watch-parties/current/manage", "post", post(manage));
}

const GONE: Error = Error(404, "Party unavailable");
const STALE: Error = Error(409, "Party changed");
const DENIED: Error = Error(403, "Host only");
const MISMATCH: Error = Error(422, "Choose a closer version");
const LIMIT: usize = 256;
const INVITE_MS: u64 = 600_000;

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Work {
    imdb: String,
    title: String,
    year: Option<u16>,
    tmdb: Option<i32>,
    season: Option<u16>,
    episode: Option<u32>,
}
impl Work {
    fn valid(&self) -> bool {
        self.imdb
            .strip_prefix("tt")
            .is_some_and(|s| (7..=10).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit()))
            && !self.title.trim().is_empty()
            && self.title.chars().count() <= 300
            && !self.title.chars().any(char::is_control)
            && self.tmdb.is_none_or(|v| v > 0)
            && matches!(
                (self.season, self.episode),
                (None, None) | (Some(1..=9999), Some(0..=99999))
            )
    }
}
#[derive(Clone)]
struct Viewer {
    session: i32,
    profile: i32,
    name: String,
}
async fn viewer(app: &Shared, h: &HeaderMap) -> ApiResult<Viewer> {
    let profile = auth::profile_id(app, h).await?;
    let (session, name) = sqlx::query_as(
        "SELECT s.id,p.name FROM sessions s JOIN profiles p ON p.id=s.profile
        WHERE s.digest=$1 AND p.id=$2 AND s.expires>now() AND s.access_expires>now()",
    )
    .bind(auth::access(h))
    .bind(profile)
    .fetch_optional(&app.db)
    .await?
    .ok_or(SIGN_IN)?;
    Ok(Viewer {
        session,
        profile,
        name,
    })
}
async fn check_slot(app: &Shared, v: &Viewer, slot: i32) -> ApiResult<()> {
    let ok: bool = sqlx::query_scalar(
        "SELECT EXISTS(
            SELECT FROM playbacks b JOIN sessions s ON s.id=b.device
            WHERE b.id=$1 AND b.device=$2 AND s.profile=$3 AND NOT b.capture AND b.expires>now()
            AND (b.media IS NULL OR EXISTS(
                SELECT FROM current_media m WHERE m.id=b.media AND m.visible
                AND m.owner=s.profile AND m.kind IN ('vod','episode')))
            AND (b.connection IS NULL OR EXISTS(
                SELECT FROM profile_connections x WHERE x.profile=s.profile
                AND x.connection=b.connection AND x.enabled)))",
    )
    .bind(slot)
    .bind(v.session)
    .bind(v.profile)
    .fetch_one(&app.db)
    .await?;
    if ok {
        Ok(())
    } else {
        Err(Error(410, "Playback expired"))
    }
}

#[derive(Copy, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
enum Presence {
    Choosing,
    Ready,
    Buffering,
    Ended,
    Error,
    Reconnecting,
}
struct Member {
    viewer: Viewer,
    id: String,
    seen: u64,
    state: Presence,
    slot: Option<i32>,
    // Replacing the sender on reconnect closes the old subscription.
    signal: watch::Sender<()>,
}
impl Member {
    fn new(viewer: Viewer, seen: u64) -> Self {
        Self {
            viewer,
            id: Uuid::new_v4().to_string(),
            seen,
            state: Presence::Choosing,
            slot: None,
            signal: watch::channel(()).0,
        }
    }
    fn matches(&self, v: &Viewer) -> bool {
        self.viewer.session == v.session && self.viewer.profile == v.profile
    }
}
struct Room {
    id: String,
    code: String,
    expires: u64,
    work: Work,
    time: Timeline,
    members: Vec<Member>, // First member is always the host.
}
impl Room {
    fn notify(&self) {
        for m in &self.members {
            m.signal.send_replace(());
        }
    }
    fn host(&self, v: &Viewer) -> ApiResult<()> {
        if self.members[0].matches(v) {
            Ok(())
        } else {
            Err(DENIED)
        }
    }
    fn snapshot(&mut self, v: &Viewer, now: u64) -> ApiResult {
        let me = self.members.iter_mut().find(|m| m.matches(v)).ok_or(GONE)?;
        me.seen = now;
        let id = me.id.clone();
        let host = self.members[0].matches(v);
        let members: Vec<_> = self
            .members
            .iter()
            .enumerate()
            .map(|(i, m)| {
                json!({
                    "id":m.id,"name":m.viewer.name,"state":m.state,"host":i==0
                })
            })
            .collect();
        let t = &self.time;
        Ok(Json(json!({"room":self.id,"me":id,"host":host,"work":self.work,"members":members,
            "code":(host && now<self.expires).then_some(&self.code),
            "now":now,"generation":t.generation,"revision":t.revision,"duration":t.duration,
            "position":t.position,"at":t.at,"playing":t.playing,"buffering":t.buffering,"ended":t.ended})).into_response())
    }
}
struct Rooms(Vec<Room>);
impl Rooms {
    fn locate(&mut self, v: &Viewer) -> ApiResult<&mut Room> {
        self.0
            .iter_mut()
            .find(|r| r.members.iter().any(|m| m.matches(v)))
            .ok_or(GONE)
    }
    fn check(&mut self, v: &Viewer, room: &str) -> ApiResult<&mut Room> {
        let r = self.locate(v)?;
        if r.id != room {
            return Err(GONE);
        }
        Ok(r)
    }
    fn free(&self, v: &Viewer) -> ApiResult<()> {
        if self
            .0
            .iter()
            .flat_map(|r| &r.members)
            .any(|m| m.viewer.session == v.session || m.viewer.profile == v.profile)
        {
            return Err(Error(409, "This profile is already in a party"));
        }
        Ok(())
    }
    fn code(&self) -> ApiResult<String> {
        loop {
            let n = getrandom::u32().map_err(|_| INTERNAL)?;
            if n >= 4_200_000_000 {
                continue;
            }
            let code = format!("{:08}", n % 100_000_000);
            if !self.0.iter().any(|r| r.code == code) {
                return Ok(code);
            }
        }
    }
}
pub struct Parties {
    start: Instant,
    rooms: Mutex<Rooms>,
}
impl Default for Parties {
    fn default() -> Self {
        Self {
            start: Instant::now(),
            rooms: Mutex::new(Rooms(Vec::new())),
        }
    }
}
impl Parties {
    fn now(&self) -> u64 {
        self.start.elapsed().as_millis() as u64
    }
    fn lock(&self) -> ApiResult<MutexGuard<'_, Rooms>> {
        self.rooms.lock().map_err(|_| INTERNAL)
    }
    pub fn stop(&self) {
        if let Ok(mut rooms) = self.lock() {
            rooms.0.clear();
        }
    }
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Create {
    work: Work,
    playback_id: i32,
    duration: u64,
    position: u64,
}
async fn create(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Create>) -> ApiResult {
    let v = viewer(&app, &h).await?;
    if !input.work.valid()
        || input.position >= input.duration
        || !Timeline::default().accepts(input.duration)
    {
        return Err(INVALID);
    }
    check_slot(&app, &v, input.playback_id).await?;
    let mut rooms = app.parties.lock()?;
    if let Ok(r) = rooms.locate(&v)
        && r.host(&v).is_ok()
        && r.members[0].slot == Some(input.playback_id)
        && r.work.imdb == input.work.imdb
        && r.work.season == input.work.season
        && r.work.episode == input.work.episode
    {
        return Ok((StatusCode::CREATED, r.snapshot(&v, app.parties.now())?).into_response());
    }
    rooms.free(&v)?;
    if rooms.0.len() >= LIMIT {
        return Err(Error(503, "Party limit reached"));
    }
    let now = app.parties.now();
    let code = rooms.code()?;
    let mut host = Member::new(v.clone(), now);
    host.slot = Some(input.playback_id);
    host.state = Presence::Ready;
    let mut room = Room {
        id: Uuid::new_v4().to_string(),
        code,
        expires: now + INVITE_MS,
        work: input.work,
        time: Timeline {
            duration: input.duration,
            position: input.position,
            at: now,
            ..Default::default()
        },
        members: vec![host],
    };
    let result = room.snapshot(&v, now)?;
    rooms.0.push(room);
    Ok((StatusCode::CREATED, result).into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Join {
    code: String,
    #[serde(default)]
    preview: bool,
}
async fn join(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Join>) -> ApiResult {
    let v = viewer(&app, &h).await?;
    app.budgets.reserve(&format!("party/{}", v.session), 10)?;
    let mut rooms = app.parties.lock()?;
    let now = app.parties.now();
    if !input.preview
        && let Ok(r) = rooms.locate(&v)
        && r.code == input.code
        && now < r.expires
    {
        return r.snapshot(&v, now);
    }
    rooms.free(&v)?;
    let r = rooms
        .0
        .iter_mut()
        .find(|r| r.code == input.code && now < r.expires)
        .ok_or(GONE)?;
    if r.members.len() >= 8 {
        return Err(Error(409, "Party full"));
    }
    if input.preview {
        return Ok(Json(json!({"work":r.work,"name":r.members[0].viewer.name})).into_response());
    }
    r.members.push(Member::new(v.clone(), now));
    r.notify();
    r.snapshot(&v, now)
}
async fn current(State(app): State<Shared>, h: HeaderMap) -> ApiResult {
    let v = viewer(&app, &h).await?;
    app.parties
        .lock()?
        .locate(&v)?
        .snapshot(&v, app.parties.now())
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Exit {
    room: String,
}
async fn leave(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Exit>) -> ApiResult {
    let v = viewer(&app, &h).await?;
    let mut rooms = app.parties.lock()?;
    let r = rooms.check(&v, &input.room)?;
    if r.host(&v).is_ok() {
        rooms.0.retain(|r| r.id != input.room)
    } else {
        r.members.retain(|m| !m.matches(&v));
        r.notify();
    }
    Ok(StatusCode::NO_CONTENT.into_response())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Report {
    room: String,
    generation: u64,
    state: Presence,
    playback_id: Option<i32>,
    duration: Option<u64>,
    position: Option<u64>,
}
async fn status(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Report>) -> ApiResult {
    let v = viewer(&app, &h).await?;
    let prepared = matches!(input.state, Presence::Ready | Presence::Buffering);
    if prepared {
        check_slot(&app, &v, input.playback_id.ok_or(INVALID)?).await?;
    }
    let mut rooms = app.parties.lock()?;
    let r = rooms.check(&v, &input.room)?;
    let now = app.parties.now();
    let host = r.host(&v).is_ok();
    let t = &mut r.time;
    if input.generation != t.generation {
        return Err(STALE);
    }
    let rev = t.revision;
    if prepared {
        let duration = input.duration.ok_or(INVALID)?;
        if !t.accepts(duration) {
            return Err(MISMATCH);
        }
        if t.duration == 0 {
            if !host {
                return Err(STALE);
            }
            t.duration = duration;
            t.revision += 1;
        }
    }
    if host {
        match input.state {
            Presence::Ready => t.recover(now),
            Presence::Ended if !t.ended => {
                t.set(t.duration, false, now);
                t.ended = true;
            }
            Presence::Buffering | Presence::Reconnecting | Presence::Error | Presence::Choosing => {
                t.stall(now, input.position)
            }
            _ => (),
        }
    }
    let changed = t.revision != rev;
    let m = r.members.iter_mut().find(|m| m.matches(&v)).ok_or(GONE)?;
    let notify = changed || m.state != input.state;
    m.state = input.state;
    m.slot = if prepared { input.playback_id } else { None };
    if notify {
        r.notify();
    }
    r.snapshot(&v, now)
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Control {
    room: String,
    revision: u64,
    action: String,
    position: Option<u64>,
    work: Option<Work>,
}
async fn control(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Control>) -> ApiResult {
    let v = viewer(&app, &h).await?;
    // Playback may have been stopped on another device since the last heartbeat.
    // Never hold the room registry across a PostgreSQL request.
    let slot = {
        let mut rooms = app.parties.lock()?;
        let r = rooms.check(&v, &input.room)?;
        r.host(&v)?;
        if input.revision != r.time.revision {
            return Err(STALE);
        }
        r.members[0].slot
    };
    if input.action != "next" {
        check_slot(&app, &v, slot.ok_or(STALE)?).await?;
    }
    let mut rooms = app.parties.lock()?;
    let r = rooms.check(&v, &input.room)?;
    r.host(&v)?;
    let now = app.parties.now();
    let t = &mut r.time;
    if t.revision != input.revision || r.members[0].slot != slot {
        return Err(STALE);
    }
    if input.action == "next" {
        let work = input.work.ok_or(INVALID)?;
        if !t.ended
            || !work.valid()
            || work.imdb != r.work.imdb
            || r.work.episode.is_none()
            || (work.season, work.episode) <= (r.work.season, r.work.episode)
        {
            return Err(INVALID);
        }
        r.work = work;
        t.next();
        for m in &mut r.members {
            m.state = Presence::Choosing;
            m.slot = None;
        }
    } else {
        if r.members[0].slot.is_none() || t.duration == 0 || t.ended {
            return Err(STALE);
        }
        match input.action.as_str() {
            "play" if !t.playing => t.set(t.position, true, now),
            "pause" => t.set(input.position.unwrap_or_else(|| t.current(now)), false, now),
            "seek" => t.set(input.position.ok_or(INVALID)?, t.playing, now),
            "play" => (),
            _ => return Err(INVALID),
        }
    }
    r.notify();
    r.snapshot(&v, now)
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Manage {
    room: String,
    remove: Option<String>,
}
async fn manage(State(app): State<Shared>, h: HeaderMap, Body(input): Body<Manage>) -> ApiResult {
    let v = viewer(&app, &h).await?;
    let mut rooms = app.parties.lock()?;
    let code = rooms.code()?;
    let r = rooms.check(&v, &input.room)?;
    r.host(&v)?;
    if let Some(id) = input.remove {
        let index = r
            .members
            .iter()
            .position(|m| m.id == id)
            .filter(|&i| i > 0)
            .ok_or(GONE)?;
        r.members.remove(index);
    }
    let now = app.parties.now();
    r.code = code;
    r.expires = now + INVITE_MS;
    r.notify();
    r.snapshot(&v, now)
}

impl Rooms {
    fn expire(&mut self, now: u64, invalid: &[String]) {
        self.0.retain_mut(|r| {
            let expired =
                |m: &Member| now.saturating_sub(m.seen) >= 30_000 || invalid.contains(&m.id);
            if expired(&r.members[0]) {
                return false;
            }
            let count = r.members.len();
            r.members.retain(|m| !expired(m));
            let mut changed = count != r.members.len();
            for (i, m) in r.members.iter_mut().enumerate() {
                if now.saturating_sub(m.seen) >= 8000 && m.state != Presence::Reconnecting {
                    if i == 0 {
                        r.time.stall(now, None);
                    }
                    m.state = Presence::Reconnecting;
                    changed = true;
                }
            }
            if changed {
                r.notify();
            }
            true
        })
    }
}
pub async fn sweep(app: Shared) {
    loop {
        tokio::time::sleep(Duration::from_secs(2)).await;
        let members: Vec<_> = {
            let Ok(mut rooms) = app.parties.lock() else {
                return;
            };
            rooms.expire(app.parties.now(), &[]);
            rooms
                .0
                .iter()
                .flat_map(|r| {
                    r.members
                        .iter()
                        .map(|m| (m.id.clone(), m.viewer.session, m.viewer.profile))
                })
                .collect()
        };
        if members.is_empty() {
            continue;
        }
        let ids: Vec<_> = members.iter().map(|m| m.1).collect();
        let Ok(valid) = sqlx::query_as::<_, (i32, i32)>(
            "SELECT s.id,s.profile FROM sessions s JOIN accounts a ON a.id=s.account
             JOIN profile_access x ON x.account=a.id AND x.profile=s.profile
             WHERE s.id=ANY($1) AND NOT a.disabled AND s.expires>now()",
        )
        .bind(ids)
        .fetch_all(&app.db)
        .await
        else {
            continue;
        };
        let valid: std::collections::HashSet<_> = valid.into_iter().collect();
        let invalid: Vec<_> = members
            .into_iter()
            .filter(|m| !valid.contains(&(m.1, m.2)))
            .map(|m| m.0)
            .collect();
        if !invalid.is_empty()
            && let Ok(mut rooms) = app.parties.lock()
        {
            rooms.expire(app.parties.now(), &invalid);
        }
    }
}

pub async fn upgrade(State(app): State<Shared>, h: HeaderMap, ws: WebSocketUpgrade) -> ApiResult {
    let v = viewer(&app, &h).await?;
    let (signal, mut events) = watch::channel(());
    {
        let mut rooms = app.parties.lock()?;
        let r = rooms.locate(&v)?;
        let m = r.members.iter_mut().find(|m| m.matches(&v)).ok_or(GONE)?;
        m.signal = signal;
    }
    Ok(ws.max_message_size(128).max_frame_size(128).on_upgrade(move |mut socket| async move {
        loop {
            let hint = socket.send(Message::Text("party".into()));
            if !matches!(tokio::time::timeout(Duration::from_secs(4), hint).await, Ok(Ok(()))) {
                return;
            }
            loop {
                tokio::select! {
                    message = socket.recv() => match message {
                        Some(Ok(Message::Ping(_) | Message::Pong(_))) => continue,
                        _ => return,
                    },
                    event = events.changed() => {
                        if event.is_err() { return }
                        break;
                    }
                }
            }
            if !matches!(viewer(&app, &h).await, Ok(active) if active.profile == v.profile && active.session == v.session) {
                return;
            }
        }
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn absent_host_freezes_clock_and_expires_room_while_guests_can_reconnect() {
        let member = |id| {
            Member::new(
                Viewer {
                    session: id,
                    profile: id,
                    name: "Fixture".into(),
                },
                0,
            )
        };
        let mut rooms = Rooms(vec![Room {
            id: "test".into(),
            code: "12345678".into(),
            expires: INVITE_MS,
            work: Work {
                imdb: "tt1234567".into(),
                title: "Rain".into(),
                year: None,
                tmdb: None,
                season: None,
                episode: None,
            },
            time: Timeline {
                duration: 90_000,
                playing: true,
                ..Default::default()
            },
            members: vec![member(1), member(2), member(3)],
        }]);
        rooms.0[0].members[0].seen = 5000;
        rooms.expire(8000, &[]);
        assert!(rooms.0[0].time.playing);
        let revoked = rooms.0[0].members[1].id.clone();
        rooms.expire(14_000, &[revoked]);
        assert_eq!(rooms.0[0].members.len(), 2);
        assert_eq!(rooms.0[0].time.current(17000), 14000);
        assert!(rooms.0[0].time.buffering);
        rooms.expire(30_000, &[]);
        assert_eq!(rooms.0[0].members.len(), 1);
        rooms.expire(35_000, &[]);
        assert!(rooms.0.is_empty());
    }
}
