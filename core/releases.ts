// One server deployment includes the browser bundle. Protocol numbers describe
// Connect compatibility, independently of the schema and sync versions.
export const serverVersion = "0.2.0-beta.6";
export const compatibility = {
  serverVersion,
  apiVersion: 4,
  clients: { android: { minimumBuild: 4, supportedProtocols: [4] } },
};

export type ClientVersion =
  | { platform: "web"; version: string }
  | {
      platform: "android";
      version: string;
      build: number;
      protocol: number;
      latest: { version: string; build: number } | null;
      checkedAt: number | null;
      result:
        | "unknown"
        | "checked"
        | "check-failed"
        | "download-failed"
        | "install-failed"
        | "cancelled"
        | "installed";
    };

export interface DeviceVersion {
  id: number;
  client: ClientVersion | null;
  reported: string | null;
  reminder: string | null;
}

export function supported(build: number, protocol: number) {
  const android = compatibility.clients.android;
  return build >= android.minimumBuild && android.supportedProtocols.includes(protocol);
}

export function canRemind({ client, reminder }: DeviceVersion) {
  return (
    !reminder &&
    client?.platform === "android" &&
    client.latest != null &&
    client.latest.build > client.build &&
    supported(client.build, client.protocol)
  );
}
