import type { MediaKind } from "./media.ts";

export interface ServerOverview {
  sampledAt: string;
  uptimeSeconds: number;
  cpuPercent: number;
  memoryBytes: number;
  databaseBytes: number;
  storage: { totalBytes: number; availableBytes: number } | null;
  accounts: { total: number; disabled: number; signedIn: number; devices: number };
  library: Record<MediaKind, number>;
}
