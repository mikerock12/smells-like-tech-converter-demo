/**
 * Temas e personalização do SLT Player (§15).
 *
 * Isolado do tema global do Converter: todas as propriedades são aplicadas
 * apenas no contêiner do Player por variáveis CSS validadas. Nenhuma string
 * arbitrária de CSS ou script é aceita.
 */

export type ThemePresetId =
  | "slt-classic"
  | "obsidian"
  | "cinema"
  | "light"
  | "high-contrast"
  | "custom";

export type BorderStyleKind = "straight" | "rounded" | "soft";
export type DensityKind = "compact" | "normal" | "comfortable";
export type ControlSizeKind = "small" | "medium" | "large";

export interface PlayerThemeConfig {
  version: 1;
  preset: ThemePresetId;
  accent: string;
  background: string;
  borderStyle: BorderStyleKind;
  radius: number;
  density: DensityKind;
  opacity: number;
  controlSize: ControlSizeKind;
}

export interface DerivedPalette {
  background: string;
  surface: string;
  stage: string;
  foreground: string;
  muted: string;
  border: string;
  accent: string;
  accentForeground: string;
  radiusPx: number;
  controlRadiusPx: number;
  panelPaddingPx: number;
  gapPx: number;
  controlMinHeightPx: number;
  opacity: number;
  highContrast: boolean;
  isLight: boolean;
}

export const THEME_STORAGE_KEY = "slt.player.theme.v1";

const HEX_COLOR = /^#[0-9a-fA-F]{6}$/;

export const THEME_PRESETS: Record<Exclude<ThemePresetId, "custom">, PlayerThemeConfig> = {
  "slt-classic": {
    version: 1,
    preset: "slt-classic",
    accent: "#ffad56",
    background: "#18181f",
    borderStyle: "rounded",
    radius: 12,
    density: "normal",
    opacity: 0.96,
    controlSize: "medium",
  },
  obsidian: {
    version: 1,
    preset: "obsidian",
    accent: "#fb923c",
    background: "#0c0c10",
    borderStyle: "rounded",
    radius: 10,
    density: "normal",
    opacity: 0.96,
    controlSize: "medium",
  },
  cinema: {
    version: 1,
    preset: "cinema",
    accent: "#f59e0b",
    background: "#050507",
    borderStyle: "straight",
    radius: 4,
    density: "compact",
    opacity: 0.86,
    controlSize: "medium",
  },
  light: {
    version: 1,
    preset: "light",
    accent: "#b45309",
    background: "#f6f6f8",
    borderStyle: "rounded",
    radius: 12,
    density: "normal",
    opacity: 1,
    controlSize: "medium",
  },
  "high-contrast": {
    version: 1,
    preset: "high-contrast",
    accent: "#ffff00",
    background: "#000000",
    borderStyle: "straight",
    radius: 0,
    density: "comfortable",
    opacity: 1,
    controlSize: "large",
  },
};

export const THEME_PRESET_LIST: ReadonlyArray<{ id: ThemePresetId; label: string }> = [
  { id: "slt-classic", label: "SLT Classic" },
  { id: "obsidian", label: "Obsidian" },
  { id: "cinema", label: "Cinema" },
  { id: "light", label: "Light" },
  { id: "high-contrast", label: "High Contrast" },
  { id: "custom", label: "Custom" },
];

export const DEFAULT_THEME: PlayerThemeConfig = { ...THEME_PRESETS["slt-classic"] };

export function sanitizeHexColor(value: unknown, fallback: string): string {
  if (typeof value !== "string") return fallback;
  const trimmed = value.trim();
  return HEX_COLOR.test(trimmed) ? trimmed.toLowerCase() : fallback;
}

function parseRgb(hex: string): [number, number, number] {
  const safe = sanitizeHexColor(hex, "#18181f");
  return [
    parseInt(safe.slice(1, 3), 16),
    parseInt(safe.slice(3, 5), 16),
    parseInt(safe.slice(5, 7), 16),
  ];
}

