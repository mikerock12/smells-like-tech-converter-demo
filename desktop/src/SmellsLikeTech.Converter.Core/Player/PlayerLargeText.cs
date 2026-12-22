using System.Text;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>
/// Read-only paging for text files above the editor budget. Each part holds about
/// <see cref="PartBytes"/> bytes and is cut on a character boundary, so no character is
/// split or shown twice. Only the requested part is read from disk.
/// </summary>
public static class PlayerLargeText
{
    public const int PartBytes = 256 * 1024;

    public readonly record struct Layout(int Width, bool BigEndian, int Bom, long Size)
    {
        public int Parts => (int)Math.Max(1, (Size - Bom + PartBytes - 1) / PartBytes);
    }

    public static Layout Detect(ReadOnlySpan<byte> head, long size) => head switch
    {
        [0xFF, 0xFE, 0x00, 0x00, ..] => new(4, false, 4, size),
        [0x00, 0x00, 0xFE, 0xFF, ..] => new(4, true, 4, size),
        [0xFF, 0xFE, ..] => new(2, false, 2, size),
        [0xFE, 0xFF, ..] => new(2, true, 2, size),
        [0xEF, 0xBB, 0xBF, ..] => new(1, false, 3, size),
        _ => new(1, false, 0, size),
    };

    public static string ReadPart(Stream input, Layout layout, int part)
    {
        part = Math.Clamp(part, 0, layout.Parts - 1);
        var start = layout.Bom + (long)part * PartBytes;
        var end = Math.Min(layout.Size, start + PartBytes);
        var extra = (int)Math.Min(layout.Size - end, 4);
        var buffer = new byte[(int)(end - start) + extra];
        input.Position = start;
        input.ReadExactly(buffer);
        var (from, to) = (0, (int)(end - start));
        switch (layout.Width)
        {
            case 1:
                while (part > 0 && from < to && (buffer[from] & 0xC0) == 0x80) from++;
                while (to < buffer.Length && (buffer[to] & 0xC0) == 0x80) to++;
                return Encoding.UTF8.GetString(buffer, from, to - from);
            case 2:
                to -= to % 2;
                if (part > 0 && to - from >= 2 && IsLowSurrogate(Unit16(buffer, from, layout.BigEndian))) from += 2;
                if (to >= 2 && to + 2 <= buffer.Length && IsHighSurrogate(Unit16(buffer, to - 2, layout.BigEndian))) to += 2;
                return (layout.BigEndian ? Encoding.BigEndianUnicode : Encoding.Unicode).GetString(buffer, from, to - from);
            default:
                to -= to % 4;
                return new UTF32Encoding(layout.BigEndian, false).GetString(buffer, from, to - from);
        }
    }

    private static int Unit16(byte[] bytes, int at, bool bigEndian) =>
        bigEndian ? bytes[at] << 8 | bytes[at + 1] : bytes[at + 1] << 8 | bytes[at];

    private static bool IsHighSurrogate(int unit) => unit is >= 0xD800 and <= 0xDBFF;
    private static bool IsLowSurrogate(int unit) => unit is >= 0xDC00 and <= 0xDFFF;
}
