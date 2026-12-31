use super::*;
use crate::{connections::due, security::digest};
use sqlx::PgConnection;
use stage::{Archive, Store};
use std::collections::HashSet;
use validate::{ACTIVITY, OWNED, TABLES};

type Ids = HashMap<i32, i32>;
#[derive(Default)]
struct Maps {
    media: Ids,
    lists: Ids,
    groups: Ids,
    services: Ids,
    links: Ids,
    rebuild: bool,
}
fn number(v: &Value) -> ApiResult<i32> {
    v.as_i64().and_then(|n| i32::try_from(n).ok()).ok_or(BAD)
}
fn object(v: &Value) -> Value {
    if v.is_null() { json!({}) } else { v.clone() }
}
async fn globals(db: &mut PgConnection, data: &Value) -> ApiResult<()> {
    sqlx::query("UPDATE server_settings SET default_theme=coalesce($1,default_theme),enforced=coalesce($2,enforced),preferences=coalesce($3,preferences)").bind(data["defaultTheme"].as_str()).bind(data.get("enforced")).bind(data.get("preferences")).execute(&mut *db).await?;
    for row in array(&data["groups"]) {
        sqlx::query("INSERT INTO appearance_groups(name,theme,enforced,preferences) VALUES($1,$2,$3,coalesce($4,'{}'::jsonb)) ON CONFLICT(lower(name)) DO UPDATE SET theme=excluded.theme,enforced=excluded.enforced,preferences=coalesce($4,appearance_groups.preferences)").bind(text(&row["name"])).bind(text(&row["theme"])).bind(object(&row["enforced"])).bind(row.get("preferences")).execute(&mut *db).await?;
    }
    for row in array(&data["settingsTemplates"]) {
        sqlx::query("INSERT INTO settings_templates(name,settings) VALUES($1,$2) ON CONFLICT(lower(name)) DO UPDATE SET settings=excluded.settings,revision=settings_templates.revision+1").bind(text(&row["name"])).bind(&row["settings"]).execute(&mut *db).await?;
    }
    for row in array(&data["templates"]) {
        sqlx::query("INSERT INTO appearance_templates(name,mode,theme) VALUES($1,$2,$3) ON CONFLICT(lower(name)) DO UPDATE SET mode=excluded.mode,theme=excluded.theme,revision=appearance_templates.revision+1").bind(text(&row["name"])).bind(text(&row["mode"])).bind(row["theme"].as_str()).execute(&mut *db).await?;
    }
    Ok(())
}

