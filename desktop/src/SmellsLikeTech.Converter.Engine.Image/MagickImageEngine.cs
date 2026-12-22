using ImageMagick;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;

namespace SmellsLikeTech.Converter.Engine.Image;

/// <summary>
/// Motor de imagens sobre ImageMagick: converter, redimensionar, recortar, mudar proporcao,
/// girar, espelhar, comprimir, tratar transparencia e limpar metadados.
/// </summary>
public sealed class MagickImageEngine(IConverterLog log) : IConversionEngine
{
    public string Name => "ImageMagick";

    public bool CanExecute(string operation) => operation is OperationIds.ImageConvert or OperationIds.ImageProjectRender;

    public Task<EngineResult> ExecuteAsync(EngineContext context, CancellationToken cancellationToken)
    {
        if (context.Job.Options is ImageProjectOptions projectOptions)
            return Task.Run(() => RenderProject(context, projectOptions, cancellationToken), cancellationToken);
        if (context.Job.Options is not ImageConvertOptions options)
        {
            throw new ConversionException("operation_not_available", "Opções inválidas para conversão de imagem.");
        }

        var inputPath = context.Job.InputPath
            ?? throw new ConversionException("missing_input", "Esta operação precisa de um arquivo de imagem.");

        options.Validate();
        cancellationToken.ThrowIfCancellationRequested();

        // O processamento e sincrono e rapido; roda fora da thread da interface.
        return Task.Run(() => Convert(context, inputPath, options, cancellationToken), cancellationToken);
    }

    private static EngineResult RenderProject(EngineContext context, ImageProjectOptions options, CancellationToken token)
    {
        options.Validate();
        using var source = File.OpenRead(context.Job.InputPath ?? throw new ConversionException("missing_input", "Escolha um projeto .sltimage."));
        context.Progress.Report(JobProgress.At(0.1, JobStage.PreparingInput));
        var project = ImageProject.Open(source);
        token.ThrowIfCancellationRequested();
        context.Progress.Report(JobProgress.At(0.4, JobStage.Encoding));
        var bytes = project.Render(ResolveFormat(options.OutputFormat));
        token.ThrowIfCancellationRequested();
        var output = context.Workspace.OutputPath("result." + options.OutputExtension);
        context.Progress.Report(JobProgress.At(0.9, JobStage.WritingOutput));
        File.WriteAllBytes(output, bytes);
        return new EngineResult([output], options.Summary());
    }

    private EngineResult Convert(
        EngineContext context,
        string inputPath,
        ImageConvertOptions options,
        CancellationToken cancellationToken)
    {
        context.Progress.Report(JobProgress.At(0.05, JobStage.PreparingInput));

        // JPEG XL sem passar pelos pixels: JPEG reversível, JPEG original de volta e animação.
        if (ConvertWithLibjxl(context, inputPath, options, cancellationToken) is { } direto) return direto;

        using var image = ReadImage(inputPath);
        cancellationToken.ThrowIfCancellationRequested();

        context.Progress.Report(JobProgress.At(0.25, JobStage.Encoding));
        ApplyOrientation(image, options);
        cancellationToken.ThrowIfCancellationRequested();

        context.Progress.Report(JobProgress.At(0.45, JobStage.Encoding));
        ApplyGeometry(image, options);
        cancellationToken.ThrowIfCancellationRequested();

        context.Progress.Report(JobProgress.At(0.7, JobStage.Encoding));
        ApplyOutputSettings(image, options);

        var output = context.Workspace.OutputPath($"result.{options.OutputExtension}");
        context.Progress.Report(JobProgress.At(0.85, JobStage.WritingOutput));

        try
        {
            image.Write(output, ResolveFormat(options.OutputFormat));
        }
        catch (MagickException exception)
        {
            log.Error("image_write_failed", $"{context.Job.Id:N} · falha ao gravar {options.OutputFormat}", exception);
            throw new ConversionException("image_write_failed", "Não foi possível gravar a imagem convertida.", exception);
        }

        context.Progress.Report(JobProgress.At(1, JobStage.WritingOutput));

        var inputSize = new FileInfo(inputPath).Length;
        var outputSize = new FileInfo(output).Length;
        return new EngineResult(
            [output],
            $"{image.Width}x{image.Height} · {MediaInfo.FormatBytes(inputSize)} → {MediaInfo.FormatBytes(outputSize)}");
    }

