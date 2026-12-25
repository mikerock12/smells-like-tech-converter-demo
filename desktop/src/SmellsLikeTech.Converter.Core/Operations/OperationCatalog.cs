using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Options;

namespace SmellsLikeTech.Converter.Core.Operations;

/// <summary>Uma capacidade oferecida pelo produto e as condicoes em que ela aparece.</summary>
public sealed record OperationDescriptor
{
    public required string Id { get; init; }
    public required string Title { get; init; }
    public required string Description { get; init; }
    public required IReadOnlyList<MediaKind> InputKinds { get; init; }
    public required Func<MediaInfo?, JobOptions> DefaultOptions { get; init; }

    public bool RequiresAudioTrack { get; init; }
    public bool RequiresVideoTrack { get; init; }

    /// <summary>Falso enquanto o motor local do marco correspondente nao existir.</summary>
    public bool Available { get; init; } = true;

    public string? Milestone { get; init; }

    public IReadOnlyList<string> OutputFormats { get; init; } = [];

    /// <summary>Quando definido, so estes documentos sao aceitos (os que o motor sabe ler).</summary>
    public IReadOnlyList<string>? DocumentExtensions { get; init; }

    public bool Accepts(MediaInfo info)
    {
        if (!InputKinds.Contains(info.Kind))
        {
            return false;
        }

        if (info.Kind == MediaKind.Document && DocumentExtensions is { } documentos
            && !documentos.Contains(info.Extension.TrimStart('.'), StringComparer.OrdinalIgnoreCase))
        {
            return false;
        }

        if (RequiresAudioTrack && info.Kind != MediaKind.Audio && !info.HasAudio)
        {
            return false;
        }

        return !RequiresVideoTrack || info.HasVideo;
    }
}

/// <summary>
/// Catalogo unico de operacoes. A interface consulta daqui o que oferecer para o arquivo
/// detectado - nunca oferece combinacoes sem sentido so para dizer que converte tudo.
/// </summary>
public static class OperationCatalog
{
    public static IReadOnlyList<OperationDescriptor> All { get; } = Build();

    public static OperationDescriptor? Find(string id) =>
        All.FirstOrDefault(descriptor => string.Equals(descriptor.Id, id, StringComparison.Ordinal));

    /// <summary>Operacoes compativeis com o arquivo detectado, disponiveis primeiro.</summary>
    public static IReadOnlyList<OperationDescriptor> For(MediaInfo info) =>
        [.. All.Where(descriptor => descriptor.Accepts(info)).OrderByDescending(descriptor => descriptor.Available)];

