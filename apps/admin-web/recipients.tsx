import { Lock, Search } from "lucide-react";
import { useState } from "react";
import type { Account } from "../../core/media.ts";
import {
  describeChange,
  maxRecipients,
  type ThemeChange,
  themeNames,
} from "../../core/settings.ts";

export function Recipients({
  members,
  change,
  busy,
  apply,
  cancel,
}: {
  members: Account[];
  change: ThemeChange;
  busy: boolean;
  apply: (ids: number[]) => void;
  cancel: () => void;
}) {
  const [query, setQuery] = useState("");
  const [selected, setSelected] = useState(new Set<number>());
  const [review, setReview] = useState(false);
  const matches = members.filter((user) => user.username.includes(query.trim().toLowerCase()));
  const targets = members.filter((user) => selected.has(user.id));
  const all = matches.length > 0 && matches.every((user) => selected.has(user.id));
  const count = targets.length;
  const full = count >= maxRecipients;
  const canSelectAll =
    members.length <= maxRecipients ||
    count + matches.filter((user) => !selected.has(user.id)).length <= maxRecipients;

  function select(users: Account[], checked: boolean) {
    const next = new Set(selected);
    for (const user of users) {
      if (checked) next.add(user.id);
      else next.delete(user.id);
    }
    setSelected(next);
  }
  return (
    <>
      <p className="change-summary">
        <strong>{describeChange(change)}</strong>
        {change.mode === "preference"
          ? "Replaces the account preference. Device choices and locks still take priority."
          : change.theme
            ? "Replaces any current lock on every selected account. Personal and device choices stay saved."
            : "Releases current locks. Each device returns to its saved choice or inherited theme."}
      </p>
      {!members.length ? (
        <p>Create a regular account before applying settings.</p>
      ) : (
        <>
          {!review && (
            <>
              <label className="search">
                <Search />
                <input
                  type="search"
                  aria-label="Find members"
                  placeholder="Find members"
                  value={query}
                  onChange={(e) => setQuery(e.currentTarget.value)}
                />
              </label>
              <div className="bar">
                <small>{count} selected</small>
                <button
                  type="button"
                  disabled={!matches.length || !canSelectAll}
                  onClick={() => select(matches, !all)}
                >
                  {all ? "Deselect shown" : "Select shown"}
                </button>
              </div>
              {(!canSelectAll || full) && <p>Apply to up to {maxRecipients} members at a time.</p>}
            </>
          )}
          {review && (
            <p>
              {count === 1
                ? "Review the selected member before applying."
                : `Review all ${count} selected members before applying.`}
            </p>
          )}
          <div className="member-list">
            {!review && !matches.length && <p>No matching members.</p>}
            {(review ? targets : matches).map((user) => (
              <label key={user.id}>
                <input
                  type="checkbox"
                  aria-label={user.username}
                  checked={selected.has(user.id)}
                  disabled={review || (full && !selected.has(user.id))}
                  onChange={(e) => select([user], e.currentTarget.checked)}
                />
                <span>
                  <strong>{user.username}</strong>
                  <small>
                    {user.lockedTheme ? (
                      <>
                        <Lock /> Locked to {themeNames[user.lockedTheme]}
                      </>
                    ) : user.preferredTheme ? (
                      `Account · ${themeNames[user.preferredTheme]}`
                    ) : (
                      `Inherits · ${themeNames[user.theme]}`
                    )}
                  </small>
                </span>
              </label>
            ))}
          </div>
        </>
      )}
      <div className="template-actions">
        <button
          type="button"
          disabled={busy}
          onClick={() => (review ? setReview(false) : cancel())}
        >
          Back
        </button>
        <button
          type="button"
          className="primary"
          disabled={busy || !count}
          onClick={() => (review ? apply(targets.map((user) => user.id)) : setReview(true))}
        >
          {busy ? "Applying…" : review ? "Confirm changes" : "Review changes"}
        </button>
      </div>
    </>
  );
}
