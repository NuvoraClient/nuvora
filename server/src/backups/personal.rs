//! Sparse user-authored data. Never walk catalog_available to export a profile.
use super::*;
use sqlx::PgConnection;

pub fn export_query(settings: bool, activity: bool, providers: bool) -> String {
    let mut queries = vec![format!(
        "SELECT data AS item FROM recovery_pending WHERE owner=$1 AND (section='settings' AND {settings} OR section='activity' AND {activity} OR section='providers' AND {providers})"
    )];
    if activity {
        queries.push("SELECT jsonb_build_object('type','activity','id',id,'fingerprint',fingerprint,'content_ref',content_ref,'cipher',CASE WHEN content_ref IS NULL THEN address END,'favorite',favorite,'seconds',seconds,'completed',completed,'progress_updated',progress_updated,'live_watched',live_watched)
        FROM media WHERE owner=$1 AND (favorite OR seconds>0 OR completed OR progress_updated IS NOT NULL OR live_watched IS NOT NULL)".into());
    }
    if settings || providers {
        // Only handles and UUIDs for remapping local references, never list contents.
        queries.push("SELECT jsonb_build_object('type','binding','id',p.id,'handle',p.handle,'service',c.identity,'quick',p.quick) FROM playlists p LEFT JOIN connections c ON c.id=p.connection WHERE p.owner=$1 AND
        (EXISTS(SELECT FROM sync_records WHERE owner=$1 AND (name IN ('navigation','startChannel','startGroup','backupChannels') OR name='refresh:'||p.id))
        OR EXISTS(SELECT FROM sync_policy WHERE owner=$1 AND name IN ('navigation','startChannel','startGroup','backupChannels')))".into());
    }
    if settings {
        queries.push("SELECT jsonb_build_object('type','label','fingerprint',fingerprint,'content_ref',content_ref,'channel_name',channel_name,'channel_number',channel_number,'channel_position',channel_position)
          FROM media WHERE owner=$1 AND (channel_name IS NOT NULL OR channel_number IS NOT NULL OR channel_position IS NOT NULL)".into());
        queries.push("SELECT jsonb_build_object('type','reference','id',m.id,'fingerprint',m.fingerprint,'content_ref',m.content_ref)
          FROM media m JOIN (
            WITH choices AS (SELECT name,data FROM sync_records WHERE owner=$1 AND name IN ('startChannel','channelFormats','backupChannels') UNION ALL SELECT name,data FROM sync_policy WHERE owner=$1 AND name IN ('startChannel','channelFormats','backupChannels'))
            SELECT (data->>'channel')::int id FROM choices WHERE name='startChannel'
            UNION SELECT key::int FROM choices CROSS JOIN LATERAL jsonb_each(CASE WHEN name IN ('channelFormats','backupChannels') AND jsonb_typeof(data)='object' THEN data ELSE '{}'::jsonb END)
            UNION SELECT (value->>'id')::int FROM choices CROSS JOIN LATERAL jsonb_each(CASE WHEN name='backupChannels' AND jsonb_typeof(data)='object' THEN data ELSE '{}'::jsonb END)
          ) refs ON m.id=refs.id WHERE m.owner=$1".into());
        queries.push("SELECT jsonb_build_object('type','group','name',name) FROM channel_groups WHERE owner=$1".into());
        queries.push("SELECT jsonb_build_object('type','member','name',g.name,'fingerprint',m.fingerprint,'content_ref',m.content_ref) FROM channel_groups g JOIN channel_group_members x ON x.group_id=g.id JOIN media m ON m.id=x.media WHERE g.owner=$1 AND m.owner=$1".into());
        queries.push("SELECT jsonb_build_object('type','hidden','name',h.name,'fingerprint',m.fingerprint,'content_ref',m.content_ref) FROM hidden_channels h LEFT JOIN media m ON m.id=h.media WHERE h.owner=$1".into());
        queries.push("SELECT jsonb_build_object('type','guide','handle',p.handle,'service',c.identity,'fingerprint',m.fingerprint,'content_ref',m.content_ref,'channel',s.channel,'minutes',s.minutes) FROM guide_settings s JOIN playlists p ON p.id=s.playlist LEFT JOIN connections c ON c.id=p.connection JOIN media m ON m.id=s.media WHERE p.owner=$1 AND m.owner=$1".into());
        for table in ["preferred_groups", "lineup_selection"] {
            queries.push(format!("SELECT (to_jsonb(g)-'playlist')||jsonb_build_object('type','{table}','handle',p.handle,'service',c.identity) FROM {table} g JOIN playlists p ON p.id=g.playlist LEFT JOIN connections c ON c.id=p.connection WHERE p.owner=$1"));
        }
    }
    queries.join(" UNION ALL ")
}

pub fn valid(row: &Value) -> bool {
    let item = &row["item"];
    if item["type"] == "preference" {
        let name = text(&item["name"]);
        return keys(row, "item")
            && keys(item, "type name value locked")
            && item["locked"].is_boolean()
            && (matches!(
                name,
                "startChannel" | "startGroup" | "channelFormats" | "backupChannels" | "navigation"
            ) || name.starts_with("refresh:") && item["locked"] == false)
            && nuvora_core::sync::valid_record(name, &item["value"]);
    }
    let fields = match text(&item["type"]) {
        "reference" if item["id"].is_i64() && item["fingerprint"].is_string() => {
            "type id fingerprint content_ref"
        }
        "label"
            if item["fingerprint"].is_string()
                && (item["channel_number"].is_null()
                    || item["channel_number"]
                        .as_i64()
                        .is_some_and(|n| (1..=999999).contains(&n)))
                && (item["channel_position"].is_null()
                    || item["channel_position"]
                        .as_i64()
                        .is_some_and(|n| n > 0 && n <= i32::MAX.into()))
                && (item["channel_name"].is_null()
                    || (1..=80).contains(&text(&item["channel_name"]).chars().count())) =>
        {
            "type fingerprint content_ref channel_name channel_number channel_position"
        }
        "activity"
            if item["favorite"].is_boolean()
                && item["completed"].is_boolean()
                && item["seconds"].as_f64().is_some_and(|n| n >= 0.0)
                && (item["live_watched"].is_null()
                    || item["live_watched"]
                        .as_i64()
                        .is_some_and(|n| n > 0 && n <= i32::MAX as i64))
                && (item["progress_updated"].is_null() || item["progress_updated"].is_string()) =>
        {
            "type id fingerprint content_ref favorite seconds completed progress_updated live_watched"
        }
        "binding"
            if item["id"].is_i64() && (item["quick"].is_null() || item["quick"].is_boolean()) =>
        {
            "type id handle service quick"
        }
        "group" if item["name"].is_string() => "type name",
        "member" | "hidden" if item["name"].is_string() => "type name fingerprint content_ref",
        "guide" if item["minutes"].is_i64() => {
            "type handle service channel minutes fingerprint content_ref"
        }
        "preferred_groups" if item["position"].is_i64() && item["category"].is_string() => {
            "type handle service kind category position"
        }
        "lineup_selection" if item["code"].is_string() => "type handle service kind code",
        _ => return false,
    };
    keys(row, "item")
        && keys(item, fields)
        && item
            .as_object()
            .is_some_and(|o| o.values().all(|v| !v.is_array() && !v.is_object()))
        && (item["content_ref"].is_null()
            || hex::decode(text(&item["content_ref"])).is_ok_and(|v| v.len() == 32))
        && (item["service"].is_null() || nuvora_core::sync::uuid(text(&item["service"])))
        && (item["fingerprint"].is_null() || (1..=256).contains(&text(&item["fingerprint"]).len()))
        && (!matches!(text(&item["type"]), "activity" | "member" | "guide")
            || item["fingerprint"].is_string())
}

// References that cannot yet be resolved remain portable and survive restart.
pub async fn stage(
    db: &mut PgConnection,
    owner: i32,
    batch: Vec<Value>,
    selection: &Value,
) -> ApiResult<()> {
    let mut keys = Vec::with_capacity(batch.len());
    let mut sections = Vec::with_capacity(batch.len());
    let mut entries = Vec::with_capacity(batch.len());
    for mut row in batch {
        let item = row["item"].take();
        let section = match text(&item["type"]) {
            "activity" => "activity",
            "preference" if text(&item["name"]).starts_with("refresh:") => "providers",
            "binding" if !has(selection, "settings") => "providers",
            _ => "settings",
        };
        if !has(selection, section) {
            continue;
        }
        let key = if item["type"] == "preference" {
            format!("pref:{}:{}", item["locked"], text(&item["name"]))
        } else if section == "activity" {
            format!("activity:{}", text(&item["fingerprint"]))
        } else {
            crate::security::digest(&item.to_string())
        };
        keys.push(key);
        sections.push(section);
        entries.push(item);
    }
    if !entries.is_empty() {
        // Send each record once, without a second JSON envelope for the
        // section and key. A later record supersedes a pending copy.
        sqlx::query(
            "INSERT INTO restore_queue(owner,section,key,data)
             SELECT DISTINCT ON(section,key) $1,section,key,data
             FROM unnest($2::text[],$3::text[],$4::jsonb[]) WITH ORDINALITY AS x(section,key,data,seq)
             ORDER BY section,key,seq DESC
             ON CONFLICT(owner,section,key) DO UPDATE SET data=excluded.data",
        )
        .bind(owner)
        .bind(sections)
        .bind(keys)
        .bind(entries)
        .execute(db)
        .await?;
    }
    Ok(())
}

pub async fn reconnect(db: &mut PgConnection, owner: i32) -> ApiResult<()> {
    resolve(db, owner, "recovery_pending").await
}

pub(super) async fn resolve(
    db: &mut PgConnection,
    owner: i32,
    queue: &'static str,
) -> ApiResult<()> {
    if !sqlx::query_scalar::<_, bool>(&format!(
        "SELECT EXISTS(SELECT FROM {queue} WHERE owner=$1)"
    ))
    .bind(owner)
    .fetch_one(&mut *db)
    .await?
    {
        return Ok(());
    }
    // Pin only a single authorized virtual match. Duplicate content across
    // connections must not cause a restore to guess which copy was watched.
    sqlx::query(&format!("WITH wanted AS MATERIALIZED (SELECT DISTINCT decode(data->>'content_ref','hex') AS ref FROM {queue} WHERE owner=$1 AND data->>'content_ref' IS NOT NULL),
        candidates AS MATERIALIZED (SELECT ref,min(v.id) AS id FROM wanted w CROSS JOIN LATERAL
        (SELECT id FROM catalog_available WHERE owner=$1 AND enabled AND usable AND content_key=w.ref LIMIT 2) v
        WHERE NOT EXISTS(SELECT FROM media WHERE owner=$1 AND content_ref=encode(w.ref,'hex')) GROUP BY ref HAVING count(*)=1)
        SELECT catalog_pin($1,id) FROM candidates")).bind(owner).execute(&mut *db).await?;
    sqlx::query(&format!("CREATE TEMP TABLE recovered ON COMMIT DROP AS SELECT r.key,r.section,r.data d,r.data->>'type' t,
        coalesce(m.id,alt.id) media,p.id playlist FROM {queue} r
        LEFT JOIN media m ON m.owner=r.owner AND m.fingerprint=r.data->>'fingerprint'
        LEFT JOIN LATERAL (SELECT min(id) id FROM (SELECT id FROM media WHERE owner=r.owner AND content_ref=r.data->>'content_ref' LIMIT 2) matches HAVING count(*)=1) alt ON m.id IS NULL
        LEFT JOIN playlists p ON p.owner=r.owner AND (CASE WHEN r.data->>'service' IS NOT NULL THEN p.connection=(SELECT id FROM connections WHERE identity=(r.data->>'service')::uuid) WHEN r.data->>'quick'='true' THEN p.quick ELSE p.handle::text=r.data->>'handle' END)
        WHERE r.owner=$1")).bind(owner).execute(&mut *db).await?;
    restore::deferred(db, owner, queue).await?;
    for sql in [
        "UPDATE media SET channel_number=NULL WHERE owner=$1 AND id IN (SELECT media FROM recovered WHERE t='label')",
        "UPDATE media m SET channel_name=d->>'channel_name',channel_position=(d->>'channel_position')::int,channel_version=m.channel_version+1,
           channel_number=CASE WHEN NOT EXISTS(SELECT FROM media x WHERE x.owner=$1 AND x.channel_number=(d->>'channel_number')::int) THEN (d->>'channel_number')::int END FROM recovered WHERE t='label' AND m.id=recovered.media AND m.owner=$1",
        "INSERT INTO channel_groups(owner,name) SELECT $1,d->>'name' FROM recovered WHERE t IN ('group','member') ON CONFLICT DO NOTHING",
        "INSERT INTO channel_group_members SELECT g.id,r.media FROM recovered r JOIN channel_groups g ON g.owner=$1 AND g.name=r.d->>'name' WHERE t='member' AND r.media IS NOT NULL ON CONFLICT DO NOTHING",
        "INSERT INTO hidden_channels(owner,name,media) SELECT $1,d->>'name',media FROM recovered WHERE t='hidden' AND (d->>'fingerprint' IS NULL OR media IS NOT NULL) ON CONFLICT DO NOTHING",
        "INSERT INTO guide_settings(playlist,media,channel,minutes) SELECT playlist,media,d->>'channel',(d->>'minutes')::int FROM recovered WHERE t='guide' AND playlist IS NOT NULL AND media IS NOT NULL AND $1::int>0 ON CONFLICT(playlist,media) DO UPDATE SET channel=excluded.channel,minutes=excluded.minutes",
        "INSERT INTO preferred_groups SELECT playlist,d->>'kind',d->>'category',(d->>'position')::int FROM recovered WHERE t='preferred_groups' AND playlist IS NOT NULL AND $1::int>0 ON CONFLICT(playlist,kind,category) DO UPDATE SET position=excluded.position",
        "INSERT INTO lineup_selection SELECT playlist,d->>'kind',d->>'code' FROM recovered WHERE t='lineup_selection' AND playlist IS NOT NULL AND $1::int>0 ON CONFLICT DO NOTHING",
        "UPDATE media SET live_watched=NULL WHERE owner=$1 AND live_watched IS NOT NULL AND id IN (SELECT media FROM recovered WHERE t='activity')",
        "UPDATE media m SET favorite=(d->>'favorite')::bool,seconds=(d->>'seconds')::float8,completed=(d->>'completed')::bool,progress_updated=(d->>'progress_updated')::timestamptz,
          live_watched=CASE WHEN NOT EXISTS(SELECT FROM media x WHERE x.owner=$1 AND x.live_watched=(d->>'live_watched')::int) THEN (d->>'live_watched')::int END, revision=m.revision+1 FROM recovered WHERE t='activity' AND m.id=recovered.media AND m.owner=$1",
        &format!("DELETE FROM {queue} x USING recovered r WHERE x.owner=$1 AND x.section=r.section AND x.key=r.key AND
           (t='group' OR t='hidden' AND d->>'fingerprint' IS NULL OR t IN ('member','hidden','activity','label') AND media IS NOT NULL OR t='guide' AND playlist IS NOT NULL AND media IS NOT NULL OR t IN ('preferred_groups','lineup_selection') AND playlist IS NOT NULL OR t IN ('binding','reference') AND NOT EXISTS(SELECT FROM {queue} WHERE owner=$1 AND data->>'type'='preference'))")
    ]{sqlx::query(sql).bind(owner).execute(&mut *db).await?;}
    sqlx::query("DROP TABLE recovered").execute(db).await?;
    Ok(())
}

// Legacy catalogs are authenticated and validated but never published.
// Keep only changed activity, group choices and stable reference bindings.
pub async fn legacy(
    db: &mut PgConnection,
    owner: i32,
    store: &mut stage::Store,
    i: usize,
    member: &Value,
    selection: &Value,
) -> ApiResult<()> {
    let mut groups = HashMap::new();
    let mut lists = HashMap::new();
    for batch in store.batches(i, "tables/playlists") {
        let mut rows = vec![];
        for row in batch? {
            let service = array(&member["connections"])
                .iter()
                .find(|c| c["id"] == row["connection"])
                .map(|c| &c["identity"]);
            let binding = json!({"type":"binding","id":row["id"],"handle":row["handle"],"service":service,"quick":row["quick"]});
            lists.insert(row["id"].clone(), binding.clone());
            rows.push(json!({"item":binding}));
        }
        stage(db, owner, rows, selection).await?;
    }
    for batch in store.batches(i, "tables/channel_groups") {
        for row in batch? {
            groups.insert(row["id"].clone(), row["name"].clone());
            stage(
                db,
                owner,
                vec![json!({"item":{"type":"group","name":row["name"]}})],
                selection,
            )
            .await?;
        }
    }
    let mut changes: HashMap<Value, Vec<Value>> = HashMap::new();
    for (name, kind) in [
        ("hidden_channels", "hidden"),
        ("channel_group_members", "member"),
        ("guide_settings", "guide"),
        ("preferred_groups", "preferred_groups"),
        ("lineup_selection", "lineup_selection"),
    ] {
        for batch in store.batches(i, &format!("tables/{name}")) {
            for row in batch? {
                let mut item = json!({"type":kind});
                for k in [
                    "name", "minutes", "channel", "code", "category", "position", "kind",
                ] {
                    if let Some(v) = row.get(k) {
                        item[k] = v.clone();
                    }
                }
                if kind == "member" {
                    item["name"] = groups.get(&row["group_id"]).ok_or(BAD)?.clone();
                }
                if let Some(binding) = lists.get(&row["playlist"]) {
                    for k in ["handle", "service"] {
                        item[k] = binding[k].clone();
                    }
                }
                if row["media"].is_null() {
                    stage(db, owner, vec![json!({"item":item})], selection).await?;
                } else {
                    changes.entry(row["media"].clone()).or_default().push(item);
                }
            }
        }
    }
    for batch in store.batches(i, "tables/media") {
        let mut rows = vec![];
        for row in batch? {
            let mut items = changes.remove(&row["id"]).unwrap_or_default();
            if ["channel_name", "channel_position", "channel_number"]
                .iter()
                .any(|k| !row[k].is_null())
            {
                items.push(json!({"type":"label","channel_name":row["channel_name"],"channel_number":row["channel_number"],"channel_position":row["channel_position"]}));
            }
            if row["favorite"] == true
                || row["completed"] == true
                || row["seconds"].as_f64().unwrap_or_default() > 0.0
                || !row["live_watched"].is_null()
                || !row["progress_updated"].is_null()
            {
                items.push(json!({"type":"activity","id":row["id"],"favorite":row["favorite"]==true,"seconds":row.get("seconds").cloned().unwrap_or(json!(0)),"completed":row["completed"]==true,"progress_updated":row["progress_updated"],"live_watched":row["live_watched"]}));
            }
            for mut item in items {
                item["content_ref"] = row["content_ref"].clone();
                if item["content_ref"].is_null()
                    && let Some(link) = row["address"].as_str()
                {
                    item["content_ref"] =
                        json!(crate::security::digest(&format!("personal|{link}")));
                }
                item["fingerprint"] = row["fingerprint"].clone();
                let record = json!({"item":item});
                if !valid(&record) {
                    return Err(BAD);
                }
                rows.push(record);
            }
        }
        stage(db, owner, rows, selection).await?;
    }
    Ok(())
}
