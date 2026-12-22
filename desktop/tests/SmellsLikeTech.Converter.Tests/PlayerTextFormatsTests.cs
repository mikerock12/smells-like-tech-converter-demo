using System.Text;
using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Editor formats of the Rust core through the same C ABI the WinUI page uses.</summary>
public sealed class PlayerTextFormatsTests
{
    [Fact]
    public void Highlight_Returns_Utf16_Ranges_By_Language()
    {
        Assert.Equal(PlayerTextTools.Csv, PlayerTextTools.LanguageOf("Dados.TSV"));
        Assert.Equal(PlayerTextTools.Code, PlayerTextTools.LanguageOf("app.cs"));
        Assert.Equal(PlayerTextTools.Markup, PlayerTextTools.LanguageOf("pagina.html"));
        const string source = "const 😀 = \"x\"; // nota";
        var (status, tokens) = PlayerTextTools.Highlight(source, PlayerTextTools.Code);
        Assert.Equal(PlayerTextTools.Ok, status);
        Assert.Equal(
            [("const", PlayerTextTools.Keyword), ("\"x\"", PlayerTextTools.StringToken), ("// nota", PlayerTextTools.Comment)],
            tokens.Select(token => (source[token.Start..token.End], token.Kind)));
        var (_, window) = PlayerTextTools.Highlight("a = 1\nb = \"z\"\n", PlayerTextTools.Config, 6, 12);
        Assert.All(window, token => Assert.True(token.End > 6 && token.Start < 12));
    }

    [Fact]
    public void Markdown_Is_Inert_And_Keeps_Structure()
    {
        var (status, blocks) = PlayerTextTools.MarkdownPreview("## Olá\n\nTexto <script>x()</script> **b** [l](javascript:alert(1))\n\n| a |\n|---|\n| 1 |");
        Assert.Equal(PlayerTextTools.Ok, status);
        Assert.Equal((PlayerTextTools.Heading, (byte)2), (blocks[0].Kind, blocks[0].Level));
        var runs = blocks.SelectMany(block => block.Runs).ToList();
        Assert.Contains(runs, run => run.Text.Contains("<script>x()</script>", StringComparison.Ordinal) && run.Style == 0);
        Assert.Contains(runs, run => run.Style == PlayerTextTools.Bold && run.Text == "b");
        Assert.Contains(runs, run => run.Style == PlayerTextTools.Url && run.Text.Contains("javascript:alert(1)", StringComparison.Ordinal));
        Assert.Equal([1, 0], blocks.Where(block => block.Kind == PlayerTextTools.Row).Select(block => (int)block.Level));
    }

    [Fact]
    public void Csv_Window_And_Cell_Edit_Preserve_The_Rest_Of_The_File()
    {
        const string csv = "nome;obs\r\nAna;\"diz \"\"oi\"\"\"\r\nBeto;x\r\n";
        var (status, window) = PlayerTextTools.CsvRows(csv, 0, 1, 1);
        Assert.Equal(PlayerTextTools.Ok, status);
        Assert.Equal((3, 2, (byte)';'), (window!.Total, window.Columns, window.Delimiter));
        Assert.Equal(["Ana", "diz \"oi\""], window.Rows.Single());
        Assert.Equal((PlayerTextTools.Ok, "nome;obs\r\nAna;\"a;b\"\r\nBeto;x\r\n"), PlayerTextTools.CsvSet(csv, (byte)';', 1, 1, "a;b"));
        Assert.Equal((PlayerTextTools.Ok, "nome;obs\r\nAna;\"diz \"\"oi\"\"\"\r\nBeto;x\r\nNovo\r\n"), PlayerTextTools.CsvSet(csv, (byte)';', 3, 0, "Novo"));
        Assert.Equal(PlayerTextTools.OutOfRange, PlayerTextTools.CsvSet(csv, (byte)';', 9, 0, "x").Status);
    }

    [Fact]
    public void Multibyte_Legacy_Encodings_Round_Trip_Without_Substitution()
    {
        foreach (var (id, text) in new[] { (10, "日本語テキスト"), (13, "简体中文"), (15, "繁體中文"), (16, "한국어"), (19, "Привет"), (30, "Καλημέρα") })
        {
            var bytes = PlayerLegacyText.Encode(id, text);
            Assert.NotNull(bytes);
            Assert.NotEqual(Encoding.UTF8.GetBytes(text), bytes);
            Assert.Equal((text, true), PlayerLegacyText.Read(id, bytes!));
        }
        Assert.Null(PlayerLegacyText.Encode(15, "😀"));
        Assert.Equal((null, false), PlayerLegacyText.Read(10, [0x82]));
        Assert.Equal(("Ação", true), PlayerLegacyText.Read(1, [0x41, 0xE7, 0xE3, 0x6F]));
        var document = PlayerTextDocument.OpenLegacy(PlayerLegacyText.Encode(10, "行1\r\n行2")!, bytes => PlayerLegacyText.Decode(10, bytes), text => PlayerLegacyText.Encode(10, text));
        Assert.Equal("行1\n行2", document.Text);
        Assert.Equal("行1\r\n行3", PlayerLegacyText.Decode(10, document.SaveCopy("行1\n行3")));
    }
}

public sealed class PlayerLargeTextTests
{
    [Theory]
    [InlineData("utf-8")]
    [InlineData("utf-8-bom")]
    [InlineData("utf-16")]
    [InlineData("utf-16BE")]
    [InlineData("utf-32")]
    public void Parts_Rebuild_The_Text_Without_Splitting_Characters(string name)
    {
        var text = string.Concat(Enumerable.Range(0, 200_000).Select(index => index % 7 == 0 ? "😀ç\n" : "ab"));
        var encoding = name switch
        {
            "utf-8" => new UTF8Encoding(false),
            "utf-8-bom" => new UTF8Encoding(true),
            "utf-16" => Encoding.Unicode,
            "utf-16BE" => Encoding.BigEndianUnicode,
            _ => (Encoding)new UTF32Encoding(false, true),
        };
        var bytes = encoding.GetPreamble().Concat(encoding.GetBytes(text)).ToArray();
        using var input = new MemoryStream(bytes);
        var layout = PlayerLargeText.Detect(bytes.AsSpan(0, 4), bytes.Length);
        Assert.True(layout.Parts > 1);
        var parts = Enumerable.Range(0, layout.Parts).Select(part => PlayerLargeText.ReadPart(input, layout, part)).ToList();
        Assert.DoesNotContain(parts, part => part.Contains('�'));
        Assert.Equal(text, string.Concat(parts));
    }
}
