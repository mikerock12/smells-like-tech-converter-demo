using System.Buffers.Binary;
using System.Runtime.InteropServices;
using System.Text;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>
/// Editor tools of the shared Rust core (`text_tools.rs` and `text_formats.rs`): linear-time
/// search and replace, statistics, go to line, JSON formatting, the diff shown before saving,
/// syntax highlighting, inert Markdown preview, CSV windows and cell edits and multibyte
/// legacy encodings. Offsets are UTF-16 code units, the unit of <see cref="string"/> and TextBox.
/// </summary>
public static class PlayerTextTools
{
    public const byte Regex = 1, IgnoreCase = 2, WholeWord = 4;
    public const byte Ok = 0, InvalidPattern = 1, Limit = 2, InvalidJson = 3, Unmappable = 4, OutOfRange = 5;
    public const byte Plain = 0, JsonLanguage = 1, Markdown = 2, Csv = 3, Code = 4, Hash = 5, Markup = 6, Config = 7, Subtitle = 8;
    public const byte Keyword = 1, StringToken = 2, NumberToken = 3, Comment = 4, Key = 5, Tag = 6, Punctuation = 7, Time = 8;
    public const byte Paragraph = 1, Heading = 2, Item = 3, Quote = 4, CodeBlock = 5, Rule = 6, Row = 7;
    public const byte Bold = 1, Italic = 2, InlineCode = 4, Link = 8, Strike = 16, Url = 32, Cell = 64;
    private const uint FindOp = 1, ReplaceOp = 2, StatsOp = 3, JsonOp = 4, DiffOp = 5, LineOp = 6;
    private const uint HighlightOp = 7, MarkdownOp = 8, CsvOp = 9, CsvSetOp = 10, DecodeOp = 13, EncodeOp = 14;
    private static readonly UTF8Encoding Utf8 = new(false, true);

    public readonly record struct Stats(int Lines, int Words, int Characters, int Bytes);
    public readonly record struct Token(int Start, int End, byte Kind);
    public readonly record struct MarkdownRun(byte Style, string Text);
    public sealed record MarkdownBlock(byte Kind, byte Level, IReadOnlyList<MarkdownRun> Runs);
    public sealed record CsvWindow(int Total, int Columns, byte Delimiter, IReadOnlyList<IReadOnlyList<string>> Rows);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_text_new(nuint length);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_text_bytes(IntPtr text);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_text_length(IntPtr text);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_text_drop(IntPtr text);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_text_tool(uint op, IntPtr text, IntPtr arg);

    /// <summary>Language used for highlighting, chosen by the file extension.</summary>
    public static byte LanguageOf(string name)
    {
        var extension = Path.GetExtension(name).TrimStart('.').ToLowerInvariant();
        return extension switch
        {
            "json" or "geojson" or "webmanifest" or "jsonc" => JsonLanguage,
            "md" or "markdown" or "mdown" => Markdown,
            "csv" or "tsv" => Csv,
            "c" or "h" or "cpp" or "hpp" or "cc" or "cs" or "java" or "kt" or "kts" or "js" or "mjs" or "cjs" or "ts" or "tsx" or "jsx"
                or "rs" or "go" or "swift" or "dart" or "css" or "scss" or "less" or "php" or "scala" or "gradle" => Code,
            "py" or "sh" or "bash" or "zsh" or "ps1" or "psm1" or "rb" or "pl" or "r" or "dockerfile" or "makefile" or "cmake" => Hash,
            "html" or "htm" or "xml" or "xhtml" or "svg" or "xaml" or "csproj" or "props" or "targets" or "plist" or "vue" => Markup,
            "ini" or "cfg" or "conf" or "toml" or "yaml" or "yml" or "properties" or "env" or "editorconfig" or "gitignore" => Config,
            "srt" or "vtt" => Subtitle,
            _ => Plain,
        };
    }

