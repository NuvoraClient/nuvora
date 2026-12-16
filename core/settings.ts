export const themes = ["dark", "light", "oled"] as const;
export type Theme = (typeof themes)[number];
export const themeNames: Record<Theme, string> = { dark: "Dark", light: "Light", oled: "OLED" };

export interface AppearanceGroup {
  id: number;
  name: string;
  theme: Theme;
}
