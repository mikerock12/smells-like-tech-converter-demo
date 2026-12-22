using Microsoft.UI.Xaml.Controls;
using Windows.Media.Core;
using Windows.Media.Playback;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal static class PreviewMedia
{
    public static void Close(MediaPlayerElement element, MediaPlayer player)
    {
        MediaSource? source = null;
        try
        {
            source = player.Source as MediaSource;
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
            try { player.Dispose(); }
            catch (Exception e) { System.Diagnostics.Debug.WriteLine(e); }
            try { source?.Dispose(); }
            catch (Exception e) { System.Diagnostics.Debug.WriteLine(e); }
        }
    }
}
