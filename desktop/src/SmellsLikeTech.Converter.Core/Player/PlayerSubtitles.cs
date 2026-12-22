using System.Buffers.Binary;
using System.Text;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Uma fala da legenda, com tempos em microssegundos.</summary>
public sealed record SubtitleCue(long Start, long End, string Text);

/// <summary>Ajuste de uma trilha: atraso em microssegundos e escala dos tempos (1 = sem mudança).</summary>
public readonly record struct SubtitleTiming(long OffsetUs, double Scale)
{
    public static SubtitleTiming None => new(0, 1);
    public long Apply(long sourceUs) => (long)Math.Round(sourceUs * Scale) + OffsetUs;
    public long Revert(long shownUs) => (long)Math.Round((shownUs - OffsetUs) / Scale);
}

/// <summary>
/// Legendas pelo núcleo Rust (`subtitles.rs`): leitura de SRT, WebVTT, ASS/SSA e TTML em UTF-8,
/// UTF-16 com BOM ou numa codificação legada, e escrita em SRT, WebVTT ou ASS. As regras de edição
/// (dividir, unir, conferir tempos) são as mesmas da web.
/// </summary>
public static class PlayerSubtitles
{
    public const byte Srt = 1, Vtt = 2, Ass = 3, Ttml = 4;
    public const int MaxBytes = 4 * 1024 * 1024;
    public const int MaxCues = 12_000;
    public const int MaxCueText = 16_384;
    public const long MaxTimeUs = 3_600_000_000_000 - 1000;
    private const uint ParseOp = 15, WriteOp = 16;
    private static readonly UTF8Encoding Utf8 = new(false, true);

    public sealed record Track(string Name, byte Format, IReadOnlyList<SubtitleCue> Cues);

    /// <summary>Lê uma trilha. <paramref name="encoding"/> 0 aceita UTF-8 e UTF-16 com BOM.</summary>
    public static Track Read(string name, byte[] bytes, int encoding = 0)
    {
        if (bytes.Length > MaxBytes) throw new InvalidDataException("Legendas externas têm limite de 4 MiB por trilha.");
        var output = PlayerTextTools.RunBytes(ParseOp, bytes, [checked((byte)encoding)]);
        if (output[0] == PlayerTextTools.Limit) throw new InvalidDataException("A trilha ultrapassa 12.000 legendas.");
        if (output[0] != PlayerTextTools.Ok) throw new InvalidDataException("Nenhuma legenda SRT, WebVTT, ASS ou TTML válida nesta codificação.");
        var count = BinaryPrimitives.ReadInt32LittleEndian(output.AsSpan(2));
        var cues = new List<SubtitleCue>(count);
        var at = 6;
        for (var i = 0; i < count; i++)
        {
            var start = checked((long)BinaryPrimitives.ReadUInt64LittleEndian(output.AsSpan(at)));
            var end = checked((long)BinaryPrimitives.ReadUInt64LittleEndian(output.AsSpan(at + 8)));
            var length = BinaryPrimitives.ReadInt32LittleEndian(output.AsSpan(at + 16));
            cues.Add(new SubtitleCue(start, end, Utf8.GetString(output, at + 20, length)));
            at += 20 + length;
        }
        if (cues.Count == 0) throw new InvalidDataException("Nenhuma legenda SRT, WebVTT, ASS ou TTML válida nesta codificação.");
        return new Track(name, output[1], cues);
    }

    /// <summary>
    /// Escreve as legendas com o ajuste aplicado. Trechos que o atraso deixa antes do zero são
    /// cortados; o ASS recusa texto com chaves, que ele leria como marcação.
    /// </summary>
    public static string Write(IEnumerable<SubtitleCue> cues, SubtitleTiming timing, byte format)
    {
        var shifted = Adjusted(cues, timing).Where(cue => cue.End > 0).Select(cue => cue with { Start = Math.Max(0, cue.Start) }).ToList();
        if (shifted.Count == 0) throw new InvalidDataException("O ajuste de tempo deixou a trilha sem trechos exportáveis.");
        using var blob = new MemoryStream();
        Span<byte> word = stackalloc byte[8];
        BinaryPrimitives.WriteInt32LittleEndian(word, shifted.Count);
        blob.Write(word[..4]);
        foreach (var cue in shifted)
        {
            BinaryPrimitives.WriteInt64LittleEndian(word, cue.Start);
            blob.Write(word);
            BinaryPrimitives.WriteInt64LittleEndian(word, cue.End);
            blob.Write(word);
            var text = Utf8.GetBytes(cue.Text);
            BinaryPrimitives.WriteInt32LittleEndian(word, text.Length);
            blob.Write(word[..4]);
            blob.Write(text);
        }
        var output = PlayerTextTools.RunBytes(WriteOp, blob.ToArray(), [format]);
        if (output[0] == PlayerTextTools.Ok) return Utf8.GetString(output, 1, output.Length - 1);
        throw new InvalidDataException(format == Ass
            ? "O ASS não representa este texto: retire as chaves { } ou exporte em SRT ou VTT."
            : "Informe texto para o trecho, sem linhas em branco entre as falas.");
    }

    public static IEnumerable<SubtitleCue> Adjusted(IEnumerable<SubtitleCue> cues, SubtitleTiming timing) =>
        cues.Select(cue => cue with { Start = timing.Apply(cue.Start), End = timing.Apply(cue.End) });

