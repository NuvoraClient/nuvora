import { type AccountPage, accountsPerPage, type User } from "../core/accounts.ts";
import { accountSearch } from "../packages/api/contracts.ts";
import type { Database } from "../packages/database/index.ts";
import { accountFields } from "./appearance.ts";

const filters = {
  all: "true",
  enabled: "NOT disabled",
  disabled: "disabled",
  restricted: "NOT can_import",
  locked: "locked_theme IS NOT NULL",
};
const sorts = {
  newest: "id DESC",
  oldest: "id",
  name: "username, id",
  reverse: "username DESC, id DESC",
};

export async function accountPage(db: Database, query: unknown): Promise<AccountPage> {
  const { q = "", status = "all", sort = "newest", page = 1 } = accountSearch.parse(query);
  // Only the selected page needs appearance resolution. Treat % and _ literally.
  const read = (offset: number) =>
    db.query<User & { total: number }>(
      `SELECT ${accountFields},total FROM (
       SELECT *, count(*) OVER()::integer AS total FROM accounts
       WHERE ${filters[status]} AND strpos(username,$1)>0
       ORDER BY ${sorts[sort]} LIMIT $2 OFFSET $3
     ) selected ORDER BY ${sorts[sort]}`,
      [q.trim().toLowerCase(), accountsPerPage, offset],
    );
  let rows = await read((page - 1) * accountsPerPage);
  const reset = page > 1 && !rows.length;
  if (reset) rows = await read(0);
  return {
    page: reset ? 1 : page,
    total: rows[0]?.total ?? 0,
    items: rows.map(({ total, ...user }) => user),
  };
}
