export const themes = ["dark", "light", "oled"] as const;
export type Theme = (typeof themes)[number];
export const themeNames: Record<Theme, string> = { dark: "Dark", light: "Light", oled: "OLED" };

export interface AppearanceGroup {
  id: number;
  name: string;
  theme: Theme;
}

export const templateModes = ["preference", "lock"] as const;
export type ThemeChange = { mode: (typeof templateModes)[number]; theme: Theme | null };
export type AppearanceTemplate = ThemeChange & { id: number; name: string; revision: number };

export function describeChange({ mode, theme }: ThemeChange) {
  if (mode === "lock") return theme ? `Lock to ${themeNames[theme]}` : "Release theme lock";
  return theme ? `Set account theme to ${themeNames[theme]}` : "Use group or server default";
}

export const maxRecipients = 100;
