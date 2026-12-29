"use client";

import { MediaActions } from "./MediaActions";
import { nextPlaybackIndex, playbackMemory, savePlayback } from "@/lib/player/playback";

import { lazy, Suspense, useCallback, useEffect, useRef, useState, type CSSProperties, useSyncExternalStore } from "react";
import { useRouter } from "next/navigation";
import { offerPlayerFile, rememberPlayerSession, resumePlayerSession, takePlayerFile, type PlayerRange } from "@/lib/player/handoff";
import { legacyEncodings, probe } from "@/lib/player/native";
import catalogoDeFormatos from "@/packages/converter-core/player-formatos.json";
import { openText } from "@/lib/player/text";
import { browserDrafts, draftKey, keepDraft, recoverDraft, type TextDraft } from "@/lib/player/drafts";
import { STATUS, textTools } from "@/lib/player/text-tools";
import { LocalPlayerMetrics } from "@/lib/player/metrics";
import { getWebCloudSyncEngine } from "@/lib/cloud-sync/engine";
import {
  defaultPlayerState,
  loadLocalPlayerState,
  sanitizeDescriptorLabel,
  saveLocalPlayerState,
  syncPlayerStateToCloud,
  type PlayerLocalState,
  type PlayerMediaKind,
  type PlayerSessionTracks,
} from "@/lib/player/session";
import { DEFAULT_THEME, loadTheme, themeCssVars, type PlayerThemeConfig } from "@/lib/player/themes";
import { DEFAULT_SHORTCUTS, loadShortcuts, matchShortcut, type PlayerShortcutMap } from "@/lib/player/shortcuts";
import { registerLaunchQueueConsumer } from "@/lib/player/pwa-launch";
import { Texto, useTexto } from "../IdiomaDoSite";
import PlayerTechnical from "./PlayerTechnical";
import SessionBackupPanel from "./SessionBackupPanel";
import ImageViewer from "./ImageViewer";
import MediaPreview from "./MediaPreview";
import DocumentPreview from "./DocumentPreview";
import TextEditor from "./TextEditor";
import { LargeText } from "./TextViews";
import PlayerThemes from "./PlayerThemes";
import PlayerBackendsPanel from "./PlayerBackendsPanel";
import "./player.css";

const PdfPreview = lazy(() => import("./PdfPreview"));
const editorRoutes = {
  converter: "/converter",
  "image-editor": "/editor/imagem",
  "video-studio": "/estudio",
  "music-studio": "/estudio/musica",
} as const;

type FileHandle = {
  getFile(): Promise<File>;
  createWritable?(): Promise<{ write(data: Blob): Promise<void>; close(): Promise<void> }>;
  requestPermission?(options: { mode: "readwrite" }): Promise<PermissionState>;
};
type Item = { id: string; file: File; initialSubtitle?: File; encoding?: number; handle?: FileHandle };
type Preview = { id: string; format: number; url?: string; text?: Awaited<ReturnType<typeof openText>>; note?: string; document?: string; large?: boolean };
type Stash = { text: string; preview: Preview; draft?: string };
type FilePickers = Window & {
  showOpenFilePicker?(options?: { multiple?: boolean }): Promise<FileHandle[]>;
  showSaveFilePicker?(options?: { suggestedName?: string }): Promise<FileHandle>;
};
const LARGE_TEXT = 2 * 1024 * 1024;


function documentText(file: File, signal: AbortSignal): Promise<string> {
  return new Promise((resolve, reject) => {
    signal.throwIfAborted();
    const worker = new Worker(new URL("../../workers/player-document.ts", import.meta.url), { type: "module" });
    const close = () => { worker.terminate(); signal.removeEventListener("abort", abort); };
    const abort = () => { close(); reject(signal.reason); };
    const failure = () => { close(); reject(new Error("Não foi possível abrir a prévia deste documento.")); };
    signal.addEventListener("abort", abort, { once: true });
    worker.onmessage = ({ data }) => {
      if (typeof data.text !== "string") { failure(); return; }
      close();
      resolve(data.text);
    };
    worker.onerror = failure;
    worker.postMessage(file);
  });
}

