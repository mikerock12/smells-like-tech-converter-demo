/**
 * Integração com Media Session API, Picture-in-Picture e Fullscreen na web (§13 / P12.1).
 */

export interface MediaSessionState {
  title: string;
  artist?: string;
  album?: string;
  playing: boolean;
  duration: number;
  position: number;
  playbackRate: number;
}

export interface MediaSessionHandlers {
  onPlay: () => void;
  onPause: () => void;
  onStop?: () => void;
  onSeekBackward?: (offsetSeconds: number) => void;
  onSeekForward?: (offsetSeconds: number) => void;
  onSeekTo?: (seconds: number) => void;
}

const MANAGED_ACTIONS: MediaSessionAction[] = [
  "play",
  "pause",
  "stop",
  "seekbackward",
  "seekforward",
  "seekto",
];

export function supportsMediaSession(nav?: Navigator): boolean {
  const target = nav ?? (typeof navigator !== "undefined" ? navigator : undefined);
  return Boolean(target && "mediaSession" in target && target.mediaSession);
}

export function bindMediaSessionHandlers(handlers: MediaSessionHandlers, nav?: Navigator): () => void {
  const target = nav ?? (typeof navigator !== "undefined" ? navigator : undefined);
  const session = target?.mediaSession;
  if (!session || typeof session.setActionHandler !== "function") return () => undefined;

  const safeSet = (action: MediaSessionAction, handler: MediaSessionActionHandler | null) => {
    try {
      session.setActionHandler(action, handler);
    } catch {
      // Alguns navegadores não suportam todas as ações (ex.: stop).
    }
  };

  safeSet("play", () => handlers.onPlay());
  safeSet("pause", () => handlers.onPause());
  safeSet("stop", handlers.onStop ? () => handlers.onStop?.() : null);
  safeSet("seekbackward", (details) => handlers.onSeekBackward?.(details.seekOffset ?? 10));
  safeSet("seekforward", (details) => handlers.onSeekForward?.(details.seekOffset ?? 10));
  safeSet("seekto", (details) => {
    if (typeof details.seekTime === "number" && Number.isFinite(details.seekTime)) {
      handlers.onSeekTo?.(details.seekTime);
    }
  });

  return () => {
    for (const action of MANAGED_ACTIONS) safeSet(action, null);
    try {
      session.playbackState = "none";
      session.metadata = null;
    } catch {
      // Ignora indisponibilidade ao encerrar.
    }
  };
}

export function updateMediaSessionState(state: MediaSessionState, nav?: Navigator): boolean {
  const target = nav ?? (typeof navigator !== "undefined" ? navigator : undefined);
  const session = target?.mediaSession;
  if (!session) return false;

  try {
    if (typeof MediaMetadata === "function") {
      session.metadata = new MediaMetadata({
        title: state.title || "SLT Player",
        artist: state.artist ?? "SLT Player",
        album: state.album ?? "Smells Like Tech Converter",
      });
    }
    session.playbackState = state.playing ? "playing" : "paused";
    if (
      typeof session.setPositionState === "function" &&
      Number.isFinite(state.duration) &&
      state.duration > 0
    ) {
      const safePosition = Math.max(0, Math.min(state.duration, Number.isFinite(state.position) ? state.position : 0));
      const safeRate = Number.isFinite(state.playbackRate) && state.playbackRate > 0 ? state.playbackRate : 1;
      session.setPositionState({
        duration: state.duration,
        playbackRate: safeRate,
        position: safePosition,
      });
    }
    return true;
  } catch {
    return false;
  }
}

export type PipOutcome = "entered" | "exited" | "unsupported" | "error";

export function supportsPictureInPicture(video?: HTMLVideoElement | null, doc?: Document): boolean {
  const targetDoc = doc ?? (typeof document !== "undefined" ? document : undefined);
  if (!targetDoc || !targetDoc.pictureInPictureEnabled) return false;
  if (!video) return true;
  return !video.disablePictureInPicture && typeof video.requestPictureInPicture === "function";
}

export async function togglePictureInPicture(video: HTMLVideoElement | null, doc?: Document): Promise<PipOutcome> {
  const targetDoc = doc ?? (typeof document !== "undefined" ? document : undefined);
  if (!targetDoc || !targetDoc.pictureInPictureEnabled || !video || video.disablePictureInPicture) {
    return "unsupported";
  }
  try {
    if (targetDoc.pictureInPictureElement) {
      await targetDoc.exitPictureInPicture();
      return "exited";
    }
    if (typeof video.requestPictureInPicture !== "function") return "unsupported";
    await video.requestPictureInPicture();
    return "entered";
  } catch {
    return "error";
  }
}

export type FullscreenOutcome = "entered" | "exited" | "unsupported" | "error";

export async function toggleFullscreen(element: HTMLElement | null, doc?: Document): Promise<FullscreenOutcome> {
  const targetDoc = doc ?? (typeof document !== "undefined" ? document : undefined);
  if (!targetDoc || !element) return "unsupported";
  try {
    if (targetDoc.fullscreenElement) {
      await targetDoc.exitFullscreen();
      return "exited";
    }
    if (typeof element.requestFullscreen !== "function") return "unsupported";
    await element.requestFullscreen();
    return "entered";
  } catch {
    return "error";
  }
}
