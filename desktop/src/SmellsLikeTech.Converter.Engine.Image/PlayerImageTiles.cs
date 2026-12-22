using ImageMagick;

namespace SmellsLikeTech.Converter.Engine.Image;

public sealed class PlayerImageTiles
{
    public const int Size = 512;
    public const int Capacity = 16;
    private readonly Dictionary<string, byte[]> cache = [];
    private readonly Queue<string> order = [];

    public byte[] Get(byte[] png, int x, int y, int width, int height)
    {
        var key = $"{x}:{y}:{width}:{height}";
        if (cache.TryGetValue(key, out var found) && found is not null) return found;
        using var image = new MagickImage(png);
        if (x < 0 || y < 0 || width < 1 || height < 1 || width > Size || height > Size || x >= image.Width || y >= image.Height) throw new ArgumentOutOfRangeException(nameof(x));
        var cropWidth = (uint)Math.Min(width, (int)image.Width - x);
        var cropHeight = (uint)Math.Min(height, (int)image.Height - y);
        image.Crop(new MagickGeometry(x, y, cropWidth, cropHeight));
        image.ResetPage();
        if (cropWidth != Size || cropHeight != Size) image.Extent(Size, Size, Gravity.Northwest, MagickColors.Transparent);
        image.Depth = 8;
        using var stream = new MemoryStream();
        image.Write(stream, MagickFormat.Png);
        var output = stream.ToArray();
        cache[key] = output;
        order.Enqueue(key);
        while (cache.Count > Capacity && order.TryDequeue(out var oldest)) cache.Remove(oldest);
        return output;
    }

    public void Clear() { cache.Clear(); order.Clear(); }
}
