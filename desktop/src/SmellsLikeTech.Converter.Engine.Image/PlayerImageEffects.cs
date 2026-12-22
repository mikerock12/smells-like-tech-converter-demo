using SkiaSharp;

namespace SmellsLikeTech.Converter.Engine.Image;

public static class PlayerImageEffects
{
    public static byte[] Apply(byte[] png, double exposure, double gamma, double temperature)
    {
        using var source = SKBitmap.Decode(png) ?? throw new InvalidDataException("Prévia inválida.");
        var gain = Math.Pow(2, exposure);
        var warm = temperature / 4;
        for (var y = 0; y < source.Height; y++)
        for (var x = 0; x < source.Width; x++)
        {
            var pixel = source.GetPixel(x, y);
            byte Adjust(byte channel, double offset)
            {
                var linear = Math.Pow(channel / 255.0, 1 / gamma) * gain + offset;
                return (byte)Math.Clamp(Math.Round(linear * 255), 0, 255);
            }
            source.SetPixel(x, y, new SKColor(Adjust(pixel.Red, warm), Adjust(pixel.Green, 0), Adjust(pixel.Blue, -warm), pixel.Alpha));
        }
        using var image = SKImage.FromBitmap(source);
        return image.Encode(SKEncodedImageFormat.Png, 100).ToArray();
    }
}
