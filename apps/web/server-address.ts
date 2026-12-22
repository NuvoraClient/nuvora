// A loopback Dashboard URL on the server cannot be reused on a TV or phone.
export function isLocalDashboard() {
  return ["127.0.0.1", "localhost", "[::1]"].includes(location.hostname);
}
