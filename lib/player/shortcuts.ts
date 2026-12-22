/**
 * Atalhos configuráveis do SLT Player (§15 / P10.2).
 *
 * Nunca intercepta atalhos de reprodução durante digitação em campos de texto,
 * exceto comandos explícitos com modificador (Ctrl+S no editor) ou Escape.
 */

export type ShortcutAction =
  | "playPause"
  | "seekBack"
  | "seekForward"
  | "fullscreen"
  | "mute"
  | "rewind"
  | "togglePause"
  | "fastForward"
  | "openFile"
  | "saveText"
  | "escape";

export type PlayerShortcutMap = Record<ShortcutAction, string>;

export const SHORTCUTS_STORAGE_KEY = "slt.player.shortcuts.v1";

export const DEFAULT_SHORTCUTS: PlayerShortcutMap = {
  playPause: "Space",
  seekBack: "ArrowLeft",
  seekForward: "ArrowRight",
  fullscreen: "KeyF",
  mute: "KeyM",
  rewind: "KeyJ",
  togglePause: "KeyK",
  fastForward: "KeyL",
  openFile: "Ctrl+KeyO",
  saveText: "Ctrl+KeyS",
  escape: "Escape",
};

export const SHORTCUT_LABELS: ReadonlyArray<{ action: ShortcutAction; label: string }> = [
  { action: "playPause", label: "Reproduzir ou pausar" },
  { action: "seekBack", label: "Voltar 10 segundos" },
  { action: "seekForward", label: "Avançar 10 segundos" },
  { action: "fullscreen", label: "Alternar tela cheia" },
  { action: "mute", label: "Silenciar áudio" },
  { action: "rewind", label: "Recuar (J)" },
  { action: "togglePause", label: "Pausar/continuar (K)" },
  { action: "fastForward", label: "Avançar (L)" },
  { action: "openFile", label: "Abrir arquivo" },
  { action: "saveText", label: "Salvar texto" },
  { action: "escape", label: "Fechar painel ou sair da tela cheia" },
];

const VALID_BINDING = /^(?:(?:Ctrl|Alt|Shift)\+){0,3}(?:Space|Escape|ArrowLeft|ArrowRight|ArrowUp|ArrowDown|Key[A-Z]|Digit[0-9]|F(?:1[0-2]|[1-9])|Enter|Tab)$/;

export function normalizeBinding(value: unknown, fallback: string): string {
  if (typeof value !== "string") return fallback;
  const trimmed = value.trim();
  return VALID_BINDING.test(trimmed) ? trimmed : fallback;
}

export function normalizeShortcuts(input: Partial<PlayerShortcutMap> | null | undefined): PlayerShortcutMap {
  const result: PlayerShortcutMap = { ...DEFAULT_SHORTCUTS };
  if (!input || typeof input !== "object") return result;
  for (const key of Object.keys(DEFAULT_SHORTCUTS) as ShortcutAction[]) {
    result[key] = normalizeBinding(input[key], DEFAULT_SHORTCUTS[key]);
  }
  return result;
}

export interface KeyEventLike {
  code?: string;
  key?: string;
  ctrlKey?: boolean;
  metaKey?: boolean;
  altKey?: boolean;
  shiftKey?: boolean;
  target?: unknown;
}

function canonicalKeyCode(event: KeyEventLike): string | null {
  if (event.code && /^(Space|Escape|ArrowLeft|ArrowRight|ArrowUp|ArrowDown|Key[A-Z]|Digit[0-9]|F(?:1[0-2]|[1-9])|Enter|Tab)$/.test(event.code)) {
    return event.code;
  }
  const k = event.key;
  if (!k) return null;
  if (k === " ") return "Space";
  if (k === "Escape" || k === "ArrowLeft" || k === "ArrowRight" || k === "ArrowUp" || k === "ArrowDown" || k === "Enter" || k === "Tab") {
    return k;
  }
  if (/^[a-zA-Z]$/.test(k)) return `Key${k.toUpperCase()}`;
  if (/^[0-9]$/.test(k)) return `Digit${k}`;
  if (/^F(?:1[0-2]|[1-9])$/.test(k)) return k;
  return null;
}