    /// <summary>Falas visíveis no instante (tempo da mídia), no máximo seis.</summary>
    public static IReadOnlyList<SubtitleCue> Active(IReadOnlyList<SubtitleCue> cues, SubtitleTiming timing, long timeUs)
    {
        var source = timing.Revert(timeUs);
        var visible = new List<SubtitleCue>();
        foreach (var cue in cues)
        {
            if (cue.Start > source || visible.Count == 6) break;
            if (cue.End > source) visible.Add(cue);
        }
        return visible;
    }

    private static SubtitleCue Check(SubtitleCue cue)
    {
        if (cue.Start < 0 || cue.End <= cue.Start || cue.End > MaxTimeUs)
            throw new ArgumentException("Informe um início não negativo e um fim depois do início.");
        var text = cue.Text.Replace("\r\n", "\n").Replace('\r', '\n').Trim();
        if (text.Length == 0 || text.Length > MaxCueText || text.Split('\n').Any(line => line.Trim().Length == 0))
            throw new ArgumentException("Informe texto para o trecho, sem linhas em branco entre as falas.");
        return cue with { Text = text };
    }

    /// <summary>
    /// Troca o trecho <paramref name="index"/>. Com <paramref name="splitAtUs"/>, divide no instante e no
    /// cursor do texto: cada parte precisa ficar com texto.
    /// </summary>
    public static (List<SubtitleCue> Cues, int Selected) Change(IReadOnlyList<SubtitleCue> cues, int index, SubtitleCue cue,
        long? splitAtUs = null, int cursor = 0)
    {
        if (index < 0 || index >= cues.Count) throw new ArgumentException("Selecione um trecho da legenda.");
        List<SubtitleCue> parts;
        if (splitAtUs is { } at)
        {
            cursor = Math.Clamp(cursor, 0, cue.Text.Length);
            if (cue.Text[..cursor].Trim().Length == 0 || cue.Text[cursor..].Trim().Length == 0)
                throw new ArgumentException("Posicione o cursor entre as duas partes do texto antes de dividir.");
            parts = [Check(cue with { End = at, Text = cue.Text[..cursor] }), Check(cue with { Start = at, Text = cue.Text[cursor..] })];
        }
        else parts = [Check(cue)];
        var next = cues.ToList();
        next.RemoveAt(index);
        next.InsertRange(index, parts);
        if (next.Count > MaxCues) throw new ArgumentException("A trilha ultrapassa 12.000 legendas.");
        next = next.OrderBy(item => item.Start).ToList();
        return (next, next.IndexOf(parts[0]));
    }

    /// <summary>Une o trecho ao seguinte.</summary>
    public static (List<SubtitleCue> Cues, int Selected) Merge(IReadOnlyList<SubtitleCue> cues, int index)
    {
        if (index < 0 || index + 1 >= cues.Count) throw new ArgumentException("Selecione um trecho com uma legenda seguinte.");
        var (first, second) = (cues[index], cues[index + 1]);
        var merged = Check(new SubtitleCue(first.Start, Math.Max(first.End, second.End), first.Text + "\n" + second.Text));
        var next = cues.ToList();
        next.RemoveRange(index, 2);
        next.Insert(index, merged);
        return (next, index);
    }

    /// <summary>Índices dos trechos cujo texto contém a busca, sem diferenciar maiúsculas e acentos.</summary>
    public static IReadOnlyList<int> Search(IReadOnlyList<SubtitleCue> cues, string query)
    {
        var term = Fold(query.Trim());
        if (term.Length == 0) return [];
        var found = new List<int>();
        for (var i = 0; i < cues.Count; i++)
            if (Fold(cues[i].Text).Contains(term, StringComparison.Ordinal)) found.Add(i);
        return found;
    }

    private static string Fold(string value)
    {
        var builder = new StringBuilder(value.Length);
        foreach (var c in value.Normalize(NormalizationForm.FormD))
            if (System.Globalization.CharUnicodeInfo.GetUnicodeCategory(c) != System.Globalization.UnicodeCategory.NonSpacingMark)
                builder.Append(char.ToLowerInvariant(c));
        return builder.ToString();
    }

    /// <summary>
    /// Lê um tempo digitado: `h:mm:ss.mmm`, `mm:ss.mmm` ou segundos, com ponto ou vírgula.
    /// Devolve nulo para texto que não é tempo.
    /// </summary>
    public static long? ParseClock(string value)
    {
        var parts = value.Trim().Replace(',', '.').Split(':');
        if (parts.Length is < 1 or > 3 || parts.Any(part => part.Length == 0)) return null;
        if (!decimal.TryParse(parts[^1], System.Globalization.NumberStyles.AllowDecimalPoint, System.Globalization.CultureInfo.InvariantCulture, out var seconds)) return null;
        if (parts.Length > 1 && seconds >= 60) return null;
        decimal total = seconds;
        for (int i = parts.Length - 2, scale = 60; i >= 0; i--, scale *= 60)
        {
            if (!int.TryParse(parts[i], System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out var unit)) return null;
            if (i > 0 && unit >= 60) return null;
            total += (decimal)unit * scale;
        }
        var us = decimal.Round(total * 1_000_000m);
        return us > MaxTimeUs ? null : (long)us;
    }

    /// <summary>Formato de tempo da lista: `h:mm:ss.mmm`.</summary>
    public static string Clock(long us)
    {
        var ms = Math.Max(0, us) / 1000;
        return $"{ms / 3_600_000}:{ms / 60_000 % 60:00}:{ms / 1000 % 60:00}.{ms % 1000:000}";
    }
}
