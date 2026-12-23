import { z } from "zod";
import { accountFilters, accountSorts, displayNamePattern } from "../../core/accounts.ts";
import { maxRecipients, templateModes, themes } from "../../core/settings.ts";

export const credentials = z.strictObject({
  username: z.string().regex(/^[a-zA-Z0-9_.-]{3,48}$/),
  password: z.string().min(12).max(256),
});
const initialRights = z.strictObject({
  settings: z.boolean().optional(),
  sources: z.boolean().optional(),
});
export const createUser = credentials.extend({
  newProfile: initialRights
    .extend({
      name: z.string().trim().min(1).max(48).optional(),
      pin: z
        .string()
        .regex(/^[0-9]{4,6}$/)
        .optional(),
    })
    .optional(),
  grants: z
    .array(initialRights.extend({ profile: z.int().positive(), revision: z.int().positive() }))
    .max(100)
    .optional(),
});
export const passwordReset = z.strictObject({
  adminPassword: credentials.shape.password,
  newPassword: credentials.shape.password,
});
export const setup = credentials.extend({ code: z.string().max(256).optional() });
export const policy = z.strictObject({
  canImport: z.boolean(),
  disabled: z.boolean(),
});
export const accountUpdate = policy.partial({ canImport: true });
export const favorite = z.strictObject({ favorite: z.boolean() });
export const position = z.strictObject({
  watched: z.boolean().optional(),
  seconds: z.number().min(0).max(31536000),
  revision: z.int().nonnegative().max(2147483646),
});
export const id = z.strictObject({ id: z.int().positive().max(2147483647) });
export const episodeStart = z.strictObject({
  playlist: id.shape.id.optional(),
  title: z.string().min(1).max(512),
  from: z
    .strictObject({
      id: id.shape.id,
      playlist: id.shape.id,
      direction: z.enum(["previous", "next"]),
    })
    .optional(),
});
export const audit = z.strictObject({ before: id.shape.id.optional() });
export const limit = z.strictObject({ deviceLimit: id.shape.id.nullable() });
export const mediaServer = z.strictObject({ origin: z.string().max(512) });
export const playbackLimit = z.strictObject({ playbackLimit: id.shape.id.nullable() });
export const signOutOthers = z.strictObject({ review: z.string().regex(/^[a-f0-9]{64}$/) });
export const playbackActivity = z.strictObject({
  activePlaybacks: id.shape.id,
  lastPlaybackId: id.shape.id,
});
export const memberDevice = id.extend({ device: id.shape.id });
export const episodeCursor = z.strictObject({
  playlist: id.shape.id,
  after: z.int().nonnegative().max(999999999),
});
export const catalogCursor = z.strictObject({
  kind: z.enum(["vod", "episode"]).optional(),
  playlist: id.shape.id.optional(),
  after: z.int().nonnegative().max(2147483647),
  word: z.string().max(120).optional(),
  providers: z
    .string()
    .max(160)
    .regex(/^[a-z0-9:,]+$/)
    .optional(),
});
export const filters = z.strictObject({
  playlist: id.shape.id.optional(),
  kind: z
    .enum(["live", "vod", "radio", "episode", "favorites", "continue", "liveHistory"])
    .optional(),
  q: z.string().max(120).optional(),
  after: z.int().nonnegative().max(2147483647).optional(),
});
const guideScope = z.strictObject({
  playlist: id.shape.id.optional(),
  favorites: z.boolean().optional(),
  customGroup: id.shape.id.optional(),
  group: z
    .string()
    .max(256)
    // biome-ignore lint/suspicious/noControlCharactersInRegex: PostgreSQL text cannot store NUL.
    .regex(/^[^\u0000]*$/)
    .optional(),
});
const channelNumber = z.int().min(1).max(999999);
export const guideNumber = guideScope.extend({ number: channelNumber });
export const guideGroups = guideScope.omit({ group: true, customGroup: true }).extend({
  afterGroup: guideScope.shape.group,
  q: z.string().max(120).optional(),
});
export const guideChannels = guideScope.extend({
  q: z.string().trim().min(1).max(120),
  after: filters.shape.after,
});
export const guideSearch = guideScope.extend({
  q: z.string().min(1).max(120),
  afterStart: z.int().min(0).max(253402300799).optional(),
  afterChannel: id.shape.id.optional(),
});
export const guideWindow = guideScope.extend({
  nowNext: z.boolean().optional(),
  totals: z.boolean().optional(),
  ordered: z.boolean().optional(),
  anchor: id.shape.id.optional(),
  after: filters.shape.after,
  start: z
    .int()
    .min(0)
    .max(253402300799 - 10800),
});
export const guideChannel = guideScope.extend({
  media: id.shape.id,
  start: guideWindow.shape.start,
});
export const schema = (type: z.ZodType) => {
  const { $schema, ...rest } = z.toJSONSchema(type, { target: "draft-7" });
  return rest;
};
export const pairing = z.strictObject({ code: z.string().regex(/^[A-Fa-f0-9]{12}$/) });
export const redemption = pairing.extend({ username: credentials.shape.username.optional() });
export const appearance = z.strictObject({ theme: z.enum(themes).nullable() });
export const defaultAppearance = z.strictObject({ defaultTheme: z.enum(themes) });
export const appearancePolicy = z.strictObject({ lockedTheme: z.enum(themes).nullable() });
export const group = z.strictObject({
  name: z.string().min(1).max(48).regex(displayNamePattern),
  theme: z.enum(themes),
});
export const deviceName = z.strictObject({ name: group.shape.name.nullable() });
export const channelScope = z.strictObject({ playlist: id.shape.id.optional() });
// Apply the maximum manual guide offset to either end of the XMLTV time range.
export const guideArtwork = channelScope.extend({
  media: id.shape.id,
  library: z.literal("1").optional(),
  start: z
    .int()
    .min(-86400)
    .max(253402300799 + 86400),
});
export const replay = channelScope.extend({
  start: guideArtwork.shape.start,
  stop: guideArtwork.shape.start,
  title: z.string().min(1).max(256),
});
// A 96 × 64 ARGB thumbnail has exactly 24,576 bytes with no Base64 padding.
export const logoEdit = channelScope.extend({
  revision: position.shape.revision,
  pixels: z
    .string()
    .length(32768)
    .regex(/^[A-Za-z0-9+/]+$/)
    .nullable(),
});
export const logoPage = channelScope.extend({ ids: z.array(id.shape.id).min(1).max(50) });
const channelSlot = id.extend({ position: id.shape.id });
export const channelMove = channelScope.extend({ source: channelSlot, target: channelSlot });
export const hiddenPage = z.strictObject({ before: id.shape.id.optional() });
export const hideChannel = channelScope.extend({
  media: id.shape.id,
  group: guideScope.shape.group,
});
export const channelEdit = channelScope.extend({
  revision: position.shape.revision,
  name: z
    .string()
    .min(1)
    .max(80)
    // biome-ignore lint/suspicious/noControlCharactersInRegex: Keep user-entered names on one line.
    .regex(/^[^\u0000-\u001f\u007f-\u009f\u2028\u2029]+$/)
    .nullable(),
  number: channelNumber.nullable(),
});
export const channelGroups = z.strictObject({ media: id.shape.id.optional() });
// Trim first, then apply group.shape.name to the resulting label.
export const createChannelGroup = channelGroups.extend({ name: z.string() });
export const channelGroupRevision = z.strictObject({ revision: id.shape.id });
export const renameChannelGroup = channelGroupRevision.extend({ name: z.string() });
export const channelGroupMember = id.extend({ media: id.shape.id });
export const setChannelGroupMember = channelGroupRevision.extend({ member: z.boolean() });
export const section = z.enum(["live", "vod", "episode", "radio"]);
export const playlistParts = z.int().min(1).max(15);
export const sectionQuery = z.strictObject({
  provider: z
    .string()
    .regex(/^tmdb:[1-9][0-9]{0,8}$/)
    .optional(),
  kind: section,
  offset: z.int().min(0).optional(),
  q: z.string().max(256).optional(),
});
export const sectionChange = z.strictObject({
  kind: section,
  revision: id.shape.id,
  code: z.string().min(2).max(258).optional(),
  enabled: z.boolean(),
});
const upload = z.string().regex(/^[a-f0-9]{64}$/);
export const createPlaylist = z.strictObject({
  name: group.shape.name,
  upload,
  parts: playlistParts.optional(),
});
const playlistIds = z.array(id.shape.id).min(1).max(10_000);
export const playlistOrder = z.strictObject({ expected: playlistIds, order: playlistIds });
export const playlistRevision = z.strictObject({ revision: id.shape.id });
export const guideImport = playlistRevision.extend({ keepUnmatched: z.boolean().optional() });
export const guideTarget = id.extend({ media: id.shape.id });
export const guideIds = z.strictObject({
  after: guideScope.shape.group,
  q: guideScope.shape.group,
});
export const guideEdit = playlistRevision.extend({
  channel: z.string().min(1).max(256).nullable(),
  minutes: z.int().min(-1440).max(1440),
});
export const changePlaylist = z.union([
  playlistRevision.extend({ name: group.shape.name, enabled: z.boolean() }),
  playlistRevision.extend({
    upload,
    parts: playlistParts.optional(),
    append: z.boolean().optional(),
  }),
]);
export const membership = z.strictObject({ groupId: id.shape.id.nullable() });

export const themeChange = appearance.extend({ mode: z.enum(templateModes) });
export const template = themeChange.extend({ name: group.shape.name });
export const templateVersion = z.strictObject({ revision: id.shape.id });
export const editTemplate = template.extend(templateVersion.shape);
export const recipients = z.strictObject({
  members: z.array(id.shape.id).min(1).max(maxRecipients),
});
export const applyTemplate = recipients.extend(templateVersion.shape);
export const copyAppearance = recipients.extend({ preferredTheme: appearance.shape.theme });
export const accountSearch = z.strictObject({
  q: z.string().max(48).optional(),
  sort: z.enum(accountSorts).optional(),
  status: z.enum(accountFilters).optional(),
  page: id.shape.id.optional(),
});

export const addonPlayback = mediaServer.extend({
  revision: id.shape.id.optional(),
  addons: z.array(mediaServer.shape.origin).min(1).max(4),
});
