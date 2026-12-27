using Microsoft.UI.Xaml.Controls;
using Windows.Media.Core;
using Windows.Media.Playback;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal static class PreviewMedia
{
    private static volatile Task discarding = Task.CompletedTask;

    /// <summary>
    /// Espera o descarte do player anterior sem parar a tela. Abrir um arquivo ou outra mídia enquanto
    /// ele se desfaz prende os dois lados: trocar rápido de faixa congelava o aplicativo.
    /// </summary>
    public static Task SettledAsync() => Task.WhenAny(discarding, Task.Delay(TimeSpan.FromSeconds(5)));

    public static void Close(MediaPlayerElement element, MediaPlayer player, MediaSource? owned = null)
    {
        var source = owned;
        try
        {
            source ??= player.Source as MediaSource;
            if (player.PlaybackSession.CanPause) player.Pause();
            // Um valor local nulo é reaplicado ao próximo player por SetMediaPlayer.
            // Remova o valor local para preservar a fonte ao trocar de aba.
            element.ClearValue(MediaPlayerElement.SourceProperty);
        }
        catch (Exception e) { System.Diagnostics.Debug.WriteLine(e); }
        finally
        {
            // O controle ainda recebe eventos do player até ser desconectado.
            try { element.SetMediaPlayer(null); }
            catch (Exception e) { System.Diagnostics.Debug.WriteLine(e); }
            Discard(player, source);
        }
    }

    /// <summary>
    /// Descarta o player fora da tela. Com o arquivo ainda abrindo, o Windows espera a tela
    /// terminar o descarte e a tela espera o Windows: o aplicativo congelava.
    /// </summary>
    public static Task Discard(MediaPlayer player, IDisposable? source = null)
    {
        var work = Task.Run(() =>
        {
            try { player.Dispose(); }
            catch (Exception e) { System.Diagnostics.Debug.WriteLine(e); }
            try { source?.Dispose(); }
            catch (Exception e) { System.Diagnostics.Debug.WriteLine(e); }
        });
        discarding = Task.WhenAll(discarding, work);
        return work;
    }
}
