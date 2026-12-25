namespace SmellsLikeTech.Converter.Core.Options;

/// <summary>
/// As conversões que também rodam na VPS ou no Colab do cliente. Imagens e documentos ficam no
/// computador: eles terminam antes de o envio acabar.
/// </summary>
public static class RemoteConversion
{
    public static bool Supports(JobOptions? options) => options is VideoConvertOptions or ExtractAudioOptions or AudioConvertOptions or AudioNormalizeOptions;

    public static bool IsRemote(JobOptions options) => options switch
    {
        VideoConvertOptions o => o.Remote,
        ExtractAudioOptions o => o.Remote,
        AudioConvertOptions o => o.Remote,
        AudioNormalizeOptions o => o.Remote,
        _ => false,
    };

    public static JobOptions Set(JobOptions options, bool remote) => options switch
    {
        VideoConvertOptions o => o with { Remote = remote },
        ExtractAudioOptions o => o with { Remote = remote },
        AudioConvertOptions o => o with { Remote = remote },
        AudioNormalizeOptions o => o with { Remote = remote },
        _ => options,
    };
}
