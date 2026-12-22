using System.Text;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using SmellsLikeTech.Converter.Infrastructure.Hardware;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Legendas embutidas num MKV real: listadas, extraídas pelo FFmpeg e lidas pelo núcleo Rust.</summary>
public sealed class EmbeddedSubtitlesTests : IDisposable
{
    private readonly string? ffmpeg = ExecutableGuard.Locate("ffmpeg");
    private readonly string? ffprobe = ExecutableGuard.Locate("ffprobe");
    private readonly string root = Path.Combine(Path.GetTempPath(), "slt-legendas-" + Guid.NewGuid().ToString("N"));

    public void Dispose()
    {
        try { Directory.Delete(root, true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }

    [Fact]
    public async Task Lists_And_Extracts_Text_Tracks_Without_Touching_The_Original()
    {
        if (ffmpeg is null || ffprobe is null) return;
        Directory.CreateDirectory(root);
        var srt = Path.Combine(root, "a.srt");
        var ass = Path.Combine(root, "b.ass");
        await File.WriteAllTextAsync(srt, "1\n00:00:00,500 --> 00:00:01,500\nOlá ação\n", new UTF8Encoding(false));
        await File.WriteAllTextAsync(ass, "[Script Info]\nScriptType: v4.00+\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\nStyle: Default,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,10,1\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.00,0:00:01.80,Default,,0,0,0,,{\\b1}dois{\\b0}\\Nlinhas\n", new UTF8Encoding(false));
        var video = Path.Combine(root, "filme.mkv");
        var runner = new ProcessRunner();
        var made = await runner.RunAsync(new CommandSpec(ffmpeg, ["-hide_banner", "-v", "error", "-f", "lavfi", "-i", "color=c=black:s=64x64:d=2",
            "-i", srt, "-i", ass, "-map", "0:v", "-map", "1:s", "-map", "2:s", "-c:v", "mpeg4", "-c:s:0", "srt", "-c:s:1", "ass",
            "-metadata:s:s:0", "language=por", "-metadata:s:s:1", "title=Karaokê", "-y", video]), root, root);
        Assert.Equal(0, made.ExitCode);
        var before = await File.ReadAllBytesAsync(video);

        var options = FfmpegOptions.Resolve(ffmpeg, ffprobe, [], HardwareAcceleration.Cpu);
        var subtitles = new EmbeddedSubtitles(() => options, runner);
        var tracks = await subtitles.ListAsync(video, CancellationToken.None);
        Assert.Equal(2, tracks.Count);
        Assert.Equal(("subrip", "por", true), (tracks[0].Codec, tracks[0].Language, tracks[0].Text));
        Assert.Equal(("ass", "Karaokê"), (tracks[1].Codec, tracks[1].Title));

        var first = PlayerSubtitles.Read("1", await subtitles.ExtractAsync(video, tracks[0], Path.Combine(root, "tmp"), CancellationToken.None));
        Assert.Equal([new SubtitleCue(500_000, 1_500_000, "Olá ação")], first.Cues);
        var second = PlayerSubtitles.Read("2", await subtitles.ExtractAsync(video, tracks[1], Path.Combine(root, "tmp"), CancellationToken.None));
        Assert.Equal(PlayerSubtitles.Ass, second.Format);
        Assert.Equal([new SubtitleCue(1_000_000, 1_800_000, "dois\nlinhas")], second.Cues);
        Assert.Equal(before, await File.ReadAllBytesAsync(video));
        Assert.Empty(Directory.GetFiles(Path.Combine(root, "tmp")));
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            subtitles.ExtractAsync(video, tracks[0] with { Codec = "hdmv_pgs_subtitle", Text = false }, root, CancellationToken.None));
    }
}
