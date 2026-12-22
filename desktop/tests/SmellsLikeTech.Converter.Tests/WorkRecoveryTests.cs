using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Infrastructure.Recovery;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class WorkRecoveryTests : IDisposable
{
    private readonly string tempDir;

    public WorkRecoveryTests()
    {
        tempDir = Path.Combine(Path.GetTempPath(), $"slt-recovery-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
    }

    public void Dispose()
    {
        try { if (Directory.Exists(tempDir)) Directory.Delete(tempDir, recursive: true); } catch { }
    }

    [Fact]
    public void CrashRecovery_PersistsRunningConversionAndRebuildsJobAfterRestart()
    {
        var inputPath = Path.Combine(tempDir, "clip.mp4");
        var outDir = Path.Combine(tempDir, "saida");
        File.WriteAllBytes(inputPath, [0x00, 0x01, 0x02, 0x03]);

        var job = new ConversionJob
        {
            Options = new VideoConvertOptions { OutputFormat = "mp4", TargetHeight = 720, Quality = 50 },
            InputPath = inputPath,
            OutputDirectory = outDir,
            OutputBaseName = "clip-convertido",
        };

        // Simula o app gravando o trabalho ativo e sofrendo queda súbita (sem Complete/ClearAll).
        var beforeCrash = new WorkRecoveryStore(tempDir);
        beforeCrash.RecordConversionJob(job);
        beforeCrash.UpdateProgress(job.Id.ToString("N"), 45, "Convertendo vídeo");

        // Reabre o aplicativo em uma nova instância do store.
        var afterRestart = new WorkRecoveryStore(tempDir);
        var pending = afterRestart.GetPendingEntries();

        Assert.Single(pending);
        Assert.Equal(WorkRecoveryStore.StatusRunning, pending[0].Status);
        Assert.Equal(45, pending[0].ProgressPercent);
        Assert.Equal("Convertendo vídeo", pending[0].StageLabel);

        var rebuilt = WorkRecoveryStore.TryRebuildConversionJob(pending[0], out var reason);
        Assert.Null(reason);
        Assert.NotNull(rebuilt);
        Assert.Equal(inputPath, rebuilt!.InputPath);
        Assert.Equal(outDir, rebuilt.OutputDirectory);
        Assert.Equal("clip-convertido", rebuilt.OutputBaseName);
        var opts = Assert.IsType<VideoConvertOptions>(rebuilt.Options);
        Assert.Equal(720, opts.TargetHeight);
        Assert.Equal(50, opts.Quality);
    }

    [Fact]
    public void PauseForResume_PreservesCheckpointWhenWorkerCancelsDuringClose()
    {
        var store = new WorkRecoveryStore(tempDir);
        store.RecordOperation("cloud-backup", WorkRecoveryStore.KindCloudBackup, "Backup na nuvem SLT Cloud");
        store.UpdateProgress("cloud-backup", 62, "Enviando ao Google Drive");

        var paused = store.MarkAllRunningPausedForResume();
        Assert.Equal(1, paused);

        // Cancelar o worker dispara Complete("cloud-backup"), que NÃO deve apagar um checkpoint pausado.
        store.Complete("cloud-backup");

        var reloaded = new WorkRecoveryStore(tempDir);
        var pending = reloaded.GetPendingEntries();
        Assert.Single(pending);
        Assert.Equal(WorkRecoveryStore.StatusPausedForResume, pending[0].Status);
        Assert.Equal(62, pending[0].ProgressPercent);
    }

    [Fact]
    public void NormalCompletionAndCancelClearJournalCleanly()
    {
        var store = new WorkRecoveryStore(tempDir);
        store.RecordOperation("cloud-sync", WorkRecoveryStore.KindCloudSync, "Sincronização SLT Cloud");
        Assert.Single(store.GetPendingEntries());

        store.Complete("cloud-sync");
        Assert.Empty(store.GetPendingEntries());
        Assert.False(File.Exists(Path.Combine(tempDir, "recovery-journal.json")));
    }

    [Fact]
    public void CorruptJournalOnDiskDoesNotThrowAndReturnsEmpty()
    {
        File.WriteAllText(Path.Combine(tempDir, "recovery-journal.json"), "{ invalid json truncated");
        var store = new WorkRecoveryStore(tempDir);
        Assert.Empty(store.GetPendingEntries());
    }

    [Fact]
    public void MissingInputFileReturnsFriendlyUnavailableReason()
    {
        var entry = new RecoverableWorkEntry
        {
            Id = "abc",
            Kind = WorkRecoveryStore.KindConversion,
            Title = "Converter áudio · sumido.wav",
            Status = WorkRecoveryStore.StatusRunning,
            StartedAtUtc = DateTimeOffset.UtcNow.ToString("O"),
            Operation = "audio.convert",
            OptionsJson = JobOptionsJson.Serialize(new AudioConvertOptions { OutputFormat = "mp3" }),
            InputPath = Path.Combine(tempDir, "nao-existe.wav"),
            OutputDirectory = tempDir,
        };

        var rebuilt = WorkRecoveryStore.TryRebuildConversionJob(entry, out var reason);
        Assert.Null(rebuilt);
        Assert.Contains("não foi encontrado", reason, StringComparison.OrdinalIgnoreCase);
    }
}
