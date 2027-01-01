export class ApiError extends Error {
  status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

// Never resubmit a pending change to a different account after a tab switch.
let selected: number | undefined;
let account: number | undefined;
let renewal: Promise<boolean> | undefined;
const sessionChanges = ["login", "pairing/preview", "pairing/redeem", "logout"];

function installation() {
  const name = "nuvora.installation";
  try {
    const saved = localStorage.getItem(name);
    if (saved && /^[a-f0-9]{32}$/.test(saved)) return saved;
    const value = Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) =>
      byte.toString(16).padStart(2, "0"),
    ).join("");
    localStorage.setItem(name, value);
    return value;
  } catch {
    // When storage is unavailable the server limits overrides to this session.
    return "";
  }
}

function exclusive<T>(task: () => Promise<T>): Promise<T> {
  return navigator.locks ? navigator.locks.request("nuvora-session", task) : task();
}

function canRenew(response: Response) {
  return response.status === 401 && response.headers.get("X-Nuvora-Renew") === "1";
}

function renew() {
  renewal ??= exclusive(async () => {
    // Another tab may already have installed fresh HttpOnly cookies.
    const current = await fetch("/api/me");
    if (current.ok) return true;
    const result = canRenew(current)
      ? await fetch("/api/refresh", {
          method: "POST",
          headers: { "X-Nuvora": "1" },
        })
      : current;
    if (result.status === 401) return false;
    if (!result.ok) throw new ApiError((await result.json()).error, result.status);
    return true;
  }).finally(() => {
    renewal = undefined;
  });
  return renewal;
}

export async function api<T>(
  path: string,
  method = "GET",
  data?: object,
  signal?: AbortSignal,
): Promise<T> {
  const upload = data instanceof File;
  const changesSession = sessionChanges.includes(path);
  const expected = account;
  const profile = selected;
  const send = () =>
    fetch(`/api/${path}`, {
      method,
      signal,
      keepalive:
        path.endsWith("/refresh-job") ||
        path.endsWith("/progress") ||
        (method === "DELETE" && path.startsWith("playback/")),
      headers: {
        "X-Nuvora": "1",
        "X-Nuvora-Schedules": "3",
        ...(path === "login" || path === "pairing/redeem"
          ? { "X-Nuvora-Installation": installation() }
          : {}),
        ...(profile && !changesSession ? { "X-Nuvora-Profile": String(profile) } : {}),
        ...(expected && !changesSession ? { "X-Nuvora-Account": String(expected) } : {}),
        ...(data ? { "Content-Type": upload ? "text/plain" : "application/json" } : {}),
      },
      body: upload ? data : JSON.stringify(data),
    });
  let response = await (changesSession ? exclusive(send) : send());
  if (!changesSession && canRenew(response) && (await renew())) {
    signal?.throwIfAborted();
    response = await send();
  }
  if (response.status === 204) {
    if (path === "logout") account = undefined;
    return undefined as T;
  }
  const result = await response.json();
  if (!response.ok) {
    if (response.status === 401 && !changesSession && expected === account) {
      account = undefined;
      window.dispatchEvent(new Event("expired"));
    }
    throw new ApiError(result.error, response.status);
  }
  if (path === "login" || path === "pairing/redeem" || (path === "me" && !expected))
    account = result.id;
  if (["login", "pairing/redeem", "me"].includes(path) || path.endsWith("/unlock"))
    selected = result.profileId;
  if (path === "profiles/lock") selected = undefined;
  return result;
}
export function message(e: unknown) {
  return e instanceof ApiError
    ? e.message
    : "Nuvora Server is unavailable. Check your connection and retry.";
}