async fn connections(
    db: &mut PgConnection,
    app: &Shared,
    member: &Value,
    owner: i32,
    ids: &mut Ids,
) -> ApiResult<()> {
    for row in array(&member["connections"]) {
        let personal = (row["personal"] == true).then_some(owner);
        let plan = row.get("schedule").filter(|s| !s.is_null());
        let guide = row.get("guideSchedule").filter(|s| !s.is_null());
        let (id,actual):(i32,Option<i32>)=sqlx::query_as("INSERT INTO connections(identity,label,kind,secret,mode,expose,lan,capacity,owner,hours,guide_hours,all_profiles,parts,provider_progress,addon_disabled,refresh_schedule,guide_schedule,refresh_due,guide_due)
          VALUES($1::text::uuid,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19)
          ON CONFLICT(identity) DO UPDATE SET identity=excluded.identity RETURNING id,owner")
          .bind(text(&row["identity"])).bind(text(&row["label"])).bind(text(&row["kind"])).bind(app.vault.seal(&row["endpoint"].to_string())?).bind(text(&row["mode"])).bind(row["expose"]==true).bind(row["lan"]==true).bind(number(&row["capacity"]).ok()).bind(personal).bind(number(&row["hours"])?).bind(number(&row["guideHours"])?).bind(row["allProfiles"]==true).bind(number(&row["parts"])?).bind(row["providerProgress"]==true).bind(json!(array(&row["addonDisabled"]))).bind(plan).bind(guide).bind(due(plan)?).bind(due(guide)?).fetch_one(&mut *db).await?;
        if actual != personal {
            return Err(Error(409, "Restore connection owner mismatch"));
        }
        ids.insert(number(&row["id"])?, id);
        if row["allProfiles"] == true {
            sqlx::query("INSERT INTO profile_connections(profile,connection) SELECT p.id,c.id FROM profiles p CROSS JOIN connections c WHERE c.id=$1 AND c.all_profiles ON CONFLICT DO NOTHING").bind(id).execute(&mut *db).await?;
        }
        sqlx::query("INSERT INTO profile_connections(profile,connection,enabled,direct_layout,addon_hidden) VALUES($1,$2,$3,$4,$5) ON CONFLICT(profile,connection) DO UPDATE SET enabled=excluded.enabled,direct_layout=excluded.direct_layout,addon_hidden=excluded.addon_hidden")
            .bind(owner).bind(id).bind(row["enabled"]==true).bind(object(&row["layout"])).bind(json!(array(&row["addonHidden"]))).execute(&mut *db).await?;
    }
    Ok(())
}

async fn activity(
    db: &mut PgConnection,
    store: &mut Store,
    i: usize,
    owner: i32,
    replace: bool,
) -> ApiResult<()> {
    for (field, table, columns) in [
        (
            "direct",
            "direct_activity",
            "service,ref,revision,favorite,seconds,completed,visited",
        ),
        (
            "retained",
            "retained_activity",
            "content_ref,title,kind,favorite,seconds,completed,progress_updated,live_watched",
        ),
    ] {
        if replace {
            sqlx::query(&format!("DELETE FROM {table} WHERE owner=$1"))
                .bind(owner)
                .execute(&mut *db)
                .await?;
        }
        for batch in store.batches(i, field) {
            sqlx::query(&format!("INSERT INTO {table}(owner,{columns}) SELECT $1,{columns} FROM jsonb_populate_recordset(NULL::{table},$2) ON CONFLICT DO NOTHING")).bind(owner).bind(Value::Array(batch?)).execute(&mut *db).await?;
        }
    }
    Ok(())
}
impl Maps {
    fn link(&mut self, store: &mut Store, i: usize) -> ApiResult<()> {
        let mut managed = Ids::new();
        for batch in store.batches(i, "tables/playlists") {
            for row in batch? {
                if !row["connection"].is_null() {
                    managed.insert(number(&row["id"])?, number(&row["connection"])?);
                }
            }
        }
        if !managed.is_empty() {
            for batch in store.batches(i, "tables/playlist_items") {
                for row in batch? {
                    if let Some(id) = managed.get(&number(&row["playlist"])?) {
                        self.links.insert(number(&row["media"])?, *id);
                    }
                }
            }
        }
        Ok(())
    }
    fn remap(&self, name: &str, value: &mut Value) {
        if !self.rebuild {
            return;
        }
        if name == "navigation" {
            if let Some(tabs) = value.as_array_mut() {
                for tab in tabs {
                    if let Some(scope) = tab.get_mut("scope") {
                        self.remap("startGroup", scope);
                    }
                }
            }
            return;
        }
        let Some(map) = value.as_object_mut() else {
            return;
        };
        if matches!(name, "channelFormats" | "backupChannels") {
            for (k, mut row) in std::mem::take(map) {
                let Some(id) = k.parse::<i32>().ok().and_then(|n| self.media.get(&n)) else {
                    continue;
                };
                if name == "backupChannels" {
                    let Some(target) = number(&row["id"]).ok().and_then(|n| self.media.get(&n))
                    else {
                        continue;
                    };
                    row["id"] = json!(target);
                    if !row["playlist"].is_null() && row["playlist"] != 0 {
                        let Some(list) = number(&row["playlist"])
                            .ok()
                            .and_then(|n| self.lists.get(&n))
                        else {
                            continue;
                        };
                        row["playlist"] = json!(list);
                    }
                }
                map.insert(id.to_string(), row);
            }
        } else if matches!(name, "startGroup" | "startChannel") {
            for (key, ids) in [("playlist", &self.lists), ("channel", &self.media)] {
                if !value[key].is_null() && value[key] != 0 {
                    let Some(id) = number(&value[key]).ok().and_then(|n| ids.get(&n)) else {
                        *value = if key == "playlist" && name == "startGroup" {
                            json!({})
                        } else {
                            Value::Null
                        };
                        return;
                    };
                    value[key] = json!(id);
                }
            }
        }
    }
}
struct Library<'a> {
    app: &'a Shared,
    owner: i32,
    activity: bool,
    replace: bool,
    maps: Maps,
}
impl Library<'_> {
    async fn media(
        &mut self,
        db: &mut PgConnection,
        fields: &str,
        mut rows: Vec<Value>,
    ) -> ApiResult<()> {
        let mut seen = HashSet::new();
        let mut duplicates = false;
        for row in &mut rows {
            let old = number(&row["id"])?;
            if let Some(address) = row["address"].as_str() {
                let service = self
                    .maps
                    .links
                    .get(&old)
                    .and_then(|id| self.maps.services.get(id));
                let prefix = service.map(|id| format!("{id}|")).unwrap_or_default();
                let fp = digest(&format!("{}|{prefix}{address}", self.owner));
                row["address"] = json!(self.app.vault.seal(address)?);
                row["fingerprint"] = json!(fp);
            }
            duplicates |= !seen.insert(text(&row["fingerprint"]).to_owned());
            if !self.activity {
                for key in ACTIVITY {
                    row.as_object_mut().ok_or(BAD)?.remove(*key);
                }
            }
        }
        if duplicates {
            for row in rows {
                self.media_batch(db, fields, vec![row]).await?;
            }
        } else {
            self.media_batch(db, fields, rows).await?;
        }
        Ok(())
    }
    async fn media_batch(
        &mut self,
        db: &mut PgConnection,
        fields: &str,
        rows: Vec<Value>,
    ) -> ApiResult<()> {
        let query = if self.activity {
            "UPDATE current_media m SET favorite=b.favorite,seconds=b.seconds,completed=b.completed,progress_updated=b.progress_updated,revision=m.revision+1 FROM jsonb_populate_recordset(NULL::media,$2) b WHERE m.owner=$1 AND m.fingerprint=b.fingerprint RETURNING b.id,m.id"
        } else {
            "SELECT b.id,m.id FROM current_media m JOIN jsonb_populate_recordset(NULL::media,$2) b ON m.fingerprint=b.fingerprint WHERE m.owner=$1"
        };
        let mut rows = Value::Array(rows);
        let found = sqlx::query_as::<_, (i32, i32)>(query)
            .bind(self.owner)
            .bind(&rows)
            .fetch_all(&mut *db)
            .await?;
        self.maps.media.extend(found);
        if !self.maps.rebuild {
            return Ok(());
        }
        let mut missing = HashMap::new();
        for mut row in rows.take().as_array_mut().unwrap().drain(..) {
            let old = number(&row["id"])?;
            if self.maps.media.contains_key(&old) {
                continue;
            }
            row["owner"] = json!(self.owner);
            missing
                .entry(columns(fields, "media", &row))
                .or_insert_with(Vec::new)
                .push(row);
        }
        for (cols, batch) in missing {
            let query = format!(
                "WITH b AS (SELECT * FROM jsonb_populate_recordset(NULL::media,$1)), saved AS (INSERT INTO media({cols}) SELECT {cols} FROM b RETURNING id,fingerprint) SELECT b.id,saved.id FROM saved JOIN b USING(fingerprint)"
            );
            let pairs = sqlx::query_as::<_, (i32, i32)>(&query)
                .bind(Value::Array(batch))
                .fetch_all(&mut *db)
                .await?;
            self.maps.media.extend(pairs);
        }
        Ok(())
    }
    async fn insert(
        &mut self,
        db: &mut PgConnection,
        table: &str,
        fields: &str,
        rows: Vec<Value>,
    ) -> ApiResult<()> {
        let mut sets: HashMap<String, Vec<Value>> = HashMap::new();
        let conflict = if self.replace {
            ""
        } else {
            "ON CONFLICT DO NOTHING"
        };
        for mut row in rows {
            if OWNED.contains(&table) {
                row["owner"] = json!(self.owner);
            }
            if table == "playlists" && !row["connection"].is_null() {
                row["connection"] = json!(
                    self.maps
                        .services
                        .get(&number(&row["connection"])?)
                        .ok_or(Error(409, "Missing managed connection"))?
                );
            }
            for (field, map) in [
                ("media", &self.maps.media),
                ("playlist", &self.maps.lists),
                ("group_id", &self.maps.groups),
            ] {
                if !row[field].is_null() {
                    row[field] = json!(
                        map.get(&number(&row[field])?)
                            .ok_or(Error(400, "Missing backup reference"))?
                    );
                }
            }
            for key in ["logo", "poster"] {
                if let Some(raw) = row[key].as_str() {
                    row[key] = json!(self.app.vault.seal(raw)?);
                }
            }
            let cols = columns(fields, table, &row);
            if matches!(table, "playlists" | "channel_groups") {
                let old = number(&row["id"])?;
                let id = if self.replace {
                    None
                } else if table == "playlists" && row["quick"] == true {
                    sqlx::query_scalar("SELECT id FROM playlists WHERE owner=$1 AND quick")
                        .bind(self.owner)
                        .fetch_optional(&mut *db)
                        .await?
                } else {
                    sqlx::query_scalar(&format!(
                        "SELECT id FROM {table} WHERE owner=$1 AND name=$2"
                    ))
                    .bind(self.owner)
                    .bind(text(&row["name"]))
                    .fetch_optional(&mut *db)
                    .await?
                };
                let id = if let Some(id) = id {
                    id
                } else {
                    sqlx::query_scalar(&format!("INSERT INTO {table}({cols}) SELECT {cols} FROM jsonb_populate_record(NULL::{table},$1) {conflict} RETURNING id")).bind(row).fetch_optional(&mut *db).await?.ok_or(BAD)?
                };
                if table == "playlists" {
                    self.maps.lists.insert(old, id);
                } else {
                    self.maps.groups.insert(old, id);
                }
            } else {
                sets.entry(cols).or_default().push(row);
            }
        }
        for (cols, rows) in sets {
            sqlx::query(&format!("INSERT INTO {table}({cols}) SELECT {cols} FROM jsonb_populate_recordset(NULL::{table},$1) {conflict}")).bind(Value::Array(rows)).execute(&mut *db).await?;
        }
        Ok(())
    }
    async fn import(
        &mut self,
        db: &mut PgConnection,
        store: &mut Store,
        i: usize,
    ) -> ApiResult<()> {
        if self.maps.rebuild && !self.replace {
            crate::managed::storage::flatten(db, &self.app.vault, None, Some(self.owner), None)
                .await?;
        }
        if self.maps.rebuild && self.replace {
            if !self.activity&&sqlx::query("SELECT 1 FROM media WHERE owner=$1 AND (favorite OR seconds>0 OR completed OR live_watched IS NOT NULL) LIMIT 1").bind(self.owner).fetch_optional(&mut *db).await?.is_some(){
                return Err(Error(409,"Include activity or use Merge to preserve existing progress"))
            }
            for table in ["hidden_channels", "channel_groups", "playlists", "media"] {
                sqlx::query(&format!("DELETE FROM {table} WHERE owner=$1"))
                    .bind(self.owner)
                    .execute(&mut *db)
                    .await?;
            }
        }
        self.maps.link(store, i)?;
        for &(table, fields) in TABLES {
            if !self.maps.rebuild && table != "media" {
                continue;
            }
            for batch in store.batches(i, &format!("tables/{table}")) {
                if table == "media" {
                    self.media(db, fields, batch?).await?;
                } else {
                    self.insert(db, table, fields, batch?).await?;
                }
            }
        }
        if self.maps.rebuild {
            // A merge can add memberships to a previously compared playlist.
            // Do not skip those rows when the next provider feed is identical.
            if !self.replace {
                let ids = self.maps.lists.values().copied().collect::<Vec<_>>();
                sqlx::query("UPDATE playlists SET catalog_digest=NULL,refresh_revision=NULL,refresh_counts=NULL,feed_validator=NULL,canonical_search=false WHERE owner=$1 AND id=ANY($2)")
                    .bind(self.owner).bind(&ids).execute(&mut *db).await?;
                sqlx::query("UPDATE playlist_items i SET uses_media_text=false FROM playlists p WHERE p.owner=$1 AND p.id=ANY($2) AND p.id=i.playlist AND NOT p.quick AND i.uses_media_text")
                    .bind(self.owner).bind(&ids).execute(&mut *db).await?;
                sqlx::query("DELETE FROM refresh_buckets b USING playlists p WHERE p.owner=$1 AND p.id=ANY($2) AND b.playlist=p.id")
                    .bind(self.owner).bind(&ids).execute(&mut *db).await?;
            }
            sqlx::query("UPDATE playlist_shows s SET series=encode(sha256(convert_to(p.owner || '|xtream/' || p.connection || '/' || s.ref,'UTF8')),'hex')
                FROM playlists p JOIN connections c ON c.id=p.connection WHERE s.playlist=p.id AND p.owner=$1 AND c.kind='xtream' AND s.series IS NULL")
                .bind(self.owner).execute(&mut *db).await?;
        }
        Ok(())
    }
}
// Only identifiers from the compiled table manifest can enter a query.
fn columns(fields: &str, table: &str, row: &Value) -> String {
    let mut cols = fields
        .split_whitespace()
        .filter(|k| *k != "id" && row.get(*k).is_some())
        .collect::<Vec<_>>();
    if OWNED.contains(&table) {
        cols.push("owner");
    }
    cols.join(",")
}

