namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Um caractere da página do PDF, com a caixa normalizada (0 a 1, origem em cima à esquerda).</summary>
public sealed record PdfGlyph(string T, double X, double Y, double W, double H);

/// <summary>Retângulo do destaque, nas mesmas coordenadas normalizadas.</summary>
public sealed record PdfBox(double X, double Y, double W, double H);

/// <summary>
/// Seleção de texto sobre a página do PDF. Espelho de packages/converter-core/pdf-selecao.mjs
/// (e do SelecaoDoPdf.kt), conferido por pdf-selecao-casos.json.
/// </summary>
public static class PdfTextSelection
{
    private static bool IsSpace(string t) => t.Length > 0 && t.All(char.IsWhiteSpace);

    public static bool SameLine(PdfGlyph a, PdfGlyph b)
    {
        var height = Math.Max(Math.Max(a.H, b.H), 1e-6);
        return Math.Abs(a.Y + a.H / 2 - (b.Y + b.H / 2)) < height / 2;
    }

    public static string Separator(PdfGlyph previous, PdfGlyph current)
    {
        if (!SameLine(previous, current)) return "\n";
        if (IsSpace(previous.T) || IsSpace(current.T)) return "";
        var gap = current.X - (previous.X + previous.W);
        return gap > Math.Max(previous.H, current.H) * 0.25 ? " " : "";
    }

    public static string Text(IReadOnlyList<PdfGlyph> glyphs, int start, int end)
    {
        if (glyphs.Count == 0) return "";
        var a = Math.Max(0, Math.Min(start, end));
        var b = Math.Min(glyphs.Count - 1, Math.Max(start, end));
        var text = new System.Text.StringBuilder();
        for (var i = a; i <= b; i++)
        {
            if (i > a) text.Append(Separator(glyphs[i - 1], glyphs[i]));
            text.Append(glyphs[i].T);
        }
        return text.ToString();
    }

    public static int GlyphAt(IReadOnlyList<PdfGlyph> glyphs, double x, double y)
    {
        var best = -1;
        var bestLine = double.PositiveInfinity;
        var bestColumn = double.PositiveInfinity;
        for (var i = 0; i < glyphs.Count; i++)
        {
            var g = glyphs[i];
            var dy = y < g.Y ? g.Y - y : y > g.Y + g.H ? y - (g.Y + g.H) : 0;
            var dx = x < g.X ? g.X - x : x > g.X + g.W ? x - (g.X + g.W) : 0;
            var line = Math.Floor(dy * 1e6 + 0.5);
            if (line < bestLine || (line == bestLine && dx < bestColumn))
            {
                best = i;
                bestLine = line;
                bestColumn = dx;
            }
        }
        return best;
    }

    public static (int Start, int End) WordAt(IReadOnlyList<PdfGlyph> glyphs, int index)
    {
        if (index < 0 || index >= glyphs.Count) return (-1, -1);
        if (IsSpace(glyphs[index].T)) return (index, index);
        var a = index;
        while (a > 0 && !IsSpace(glyphs[a - 1].T) && Separator(glyphs[a - 1], glyphs[a]).Length == 0) a--;
        var b = index;
        while (b < glyphs.Count - 1 && !IsSpace(glyphs[b + 1].T) && Separator(glyphs[b], glyphs[b + 1]).Length == 0) b++;
        return (a, b);
    }

    public static IReadOnlyList<PdfBox> Boxes(IReadOnlyList<PdfGlyph> glyphs, int start, int end)
    {
        var boxes = new List<PdfBox>();
        if (glyphs.Count == 0) return boxes;
        var a = Math.Max(0, Math.Min(start, end));
        var b = Math.Min(glyphs.Count - 1, Math.Max(start, end));
        for (var i = a; i <= b; i++)
        {
            var g = glyphs[i];
            if (boxes.Count > 0 && i > a && SameLine(glyphs[i - 1], g))
            {
                var current = boxes[^1];
                var left = Math.Min(current.X, g.X);
                var top = Math.Min(current.Y, g.Y);
                boxes[^1] = new PdfBox(left, top,
                    Math.Max(current.X + current.W, g.X + g.W) - left, Math.Max(current.Y + current.H, g.Y + g.H) - top);
            }
            else boxes.Add(new PdfBox(g.X, g.Y, g.W, g.H));
        }
        return boxes;
    }
}