    public static (byte Status, IReadOnlyList<(int Start, int End)> Ranges) Find(string text, string query, byte flags)
    {
        var output = Run(FindOp, text, [flags, .. Utf8.GetBytes(query)]);
        var ranges = new List<(int, int)>();
        if (output[0] != InvalidPattern)
            for (var index = 0; index < Word(output, 0); index++)
                ranges.Add((Word(output, 1 + index * 2), Word(output, 2 + index * 2)));
        return (output[0], ranges);
    }

    public static (byte Status, int Count, string? Text) Replace(string text, string query, string replacement, byte flags, int? only = null)
    {
        var pattern = Utf8.GetBytes(query);
        var arg = new byte[9 + pattern.Length];
        arg[0] = flags;
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(1), only is { } one ? (uint)one : uint.MaxValue);
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(5), (uint)pattern.Length);
        pattern.CopyTo(arg, 9);
        var output = Run(ReplaceOp, text, [.. arg, .. Utf8.GetBytes(replacement)]);
        return output[0] == Ok ? (Ok, Word(output, 0), Utf8.GetString(output, 5, output.Length - 5)) : (output[0], 0, null);
    }

    public static Stats Count(string text)
    {
        var output = Run(StatsOp, text, []);
        return new(Word(output, 0), Word(output, 1), Word(output, 2), Word(output, 3));
    }

    public static (int Offset, int Line) Line(string text, int line)
    {
        var arg = new byte[4];
        BinaryPrimitives.WriteUInt32LittleEndian(arg, (uint)Math.Max(0, line));
        var output = Run(LineOp, text, arg);
        return (Word(output, 0), Word(output, 1));
    }

    public static (byte Status, string? Text, int Line, int Column) Json(string text, int indent)
    {
        var output = Run(JsonOp, text, [(byte)indent]);
        return output[0] switch
        {
            InvalidJson => (InvalidJson, null, Word(output, 0), Word(output, 1)),
            Ok => (Ok, Utf8.GetString(output, 1, output.Length - 1), 0, 0),
            var status => (status, null, 0, 0),
        };
    }

    public static (byte Status, string Text) Diff(string before, string after)
    {
        var output = Run(DiffOp, after, Utf8.GetBytes(before));
        return (output[0], Utf8.GetString(output, 1, output.Length - 1));
    }

    /// <summary>Tokens that overlap [start, end). The lexer reads from the start of the text so its state is right.</summary>
    public static (byte Status, IReadOnlyList<Token> Tokens) Highlight(string text, byte language, int start = 0, int end = int.MaxValue)
    {
        var arg = new byte[9];
        arg[0] = language;
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(1), (uint)Math.Max(0, start));
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(5), (uint)Math.Max(0, end));
        var output = Run(HighlightOp, text, arg);
        var reader = new Reader(output);
        var tokens = new List<Token>();
        if (output[0] is Ok or Limit)
            for (var count = reader.U32(); count > 0; count--)
                tokens.Add(new(reader.U32(), reader.U32(), reader.U8()));
        return (output[0], tokens);
    }

    /// <summary>Markdown as plain blocks and styled runs. HTML stays literal text and nothing is fetched.</summary>
    public static (byte Status, IReadOnlyList<MarkdownBlock> Blocks) MarkdownPreview(string text)
    {
        var output = Run(MarkdownOp, text, []);
        var reader = new Reader(output);
        var blocks = new List<MarkdownBlock>();
        if (output[0] is Ok or Limit)
            for (var count = reader.U32(); count > 0; count--)
            {
                var (kind, level) = (reader.U8(), reader.U8());
                var runs = new List<MarkdownRun>();
                for (var items = reader.U32(); items > 0; items--) runs.Add(new(reader.U8(), reader.Text()));
                blocks.Add(new(kind, level, runs));
            }
        return (output[0], blocks);
    }

    /// <summary>Rows [first, first + count) of a CSV/TSV text. A delimiter of 0 detects comma, semicolon, tab or pipe.</summary>
    public static (byte Status, CsvWindow? Window) CsvRows(string text, byte delimiter, int first, int count)
    {
        var arg = new byte[9];
        arg[0] = delimiter;
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(1), (uint)Math.Max(0, first));
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(5), (uint)Math.Clamp(count, 0, 10_000));
        var output = Run(CsvOp, text, arg);
        if (output[0] is not (Ok or Limit)) return (output[0], null);
        var reader = new Reader(output);
        var (total, columns, separator) = (reader.U32(), reader.U32(), reader.U8());
        var rows = new List<IReadOnlyList<string>>();
        for (var items = reader.U32(); items > 0; items--)
        {
            var cells = new List<string>();
            for (var cell = reader.U32(); cell > 0; cell--) cells.Add(reader.Text());
            rows.Add(cells);
        }
        return (output[0], new(total, columns, separator, rows));
    }

    /// <summary>Replaces one cell, quoting when needed. Only the bytes of that cell change; row == total appends a row.</summary>
    public static (byte Status, string? Text) CsvSet(string text, byte delimiter, int row, int column, string value)
    {
        var arg = new byte[9];
        arg[0] = delimiter;
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(1), (uint)row);
        BinaryPrimitives.WriteUInt32LittleEndian(arg.AsSpan(5), (uint)column);
        var output = Run(CsvSetOp, text, [.. arg, .. Utf8.GetBytes(value)]);
        return output[0] == Ok ? (Ok, Utf8.GetString(output, 1, output.Length - 1)) : (output[0], null);
    }

    /// <summary>Decodes bytes in a legacy encoding. Exact is false when saving would not give back the same bytes.</summary>
    public static (byte Status, bool Exact, string? Text) Decode(byte[] bytes, int encoding)
    {
        var output = RunBytes(DecodeOp, bytes, [(byte)encoding]);
        return output[0] == Ok ? (Ok, output[1] == 1, Utf8.GetString(output, 2, output.Length - 2)) : (output[0], false, null);
    }

    /// <summary>Encodes text in a legacy encoding, or null when a character has no representation.</summary>
    public static byte[]? Encode(string text, int encoding)
    {
        var output = Run(EncodeOp, text, [(byte)encoding]);
        return output[0] == Ok ? output[1..] : null;
    }

    private static int Word(byte[] output, int index) =>
        checked((int)BinaryPrimitives.ReadUInt32LittleEndian(output.AsSpan(1 + index * 4)));

    private static byte[] Run(uint op, string text, byte[] arg) => RunBytes(op, Utf8.GetBytes(text), arg);

    internal static byte[] RunBytes(uint op, byte[] text, byte[] arg)
    {
        var input = Put(text);
        var argument = IntPtr.Zero;
        try
        {
            argument = Put(arg);
            var output = slt_player_text_tool(op, input, argument);
            if (output == IntPtr.Zero) throw new InvalidDataException("A ferramenta recusou este texto.");
            try
            {
                var result = new byte[checked((int)slt_player_text_length(output))];
                Marshal.Copy(slt_player_text_bytes(output), result, 0, result.Length);
                return result;
            }
            finally { slt_player_text_drop(output); }
        }
        finally
        {
            if (input != IntPtr.Zero) slt_player_text_drop(input);
            if (argument != IntPtr.Zero) slt_player_text_drop(argument);
        }
    }

    private static IntPtr Put(byte[] bytes)
    {
        if (bytes.Length == 0) return IntPtr.Zero;
        var handle = slt_player_text_new((nuint)bytes.Length);
        if (handle == IntPtr.Zero) throw new InvalidDataException("Texto grande demais para esta ferramenta.");
        Marshal.Copy(bytes, 0, slt_player_text_bytes(handle), bytes.Length);
        return handle;
    }

    internal sealed class Reader(byte[] bytes)
    {
        private int offset = 1;
        public byte U8() => bytes[offset++];
        public int U32()
        {
            var value = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(offset)));
            offset += 4;
            return value;
        }
        public string Text()
        {
            var length = U32();
            var text = Utf8.GetString(bytes, offset, length);
            offset += length;
            return text;
        }
    }
}
