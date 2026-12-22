namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>
/// Enquadramento e zoom das imagens no SLT Player. Espelho de packages/converter-core/player-zoom.mjs
/// (e do ZoomDaImagem.kt), conferido por player-zoom-casos.json.
/// </summary>
public static class PlayerImageZoom
{
    public const double Minimum = 0.05;
    public const double Maximum = 16;
    public const double WheelStep = 1.15;

    /// <summary>Escala que faz a imagem caber inteira na caixa, considerando o giro de 90° ou 270°.</summary>
    public static double Fit(double boxWidth, double boxHeight, double imageWidth, double imageHeight, double rotation = 0, bool enlarge = false)
    {
        if (!(boxWidth > 0 && boxHeight > 0 && imageWidth > 0 && imageHeight > 0)) return 1;
        var turned = Math.Abs((long)Math.Round(rotation, MidpointRounding.AwayFromZero)) % 180 == 90;
        var width = turned ? imageHeight : imageWidth;
        var height = turned ? imageWidth : imageHeight;
        var scale = Math.Min(boxWidth / width, boxHeight / height);
        return enlarge ? scale : Math.Min(1, scale);
    }

    /// <summary>Fator de um giro da roda: passos positivos aproximam (até 5 passos por evento).</summary>
    public static double WheelFactor(double steps)
    {
        if (!double.IsFinite(steps) || steps == 0) return 1;
        return Math.Pow(WheelStep, Math.Clamp(steps, -5, 5));
    }

    /// <summary>Zoom em torno de um ponto (cursor ou pinça); pan e ponto medidos a partir do centro, em pixels de tela.</summary>
    public static (double Zoom, double PanX, double PanY) AtPoint(double zoom, double panX, double panY, double pointX, double pointY,
        double factor, double minimum = Minimum, double maximum = Maximum)
    {
        var next = Math.Clamp(zoom * factor, minimum, maximum);
        if (next <= 1) return (next, 0, 0);
        var ratio = next / zoom;
        return (next, pointX - (pointX - panX) * ratio, pointY - (pointY - panY) * ratio);
    }
}
