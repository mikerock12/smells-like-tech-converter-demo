using System.Text.Json;
using System.Text.Json.Serialization;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;

namespace SmellsLikeTech.Converter.Infrastructure.Recovery;

/// <summary>
/// Registro persistido de um processo em execução ou pausado propositalmente para continuar depois.
/// Permite distinguir fechamento abrupto (queda de energia, tela azul, encerramento forçado:
/// <c>Status == "running"</c>) de interrupção controlada pelo usuário (<c>Status == "paused_for_resume"</c>).
/// </summary>
public sealed record RecoverableWorkEntry
{
    public required string Id { get; init; }
    public required string Kind { get; init; }
    public required string Title { get; init; }
    public required string Status { get; init; }
    public required string StartedAtUtc { get; init; }
    public int? ProgressPercent { get; init; }
    public string? StageLabel { get; init; }
    public string? Operation { get; init; }
    public string? OptionsJson { get; init; }
    public string? InputPath { get; init; }
    public List<string>? ExtraInputPaths { get; init; }
    public string? OutputDirectory { get; init; }
    public string? OutputBaseName { get; init; }
    public string? InputText { get; init; }
}

internal sealed record WorkRecoveryJournal
{
    public int SchemaVersion { get; init; } = 1;
    public List<RecoverableWorkEntry> Entries { get; init; } = [];
}

/// <summary>
/// Diário atômico (<c>recovery-journal.json</c>) de trabalhos em andamento ou pausados para retomada.
/// Gravado por escrita temporária + substituição atômica para sobreviver a quedas de energia.
/// </summary>
public sealed class WorkRecoveryStore
{
    public const string KindConversion = "conversion";
    public const string KindCloudSync = "cloud_sync";
    public const string KindCloudBackup = "cloud_backup";

    public const string StatusRunning = "running";
    public const string StatusPausedForResume = "paused_for_resume";

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    private readonly string journalPath;
    private readonly object gate = new();
    private readonly List<RecoverableWorkEntry> entries;

    public WorkRecoveryStore(string rootDirectory)
    {
        Directory.CreateDirectory(rootDirectory);
        journalPath = Path.Combine(rootDirectory, "recovery-journal.json");
        entries = LoadFromDisk();
    }

    /// <summary>Registra um job da fila universal como em execução para recuperação em caso de fechamento abrupto.</summary>
    public void RecordConversionJob(ConversionJob job)
    {
        var title = FormatConversionTitle(job.Operation, job.DisplayName);
        var entry = new RecoverableWorkEntry
        {
            Id = job.Id.ToString("N"),
            Kind = KindConversion,
            Title = title,
            Status = StatusRunning,
            StartedAtUtc = DateTimeOffset.UtcNow.ToString("O"),
            ProgressPercent = 0,
            StageLabel = "Na fila",
            Operation = job.Operation,
            OptionsJson = JobOptionsJson.Serialize(job.Options),
            InputPath = job.InputPath,
            ExtraInputPaths = job.ExtraInputPaths.Count > 0 ? [.. job.ExtraInputPaths] : null,
            OutputDirectory = job.OutputDirectory,
            OutputBaseName = job.OutputBaseName,
            InputText = job.InputText,
        };

        lock (gate)
        {
            UpsertLocked(entry);
            SaveLocked();
        }
    }

    /// <summary>Registra uma operação em segundo plano (como sincronização ou backup SLT Cloud).</summary>
    public void RecordOperation(string id, string kind, string title)
    {
        var entry = new RecoverableWorkEntry
        {
            Id = id,
            Kind = kind,
            Title = title,
            Status = StatusRunning,
            StartedAtUtc = DateTimeOffset.UtcNow.ToString("O"),
            ProgressPercent = 0,
        };

        lock (gate)
        {
            UpsertLocked(entry);
            SaveLocked();
        }
    }

    /// <summary>
    /// Atualiza progresso e etapa do trabalho no diário (com moderação para evitar escrita excessiva em disco),
    /// preservando o último ponto alcançado em caso de queda súbita.
    /// </summary>
    public void UpdateProgress(string id, int? progressPercent, string? stageLabel)
    {
        lock (gate)
        {
            var idx = entries.FindIndex(e => string.Equals(e.Id, id, StringComparison.Ordinal));
            if (idx < 0) return;

            var current = entries[idx];
            if (string.Equals(current.Status, StatusPausedForResume, StringComparison.Ordinal))
            {
                return;
            }

            var clamped = progressPercent is int p ? Math.Clamp(p, 0, 100) : current.ProgressPercent;
            var stage = string.IsNullOrWhiteSpace(stageLabel) ? current.StageLabel : stageLabel;

            var percentChanged = clamped != current.ProgressPercent
                && (current.ProgressPercent is null || clamped is null || Math.Abs(clamped.Value - current.ProgressPercent.Value) >= 5);
            var stageChanged = !string.Equals(stage, current.StageLabel, StringComparison.Ordinal);

            if (!percentChanged && !stageChanged) return;

            entries[idx] = current with { ProgressPercent = clamped, StageLabel = stage };
            SaveLocked();
        }
    }

