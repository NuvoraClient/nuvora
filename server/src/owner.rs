use crate::security::{hash, matches};
use anyhow::{Result, bail, ensure};
use nuvora_core::{valid_password, valid_username};
use std::io::{self, IsTerminal, Read};

fn read(transfer: bool) -> Result<Vec<String>> {
    let mut lines = Vec::new();
    if io::stdin().is_terminal() {
        if transfer {
            lines.push(rpassword::prompt_password("Current owner password: ")?);
        }
        lines.push(rpassword::prompt_password("New owner password: ")?);
        lines.push(rpassword::prompt_password("Repeat password: ")?);
    } else {
        let mut text = String::new();
        io::stdin().take(4097).read_to_string(&mut text)?;
        ensure!(text.len() <= 4096, "Password input is too long.");
        lines.extend(text.lines().map(str::to_owned));
    }
    ensure!(
        lines.len() == if transfer { 3 } else { 2 },
        "Incorrect number of password entries."
    );
    Ok(lines)
}
pub async fn run(url: &str, args: &[String]) -> Result<()> {
    let (current, target) = match args {
        [cmd, user] if cmd == "recover-owner" => (user, None),
        [cmd, user, next] if cmd == "transfer-owner" => (user, Some(next.to_lowercase())),
        _ => bail!(
            "Usage: nuvora-server recover-owner OWNER | transfer-owner OWNER MEMBER | healthcheck"
        ),
    };
    let current = current.to_lowercase();
    ensure!(
        valid_username(&current)
            && target
                .as_ref()
                .is_none_or(|v| valid_username(v) && v != &current),
        "Invalid username"
    );
    if io::stdin().is_terminal()
        && let Some(next) = &target
    {
        eprintln!("Transfer ownership from {current} to {next}. Both accounts will be signed out.");
    }
    let mut fields = read(target.is_some())?;
    let repeat = fields.pop().unwrap();
    let password = fields.pop().unwrap();
    ensure!(
        password == repeat && valid_password(&password),
        "Enter matching passwords of 12–256 characters."
    );
    let db = nuvora_database::connect(url, nuvora_database::Mode::Existing)
        .await
        .map_err(|_| anyhow::anyhow!("Existing database with current schema required"))?;
    if let Some(next) = target {
        transfer(&db, &current, &next, &fields[0], &password).await?;
        println!("Ownership transferred. Both accounts signed out.");
    } else {
        recover(&db, &current, &password).await?;
        println!("Owner password reset. All owner devices signed out.");
    }
    Ok(())
}

// A failed database command must never print its parameters to the console.
fn database_error(_: sqlx::Error) -> anyhow::Error {
    anyhow::anyhow!("Operation failed. Verify the database and application version.")
}

async fn recover(db: &sqlx::PgPool, current: &str, password: &str) -> Result<()> {
    let secret = hash(password)
        .await
        .map_err(|_| anyhow::anyhow!("Password unavailable"))?;
    let mut tx = db.begin().await.map_err(database_error)?;
    let id = sqlx::query_scalar::<_, i32>(
        "UPDATE accounts SET password=$1 WHERE admin AND username=$2 AND NOT disabled RETURNING id",
    )
    .bind(secret)
    .bind(current)
    .fetch_optional(&mut *tx)
    .await
    .map_err(database_error)?
    .ok_or_else(|| anyhow::anyhow!("No matching active owner. No accounts changed."))?;
    sqlx::query("DELETE FROM sessions WHERE account=$1")
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(database_error)?;
    sqlx::query("INSERT INTO audit(actor,action,subject) VALUES(NULL,'owner_recovery',$1)")
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(database_error)?;
    tx.commit().await.map_err(database_error)
}

async fn transfer(
    db: &sqlx::PgPool,
    current: &str,
    next: &str,
    confirmation: &str,
    password: &str,
) -> Result<()> {
    let (owner, old) = sqlx::query_as::<_, (i32, String)>(
        "SELECT id,password FROM accounts WHERE username=$1 AND admin AND NOT disabled",
    )
    .bind(current)
    .fetch_optional(db)
    .await
    .map_err(database_error)?
    .ok_or_else(|| anyhow::anyhow!("Current owner verification failed."))?;
    ensure!(
        matches(confirmation, &old).await.unwrap_or(false),
        "Current owner verification failed."
    );
    let (member, previous) = sqlx::query_as::<_, (i32, String)>(
        "SELECT id,password FROM accounts WHERE username=$1 AND NOT admin AND NOT disabled",
    )
    .bind(next)
    .fetch_optional(db)
    .await
    .map_err(database_error)?
    .ok_or_else(|| anyhow::anyhow!("Select an active regular user."))?;
    ensure!(
        password != confirmation && !matches(password, &previous).await.unwrap_or(true),
        "Choose a fresh password for the incoming owner."
    );
    let secret = hash(password)
        .await
        .map_err(|_| anyhow::anyhow!("Password unavailable"))?;
    let mut tx = db.begin().await.map_err(database_error)?;
    // Keep the partial unique index valid and recheck both roles and password hashes.
    let former = sqlx::query(
        "UPDATE accounts SET admin=false WHERE id=$1 AND admin AND NOT disabled AND password=$2",
    )
    .bind(owner)
    .bind(old)
    .execute(&mut *tx)
    .await
    .map_err(database_error)?;
    ensure!(
        former.rows_affected() == 1,
        "The owner changed. Start again."
    );
    let incoming = sqlx::query(
        "UPDATE accounts SET admin=true,password=$2,can_import=true,locked_theme=NULL,appearance_group=NULL,
         device_limit=NULL,playback_limit=NULL WHERE id=$1 AND NOT admin AND NOT disabled AND password=$3"
    ).bind(member).bind(secret).bind(previous).execute(&mut *tx).await.map_err(database_error)?;
    ensure!(
        incoming.rows_affected() == 1,
        "The selected user changed. Start again."
    );
    sqlx::query("DELETE FROM sessions WHERE account IN ($1,$2)")
        .bind(owner)
        .bind(member)
        .execute(&mut *tx)
        .await
        .map_err(database_error)?;
    sqlx::query("INSERT INTO audit(actor,action,subject) VALUES($1,'ownership_transfer',$2)")
        .bind(owner)
        .bind(member)
        .execute(&mut *tx)
        .await
        .map_err(database_error)?;
    tx.commit().await.map_err(database_error)
}
