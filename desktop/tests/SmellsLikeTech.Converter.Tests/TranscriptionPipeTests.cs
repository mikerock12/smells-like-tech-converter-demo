using SmellsLikeTech.Converter.Desktop.Services;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>O Player avulso pede a transcrição ao aplicativo completo, dono da VPS ou do Colab.</summary>
public sealed class TranscriptionPipeTests
{
    private static readonly TranscriptionPipe.Machine Colab = new("Colab", true, true, true, "Tesla T4");
    private static string NewName() => $"SmellsLikeTechConverter.Teste.{Guid.NewGuid():N}";

    private sealed class Seen : IProgress<(string? Text, double? Percent)>
    {
        public List<(string? Text, double? Percent)> Items { get; } = [];
        public void Report((string? Text, double? Percent) value) { lock (Items) Items.Add(value); }
    }

    [Fact]
    public async Task Player_ReceivesProgressAndTheSubtitle()
    {
        using var stop = new CancellationTokenSource();
        var name = NewName();
        TranscriptionPipe.Request? asked = null;
        var app = TranscriptionPipe.ListenAsync(() => Colab, async (request, progress, token) =>
        {
            asked = request;
            progress.Report(("Colab: transcrevendo", 0.5));
            // O estado continua respondendo com um trabalho em andamento.
            Assert.Equal(Colab, await TranscriptionPipe.StatusAsync(token, name));
            return "1\n00:00:00,000 --> 00:00:01,000\nOlá, coração\n";
        }, stop.Token, name);
        var seen = new Seen();
        var srt = await TranscriptionPipe.RunAsync(@"C:\Vídeos\férias.mp4", "large", "pt", seen, default, name);
        Assert.Equal("1\n00:00:00,000 --> 00:00:01,000\nOlá, coração\n", srt);
        Assert.Equal(new TranscriptionPipe.Request("transcrever", @"C:\Vídeos\férias.mp4", "large", "pt"), asked);
        Assert.Contains(("Colab: transcrevendo", 0.5), seen.Items);
        await stop.CancelAsync();
        await app.WaitAsync(TimeSpan.FromSeconds(5));
    }

    [Fact]
    public async Task Cancel_OrClosing_StopsTheWorkInTheApp()
    {
        using var stop = new CancellationTokenSource();
        using var player = new CancellationTokenSource();
        var name = NewName();
        var (started, stopped) = (new TaskCompletionSource(), new TaskCompletionSource());
        var app = TranscriptionPipe.ListenAsync(() => Colab, async (_, _, token) =>
        {
            started.SetResult();
            try { await Task.Delay(Timeout.Infinite, token); }
            finally { stopped.SetResult(); }
            return "";
        }, stop.Token, name);
        var run = TranscriptionPipe.RunAsync("a", "tiny", "pt", new Seen(), player.Token, name);
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        await player.CancelAsync();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => run);
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(5));
        await stop.CancelAsync();
        await app.WaitAsync(TimeSpan.FromSeconds(5));
    }

    [Fact]
    public async Task ErrorsAndClosedApp_AreExplained()
    {
        Assert.Null(await TranscriptionPipe.StatusAsync(default, NewName()));
        await Assert.ThrowsAsync<InvalidOperationException>(() => TranscriptionPipe.RunAsync("a", "tiny", "pt", new Seen(), default, NewName()));
        using var stop = new CancellationTokenSource();
        var name = NewName();
        var app = TranscriptionPipe.ListenAsync(() => null, (_, _, _) => throw new InvalidOperationException("Ligue a máquina."), stop.Token, name);
        Assert.Null(await TranscriptionPipe.StatusAsync(default, name));
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => TranscriptionPipe.RunAsync("a", "tiny", "pt", new Seen(), default, name));
        Assert.Equal("Ligue a máquina.", error.Message);
        await stop.CancelAsync();
        await app.WaitAsync(TimeSpan.FromSeconds(5));
    }
}
