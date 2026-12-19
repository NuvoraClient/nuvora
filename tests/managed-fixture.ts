import type { ProviderJson } from "../packages/providers/transport.ts";

export const fakePlex: ProviderJson = async (provider, path, options) => {
  if (
    provider.endpoint.url !== "https://plex.tv" ||
    !options?.headers?.["X-Plex-Client-Identifier"]
  )
    throw Error("Unexpected Plex request");
  if (path === "/api/v2/pins?strong=false" && options.body === "")
    return { id: 42, code: "C7VF", expiresIn: 60 };
  if (path === "/api/v2/pins/42") return { authToken: "fixture-account-token" };
  if (
    path.startsWith("/api/v2/resources?") &&
    options.headers["X-Plex-Token"] === "fixture-account-token"
  )
    return [
      {
        name: "Shared",
        provides: "server",
        accessToken: "fixture-server-token",
        connections: [
          { uri: "https://films.example:32400" },
          { uri: "http://plain.example" },
          { uri: "https://relay.example", relay: true },
          { uri: "https://lan.example", local: true },
        ],
      },
      {
        name: "Client",
        provides: "player",
        accessToken: "other",
        connections: [{ uri: "https://client.example" }],
      },
    ];
  throw Error("Unexpected Plex request");
};
