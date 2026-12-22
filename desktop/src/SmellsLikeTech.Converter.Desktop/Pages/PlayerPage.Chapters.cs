using System.Runtime.InteropServices;
using System.Text;
using Microsoft.UI.Xaml.Controls;
using Windows.Media.Playback;
using Windows.Storage;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private const int ChapterWindow = 2 * 1024 * 1024;

    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_av_chapters(nint input, uint matroska);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_text_new(nuint length);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_text_bytes(nint handle);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_text_length(nint handle);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_text_drop(nint handle);

    private async Task ReadChaptersAsync(StorageFile file, MediaPlayer media, StackPanel content)
    {
        try
        {
            using var input = await file.OpenStreamForReadAsync();
            if (!ReferenceEquals(media, player) || !input.CanSeek || input.Length < 12) return;
            var prefix = new byte[(int)Math.Min(input.Length, ChapterWindow)];
            await input.ReadExactlyAsync(prefix);
            var mkv = prefix.AsSpan(0, 4).SequenceEqual(new byte[] { 0x1a, 0x45, 0xdf, 0xa3 });
            if (!mkv && !prefix.AsSpan(4, 4).SequenceEqual("ftyp"u8)) return;
            var text = await Task.Run(() => ParseChapterWindow(prefix, mkv));
            if (!ReferenceEquals(media, player)) return;
            if (text.Length == 0 && !mkv && input.Length > ChapterWindow)
            {
                input.Position = input.Length - ChapterWindow;
                await input.ReadExactlyAsync(prefix);
                text = await Task.Run(() => ParseChapterWindow(prefix, false));
                if (!ReferenceEquals(media, player)) return;
            }
            var choices = new ComboBox { Header = Linguagem.T("Capítulos") };
            var playback = media.PlaybackSession;
            foreach (var line in text.Split('\n', StringSplitOptions.RemoveEmptyEntries))
            {
                var tab = line.IndexOf('\t');
                if (tab < 0 || !long.TryParse(line.AsSpan(0, tab), out var position) ||
                    position < 0 || position > playback.NaturalDuration.Ticks / 10) continue;
                var time = TimeSpan.FromTicks(position * 10);
                choices.Items.Add(new ComboBoxItem { Tag = time, Content = $"{time:mm\\:ss} · {line[(tab + 1)..]}" });
            }
            if (choices.Items.Count == 0) return;
            choices.SelectionChanged += async (_, _) =>
            {
                if (!ReferenceEquals(media, player) || !playback.CanSeek || choices.SelectedItem is not ComboBoxItem { Tag: TimeSpan to }) return;
                choices.SelectedIndex = -1;
                await SeekPlaybackAsync(to);
            };
            content.Children.Insert(0, choices);
        }
        catch (Exception error) when (error is not OutOfMemoryException) { }
    }

    private static string ParseChapterWindow(byte[] bytes, bool mkv)
    {
        var input = slt_player_text_new((nuint)bytes.Length);
        if (input == 0) return "";
        nint output = 0;
        try
        {
            Marshal.Copy(bytes, 0, slt_player_text_bytes(input), bytes.Length);
            output = slt_player_av_chapters(input, mkv ? 1u : 0u);
            return output == 0 ? "" : Marshal.PtrToStringUTF8(slt_player_text_bytes(output), (int)slt_player_text_length(output)) ?? "";
        }
        finally
        {
            if (output != 0) slt_player_text_drop(output);
            slt_player_text_drop(input);
        }
    }
}