    /// <summary>
    /// Remove um trabalho finalizado/cancelado normalmente.
    /// Se o trabalho foi marcado explicitamente como <see cref="StatusPausedForResume"/> antes do encerramento,
    /// o checkpoint é preservado no disco para retomada na próxima abertura.
    /// </summary>
    public void Complete(string id)
    {
        lock (gate)
        {
            var idx = entries.FindIndex(e => string.Equals(e.Id, id, StringComparison.Ordinal));
            if (idx < 0) return;
            if (string.Equals(entries[idx].Status, StatusPausedForResume, StringComparison.Ordinal))
            {
                return;
            }

            entries.RemoveAt(idx);
            SaveLocked();
        }
    }

    /// <summary>
    /// Marca todos os trabalhos atualmente ativos como pausados pelo usuário para continuar depois,
    /// gravando de forma atômica antes de interromper os processos em andamento.
    /// </summary>
    public int MarkAllRunningPausedForResume()
    {
        lock (gate)
        {
            var count = 0;
            for (var i = 0; i < entries.Count; i++)
            {
                if (string.Equals(entries[i].Status, StatusRunning, StringComparison.Ordinal))
                {
                    entries[i] = entries[i] with { Status = StatusPausedForResume };
                    count++;
                }
            }

            if (count > 0)
            {
                SaveLocked();
            }

            return count;
        }
    }

    /// <summary>Descarta todos os registros pendentes e remove o arquivo de recuperação.</summary>
    public void ClearAll()
    {
        lock (gate)
        {
            entries.Clear();
            DeleteFileQuietly();
        }
    }

    /// <summary>Remove um registro específico (independentemente do estado).</summary>
    public void Remove(string id)
    {
        lock (gate)
        {
            var removed = entries.RemoveAll(e => string.Equals(e.Id, id, StringComparison.Ordinal));
            if (removed > 0)
            {
                SaveLocked();
            }
        }
    }

    /// <summary>Retorna todos os trabalhos pendentes registrados no diário.</summary>
    public IReadOnlyList<RecoverableWorkEntry> GetPendingEntries(IReadOnlySet<string>? excludeIds = null)
    {
        lock (gate)
        {
            if (excludeIds is null || excludeIds.Count == 0)
            {
                return [.. entries];
            }

            return [.. entries.Where(e => !excludeIds.Contains(e.Id))];
        }
    }

    /// <summary>Reconstrói um <see cref="ConversionJob"/> pronto para voltar à fila a partir do diário.</summary>
    public static ConversionJob? TryRebuildConversionJob(RecoverableWorkEntry entry, out string? unavailableReason)
    {
        unavailableReason = null;
        if (!string.Equals(entry.Kind, KindConversion, StringComparison.Ordinal) || string.IsNullOrWhiteSpace(entry.OptionsJson))
        {
            unavailableReason = "Os parâmetros da conversão não estavam disponíveis.";
            return null;
        }

        var options = JobOptionsJson.Deserialize(entry.OptionsJson);
        if (options is null)
        {
            unavailableReason = "Não foi possível ler as opções da conversão salva.";
            return null;
        }

        if (entry.InputPath is null && string.IsNullOrEmpty(entry.InputText))
        {
            unavailableReason = "A entrada original do trabalho não estava disponível.";
            return null;
        }

        if (entry.InputPath is not null && !File.Exists(entry.InputPath))
        {
            unavailableReason = $"O arquivo original não foi encontrado em “{entry.InputPath}”.";
            return null;
        }

        var extras = entry.ExtraInputPaths ?? [];
        foreach (var extra in extras)
        {
            if (!File.Exists(extra))
            {
                unavailableReason = $"Um dos arquivos do lote não foi encontrado em “{extra}”.";
                return null;
            }
        }

        if (string.IsNullOrWhiteSpace(entry.OutputDirectory))
        {
            unavailableReason = "A pasta de saída não estava configurada.";
            return null;
        }

        return new ConversionJob
        {
            Options = options,
            InputPath = entry.InputPath,
            ExtraInputPaths = extras,
            InputText = entry.InputText,
            OutputDirectory = entry.OutputDirectory,
            OutputBaseName = entry.OutputBaseName,
        };
    }

