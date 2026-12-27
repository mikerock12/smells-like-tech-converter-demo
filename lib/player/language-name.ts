const bibliographic: Record<string, string> = { ger: "de", fre: "fr", chi: "zh", dut: "nl", gre: "el", cze: "cs", rum: "ro",
  slo: "sk", per: "fa", alb: "sq", arm: "hy", baq: "eu", bur: "my", geo: "ka", ice: "is", mac: "mk", may: "ms", tib: "bo", wel: "cy" };

/** "por" vira "Português" no idioma da página; vazio quando o arquivo não diz o idioma. */
export function languageName(code: string | null | undefined, page: string) {
  const base = code?.trim().toLowerCase().split(/[-_]/)[0] ?? "";
  if (!/^[a-z]{2,3}$/.test(base) || ["und", "mis", "zxx", "mul"].includes(base)) return "";
  try {
    const name = new Intl.DisplayNames([page], { type: "language", fallback: "code" }).of(bibliographic[base] ?? base) ?? base;
    return name.charAt(0).toLocaleUpperCase(page) + name.slice(1);
  } catch { return base; }
}
