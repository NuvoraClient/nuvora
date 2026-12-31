use super::*;
use envelope::{Export, Material};
use futures_util::TryStreamExt;
use sqlx::PgConnection;
use validate::allowed;

async fn rows(
    db: &mut PgConnection,
    query: &str,
    owner: i32,
    writer: &mut Export<'_>,
    mut transform: impl FnMut(&mut Value) -> ApiResult<bool>,
) -> ApiResult<()> {
    let sql = format!("SELECT row_to_json(t) FROM ({query}) t");
    let mut stream = sqlx::query_scalar::<_, Value>(&sql).bind(owner).fetch(db);
    let mut comma = false;
    writer.push("[")?;
    while let Some(mut value) = stream.try_next().await? {
        if transform(&mut value)? {
            if comma {
                writer.push(",")?;
            }
            comma = true;
            writer.push(&value.to_string())?;
        }
    }
    writer.push("]")
}
fn start(writer: &mut Export<'_>, obj: &Value) -> ApiResult<()> {
    let mut raw = obj.to_string();
    raw.pop();
    writer.push(&raw)
}
async fn services(
    db: &mut PgConnection,
    app: &Shared,
    owner: Option<i32>,
    scoped: bool,
    secrets: bool,
) -> ApiResult<Vec<Value>> {
    let mut services=sqlx::query_scalar::<_,Value>(r#"SELECT row_to_json(t) FROM (SELECT c.addon_disabled AS "addonDisabled", coalesce(x.addon_hidden,'[]'::jsonb) AS "addonHidden", c.id,c.identity,c.label,c.kind,c.mode,c.capacity,(c.all_profiles AND $2) AS "allProfiles",c.parts,c.provider_progress AS "providerProgress",c.hours,c.guide_hours AS "guideHours",c.refresh_schedule AS schedule,c.guide_schedule AS "guideSchedule",c.lan,c.expose,c.owner IS NOT NULL AS personal,c.secret,coalesce(x.enabled,false) AS enabled,coalesce(x.direct_layout,'{}'::jsonb) AS layout
      FROM connections c LEFT JOIN profile_connections x ON x.connection=c.id WHERE ($1::int IS NOT NULL AND x.profile=$1 OR $1 IS NULL AND x.profile IS NULL AND c.owner IS NULL) ORDER BY c.id)t"#).bind(owner).bind(!scoped).fetch_all(&mut *db).await?;
    for row in &mut services {
        let secret = row
            .as_object_mut()
            .unwrap()
            .remove("secret")
            .ok_or(INTERNAL)?;
        if secrets {
            row["endpoint"] = crate::connections::decrypt(app, text(&secret))?;
        }
    }
    Ok(services)
}
async fn write(
    db: &mut PgConnection,
    app: &Shared,
    config: &Value,
    mut writer: Export<'_>,
) -> ApiResult<()> {
    let scoped = config["username"].as_str();
    let settings = has(config, "settings");
    let providers = has(config, "providers");
    let activity = has(config, "activity");
    let secrets = config["secrets"] == true;
    let accounts=sqlx::query_scalar::<_,Value>("SELECT row_to_json(t) FROM (SELECT p.id,p.identity,p.name AS display,p.pin IS NOT NULL AS protected,(SELECT username FROM accounts WHERE id=p.created_for AND NOT admin) AS \"createdFor\",p.avatar,lower(p.name) AS username,(SELECT name FROM appearance_groups WHERE id=p.appearance_group) AS appearance,p.preferred_theme,p.locked_theme FROM profiles p WHERE ($1::text IS NULL OR lower(p.name)=$1) ORDER BY p.id)t").bind(scoped).fetch_all(&mut *db).await?;
    if accounts.is_empty() {
        return Err(Error(404, "Profile not found"));
    }
    let mut root = json!({"version":3,"kind":"server","sections":config["sections"],"secrets":secrets,"created":chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Millis,true)});
    if let Some(name) = scoped {
        root["username"] = json!(name)
    } else if settings {
        let defaults=sqlx::query_scalar::<_,Value>("SELECT json_build_object('defaultTheme',default_theme,'preferences',preferences,'enforced',enforced) FROM server_settings").fetch_one(&mut *db).await?;
        root.as_object_mut()
            .unwrap()
            .extend(defaults.as_object().unwrap().clone());
        for (name, query) in [
            (
                "settingsTemplates",
                "SELECT name,settings FROM settings_templates ORDER BY id",
            ),
            (
                "groups",
                "SELECT name,theme,preferences,enforced FROM appearance_groups ORDER BY id",
            ),
            (
                "templates",
                "SELECT name,mode,theme FROM appearance_templates ORDER BY id",
            ),
        ] {
            root[name] = Value::Array(
                sqlx::query_scalar(&format!("SELECT row_to_json(t) FROM ({query})t"))
                    .fetch_all(&mut *db)
                    .await?,
            );
        }
    }
    if scoped.is_none() && settings {
        root["users"]=Value::Array(sqlx::query_scalar("SELECT json_build_object('username',username,'disabled',disabled,'canImport',can_import,'deviceLimit',device_limit,'playbackLimit',playback_limit) FROM accounts WHERE NOT admin ORDER BY id").fetch_all(&mut *db).await?);
    }
    if scoped.is_none() && providers {
        root["unassigned"] = services(db, app, None, false, secrets).await?.into();
    }
    start(&mut writer, &root)?;
    writer.push(r#","accounts":["#)?;
    for (i, mut member) in accounts.into_iter().enumerate() {
        let owner = crate::auth::id(&member);
        member.as_object_mut().unwrap().remove("id");
        if i > 0 {
            writer.push(",")?;
        }
        if scoped.is_some() || !settings || member["createdFor"].is_null() {
            member.as_object_mut().unwrap().remove("createdFor");
        }
        if settings {
            member["grants"]=Value::Array(sqlx::query_scalar("SELECT json_build_object('login',a.username,'settings',x.settings,'sources',x.sources) FROM profile_access x JOIN accounts a ON x.account=a.id WHERE x.profile=$1 ORDER BY a.id").bind(owner).fetch_all(&mut *db).await?);
        }
        if providers {
            member["connections"] = services(db, app, Some(owner), scoped.is_some(), secrets)
                .await?
                .into();
        }
        member["locks"] = if settings {
            Value::Array(sqlx::query_scalar("SELECT json_build_object('name',name,'data',data) FROM sync_policy WHERE owner=$1").bind(owner).fetch_all(&mut *db).await?)
        } else {
            json!([])
        };
        start(&mut writer, &member)?;
        if activity {
            writer.push(r#","direct":"#)?;
            rows(db,"SELECT service,ref,revision,favorite,seconds,completed,visited::text FROM direct_activity WHERE owner=$1 AND (favorite OR seconds>0 OR completed OR visited IS NOT NULL)",owner,&mut writer,|_|Ok(true)).await?;
            writer.push(r#","retained":"#)?;
            rows(db,"SELECT content_ref,title,kind,favorite,seconds,completed,progress_updated::text,live_watched FROM retained_activity WHERE owner=$1",owner,&mut writer,|_|Ok(true)).await?;
        }
        writer.push(r#","records":"#)?;
        rows(db,"SELECT name,data FROM sync_records WHERE owner=$1 AND data IS NOT NULL ORDER BY revision",owner,&mut writer,|r|Ok(allowed(text(&r["name"]),config))).await?;
        writer.push(r#","personal":"#)?;
        let sql = personal::export_query(settings, activity, providers);
        rows(db, &sql, owner, &mut writer, |row| {
            let item = &mut row["item"];
            if let Some(cipher) = item.as_object_mut().ok_or(INTERNAL)?.remove("cipher")
                && let Some(address) = cipher.as_str().and_then(|v| app.vault.open(v).ok())
            {
                item["content_ref"] =
                    json!(crate::security::digest(&format!("personal|{address}")));
            }
            Ok(true)
        })
        .await?;
        writer.push("}")?;
    }
    writer.push("]}")?;
    writer.finish()
}

pub async fn make(
    app: &Shared,
    kind: &str,
    config: &Value,
    key: Material,
    actor: Option<i32>,
) -> ApiResult<String> {
    let folder = &app.backups.folder;
    let name = format!("{kind}-{}-{}.nuvora", now(), Uuid::new_v4());
    let mut temp = tempfile::Builder::new()
        .suffix(".partial")
        .tempfile_in(folder)?;
    let mut tx = app.db.begin().await?;
    // A single MVCC snapshot keeps streamed sections consistent without
    // blocking playlist publication for the duration of a large export.
    sqlx::query("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
        .execute(&mut *tx)
        .await?;
    write(
        &mut tx,
        app,
        config,
        Export::new(temp.as_file_mut(), &key, &app.backups)?,
    )
    .await?;
    tx.commit().await?;
    temp.as_file().sync_all()?;
    temp.persist_noclobber(folder.join(&name))
        .map_err(|_| INTERNAL)?;
    sqlx::query("INSERT INTO audit(actor,action,subject) SELECT $1,'backup_created',id FROM accounts WHERE admin").bind(actor).execute(&app.db).await?;
    Ok(name)
}
