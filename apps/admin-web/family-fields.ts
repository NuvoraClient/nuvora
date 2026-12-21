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
  language: "Interface language",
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
