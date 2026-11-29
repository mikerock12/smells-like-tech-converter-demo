namespace SmellsLikeTech.Converter.Core.Media;

/// <summary>
/// JPEG XL: os perfis de saída e a conta distância ↔ qualidade da libjxl. Espelho de
/// packages/converter-core/jxl.mjs, conferido por jxl-casos.json.
/// </summary>
public static class JpegXlProfiles
{
    public sealed record Profile(string Id, string Label, double? Distance, int Effort);

    /// <summary>Os perfis de teste do plano JXL (seção 4.3), mais o JPEG reversível (só Windows e Android).</summary>
    public static readonly IReadOnlyList<Profile> All =
    [
        new("qualidade", "Pela barra de qualidade", null, 7),
        new("sem-perdas", "Sem perdas dos pixels", 0, 7),
        new("fidelidade", "Fidelidade máxima", 0.5, 7),
        new("alta", "Alta qualidade", 1, 7),
        new("compacto", "Compacto", 2, 7),
    ];

    public const string ReversibleJpeg = "jpeg-reversivel";

    public sealed record Parameters(string Profile, double Distance, double Quality, int Effort, bool Lossless, int Bits);

    private static double Round4(double v) => Math.Floor(v * 1e4 + 0.5) / 1e4;

    /// <summary>JxlEncoderDistanceFromQuality (libjxl): quality 0–100 → distance.</summary>
    public static double DistanceFromQuality(double quality)
    {
        var q = Math.Clamp(double.IsFinite(quality) ? quality : 0, 0, 100);
        if (q >= 100) return 0;
        if (q >= 30) return Round4(0.1 + (100 - q) * 0.09);
        return Round4(53.0 / 3000 * q * q - 23.0 / 20 * q + 25);
    }

    /// <summary>A inversa, para os motores que só aceitam quality.</summary>
    public static double QualityFromDistance(double distance)
    {
        var d = Math.Max(0, double.IsFinite(distance) ? distance : 0);
        if (d == 0) return 100;
        if (d <= 6.4) return Round4(Math.Clamp(100 - (d - 0.1) / 0.09, 30, 99.9999));
        const double a = 53.0 / 3000, b = -23.0 / 20;
        var c = 25 - d;
        var q = (-b - Math.Sqrt(Math.Max(0, b * b - 4 * a * c))) / (2 * a);
        return Round4(Math.Clamp(q, 0, 30));
    }

    public static Parameters Resolve(string? profile, double quality = 90, int? effort = null, int bits = 8)
    {
        var p = All.FirstOrDefault(x => x.Id == profile) ?? All[0];
        var q = Math.Clamp((int)Math.Floor(quality + 0.5), 1, 100);
        var distance = p.Distance ?? DistanceFromQuality(q);
        var e = Math.Clamp((int)Math.Floor((effort ?? p.Effort) + 0.5), 1, 9);
        return new Parameters(p.Id, distance, QualityFromDistance(distance), e, distance == 0, bits == 16 ? 16 : 8);
    }
}
