export class ApiError extends Error {
  status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}
export async function api<T>(
  path: string,
  method = "GET",
  data?: object,
  signal?: AbortSignal,
): Promise<T> {
  const upload = data instanceof File;
  const response = await fetch(`/api/${path}`, {
    method,
    signal,
    keepalive: path.endsWith("/progress"),
    headers: {
      "X-Nuvora": "1",
      ...(data ? { "Content-Type": upload ? "text/plain" : "application/json" } : {}),
    },
    body: upload ? data : JSON.stringify(data),
  });
  if (response.status === 204) return undefined as T;
  const result = await response.json();
  if (!response.ok) {
    if (response.status === 401 && path !== "login" && path !== "me")
      window.dispatchEvent(new Event("expired"));
    throw new ApiError(result.error, response.status);
  }
  return result;
}
export function message(e: unknown) {
  return e instanceof ApiError
    ? e.message
    : "Nuvora Server is unavailable. Check your connection and retry.";
}
