/**
 * Integração PWA do SLT Player: file_handlers + launchQueue e capacidades de ambiente (§13 / P12.1).
 */

export interface PwaFileHandle {
  name?: string;
  kind?: "file" | "directory";
  getFile(): Promise<File>;
  createWritable?(): Promise<{ write(data: Blob): Promise<void>; close(): Promise<void> }>;
  requestPermission?(options: { mode: "readwrite" }): Promise<PermissionState>;
}

export interface LaunchParamsLike {
  files?: readonly PwaFileHandle[];
  targetURL?: string;
}

export interface LaunchQueueLike {
  setConsumer(consumer: (params: LaunchParamsLike) => void | Promise<void>): void;
}

export interface PwaCapabilities {
  standalone: boolean;
  launchQueue: boolean;
  fileSystemAccess: boolean;
  serviceWorker: boolean;
  mediaSession: boolean;
  pictureInPicture: boolean;
  fullscreen: boolean;
}

const MAX_LAUNCH_FILES = 100;

export function detectPwaCapabilities(win?: Window & { launchQueue?: LaunchQueueLike }): PwaCapabilities {
  const target = win ?? (typeof window !== "undefined" ? (window as Window & { launchQueue?: LaunchQueueLike }) : undefined);
  const doc = typeof document !== "undefined" ? document : undefined;
  const nav = typeof navigator !== "undefined" ? navigator : undefined;
  if (!target) {
    return {
      standalone: false,
      launchQueue: false,
      fileSystemAccess: false,
      serviceWorker: false,
      mediaSession: false,
      pictureInPicture: false,
      fullscreen: false,
    };
  }
  const standalone =
    (typeof target.matchMedia === "function" && target.matchMedia("(display-mode: standalone)").matches) ||
    Boolean((nav as (Navigator & { standalone?: boolean }) | undefined)?.standalone);

  return {
    standalone,
    launchQueue: typeof target.launchQueue?.setConsumer === "function",
    fileSystemAccess: "showOpenFilePicker" in target,
    serviceWorker: Boolean(nav && "serviceWorker" in nav),
    mediaSession: Boolean(nav && "mediaSession" in nav),
    pictureInPicture: Boolean(doc && doc.pictureInPictureEnabled),
    fullscreen: Boolean(doc && (doc.fullscreenEnabled || typeof doc.documentElement?.requestFullscreen === "function")),
  };
}

/**
 * Registra o consumidor do `window.launchQueue` (PWA File Handling API).
 * Lê no máximo 100 arquivos por ativação e ignora entradas que falharem sem derrubar o Player.
 */
export function registerLaunchQueueConsumer(
  onFiles: (files: File[], handles: PwaFileHandle[]) => void,
  win?: { launchQueue?: LaunchQueueLike },
): { supported: boolean; registered: boolean; dispose: () => void } {
  const target = win ?? (typeof window !== "undefined" ? (window as Window & { launchQueue?: LaunchQueueLike }) : undefined);
  if (!target?.launchQueue || typeof target.launchQueue.setConsumer !== "function") {
    return { supported: false, registered: false, dispose: () => undefined };
  }
  let active = true;
  target.launchQueue.setConsumer((params) => {
    const rawHandles = Array.isArray(params?.files) ? params.files.slice(0, MAX_LAUNCH_FILES) : [];
    if (!rawHandles.length || !active) return;
    void Promise.allSettled(rawHandles.map((handle) => handle.getFile())).then((results) => {
      if (!active) return;
      const files: File[] = [];
      const handles: PwaFileHandle[] = [];
      results.forEach((result, index) => {
        if (result.status === "fulfilled" && result.value instanceof File) {
          files.push(result.value);
          handles.push(rawHandles[index]);
        }
      });
      if (files.length > 0) onFiles(files, handles);
    });
  });
  return {
    supported: true,
    registered: true,
    dispose: () => {
      active = false;
    },
  };
}
