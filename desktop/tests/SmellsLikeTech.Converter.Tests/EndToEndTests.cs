using UglyToad.PdfPig.Writer;
using UglyToad.PdfPig.Fonts.Standard14Fonts;
using UglyToad.PdfPig.Core;
using UglyToad.PdfPig.Content;
using SmellsLikeTech.Converter.Engine.Documents;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Queue;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using SmellsLikeTech.Converter.Engine.Image;
using SmellsLikeTech.Converter.Engine.Speech;
using SmellsLikeTech.Converter.Infrastructure.Database;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using SmellsLikeTech.Converter.Infrastructure.Logging;
using SmellsLikeTech.Converter.Infrastructure.Media;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>
/// Pilha completa como o aplicativo monta: fila real, motores reais, workspace em disco
/// e histórico em SQLite. Só falta o clique na interface.
/// </summary>
public class EndToEndTests : IAsyncLifetime
{
    private readonly string root = Path.Combine(Path.GetTempPath(), "slt-e2e-" + Guid.NewGuid().ToString("N"));
    private readonly ProcessRunner runner = new();
    private readonly KokoroTtsEngine ttsEngine = new();
    private readonly string? ffmpeg = ExecutableGuard.Locate("ffmpeg");
    private readonly string? ffprobe = ExecutableGuard.Locate("ffprobe");

    private ConverterPaths paths = null!;
    private ConverterDatabase database = null!;
    private SqliteJobHistoryStore history = null!;
    private FileLog log = null!;
    private ConversionQueue queue = null!;
    private CompositeMediaInspector inspector = null!;
    private WhisperModelCatalog models = null!;
    private string destination = null!;

    private bool FfmpegAvailable => ffmpeg is not null && ffprobe is not null;

    public async Task InitializeAsync()
    {
        paths = new ConverterPaths(root);
        paths.EnsureCreated();
        destination = Path.Combine(root, "Saida");

        database = new ConverterDatabase(paths);
        await database.InitializeAsync(CancellationToken.None);
        history = new SqliteJobHistoryStore(database);
        log = new FileLog(paths);

        var engineOptions = FfmpegOptions.Resolve(
            ffmpeg ?? "ffmpeg",
            ffprobe ?? "ffprobe",
            [],
            HardwareAcceleration.Cpu);

        var probe = new FfprobeInspector(() => engineOptions, runner);
        inspector = new CompositeMediaInspector([probe, new MagickImageInspector()]);

        // Os modelos Whisper são pesados e instalados sob demanda: o teste usa os que
        // realmente estão na máquina, não uma cópia dentro da pasta temporária.
        models = new WhisperModelCatalog(ConverterPaths.CreateDefault().WhisperModels);

        IConversionEngine[] engines =
        [
            new FfmpegEngine(() => engineOptions, runner, probe, log),
            new MagickImageEngine(log),
            new SpeechSynthesisEngine(ttsEngine, () => engineOptions, runner, () => 20_000, log, new DocumentTextReader(new WindowsTextRecognizer())),
            new WhisperTranscriptionEngine(() => engineOptions, runner, probe, models, () => 240, log)
        ];

        queue = new ConversionQueue(
            engines,
            new JobWorkspaceFactory(paths),
            history,
            log,
            new QueueSettings { MaxConcurrentJobs = 2, JobTimeout = TimeSpan.FromMinutes(3) },
            () => WindowsExecutionLease.TryAcquire(log));
    }

    [Fact]
    public async Task VideoParaMp3_ChegaNoDestinoEEntraNoHistorico()
    {
        if (!FfmpegAvailable)
        {
            return;
        }

        var source = await CreateVideoAsync("show.mp4", seconds: 3, withAudio: true);
        var info = await inspector.InspectAsync(source, CancellationToken.None);

        var job = new ConversionJob
        {
            Options = new ExtractAudioOptions { OutputFormat = "mp3", AudioBitrateKbps = 192 },
            InputPath = source,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = SafeFileName.FromPath(source)
        };

        var snapshot = await RunAsync(job, JobStatus.Completed);

        var output = Assert.Single(snapshot.OutputFiles);
        Assert.Equal(Path.Combine(destination, "show.mp3"), output);
        Assert.True(File.Exists(output));
        Assert.True(snapshot.OutputBytes > 1000);

        // O áudio produzido é válido e não carrega vídeo junto.
        var produced = await inspector.InspectAsync(output, CancellationToken.None);
        Assert.True(produced.HasAudio);
        Assert.False(produced.HasVideo);

        // A pasta temporária do job sai do disco depois do sucesso.
        Assert.Empty(Directory.GetDirectories(paths.Temp));

        var entries = await history.RecentAsync(10, CancellationToken.None);
        var entry = Assert.Single(entries);
        Assert.Equal(JobStatus.Completed, entry.Status);
        Assert.Equal("video.extractAudio", entry.Operation);
        Assert.Equal("FFmpeg", entry.Engine);
        Assert.True(entry.ElapsedSeconds > 0);
    }

