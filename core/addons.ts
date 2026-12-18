export type AddonRule = { origin: string; mode: "required" | "allowed" | "blocked" };
export type AddonPolicy = { revision: number; personal: boolean; rules: AddonRule[] };

export function validOrigin(value: string) {
  const url = URL.parse(value);
  return (
    url?.protocol === "https:" &&
    url.origin === value &&
    url.port !== "0" &&
    !url.hostname.endsWith(".") &&
    value.length <= 512
  );
}

export function permitsAddon(policy: AddonPolicy, origin: string) {
  const rule = policy.rules.find((item) => item.origin === origin);
  return rule ? rule.mode !== "blocked" : policy.personal;
}
