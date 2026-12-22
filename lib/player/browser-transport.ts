import type { PlayerWasm } from "./native";

export const sessionOp = { open: 1, close: 2, ready: 3, playing: 4, paused: 5, buffering: 6, clock: 7,
  ended: 8, failed: 9, seek: 10, seeked: 11, rejected: 12, expired: 13 } as const;

function micros(seconds: number) {
  return BigInt(Number.isFinite(seconds) ? Math.min(Number.MAX_SAFE_INTEGER, Math.max(-1, Math.round(seconds * 1e6))) : -1);
}

export class BrowserTransport {
  private readonly handle: number;
  private readonly generation: number;
  private timer: ReturnType<typeof setTimeout> | undefined;

  constructor(private readonly engine: PlayerWasm, private readonly media: HTMLMediaElement, private readonly seekError: () => void) {
    this.handle = engine.slt_player_session_new();
    if (!this.handle) throw new Error("Não foi possível iniciar a sessão do Player.");
    this.generation = this.command(sessionOp.open, BigInt(0), 0);
    this.command(sessionOp.ready, micros(media.duration));
  }

  private command(operation: number, value = BigInt(0), generation = this.generation) {
    return Number(this.engine.slt_player_session_command(this.handle, operation, generation, value));
  }

  observe(operation: number, position = 0) {
    return this.command(operation, micros(position)) === 0;
  }

  seek(seconds: number) {
    if (!Number.isFinite(seconds)) return;
    const target = this.command(sessionOp.seek, micros(seconds));
    if (target >= 0) this.dispatch(target);
  }

  seeked() {
    clearTimeout(this.timer);
    const target = this.command(sessionOp.seeked, micros(this.media.currentTime));
    if (target >= 0) this.dispatch(target);
  }

  private dispatch(target: number) {
    try {
      this.media.currentTime = target / 1e6;
      this.timer = setTimeout(() => {
        if (this.observe(sessionOp.expired, this.media.currentTime)) this.seekError();
      }, 2500);
    } catch {
      this.observe(sessionOp.rejected, this.media.currentTime);
      this.seekError();
    }
  }

  close() {
    clearTimeout(this.timer);
    this.command(sessionOp.close);
    this.engine.slt_player_session_drop(this.handle);
  }
}
