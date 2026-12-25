using SmellsLikeTech.Converter.Core.Dubbing;
using SmellsLikeTech.Converter.Core.Operations;

namespace SmellsLikeTech.Converter.Core.Options;

/// <summary>Dublar um vídeo (ou um áudio): troca as falas de idioma e mantém a música e os efeitos.</summary>
public sealed record DubbingOptions : JobOptions
{
    public override string Operation => OperationIds.VideoDub;
    public override string OutputExtension => OutputFormat;

    /// <summary>Idioma das vozes novas: pt, en, es, zh, hi ou ar.</summary>
    public string Language { get; init; } = "pt";

    /// <summary>"rapida", "voz", "maxima" ou "canto" (música cantada, experimental: VPS, Colab ou placa NVIDIA de 12 GB) (<see cref="DubbingCatalog"/>).</summary>
    public string Model { get; init; } = "voz";

    /// <summary>Idioma falado no original, ou "auto".</summary>
    public string SourceLanguage { get; init; } = "auto";

    /// <summary>Modelo Whisper das falas; cai no melhor instalado.</summary>
    public string SpeechModel { get; init; } = "small";

    /// <summary>Quantas pessoas falam. Zero descobre sozinho.</summary>
    public int People { get; init; }

    /// <summary>Volume da música e dos efeitos, em porcentagem.</summary>
    public int Background { get; init; } = 100;

    /// <summary>Guarda o áudio original como segunda faixa.</summary>
    public bool KeepOriginal { get; init; } = true;

    /// <summary>Acrescenta a tradução como legenda que liga e desliga.</summary>
    public bool Subtitles { get; init; }

    /// <summary>Separar, transcrever, traduzir e gerar as vozes na VPS ou no Colab do cliente.</summary>
    public bool Remote { get; init; }

    /// <summary>Só na música cantada: a letra no idioma novo. Em branco, a letra original é entendida e traduzida.</summary>
    public string Lyrics { get; init; } = "";

    /// <summary>Só na música cantada: estilo e voz pedidos. Em branco, segue a gravação original.</summary>
    public string Style { get; init; } = "";

    public string OutputFormat { get; init; } = "mp4";

    public static IReadOnlyList<string> Formats { get; } = ["mp4", "mkv", "webm", "mov", "m4a", "mp3", "wav"];

    [System.Text.Json.Serialization.JsonIgnore]
    public bool AudioOnly => OutputFormat is "m4a" or "mp3" or "wav";

    public override void Validate()
    {
        var catalog = DubbingCatalog.Default;
        if (catalog.Languages.All(l => l.Id != Language)) throw new ConversionException("unsupported_language", "Escolha um dos seis idiomas da dublagem.");
        if (catalog.Model(Model) is null) throw new ConversionException("unsupported_model", "Modelo de dublagem desconhecido.");
        if (!catalog.Model(Model)!.Speaks(Language)) throw new ConversionException("unsupported_language", "Esta qualidade só dubla para português, inglês e espanhol. Escolha a Rápida ou a Qualidade máxima.");
        if (Lyrics.Length > 20_000 || Style.Length > 1_000) throw new ConversionException("invalid_options", "A letra ou o estilo passou do limite.");
        if (!TranscribeOptions.Languages.ContainsKey(SourceLanguage)) throw new ConversionException("unsupported_language", "Idioma original fora da lista permitida.");
        if (!TranscribeOptions.Models.Contains(SpeechModel)) throw new ConversionException("unsupported_model", "Modelo Whisper fora da lista permitida.");
        if (People is < 0 or > 20 || Background is < 0 or > 200) throw new ConversionException("invalid_options", "Opções de dublagem fora do limite.");
        if (!Formats.Contains(OutputFormat)) throw new ConversionException("unsupported_output_format", "Formato de saída não suportado na dublagem.");
    }

    public override string Summary()
    {
        var catalog = DubbingCatalog.Default;
        return $"Dublar para {catalog.Languages.First(l => l.Id == Language).Label} · {catalog.Model(Model)!.Label}{(Remote ? " · motor remoto" : "")}";
    }
}