    [Fact]
    public async Task VideoPara9x16_SaiNaResolucaoPedida()
    {
        if (!FfmpegAvailable)
        {
            return;
        }

        var source = await CreateVideoAsync("paisagem.mp4", seconds: 2, withAudio: true);
        var info = await inspector.InspectAsync(source, CancellationToken.None);

        var job = new ConversionJob
        {
            Options = new VideoConvertOptions
            {
                OutputFormat = "mp4",
                VideoCodec = VideoCodecChoice.H264,
                Acceleration = HardwareAcceleration.Cpu,
                CustomWidth = 360,
                CustomHeight = 640,
                AspectRatio = AspectRatioMode.Vertical9x16,
                Fit = FitMode.Blur,
                Quality = 40,
                Audio = AudioTrackAction.Reencode,
                AudioBitrateKbps = 96
            },
            InputPath = source,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = "reels"
        };

        var snapshot = await RunAsync(job, JobStatus.Completed);
        var produced = await inspector.InspectAsync(snapshot.OutputFiles[0], CancellationToken.None);

        Assert.Equal(360, produced.Width);
        Assert.Equal(640, produced.Height);
        Assert.True(produced.HasAudio);
    }

    [Fact]
    public async Task JpegXl_PreservaAlfaNaFilaDoAplicativo()
    {
        var source = Path.Combine(root, "transparente.png");
        using (var original = new ImageMagick.MagickImage(ImageMagick.MagickColor.FromRgba(20, 80, 130, 127), 8, 5))
            original.Write(source, ImageMagick.MagickFormat.Png32);
        var job = new ConversionJob
        {
            Options = new ImageConvertOptions { OutputFormat = "jxl", Quality = 100, KeepTransparency = true },
            InputPath = source,
            Input = await inspector.InspectAsync(source, CancellationToken.None),
            OutputDirectory = destination,
            OutputBaseName = "resultado"
        };
        var result = await RunAsync(job, JobStatus.Completed);
        using var decoded = new ImageMagick.MagickImage(Assert.Single(result.OutputFiles));
        Assert.Equal(ImageMagick.MagickFormat.Jxl, decoded.Format);
        Assert.Equal(8u, decoded.Width);
        Assert.Equal(5u, decoded.Height);
        using var pixels = decoded.GetPixels();
        Assert.Equal(new byte[] { 20, 80, 130, 127 }, pixels.ToByteArray(0, 0, 1, 1, "RGBA"));
    }

    private async Task<string> ConverterImagem(string source, ImageConvertOptions options, string nome)
    {
        var job = new ConversionJob
        {
            Options = options, InputPath = source, Input = await inspector.InspectAsync(source, CancellationToken.None),
            OutputDirectory = destination, OutputBaseName = nome,
        };
        return Assert.Single((await RunAsync(job, JobStatus.Completed)).OutputFiles);
    }

    [Fact]
    public async Task JpegXl_JpegReversivelVoltaByteAByte()
    {
        if (SmellsLikeTech.Converter.Engine.Image.JpegXlTools.Find() is null) return;
        var jpeg = Path.Combine(root, "foto.jpg");
        using (var original = new ImageMagick.MagickImage("gradient:#2a6fb0-#f0c040", 96, 64)) { original.Quality = 85; original.Write(jpeg, ImageMagick.MagickFormat.Jpeg); }
        var jxl = await ConverterImagem(jpeg, new ImageConvertOptions { OutputFormat = "jxl", JxlProfile = JpegXlProfiles.ReversibleJpeg }, "reversivel");
        Assert.True(new FileInfo(jxl).Length < new FileInfo(jpeg).Length, "o JXL guarda o JPEG em menos bytes");
        var deVolta = await ConverterImagem(jxl, new ImageConvertOptions { OutputFormat = "jpg" }, "de-volta");
        Assert.Equal(File.ReadAllBytes(jpeg), File.ReadAllBytes(deVolta));
        // Com mudança de tamanho não é mais o mesmo JPEG: recusa com a explicação.
        var job = new ConversionJob
        {
            Options = new ImageConvertOptions { OutputFormat = "jxl", JxlProfile = JpegXlProfiles.ReversibleJpeg, ResizeMode = ImageResizeMode.Percent, Percent = 50 },
            InputPath = jpeg, Input = await inspector.InspectAsync(jpeg, CancellationToken.None), OutputDirectory = destination, OutputBaseName = "recusado",
        };
        await RunAsync(job, JobStatus.Failed);
    }

