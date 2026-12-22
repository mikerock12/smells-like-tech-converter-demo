using System.Text;
using SmellsLikeTech.Converter.Core;
using UglyToad.PdfPig;
using UglyToad.PdfPig.Core;
using UglyToad.PdfPig.DocumentLayoutAnalysis.WordExtractor;

namespace SmellsLikeTech.Converter.Engine.Documents;

/// <summary>Texto de uma pagina do PDF.</summary>
public sealed record PdfPage(int Number, string Text)
{
    /// <summary>Uma pagina so de imagem devolve pouco ou nenhum caractere util.</summary>
    public bool HasUsableText => Text.Count(char.IsLetterOrDigit) >= 12;
}

/// <summary>
/// Leitura de PDF em .NET puro (PdfPig): nao depende de LibreOffice, Ghostscript nem
/// qualquer ferramenta instalada no computador.
/// </summary>
public static partial class PdfReader
{
    /// <summary>Espacos repetidos viram um so, sem tocar nas quebras de linha.</summary>
    [System.Text.RegularExpressions.GeneratedRegex(@"[^\S\r\n]{2,}")]
    private static partial System.Text.RegularExpressions.Regex CollapseSpaces();

    [System.Text.RegularExpressions.GeneratedRegex(@"\s+")]
    private static partial System.Text.RegularExpressions.Regex SearchSpaces();

    public static IReadOnlyList<int> FindPages(Stream input, string query, CancellationToken cancellationToken)
    {
        var needle = SearchSpaces().Replace(query.Normalize(NormalizationForm.FormKC), " ").Trim();
        if (needle.Length == 0) return [];
        cancellationToken.ThrowIfCancellationRequested();
        using var document = PdfDocument.Open(input);
        var matches = new List<int>();
        for (var number = 1; number <= document.NumberOfPages; number++)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var text = SearchSpaces().Replace(ReadPage(document, number).Normalize(NormalizationForm.FormKC), " ");
            if (text.Contains(needle, StringComparison.OrdinalIgnoreCase)) matches.Add(number);
        }
        return matches;
    }

    /// <summary>Texto de uma pagina (1-based) para selecionar e copiar no Player.</summary>
    public static string PageText(Stream input, int number, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        using var document = PdfDocument.Open(input);
        if (number < 1 || number > document.NumberOfPages) throw new ArgumentOutOfRangeException(nameof(number));
        return ReadPage(document, number);
    }

    /// <summary>
    /// Letras da página (1-based) com a caixa de cada uma, normalizada ao tamanho visível da página
    /// (0 a 1, origem em cima à esquerda), na ordem de leitura: a base da seleção por arraste no Player.
    /// </summary>
    public static IReadOnlyList<Core.Player.PdfGlyph> PageGlyphs(Stream input, int number, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        using var document = PdfDocument.Open(input);
        if (number < 1 || number > document.NumberOfPages) throw new ArgumentOutOfRangeException(nameof(number));
        var page = document.GetPage(number);
        // Página girada pelo próprio PDF: a imagem mostrada já vem girada; a seleção fica para o "Texto da página".
        if (page.Rotation.Value % 360 != 0) return [];
        var crop = page.CropBox.Bounds;
        var (width, height) = (Math.Max(crop.Width, 1), Math.Max(crop.Height, 1));
        var letters = page.Letters
            .Where(l => !string.IsNullOrEmpty(l.Value))
            .Select(l =>
            {
                var box = l.GlyphRectangle;
                var h = Math.Max(Math.Max(box.Height, l.PointSize * 0.7), 1);
                var top = Math.Max(box.Top, l.StartBaseLine.Y + h * 0.75);
                return (Letter: l, X: box.Left, Top: top, W: Math.Max(box.Width, 0.5), H: h, Base: l.StartBaseLine.Y);
            })
            .OrderByDescending(l => l.Base)
            .ToList();
        // Linhas: baselines a menos de meia altura uma da outra; dentro da linha, da esquerda para a direita.
        var lines = new List<List<(UglyToad.PdfPig.Content.Letter Letter, double X, double Top, double W, double H, double Base)>>();
        foreach (var letter in letters)
        {
            var line = lines.LastOrDefault();
            if (line is not null && Math.Abs(line[0].Base - letter.Base) < Math.Max(line[0].H, letter.H) / 2) line.Add(letter);
            else lines.Add([letter]);
        }
        var glyphs = new List<Core.Player.PdfGlyph>(letters.Count);
        foreach (var line in lines)
        {
            foreach (var l in line.OrderBy(l => l.X))
            {
                glyphs.Add(new Core.Player.PdfGlyph(l.Letter.Value,
                    (l.X - crop.Left) / width, (crop.Top - l.Top) / height, l.W / width, l.H / height));
            }
        }
        return glyphs;
    }

    public static IReadOnlyList<PdfPage> ExtractPages(string pdfPath, int maxPages, CancellationToken cancellationToken)
    {
        try
        {
            using var document = PdfDocument.Open(pdfPath);
            var pages = new List<PdfPage>(Math.Min(document.NumberOfPages, maxPages));

            for (var number = 1; number <= document.NumberOfPages && number <= maxPages; number++)
            {
                cancellationToken.ThrowIfCancellationRequested();
                pages.Add(new PdfPage(number, ReadPage(document, number)));
            }

            return pages;
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception exception) when (exception is PdfDocumentFormatException or ArgumentException or IndexOutOfRangeException)
        {
            throw new ConversionException("invalid_pdf", "O arquivo não pôde ser lido como PDF válido.", exception);
        }
    }

    public static int CountPages(string pdfPath)
    {
        try
        {
            using var document = PdfDocument.Open(pdfPath);
            return document.NumberOfPages;
        }
        catch (Exception exception) when (exception is PdfDocumentFormatException or ArgumentException)
        {
            throw new ConversionException("invalid_pdf", "O arquivo não pôde ser lido como PDF válido.", exception);
        }
    }

    /// <summary>
    /// Reagrupa as palavras em linhas usando a posicao delas na pagina. O texto cru do
    /// PDF costuma vir fora de ordem e sem quebras.
    /// </summary>
    private static string ReadPage(PdfDocument document, int number)
    {
        var page = document.GetPage(number);
        var words = NearestNeighbourWordExtractor.Instance.GetWords(page.Letters).ToList();

        if (words.Count == 0)
        {
            return page.Text.Trim();
        }

        var builder = new StringBuilder();
        double? baseline = null;

        // Palavras na ordem de leitura: de cima para baixo, da esquerda para a direita.
        foreach (var word in words
                     .OrderByDescending(word => Math.Round(word.BoundingBox.Bottom, 1))
                     .ThenBy(word => word.BoundingBox.Left))
        {
            // O extrator devolve os proprios espacos como palavras; o espacamento
            // entre elas e reconstruido aqui.
            if (string.IsNullOrWhiteSpace(word.Text))
            {
                continue;
            }

            var currentBaseline = Math.Round(word.BoundingBox.Bottom, 1);
            if (baseline is null)
            {
                baseline = currentBaseline;
            }
            else if (Math.Abs(baseline.Value - currentBaseline) > 2)
            {
                builder.AppendLine();
                baseline = currentBaseline;
            }
            else
            {
                builder.Append(' ');
            }

            builder.Append(word.Text.Trim());
        }

        return CollapseSpaces().Replace(builder.ToString(), " ").Trim();
    }
}