    private static IReadOnlyList<OperationDescriptor> Build() =>
    [
        new OperationDescriptor
        {
            Id = OperationIds.ImageProjectRender,
            Title = "Exportar projeto de imagem",
            Description = "Compõe as camadas do projeto .sltimage e exporta a imagem.",
            InputKinds = [MediaKind.Document],
            DocumentExtensions = ["sltimage"],
            OutputFormats = ["jxl", "png", "jpg", "webp"],
            DefaultOptions = _ => new ImageProjectOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.ImageConvert,
            Title = "Converter imagem",
            Description = "Formato, tamanho, proporção, qualidade, rotação e transparência.",
            InputKinds = [MediaKind.Image],
            OutputFormats = FormatCatalog.ImageOutputFormats,
            DefaultOptions = info => new ImageConvertOptions
            {
                OutputFormat = SuggestImageFormat(info)
            }
        },
        new OperationDescriptor
        {
            Id = OperationIds.VideoConvert,
            Title = "Converter vídeo",
            Description = "Formato, resolução, proporção, FPS, compressão, corte e velocidade.",
            InputKinds = [MediaKind.Video],
            RequiresVideoTrack = true,
            OutputFormats = FormatCatalog.VideoOutputFormats,
            DefaultOptions = info => new VideoConvertOptions
            {
                OutputFormat = string.Equals(info?.Extension, "mp4", StringComparison.OrdinalIgnoreCase) ? "mkv" : "mp4"
            }
        },
        new OperationDescriptor
        {
            Id = OperationIds.VideoExtractAudio,
            Title = "Vídeo → áudio",
            Description = "Extrai a trilha sonora em MP3, WAV, FLAC, AAC, M4A, OGG ou OPUS.",
            InputKinds = [MediaKind.Video],
            RequiresAudioTrack = true,
            OutputFormats = FormatCatalog.AudioOutputFormats,
            DefaultOptions = _ => new ExtractAudioOptions { OutputFormat = "mp3", AudioBitrateKbps = 192 }
        },
        new OperationDescriptor
        {
            Id = OperationIds.VideoToGif,
            Title = "Vídeo → GIF",
            Description = "Trecho curto em GIF animado com paleta otimizada.",
            InputKinds = [MediaKind.Video],
            RequiresVideoTrack = true,
            OutputFormats = ["gif"],
            DefaultOptions = _ => new VideoToGifOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.VideoToFrames,
            Title = "Vídeo → imagens",
            Description = "Extrai quadros como PNG, JPG ou WEBP.",
            InputKinds = [MediaKind.Video],
            RequiresVideoTrack = true,
            OutputFormats = ["png", "jpg", "webp"],
            DefaultOptions = _ => new VideoToFramesOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.AudioConvert,
            Title = "Converter áudio",
            Description = "Formato, bitrate, sample rate, mono/estéreo, normalização e corte.",
            InputKinds = [MediaKind.Audio],
            OutputFormats = FormatCatalog.AudioOutputFormats,
            DefaultOptions = info => new AudioConvertOptions
            {
                OutputFormat = string.Equals(info?.Extension, "mp3", StringComparison.OrdinalIgnoreCase) ? "wav" : "mp3"
            }
        },
        new OperationDescriptor
        {
            Id = OperationIds.SpeechTranscribe,
            Title = "Áudio/vídeo → texto",
            Description = "Transcrição local com Whisper em TXT, SRT ou VTT.",
            InputKinds = [MediaKind.Audio, MediaKind.Video],
            RequiresAudioTrack = true,
            OutputFormats = TranscribeOptions.OutputFormats,
            // Produto brasileiro: começa em português. A detecção automática continua
            // disponível, mas informar o idioma evita qualquer deriva no reconhecimento.
            DefaultOptions = _ => new TranscribeOptions { Language = "pt" }
        },
        new OperationDescriptor
        {
            Id = OperationIds.SpeechSynthesize,
            Title = "Texto, PDF ou imagem → áudio",
            Description = "Narração local Kokoro-82M: texto, legenda, PDF (com OCR nas páginas escaneadas), imagem, DOCX, Markdown ou HTML.",
            InputKinds = [MediaKind.Text, MediaKind.Pdf, MediaKind.Image, MediaKind.Document],
            DocumentExtensions = ["docx", "md", "markdown", "html", "htm"],
            OutputFormats = FormatCatalog.AudioOutputFormats,
            DefaultOptions = _ => new SynthesizeOptions()
        },

        new OperationDescriptor
        {
            Id = OperationIds.PdfToDocument,
            Title = "PDF → documento",
            Description = "Extrai o conteúdo para DOCX, TXT, Markdown ou HTML. PDF escaneado passa por OCR.",
            InputKinds = [MediaKind.Pdf],
            OutputFormats = PdfToDocumentOptions.OutputFormats,
            DefaultOptions = _ => new PdfToDocumentOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.OcrImageToText,
            Title = "Imagem → texto (OCR)",
            Description = "Reconhece o texto da imagem com o motor do Windows.",
            InputKinds = [MediaKind.Image],
            OutputFormats = OcrOptions.OutputFormats,
            DefaultOptions = _ => new OcrOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.PdfToImage,
            Title = "PDF → imagens",
            Description = "Uma imagem por página, na resolução escolhida.",
            InputKinds = [MediaKind.Pdf],
            OutputFormats = PdfToImageOptions.OutputFormats,
            DefaultOptions = _ => new PdfToImageOptions()
        },

        new OperationDescriptor
        {
            Id = OperationIds.PdfMerge,
            Title = "Juntar PDF",
            Description = "Vários PDFs viram um só, na ordem escolhida.",
            InputKinds = [MediaKind.Pdf],
            OutputFormats = ["pdf"],
            DefaultOptions = _ => new PdfMergeOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.PdfSplit,
            Title = "Dividir PDF",
            Description = "Extrai páginas escolhidas ou separa em um arquivo por página ou por bloco.",
            InputKinds = [MediaKind.Pdf],
            OutputFormats = ["pdf"],
            DefaultOptions = _ => new PdfSplitOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.ImageToPdf,
            Title = "Imagens → PDF",
            Description = "Uma imagem por página, em A4 ou no tamanho da imagem.",
            InputKinds = [MediaKind.Image],
            OutputFormats = ["pdf"],
            DefaultOptions = _ => new ImageToPdfOptions()
        },

        // O estudio recebe varios arquivos de uma vez e tem telas proprias: sem tipo de
        // entrada, nunca aparece entre as conversoes de um arquivo, mas o plugin o anuncia.
        new OperationDescriptor
        {
            Id = OperationIds.StudioExport,
            Title = "Estúdio",
            Description = "Monta vídeos, imagens, textos e música num vídeo, GIF, imagem, áudio ou texto para as redes.",
            InputKinds = [],
            OutputFormats = ["mp4", "gif", "png", "mp3", "txt"],
            DefaultOptions = _ => new StudioExportOptions { Project = Studio.StudioRules.NewProject("instagram-reels") }
        },

        // A separacao da criacao musical: o site manda o audio ao plugin, que roda o modelo
        // nativo (ONNX Runtime) bem mais rapido que o WASM do navegador. No conversor do
        // aplicativo, aparece para qualquer audio (4 faixas, 48 kHz).
        new OperationDescriptor
        {
            Id = OperationIds.AudioNormalize,
            Title = "Deixar todas no mesmo volume",
            Description = "Mede o volume de cada música e iguala todas, para nenhuma ficar mais alta que a outra. Os originais não mudam.",
            InputKinds = [MediaKind.Audio],
            OutputFormats = ["original", .. FormatCatalog.AudioOutputFormats],
            DefaultOptions = _ => new AudioNormalizeOptions()
        },
        new OperationDescriptor
        {
            Id = OperationIds.MusicSeparate,
            Title = "Separar faixas (IA)",
            Description = "Separa voz, bateria, baixo e outros (Spleeter 4 faixas, MIT) no próprio computador.",
            InputKinds = [MediaKind.Audio],
            OutputFormats = ["wav"],
            DefaultOptions = _ => new MusicSeparateOptions()
        },

        new OperationDescriptor
        {
            Id = OperationIds.MusicStemsPackage,
            Title = "Separar faixas em .zip (experimental)",
            Description = "Voz, bateria, baixo e outros (Spleeter) ou também guitarra e piano (RoFormer), juntos como você quiser, com efeitos e plugins em cada faixa.",
            InputKinds = [MediaKind.Audio],
            OutputFormats = ["zip"],
            DefaultOptions = _ => new MusicStemsPackageOptions { Package = Music.MusicStemPackage.ToJson(Music.MusicStemPackage.ReadRequest(null)) }
        },
        new OperationDescriptor
        {
            Id = OperationIds.VideoVoice,
            Title = "Tirar ou isolar a voz do vídeo (experimental)",
            Description = "Tira a narração e mantém a trilha e os efeitos, ou deixa só a voz, com efeitos no áudio que fica. A imagem não é recodificada.",
            InputKinds = [MediaKind.Video],
            RequiresAudioTrack = true,
            OutputFormats = ["mp4", "webm", "mkv", "mov"],
            DefaultOptions = info => new VideoVoiceOptions
            {
                Package = Music.MusicStemPackage.ToJson(Music.MusicStemPackage.ReadRequest(null, defaultKeep: "resto")),
                OutputFormat = info?.Extension.TrimStart('.').ToLowerInvariant() is "webm" or "mkv" or "mov" ? info.Extension.TrimStart('.').ToLowerInvariant() : "mp4"
            }
        },

        new OperationDescriptor
        {
            Id = OperationIds.VideoDub,
            Title = "Dublar para outro idioma",
            Description = "Traduz as falas e cria as vozes no idioma escolhido, com a música e os efeitos originais. A imagem não é recodificada.",
            InputKinds = [MediaKind.Video, MediaKind.Audio],
            RequiresAudioTrack = true,
            OutputFormats = ["mp4", "mkv", "webm", "mov", "m4a", "mp3", "wav"],
            DefaultOptions = info => new DubbingOptions
            {
                OutputFormat = info?.Kind == MediaKind.Audio ? "m4a"
                    : info?.Extension.TrimStart('.').ToLowerInvariant() is "webm" or "mkv" or "mov" ? info.Extension.TrimStart('.').ToLowerInvariant() : "mp4"
            }
        },

        new OperationDescriptor
        {
            Id = OperationIds.AudioRestore,
            Title = "Restaurar áudio com IA (experimental)",
            Description = "Analisa a gravação e trata só o que encontrar: zumbido, estalos, recorte, chiado e ruído de fundo. O original não muda.",
            InputKinds = [MediaKind.Audio],
            OutputFormats = ["wav", "flac", "mp3"],
            DefaultOptions = _ => new AudioRestoreOptions { Restoration = """{"perfil":"auto","intensidade":35,"formato":"wav-24"}""" }
        },

        // Marcos seguintes: aparecem na interface como indisponíveis, sem prometer o que ainda não existe.
        new OperationDescriptor
        {
            Id = OperationIds.DocumentConvert,
            Title = "Converter documento",
            Description = "DOCX, XLSX, PPTX, ODT, Markdown e HTML via LibreOffice/Pandoc.",
            InputKinds = [MediaKind.Document],
            Available = false,
            Milestone = "Marco 7",
            OutputFormats = ["pdf", "docx", "html", "txt"],
            DefaultOptions = _ => new ImageConvertOptions()
        }
    ];

    private static string SuggestImageFormat(MediaInfo? info) =>
        string.Equals(info?.Extension, "webp", StringComparison.OrdinalIgnoreCase) ? "jpg" : "webp";
}
