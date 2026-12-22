import { ContactRound, Info, Lock, LogOut, Users } from "lucide-react";
import { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import type { Account } from "../../core/media.ts";
import { ApiError, api, message } from "../../packages/api/client.ts";
import { Dashboard } from "../admin-web/dashboard.tsx";
import { Appearance } from "./appearance.tsx";
import { ConfirmPair, readPairingLink } from "./confirm-pair.tsx";
import { Credentials } from "./credentials.tsx";
import { Devices, PairLogin } from "./devices.tsx";
import { Profile } from "./profile.tsx";
import "../../packages/design-system/style.css";
import "../../packages/design-system/dashboard.css";

type Status = { setupRequired: boolean; codeRequired: boolean };
function WebNotice() {
  return (
    <div className="web-notice">
      <Info aria-hidden="true" />
      <span>
        <strong>The web version is still in development.</strong> Use the Android app for the full
        viewing experience.
      </span>
    </div>
  );
}
function Brand() {
  return (
    <div className="brand">
      <img width="38" height="38" src="/nuvora.svg" alt="" />
      Nuvora
    </div>
  );
}
type Viewer = { id: number; name: string; protected: boolean };
function ChooseViewer({ open }: { open: (account: Account) => void }) {
  const [profiles, show] = useState<Viewer[]>();

  const [selected, select] = useState<Viewer>();
  const [error, report] = useState("");
  function reload() {
    void api<Viewer[]>("profiles")
      .then(show)
      .catch((e) => report(message(e)));
  }
  useEffect(reload, []);
  async function unlock(viewer: Viewer, pin?: string) {
    try {
      open(await api<Account>("profiles/" + viewer.id + "/unlock", "POST", { pin }));
    } catch (e) {
      report(message(e));
    }
  }
  return (
    <main>
      <h1>Choose a profile</h1>
      {error && <p role="alert">{error}</p>}
      {profiles?.length === 0 && <p>Ask your administrator to assign you a profile.</p>}
      {(!profiles?.length || error) && (
        <button
          type="button"
          onClick={() => {
            report("");
            reload();
          }}
        >
          Retry
        </button>
      )}
      {profiles?.map((v) => (
        <button
          type="button"
          key={v.id}
          onClick={() => {
            report("");
            if (v.protected) select(v);
            else void unlock(v);
          }}
        >
          {v.protected && <Lock />}
          {v.name}
        </button>
      ))}
      {selected && (
        <form
          key={selected.id}
          onSubmit={(e) => {
            e.preventDefault();
            void unlock(selected, String(new FormData(e.currentTarget).get("pin")));
          }}
        >
          <label>
            PIN for {selected.name}
            <input
              type="password"
              autoComplete="off"
              inputMode="numeric"
              name="pin"
              required
              pattern="[0-9]{4,6}"
            />
          </label>
          <button type="submit">Unlock</button>
        </form>
      )}
    </main>
  );
}
function App() {
  const [pairing, setPairing] = useState<string>();
  const [user, setUser] = useState<Account>();
  const userId = user?.id;
  useEffect(() => {
    document.documentElement.dataset.theme = user?.theme ?? "dark";
  }, [user?.theme]);
  const [status, setStatus] = useState<Status>();
  useEffect(() => {
    function scan() {
      const code = readPairingLink();
      if (code && !userId && !status?.setupRequired) setPairing(code);
    }
    scan();
    window.addEventListener("hashchange", scan);
    return () => window.removeEventListener("hashchange", scan);
  }, [status, userId]);
  const [error, setError] = useState("");
  const [page, setPage] = useState<"Profile" | "Users" | "Connections">("Users");
  useEffect(() => {
    async function init() {
      try {
        const result = await api<Status>("status");
        if (!result.setupRequired)
          try {
            const restored = await api<Account>("me");
            if (restored.profileId) {
              const profiles = await api<Viewer[]>("profiles");
              if (profiles.length !== 1 || profiles[0]?.protected) {
                await api("profiles/lock", "POST");
                restored.profileId = null;
              }
            }
            setUser(restored);
            setPairing(undefined);
          } catch (e) {
            if (!(e instanceof ApiError && e.status === 401)) throw e;
          }
        if (result.setupRequired) setPairing(undefined);
        setStatus(result);
      } catch (e) {
        setError(message(e));
      }
    }
    void init();
    const expired = () => {
      setUser(undefined);
      setPage("Users");
    };
    window.addEventListener("expired", expired);
    return () => window.removeEventListener("expired", expired);
  }, []);
  useEffect(() => {
    if (!userId) return;
    async function refresh() {
      if (document.hidden) return;
      try {
        const current = await api<Account>("me");
        if (current.id !== userId) {
          location.reload();
          return;
        }
        setUser((previous) => (previous?.id === current.id ? current : previous));
      } catch (e) {
        if (e instanceof ApiError && e.status === 401) window.dispatchEvent(new Event("expired"));
      }
    }
    const timer = setInterval(refresh, 10000);
    window.addEventListener("focus", refresh);
    return () => {
      clearInterval(timer);
      window.removeEventListener("focus", refresh);
    };
  }, [userId]);
  if (error)
    return (
      <main>
        <p role="alert">{error}</p>
        <button type="button" onClick={() => location.reload()}>
          Retry
        </button>
      </main>
    );
  if (!status) return <main role="status">Connecting to Nuvora…</main>;
  if (!user) {
    const setup = status.setupRequired;
    return (
      <div className="access">
        <div className="orbit" aria-hidden="true">
          <div />
        </div>
        <main>
          <Brand />
          <div className="signin">
            {pairing ? (
              <ConfirmPair
                key={pairing}
                code={pairing}
                finish={(account) => {
                  setPairing(undefined);
                  setUser(account);
                }}
              />
            ) : (
              <>
                <h1>{setup ? "Set up Nuvora" : "Welcome back"}</h1>
                <p>
                  {setup
                    ? "Create the administrator account for this server."
                    : "Manage your account, pair a device or open the Dashboard."}
                </p>
                <Credentials
                  action={setup ? "Create administrator" : "Sign in"}
                  code={setup && status.codeRequired}
                  submit={async (fields) => {
                    const { username, password } = fields;
                    if (setup) {
                      await api("setup", "POST", fields);
                      setStatus({ ...status, setupRequired: false });
                    }
                    const account = await api<Account>("login", "POST", { username, password });
                    setUser(account);
                    if (setup && account.admin) setPage("Connections");
                  }}
                />
                {!setup && <PairLogin review={setPairing} />}
              </>
            )}
          </div>
          <footer>
            <WebNotice />
          </footer>
        </main>
      </div>
    );
  }
  return (
    <>
      <header>
        <Brand />
        <nav>
          {(!user.admin || page === "Profile") && user.profileId && (user.profileCount ?? 0) > 1 ? (
            <button
              type="button"
              onClick={async () => {
                try {
                  await api("profiles/lock", "POST");
                  setUser(await api<Account>("me"));
                } catch (e) {
                  setError(message(e));
                }
              }}
            >
              Switch profile
            </button>
          ) : null}
          {(!user.admin || page === "Profile") && user.profileId && user.canEdit ? (
            <Appearance user={user} saved={setUser} />
          ) : null}
          <Devices>
            {user.deviceLimit && (
              <p>
                <Lock /> Your administrator set a device limit of {user.deviceLimit}. Each sign-in
                counts once.
              </p>
            )}
            {user.playbackLimit && (
              <p>
                <Lock /> Your administrator set a playback limit of {user.playbackLimit}. Pause
                another player to free a slot.
              </p>
            )}
          </Devices>
          {user.admin && (
            <button type="button" onClick={() => setPage(page === "Profile" ? "Users" : "Profile")}>
              {page === "Profile" ? <Users /> : <ContactRound />}
              {page === "Profile" ? "Dashboard" : "My profile"}
            </button>
          )}
          <span>{user.username}</span>
          <button
            type="button"
            aria-label="Sign out"
            title="Sign out"
            onClick={async () => {
              try {
                await api("logout", "POST");
                setUser(undefined);
                setPage("Users");
              } catch (e) {
                setError(message(e));
              }
            }}
          >
            <LogOut />
          </button>
        </nav>
      </header>
      <WebNotice />
      {user.admin && page !== "Profile" ? (
        <Dashboard owner={user} saved={setUser} initialPage={page} />
      ) : user.profileId ? (
        <Profile key={user.profileId} user={user} />
      ) : (
        <ChooseViewer open={setUser} />
      )}
    </>
  );
}
const root = document.getElementById("root");
if (root) createRoot(root).render(<App />);
