export function validOrigin(value: string) {
  const url = URL.parse(value);
  return (
    url?.protocol === "https:" &&
    url.origin === value &&
    url.port !== "0" &&
    !url.hostname.endsWith(".") &&
    value.length <= 512
  );
}
