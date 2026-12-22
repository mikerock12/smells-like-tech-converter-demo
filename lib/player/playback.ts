export const pcmOutputRates = [44100, 48000, 96000, 192000] as const;
export const playbackRates = [.25, .5, .75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3, 3.5, 4];

export function nextPlaybackIndex(index: number, count: number, repeatAll: boolean, shuffle: boolean, random = Math.random) {
  if (index < 0 || index >= count) return -1;
  if (shuffle && count > 1) {
    const next = Math.floor(random() * (count - 1));
    return next >= index ? next + 1 : next;
  }
  return index + 1 < count ? index + 1 : repeatAll ? 0 : -1;
}

type Entry = { position: number; marks: number[]; updated: number };
const store = "slt-player-playback-v1";

function entries(): Record<string, Entry | undefined> {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(store) ?? "{}");
    if (value && typeof value === "object" && !Array.isArray(value)) return value as Record<string, Entry | undefined>;
  } catch { /* Armazenamento local indisponível. */ }
  return {};
}

function fileKey(file: File) {
  return JSON.stringify([file.name, file.size, file.lastModified]);
}

export function playbackMemory(file: File): Entry {
  const value = entries()[fileKey(file)];
  return {
    position: value && Number.isFinite(value.position) && value.position > 0 ? value.position : 0,
    marks: Array.isArray(value?.marks) ? value.marks.filter((mark) => Number.isFinite(mark) && mark >= 0).slice(0, 32) : [],
    updated: 0,
  };
}

export function savePlayback(file: File, values: Partial<Pick<Entry, "position" | "marks">>) {
  try {
    const key = fileKey(file);
    const data = entries();
    data[key] = { ...playbackMemory(file), ...values, updated: Date.now() };
    const recent = Object.entries(data).filter(([, entry]) => Number.isFinite(entry?.updated))
      .sort(([, a], [, b]) => (b?.updated ?? 0) - (a?.updated ?? 0)).slice(0, 100);
    localStorage.setItem(store, JSON.stringify(Object.fromEntries(recent)));
  } catch { /* Sem espaço ou permissão para persistir. */ }
}
