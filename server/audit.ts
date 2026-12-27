import { z } from "zod";
import { describeChange, themeNames, themes } from "../core/settings.ts";
import {
  accountUpdate,
  appearancePolicy,
  defaultAppearance,
  id,
  limit,
  membership,
  playbackLimit,
  themeChange,
} from "../packages/api/contracts.ts";

const actions = new Map([
  ["account_removed", "Deleted user"],
  ["profile_removed", "Deleted profile"],
  ["backup_removed", "Deleted backup"],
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
  z.strictObject({
    settingsTemplate: id.shape.id,
    revision: id.shape.id,
    action: z.enum([
      "save",
      "delete",
      "preference",
      "lock",
      "release",
      "reset",
      "default",
      "inherit",
    ]),
    group: id.shape.id.nullable().optional(),
  }),
  templateRecord.extend({ action: z.literal("deleted") }),
  templateRecord.extend({
    ...themeChange.shape,
    action: z.enum(["created", "updated", "applied"]),
  }),
  accountUpdate,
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
  z.strictObject({ action: z.literal("update_reminder"), device: id.shape.id }),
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
  resource?: string | null;
  action: string;
}

// Preserve the original action contract only for recognized, validated fields.
export function auditEntry({ resource, ...row }: AuditRow) {
  const title = actions.get(row.action);
  const target = row.username;
  if (title)
    return {
      ...row,
      description: title,
      target: resource
        ? row.action === "profile_access"
          ? target + " · " + resource
          : resource
        : target,
    };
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
  if ("action" in event && event.action === "update_reminder")
    return { ...entry, description: `Sent an update reminder to device #${event.device}` };
  if ("source" in event)
    return {
      ...entry,
      description: `Copied from member #${event.source} · ${describeChange(event)}`,
    };
  if ("settingsTemplate" in event) {
    const labels = {
      save: "Saved settings template",
      delete: "Deleted settings template",
      preference: "Applied profile preferences",
      lock: "Enforced profile settings",
      release: "Released profile locks",
      reset: "Cleared profile preferences",
      default: "Set inherited defaults",
      inherit: "Cleared inherited defaults",
    };
    return {
      ...entry,
      target: `Settings template #${event.settingsTemplate} v${event.revision}`,
      description: labels[event.action],
    };
  }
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
  if ("disabled" in event)
    return {
      ...entry,
      description: `Account ${event.disabled ? "disabled" : "enabled"}${event.canImport === undefined ? "" : event.canImport ? " · Playlist imports allowed" : " · Playlist imports blocked"}`,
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
