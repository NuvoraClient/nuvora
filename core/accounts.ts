import type { Account } from "./media.ts";

export const accountFilters = ["all", "enabled", "disabled", "restricted", "locked"] as const;
export const accountSorts = ["newest", "oldest", "name", "reverse"] as const;
export const displayNamePattern = /^[\p{L}\p{N}][\p{L}\p{M}\p{N} ._'()-]*$/u;
export const accountsPerPage = 10;
export type User = Account & { disabled: boolean };
export interface AccountPage {
  items: User[];
  page: number;
  total: number;
}
