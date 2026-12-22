using System.Text.Json;
using SmellsLikeTech.Converter.Infrastructure.Execution;

namespace SmellsLikeTech.Converter.Engine.FFmpeg;

/// <summary>Uma trilha de legenda dentro do contêiner. <see cref="Text"/> é falso para PGS e VobSub (imagens).</summary>
public sealed record EmbeddedSubtitle(int Order, string Codec, string? Language, string? Title, bool Text);

/// <summary>
/// Lista e extrai legendas embutidas pelo FFmpeg do Converter. Só as trilhas de texto viram
/// arquivo (ASS continua ASS, as demais saem em SRT); o arquivo original não é alterado.
/// </summary>
public sealed class EmbeddedSubtitles(Func<FfmpegOptions> optionsAccessor, ProcessRunner processRunner)
{
    private static readonly string[] TextCodecs = ["subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text", "ttml", "microdvd", "subviewer", "jacosub", "realtext", "sami", "stl", "mpl2", "pjs", "vplayer"];
    private const long MaxOutputBytes = 4 * 1024 * 1024;

    public async Task<IReadOnlyList<EmbeddedSubtitle>> ListAsync(string path, CancellationToken cancellationToken)
    {
        var result = await processRunner.RunAsync(new CommandSpec(optionsAccessor().FfprobePath,
            ["-hide_banner", "-v", "error", "-print_format", "json", "-select_streams", "s", "-show_streams",
             "-show_entries", "stream=index,codec_name:stream_tags=language,title", "-protocol_whitelist", "file", path]),
            Path.GetDirectoryName(path) ?? Path.GetTempPath(), Path.GetTempPath(), cancellationToken: cancellationToken);
        if (result.ExitCode != 0) return [];
        using var document = JsonDocument.Parse(result.StandardOutput);
        if (!document.RootElement.TryGetProperty("streams", out var streams)) return [];
        var list = new List<EmbeddedSubtitle>();
        foreach (var stream in streams.EnumerateArray())
        {
            var codec = stream.TryGetProperty("codec_name", out var name) ? name.GetString() ?? "" : "";
            string? Tag(string key) => stream.TryGetProperty("tags", out var tags) && tags.TryGetProperty(key, out var value) ? value.GetString() : null;
            list.Add(new EmbeddedSubtitle(list.Count, codec, Tag("language"), Tag("title"), TextCodecs.Contains(codec, StringComparer.OrdinalIgnoreCase)));
        }
        return list;
    }

    /// <summary>Extrai a trilha de texto <paramref name="track"/> e devolve os bytes (UTF-8).</summary>
    public async Task<byte[]> ExtractAsync(string path, EmbeddedSubtitle track, string temporaryDirectory, CancellationToken cancellationToken)
    {
        if (!track.Text) throw new InvalidOperationException("Legendas em imagem (PGS/VobSub) não viram texto sem OCR.");
        var ass = track.Codec is "ass" or "ssa";
        Directory.CreateDirectory(temporaryDirectory);
        var output = Path.Combine(temporaryDirectory, $"legenda-{Guid.NewGuid():N}.{(ass ? "ass" : "srt")}");
        try
        {
            var result = await processRunner.RunAsync(new CommandSpec(optionsAccessor().FfmpegPath,
                ["-hide_banner", "-nostdin", "-v", "error", "-protocol_whitelist", "file", "-i", path,
                 "-map", $"0:s:{track.Order}", "-c:s", ass ? "ass" : "srt", "-f", ass ? "ass" : "srt", "-y", output]),
                temporaryDirectory, temporaryDirectory, cancellationToken: cancellationToken);
            var info = new FileInfo(output);
            if (result.ExitCode != 0 || !info.Exists || info.Length == 0)
                throw new InvalidDataException("O FFmpeg não conseguiu extrair esta legenda.");
            if (info.Length > MaxOutputBytes) throw new InvalidDataException("Legendas externas têm limite de 4 MiB por trilha.");
            return await File.ReadAllBytesAsync(output, cancellationToken);
        }
        finally { try { File.Delete(output); } catch (IOException) { } }
    }
}
