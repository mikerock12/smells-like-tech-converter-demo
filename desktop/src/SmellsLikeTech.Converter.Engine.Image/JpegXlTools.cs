using System.Diagnostics;
using System.Globalization;
using SmellsLikeTech.Converter.Core;

namespace SmellsLikeTech.Converter.Engine.Image;

/// <summary>
/// As ferramentas oficiais da libjxl (cjxl, djxl, jxlinfo, v0.13.0, BSD-3), para o que o
/// Magick.NET não faz: o JPEG reversível (JPEG → JXL → o mesmo JPEG, byte a byte) e o JXL
/// animado de/para GIF e APNG. Ficam em <c>ferramentas/libjxl</c> ao lado do aplicativo (o
/// instalador leva) ou, no desenvolvimento, em <c>build/nativo/libjxl/v0.13.0</c>
/// (<c>pwsh scripts/libjxl-windows.ps1</c>). <c>SLT_LIBJXL</c> aponta outra pasta.
/// </summary>
public sealed class JpegXlTools
{
    public string Folder { get; }
    private JpegXlTools(string folder) => Folder = folder;

    private string Tool(string name) => Path.Combine(Folder, name + ".exe");

    /// <summary>As ferramentas desta máquina, ou nulo (o recurso some da interface).</summary>
    public static JpegXlTools? Find()
    {
        var candidates = new List<string>();
        if (Environment.GetEnvironmentVariable("SLT_LIBJXL") is { Length: > 0 } env) candidates.Add(env);
        candidates.Add(Path.Combine(AppContext.BaseDirectory, "ferramentas", "libjxl"));
        for (var d = new DirectoryInfo(AppContext.BaseDirectory); d is not null; d = d.Parent)
            candidates.Add(Path.Combine(d.FullName, "build", "nativo", "libjxl", "v0.13.0"));
        foreach (var c in candidates)
            if (File.Exists(Path.Combine(c, "cjxl.exe")) && File.Exists(Path.Combine(c, "djxl.exe")) && File.Exists(Path.Combine(c, "jxlinfo.exe"))) return new JpegXlTools(c);
        return null;
    }

    private static (int Code, string Output) Run(string exe, IEnumerable<string> args, CancellationToken token)
    {
        var info = new ProcessStartInfo(exe) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true };
        foreach (var a in args) info.ArgumentList.Add(a);
        using var process = Process.Start(info) ?? throw new ConversionException("jxl_codec_unavailable", "Não foi possível iniciar as ferramentas da libjxl.");
        using var registro = token.Register(() => { try { process.Kill(true); } catch (InvalidOperationException) { } });
        var saida = process.StandardOutput.ReadToEndAsync(token);
        var erros = process.StandardError.ReadToEndAsync(token);
        process.WaitForExit();
        token.ThrowIfCancellationRequested();
        return (process.ExitCode, saida.Result + erros.Result);
    }

    /// <summary>O que o jxlinfo diz do arquivo (animação, profundidade, dados de reconstrução do JPEG).</summary>
    public string Info(string jxl, CancellationToken token = default) => Run(Tool("jxlinfo"), [jxl], token).Output;

    public bool HasJpegReconstruction(string jxl, CancellationToken token = default) =>
        Info(jxl, token).Contains("JPEG bitstream reconstruction data available", StringComparison.OrdinalIgnoreCase);

    public bool IsAnimated(string jxl, CancellationToken token = default) =>
        Info(jxl, token).Contains("JPEG XL animation", StringComparison.OrdinalIgnoreCase);

    /// <summary>JPEG → JXL guardando o JPEG inteiro (lossless_jpeg): o djxl devolve os mesmos bytes.</summary>
    public void JpegToJxl(string jpeg, string jxl, int effort, CancellationToken token = default)
    {
        var (code, output) = Run(Tool("cjxl"), [jpeg, jxl, "--lossless_jpeg=1", $"--effort={Math.Clamp(effort, 1, 9)}", "--quiet"], token);
        if (code != 0 || !File.Exists(jxl)) throw new ConversionException("jxl_encode_failed", $"A libjxl não conseguiu guardar o JPEG: {Last(output)}");
    }

    /// <summary>JXL feito de um JPEG → o JPEG original, byte a byte.</summary>
    public void JxlToJpeg(string jxl, string jpeg, CancellationToken token = default)
    {
        var (code, output) = Run(Tool("djxl"), [jxl, jpeg, "--quiet"], token);
        if (code != 0 || !File.Exists(jpeg)) throw new ConversionException("jxl_decode_failed", $"A libjxl não conseguiu reconstruir o JPEG: {Last(output)}");
    }

    /// <summary>GIF ou APNG (animados ou não) → JXL, com a distância e o esforço pedidos.</summary>
    public void Encode(string input, string jxl, double distance, int effort, CancellationToken token = default)
    {
        var (code, output) = Run(Tool("cjxl"), [input, jxl, "-d", distance.ToString("0.####", CultureInfo.InvariantCulture), $"--effort={Math.Clamp(effort, 1, 9)}", "--quiet"], token);
        if (code != 0 || !File.Exists(jxl)) throw new ConversionException("jxl_encode_failed", $"A libjxl não conseguiu gravar o JPEG XL: {Last(output)}");
    }

    /// <summary>Prévia SDR em sRGB, com tone mapping explícito e até 16 bits por canal.</summary>
    public void DecodePreview(string jxl, string png, CancellationToken token = default, int downsampling = 1)
    {
        var (code, output) = Run(Tool("djxl"), [jxl, png, "--bits_per_sample=16", "--display_nits=250",
            "--color_space=RGB_D65_SRG_Per_SRG", $"--downsampling={Math.Clamp(downsampling, 1, 8)}", "--quiet"], token);
        if (code != 0 || !File.Exists(png)) throw new ConversionException("jxl_decode_failed", $"A libjxl não conseguiu gerar a prévia SDR: {Last(output)}");
    }

    public void ExtractMetadata(string jxl, string destination, string format, CancellationToken token = default)
    {
        if (format is not ("exif" or "xmp" or "jumbf")) throw new ArgumentException("Formato de metadados inválido.", nameof(format));
        var (code, output) = Run(Tool("djxl"), [jxl, destination, "--output_format", format, "--quiet"], token);
        if (code != 0) throw new ConversionException("jxl_metadata_failed", $"A libjxl não conseguiu extrair {format}: {Last(output)}");
    }

    /// <summary>JXL (animado ou não) → PNG/APNG, na profundidade pedida (8 ou 16).</summary>
    public void Decode(string jxl, string png, int bits, CancellationToken token = default)
    {
        var (code, output) = Run(Tool("djxl"), [jxl, png, $"--bits_per_sample={(bits == 16 ? 16 : 8)}", "--quiet"], token);
        if (code != 0 || !File.Exists(png)) throw new ConversionException("jxl_decode_failed", $"A libjxl não conseguiu ler o JPEG XL: {Last(output)}");
    }

    private static string Last(string output) => output.Trim().Split('\n').LastOrDefault()?.Trim() ?? "";
}