function toHex(r: number, g: number, b: number): string {
  const clamp = (n: number) => Math.max(0, Math.min(255, Math.round(n))).toString(16).padStart(2, "0");
  return `#${clamp(r)}${clamp(g)}${clamp(b)}`;
}

function mixHex(a: string, b: string, weightB: number): string {
  const [ar, ag, ab] = parseRgb(a);
  const [br, bg, bb] = parseRgb(b);
  const w = Math.max(0, Math.min(1, weightB));
  return toHex(ar + (br - ar) * w, ag + (bg - ag) * w, ab + (bb - ab) * w);
}

/** Luminância relativa WCAG 2.2 (0..1). */
export function relativeLuminance(hex: string): number {
  const channels = parseRgb(hex).map((v) => {
    const s = v / 255;
    return s <= 0.04045 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
}

/** Razão de contraste WCAG 2.2 entre duas cores hexadecimais (1..21). */
export function contrastRatio(colorA: string, colorB: string): number {
  const l1 = relativeLuminance(colorA);
  const l2 = relativeLuminance(colorB);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
}

export function bestContrastColor(background: string, darkCandidate = "#121216", lightCandidate = "#ffffff"): string {
  return contrastRatio(darkCandidate, background) >= contrastRatio(lightCandidate, background)
    ? darkCandidate
    : lightCandidate;
}

export function normalizeTheme(input: Partial<PlayerThemeConfig> | null | undefined): PlayerThemeConfig {
  if (!input || typeof input !== "object") return { ...DEFAULT_THEME };
  const rawPreset = input.preset;
  const preset: ThemePresetId =
    rawPreset === "slt-classic" ||
    rawPreset === "obsidian" ||
    rawPreset === "cinema" ||
    rawPreset === "light" ||
    rawPreset === "high-contrast" ||
    rawPreset === "custom"
      ? rawPreset
      : "slt-classic";
  const base = preset === "custom" ? DEFAULT_THEME : THEME_PRESETS[preset];
  const borderStyle: BorderStyleKind =
    input.borderStyle === "straight" || input.borderStyle === "rounded" || input.borderStyle === "soft"
      ? input.borderStyle
      : base.borderStyle;
  const density: DensityKind =
    input.density === "compact" || input.density === "normal" || input.density === "comfortable"
      ? input.density
      : base.density;
  const controlSize: ControlSizeKind =
    input.controlSize === "small" || input.controlSize === "medium" || input.controlSize === "large"
      ? input.controlSize
      : base.controlSize;
  const radius =
    typeof input.radius === "number" && Number.isFinite(input.radius)
      ? Math.max(0, Math.min(24, Math.round(input.radius)))
      : base.radius;
  const opacity =
    typeof input.opacity === "number" && Number.isFinite(input.opacity)
      ? Math.max(0.5, Math.min(1, Math.round(input.opacity * 100) / 100))
      : base.opacity;

  return {
    version: 1,
    preset,
    accent: sanitizeHexColor(input.accent, base.accent),
    background: sanitizeHexColor(input.background, base.background),
    borderStyle,
    radius,
    density,
    opacity,
    controlSize,
  };
}

export function applyPreset(preset: ThemePresetId, current?: PlayerThemeConfig): PlayerThemeConfig {
  if (preset === "custom") {
    return { ...(current ? normalizeTheme(current) : DEFAULT_THEME), preset: "custom" };
  }
  return { ...THEME_PRESETS[preset] };
}

export function derivePalette(config: PlayerThemeConfig): DerivedPalette {
  const safe = normalizeTheme(config);
  const highContrast = safe.preset === "high-contrast";
  const isLight = relativeLuminance(safe.background) > 0.42;

  const foreground = highContrast ? "#ffffff" : isLight ? "#18181f" : "#f8f7fb";
  const surface = highContrast
    ? "#000000"
    : isLight
      ? mixHex(safe.background, "#ffffff", 0.72)
      : mixHex(safe.background, "#ffffff", 0.08);
  const stage = highContrast
    ? "#000000"
    : isLight
      ? mixHex(safe.background, "#000000", 0.06)
      : mixHex(safe.background, "#000000", 0.35);
  const muted = highContrast
    ? "#f0f0f0"
    : isLight
      ? "#4a4a57"
      : "#b8b8c4";
  const border = highContrast
    ? "#ffffff"
    : isLight
      ? "#b5b5c2"
      : mixHex(safe.background, "#ffffff", 0.2);

  // Garante contraste mínimo legível no texto sobre a cor de acento.
  const accentForeground = bestContrastColor(safe.accent, "#120d06", "#ffffff");

  const radiusPx =
    safe.borderStyle === "straight"
      ? 0
      : safe.borderStyle === "soft"
        ? Math.min(24, Math.max(safe.radius, 16))
        : safe.radius;
  const controlRadiusPx = Math.min(radiusPx, 16);

  const panelPaddingPx = safe.density === "compact" ? 10 : safe.density === "comfortable" ? 20 : 14;
  const gapPx = safe.density === "compact" ? 6 : safe.density === "comfortable" ? 14 : 10;
  const controlMinHeightPx = safe.controlSize === "small" ? 40 : safe.controlSize === "large" ? 52 : 44;

  return {
    background: safe.background,
    surface,
    stage,
    foreground,
    muted,
    border,
    accent: safe.accent,
    accentForeground,
    radiusPx,
    controlRadiusPx,
    panelPaddingPx,
    gapPx,
    controlMinHeightPx,
    opacity: safe.opacity,
    highContrast,
    isLight,
  };
}

export function serializeTheme(config: PlayerThemeConfig): string {
  return JSON.stringify(normalizeTheme(config));
}

export function deserializeTheme(raw: string | null | undefined): PlayerThemeConfig {
  if (!raw || typeof raw !== "string" || raw.length > 4096) return { ...DEFAULT_THEME };
  try {
    const parsed = JSON.parse(raw) as Partial<PlayerThemeConfig>;
    return normalizeTheme(parsed);
  } catch {
    return { ...DEFAULT_THEME };
  }
}

export function loadTheme(storage?: Pick<Storage, "getItem">): PlayerThemeConfig {
  try {
    const source = storage ?? (typeof localStorage !== "undefined" ? localStorage : undefined);
    return deserializeTheme(source?.getItem(THEME_STORAGE_KEY));
  } catch {
    return { ...DEFAULT_THEME };
  }
}

export function saveTheme(config: PlayerThemeConfig, storage?: Pick<Storage, "setItem">): PlayerThemeConfig {
  const normalized = normalizeTheme(config);
  try {
    const target = storage ?? (typeof localStorage !== "undefined" ? localStorage : undefined);
    target?.setItem(THEME_STORAGE_KEY, serializeTheme(normalized));
  } catch {
    // Sem acesso a armazenamento local: vale na sessão atual.
  }
  return normalized;
}

export function resetTheme(storage?: Pick<Storage, "removeItem">): PlayerThemeConfig {
  try {
    const target = storage ?? (typeof localStorage !== "undefined" ? localStorage : undefined);
    target?.removeItem(THEME_STORAGE_KEY);
  } catch {
    // Sem armazenamento local.
  }
  return { ...DEFAULT_THEME };
}

export function themeCssVars(config: PlayerThemeConfig): Record<string, string> {
  const palette = derivePalette(config);
  return {
    "--player-bg": palette.background,
    "--player-surface": palette.surface,
    "--player-stage": palette.stage,
    "--player-fg": palette.foreground,
    "--player-muted": palette.muted,
    "--player-border": palette.border,
    "--player-accent": palette.accent,
    "--player-accent-fg": palette.accentForeground,
    "--player-radius": `${palette.radiusPx}px`,
    "--player-control-radius": `${palette.controlRadiusPx}px`,
    "--player-pad": `${palette.panelPaddingPx}px`,
    "--player-gap": `${palette.gapPx}px`,
    "--player-control-min": `${palette.controlMinHeightPx}px`,
    "--player-control-opacity": String(palette.opacity),
  };
}
