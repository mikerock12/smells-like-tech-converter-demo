using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Options;

namespace SmellsLikeTech.Converter.Engine.FFmpeg;

/// <summary>
/// Volume igual entre músicas: mede em LUFS, aplica um ganho só na música inteira e segura os
/// picos que passariam do teto. As mesmas contas estão em slt_motor.py (converter).
/// </summary>
public static partial class LoudnessPlan
{
    public const double MaximumGain = 20;
    /// <summary>Quantas vezes o volume é conferido quando o limitador age.</summary>
    public const int LimiterMeasures = 3;
    private static readonly CultureInfo Invariant = CultureInfo.InvariantCulture;

    [GeneratedRegex("""\{[^{}]*"input_i"[^{}]*\}""")]
    private static partial Regex Report();

    /// <summary>O resumo do loudnorm: volume e pico real. Null no silêncio.</summary>
    public static (double Loudness, double Peak)? Read(string log)
    {
        var found = Report().Matches(log);
        if (found.Count == 0) throw new ConversionException("loudness_failed", "O volume desta música não pôde ser medido.");
        using var json = JsonDocument.Parse(found[^1].Value);
        double Number(string name) => double.TryParse(json.RootElement.GetProperty(name).GetString(), NumberStyles.Float, Invariant, out var n) ? n : double.NegativeInfinity;
        var (loudness, peak) = (Number("input_i"), Number("input_tp"));
        return double.IsFinite(loudness) && loudness > -70 ? (loudness, peak) : null;
    }

    public static double Gain(double loudness, double target) => Math.Min(MaximumGain, target - loudness);

    public static bool NeedsLimiter(double gain, double peak) => peak + gain > AudioNormalizeOptions.Ceiling;

    /// <summary>O ganho que falta depois de medir com o limitador, pelo que rendeu cada dB acima do teto.</summary>
    public static double Complete(double gain, double loudness, double peak, double after, double target)
    {
        var aboveCeiling = Math.Max(gain - (AudioNormalizeOptions.Ceiling - peak), 0.01);
        var kept = Math.Clamp(1 - (loudness + gain - after) / aboveCeiling, 1.0 / 3, 1);
        return Math.Min(MaximumGain, gain + (target - after) / kept);
    }

    public static string Filter(double gain, double peak, int sampleRate)
    {
        var volume = $"volume={gain.ToString("0.00", Invariant)}dB";
        if (!NeedsLimiter(gain, peak)) return volume;
        var limit = Math.Pow(10, AudioNormalizeOptions.Ceiling / 20).ToString("0.0000", Invariant);
        return $"{volume},aresample=176400,alimiter=limit={limit}:attack=5:release=80:level=disabled:latency=1,aresample={sampleRate}";
    }

    /// <summary>O formato de saída: o da própria música, ou o escolhido. WMA vira M4A, porque não é gravado.</summary>
    public static string Extension(AudioNormalizeOptions options, string inputPath)
    {
        if (options.OutputFormat != "original") return options.OutputFormat;
        var own = Path.GetExtension(inputPath).TrimStart('.').ToLowerInvariant();
        return FormatCatalog.AudioOutputFormats.Contains(own) ? own : "m4a";
    }

    /// <summary>Um degrau acima da taxa do original, para a nova gravação não perder qualidade.</summary>
    public static IEnumerable<string> Encoding(string extension, AudioStreamInfo? stream, long? fileBitrate)
    {
        var deep = stream?.BitDepth is > 16 || stream?.Codec is "pcm_s24le" or "pcm_s32le" or "pcm_f32le";
        var source = (stream?.BitrateBps ?? fileBitrate ?? 256_000) / 1000.0;
        var lossy = AudioAllowlist.Bitrates.Where(b => b >= 128).FirstOrDefault(b => b >= source * 1.15, 320);
        var lossless = extension == "m4a" && stream?.Codec == "alac";
        return extension switch
        {
            "mp3" => ["-c:a", "libmp3lame", "-b:a", $"{lossy}k", "-id3v2_version", "3"],
            "m4a" when lossless => ["-c:a", "alac"],
            "aac" or "m4a" => ["-c:a", "aac", "-b:a", $"{lossy}k"],
            "ogg" => ["-c:a", "libvorbis", "-b:a", $"{lossy}k"],
            "opus" => ["-c:a", "libopus", "-b:a", $"{lossy}k", "-vbr", "on"],
            "flac" => ["-c:a", "flac", "-sample_fmt", deep ? "s32" : "s16"],
            _ => ["-c:a", deep ? "pcm_s24le" : "pcm_s16le"],
        };
    }
}
