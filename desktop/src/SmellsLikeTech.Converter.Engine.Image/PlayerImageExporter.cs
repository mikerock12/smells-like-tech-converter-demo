using ImageMagick;

namespace SmellsLikeTech.Converter.Engine.Image;

public static class PlayerImageExporter
{
    public static void ExportCopy(string source, string destination, bool removeMetadata, CancellationToken token = default)
    {
        if (!File.Exists(source)) throw new FileNotFoundException("A imagem de origem não existe.", source);
        if (Path.GetFullPath(source).Equals(Path.GetFullPath(destination), StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("A cópia precisa usar outro caminho.");
        if (File.Exists(destination)) throw new IOException("O destino já existe.");
        if (!removeMetadata)
        {
            File.Copy(source, destination);
            return;
        }
        if (Path.GetExtension(source).Equals(".jxl", StringComparison.OrdinalIgnoreCase))
        {
            var tools = JpegXlTools.Find() ?? throw new InvalidDataException("A libjxl não está disponível.");
            var preview = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N") + ".apng");
            try
            {
                tools.DecodePreview(source, preview, token);
                tools.Encode(preview, destination, 0, 7, token);
            }
            finally { File.Delete(preview); }
            return;
        }
        if (Path.GetExtension(source).Equals(".svg", StringComparison.OrdinalIgnoreCase))
        {
            File.WriteAllText(destination, Core.Player.PlayerSvgSanitizer.Sanitize(File.ReadAllText(source)));
            return;
        }
        using var images = new MagickImageCollection(source);
        foreach (var image in images)
        {
            token.ThrowIfCancellationRequested();
            image.Strip();
        }
        images.Write(destination);
    }
}
