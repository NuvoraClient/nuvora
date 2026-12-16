import { InputError, ownerCommand } from "./owner-console.ts";
import { hash, matches } from "./security.ts";

await ownerCommand("transfer", async (db, current, target, password, confirmation) => {
  const accounts = await db.query<{
    id: number;
    username: string;
    admin: boolean;
    password: string;
  }>("SELECT id,username,admin,password FROM accounts WHERE username IN ($1,$2) AND NOT disabled", [
    current,
    target,
  ]);
  const owner = accounts.find((row) => row.username === current && row.admin);
  const member = accounts.find((row) => row.username === target && !row.admin);
  if (!owner || !(await matches(confirmation, owner.password)))
    throw new InputError("Current owner verification failed.");
  if (!member) throw new InputError("Select an active regular user.");
  if (password === confirmation || (await matches(password, member.password)))
    throw new InputError("Choose a fresh password for the incoming owner.");

  const secret = await hash(password);
  await db.transaction(async (q) => {
    // Drop the old role first to respect the partial unique index. A failure in
    // either update rolls back the transaction, including all session changes.
    const former = await q(
      "UPDATE accounts SET admin=false WHERE id=$1 AND admin AND NOT disabled AND password=$2 RETURNING id",
      [owner.id, owner.password],
    );
    if (!former.length) throw new InputError("The owner changed. Start again.");
    const next = await q(
      `UPDATE accounts SET admin=true,password=$2,can_import=true,locked_theme=NULL,appearance_group=NULL,device_limit=NULL,playback_limit=NULL
       WHERE id=$1 AND NOT admin AND NOT disabled AND password=$3 RETURNING id`,
      [member.id, secret, member.password],
    );
    if (!next.length) throw new InputError("The selected user changed. Start again.");
    await q("DELETE FROM sessions WHERE account IN ($1,$2)", [owner.id, member.id]);
    await q("INSERT INTO audit(actor,action,subject) VALUES($1,'ownership_transfer',$2)", [
      owner.id,
      member.id,
    ]);
  });
  console.log("Ownership transferred. Both accounts signed out.");
});