    private static bool StartsWith(string path, ReadOnlySpan<byte> magic)
    {
        Span<byte> head = stackalloc byte[12];
        using var stream = File.OpenRead(path);
        var n = stream.Read(head);
        return n >= magic.Length && head[..magic.Length].SequenceEqual(magic);
    }

    private static bool IsJpeg(string path) => StartsWith(path, [0xFF, 0xD8, 0xFF]);
    private static bool IsGif(string path) => StartsWith(path, "GIF8"u8);
    private static bool IsJxl(string path) => StartsWith(path, [0xFF, 0x0A]) || StartsWith(path, [0, 0, 0, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87, 0x0A]);

    /// <summary>
    /// Os caminhos da libjxl, quando cabem: JPEG reversível (o JPEG entra inteiro no JXL), JXL feito
    /// de JPEG → o mesmo JPEG, GIF animado → JXL animado e JXL animado → GIF/WebP. Nulo: segue
    /// pelo Magick.NET.
    /// </summary>
    private EngineResult? ConvertWithLibjxl(EngineContext context, string input, ImageConvertOptions options, CancellationToken token)
    {
        var reversivel = options.OutputFormat == "jxl" && options.JxlProfile == JpegXlProfiles.ReversibleJpeg;
        var tools = JpegXlTools.Find();
        if (reversivel)
        {
            if (!IsJpeg(input)) throw new ConversionException("jxl_unsupported_feature", "O JPEG reversível só aceita JPEG na entrada.");
            if (!options.KeepsGeometry) throw new ConversionException("jxl_unsupported_feature", "O JPEG reversível guarda o JPEG como está: tire as mudanças de tamanho, proporção, giro e espelho.");
            if (tools is null) throw new ConversionException("jxl_codec_unavailable", "As ferramentas da libjxl não estão instaladas: reinstale o aplicativo.");
        }
        if (tools is null) return null;
        var output = context.Workspace.OutputPath($"result.{options.OutputExtension}");
        context.Progress.Report(JobProgress.At(0.3, JobStage.Encoding));
        string nota;
        if (reversivel)
        {
            tools.JpegToJxl(input, output, options.JxlEffort, token);
            nota = "JPEG reversível: o JPEG original está inteiro dentro do JXL (o mesmo arquivo volta ao converter para JPG)";
        }
        else if (options.OutputFormat == "jpg" && options.ReconstructJpeg && options.KeepsGeometry && IsJxl(input) && tools.HasJpegReconstruction(input, token))
        {
            tools.JxlToJpeg(input, output, token);
            nota = "JPEG original reconstruído byte a byte a partir do JPEG XL";
        }
        else if (options.OutputFormat == "jxl" && options.KeepsGeometry && IsGif(input) && IsAnimatedGif(input))
        {
            var p = JpegXlProfiles.Resolve(options.JxlProfile, options.Quality, options.JxlEffort, options.BitDepth);
            tools.Encode(input, output, p.Distance, p.Effort, token);
            nota = $"GIF animado → JPEG XL animado ({(p.Lossless ? "sem perdas" : $"distância {p.Distance:0.##}")})";
        }
        else if (options.OutputFormat is "gif" or "webp" && IsJxl(input) && tools.IsAnimated(input, token))
        {
            // djxl → APNG (todos os quadros e tempos) → Magick.NET grava GIF ou WebP animado.
            // O leitor de APNG é o do aplicativo: o do Magick chama um FFmpeg do PATH, que o cliente pode não ter.
            var apng = context.Workspace.OutputPath("quadros.apng");
            tools.Decode(input, apng, 8, token);
            using var quadros = new MagickImageCollection();
            var repeticoes = (uint)Math.Max(0, PlayerApngInfo.Read(apng, int.MaxValue).Loops);
            // O GIF conta o tempo em centésimos: o arredondamento é pelo tempo acumulado, para a duração total não mudar.
            var (passo, ms) = (options.OutputFormat == "gif" ? 10 : 1, 0L);
            foreach (var quadro in PlayerApngInfo.EnumerateFrames(apng, int.MaxValue, token))
            {
                var imagem = new MagickImage(quadro.Png, MagickFormat.Png);
                quadros.Add(imagem);
                var inicio = (ms + passo / 2) / passo;
                ms += quadro.DurationMs;
                imagem.AnimationTicksPerSecond = 1000 / passo;
                imagem.AnimationDelay = (uint)((ms + passo / 2) / passo - inicio);
                imagem.AnimationIterations = repeticoes;
                ApplyGeometry(imagem, options);
            }
            // Cada quadro vem completo: com transparência, o anterior precisa sair antes do próximo, e o
            // Optimize do Magick apagaria a transparência. Só a animação opaca é otimizada.
            if (quadros.All(quadro => quadro.IsOpaque)) { if (options.OutputFormat == "gif") quadros.Optimize(); }
            else foreach (var quadro in quadros) quadro.GifDisposeMethod = GifDisposeMethod.Background;
            quadros.Write(output, ResolveFormat(options.OutputFormat));
            File.Delete(apng);
            nota = $"JPEG XL animado → {options.OutputFormat.ToUpperInvariant()} animado ({quadros.Count} quadros)";
        }
        else return null;
        context.Progress.Report(JobProgress.At(1, JobStage.WritingOutput));
        return new EngineResult([output], $"{nota} · {MediaInfo.FormatBytes(new FileInfo(input).Length)} → {MediaInfo.FormatBytes(new FileInfo(output).Length)}");
    }

    private static bool IsAnimatedGif(string path)
    {
        try { return MagickImageInfo.ReadCollection(path).Take(2).Count() > 1; }
        catch (MagickException) { return false; }
    }

    private static MagickImage ReadImage(string path)
    {
        try
        {
            return new MagickImage(path);
        }
        catch (MagickException exception)
        {
            throw new ConversionException(
                "invalid_image",
                "O arquivo não pôde ser lido como imagem válida.",
                exception);
        }
    }

    private static void ApplyOrientation(MagickImage image, ImageConvertOptions options)
    {
        image.AutoOrient();

        switch (options.Rotation)
        {
            case RotationDegrees.Clockwise90:
                image.Rotate(90);
                break;
            case RotationDegrees.Half180:
                image.Rotate(180);
                break;
            case RotationDegrees.CounterClockwise270:
                image.Rotate(270);
                break;
        }

        if (options.FlipHorizontal)
        {
            image.Flop();
        }

        if (options.FlipVertical)
        {
            image.Flip();
        }
    }

    private static void ApplyGeometry(MagickImage image, ImageConvertOptions options)
    {
        var target = ResolveTargetSize(image, options);
        if (target is null)
        {
            return;
        }

        var (width, height) = target.Value;
        var background = new MagickColor(options.BackgroundColor);

        switch (options.Fit)
        {
            case FitMode.Crop:
                image.Resize(new MagickGeometry((uint)width, (uint)height) { FillArea = true });
                image.Extent(
                    new MagickGeometry((uint)width, (uint)height),
                    Gravity.Center,
                    background);
                break;

            case FitMode.Contain:
                image.Resize(new MagickGeometry((uint)width, (uint)height));
                image.BackgroundColor = background;
                image.Extent(new MagickGeometry((uint)width, (uint)height), Gravity.Center, background);
                break;

            case FitMode.Blur:
                ApplyBlurredBackground(image, width, height);
                break;

            default:
                image.Resize(new MagickGeometry((uint)width, (uint)height) { IgnoreAspectRatio = true });
                break;
        }
    }

    private static void ApplyBlurredBackground(MagickImage image, int width, int height)
    {
        using var background = (MagickImage)image.Clone();
        background.Resize(new MagickGeometry((uint)width, (uint)height) { FillArea = true });
        background.Extent(new MagickGeometry((uint)width, (uint)height), Gravity.Center);
        background.Blur(0, 18);

        image.Resize(new MagickGeometry((uint)width, (uint)height));
        background.Composite(image, Gravity.Center, CompositeOperator.Over);

        image.Read(background.ToByteArray(MagickFormat.Png));
    }

    /// <summary>Tamanho final considerando redimensionamento e proporcao escolhidos.</summary>
    private static (int Width, int Height)? ResolveTargetSize(MagickImage image, ImageConvertOptions options)
    {
        var sourceWidth = (int)image.Width;
        var sourceHeight = (int)image.Height;
        var ratio = options.AspectRatio.Ratio();

        int width;
        int height;

        switch (options.ResizeMode)
        {
            case ImageResizeMode.Exact when options.Width is int exactWidth && options.Height is int exactHeight:
                return (exactWidth, exactHeight);

            case ImageResizeMode.Width when options.Width is int targetWidth:
                width = targetWidth;
                height = ratio is null
                    ? (int)Math.Round((double)sourceHeight * targetWidth / sourceWidth)
                    : (int)Math.Round((double)targetWidth * ratio.Value.Height / ratio.Value.Width);
                return (Math.Max(1, width), Math.Max(1, height));

            case ImageResizeMode.Height when options.Height is int targetHeight:
                height = targetHeight;
                width = ratio is null
                    ? (int)Math.Round((double)sourceWidth * targetHeight / sourceHeight)
                    : (int)Math.Round((double)targetHeight * ratio.Value.Width / ratio.Value.Height);
                return (Math.Max(1, width), Math.Max(1, height));

            case ImageResizeMode.Percent when options.Percent is int percent:
                width = Math.Max(1, (int)Math.Round(sourceWidth * percent / 100.0));
                height = Math.Max(1, (int)Math.Round(sourceHeight * percent / 100.0));
                return ratio is null ? (width, height) : FitToRatio(width, height, ratio.Value);

            default:
                return ratio is null ? null : FitToRatio(sourceWidth, sourceHeight, ratio.Value);
        }
    }

    private static (int Width, int Height) FitToRatio(int width, int height, (int Width, int Height) ratio)
    {
        var byHeight = (double)height * ratio.Width / ratio.Height;
        return byHeight <= width
            ? (Math.Max(1, (int)Math.Round(byHeight)), height)
            : (width, Math.Max(1, (int)Math.Round((double)width * ratio.Height / ratio.Width)));
    }

    private static void ApplyOutputSettings(MagickImage image, ImageConvertOptions options)
    {
        var format = ResolveFormat(options.OutputFormat);
        var supportsAlpha = format is MagickFormat.Png or MagickFormat.WebP or MagickFormat.Jxl or MagickFormat.Avif
            or MagickFormat.Gif or MagickFormat.Tiff or MagickFormat.Ico;

        if (!options.KeepTransparency || !supportsAlpha)
        {
            image.BackgroundColor = new MagickColor(options.BackgroundColor);
            image.Alpha(AlphaOption.Remove);
            image.Alpha(AlphaOption.Off);
        }

        if (options.StripMetadata)
        {
            // Sai o que identifica (EXIF, GPS, XMP, IPTC); o perfil de cor fica, ou as cores mudam.
            var icc = image.GetColorProfile();
            image.Strip();
            if (icc is not null) image.SetProfile(icc);
        }

        if (format == MagickFormat.Jxl)
        {
            // O perfil manda (distância → qualidade, a conta da libjxl); sem perdas é qualidade 100.
            var p = JpegXlProfiles.Resolve(options.JxlProfile, options.Quality, options.JxlEffort, options.BitDepth);
            image.Quality = p.Lossless ? 100u : (uint)Math.Clamp((int)Math.Floor(p.Quality + 0.5), 1, 99);
            image.Settings.SetDefine(MagickFormat.Jxl, "effort", p.Effort.ToString(System.Globalization.CultureInfo.InvariantCulture));
            image.Depth = (uint)p.Bits;
        }
        else if (format is not (MagickFormat.Png or MagickFormat.Bmp or MagickFormat.Tiff))
        {
            image.Quality = (uint)Math.Clamp(options.Quality, 1, 100);
        }

        // Com o Magick.NET Q16-HDRI a imagem pode vir em 16 bits: os formatos de 8 bits saem em 8.
        if (format is MagickFormat.Jpeg or MagickFormat.WebP or MagickFormat.Gif or MagickFormat.Bmp or MagickFormat.Ico) image.Depth = 8;

        if (format == MagickFormat.Ico)
        {
            // ICO nao aceita dimensoes acima de 256 pixels.
            if (image.Width > 256 || image.Height > 256)
            {
                image.Resize(new MagickGeometry(256, 256));
            }
        }
    }

    private static MagickFormat ResolveFormat(string outputFormat) => outputFormat switch
    {
        "jpg" or "jpeg" => MagickFormat.Jpeg,
        "png" => MagickFormat.Png,
        "webp" => MagickFormat.WebP,
        "jxl" => MagickFormat.Jxl,
        "avif" => MagickFormat.Avif,
        "tiff" or "tif" => MagickFormat.Tiff,
        "bmp" => MagickFormat.Bmp,
        "gif" => MagickFormat.Gif,
        "ico" => MagickFormat.Ico,
        _ => throw new ConversionException("unsupported_output_format", $"Formato de imagem não suportado: '{outputFormat}'.")
    };
}
