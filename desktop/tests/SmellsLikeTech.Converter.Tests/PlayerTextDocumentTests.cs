using System.Text;
using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerTextDocumentTests
{
    public static TheoryData<uint, Encoding, string> Formats => new()
    {
        { 0x401, new UTF8Encoding(false), "\n" },
        { 0x402, new UTF8Encoding(true), "\r\n" },
        { 0x403, new UnicodeEncoding(false, true), "\r" },
        { 0x404, new UnicodeEncoding(true, true), "\r\n" },
        { 0x405, new UTF32Encoding(false, true), "\n" },
        { 0x406, new UTF32Encoding(true, true), "\r\n" }
    };

    [Theory]
    [MemberData(nameof(Formats))]
    public void Save_copy_keeps_preamble_line_endings_and_unicode(uint format, Encoding encoding, string lineEnding)
    {
        byte[] Bytes(string content) => [.. encoding.GetPreamble(), .. encoding.GetBytes(content)];
        var source = Bytes($"ação{lineEnding}🎧{lineEnding}");
        var document = PlayerTextDocument.Open(source, format);
        Assert.Equal("ação\n🎧\n", document.Text);
        Assert.Equal(source, document.SaveCopy("ação\r\n🎧\r\n"));
        Assert.Equal(Bytes($"revisão{lineEnding}🎧{lineEnding}"), document.SaveCopy("revisão\r\n🎧\r\n"));
        Assert.Equal(Bytes($"ação{lineEnding}🎧{lineEnding}"), source);
    }

    [Fact]
    public void Mixed_line_endings_can_only_be_copied_byte_for_byte()
    {
        var source = "a\rb\r\nc\n"u8.ToArray();
        var document = PlayerTextDocument.Open(source, 0x401);
        Assert.True(document.MixedLineEndings);
        Assert.Equal(source, document.SaveCopy("a\nb\nc\n"));
        Assert.Throws<InvalidDataException>(() => document.SaveCopy("d"));
    }

    [Fact]
    public void Rejects_binary_content_invalid_encodings_and_oversized_changes()
    {
        Assert.Throws<DecoderFallbackException>(() => PlayerTextDocument.Open([0xc0, 0x80], 0x401));
        Assert.Throws<DecoderFallbackException>(() => PlayerTextDocument.Open([0xff, 0xfe, 0, 0xd8], 0x403));
        Assert.Throws<InvalidDataException>(() => PlayerTextDocument.Open("text"u8.ToArray(), 0x402));
        Assert.Throws<InvalidDataException>(() => PlayerTextDocument.Open([65, 0, 66], 0x401));
        var document = PlayerTextDocument.Open("text"u8.ToArray(), 0x401);
        Assert.Throws<EncoderFallbackException>(() => document.SaveCopy("\ud800"));
        Assert.Throws<InvalidDataException>(() => document.SaveCopy(new string('é', PlayerTextDocument.ByteLimit)));
    }

    [Fact]
    public void Legacy_text_round_trips_and_never_substitutes_characters()
    {
        // Strict Latin-1 stand-in for the Rust codec: null for anything outside the range.
        static string? Decode(byte[] bytes) => bytes.Any(b => b is >= 0x80 and <= 0x9f) ? null : string.Concat(bytes.Select(b => (char)b));
        static byte[]? Encode(string text) => text.Any(c => c > 0xff) ? null : [.. text.Select(c => (byte)c)];
        byte[] source = [0x50, 0x72, 0x65, 0xe7, 0x6f, 0x0d, 0x0a];
        var document = PlayerTextDocument.OpenLegacy(source, Decode, Encode);
        Assert.Equal("Preço\n", document.Text);
        Assert.Equal(source, document.SaveCopy("Preço\n"));
        Assert.Equal(new byte[] { 0xe1, 0x0d, 0x0a }, document.SaveCopy("á\n"));
        Assert.Throws<EncoderFallbackException>(() => document.SaveCopy("€\n"));
        Assert.Throws<InvalidDataException>(() => PlayerTextDocument.OpenLegacy([0x41, 0x85], Decode, Encode));
        Assert.Throws<InvalidDataException>(() => PlayerTextDocument.OpenLegacy([0x41, 0x00], Decode, Encode));
    }
}
