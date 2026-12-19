import { ExternalLink } from "lucide-react";
import { useState } from "react";
import { api, message } from "../../packages/api/client.ts";

type LinkCode = { code: string; ticket: string };
type Server = { name: string; host: string; local: boolean; selection: string };

export function PlexSignIn() {
  const [link, setLink] = useState<LinkCode>();
  const [servers, show] = useState<Server[]>([]);
  const [notice, report] = useState("");
  const [busy, wait] = useState(false);
  const [selected, choose] = useState("");
  async function connect(restart: boolean) {
    report("");
    wait(true);
    try {
      if (!link || restart) {
        setLink(undefined);
        show([]);
        choose("");
        setLink(await api<LinkCode>("admin/connections/plex/link", "POST", {}));
      } else {
        const result = await api<{ pending: boolean; servers: Server[] }>(
          "admin/connections/plex/servers",
          "POST",
          { ticket: link.ticket },
        );
        show(result.servers);
        choose("");
        if (result.pending)
          report("Waiting for approval. Enter the code on Plex, then check again.");
        else if (!result.servers.length)
          report("No secure servers found. Check your Plex access or use a manual token.");
      }
    } catch (e) {
      report(message(e));
    } finally {
      wait(false);
    }
  }
  return (
    <div className="plex-link wide">
      {!link ? (
        <button type="button" className="primary" disabled={busy} onClick={() => connect(true)}>
          Sign in with Plex
        </button>
      ) : servers.length ? (
        <>
          <label>
            Plex server
            <select
              name="plexSelection"
              required
              value={selected}
              onChange={(e) => choose(e.target.value)}
            >
              <option value="">Choose a server address</option>
              {servers.map((server) => (
                <option key={server.selection} value={server.selection}>
                  {server.name} · {server.host}
                  {server.local ? " · Local" : ""}
                </option>
              ))}
            </select>
          </label>
          {servers.some((s) => s.local && s.selection === selected) && (
            <small>For a private IP, enable LAN access in Routing and network below.</small>
          )}
        </>
      ) : (
        <>
          <p>
            Enter <strong>{link.code}</strong> at{" "}
            <a href="https://plex.tv/link" target="_blank" rel="noreferrer">
              plex.tv/link <ExternalLink size={15} />
            </a>{" "}
            and approve Nuvora.
          </p>
          <div className="template-actions">
            <button
              type="button"
              className="primary"
              disabled={busy}
              onClick={() => connect(false)}
            >
              Check for servers
            </button>
            <button type="button" disabled={busy} onClick={() => connect(true)}>
              New code
            </button>
          </div>
        </>
      )}
      {(busy || notice) && <div role="status">{busy ? "Contacting Plex…" : notice}</div>}
    </div>
  );
}
