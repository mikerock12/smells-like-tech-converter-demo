using System.Xml;
using System.Xml.Linq;

namespace SmellsLikeTech.Converter.Core.Player;

public static class PlayerSvgSanitizer
{
    private static readonly HashSet<string> Forbidden = new(StringComparer.OrdinalIgnoreCase)
        { "script", "foreignObject", "iframe", "object", "embed", "audio", "video", "style", "set", "animate", "animateMotion", "animateTransform" };

    public static string Sanitize(string source)
    {
        if (source.Length > 2 * 1024 * 1024 || source.Contains("<!ENTITY", StringComparison.OrdinalIgnoreCase)) throw new InvalidDataException("SVG inválido ou acima de 2 MiB.");
        var settings = new XmlReaderSettings { DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null };
        using var reader = XmlReader.Create(new StringReader(source), settings);
        var document = XDocument.Load(reader, LoadOptions.PreserveWhitespace);
        if (document.Root?.Name.LocalName != "svg") throw new InvalidDataException("SVG inválido.");
        Clean(document.Root);
        return document.Root.ToString(SaveOptions.DisableFormatting);
    }

    private static void Clean(XElement element)
    {
        foreach (var child in element.Elements().ToArray())
        {
            if (Forbidden.Contains(child.Name.LocalName)) child.Remove();
            else Clean(child);
        }
        foreach (var attribute in element.Attributes().ToArray())
        {
            var name = attribute.Name.LocalName;
            var value = attribute.Value.Trim();
            if (name.StartsWith("on", StringComparison.OrdinalIgnoreCase) || name is "style" or "srcdoc" or "formaction" ||
                (name is "href" or "xlink:href" or "src" or "poster" or "data" && !value.StartsWith('#')) ||
                (value.Contains("url(", StringComparison.OrdinalIgnoreCase) || value.StartsWith("javascript:", StringComparison.OrdinalIgnoreCase) ||
                 value.StartsWith("http:", StringComparison.OrdinalIgnoreCase) || value.StartsWith("https:", StringComparison.OrdinalIgnoreCase) ||
                 value.StartsWith("file:", StringComparison.OrdinalIgnoreCase)) && !value.StartsWith('#'))
                attribute.Remove();
        }
    }
}