async function preview(item: Item, signal: AbortSignal): Promise<Preview> {
  const { file, id } = item;
  const format = await probe(file);
  signal.throwIfAborted();
  let family = format >> 8;
  // Assinatura que o núcleo não conhece, mas extensão de mídia do catálogo: o <video> e,
  // se ele recusar, o núcleo de reserva (mediabunny ou o FFmpeg do plugin) tentam.
  if (family === 0) {
    const ext = file.name.slice(file.name.lastIndexOf(".")).toLowerCase();
    const familia = catalogoDeFormatos.familias.find((f) => f.formatos.some((x) => x.extensao === ext));
    if (familia?.id === "audio" || familia?.id === "video") {
      family = familia.id === "audio" ? 1 : 2;
      return { id, format: family << 8, url: URL.createObjectURL(file) };
    }
  }
  if (item.encoding) return { id, format, text: await openText(file, format, item.encoding) };
  if (family === 4 && file.size > LARGE_TEXT) return { id, format, large: true };
  if (family === 4) return { id, format, text: await openText(file, format) };
  if (family === 1 || family === 2) return { id, format, url: URL.createObjectURL(file) };
  if (family === 5) {
    if (file.size > 64 * 1024 * 1024) throw new Error("A prévia de PDF abre até 64 MiB por arquivo.");
    return { id, format };
  }
  if (family === 6) {
    if (file.size > 16 * 1024 * 1024) throw new Error("A prévia de documento abre arquivos de até 16 MiB.");
    return { id, format, document: await documentText(file, signal) };
  }
  if (family === 3) {
    if (file.size > 64 * 1024 * 1024) throw new Error("A prévia de imagem abre até 64 MiB por arquivo.");
    return { id, format };
  }
  throw new Error("O arquivo está vazio ou seu formato não tem visualização segura neste Player.");
}