    [Fact]
    public async Task JpegXl_DezesseisBitsPreservaAPrecisao()
    {
        var png = Path.Combine(root, "16bits.png");
        using (var original = new ImageMagick.MagickImage("gradient:#000000-#ffffff", 4, 1024))
        {
            original.Depth = 16;
            original.Write(png, ImageMagick.MagickFormat.Png48);
        }
        var jxl = await ConverterImagem(png, new ImageConvertOptions { OutputFormat = "jxl", JxlProfile = "sem-perdas", BitDepth = 16 }, "dezesseis");
        using var lido = new ImageMagick.MagickImage(jxl);
        Assert.Equal(16u, lido.Depth);
        using var a = new ImageMagick.MagickImage(png);
        // Sem perdas em 16 bits: mais de 256 tons distintos voltam iguais.
        Assert.Equal(0, a.Compare(lido, ImageMagick.ErrorMetric.Absolute));
        var oito = await ConverterImagem(png, new ImageConvertOptions { OutputFormat = "jxl", JxlProfile = "sem-perdas", BitDepth = 8 }, "oito");
        using var lido8 = new ImageMagick.MagickImage(oito);
        Assert.Equal(8u, lido8.Depth);
    }

    [Fact]
    public async Task JpegXl_GifAnimadoViraJxlAnimadoEVolta()
    {
        var tools = SmellsLikeTech.Converter.Engine.Image.JpegXlTools.Find();
        if (tools is null) return;
        var gif = Path.Combine(root, "animado.gif");
        using (var quadros = new ImageMagick.MagickImageCollection())
        {
            foreach (var cor in new[] { "#ff0000", "#00ff00", "#0000ff" })
            {
                var q = new ImageMagick.MagickImage(new ImageMagick.MagickColor(cor), 32, 32) { AnimationDelay = 20 };
                quadros.Add(q);
            }
            quadros.Write(gif, ImageMagick.MagickFormat.Gif);
        }
        var jxl = await ConverterImagem(gif, new ImageConvertOptions { OutputFormat = "jxl", JxlProfile = "sem-perdas" }, "animado");
        Assert.True(tools.IsAnimated(jxl));
        var deVolta = await ConverterImagem(jxl, new ImageConvertOptions { OutputFormat = "gif" }, "animado-de-volta");
        using var lidos = new ImageMagick.MagickImageCollection(deVolta);
        Assert.Equal(3, lidos.Count);
    }

    /// <summary>
    /// Mais de 120 quadros, tempos quebrados e transparência. O Magick lia o APNG chamando um FFmpeg
    /// do PATH, que o cliente pode não ter, e a otimização do GIF enchia o fundo transparente.
    /// </summary>
    [Theory]
    [InlineData("gif", true, 12)]
    [InlineData("gif", false, 12)]
    [InlineData("webp", true, 130)]
    public async Task JpegXl_AnimadoGuardaQuadrosTemposETransparencia(string formato, bool transparente, int total)
    {
        if (SmellsLikeTech.Converter.Engine.Image.JpegXlTools.Find() is not { } tools) return;
        var fundo = transparente ? ImageMagick.MagickColors.Transparent : ImageMagick.MagickColors.Blue;
        var gif = Path.Combine(root, "quadrados.gif");
        using (var quadros = new ImageMagick.MagickImageCollection())
        {
            for (var i = 0; i < total; i++)
            {
                var q = new ImageMagick.MagickImage(fundo, 32, 32)
                {
                    AnimationDelay = (uint)(3 + i % 3), GifDisposeMethod = ImageMagick.GifDisposeMethod.Background,
                };
                using var quadrado = new ImageMagick.MagickImage(ImageMagick.MagickColors.Red, 8, 8);
                q.Composite(quadrado, i % 4 * 8, 0, ImageMagick.CompositeOperator.Over);
                quadros.Add(q);
            }
            quadros.Write(gif, ImageMagick.MagickFormat.Gif);
        }
        var jxl = Path.Combine(root, "quadrados.jxl");
        tools.Encode(gif, jxl, 0, 3);

        var saida = await ConverterImagem(jxl, new ImageConvertOptions { OutputFormat = formato }, "quadrados");

        using var lidos = new ImageMagick.MagickImageCollection(saida);
        Assert.Equal(total, lidos.Count);
        Assert.Equal(Enumerable.Range(0, total).Sum(i => (3 + i % 3) * 10), lidos.Sum(q => q.AnimationDelay * 1000.0 / q.AnimationTicksPerSecond), 0.5);
        // As cores vêm do Skia: o leitor de WebP animado do Magick descarta a transparência.
        using var codec = SkiaSharp.SKCodec.Create(saida);
        var info = new SkiaSharp.SKImageInfo(32, 32, SkiaSharp.SKColorType.Rgba8888, SkiaSharp.SKAlphaType.Unpremul);
        for (var i = 0; i < 8; i++)
        {
            using var quadro = new SkiaSharp.SKBitmap(info);
            Assert.Equal(SkiaSharp.SKCodecResult.Success, codec.GetPixels(info, quadro.GetPixels(), new SkiaSharp.SKCodecOptions(i)));
            for (var x = 0; x < 4; x++)
            {
                var cor = quadro.GetPixel(x * 8 + 4, 4);
                if (x == i % 4) Assert.True(cor is { Red: > 235, Alpha: 255 }, $"quadro {i}, coluna {x}: {cor}");
                else Assert.True(transparente ? cor.Alpha == 0 : cor is { Red: < 20, Blue: > 235, Alpha: 255 }, $"quadro {i}, coluna {x}: {cor}");
            }
        }
    }

