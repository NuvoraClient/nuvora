use super::*;
use envelope::{Export, Material};
use futures_util::TryStreamExt;
use sqlx::PgConnection;
use validate::{ACTIVITY, OWNED, TABLES, allowed};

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
async fn write(
    db: &mut PgConnection,
    app: &Shared,
    config: &Value,
    mut writer: Export<'_>,
) -> ApiResult<()> {
    let scoped = config["username"].as_str();
    let settings = has(config, "settings");
    let library = has(config, "library");
    let activity = has(config, "activity");
    let secrets = config["secrets"] == true;
    let accounts=sqlx::query_scalar::<_,Value>("SELECT row_to_json(t) FROM (SELECT p.id,p.identity,p.name AS display,p.pin IS NOT NULL AS protected,p.avatar,lower(p.name) AS username,(SELECT name FROM appearance_groups WHERE id=p.appearance_group) AS appearance,p.preferred_theme,p.locked_theme FROM profiles p WHERE ($1::text IS NULL OR lower(p.name)=$1) ORDER BY p.id)t").bind(scoped).fetch_all(&mut *db).await?;
    if accounts.is_empty() {
        return Err(Error(404, "Profile not found"));
    }
    let mut root = json!({"version":2,"kind":"server","sections":config["sections"],"secrets":secrets,"created":chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Millis,true)});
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
    start(&mut writer, &root)?;
    writer.push(r#","accounts":["#)?;
    for (i, mut member) in accounts.into_iter().enumerate() {
        let owner = crate::auth::id(&member);
        member.as_object_mut().unwrap().remove("id");
        if i > 0 {
            writer.push(",")?;
        }
        if settings {
            member["grants"]=Value::Array(sqlx::query_scalar("SELECT json_build_object('login',a.username,'settings',x.settings,'sources',x.sources) FROM profile_access x JOIN accounts a ON x.account=a.id WHERE x.profile=$1 ORDER BY a.id").bind(owner).fetch_all(&mut *db).await?);
        }
        if secrets && (has(config, "providers") || library) {
            let mut services=sqlx::query_scalar::<_,Value>(r#"SELECT row_to_json(t) FROM (SELECT c.addon_disabled AS "addonDisabled", x.addon_hidden AS "addonHidden", c.id,c.identity,c.label,c.kind,c.mode,c.capacity,(c.all_profiles AND $2) AS "allProfiles",c.parts,c.provider_progress AS "providerProgress",c.hours,c.guide_hours AS "guideHours",c.refresh_schedule AS schedule,c.guide_schedule AS "guideSchedule",c.lan,c.expose,c.owner IS NOT NULL AS personal,c.secret,x.enabled,x.direct_layout AS layout
      FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.profile=$1 ORDER BY c.id)t"#).bind(owner).bind(scoped.is_none()).fetch_all(&mut *db).await?;
            for row in &mut services {
                let secret = row
                    .as_object_mut()
                    .unwrap()
                    .remove("secret")
                    .ok_or(INTERNAL)?;
                row["endpoint"] = crate::connections::decrypt(app, text(&secret))?;
            }
            member["connections"] = Value::Array(services);
        }
        member["locks"] = if settings {
            Value::Array(sqlx::query_scalar("SELECT json_build_object('name',name,'data',data) FROM sync_policy WHERE owner=$1").bind(owner).fetch_all(&mut *db).await?)
        } else {
            json!([])
        };
        start(&mut writer, &member)?;
        if activity {
            writer.push(r#","direct":"#)?;
            rows(db,"SELECT service,ref,revision,favorite,seconds,completed,visited::text FROM direct_activity WHERE owner=$1",owner,&mut writer,|_|Ok(true)).await?;
            writer.push(r#","retained":"#)?;
            rows(db,"SELECT content_ref,title,kind,favorite,seconds,completed,progress_updated::text,live_watched FROM retained_activity WHERE owner=$1",owner,&mut writer,|_|Ok(true)).await?;
        }
        writer.push(r#","records":"#)?;
        rows(db,"SELECT name,data FROM sync_records WHERE owner=$1 AND data IS NOT NULL ORDER BY revision",owner,&mut writer,|r|Ok(allowed(text(&r["name"]),config))).await?;
        writer.push(r#","tables":{"#)?;
        let mut comma = "";
        for &(table, fields) in TABLES {
            if !(library || table == "media" && activity) {
                continue;
            }
            let filter = if OWNED.contains(&table) {
                "owner=$1"
            } else {
                match table {
                    "channel_group_members" => {
                        "group_id IN (SELECT id FROM channel_groups WHERE owner=$1)"
                    }
                    "channel_logos" => "media IN (SELECT id FROM media WHERE owner=$1)",
                    _ => "playlist IN (SELECT id FROM playlists WHERE owner=$1)",
                }
            };
            let columns = fields
                .split_whitespace()
                .filter(|k| table != "media" || activity || !ACTIVITY.contains(k))
                .map(|k| {
                    if !(secrets && library) && matches!(k, "address" | "logo" | "poster") {
                        format!("NULL AS {k}")
                    } else {
                        k.to_owned()
                    }
                })
                .collect::<Vec<_>>()
                .join(",");
            // Preserve the portable archive format. Stream logical memberships
            // through the existing allowlist, redaction and encryption path.
            let source=match table {
                "playlist_shows"=>"library_shows",
                "media" if library=>"(SELECT owner,id,fingerprint,address,content_ref,title,kind,category,provider,duration,visible,channel_name,channel_number,channel_position,favorite,seconds,completed,progress_updated,live_watched FROM current_media
                    UNION ALL SELECT owner,id,encode(identity,'hex'),address,content_ref,title,kind,category,provider,duration,enabled AND usable,NULL,NULL,NULL,false,0,false,NULL,NULL FROM catalog_available) m",
                "playlist_items"=>"(SELECT playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,season,episode,connections,usable FROM current_items
                    UNION ALL SELECT playlist,id,title,kind,category,provider,duration,logo,NULL,NULL,series,season,episode,connections,usable FROM catalog_available) i",
                "lineup"=>"(SELECT playlist,media,kind,code,category FROM current_lineup UNION ALL SELECT playlist,id,kind,code,category FROM catalog_available) l",
                "media"=>"current_media",
                _=>table
            };
            writer.push(&format!(r#"{comma}"{table}":"#))?;
            comma = ",";
            rows(
                db,
                &format!("SELECT {columns} FROM {source} WHERE {filter}"),
                owner,
                &mut writer,
                |r| {
                    for key in ["address", "logo", "poster"] {
                        if let Some(s) = r[key].as_str() {
                            r[key] = json!(app.vault.open(s)?);
                        }
                    }
                    Ok(true)
                },
            )
            .await?;
        }
        writer.push("}}")?;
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
