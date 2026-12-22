using System.Diagnostics;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Métricas voláteis do Player, sem nome de mídia, rede ou telemetria.</summary>
public sealed class PlayerLocalMetrics
{
    private readonly Stopwatch opening = new();
    private readonly Stopwatch seeking = new();
    public long? OpenUs { get; private set; }
    public long? LastSeekUs { get; private set; }
    public ulong DroppedFrames { get; private set; }
    public bool DroppedFramesKnown { get; private set; }
    public ulong BufferedBytes { get; private set; }
    public ulong EstimatedMemoryBytes { get; private set; }

    public void BeginOpen() { opening.Restart(); OpenUs = null; DroppedFrames = BufferedBytes = EstimatedMemoryBytes = 0; }
    public void FinishOpen() { if (opening.IsRunning) OpenUs = opening.ElapsedTicks * 1_000_000 / Stopwatch.Frequency; opening.Reset(); }
    public void BeginSeek() => seeking.Restart();
    public void FinishSeek() { if (seeking.IsRunning) LastSeekUs = seeking.ElapsedTicks * 1_000_000 / Stopwatch.Frequency; seeking.Reset(); }
    public void Update(ulong dropped, ulong buffered, ulong memory, bool droppedKnown = true) =>
        (DroppedFrames, BufferedBytes, EstimatedMemoryBytes, DroppedFramesKnown) = (dropped, buffered, memory, droppedKnown);

    public string Diagnostic() => JsonSerializer.Serialize(new
    {
        schema = "slt.player.diagnostics.v1",
        generated_at = DateTimeOffset.UtcNow,
        metrics = new
        {
            open_us = OpenUs,
            last_seek_us = LastSeekUs,
            dropped_frames = DroppedFramesKnown ? (ulong?)DroppedFrames : null,
            buffered_bytes = BufferedBytes,
            estimated_memory_bytes = EstimatedMemoryBytes,
        },
        note = "Métricas locais; sem nome, caminho, URL, conteúdo ou telemetria.",
    });
}
