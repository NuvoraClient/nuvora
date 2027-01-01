type Access = { account: number; settings: boolean; sources: boolean };
export type Profile = {
  id: number;
  revision: number;
  name: string;
  avatar: string;
  protected: boolean;
  access: Access[];
};
export const single = (form: FormData, key: string) => String(form.get(key) ?? "").trim();
export type Run = (job: () => Promise<void>) => void;

const settingNames: Record<string, string> = {
  clockFormat: "Time format",
  performance: "Performance profile",
  recordingQuality: "Recording and timeshift quality",
  recordingBuffer: "Timeshift buffer (MiB)",
  recordingQuota: "Recording quota (MiB)",
  audio: "Audio language",
  subtitles: "Subtitle language",
  style: "Subtitle style",
  size: "Subtitle size",
  audioDelay: "Audio delay (ms)",
  subtitleDelay: "Subtitle delay (ms)",
  buffer: "Live buffer",
  forward: "Fast forward (seconds)",
  rewind: "Rewind (seconds)",
  autoplay: "Autoplay delay (seconds)",
  language: "Metadata language and region",
  small: "Prefer lower resolution",
  metadataProvider: "Metadata provider",
  sourceOrder: "Source picker order",
  sourceMode: "Automatic source selection",
  sourceIncludeRemux: "Include Remux in automatic playback",
  sourceReleaseOrder: "Release type priority",
  subtitleTypeOrder: "Subtitle type priority",
  sourceQuality: "Preferred resolution",
  sourceMaxHeight: "Maximum resolution",
  sourceHdr: "Preferred dynamic range",
  sourceCodec: "Preferred video codec",
  sourceAudio: "Preferred source audio language",
  sourceMaxGB: "Maximum file size (GB, 0 for unlimited)",
  sourceWait: "Source wait time",
  skipIntro: "Skip intro",
  skipRecap: "Skip recap",
  skipCredits: "Skip credits",
  skipPreview: "Skip preview",
  ink: "Text color",
  canvas: "Background color",
  panel: "Panel color",
  uiScale: "Interface scale",
  theme: "Theme",
  shelves: "Custom Home rows",
  tabs: "Navigation order",
  rows: "Home row order",
  continueRow: "Continue Watching",
  side: "Sidebar position",
  wrap: "Wrap channel list",
  reverse: "Reverse channel switching",
};
export const settingName = (key: string) =>
  settingNames[key] ?? key.replace(/([A-Z])/g, " $1").replace(/^./, (c) => c.toUpperCase());

export function settingValue(key: string, value: unknown) {
  if (typeof value === "boolean") return value ? "On" : "Off";
  if (key === "sourceAudio" && value === "") return "Use playback language";
  if (key === "sourceWait")
    return value === 0 ? "First match" : `${value} ${value === 1 ? "second" : "seconds"}`;
  if (key === "sourceMaxGB") return value === 0 ? "Unlimited" : `${value} GB`;
  if (key === "sourceMaxHeight" || key === "sourceQuality") {
    if (value === 0) return key === "sourceMaxHeight" ? "Unlimited" : "Auto";
    return value === 2160 ? "4K (2160p)" : `${value}p`;
  }
  if (value === "") return "Automatic";
  if (key.startsWith("skip")) {
    if (value === "BUTTON") return "Show button";
    if (value === "AUTO") return "Skip automatically";
    if (value === "OFF") return "Disabled";
  }
  return String(value);
}
