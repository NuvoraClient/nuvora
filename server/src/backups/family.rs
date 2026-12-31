use super::*;
use crate::{
    profiles::release,
    security::{digest, hash},
};
use sqlx::PgConnection;
use stage::Archive;
use std::collections::HashSet;
const CHANGED: Error = Error(409, "The family changed. Preview the backup again.");
const MAPPING: Error = Error(400, "Review the login mapping");

pub fn valid(v: &Value) -> bool {
    keys(
        v,
        "file password uploadId name family users sections review replace",
    ) && sections(v)
        && v.get("users").is_none_or(|users| {
            users.is_array()
                && array(users).iter().all(|u| {
                    keys(u, "username password")
                        && nuvora_core::valid_username(text(&u["username"]))
                        && nuvora_core::valid_password(text(&u["password"]))
                })
        })
        && text(&v["review"]).len() == 64
        && v["replace"].is_boolean()
        && v.get("family").is_none_or(|choices| {
            choices.is_array()
                && array(choices).iter().all(|c| {
                    keys(c, "pin create map")
                        && c.get("pin").is_none_or(|p| nuvora_core::valid_pin(text(p)))
                        && c.get("create").is_none_or(Value::is_boolean)
                        && c.get("map").is_none_or(|m| {
                            m.is_array()
                                && array(m).iter().all(|v| {
                                    v.is_null()
                                        || v.as_i64().is_some_and(|n| n > 0 && n <= i32::MAX.into())
                                })
                        })
                })
        })
}
pub async fn review(
    db: &mut PgConnection,
    session: &str,
    a: &Archive,
    lock: bool,
) -> ApiResult<Value> {
    let data = &a.data;
    let logins = sqlx::query_scalar::<_, Value>(&format!(
        "SELECT json_build_object('id',id,'username',username) FROM accounts ORDER BY id {}",
        if lock { "FOR SHARE" } else { "" }
    ))
    .fetch_all(&mut *db)
    .await?;
    let profiles=sqlx::query_scalar::<_,Value>(&format!("SELECT json_build_object('identity',identity,'name',lower(name),'revision',revision,'id',id,'protected',pin IS NOT NULL) FROM profiles ORDER BY id {}",if lock{"FOR UPDATE"}else{""})).fetch_all(&mut *db).await?;
    let accounts=array(&data["accounts"]).iter().enumerate().map(|(i,member)|{
        let found=profiles.iter().find(|p|p["identity"]==member["identity"]).or_else(||profiles.iter().find(|p|p["name"]==member["username"]));
        let mut row=json!({"name":member.get("display").unwrap_or(&member["username"]),"exists":found.is_some(),"protected":member["protected"]==true&&found.is_none_or(|p|p["protected"]!=true),"records":a.store.count(i,"records"),"media":a.store.count(i,"tables/media")+a.store.count(i,"personal"),"connections":array(&member["connections"]).len(),"grants":array(&member["grants"])});
        if let Some(p)=found{row["target"]=p["name"].clone();}
        row
    }).collect::<Vec<_>>();
    let review = digest(&format!(
        "{session}{}{}",
        a.fingerprint,
        json!([profiles, logins])
    ));
    Ok(
        json!({"review":review,"accounts":accounts,"logins":logins,"users":array(&data["users"]),"legacy":data["version"]!=3,"unassigned":array(&data["unassigned"]).len(),"sections":data["sections"],"secrets":data["secrets"],"created":data["created"]}),
    )
}
pub async fn apply(
    app: &Shared,
    actor: i32,
    session: &str,
    v: &Value,
    mut a: Archive,
    preview: Value,
) -> ApiResult<String> {
    if array(&v["sections"]).iter().any(|s| !has(&a.data, text(s))) {
        return Err(Error(400, "Unavailable backup section"));
    }
    if preview["review"] != v["review"] {
        return Err(CHANGED);
    }
    let mut passwords = HashMap::new();
    if has(v, "settings") {
        for user in array(&a.data["users"]) {
            let username = text(&user["username"]);
            if array(&preview["logins"])
                .iter()
                .any(|u| text(&u["username"]).eq_ignore_ascii_case(username))
            {
                continue;
            }
            let choice = array(&v["users"])
                .iter()
                .find(|u| u["username"] == username)
                .ok_or(Error(400, "Enter fresh passwords for missing users"))?;
            passwords.insert(username.to_owned(), hash(text(&choice["password"])).await?);
        }
    }
    let mut pins = HashMap::new();
    for (i, row) in array(&preview["accounts"]).iter().enumerate() {
        let choice = &v["family"][i];
        if row["exists"] != true && choice["create"] != true {
            return Err(Error(409, "Confirm creation of missing profiles"));
        }
        if row["protected"] == true {
            let pin = choice["pin"]
                .as_str()
                .ok_or(Error(400, "Enter a new PIN for protected profiles"))?;
            pins.insert(i, hash(pin).await?);
        }
    }
    let recovery = export::make(
        app,
        "recovery",
        &json!({"sections":PARTS,"secrets":a.data["secrets"]}),
        envelope::fresh(text(&v["password"])).await?,
        Some(actor),
    )
    .await?;
    let mut tx = app.db.begin().await?;
    sqlx::query("SELECT 1 FROM accounts JOIN sessions ON account=accounts.id WHERE accounts.id=$1 AND admin AND NOT disabled AND digest=$2 AND access_expires>now() AND expires>now() FOR UPDATE").bind(actor).bind(session).fetch_optional(&mut *tx).await?.ok_or(Error(403,"Administrator access required"))?;
    sqlx::query("SELECT singleton FROM server_settings WHERE singleton FOR UPDATE")
        .execute(&mut *tx)
        .await?;
    if review(&mut tx, session, &a, true).await?["review"] != v["review"] {
        return Err(CHANGED);
    }
    let mut created = HashMap::new();
    for user in array(&a.data["users"]) {
        let login = text(&user["username"]);
        if let Some(password) = passwords.get(login) {
            let id:i32=sqlx::query_scalar("INSERT INTO accounts(username,password,admin,disabled,can_import,device_limit,playback_limit) VALUES($1,$2,false,$3,$4,$5,$6) ON CONFLICT DO NOTHING RETURNING id")
              .bind(login).bind(password).bind(user["disabled"]==true).bind(user["canImport"]==true)
              .bind(user["deviceLimit"].as_i64().map(|v|v as i32)).bind(user["playbackLimit"].as_i64().map(|v|v as i32)).fetch_optional(&mut *tx).await?.ok_or(CHANGED)?;
            audit(&mut tx, actor, "created", id, None).await?;
            created.insert(login, id);
        }
    }
    let mut owners = vec![];
    let mut used = HashSet::new();
    for (i, row) in array(&preview["accounts"]).iter().enumerate() {
        let pin = pins.get(&i);
        let id: i32 = if row["exists"] != true {
            let original = created.get(text(&a.data["accounts"][i]["createdFor"]));
            let id=sqlx::query_scalar("INSERT INTO profiles(identity,name,pin,created_for) VALUES(coalesce($1::text::uuid,gen_random_uuid()),$2,$3,$4) RETURNING id")
                .bind(a.data["accounts"][i]["identity"].as_str()).bind(text(&row["name"])).bind(pin).bind(original).fetch_one(&mut *tx).await?;
            sqlx::query("INSERT INTO profile_connections(profile,connection) SELECT $1,id FROM connections WHERE all_profiles ON CONFLICT DO NOTHING").bind(id).execute(&mut *tx).await?;
            audit(&mut tx, actor, "profile_created", actor, Some(id)).await?;
            id
        } else {
            let id=sqlx::query_scalar("UPDATE profiles SET pin=coalesce($2,pin),revision=revision+1 WHERE lower(name)=$1 RETURNING id").bind(text(&row["target"])).bind(pin).fetch_one(&mut *tx).await?;
            if pin.is_some() {
                release(&mut tx, id, None).await?;
            }
            id
        };
        if !used.insert(id) {
            return Err(Error(409, "Ambiguous target profile"));
        }
        owners.push(id);
        let mut recipients = HashSet::new();
        let mapping = array(&v["family"][i]["map"]);
        if mapping.len() > array(&row["grants"]).len() {
            return Err(MAPPING);
        }
        for (j, grant) in array(&row["grants"]).iter().enumerate() {
            if let Some(uid) = created.get(text(&grant["login"])) {
                sqlx::query("INSERT INTO profile_access(account,profile,settings,sources) VALUES($1,$2,$3,$4)").bind(uid).bind(id).bind(grant["settings"]==true).bind(grant["sources"]==true).execute(&mut *tx).await?;
                audit(&mut tx, actor, "profile_access", *uid, Some(id)).await?;
                continue;
            }
            let Some(recipient) = mapping.get(j) else {
                continue;
            };
            let Some(uid) = recipient.as_i64().map(|n| n as i32) else {
                continue;
            };
            if !has(v, "settings")
                || grant.is_null()
                || !recipients.insert(uid)
                || !array(&preview["logins"]).iter().any(|u| u["id"] == uid)
            {
                return Err(MAPPING);
            }
            sqlx::query("INSERT INTO profile_access(account,profile,settings,sources) VALUES($1,$2,$3,$4) ON CONFLICT(account,profile) DO UPDATE SET settings=excluded.settings,sources=excluded.sources")
                .bind(uid).bind(id).bind(grant["settings"]==true).bind(grant["sources"]==true).execute(&mut *tx).await?;
            release(&mut tx, id, Some(uid)).await?;
            audit(&mut tx, actor, "profile_access", uid, Some(id)).await?;
        }
    }
    restore::restore(&mut tx, app, &mut a, v, owners).await?;
    audit(&mut tx, actor, "backup_restore", actor, None).await?;
    tx.commit().await?;
    Ok(recovery)
}
