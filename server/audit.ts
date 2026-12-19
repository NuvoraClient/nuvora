import { z } from "zod";
import { describeChange, themeNames, themes } from "../core/settings.ts";
import {
  appearancePolicy,
  defaultAppearance,
  id,
  limit,
  membership,
  playbackLimit,
  policy,
  themeChange,
} from "../packages/api/contracts.ts";

const actions = new Map([
  ["profile_created", "Created profile"],
  ["profile_changed", "Changed profile"],
  ["profile_access", "Changed profile access"],
  ["profile_settings", "Changed profile settings"],
  ["connection_reveal", "Revealed provider credential"],
  ["connection_removed", "Removed provider connection"],
  ["connection_changed", "Changed provider connection"],
  ["backup_restore", "Restored a backup"],
  ["backup_created", "Created a backup"],
  ["backup_schedule", "Changed automatic backups"],
  ["sync_policy", "Changed synchronized settings policy"],
  ["created", "Created account"],
  ["addon_policy", "Changed Nuvora Addons policy"],
  ["password_reset", "Reset password and signed out devices"],
  ["owner_recovery", "Recovered owner password"],
  ["ownership_transfer", "Transferred ownership"],
  ["appearance_reset", "Reset all theme choices"],
]);
const templateRecord = z.strictObject({ template: id.shape.id, revision: id.shape.id });
const details = z.union([
  themeChange.extend({
    action: z.literal("copied"),
    source: id.shape.id,
    mode: z.literal("preference"),
  }),
  templateRecord.extend({ action: z.literal("deleted") }),
  templateRecord.extend({
    ...themeChange.shape,
    action: z.enum(["created", "updated", "applied"]),
  }),
  policy,
  limit,
  playbackLimit,
  appearancePolicy,
  defaultAppearance,
  membership,
  z.strictObject({
    action: z.literal("playback_stopped"),
    device: id.shape.id,
    count: id.shape.id,
  }),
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
  if ("source" in event)
    return {
      ...entry,
      description: `Copied from member #${event.source} · ${describeChange(event)}`,
    };
  if ("template" in event) {
    const template = `Template #${event.template} v${event.revision}`;
    if (event.action === "deleted")
      return { ...entry, target: template, description: "Deleted template" };
    if (event.action === "applied")
      return { ...entry, description: `${template} · ${describeChange(event)}` };
    return {
      ...entry,
      target: template,
      description: `${event.action === "created" ? "Created" : "Updated"} template · ${describeChange(event)}`,
    };
  }
  if ("playbackLimit" in event)
    return {
      ...entry,
      description: event.playbackLimit
        ? `Set playback limit to ${event.playbackLimit}`
        : "Removed playback limit",
    };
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
      description: `Account ${event.disabled ? "disabled" : "enabled"} · Playlist imports ${event.canImport ? "allowed" : "blocked"}${event.canRecord === undefined ? "" : event.canRecord ? " · Recording allowed" : " · Recording blocked"}`,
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
  if (event.action === "playback_stopped")
    return {
      ...entry,
      description: `Stopped ${event.count} ${event.count === 1 ? "player" : "players"} on device #${event.device}`,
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