    /// <summary>"Fundo" no APNG limpa só a área do quadro.</summary>
    [Fact]
    public void Apng_LeitorProprioCompoeQuadrosParciais()
    {
        var quadros = PlayerApngInfo.EnumerateFrames(Path.Combine(AppContext.BaseDirectory, "Fixtures", "quadros-parciais.apng"), 10, CancellationToken.None).ToList();
        Assert.Equal(3, quadros.Count);
        string[] esperado = ["azul azul azul", "vermelho azul azul", "vazio azul verde"];
        for (var i = 0; i < 3; i++)
        {
            using var imagem = new ImageMagick.MagickImage(quadros[i].Png);
            using var pontos = imagem.GetPixels();
            string Cor(int x) => pontos.GetPixel(x, 4).ToColor()! switch
            {
                { A: 0 } => "vazio", { R: > 60000 } => "vermelho", { G: > 60000 } => "verde", { B: > 60000 } => "azul", _ => "outra",
            };
            Assert.Equal(esperado[i], $"{Cor(4)} {Cor(12)} {Cor(20)}");
        }
    }

    [Fact]
    public void JpegXl_PerfisBatemComOJs()
    {
        using var document = System.Text.Json.JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "jxl-casos.json")));
        foreach (var caso in document.RootElement.GetProperty("parametros").EnumerateArray())
        {
            var pedido = caso.GetProperty("pedido");
            double? Num(string k) => pedido.TryGetProperty(k, out var v) ? v.GetDouble() : null;
            var p = JpegXlProfiles.Resolve(pedido.TryGetProperty("perfil", out var perfil) ? perfil.GetString() : null, Num("qualidade") ?? 90,
                Num("esforco") is { } e ? (int)e : null, (int)(Num("bits") ?? 8));
            var esperado = caso.GetProperty("esperado");
            Assert.Equal(esperado.GetProperty("perfil").GetString(), p.Profile);
            Assert.Equal(esperado.GetProperty("distancia").GetDouble(), p.Distance, 4);
            Assert.Equal(esperado.GetProperty("qualidade").GetDouble(), p.Quality, 4);
            Assert.Equal(esperado.GetProperty("esforco").GetInt32(), p.Effort);
            Assert.Equal(esperado.GetProperty("semPerdas").GetBoolean(), p.Lossless);
            Assert.Equal(esperado.GetProperty("bits").GetInt32(), p.Bits);
        }
        foreach (var c in document.RootElement.GetProperty("distancias").EnumerateArray())
            Assert.Equal(c.GetProperty("distancia").GetDouble(), JpegXlProfiles.DistanceFromQuality(c.GetProperty("qualidade").GetDouble()), 4);
        foreach (var c in document.RootElement.GetProperty("qualidades").EnumerateArray())
            Assert.Equal(c.GetProperty("qualidade").GetDouble(), JpegXlProfiles.QualityFromDistance(c.GetProperty("distancia").GetDouble()), 4);
    }

    [Fact]
    public async Task ProjetoDoAndroidExportaJxlPelaOperacaoDaPonte()
    {
        var source = Path.Combine(AppContext.BaseDirectory, "Fixtures", "editor-android.sltimage");
        var options = JobOptionsJson.Deserialize("""{"operation":"image.renderProject","OutputFormat":"jxl"}""");
        Assert.IsType<ImageProjectOptions>(options);
        var job = new ConversionJob
        {
            Options = options!,
            InputPath = source,
            Input = await inspector.InspectAsync(source, CancellationToken.None),
            OutputDirectory = destination,
            OutputBaseName = "android"
        };
        var result = await RunAsync(job, JobStatus.Completed);
        using var image = new ImageMagick.MagickImage(Assert.Single(result.OutputFiles));
        Assert.Equal(ImageMagick.MagickFormat.Jxl, image.Format);
        using var pixels = image.GetPixels();
        Assert.Equal(new byte[] { 36, 156, 214, 255 }, pixels.ToByteArray(0, 0, 1, 1, "RGBA"));
        Assert.Equal(new byte[4], pixels.ToByteArray(31, 23, 1, 1, "RGBA"));
    }

    [Fact]
    public async Task ImagemParaWebp_RedimensionaEGrava()
    {
        if (!FfmpegAvailable)
        {
            return;
        }

        var source = await CreateImageAsync("foto.png", 1600, 900);
        var info = await inspector.InspectAsync(source, CancellationToken.None);
        Assert.Equal(1600, info.Width);

        var job = new ConversionJob
        {
            Options = new ImageConvertOptions
            {
                OutputFormat = "webp",
                ResizeMode = ImageResizeMode.Width,
                Width = 800,
                Quality = 80
            },
            InputPath = source,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = "foto"
        };

        var snapshot = await RunAsync(job, JobStatus.Completed);
        var output = Assert.Single(snapshot.OutputFiles);

        Assert.Equal(Path.Combine(destination, "foto.webp"), output);
        var produced = await inspector.InspectAsync(output, CancellationToken.None);
        Assert.Equal(800, produced.Width);
        Assert.Equal(450, produced.Height);
    }

    [Fact]
    public async Task PdfParaMp3_LeOTextoDoPdfEGeraAudio()
    {
        if (!FfmpegAvailable)
        {
            return;
        }

        var pdf = Path.Combine(root, "documento.pdf");
        var builder = new PdfDocumentBuilder();
        var fonte = builder.AddStandard14Font(Standard14Font.Helvetica);
        var pagina = builder.AddPage(PageSize.A4);
        pagina.AddText("Este documento foi lido em voz alta pelo conversor.", 12, new PdfPoint(50, 700), fonte);
        await File.WriteAllBytesAsync(pdf, builder.Build());

        var voz = ttsEngine.ListVoices()[0];
        var job = new ConversionJob
        {
            Options = new SynthesizeOptions { OutputFormat = "mp3", VoiceId = voz.Id, Rate = 0, Volume = 90, AudioBitrateKbps = 128 },
            InputPath = pdf,
            OutputDirectory = destination,
            OutputBaseName = "documento-narrado"
        };

        var snapshot = await RunAsync(job, JobStatus.Completed);
        var output = Assert.Single(snapshot.OutputFiles);
        var produced = await inspector.InspectAsync(output, CancellationToken.None);
        Assert.True(produced.HasAudio);
        Assert.True(produced.Duration > TimeSpan.FromSeconds(1));
    }

    [Fact]
    public async Task PdfDozePaginas_ConcluiNarracaoComProgressoReal()
    {
        if (!FfmpegAvailable) return;
        Assert.NotEmpty(ttsEngine.ListVoices());
        var pdf = Path.Combine(root, "doze-paginas.pdf");
        var builder = new PdfDocumentBuilder();
        var font = builder.AddStandard14Font(Standard14Font.Helvetica);
        for (var n = 1; n <= 12; n++)
        {
            var page = builder.AddPage(PageSize.A4);
            page.AddText($"Pagina {n}. Este documento deve ser narrado ate o fim.", 12, new PdfPoint(50, 700), font);
            page.AddText("O progresso mede texto concluido. A previsao usa a velocidade recente.", 12, new PdfPoint(50, 670), font);
            page.AddText("A tela pode apagar sem interromper a conversao local.", 12, new PdfPoint(50, 640), font);
        }
        await File.WriteAllBytesAsync(pdf, builder.Build());
        var job = new ConversionJob
        {
            Options = new SynthesizeOptions { OutputFormat = "mp3", VoiceId = "pf_dora" },
            InputPath = pdf, OutputDirectory = destination, OutputBaseName = "doze-paginas-narradas"
        };
        var snapshots = new List<JobSnapshot>();
        void Changed(object? sender, JobSnapshot state)
        {
            if (state.Id == job.Id) lock (snapshots) { snapshots.Add(state); }
        }
        queue.JobChanged += Changed;
        try
        {
            var result = await RunAsync(job, JobStatus.Completed);
            var audio = await inspector.InspectAsync(Assert.Single(result.OutputFiles), CancellationToken.None);
            Assert.True(audio.HasAudio);
            Assert.True(audio.Duration > TimeSpan.FromSeconds(20));
            JobSnapshot[] states;
            lock (snapshots) { states = snapshots.ToArray(); }
            Assert.All(states.Where(s => s.Stage == JobStage.PreparingInput), s => Assert.Null(s.Eta));
            var synthesis = states.Where(s => s.Stage == JobStage.Synthesizing).ToArray();
            Assert.True(synthesis.Length > 3);
            Assert.Null(synthesis[0].Eta);
            Assert.Contains(synthesis, s => s.Eta is not null);
            Assert.All(synthesis.Zip(synthesis.Skip(1)), pair => Assert.True(pair.Second.Progress >= pair.First.Progress));
            Assert.Null(result.Eta);
        }
        finally { queue.JobChanged -= Changed; }
    }

    [Fact]
    public async Task TextoParaMp3_UsaAVozInstaladaEGeraAudio()
    {
        if (!FfmpegAvailable)
        {
            return;
        }

        var voices = ttsEngine.ListVoices();
        if (voices.Count == 0)
        {
            // Nenhuma voz SAPI instalada nesta máquina.
            return;
        }

        var job = new ConversionJob
        {
            Options = new SynthesizeOptions
            {
                OutputFormat = "mp3",
                VoiceId = voices[0].Id,
                Rate = 0,
                Volume = 90,
                AudioBitrateKbps = 128
            },
            InputText = "Bem-vindo ao Smells Like Tech Converter. Este áudio foi gerado localmente.",
            OutputDirectory = destination,
            OutputBaseName = "locucao"
        };

        var snapshot = await RunAsync(job, JobStatus.Completed);
        var output = Assert.Single(snapshot.OutputFiles);

        Assert.Equal(Path.Combine(destination, "locucao.mp3"), output);
        var produced = await inspector.InspectAsync(output, CancellationToken.None);
        Assert.True(produced.HasAudio);
        Assert.True(produced.Duration > TimeSpan.FromSeconds(1));

        // O texto sintetizado não pode aparecer em log nem no histórico.
        var entry = Assert.Single(await history.RecentAsync(10, CancellationToken.None));
        Assert.DoesNotContain("Bem-vindo", entry.OptionsSummary, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("Bem-vindo", entry.DisplayName, StringComparison.OrdinalIgnoreCase);

        var speechLog = Path.Combine(paths.Logs, "speech.log");
        if (File.Exists(speechLog))
        {
            Assert.DoesNotContain("Bem-vindo", await File.ReadAllTextAsync(speechLog), StringComparison.OrdinalIgnoreCase);
        }
    }

    [Fact]
    public async Task VozParaTexto_TranscreveEmPortuguesComOModeloLocal()
    {
        var fala = await SintetizarFalaAsync("fala-pt.wav");
        if (fala is null)
        {
            return;
        }

        var info = await inspector.InspectAsync(fala, CancellationToken.None);
        var job = new ConversionJob
        {
            Options = new TranscribeOptions
            {
                OutputFormat = "txt",
                Language = "pt",
                Model = "base",
                UseGpu = false
            },
            InputPath = fala,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = "transcricao"
        };

        var snapshot = await RunAsync(job, JobStatus.Completed);
        var output = Assert.Single(snapshot.OutputFiles);
        Assert.Equal(Path.Combine(destination, "transcricao.txt"), output);

        var texto = Normalizar(await File.ReadAllTextAsync(output));
        Assert.NotEmpty(texto);

        // O reconhecimento nunca é perfeito: basta acertar a maior parte das palavras
        // marcantes da frase ditada para provar que o pipeline funciona de verdade.
        string[] esperadas = ["programa", "converte", "video", "audio", "imagem", "computador"];
        var acertos = esperadas.Count(palavra => texto.Contains(palavra, StringComparison.Ordinal));
        Assert.True(acertos >= 3, $"Transcrição reconheceu {acertos} de {esperadas.Length} palavras: “{texto}”");
    }

    [Fact]
    public async Task VozParaLegenda_GeraSrtComTimestampsValidos()
    {
        var fala = await SintetizarFalaAsync("fala-srt.wav");
        if (fala is null)
        {
            return;
        }

        var info = await inspector.InspectAsync(fala, CancellationToken.None);
        var job = new ConversionJob
        {
            Options = new TranscribeOptions { OutputFormat = "srt", Language = "pt", Model = "base" },
            InputPath = fala,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = "legenda"
        };

        var snapshot = await RunAsync(job, JobStatus.Completed);
        var srt = Assert.Single(snapshot.OutputFiles);

        // Timestamps crescentes e dentro da duração do áudio.
        var blocos = await SubtitleConverter.ValidateSrtAsync(srt, info.Duration, CancellationToken.None);
        Assert.True(blocos > 0);

        // E o mesmo áudio em VTT sai com o cabeçalho certo.
        var vttJob = new ConversionJob
        {
            Options = new TranscribeOptions { OutputFormat = "vtt", Language = "pt", Model = "base" },
            InputPath = fala,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = "legenda"
        };

        var vttSnapshot = await RunAsync(vttJob, JobStatus.Completed);
        var vtt = await File.ReadAllTextAsync(vttSnapshot.OutputFiles[0]);
        Assert.StartsWith("WEBVTT", vtt);
        Assert.Contains(" --> ", vtt, StringComparison.Ordinal);
        Assert.DoesNotContain(",", vtt.Split(" --> ")[0][^12..], StringComparison.Ordinal);
    }

    [Fact]
    public async Task Transcricao_SemModeloInstalado_FalhaComMensagemOrientando()
    {
        var vazio = new WhisperModelCatalog(Path.Combine(root, "sem-modelos"));
        Assert.False(vazio.Find("base")!.IsInstalled);

        var fala = await SintetizarFalaAsync("fala-erro.wav");
        if (fala is null)
        {
            return;
        }

        var engine = new WhisperTranscriptionEngine(
            () => FfmpegOptions.Resolve(ffmpeg ?? "ffmpeg", ffprobe ?? "ffprobe", [], HardwareAcceleration.Cpu),
            runner,
            new FfprobeInspector(
                () => FfmpegOptions.Resolve(ffmpeg ?? "ffmpeg", ffprobe ?? "ffprobe", [], HardwareAcceleration.Cpu),
                runner),
            vazio,
            () => 240,
            log);

        using var workspace = JobWorkspace.Create(Path.Combine(root, "temp-erro"), Guid.NewGuid());
        var job = new ConversionJob
        {
            Options = new TranscribeOptions { Model = "base" },
            InputPath = fala,
            OutputDirectory = destination
        };

        var erro = await Assert.ThrowsAsync<Core.ConversionException>(() =>
            engine.ExecuteAsync(new EngineContext(job, workspace, new IgnoreProgress()), CancellationToken.None));

        Assert.Equal("model_not_installed", erro.Code);
        Assert.Contains("Configurações", erro.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task CancelarConversaoEmAndamento_EncerraOProcessoSemDerrubarAFila()
    {
        if (!FfmpegAvailable)
        {
            return;
        }

        var source = await CreateVideoAsync("longo.mp4", seconds: 40, withAudio: true, width: 1280, height: 720);
        var info = await inspector.InspectAsync(source, CancellationToken.None);

        var job = new ConversionJob
        {
            Options = new VideoConvertOptions
            {
                OutputFormat = "mp4",
                VideoCodec = VideoCodecChoice.H265,
                Acceleration = HardwareAcceleration.Cpu,
                TargetHeight = 720,
                Quality = 90
            },
            InputPath = source,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = "cancelado"
        };

        var processing = WaitFor(job.Id, JobStatus.Processing);
        var cancelled = WaitFor(job.Id, JobStatus.Cancelled);

        queue.Enqueue(job);
        await processing;
        await Task.Delay(1200);
        Assert.True(queue.Cancel(job.Id));

        var snapshot = await cancelled;
        Assert.Equal(JobStatus.Cancelled, snapshot.Status);
        Assert.Empty(snapshot.OutputFiles);

        // Converter 40 s de 720p em H.265 com CRF baixo leva minutos nesta CPU; encerrar
        // em menos de um minuto prova que o processo foi morto, não aguardado até o fim.
        // A margem é larga de propósito: o teste mede cancelamento, não desempenho.
        Assert.NotNull(snapshot.Elapsed);
        Assert.True(
            snapshot.Elapsed!.Value < TimeSpan.FromSeconds(60),
            $"O cancelamento demorou {snapshot.Elapsed.Value.TotalSeconds:0.0}s.");

        // A fila só marca Cancelled depois que o processo filho encerra, então
        // nesse ponto a pasta temporária do job já saiu do disco.
        Assert.DoesNotContain(
            Directory.GetDirectories(paths.Temp),
            directory => Path.GetFileName(directory) == job.Id.ToString("N"));

        // E nada parcial ficou no destino.
        Assert.False(File.Exists(Path.Combine(destination, "cancelado.mp4")));

        // A fila segue funcionando: um job simples depois do cancelamento conclui.
        var second = new ConversionJob
        {
            Options = new ExtractAudioOptions { OutputFormat = "wav" },
            InputPath = source,
            Input = info,
            OutputDirectory = destination,
            OutputBaseName = "depois"
        };
        var after = await RunAsync(second, JobStatus.Completed);
        Assert.True(File.Exists(after.OutputFiles[0]));
    }

    // ==================== apoio ====================

    /// <summary>Frase ditada pela voz do Windows, usada como entrada real da transcrição.</summary>
    private const string FraseDitada =
        "O programa converte vídeo, áudio e imagem direto no seu computador.";

    /// <summary>
    /// Gera um WAV falado com uma voz pt-BR instalada. Devolve nulo quando a máquina
    /// não tem voz pt-BR ou o modelo Whisper não foi baixado.
    /// </summary>
    private async Task<string?> SintetizarFalaAsync(string nomeArquivo)
    {
        if (!FfmpegAvailable || models.Find("base")?.IsInstalled != true)
        {
            return null;
        }

        var voz = ttsEngine.ListVoices().FirstOrDefault(voice => voice.IsBrazilianPortuguese);
        if (voz is null)
        {
            return null;
        }

        var path = Path.Combine(root, nomeArquivo);
        if (File.Exists(path))
        {
            return path;
        }

        await ttsEngine.SynthesizeToWaveAsync(
            FraseDitada,
            voz.Id,
            rate: 0,
            volume: 100,
            path,
            null,
            CancellationToken.None);

        return path;
    }

    /// <summary>Minúsculas e sem acentos, para comparar texto reconhecido sem falso negativo.</summary>
    private static string Normalizar(string texto)
    {
        var decomposto = texto.ToLowerInvariant().Normalize(System.Text.NormalizationForm.FormD);
        var builder = new System.Text.StringBuilder(decomposto.Length);
        foreach (var caractere in decomposto)
        {
            if (System.Globalization.CharUnicodeInfo.GetUnicodeCategory(caractere)
                != System.Globalization.UnicodeCategory.NonSpacingMark)
            {
                builder.Append(caractere);
            }
        }

        return builder.ToString().Normalize(System.Text.NormalizationForm.FormC).Trim();
    }

    private sealed class IgnoreProgress : IProgress<JobProgress>
    {
        public void Report(JobProgress value)
        {
        }
    }

    private async Task<JobSnapshot> RunAsync(ConversionJob job, JobStatus expected)
    {
        var completion = WaitFor(job.Id, expected);
        queue.Enqueue(job);
        return await completion;
    }

    private Task<JobSnapshot> WaitFor(Guid jobId, JobStatus status)
    {
        var completion = new TaskCompletionSource<JobSnapshot>(TaskCreationOptions.RunContinuationsAsynchronously);

        void Handler(object? sender, JobSnapshot snapshot)
        {
            if (snapshot.Id != jobId)
            {
                return;
            }

            if (snapshot.Status == status)
            {
                queue.JobChanged -= Handler;
                completion.TrySetResult(snapshot);
            }
            else if (snapshot.Status == JobStatus.Failed && status != JobStatus.Failed)
            {
                queue.JobChanged -= Handler;
                completion.TrySetException(new Xunit.Sdk.XunitException(
                    $"Job falhou: {snapshot.ErrorCode} · {snapshot.ErrorMessage}"));
            }
        }

        queue.JobChanged += Handler;
        return completion.Task.WaitAsync(TimeSpan.FromMinutes(3));
    }

    private async Task<string> CreateVideoAsync(
        string name,
        int seconds,
        bool withAudio,
        int width = 640,
        int height = 480)
    {
        var path = Path.Combine(root, name);
        List<string> arguments =
        [
            "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", $"testsrc=size={width}x{height}:rate=30:duration={seconds}"
        ];

        if (withAudio)
        {
            arguments.AddRange(["-f", "lavfi", "-i", $"sine=frequency=440:duration={seconds}", "-c:a", "aac"]);
        }

        arguments.AddRange(["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-t", $"{seconds}", path]);

        var result = await runner.RunAsync(new CommandSpec(ffmpeg!, arguments), root, root, cancellationToken: CancellationToken.None);
        Assert.Equal(0, result.ExitCode);
        return path;
    }

    private async Task<string> CreateImageAsync(string name, int width, int height)
    {
        var path = Path.Combine(root, name);
        var result = await runner.RunAsync(
            new CommandSpec(ffmpeg!,
            [
                "-hide_banner", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", $"testsrc=size={width}x{height}:rate=1:duration=1",
                "-frames:v", "1", path
            ]),
            root,
            root,
            cancellationToken: CancellationToken.None);

        Assert.Equal(0, result.ExitCode);
        return path;
    }

    public async Task DisposeAsync()
    {
        await queue.DisposeAsync();
        ttsEngine.Dispose();
        log.Dispose();
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();

        try
        {
            if (Directory.Exists(root))
            {
                Directory.Delete(root, recursive: true);
            }
        }
        catch (IOException)
        {
            // Arquivo ainda bloqueado; irrelevante para o resultado do teste.
        }
    }
}
