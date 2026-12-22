namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>
/// Legacy encodings chosen by the user, decoded and encoded by the shared Rust core
/// (`encoding.rs` for the single-byte Latin sets, `encoding_rs` for the others). Both
/// directions return null instead of substituting characters. A decoding that would not
/// give back the same bytes when saved is reported as inexact and opened read-only.
/// </summary>
public static class PlayerLegacyText
{
    public static readonly (int Id, string Name)[] Encodings =
    [
        (1, "Windows-1252"), (2, "ISO-8859-1"), (3, "ISO-8859-15"),
        (20, "Windows-1250"), (19, "Windows-1251"), (21, "Windows-1253"), (22, "Windows-1254"),
        (23, "Windows-1255"), (24, "Windows-1256"), (25, "Windows-1257"), (26, "Windows-1258"),
        (27, "Windows-874"), (28, "ISO-8859-2"), (29, "ISO-8859-5"), (30, "ISO-8859-7"),
        (17, "KOI8-R"), (18, "KOI8-U"), (31, "IBM866"), (32, "Mac Roman"),
        (10, "Shift_JIS"), (11, "EUC-JP"), (12, "ISO-2022-JP"), (13, "GBK"), (14, "GB18030"),
        (15, "Big5"), (16, "EUC-KR"),
    ];

    /// <summary>Decoded text and whether saving it gives back exactly the same bytes.</summary>
    public static (string? Text, bool Exact) Read(int encoding, byte[] bytes)
    {
        if (bytes.Length == 0) return ("", true);
        var (status, exact, text) = PlayerTextTools.Decode(bytes, encoding);
        return status == PlayerTextTools.Ok ? (text, exact) : (null, false);
    }

    public static string? Decode(int encoding, byte[] bytes) => Read(encoding, bytes).Text;

    public static byte[]? Encode(int encoding, string text) => text.Length == 0 ? [] : PlayerTextTools.Encode(text, encoding);
}
