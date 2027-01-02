use super::*;
use crate::connections::due;
use sqlx::PgConnection;
use stage::{Archive, Store};

type Ids = HashMap<i32, i32>;
#[derive(Default)]
struct Maps {
    media: Ids,
    lists: Ids,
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
    assigned: bool,
) -> ApiResult<()> {
    for row in array(&member["connections"]) {
        let personal = (row["personal"] == true).then_some(owner);
        let plan = row.get("schedule").filter(|s| !s.is_null());
        let guide = row.get("guideSchedule").filter(|s| !s.is_null());
        if !row["endpoint"].is_object() {
            if !assigned {
                continue;
            }
            let Some(id)=sqlx::query_scalar::<_,i32>("SELECT id FROM connections WHERE identity=$1::text::uuid AND owner IS NOT DISTINCT FROM $2 AND kind=$3")
               .bind(text(&row["identity"])).bind(personal).bind(text(&row["kind"])).fetch_optional(&mut *db).await? else{continue};
            assign(db, id, owner, row).await?;
            continue;
        }
        let (id,actual):(i32,Option<i32>)=sqlx::query_as("INSERT INTO connections(identity,label,kind,secret,mode,expose,lan,capacity,owner,hours,guide_hours,all_profiles,parts,provider_progress,addon_disabled,refresh_schedule,guide_schedule,refresh_due,guide_due)
          VALUES($1::text::uuid,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19)
          ON CONFLICT(identity) DO UPDATE SET identity=excluded.identity RETURNING id,owner")
          .bind(text(&row["identity"])).bind(text(&row["label"])).bind(text(&row["kind"])).bind(app.vault.seal(&row["endpoint"].to_string())?).bind(text(&row["mode"])).bind(row["expose"]==true).bind(row["lan"]==true).bind(number(&row["capacity"]).ok()).bind(personal).bind(number(&row["hours"])?).bind(number(&row["guideHours"])?).bind(row["allProfiles"]==true).bind(number(&row["parts"])?).bind(row["providerProgress"]==true).bind(json!(array(&row["addonDisabled"]))).bind(plan).bind(guide).bind(due(plan)?).bind(due(guide)?).fetch_one(&mut *db).await?;
        if actual != personal {
            return Err(Error(409, "Restore connection owner mismatch"));
        }
        if !assigned {
            continue;
        }
        if row["allProfiles"] == true {
            sqlx::query("INSERT INTO profile_connections(profile,connection) SELECT p.id,c.id FROM profiles p CROSS JOIN connections c WHERE c.id=$1 AND c.all_profiles ON CONFLICT DO NOTHING").bind(id).execute(&mut *db).await?;
        }
        assign(db, id, owner, row).await?;
    }
    Ok(())
}
async fn assign(db: &mut PgConnection, id: i32, owner: i32, row: &Value) -> ApiResult<()> {
    sqlx::query("INSERT INTO profile_connections(profile,connection,enabled,direct_layout,addon_hidden) VALUES($1,$2,$3,$4,$5) ON CONFLICT(profile,connection) DO UPDATE SET enabled=excluded.enabled,direct_layout=excluded.direct_layout,addon_hidden=excluded.addon_hidden")
            .bind(owner).bind(id).bind(row["enabled"]==true).bind(object(&row["layout"])).bind(json!(array(&row["addonHidden"]))).execute(&mut *db).await?;
    if row["enabled"] == true {
        sqlx::query("INSERT INTO catalog_jobs(version,connection) SELECT $1,c.id FROM connections c WHERE c.id=$2 AND c.mode<>'direct' AND c.kind IN ('m3u','xtream','stalker','jellyfin','emby','plex','webdav','smb','debrid','alldebrid','premiumize','torbox')
            ON CONFLICT(version,connection) DO UPDATE SET state='queued',attempts=0,due=now(),requested=false,finished=NULL,started=NULL WHERE catalog_jobs.state IN ('done','failed')")
        .bind(env!("CARGO_PKG_VERSION")).bind(id).execute(&mut *db).await?;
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
    if replace {
        // Archives only carry changed items. Reset activity created since the
        // backup, including ranks that a restored channel may need to claim.
        // Match the recovery_activity partial index and leave catalog data intact.
        sqlx::query(
            "UPDATE media SET favorite=false,seconds=0,completed=false,progress_updated=NULL,
                live_watched=NULL,revision=revision+1
             WHERE owner=$1 AND (favorite OR seconds>0 OR completed
                 OR progress_updated IS NOT NULL OR live_watched IS NOT NULL)",
        )
        .bind(owner)
        .execute(&mut *db)
        .await?;
    }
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
    fn ready(&self, name: &str, value: &Value) -> bool {
        let known = |map: &Ids, id: &Value| {
            id.is_null() || id == 0 || number(id).is_ok_and(|id| map.contains_key(&id))
        };
        match name {
            "startGroup" | "startChannel" => {
                known(&self.media, &value["channel"]) && known(&self.lists, &value["playlist"])
            }
            "navigation" => array(value)
                .iter()
                .all(|tab| self.ready("startGroup", &tab["scope"])),
            "channelFormats" | "backupChannels" => value.as_object().is_none_or(|obj| {
                obj.iter().all(|(key, row)| {
                    key.parse::<i32>()
                        .is_ok_and(|id| self.media.contains_key(&id))
                        && (name != "backupChannels"
                            || known(&self.media, &row["id"])
                                && known(&self.lists, &row["playlist"]))
                })
            }),
            _ => name.strip_prefix("refresh:").is_none_or(|id| {
                id.parse::<i32>()
                    .is_ok_and(|key| self.lists.contains_key(&key))
            }),
        }
    }

    async fn postpone(
        &self,
        db: &mut PgConnection,
        owner: i32,
        name: &str,
        value: &Value,
        locked: bool,
    ) -> ApiResult<bool> {
        if self.ready(name, value) {
            return Ok(false);
        }
        let item = json!({"type":"preference","name":name,"value":value,"locked":locked});
        sqlx::query("INSERT INTO restore_queue(owner,section,key,data) VALUES($1,$2,$3,$4) ON CONFLICT(owner,section,key) DO UPDATE SET data=excluded.data")
           .bind(owner).bind(validate::category(name)).bind(format!("pref:{locked}:{name}")).bind(item).execute(db).await?;
        Ok(true)
    }
    fn remap(&self, name: &str, value: &mut Value) {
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
struct Library {
    owner: i32,
    replace: bool,
    maps: Maps,
}
impl Library {
    async fn sync(
        &mut self,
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
                if self.maps.postpone(db, owner, name, &value, true).await? {
                    continue;
                }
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
            let batch = batch?;

            for mut row in batch {
                let mut name = text(&row["name"]).to_owned();
                if !validate::allowed(&name, selection) {
                    continue;
                }
                let mut value = row["data"].take();
                if self.maps.postpone(db, owner, &name, &value, false).await? {
                    continue;
                }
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
// Resolve local settings only against the target profile's own bindings. The
// source ids are never valid foreign keys on their own, even on a name match.
pub(super) async fn deferred(
    db: &mut PgConnection,
    owner: i32,
    queue: &'static str,
) -> ApiResult<()> {
    let waiting =
        sqlx::query_as::<_, (String, Value)>("SELECT key,d FROM recovered WHERE t='preference'")
            .fetch_all(&mut *db)
            .await?;
    if waiting.is_empty() {
        return Ok(());
    }
    let mut maps = Maps::default();
    for (id, media, list) in sqlx::query_as::<_, (i32, Option<i32>, Option<i32>)>(
        "SELECT (d->>'id')::int,media,playlist FROM recovered WHERE t IN ('binding','reference')",
    )
    .fetch_all(&mut *db)
    .await?
    {
        if let Some(target) = list {
            maps.lists.insert(id, target);
        }
        if let Some(target) = media {
            maps.media.insert(id, target);
        }
    }
    for (key, mut record) in waiting {
        let mut value = record["value"].take();
        let name = text(&record["name"]);
        if !maps.ready(name, &value) {
            continue;
        }
        maps.remap(name, &mut value);
        let mapped = if let Some(id) = name.strip_prefix("refresh:") {
            format!(
                "refresh:{}",
                maps.lists[&id.parse::<i32>().map_err(|_| BAD)?]
            )
        } else {
            name.to_owned()
        };
        if record["locked"] == true {
            sqlx::query("INSERT INTO sync_policy(owner,name,data) VALUES($1,$2,$3) ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data")
                .bind(owner).bind(mapped).bind(value).execute(&mut *db).await?;
        } else {
            sqlx::query("WITH next AS (UPDATE sync_state SET cursor=cursor+1 WHERE owner=$1 RETURNING cursor)
                INSERT INTO sync_records(owner,name,revision,data) SELECT $1,$2,cursor,$3 FROM next
                ON CONFLICT(owner,name) DO UPDATE SET revision=excluded.revision,data=excluded.data")
                .bind(owner).bind(mapped).bind(value).execute(&mut *db).await?;
        }
        sqlx::query(&format!("DELETE FROM {queue} WHERE owner=$1 AND key=$2"))
            .bind(owner)
            .bind(key)
            .execute(&mut *db)
            .await?;
    }
    Ok(())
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
    if has(v, "providers") {
        connections(
            db,
            app,
            &json!({"connections":a.data["unassigned"]}),
            0,
            false,
        )
        .await?;
    }
    // Most personal records match immediately. Keep the working set local
    // to this restore transaction and persist only unresolved references.
    sqlx::query(
        "CREATE TEMP TABLE restore_queue (LIKE recovery_pending INCLUDING INDEXES) ON COMMIT DROP",
    )
    .execute(&mut *db)
    .await?;
    for (i, owner) in owners.into_iter().enumerate() {
        let member = &a.data["accounts"][i];
        if has(v, "providers") {
            connections(db, app, member, owner, true).await?;
        }
        if has(v, "activity") {
            activity(db, &mut a.store, i, owner, replace).await?;
        }
        if replace {
            for section in array(&v["sections"]) {
                sqlx::query("DELETE FROM recovery_pending WHERE owner=$1 AND section=$2")
                    .bind(owner)
                    .bind(text(section))
                    .execute(&mut *db)
                    .await?;
            }
        }
        sqlx::query("WITH prior AS (DELETE FROM recovery_pending WHERE owner=$1 RETURNING owner,section,key,data)
            INSERT INTO restore_queue(owner,section,key,data) SELECT * FROM prior")
            .bind(owner).execute(&mut *db).await?;
        let mut lib = Library {
            owner,
            replace,
            maps: Maps::default(),
        };
        if a.data["version"] == 3 {
            for batch in a.store.batches(i, "personal") {
                personal::stage(db, owner, batch?, v).await?;
            }
        } else {
            personal::legacy(db, owner, &mut a.store, i, member, v).await?;
        }
        // Only settings and sync records can refer to the old local IDs.
        if has(v, "settings") || a.store.count(i, "records") > 0 {
            let bindings=sqlx::query_as::<_,(i32,i32)>(
                "SELECT (r.data->>'id')::int,p.id FROM restore_queue r JOIN playlists p ON p.owner=r.owner
                 LEFT JOIN connections c ON c.id=p.connection WHERE r.owner=$1 AND r.data->>'type'='binding'
                 AND (c.identity::text=r.data->>'service' OR p.handle::text=r.data->>'handle' OR p.quick AND r.data->>'quick'='true')")
                .bind(owner).fetch_all(&mut *db).await?;
            lib.maps.lists.extend(bindings);
            let references=sqlx::query_as::<_,(i32,i32)>(
                "SELECT (r.data->>'id')::int,m.id FROM restore_queue r JOIN media m
                 ON m.owner=r.owner AND m.fingerprint=r.data->>'fingerprint'
                 WHERE r.owner=$1 AND r.data->>'type' IN ('activity','reference') AND r.data->>'id' IS NOT NULL")
                .bind(owner).fetch_all(&mut *db).await?;
            lib.maps.media.extend(references);
        }
        lib.sync(db, &mut a.store, i, member, &selection).await?;
        if replace && has(v, "activity") && restore_existing_activity(db, owner).await? {
            continue;
        }
        personal::resolve(db, owner, "restore_queue").await?;
        sqlx::query("WITH remaining AS (DELETE FROM restore_queue WHERE owner=$1 RETURNING owner,section,key,data)
            INSERT INTO recovery_pending(owner,section,key,data) SELECT * FROM remaining")
            .bind(owner).execute(&mut *db).await?;
    }
    Ok(())
}

// When restoring activity to the same library, avoid pinning, remapping,
// sorting and copying every entry to another temporary table. Fall back
// for missing items and other record types. Replace has already cleared
// this profile's live history, so the restored ranks are free to use.
async fn restore_existing_activity(db: &mut PgConnection, owner: i32) -> ApiResult<bool> {
    let needs_resolution = sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(
           SELECT FROM restore_queue r LEFT JOIN media m
             ON m.owner=r.owner AND m.fingerprint=r.data->>'fingerprint'
           WHERE r.owner=$1 AND (r.section<>'activity' OR r.data->>'type' IS DISTINCT FROM 'activity'
                OR m.id IS NULL
                OR m.content_ref IS DISTINCT FROM r.data->>'content_ref'))"
    ).bind(owner).fetch_one(&mut *db).await?;
    if needs_resolution {
        return Ok(false);
    }
    sqlx::query(
        "UPDATE media m SET favorite=(r.data->>'favorite')::bool,
           seconds=(r.data->>'seconds')::float8, completed=(r.data->>'completed')::bool,
           progress_updated=(r.data->>'progress_updated')::timestamptz,
           live_watched=(r.data->>'live_watched')::int,revision=m.revision+1
         FROM restore_queue r WHERE r.owner=$1 AND m.owner=r.owner
           AND m.fingerprint=r.data->>'fingerprint'",
    )
    .bind(owner)
    .execute(&mut *db)
    .await?;
    sqlx::query("DELETE FROM restore_queue WHERE owner=$1")
        .bind(owner)
        .execute(db)
        .await?;
    Ok(true)
}
