import type { Theme } from "./settings.ts";
export type MediaKind = "live" | "vod" | "radio" | "episode";
export interface Source {
  title: string;
  kind: MediaKind;
  group: string;
  categoryId?: string;
  groupOrder?: number;
  showRef?: string;
  providerId: string;
  duration?: number | null;
  logo?: string;
  series?: string;
  season?: number;
  episode?: number;
  connections?: number;
  recordable?: boolean;
  archiveDays?: number;
  archiveZone?: string;
  formats?: { dash: boolean; mpd?: string; ts?: string; m3u8?: string };
  url: string;
}
export interface Entry
  extends Omit<Source, "formats" | "url" | "logo" | "archiveDays" | "archiveZone"> {
  id: number;
  seconds: number;
  revision: number;
  favorite: boolean;
  watched?: boolean;
}
export interface Account {
  userId?: number;
  profileId?: number | null;
  profileName?: string;
  canEdit?: boolean;
  profileCount?: number;
  id: number;
  username: string;
  admin: boolean;
  canImport: boolean;
  canRecord: boolean;
  theme: Theme;
  defaultTheme: Theme;
  groupId: number | null;
  groupTheme: Theme | null;
  deviceLimit: number | null;
  playbackLimit: number | null;
  deviceTheme?: Theme | null;
  preferredTheme: Theme | null;
  lockedTheme: Theme | null;
}
