import { LibraryBig, Lock, LogOut, Users } from "lucide-react";
import { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import type { Account } from "../../core/media.ts";
import { ApiError, api, message } from "../../packages/api/client.ts";
import { Dashboard } from "../admin-web/dashboard.tsx";
import { Appearance } from "./appearance.tsx";
import { ConfirmPair, readPairingLink } from "./confirm-pair.tsx";
import { Credentials } from "./credentials.tsx";
import { Devices, PairLogin } from "./devices.tsx";
import { Library } from "./library.tsx";
import "../../packages/design-system/style.css";

type Status = { setupRequired: boolean; codeRequired: boolean };
function Brand() {
  return (
    <div className="brand">
      <img width="38" height="38" src="/nuvora.svg" alt="" />
      Nuvora
    </div>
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
  const [dashboard, setDashboard] = useState(false);
  useEffect(() => {
    async function init() {
      try {
        const result = await api<Status>("status");
        if (!result.setupRequired)
          try {
            setUser(await api<Account>("me"));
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
      setDashboard(false);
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
                    : "Sign in to your media library."}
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
                    setUser(await api<Account>("login", "POST", { username, password }));
                  }}
                />
                {!setup && <PairLogin review={setPairing} />}
              </>
            )}
          </div>
          <footer>Your entertainment. Your universe.</footer>
        </main>
      </div>
    );
  }
  return (
    <>
      <header>
        <Brand />
        <nav>
          <Appearance user={user} saved={setUser} />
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
            <button type="button" onClick={() => setDashboard(!dashboard)}>
              {dashboard ? <LibraryBig /> : <Users />}
              {dashboard ? "Library" : "Dashboard"}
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
                setDashboard(false);
              } catch (e) {
                setError(message(e));
              }
            }}
          >
            <LogOut />
          </button>
        </nav>
      </header>
      {user.admin && dashboard ? (
        <Dashboard owner={user} saved={setUser} />
      ) : (
        <Library key={user.id} user={user} />
      )}
    </>
  );
}
const root = document.getElementById("root");
if (root) createRoot(root).render(<App />);
