namespace SmellsLikeTech.Converter.Engine.Image;

/// <summary>
/// Os ajustes de uma camada do editor de imagem (documento .sltimage v2). Os nomes são os do
/// JSON (camelCase pelo serializador web).
/// </summary>
public sealed record ImageAdjust
{
    public double Exposicao { get; init; }
    public double Brilho { get; init; }
    public double Contraste { get; init; } = 1;
    public double Saturacao { get; init; } = 1;
    public double Vibrance { get; init; }
    public double Temperatura { get; init; }
    public double Matiz { get; init; }
    public double Realces { get; init; }
    public double Sombras { get; init; }
    public double Brancos { get; init; }
    public double Pretos { get; init; }
    public double Gama { get; init; } = 1;
    [System.Text.Json.Serialization.JsonIgnore(Condition = System.Text.Json.Serialization.JsonIgnoreCondition.Never)]
    public ImageCurves? Curvas { get; init; }
    [System.Text.Json.Serialization.JsonIgnore(Condition = System.Text.Json.Serialization.JsonIgnoreCondition.Never)]
    public ImageHslBand[]? Hsl { get; init; }
    public double Vinheta { get; init; }
    public double Granulacao { get; init; }
    public double Nitidez { get; init; }
    public double Desfoque { get; init; }

    public bool IsNeutral => Exposicao == 0 && Brilho == 0 && Contraste == 1 && Saturacao == 1 && Vibrance == 0 && Temperatura == 0 && Matiz == 0 &&
        Realces == 0 && Sombras == 0 && Brancos == 0 && Pretos == 0 && Gama == 1 && Curvas is null && Hsl is null && Vinheta == 0 && Granulacao == 0 &&
        Nitidez == 0 && Desfoque == 0;
}

public sealed record ImageCurves(double[][]? Rgb = null, double[][]? R = null, double[][]? G = null, double[][]? B = null);
public sealed record ImageHslBand(double H, double S, double L);

/// <summary>
/// A matemática de pixel do editor: espelho de packages/converter-core/imagem-documento.mjs,
/// conferido por imagem-casos.json (a mesma conta no site, no Windows e no Android).
/// </summary>
public static class ImageAdjustments
{
    public static readonly double[] HslCenters = [0, 30, 60, 120, 180, 240, 270, 300];

    private static double Clamp(double v, double a, double b) => v < a ? a : v > b ? b : v;
    public static double ToLinear(double c) => c <= 0.04045 ? c / 12.92 : Math.Pow((c + 0.055) / 1.055, 2.4);
    public static double ToSrgb(double c) => c <= 0.0031308 ? c * 12.92 : 1.055 * Math.Pow(c, 1 / 2.4) - 0.055;

