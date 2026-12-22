namespace SmellsLikeTech.Converter.Desktop.Services;

internal sealed partial class PlayerFfmpegMedia
{
    /// <summary>Os caminhos escolhidos em Configurações → Motores (um nome solto é procurado no PATH).</summary>
    private static (string Ffmpeg, string Ffprobe) ConfiguredPaths()
    {
        var settings = App.Services.Settings;
        return (settings.FfmpegPath, settings.FfprobePath);
    }
}
