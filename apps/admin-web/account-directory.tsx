import { ChevronLeft, ChevronRight } from "lucide-react";
import { type ReactNode, useEffect, useState } from "react";
import { type AccountPage, accountsPerPage, type User } from "../../core/accounts.ts";
import { api, message } from "../../packages/api/client.ts";
import { Directory, DirectorySearch } from "./directory.tsx";
import type { Profile } from "./family-fields.ts";

const initial = { q: "", status: "all", sort: "newest", page: 1 };
export function AccountDirectory({
  version,
  busy,
  children,
}: {
  version: number;
  busy: boolean;
  children: (member: User, profiles: Profile[] | undefined, profileError: string) => ReactNode;
}) {
  const [grants, setGrants] = useState<{ version: number; profiles?: Profile[]; error?: string }>();
  useEffect(() => {
    const controller = new AbortController();
    api<Profile[]>("admin/profiles", "GET", undefined, controller.signal)
      .then((profiles) => {
        if (!controller.signal.aborted) setGrants({ version, profiles });
      })
      .catch((e) => {
        if (!controller.signal.aborted) setGrants({ version, error: message(e) });
      });
    return () => controller.abort();
  }, [version]);
  const profileError = grants?.version === version ? (grants.error ?? "") : "";
  const [query, setQuery] = useState(initial);
  const [result, setResult] = useState<AccountPage & { version: number }>();
  const [error, setError] = useState("");
  const loading = !error && result?.version !== version;
  const { q, status, sort } = query;
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setError("");
    const { q, status, sort, page } = query;
    const params = new URLSearchParams({ q, status, sort, page: String(page) });
    const timer = setTimeout(
      async () => {
        try {
          const data = await api<AccountPage>(`users/page?${params}`, "GET", undefined, signal);
          if (!signal.aborted) setResult({ ...data, version });
        } catch (e) {
          if (!signal.aborted) setError(message(e));
        }
      },
      q ? 180 : 0,
    );
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [query, version]);

  function change(patch: Partial<typeof initial>) {
    setQuery({ ...query, page: 1, ...patch });
    setResult(undefined);
  }
  const pages = Math.ceil((result?.total ?? 0) / accountsPerPage);
  return (
    <>
      <div className="account-filters">
        <DirectorySearch name="Search accounts" query={q} change={(q) => change({ q })} />
        <select
          aria-label="Filter accounts"
          value={status}
          onChange={(e) => change({ status: e.target.value })}
        >
          <option value="all">All accounts</option>
          <option value="enabled">Enabled</option>
          <option value="disabled">Disabled</option>
          <option value="restricted">Imports blocked</option>
          <option value="locked">Theme locked</option>
        </select>
        <select
          aria-label="Sort accounts"
          value={sort}
          onChange={(e) => change({ sort: e.target.value })}
        >
          <option value="newest">Newest first</option>
          <option value="oldest">Oldest first</option>
          <option value="name">Name A–Z</option>
          <option value="reverse">Name Z–A</option>
        </select>
      </div>
      {profileError && <p role="alert">Could not load profile access. {profileError}</p>}
      {loading && !result && <p role="status">Loading accounts…</p>}
      {error && (
        <p role="alert">
          {error}{" "}
          <button type="button" onClick={() => change(query)}>
            Retry
          </button>
        </p>
      )}
      {result && !error && (
        <>
          <div className="bar account-count">
            <small role="status">
              {result.total
                ? `${result.total} ${result.total === 1 ? "account" : "accounts"}`
                : "No matching accounts."}
            </small>
            {(q || status !== "all") && (
              <button type="button" onClick={() => change(initial)}>
                Clear filters
              </button>
            )}
            {pages > 1 && (
              <div className="row-controls">
                <button
                  type="button"
                  aria-label="Previous accounts"
                  disabled={busy || loading || result.page <= 1}
                  onClick={() => change({ page: result.page - 1 })}
                >
                  <ChevronLeft />
                </button>
                <small>
                  Page {result.page} of {pages}
                </small>
                <button
                  type="button"
                  aria-label="Next accounts"
                  disabled={busy || loading || result.page >= pages}
                  onClick={() => change({ page: result.page + 1 })}
                >
                  <ChevronRight />
                </button>
              </div>
            )}
          </div>
          {result.items.length > 0 && (
            <div aria-busy={loading}>
              <Directory name="User" access="Profile access" status="Status">
                {result.items.map((user) => children(user, grants?.profiles, profileError))}
              </Directory>
            </div>
          )}
        </>
      )}
    </>
  );
}
