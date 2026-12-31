import type { MediaKind } from "./media.ts";

export interface ServerOverview {
  sampledAt: string;
  uptimeSeconds: number;
  cpuPercent: number;
  memoryBytes: number;
  databaseBytes: number;
  activePlaybacks: number;
  storage: { totalBytes: number; availableBytes: number } | null;
  accounts: { total: number; disabled: number; signedIn: number; devices: number };
  libraryUpgrade?: {
    total: number;
    completed: number;
    running: number;
    pending: number;
    retrying: number;
    failed: number;
    nextRetry: string | null;
    checkpointEntries: number;
    cleanupEntries?: number;
  };
  libraryImports?: {
    downloadBytes?: number;
    savedBytes?: number;
    indexMs?: number;
    lastUsableMs?: number;
    backgroundIndexMs?: number;
    pendingIndexes?: number;
    indexFailures?: number;
    sharedReads?: number;
    deltaSavedBytes?: number;
    rebuildMs?: number;
    cleanedEntries?: number;
    publicationMs: number;
    providerMs: number;
    skippedBlocks: number;
    alternateEntries?: number;
    unchangedGuides: number;
    fallbacks: Record<string, number>;
  };
  library: Record<MediaKind, number>;
}