    /// <summary>Interpolação monótona (Fritsch–Carlson), como curvaMonotona do JS.</summary>
    public static Func<double, double> MonotoneCurve(double[][] points)
    {
        var n = points.Length;
        var xs = points.Select(p => p[0]).ToArray();
        var ys = points.Select(p => p[1]).ToArray();
        var d = new double[n - 1];
        var m = new double[n];
        for (var i = 0; i < n - 1; i++) d[i] = (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]);
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (var i = 1; i < n - 1; i++) m[i] = d[i - 1] * d[i] <= 0 ? 0 : (d[i - 1] + d[i]) / 2;
        for (var i = 0; i < n - 1; i++)
        {
            if (d[i] == 0) { m[i] = 0; m[i + 1] = 0; continue; }
            var a = m[i] / d[i];
            var b = m[i + 1] / d[i];
            var s = a * a + b * b;
            if (s > 9) { var t = 3 / Math.Sqrt(s); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i]; }
        }
        return x =>
        {
            if (x <= xs[0]) return ys[0];
            if (x >= xs[n - 1]) return ys[n - 1];
            var i = 0;
            while (i < n - 2 && x > xs[i + 1]) i++;
            var h = xs[i + 1] - xs[i];
            var t = (x - xs[i]) / h;
            var t2 = t * t;
            var t3 = t2 * t;
            return (2 * t3 - 3 * t2 + 1) * ys[i] + (t3 - 2 * t2 + t) * h * m[i] + (-2 * t3 + 3 * t2) * ys[i + 1] + (t3 - t2) * h * m[i + 1];
        };
    }

    public static double[][] ToneTables(ImageAdjust a)
    {
        var lo = -0.2 * a.Pretos;
        var hi = 1 - 0.2 * a.Brancos;
        Func<double, double>? Curve(double[][]? p) => p is null ? null : MonotoneCurve(p);
        var crgb = Curve(a.Curvas?.Rgb);
        Func<double, double>?[] canais = [Curve(a.Curvas?.R), Curve(a.Curvas?.G), Curve(a.Curvas?.B)];
        var baseTable = new double[256];
        for (var i = 0; i < 256; i++)
        {
            var x = i / 255.0;
            x = (x - lo) / (hi - lo);
            x = Clamp(x, 0, 1);
            x += 0.5 * a.Sombras * 4 * x * (1 - x) * (1 - x) + 0.5 * a.Realces * 4 * x * x * (1 - x);
            x += a.Brilho * x * (1 - x);
            x = (x - 0.5) * a.Contraste + 0.5;
            x = Clamp(x, 0, 1);
            if (a.Gama != 1) x = Math.Pow(x, 1 / a.Gama);
            if (crgb is not null) x = Clamp(crgb(x), 0, 1);
            baseTable[i] = x;
        }
        return canais.Select(c => baseTable.Select(v => c is null ? v : Clamp(c(v), 0, 1)).ToArray()).ToArray();
    }

    private static double Sample(double[] table, double x)
    {
        var p = Clamp(x, 0, 1) * 255;
        var i = (int)Math.Floor(p);
        if (i >= 255) return table[255];
        var f = p - i;
        return table[i] + (table[i + 1] - table[i]) * f;
    }

    private static (double H, double S, double L) RgbToHsl(double r, double g, double b)
    {
        var max = Math.Max(r, Math.Max(g, b));
        var min = Math.Min(r, Math.Min(g, b));
        var l = (max + min) / 2;
        if (max == min) return (0, 0, l);
        var d = max - min;
        var s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
        double h;
        if (max == r) h = (g - b) / d + (g < b ? 6 : 0);
        else if (max == g) h = (b - r) / d + 2;
        else h = (r - g) / d + 4;
        return (h * 60, s, l);
    }

    private static (double R, double G, double B) HslToRgb(double h, double s, double l)
    {
        if (s == 0) return (l, l, l);
        var q = l < 0.5 ? l * (1 + s) : l + s - l * s;
        var p = 2 * l - q;
        double Channel(double t)
        {
            var u = t;
            if (u < 0) u += 1;
            if (u > 1) u -= 1;
            if (u < 1.0 / 6) return p + (q - p) * 6 * u;
            if (u < 1.0 / 2) return q;
            if (u < 2.0 / 3) return p + (q - p) * (2.0 / 3 - u) * 6;
            return p;
        }
        // Como o % do JavaScript: o resto tem o sinal do dividendo.
        var hh = ((h % 360 + 360) % 360) / 360;
        return (Channel(hh + 1.0 / 3), Channel(hh), Channel(hh - 1.0 / 3));
    }

    private static double[] HslWeights(double h)
    {
        var n = HslCenters.Length;
        var w = new double[n];
        for (var i = 0; i < n; i++)
        {
            var c = HslCenters[i];
            var prev = HslCenters[(i + n - 1) % n];
            var next = HslCenters[(i + 1) % n];
            var dist = (h - c + 540) % 360 - 180;
            var width = dist < 0 ? (c - prev + 360) % 360 : (next - c + 360) % 360;
            w[i] = Math.Max(0, 1 - Math.Abs(dist) / width);
        }
        return w;
    }

    public static (double R, double G, double B) AdjustColor(double r, double g, double b, ImageAdjust a, double[][]? tables = null)
    {
        tables ??= ToneTables(a);
        var lr = ToLinear(r);
        var lg = ToLinear(g);
        var lb = ToLinear(b);
        if (a.Exposicao != 0) { var k = Math.Pow(2, a.Exposicao); lr *= k; lg *= k; lb *= k; }
        if (a.Temperatura != 0 || a.Matiz != 0)
        {
            lr *= 1 + 0.2 * a.Temperatura;
            lb *= 1 - 0.2 * a.Temperatura;
            lg *= 1 - 0.2 * a.Matiz;
        }
        var sr = Sample(tables[0], ToSrgb(Clamp(lr, 0, 1)));
        var sg = Sample(tables[1], ToSrgb(Clamp(lg, 0, 1)));
        var sb = Sample(tables[2], ToSrgb(Clamp(lb, 0, 1)));
        if (a.Saturacao != 1 || a.Vibrance != 0)
        {
            var lum = 0.2126 * sr + 0.7152 * sg + 0.0722 * sb;
            var atual = Math.Max(sr, Math.Max(sg, sb)) - Math.Min(sr, Math.Min(sg, sb));
            var k = a.Saturacao * (1 + a.Vibrance * (1 - atual));
            sr = lum + (sr - lum) * k;
            sg = lum + (sg - lum) * k;
            sb = lum + (sb - lum) * k;
        }
        sr = Clamp(sr, 0, 1);
        sg = Clamp(sg, 0, 1);
        sb = Clamp(sb, 0, 1);
        if (a.Hsl is { } hsl)
        {
            var (h, s, l) = RgbToHsl(sr, sg, sb);
            if (s > 0)
            {
                var w = HslWeights(h);
                double dh = 0, ds = 0, dl = 0;
                for (var i = 0; i < w.Length; i++)
                {
                    if (w[i] == 0) continue;
                    dh += w[i] * hsl[i].H;
                    ds += w[i] * hsl[i].S;
                    dl += w[i] * hsl[i].L;
                }
                (sr, sg, sb) = HslToRgb(h + dh, Clamp(s * (1 + ds), 0, 1), Clamp(l + dl * s * 0.5, 0, 1));
            }
        }
        return (sr, sg, sb);
    }

    /// <summary>Ruído determinístico em [-1, 1] (hash de 32 bits, igual ao Math.imul do JS).</summary>
    public static double Noise(int x, int y, uint seed)
    {
        unchecked
        {
            var h = (uint)x * 0x27d4eb2dU ^ (uint)y * 0x165667b1U ^ seed;
            h = (h ^ (h >> 15)) * 0x85ebca6bU;
            h ^= h >> 13;
            h *= 0xc2b2ae35U;
            h ^= h >> 16;
            return (h & 0xffff) / 32767.5 - 1;
        }
    }

    /// <summary>FNV-1a de 32 bits do id (sobre as unidades UTF-16, como charCodeAt).</summary>
    public static uint SeedOf(string id)
    {
        unchecked
        {
            var h = 0x811c9dc5U;
            foreach (var ch in id) h = (h ^ ch) * 0x01000193U;
            return h;
        }
    }

    private static double[] Gauss(double[] channel, int w, int h, double sigma)
    {
        if (!(sigma > 0)) return channel;
        var radius = (int)Math.Ceiling(3 * sigma);
        var kernel = new double[2 * radius + 1];
        double sum = 0;
        for (var i = -radius; i <= radius; i++) { kernel[i + radius] = Math.Exp(-(i * i) / (2 * sigma * sigma)); sum += kernel[i + radius]; }
        for (var i = 0; i < kernel.Length; i++) kernel[i] /= sum;
        var mid = new double[channel.Length];
        var outp = new double[channel.Length];
        for (var y = 0; y < h; y++)
            for (var x = 0; x < w; x++)
            {
                double v = 0;
                for (var k = -radius; k <= radius; k++) v += kernel[k + radius] * channel[y * w + Math.Clamp(x + k, 0, w - 1)];
                mid[y * w + x] = v;
            }
        for (var y = 0; y < h; y++)
            for (var x = 0; x < w; x++)
            {
                double v = 0;
                for (var k = -radius; k <= radius; k++) v += kernel[k + radius] * mid[Math.Clamp(y + k, 0, h - 1) * w + x];
                outp[y * w + x] = v;
            }
        return outp;
    }

    /// <summary>
    /// Acima de σ = 2 a gaussiana exata custa (6σ + 1) contas por pixel e travava a exportação de
    /// fotos grandes: três caixas separáveis dão o mesmo desfoque em tempo linear. A mesma conta, na
    /// mesma ordem, do <c>desfocar</c> do núcleo JS e do Kotlin.
    /// </summary>
    public static double[] Blur(double[] channel, int w, int h, double sigma)
    {
        if (!(sigma > 2)) return Gauss(channel, w, h, sigma);
        var ideal = Math.Sqrt(4 * sigma * sigma + 1);
        var small = Math.Max(1, (int)Math.Floor(ideal) | 1);
        if (small > ideal) small -= 2;
        var larger = Math.Clamp((int)((3 * (4 * sigma * sigma + 1 - small * small)) / (4 * small + 4) + 0.5), 0, 3);
        var outp = (double[])channel.Clone();
        var temp = new double[channel.Length];
        static void Box(double[] from, double[] to, int lines, int size, int step, int stride, int radius)
        {
            double divisor = 2 * radius + 1;
            var last = size - 1;
            for (var line = 0; line < lines; line++)
            {
                var b = line * stride;
                double sum = 0;
                for (var i = -radius; i <= radius; i++) sum += from[b + Math.Clamp(i, 0, last) * step];
                for (var i = 0; i <= last; i++)
                {
                    to[b + i * step] = sum / divisor;
                    sum += from[b + Math.Min(i + radius + 1, last) * step] - from[b + Math.Max(i - radius, 0) * step];
                }
            }
        }
        for (var i = 0; i < 3; i++)
        {
            var radius = (small - 1) / 2 + (i < larger ? 1 : 0);
            Box(outp, temp, h, w, 1, w, radius);
            Box(temp, outp, w, h, w, 1, radius);
        }
        return outp;
    }

    /// <summary>A camada inteira (RGBA8 sem pré-multiplicar) pelos ajustes, no lugar.</summary>
    public static void Apply(Span<byte> pixels, int w, int h, ImageAdjust a, uint seed)
    {
        if (a.IsNeutral) return;
        var tables = ToneTables(a);
        var n = w * h;
        double[][] c = [new double[n], new double[n], new double[n]];
        var cx = (w - 1) / 2.0;
        var cy = (h - 1) / 2.0;
        var half = Math.Sqrt(cx * cx + cy * cy);
        if (half == 0) half = 1;
        for (var i = 0; i < n; i++)
        {
            var (r, g, b) = AdjustColor(pixels[i * 4] / 255.0, pixels[i * 4 + 1] / 255.0, pixels[i * 4 + 2] / 255.0, a, tables);
            c[0][i] = r;
            c[1][i] = g;
            c[2][i] = b;
        }
        if (a.Desfoque > 0) for (var k = 0; k < 3; k++) c[k] = Blur(c[k], w, h, a.Desfoque / 2);
        if (a.Nitidez > 0)
            for (var k = 0; k < 3; k++)
            {
                var soft = Gauss(c[k], w, h, 1);
                for (var i = 0; i < n; i++) c[k][i] += a.Nitidez * (c[k][i] - soft[i]);
            }
        for (var y = 0; y < h; y++)
            for (var x = 0; x < w; x++)
            {
                var i = y * w + x;
                double r = c[0][i], g = c[1][i], b = c[2][i];
                if (a.Vinheta != 0)
                {
                    var d = Math.Sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / half;
                    var t = Clamp((d - 0.4) / 0.6, 0, 1);
                    var m = t * t * (3 - 2 * t);
                    if (a.Vinheta > 0) { var k = 1 - 0.8 * a.Vinheta * m; r *= k; g *= k; b *= k; }
                    else { var k = -0.8 * a.Vinheta * m; r += (1 - r) * k; g += (1 - g) * k; b += (1 - b) * k; }
                }
                if (a.Granulacao > 0)
                {
                    var v = a.Granulacao * 0.15 * Noise(x, y, seed);
                    r += v; g += v; b += v;
                }
                pixels[i * 4] = (byte)Math.Floor(Clamp(r, 0, 1) * 255 + 0.5);
                pixels[i * 4 + 1] = (byte)Math.Floor(Clamp(g, 0, 1) * 255 + 0.5);
                pixels[i * 4 + 2] = (byte)Math.Floor(Clamp(b, 0, 1) * 255 + 0.5);
            }
    }

    /// <summary>Cobertura (0 a 1) de uma máscara por gradiente num ponto da tela.</summary>
    public static double GradientCoverage(ImageMask m, double x, double y)
    {
        double v;
        if (m.Tipo == "linear")
        {
            var dx = m.X1!.Value - m.X0!.Value;
            var dy = m.Y1!.Value - m.Y0!.Value;
            var len = dx * dx + dy * dy;
            if (len == 0) len = 1;
            var t = Clamp(((x - m.X0.Value) * dx + (y - m.Y0!.Value) * dy) / len, 0, 1);
            v = 1 - t * t * (3 - 2 * t);
        }
        else
        {
            var ex = (x - m.Cx!.Value) / m.Rx!.Value;
            var ey = (y - m.Cy!.Value) / m.Ry!.Value;
            var d = Math.Sqrt(ex * ex + ey * ey);
            var inside = 1 - m.Suavidade!.Value;
            var t = Clamp((d - inside) / Math.Max(1e-6, 1 - inside), 0, 1);
            v = 1 - t * t * (3 - 2 * t);
        }
        return m.Invertida ? 1 - v : v;
    }

    public static double[][] PerspectiveCorners(double w, double h, double[]? p) =>
        [[0 + (p?[0] ?? 0), 0 + (p?[1] ?? 0)], [w + (p?[2] ?? 0), 0 + (p?[3] ?? 0)], [w + (p?[4] ?? 0), h + (p?[5] ?? 0)], [0 + (p?[6] ?? 0), h + (p?[7] ?? 0)]];

    /// <summary>A homografia do retângulo w × h para os 4 cantos (3×3 por linhas), como homografia do JS.</summary>
    public static double[] Homography(double w, double h, double[][] c)
    {
        double x0 = c[0][0], y0 = c[0][1], x1 = c[1][0], y1 = c[1][1], x2 = c[2][0], y2 = c[2][1], x3 = c[3][0], y3 = c[3][1];
        var dx1 = x1 - x2;
        var dx2 = x3 - x2;
        var dy1 = y1 - y2;
        var dy2 = y3 - y2;
        var sx = x0 - x1 + x2 - x3;
        var sy = y0 - y1 + y2 - y3;
        var det = dx1 * dy2 - dx2 * dy1;
        if (det == 0) det = 1e-12;
        var g = (sx * dy2 - dx2 * sy) / det;
        var hh = (dx1 * sy - sx * dy1) / det;
        var a = x1 - x0 + g * x1;
        var b = x3 - x0 + hh * x3;
        var d = y1 - y0 + g * y1;
        var e = y3 - y0 + hh * y3;
        return [a / w, b / h, x0, d / w, e / h, y0, g / w, hh / h, 1];
    }
}