export function formatShortcutEvent(event: KeyEventLike): string | null {
  const base = canonicalKeyCode(event);
  if (!base) return null;
  const parts: string[] = [];
  if (event.ctrlKey || event.metaKey) parts.push("Ctrl");
  if (event.altKey) parts.push("Alt");
  if (event.shiftKey && base !== "Space" && !base.startsWith("Arrow")) parts.push("Shift");
  parts.push(base);
  const binding = parts.join("+");
  return VALID_BINDING.test(binding) ? binding : null;
}

/** Verifica se o alvo atual é um campo editável onde teclas comuns não devem ser interceptadas. */
export function isTypingTarget(target: unknown): boolean {
  if (!target || typeof target !== "object") return false;
  const el = target as {
    tagName?: string;
    isContentEditable?: boolean;
    getAttribute?: (name: string) => string | null;
    matches?: (selector: string) => boolean;
  };
  if (el.isContentEditable) return true;
  if (typeof el.matches === "function") {
    if (el.matches("input,textarea,select,[contenteditable],[role='textbox'],[role='combobox'],[role='searchbox']")) {
      return true;
    }
  }
  const tag = (el.tagName ?? "").toUpperCase();
  if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT") return true;
  const role = el.getAttribute?.("role");
  return role === "textbox" || role === "combobox" || role === "searchbox";
}

export function matchShortcut(
  event: KeyEventLike,
  map: PlayerShortcutMap,
  options: { allowSaveInText?: boolean; allowEscapeInText?: boolean } = {},
): ShortcutAction | null {
  const binding = formatShortcutEvent(event);
  if (!binding) return null;
  const typing = isTypingTarget(event.target);

  for (const action of Object.keys(map) as ShortcutAction[]) {
    if (map[action] !== binding) continue;
    if (typing) {
      if (action === "saveText" && options.allowSaveInText && binding.includes("Ctrl+")) return action;
      if (action === "escape" && options.allowEscapeInText) return action;
      return null;
    }
    return action;
  }
  return null;
}

export function displayBinding(binding: string): string {
  return binding
    .replaceAll("Space", "Espaço")
    .replaceAll("ArrowLeft", "←")
    .replaceAll("ArrowRight", "→")
    .replaceAll("ArrowUp", "↑")
    .replaceAll("ArrowDown", "↓")
    .replaceAll("Escape", "Esc")
    .replace(/Key([A-Z])/g, "$1")
    .replace(/Digit([0-9])/g, "$1");
}

export function serializeShortcuts(map: PlayerShortcutMap): string {
  return JSON.stringify(normalizeShortcuts(map));
}

export function deserializeShortcuts(raw: string | null | undefined): PlayerShortcutMap {
  if (!raw || typeof raw !== "string" || raw.length > 4096) return { ...DEFAULT_SHORTCUTS };
  try {
    return normalizeShortcuts(JSON.parse(raw) as Partial<PlayerShortcutMap>);
  } catch {
    return { ...DEFAULT_SHORTCUTS };
  }
}

export function loadShortcuts(storage?: Pick<Storage, "getItem">): PlayerShortcutMap {
  try {
    const source = storage ?? (typeof localStorage !== "undefined" ? localStorage : undefined);
    return deserializeShortcuts(source?.getItem(SHORTCUTS_STORAGE_KEY));
  } catch {
    return { ...DEFAULT_SHORTCUTS };
  }
}

export function saveShortcuts(map: PlayerShortcutMap, storage?: Pick<Storage, "setItem">): PlayerShortcutMap {
  const normalized = normalizeShortcuts(map);
  try {
    const target = storage ?? (typeof localStorage !== "undefined" ? localStorage : undefined);
    target?.setItem(SHORTCUTS_STORAGE_KEY, serializeShortcuts(normalized));
  } catch {
    // Sem acesso a armazenamento local.
  }
  return normalized;
}

export function resetShortcuts(storage?: Pick<Storage, "removeItem">): PlayerShortcutMap {
  try {
    const target = storage ?? (typeof localStorage !== "undefined" ? localStorage : undefined);
    target?.removeItem(SHORTCUTS_STORAGE_KEY);
  } catch {
    // Sem acesso a armazenamento local.
  }
  return { ...DEFAULT_SHORTCUTS };
}
