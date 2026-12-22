using System.Text;

namespace SmellsLikeTech.Converter.Core.Player;

public sealed class PlayerTextDocument
{
    public const int ByteLimit = 2 * 1024 * 1024;
    private readonly byte[] original;
    private readonly byte[] preamble;
    private readonly Func<string, byte[]?> encode;
    private readonly string lineEnding;

    private PlayerTextDocument(byte[] original, byte[] preamble, Func<string, byte[]?> encode, string decoded)
    {
        this.original = original;
        this.preamble = preamble;
        this.encode = encode;
        string? observed = null;
        for (var index = 0; index < decoded.Length; index++)
        {
            var ending = decoded[index] switch
            {
                '\r' when index + 1 < decoded.Length && decoded[index + 1] == '\n' => "\r\n",
                '\r' => "\r",
                '\n' => "\n",
                _ => null
            };
            if (ending is null) continue;
            observed ??= ending;
            MixedLineEndings |= observed != ending;
            index += ending.Length - 1;
        }
        lineEnding = observed ?? "\r\n";
        Text = Normalize(decoded);
    }

    public string Text { get; }
    public bool MixedLineEndings { get; }

    public static PlayerTextDocument Open(byte[] bytes, uint format)
    {
        if (bytes.Length > ByteLimit) throw new InvalidDataException();
        Encoding encoding = format switch
        {
            0x401 => new UTF8Encoding(false, true),
            0x402 => new UTF8Encoding(true, true),
            0x403 => new UnicodeEncoding(false, true, true),
            0x404 => new UnicodeEncoding(true, true, true),
            0x405 => new UTF32Encoding(false, true, true),
            0x406 => new UTF32Encoding(true, true, true),
            _ => throw new InvalidDataException()
        };
        var preamble = encoding.Preamble;
        if (!bytes.AsSpan().StartsWith(preamble)) throw new InvalidDataException();
        var decoded = encoding.GetString(bytes.AsSpan(preamble.Length));
        ValidateCharacters(decoded);
        return new PlayerTextDocument(bytes.ToArray(), preamble.ToArray(), encoding.GetBytes, decoded);
    }

    /// <summary>
    /// Opens text in a single-byte encoding chosen by the user. The codec must
    /// return null for undefined bytes and for characters it cannot represent;
    /// the document never substitutes characters.
    /// </summary>
    public static PlayerTextDocument OpenLegacy(byte[] bytes, Func<byte[], string?> decode, Func<string, byte[]?> encode)
    {
        if (bytes.Length > ByteLimit) throw new InvalidDataException();
        var decoded = bytes.Length == 0 ? "" : decode(bytes) ?? throw new InvalidDataException();
        ValidateCharacters(decoded);
        return new PlayerTextDocument(bytes.ToArray(), [], encode, decoded);
    }

    public byte[] SaveCopy(string edited)
    {
        var normalized = Normalize(edited);
        if (normalized == Text) return original.ToArray();
        if (MixedLineEndings) throw new InvalidDataException();
        ValidateCharacters(normalized);
        var restored = normalized.Replace("\n", lineEnding, StringComparison.Ordinal);
        var body = restored.Length == 0 ? [] : encode(restored) ?? throw new EncoderFallbackException();
        if (body.Length > ByteLimit - preamble.Length) throw new InvalidDataException();
        return [.. preamble, .. body];
    }

    private static string Normalize(string text) => text.Replace("\r\n", "\n", StringComparison.Ordinal).Replace('\r', '\n');

    private static void ValidateCharacters(string text)
    {
        foreach (var character in text)
            if (character < ' ' && character is not ('\t' or '\n' or '\f' or '\r'))
                throw new InvalidDataException();
    }
}
