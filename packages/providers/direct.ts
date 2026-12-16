/** A playable address is client-only. This check is not authorization for server fetches. */
export function directAddress(value: string) {
  if (value.length > 8192 || /[\p{Cc}]/u.test(value)) return;
  const url = URL.parse(value);
  if (
    !url ||
    !/^https?:$/.test(url.protocol) ||
    url.username ||
    url.password ||
    url.href.length > 8192
  )
    return;
  return url;
}
