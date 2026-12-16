import { InputError, ownerCommand } from "./owner-console.ts";
import { hash } from "./security.ts";

await ownerCommand("recover", async (db, name, _target, password) => {
  const secret = await hash(password);
  await db.transaction(async (q) => {
    const [owner] = await q<{ id: number }>(
      "UPDATE accounts SET password=$1 WHERE admin AND username=$2 AND NOT disabled RETURNING id",
      [secret, name],
    );
    if (!owner) throw new InputError("No matching active owner. No accounts changed.");
    await q("DELETE FROM sessions WHERE account=$1", [owner.id]);
    await q("INSERT INTO audit(actor,action,subject) VALUES(NULL,'owner_recovery',$1)", [owner.id]);
  });
  console.log("Owner password reset. All owner devices signed out.");
});
