import { z } from "zod";
import { themeNames, themes } from "../core/settings.ts";
import {
  appearancePolicy,
  defaultAppearance,
  id,
  limit,
  membership,
  policy,
} from "../packages/api/contracts.ts";

const actions = new Map([
  ["created", "Created account"],
  ["password_reset", "Reset password and signed out devices"],
  ["owner_recovery", "Recovered owner password"],
  ["ownership_transfer", "Transferred ownership"],
  ["appearance_reset", "Reset all theme choices"],
]);
const details = z.union([
  policy,
  limit,
  appearancePolicy,
  defaultAppearance,
  membership,
  z.strictObject({ action: z.literal("device_revoked"), device: id.shape.id }),
  z.strictObject({
    action: z.enum(["created", "updated"]),
    group: id.shape.id,
    theme: z.enum(themes),
  }),
  z.strictObject({ action: z.literal("deleted"), group: id.shape.id }),
]);

export interface AuditRow {
  id: number;
  created: Date;
  actor: string | null;
  username: string;
  action: string;
}

// Preserve the original action contract only for recognized, validated fields.
export function auditEntry(row: AuditRow) {
  const title = actions.get(row.action);
  const target = row.username;
  if (title) return { ...row, description: title, target };
  const unknown = { ...row, action: "unknown", description: "Unrecognized change", target };
  let value: unknown;
  try {
    value = JSON.parse(row.action);
  } catch {
    return unknown;
  }
  const parsed = details.safeParse(value);
  if (!parsed.success) return unknown;
  const event = parsed.data;
  const entry = { ...row, action: JSON.stringify(event), target };
  if ("deviceLimit" in event)
    return {
      ...entry,
      description: event.deviceLimit
        ? `Set device limit to ${event.deviceLimit}`
        : "Removed device limit",
    };
  if ("canImport" in event)
    return {
      ...entry,
      description: `Account ${event.disabled ? "disabled" : "enabled"} · Playlist imports ${event.canImport ? "allowed" : "blocked"}`,
    };
  if ("lockedTheme" in event)
    return {
      ...entry,
      description: event.lockedTheme
        ? `Locked theme to ${themeNames[event.lockedTheme]}`
        : "Released theme lock",
    };
  if ("defaultTheme" in event)
    return {
      ...entry,
      target: "Server",
      description: `Set default theme to ${themeNames[event.defaultTheme]}`,
    };
  if ("groupId" in event)
    return {
      ...entry,
      description: event.groupId
        ? `Assigned appearance group #${event.groupId}`
        : "Removed group membership",
    };
  if (event.action === "device_revoked")
    return { ...entry, description: `Revoked device #${event.device}` };
  return {
    ...entry,
    target: `Appearance group #${event.group}`,
    description:
      event.action === "deleted"
        ? "Deleted group"
        : `${event.action === "created" ? "Created" : "Updated"} group · ${themeNames[event.theme]}`,
  };
}
