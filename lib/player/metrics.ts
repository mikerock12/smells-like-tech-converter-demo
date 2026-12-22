export type PlayerMetrics = {
  openUs?: number;
  lastSeekUs?: number;
  droppedFrames: number;
  bufferedBytes: number;
  estimatedMemoryBytes: number;
};

export class LocalPlayerMetrics {
  private opened = 0;
  private sought = 0;
  private values: PlayerMetrics = { droppedFrames: 0, bufferedBytes: 0, estimatedMemoryBytes: 0 };

  beginOpen() { this.opened = performance.now(); this.values = { droppedFrames: 0, bufferedBytes: 0, estimatedMemoryBytes: 0 }; }
  finishOpen() { if (this.opened) { this.values.openUs = Math.round((performance.now() - this.opened) * 1000); this.opened = 0; } }
  beginSeek() { this.sought = performance.now(); }
  finishSeek() { if (this.sought) { this.values.lastSeekUs = Math.round((performance.now() - this.sought) * 1000); this.sought = 0; } }
  update(values: Partial<PlayerMetrics>) {
    for (const key of ["droppedFrames", "bufferedBytes", "estimatedMemoryBytes"] as const) {
      const value = values[key];
      if (value !== undefined && Number.isSafeInteger(value) && value >= 0) this.values[key] = value;
    }
  }
  snapshot(): Readonly<PlayerMetrics> { return { ...this.values }; }
  diagnostic() {
    const { openUs, lastSeekUs, droppedFrames, bufferedBytes, estimatedMemoryBytes } = this.values;
    return {
      schema: "slt.player.diagnostics.v1",
      generated_at: new Date().toISOString(),
      metrics: { open_us: openUs ?? null, last_seek_us: lastSeekUs ?? null, dropped_frames: droppedFrames, buffered_bytes: bufferedBytes, estimated_memory_bytes: estimatedMemoryBytes },
      note: "Métricas locais; sem nome, caminho, URL, conteúdo ou telemetria.",
    };
  }
}