export default function Player() {
  // O servidor não sabe se o navegador grava no arquivo original: o botão aparece depois de montar.
  const podeEditar = useSyncExternalStore(() => () => undefined, () => "showOpenFilePicker" in window, () => false);
  const t = useTexto();
  const router = useRouter();
  const choose = useRef<HTMLInputElement>(null);
  const revision = useRef(0);
  const opening = useRef<AbortController | undefined>(undefined);
  const url = useRef<string | undefined>(undefined);
  const selection = useRef<Item | undefined>(undefined);
  const dirty = useRef(false);
  const draft = useRef<string | undefined>(undefined);
  const autosave = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const position = useRef(0);
  const range = useRef<PlayerRange | undefined>(undefined);
  const activeTracks = useRef<PlayerSessionTracks>({});
  const edits = useRef(new Map<string, Stash>());
  const [metrics] = useState(() => new LocalPlayerMetrics());
  const [sessionState, setSessionState] = useState<PlayerLocalState>(() => defaultPlayerState());
  const [unsaved, setUnsaved] = useState<string[]>([]);
  const [encodingChoice, setEncodingChoice] = useState<number>(legacyEncodings[0].id);
  const [queue, setQueue] = useState<Item[]>([]);
  const [repeatAll, setRepeatAll] = useState(false);
  const [shuffle, setShuffle] = useState(false);
  const [current, setCurrent] = useState<Item>();
  const [active, setActive] = useState<Preview>();
  const [text, setText] = useState("");
  const [recovered, setRecovered] = useState<TextDraft>();
  const [review, setReview] = useState<{ text: string; limited: boolean; target: "original" | "as" }>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  const [startAt, setStartAt] = useState(0);
  const [playAfterOpen, setPlayAfterOpen] = useState(false);
  const [theme, setTheme] = useState<PlayerThemeConfig>(DEFAULT_THEME);
  const [shortcuts, setShortcuts] = useState<PlayerShortcutMap>(DEFAULT_SHORTCUTS);
  const shortcutsRef = useRef<PlayerShortcutMap>(DEFAULT_SHORTCUTS);
  const activeRef = useRef<Preview | undefined>(undefined);
  const textRef = useRef("");
  useEffect(() => { activeRef.current = active; textRef.current = text; }, [active, text]);
  useEffect(() => { shortcutsRef.current = shortcuts; }, [shortcuts]);
  useEffect(() => {
    queueMicrotask(() => {
      setTheme(loadTheme());
      setShortcuts(loadShortcuts());
    });
  }, []);

  const clear = useCallback(() => {
    ++revision.current;
    opening.current?.abort();
    opening.current = undefined;
    if (url.current) URL.revokeObjectURL(url.current);
    url.current = undefined;
  }, []);
  useEffect(() => clear, [clear]);

  /** Confirma o descarte das edições e, se confirmado, apaga o rascunho de recuperação delas. */
  const release = useCallback(() => {
    if (dirty.current && !window.confirm(t("Descartar as alterações de texto sem salvar uma cópia?"))) return false;
    clearTimeout(autosave.current);
    if (dirty.current && draft.current) void browserDrafts.delete(draft.current).catch(() => undefined);
    dirty.current = false;
    draft.current = undefined;
    setRecovered(undefined);
    setReview(undefined);
    return true;
  }, [t]);

  /** Guarda as edições do texto atual para trocar de aba sem perdê-las. */
  const stash = useCallback(() => {
    const item = selection.current;
    if (!dirty.current || !item || !activeRef.current?.text) return false;
    clearTimeout(autosave.current);
    edits.current.set(item.id, { text: textRef.current, preview: activeRef.current, draft: draft.current });
    setUnsaved([...edits.current.keys()]);
    dirty.current = false;
    draft.current = undefined;
    setRecovered(undefined);
    setReview(undefined);
    return true;
  }, []);

  const open = useCallback(async (item: Item, resumeAt: number | undefined = undefined, switching = false, playAfter = true) => {
    // Abriu, tocou: música e vídeo começam sozinhos, como em qualquer tocador.
    if (switching) stash();
    if (!release()) return;
    clear();
    const kept = switching ? edits.current.get(item.id) : undefined;
    if (!switching) { edits.current.delete(item.id); setUnsaved([...edits.current.keys()]); }
    const id = revision.current;
    const task = new AbortController();
    opening.current = task;
    selection.current = item;
    range.current = undefined;
    const restored = resumeAt ?? playbackMemory(item.file).position;
    position.current = restored;
    setStartAt(restored);
    setPlayAfterOpen(playAfter);
    setError("");
    setCurrent(item);
    setActive(undefined);
    setBusy(true);

    if (kept) {
      setText(kept.text);
      setActive(kept.preview);
      dirty.current = true;
      draft.current = kept.draft;
      setBusy(false);
      opening.current = undefined;
      return;
    }
    try {
      metrics.beginOpen();
      const next = await preview(item, task.signal);
      if (id !== revision.current) { if (next.url) URL.revokeObjectURL(next.url); return; }
      url.current = next.url;
      setText(next.text?.text ?? "");
      setActive(next);
      metrics.finishOpen();
      if (next.text) {
        const key = await draftKey(item.file, item.encoding ?? 0);
        if (id !== revision.current) return;
        draft.current = key;
        const found = await recoverDraft(browserDrafts, key, next.text.text).catch(() => undefined);
        if (id === revision.current) setRecovered(found);
      }
    } catch (failure) {
      if (id === revision.current) setError(failure instanceof Error ? failure.message : "Não foi possível abrir o arquivo.");
    } finally { if (id === revision.current) { setBusy(false); opening.current = undefined; } }
  }, [clear, release, stash, metrics]);

  const add = useCallback((files: readonly File[], handles: (FileHandle | undefined)[] = []) => {
    const incoming = files.slice(0, 100).map((file, index): Item => ({ id: crypto.randomUUID(), file, handle: handles[index] }));
    if (!incoming.length) return;
    setQueue((existing) => [...existing, ...incoming].slice(-200));
    if (!selection.current) void open(incoming[0], undefined, true);
  }, [open]);

  useEffect(() => {
    let mounted = true;
    queueMicrotask(() => {
      if (!mounted) return;
      setSessionState(loadLocalPlayerState());
      const inbound = takePlayerFile("player");
      const previous = resumePlayerSession();
      if (!previous) { if (inbound) add([inbound]); return; }
      if (previous.tracks) activeTracks.current = { ...previous.tracks };
      const files = (inbound ? [...previous.files, inbound] : previous.files).slice(-200);
      const queued = files.map((file): Item => ({ id: crypto.randomUUID(), file,
        initialSubtitle: !inbound && file === previous.active ? previous.subtitle : undefined }));
      const selected = queued.findLast((item) => item.file === (inbound ?? previous.active));
      setQueue(queued);
      if (selected) void open(selected, inbound ? 0 : previous.position);
    });
    const launchRegistration = registerLaunchQueueConsumer((files, handles) => {
      if (mounted) add(files, handles);
    });
    const preventLoss = (e: BeforeUnloadEvent) => { if (dirty.current || edits.current.size) e.preventDefault(); };
    const shortcut = (e: KeyboardEvent) => {
      const action = matchShortcut(e, shortcutsRef.current, { allowEscapeInText: true });
      if (action === "openFile") {
        e.preventDefault();
        choose.current?.click();
      } else if (action === "escape") {
        setReview(undefined);
        if (document.fullscreenElement) void document.exitFullscreen().catch(() => undefined);
      }
    };
    window.addEventListener("beforeunload", preventLoss);
    window.addEventListener("keydown", shortcut);
    return () => {
      mounted = false;
      launchRegistration.dispose();
      window.removeEventListener("beforeunload", preventLoss);
      window.removeEventListener("keydown", shortcut);
    };
  }, [add, open]);

  const remove = () => {
    if (!current || !release()) return;
    edits.current.delete(current.id);
    setUnsaved([...edits.current.keys()]);
    clear();
    setQueue((items) => items.filter((item) => item.id !== current.id));
    selection.current = undefined;
    setCurrent(undefined);
    setActive(undefined);
    setBusy(false);
    setError("");
  };

  const persistSession = useCallback((nextQueue: readonly Item[], activeItem?: Item) => {
    const activeIndex = activeItem ? Math.max(0, nextQueue.findIndex((item) => item.id === activeItem.id)) : 0;
    const descriptorQueue = nextQueue.slice(-200).map((item) => {
      const ext = item.file.name.split(".").pop()?.toLowerCase() ?? "";
      const mediaKind: PlayerMediaKind = /^(mp3|wav|flac|ogg|opus|m4a|aac|aiff)$/.test(ext) ? "audio"
        : /^(mp4|webm|mkv|mov|avi|m4v)$/.test(ext) ? "video"
        : /^(png|jpg|jpeg|webp|gif|avif|heic|heif|jxl|tif|tiff|psd|dng|svg)$/.test(ext) ? "image"
        : /^(pdf|docx|odt|xlsx|ods|pptx|odp|epub|rtf)$/.test(ext) ? "document"
        : /^(txt|md|json|csv|tsv|srt|vtt|ass|ssa|ttml|xml|yaml|yml|toml|ini|log)$/.test(ext) ? "text"
        : "unknown";
      return { label: sanitizeDescriptorLabel(item.file.name), mediaKind };
    });
    setSessionState((previous) => {
      const updated = saveLocalPlayerState({
        ...previous,
        session: {
          activeIndex,
          positionUs: Math.max(0, Math.round(position.current * 1_000_000)),
          tracks: { ...activeTracks.current },
          selection: range.current ? { startUs: range.current.startUs, endUs: range.current.endUs } : null,
          queue: descriptorQueue,
          updatedAtMs: Date.now(),
        },
      });
      if (updated.cloudBackupEnabled) {
        void syncPlayerStateToCloud(getWebCloudSyncEngine(), updated).catch(() => undefined);
      }
      return updated;
    });
  }, []);

  const forward = (target: keyof typeof editorRoutes, transcribe = false, dub = false) => {
    if (!current || !release()) return;
    const kind = family === 1 ? "audio" : family === 2 ? "video" : family === 3 ? "image" : undefined;
    const parameters: Record<string, string | number | boolean> | undefined = dub ? { ferramenta: `${kind}.dublar` } : target === "converter" && family === 2 && range.current ? {
      ferramenta: "video.cortar", inicio: range.current.startUs / 1_000_000, fim: range.current.endUs / 1_000_000,
    } : undefined;
    const positionUs = Math.max(0, Math.round(position.current * 1_000_000));
    offerPlayerFile(target, current.file, { kind, range: range.current, parameters, tracks: activeTracks.current, positionUs });
    rememberPlayerSession(queue.map(({ file }) => file), current.file, position.current, transcribe, activeTracks.current);
    persistSession(queue, current);
    router.push(transcribe ? "/converter/audio-para-srt" : dub ? (kind === "audio" ? "/converter/dublar-audio" : "/converter/dublar-video") : editorRoutes[target]);
  };

  /** Encerra o estado de edição depois que o texto foi gravado. */
  const saved = (item: Item) => {
    dirty.current = false;
    clearTimeout(autosave.current);
    if (draft.current) void browserDrafts.delete(draft.current).catch(() => undefined);
    setRecovered(undefined);
    edits.current.delete(item.id);
    setUnsaved([...edits.current.keys()]);
  };

  /** Salva uma cópia: pelo seletor do sistema quando existe, ou como download. */
  const saveAs = async () => {
    if (!active?.text || !current) return;
    try {
      const blob = await active.text.save(text);
      const dot = current.file.name.lastIndexOf(".");
      const name = dot > 0 ? `${current.file.name.slice(0, dot)}-copia${current.file.name.slice(dot)}` : `${current.file.name}-copia.txt`;
      const picker = (window as FilePickers).showSaveFilePicker;
      if (picker) {
        const handle = await picker({ suggestedName: name }).catch((failure: unknown) => {
          if (failure instanceof DOMException && failure.name === "AbortError") return undefined;
          throw failure;
        });
        if (!handle?.createWritable) return;
        const writable = await handle.createWritable();
        await writable.write(blob);
        await writable.close();
      } else {
        const copy = URL.createObjectURL(blob);
        const anchor = document.createElement("a");
        anchor.download = name;
        anchor.href = copy;
        anchor.click();
        setTimeout(() => URL.revokeObjectURL(copy), 1000);
      }
      saved(current);
    } catch (failure) { setError(failure instanceof Error ? failure.message : "Não foi possível salvar o texto."); }
  };

  /**
   * Grava sobre o original pelo File System Access. O navegador escreve num
   * arquivo temporário e só troca o original ao fechar, então uma falha no meio
   * não deixa o arquivo pela metade. Se o arquivo mudou no disco depois de
   * aberto, o Player pergunta antes de sobrescrever.
   */
  const saveOriginal = async () => {
    const item = current;
    const handle = item?.handle;
    if (!active?.text || !item || !handle?.createWritable) return;
    try {
      const disk = await handle.getFile();
      if ((disk.lastModified !== item.file.lastModified || disk.size !== item.file.size)
        && !window.confirm(t("O arquivo foi alterado fora do Player depois de aberto. Substituir mesmo assim?"))) return;
      if (handle.requestPermission && await handle.requestPermission({ mode: "readwrite" }) !== "granted") {
        setError("O navegador não deu permissão para gravar neste arquivo. Use Salvar como.");
        return;
      }
      const blob = await active.text.save(text);
      const writable = await handle.createWritable();
      await writable.write(blob);
      await writable.close();
      const fresh = await handle.getFile();
      const updated = { ...item, file: fresh };
      saved(item);
      setQueue((items) => items.map((entry) => entry.id === item.id ? updated : entry));
      void open(updated, 0);
    } catch (failure) { setError(failure instanceof Error ? failure.message : "Não foi possível salvar o texto."); }
  };

  /** Mostra o diff das alterações antes de gravar; sem alterações, grava direto. */
  const requestSave = async (target: "original" | "as") => {
    if (!active?.text) return;
    const run = () => void (target === "original" ? saveOriginal() : saveAs());
    if (!dirty.current) { run(); return; }
    try {
      const result = await textTools.diff(active.text.text, text);
      setReview({ text: result.text, limited: result.status === STATUS.limit, target });
    } catch {
      if (window.confirm(t("Não foi possível mostrar as diferenças. Salvar a cópia mesmo assim?"))) run();
    }
  };

  /** Abre arquivos pelo seletor com permissão de edição, quando o navegador oferece. */
  const openEditable = async () => {
    const picker = (window as FilePickers).showOpenFilePicker;
    if (!picker) { choose.current?.click(); return; }
    const handles = await picker({ multiple: true }).catch(() => [] as FileHandle[]);
    const files = await Promise.allSettled(handles.map((handle) => handle.getFile()));
    const opened = files.flatMap((result, index) => result.status === "fulfilled" ? [[result.value, handles[index]] as const] : []);
    add(opened.map(([file]) => file), opened.map(([, handle]) => handle));
  };

  const edit = (value: string) => {
    setReview(undefined);
    const original = active?.text?.text ?? "";
    dirty.current = value !== original;
    setText(value);
    clearTimeout(autosave.current);
    const key = draft.current;
    const name = current?.file.name ?? "";
    if (!key) return;
    autosave.current = setTimeout(() => {
      void (value === original ? browserDrafts.delete(key) : keepDraft(browserDrafts, { key, name, text: value, savedAt: Date.now() })).catch(() => undefined);
    }, 800);
  };

  const family = (active?.format ?? 0) >> 8;
  const readOnlyText = !!active?.text && (active.text.mixed || !active.text.exact);
  const changed = !!active?.text && text !== active.text.text;
  const index = queue.findIndex((item) => item.id === current?.id);
  /** Leva o arquivo ao editor de documentos (o PDF vai como texto: o editor não abre PDF direto). */
  const editDocument = async () => {
    if (!current) return;
    if (current.file.size > 32 * 1024 * 1024) { setError("O editor de documentos abre arquivos de até 32 MiB."); return; }
    try {
      const bytes = new Uint8Array(await current.file.arrayBuffer());
      const texto = family === 6 ? active?.document : family === 5 ? await (await import("@/lib/documento/pdf-texto")).textoDoPdf(bytes) : undefined;
      (await import("@/lib/documento/entrega")).entregarAoEditor({ nome: current.file.name, bytes, texto });
      router.push("/editor/documento");
    } catch {
      setError("Não deu para abrir este documento no editor.");
    }
  };
  const media = family === 1 || family === 2;
  const themeVars = themeCssVars(theme) as CSSProperties;
  return <main className="slt-player" data-player-theme={theme.preset} style={themeVars} onDragOver={(e) => { if (e.dataTransfer.types.includes("Files")) e.preventDefault(); }} onDrop={(e) => {
    e.preventDefault(); add(Array.from(e.dataTransfer.files));
  }}>
    <header className="slt-player-heading">
      <h1>SLT Player</h1>
      <div className="slt-player-toolbar">
        <button className="slt-open" onClick={() => choose.current?.click()}><Texto mensagem="Abrir arquivos" /></button>
        {podeEditar && <button onClick={() => void openEditable()}><Texto mensagem="Abrir para editar" /></button>}
      </div>
      <input ref={choose} type="file" hidden multiple onChange={(e) => { add(Array.from(e.target.files ?? [])); e.target.value = ""; }} />
      <PlayerTechnical onOpen={(file) => add([file])} metrics={metrics} />
    </header>
    <div className="slt-player-panels">
      <PlayerThemes theme={theme} onThemeChange={setTheme} shortcuts={shortcuts} onShortcutsChange={setShortcuts} />
      <PlayerBackendsPanel onOpenFiles={(files) => add(files)} />
    </div>
    <div className="slt-player-layout">
      <section className="slt-player-main" aria-label="SLT Player">
        {unsaved.length > 0 && <nav className="slt-tabs" aria-label="Textos com alterações">
          {queue.filter((item) => unsaved.includes(item.id) || item.id === current?.id).map((item) =>
            <button key={item.id} aria-current={item.id === current?.id ? "true" : undefined} onClick={() => { if (item.id !== current?.id) void open(item, undefined, true); }}>
              {unsaved.includes(item.id) || (item.id === current?.id && changed) ? "● " : ""}{item.file.name}</button>)}
        </nav>}
        {current && <div className="slt-player-title"><strong title={current.file.name}>{current.file.name}</strong><div className="slt-player-toolbar">
          <MediaActions key={current.id} file={current.file} family={family ?? 0} />
          {family === 3 && <button onClick={() => forward("image-editor")}><Texto mensagem="Editar imagem" /></button>}
          {(family === 2 || family === 3) && <button onClick={() => forward("video-studio")}><Texto mensagem="Abrir no Estúdio de Vídeo" /></button>}
          {family === 1 && <button onClick={() => forward("music-studio")}><Texto mensagem="Abrir no Estúdio Musical" /></button>}
          {(family === 5 || family === 6 || (family === 4 && /\.(txt|md|markdown)$/i.test(current.file.name))) &&
            <button onClick={() => void editDocument()}><Texto mensagem="Editar documento" /></button>}
          {media && <button onClick={() => forward("converter", true)}><Texto mensagem="Gerar legenda no Converter" /></button>}
          {media && <button onClick={() => forward("converter", false, true)}><Texto mensagem="Dublar" /></button>}
          <button onClick={() => forward("converter")}><Texto mensagem="Converter original" /></button>
          <button onClick={remove}><Texto mensagem="Fechar arquivo" /></button>
        </div></div>}
        {error && <p className="slt-alert" role="alert"><Texto mensagem={error} /></p>}
        {error && current && !active && !busy && current.file.size <= 2 * 1024 * 1024 && <div className="slt-player-toolbar">
          <label><Texto mensagem="Abrir como texto" /> <select value={encodingChoice} onChange={(e) => setEncodingChoice(Number(e.target.value))}>
            {legacyEncodings.map(({ id, label }) => <option key={id} value={id}>{label}</option>)}
          </select></label>
          <button onClick={() => void open({ ...current, encoding: encodingChoice })}><Texto mensagem="Abrir" /></button>
        </div>}
        {busy && <p className="slt-alert" role="status"><Texto mensagem="Identificando arquivo…" /></p>}
        {!current && <button className="slt-empty" onClick={() => choose.current?.click()}><span aria-hidden="true">▶</span><strong><Texto mensagem="Abra ou arraste seus arquivos" /></strong><small><Texto mensagem="Áudio, vídeo, imagem, PDF ou texto do seu dispositivo" /></small></button>}
        {active?.url && current && media && <MediaPreview key={active.id} file={current.file} url={active.url} audio={family === 1} title={current.file.name} startAt={startAt} playAfterOpen={playAfterOpen} initialSubtitle={current.initialSubtitle} shortcuts={shortcuts}
          onPosition={(time) => { position.current = time; }} onRange={(next) => { range.current = next; }}
          onTracks={(next) => { activeTracks.current = next; }}
          onMetric={(event) => {
            if (event.type === "seek-start") metrics.beginSeek();
            else if (event.type === "seek-end") metrics.finishSeek();
            else if (event.type === "stats") metrics.update({ droppedFrames: event.droppedFrames, bufferedBytes: event.bufferedBytes, estimatedMemoryBytes: event.estimatedMemoryBytes });
          }}
          ended={() => {
            savePlayback(current.file, { position: 0 });
            const next = nextPlaybackIndex(index, queue.length, repeatAll, shuffle);
            if (next === index) return true;
            if (next >= 0) void open(queue[next], 0, true, true);
            return false;
          }} />}
        {active && current && family === 3 && <ImageViewer key={active.id} file={current.file} format={active.format}
          onEdit={() => forward("image-editor")} onConvert={() => forward("converter")} />}
        {active && current && family === 5 && <Suspense fallback={<p role="status">PDF…</p>}><PdfPreview key={active.id} file={current.file} /></Suspense>}
        {active?.document && <DocumentPreview key={active.id} text={active.document} />}
        {active?.large && current && <div className="slt-text"><LargeText key={active.id} file={current.file} format={active.format} /></div>}
        {active?.text && <div className="slt-text">
          <div className="slt-player-toolbar">
            {current?.handle?.createWritable && <button className="slt-play" disabled={readOnlyText} onClick={() => void requestSave("original")}><Texto mensagem="Salvar" /></button>}
            <button disabled={!active.text.exact} onClick={() => void requestSave("as")}><Texto mensagem="Salvar como" /></button>
            <label><Texto mensagem="Codificação" /> <select value={current?.encoding ?? 0} onChange={(e) => {
              if (current) void open({ ...current, encoding: Number(e.target.value) || undefined }, position.current);
            }}>
              <option value={0}>{(active.format >> 8) === 4 ? ["", "UTF-8", "UTF-8 BOM", "UTF-16 LE", "UTF-16 BE", "UTF-32 LE", "UTF-32 BE"][active.format - 0x400] ?? "UTF-8" : "—"}</option>
              {legacyEncodings.map(({ id, label }) => <option key={id} value={id}>{label}</option>)}
            </select></label></div>
          {recovered && <div className="slt-alert slt-player-toolbar" role="status">
            <strong><Texto mensagem="Rascunho de recuperação encontrado" /></strong> <time dateTime={new Date(recovered.savedAt).toISOString()}>{new Date(recovered.savedAt).toLocaleString()}</time>
            <button onClick={() => { edit(recovered.text); setRecovered(undefined); }}><Texto mensagem="Restaurar rascunho" /></button>
            <button onClick={() => { if (!dirty.current) void browserDrafts.delete(recovered.key).catch(() => undefined); setRecovered(undefined); }}><Texto mensagem="Descartar rascunho" /></button>
          </div>}
          {active.text.mixed && <p><Texto mensagem="Arquivo somente leitura porque mistura tipos de quebra de linha." /></p>}
          {!active.text.exact && <p><Texto mensagem="Arquivo somente leitura porque esta codificação não devolveria os mesmos bytes ao salvar." /></p>}
          {review && <section className="slt-diff" aria-label="Revisar alterações">
            <strong><Texto mensagem="Revisar alterações antes de salvar" /></strong>
            {review.limited && <p><Texto mensagem="Há alterações demais para mostrar todas. O resumo exibe o início." /></p>}
            <pre aria-label="Diferenças">{review.text.split("\n").map((line, index) => <span key={index} className={line.startsWith("+") ? "slt-diff-add" : line.startsWith("-") ? "slt-diff-remove" : line.startsWith("@@") ? "slt-diff-hunk" : undefined}>{line}{"\n"}</span>)}</pre>
            <div className="slt-player-toolbar">
              <button className="slt-play" onClick={() => { const target = review.target; setReview(undefined); void (target === "original" ? saveOriginal() : saveAs()); }}><Texto mensagem="Confirmar e salvar" /></button>
              <button onClick={() => setReview(undefined)}><Texto mensagem="Voltar à edição" /></button>
            </div>
          </section>}
          <TextEditor key={active.id} name={current?.file.name ?? ""} text={text} readOnly={readOnlyText} onChange={edit}
            onSave={() => void requestSave(current?.handle?.createWritable ? "original" : "as")} />
        </div>}
      </section>
      <aside className="slt-player-queue">
        <h2><Texto mensagem="Fila" /><output>{queue.length}</output></h2>
        {queue.length > 0 && <div className="slt-player-toolbar">
          <label><input type="checkbox" checked={repeatAll} onChange={(e) => setRepeatAll(e.target.checked)} /><Texto mensagem="Repetir fila" /></label>
          <label><input type="checkbox" checked={shuffle} onChange={(e) => setShuffle(e.target.checked)} /><Texto mensagem="Fila aleatória" /></label>
        </div>}
        {queue.length === 0 && <p><Texto mensagem="Os arquivos selecionados aparecem aqui." /></p>}
        <ol>{queue.map((item) => <li key={item.id}><button aria-current={current?.id === item.id ? "true" : undefined} title={item.file.name} onClick={() => { if (current?.id !== item.id) void open(item, undefined, true); }}>
          {unsaved.includes(item.id) || (current?.id === item.id && changed) ? <span aria-label="alterado">● </span> : null}{item.file.name}</button></li>)}</ol>
        <SessionBackupPanel
          state={sessionState}
          onChange={setSessionState}
          onSavePlaylist={(name) => {
            const items = queue.map((item) => ({ label: sanitizeDescriptorLabel(item.file.name), mediaKind: "unknown" as PlayerMediaKind }));
            const next = saveLocalPlayerState({
              ...sessionState,
              playlists: [...sessionState.playlists.slice(-31), { id: `pl-${crypto.randomUUID().slice(0, 12)}`, name, items, updatedAtMs: Date.now() }],
            });
            setSessionState(next);
            if (next.cloudBackupEnabled) void syncPlayerStateToCloud(getWebCloudSyncEngine(), next).catch(() => undefined);
          }}
        />
      </aside>
    </div>
  </main>;
}