impl Library<'_> {
    async fn sync(
        &self,
        db: &mut PgConnection,
        store: &mut Store,
        i: usize,
        m: &Value,
        selection: &Value,
    ) -> ApiResult<()> {
        let owner = self.owner;
        if has(selection, "settings") {
            sqlx::query("UPDATE profiles SET preferred_theme=$1,locked_theme=$2,appearance_group=(SELECT id FROM appearance_groups WHERE lower(name)=lower($3)),avatar=coalesce(nullif($5,''),avatar) WHERE id=$4")
                .bind(m["preferred_theme"].as_str()).bind(m["locked_theme"].as_str()).bind(m["appearance"].as_str()).bind(owner).bind(m["avatar"].as_str()).execute(&mut *db).await?;
            sqlx::query("UPDATE accounts a SET preferred_theme=p.preferred_theme,locked_theme=p.locked_theme,appearance_group=p.appearance_group FROM profiles p WHERE p.id=$1 AND a.id=p.created_for").bind(owner).execute(&mut *db).await?;
            if self.replace {
                sqlx::query("DELETE FROM sync_policy WHERE owner=$1")
                    .bind(owner)
                    .execute(&mut *db)
                    .await?;
            }
            for row in array(&m["locks"]) {
                let name = text(&row["name"]);
                let mut value = row["data"].clone();
                self.maps.remap(name, &mut value);
                sqlx::query("INSERT INTO sync_policy VALUES($1,$2,$3) ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data").bind(owner).bind(name).bind(value).execute(&mut *db).await?;
            }
        }
        sqlx::query("INSERT INTO sync_state(owner) VALUES($1) ON CONFLICT(owner) DO UPDATE SET epoch=gen_random_uuid()").bind(owner).execute(&mut *db).await?;
        for table in ["sync_receipts", "sync_writers"] {
            sqlx::query(&format!("DELETE FROM {table} WHERE owner=$1"))
                .bind(owner)
                .execute(&mut *db)
                .await?;
        }
        if self.replace {
            let mut last = None::<String>;
            loop {
                let mut keys=sqlx::query_scalar::<_,String>("SELECT name FROM sync_records WHERE owner=$1 AND ($2::text IS NULL OR name>$2) ORDER BY name LIMIT 512").bind(owner).bind(&last).fetch_all(&mut *db).await?;
                if keys.is_empty() {
                    break;
                }
                last = keys.last().cloned();
                keys.retain(|k| validate::allowed(k, selection));
                sqlx::query("DELETE FROM sync_records WHERE owner=$1 AND name=ANY($2)")
                    .bind(owner)
                    .bind(keys)
                    .execute(&mut *db)
                    .await?;
            }
        }
        for batch in store.batches(i, "records") {
            let mut records = vec![];
            for mut row in batch? {
                let mut name = text(&row["name"]).to_owned();
                if !validate::allowed(&name, selection) {
                    continue;
                }
                let mut value = row["data"].take();
                self.maps.remap(&name, &mut value);
                if let Some(s) = name.strip_prefix("refresh:") {
                    let Some(id) = s.parse::<i32>().ok().and_then(|n| self.maps.lists.get(&n))
                    else {
                        continue;
                    };
                    name = format!("refresh:{id}");
                }
                if (name.starts_with("watch:") || name.starts_with("episode:")) && value.is_object()
                {
                    value["media"] = json!(
                        number(&value["media"])
                            .ok()
                            .and_then(|id| self.maps.media.get(&id))
                            .copied()
                            .unwrap_or(0)
                    );
                }
                records.push(json!({"name":name,"data":value}));
            }
            if !records.is_empty() {
                sqlx::query("WITH next AS (UPDATE sync_state SET cursor=cursor+$2 WHERE owner=$1 RETURNING cursor),
                    batch AS (SELECT v->>'name' AS name,v->'data' AS data,ord::int AS n FROM jsonb_array_elements($3) WITH ORDINALITY AS x(v,ord))
                    INSERT INTO sync_records(owner,name,revision,data) SELECT DISTINCT ON(name) $1,name,cursor-$2+n,data FROM batch CROSS JOIN next ORDER BY name,n DESC ON CONFLICT(owner,name) DO UPDATE SET revision=excluded.revision,data=excluded.data")
                    .bind(owner).bind(records.len() as i32).bind(Value::Array(records)).execute(&mut *db).await?;
            }
        }
        sqlx::query(
            "DELETE FROM playbacks WHERE device IN (SELECT id FROM sessions WHERE profile=$1)",
        )
        .bind(owner)
        .execute(db)
        .await?;
        Ok(())
    }
}
pub async fn restore(
    db: &mut PgConnection,
    app: &Shared,
    a: &mut Archive,
    v: &Value,
    owners: Vec<i32>,
) -> ApiResult<()> {
    let selection = json!({"sections":v["sections"],"secrets":a.data["secrets"]});
    let replace = v["replace"] == true;
    if has(v, "settings") {
        globals(db, &a.data).await?;
    }
    let mut library_rows = 0;
    for (i, owner) in owners.into_iter().enumerate() {
        let member = &a.data["accounts"][i];
        let mut lib = Library {
            app,
            owner,
            activity: has(v, "activity"),
            replace,
            maps: Maps {
                rebuild: has(v, "library") && a.data["secrets"] == true,
                ..Maps::default()
            },
        };
        if lib.activity {
            activity(db, &mut a.store, i, owner, replace).await?;
        }
        if has(v, "providers") || has(v, "library") {
            connections(db, app, member, owner, &mut lib.maps.services).await?;
        }
        if has(v, "library") || lib.activity {
            lib.import(db, &mut a.store, i).await?;
            if lib.maps.rebuild {
                library_rows += lib.maps.media.len();
            }
        }
        lib.sync(db, &mut a.store, i, member, &selection).await?;
    }
    if library_rows >= crate::ingest::BULK_ROWS {
        crate::ingest::analyze_catalog(db).await?;
    }
    Ok(())
}