    /// <summary>Monta uma descrição legível de um ou mais trabalhos para os avisos de recuperação e fechamento.</summary>
    public static string DescribeEntries(IReadOnlyList<RecoverableWorkEntry> items)
    {
        if (items.Count == 0) return string.Empty;
        if (items.Count == 1)
        {
            var item = items[0];
            var progress = item.ProgressPercent is int p and > 0 and < 100
                ? $" ({p}%{(string.IsNullOrWhiteSpace(item.StageLabel) ? "" : $" · {item.StageLabel}")})"
                : "";
            return $"{item.Title}{progress}";
        }

        var preview = string.Join(", ", items.Take(2).Select(i => i.Title));
        var extra = items.Count > 2 ? $" e mais {items.Count - 2}" : "";
        return $"{items.Count} processos ({preview}{extra})";
    }

    public static string FormatConversionTitle(string operation, string displayName)
    {
        var label = operation switch
        {
            OperationIds.ImageConvert => "Converter imagem",
            OperationIds.ImageProjectRender => "Exportar estúdio de imagem",
            OperationIds.VideoConvert => "Converter vídeo",
            OperationIds.VideoExtractAudio => "Extrair áudio do vídeo",
            OperationIds.VideoToGif => "Vídeo para GIF",
            OperationIds.VideoToFrames => "Vídeo para imagens",
            OperationIds.AudioConvert => "Converter áudio",
            OperationIds.AudioNormalize => "Igualar o volume",
            OperationIds.VideoDub => "Dublar",
            OperationIds.SpeechTranscribe => "Transcrever áudio/vídeo",
            OperationIds.SpeechSynthesize => "Narrar texto",
            OperationIds.PdfToDocument => "PDF para documento",
            OperationIds.PdfToImage => "PDF para imagens",
            OperationIds.OcrImageToText => "OCR de imagem",
            OperationIds.PdfMerge => "Juntar PDFs",
            OperationIds.PdfSplit => "Dividir PDF",
            OperationIds.ImageToPdf => "Imagens para PDF",
            OperationIds.StudioExport => "Exportar estúdio de vídeo",
            OperationIds.MusicSeparate => "Separar faixas musicais",
            OperationIds.MusicStemsPackage => "Exportar pacote de faixas",
            OperationIds.VideoVoice => "Separar voz do vídeo",
            OperationIds.AudioRestore => "Restaurar áudio",
            _ => "Conversão",
        };
        return string.IsNullOrWhiteSpace(displayName) ? label : $"{label} · {displayName}";
    }

    private void UpsertLocked(RecoverableWorkEntry entry)
    {
        var idx = entries.FindIndex(e => string.Equals(e.Id, entry.Id, StringComparison.Ordinal));
        if (idx >= 0) entries[idx] = entry;
        else entries.Add(entry);
    }

    private List<RecoverableWorkEntry> LoadFromDisk()
    {
        try
        {
            if (!File.Exists(journalPath)) return [];
            var raw = File.ReadAllText(journalPath);
            var parsed = JsonSerializer.Deserialize<WorkRecoveryJournal>(raw, JsonOptions);
            return parsed?.Entries is { Count: > 0 } list ? [.. list] : [];
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
        {
            return [];
        }
    }

    private void SaveLocked()
    {
        try
        {
            if (entries.Count == 0)
            {
                DeleteFileQuietly();
                return;
            }

            var directory = Path.GetDirectoryName(journalPath);
            if (!string.IsNullOrEmpty(directory))
            {
                Directory.CreateDirectory(directory);
            }

            var tempPath = $"{journalPath}.{Guid.NewGuid():N}.tmp";
            var payload = JsonSerializer.Serialize(new WorkRecoveryJournal { Entries = [.. entries] }, JsonOptions);
            File.WriteAllText(tempPath, payload);
            File.Move(tempPath, journalPath, overwrite: true);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // Não interrompe a conversão se o disco estiver temporariamente indisponível.
        }
    }

    private void DeleteFileQuietly()
    {
        try
        {
            if (File.Exists(journalPath)) File.Delete(journalPath);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // Ignora arquivo bloqueado temporariamente.
        }
    }
}
