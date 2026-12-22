using System.Text;
using SmellsLikeTech.Converter.Engine.Documents;
using UglyToad.PdfPig.Content;
using UglyToad.PdfPig.Core;
using UglyToad.PdfPig.Fonts.Standard14Fonts;
using UglyToad.PdfPig.Writer;
using Windows.Media.Core;
using Windows.Media.Playback;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerRuntimeTests
{
    [Fact]
    public void PdfSearch_Finds_Actual_Pages_And_Honors_Cancellation()
    {
        var builder = new PdfDocumentBuilder();
        var font = builder.AddStandard14Font(Standard14Font.Helvetica);
        foreach (var line in new[] { "Primeira", "Ensaio do Player", "ENSAIO DO PLAYER" })
            builder.AddPage(PageSize.A4).AddText(line, 12, new PdfPoint(50, 700), font);
        var pdf = builder.Build();
        using var input = new MemoryStream(pdf);
        Assert.Equal([2, 3], PdfReader.FindPages(input, "  ensaio  do player ", CancellationToken.None));
        using (var page = new MemoryStream(pdf)) Assert.Equal("Ensaio do Player", PdfReader.PageText(page, 2, CancellationToken.None));
        using (var outside = new MemoryStream(pdf)) Assert.Throws<ArgumentOutOfRangeException>(() => PdfReader.PageText(outside, 4, CancellationToken.None));
        using var canceled = new MemoryStream(pdf);
        Assert.Throws<OperationCanceledException>(() => PdfReader.FindPages(canceled, "Player", new CancellationToken(true)));
    }

    [Fact]
    public async Task SystemDecoder_Opens_And_Seeks_Local_Wave_Without_Window()
    {
        var path = Path.Combine(Path.GetTempPath(), Guid.NewGuid() + ".wav");
        try
        {
            const int rate = 16000;
            const int samples = rate * 2;
            using (var writer = new BinaryWriter(File.Create(path), Encoding.ASCII))
            {
                writer.Write("RIFF"u8); writer.Write(36 + samples * 2); writer.Write("WAVEfmt "u8);
                writer.Write(16); writer.Write((short)1); writer.Write((short)1);
                writer.Write(rate); writer.Write(rate * 2); writer.Write((short)2); writer.Write((short)16);
                writer.Write("data"u8); writer.Write(samples * 2);
                for (var index = 0; index < samples; index++)
                    writer.Write((short)(Math.Sin(index * 2 * Math.PI * 440 / rate) * 6000));
            }
            var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            using var source = MediaSource.CreateFromUri(new Uri(path));
            using var player = new MediaPlayer { AutoPlay = false, IsMuted = true };
            player.CommandManager.IsEnabled = false;
            player.MediaOpened += (_, _) => opened.TrySetResult();
            player.MediaFailed += (_, problem) => opened.TrySetException(new InvalidDataException(problem.Error.ToString()));
            player.Source = new MediaPlaybackItem(source);
            await opened.Task.WaitAsync(TimeSpan.FromSeconds(10));
            Assert.Equal(TimeSpan.FromSeconds(2), player.PlaybackSession.NaturalDuration);
            Assert.True(player.PlaybackSession.CanSeek);
            var sought = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            player.PlaybackSession.SeekCompleted += (_, _) => sought.TrySetResult();
            player.PlaybackSession.Position = TimeSpan.FromSeconds(1);
            await sought.Task.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.InRange(player.PlaybackSession.Position.TotalMilliseconds, 950, 1050);
        }
        finally { File.Delete(path); }
    }

    [Fact]
    public async Task SystemDecoder_Selects_An_Embedded_Audio_Track_And_Keeps_Position()
    {
        using var source = MediaSource.CreateFromUri(new Uri(Path.Combine(AppContext.BaseDirectory, "two-audio-tracks.m4a")));
        using var player = new MediaPlayer { AutoPlay = false, IsMuted = true };
        player.CommandManager.IsEnabled = false;
        var item = new MediaPlaybackItem(source);
        var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        player.MediaOpened += (_, _) => opened.TrySetResult();
        player.MediaFailed += (_, problem) => opened.TrySetException(new InvalidDataException(problem.Error.ToString()));
        player.Source = item;
        await opened.Task.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(2, item.AudioTracks.Count);

        var sought = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        player.PlaybackSession.SeekCompleted += (_, _) => sought.TrySetResult();
        player.PlaybackSession.Position = TimeSpan.FromSeconds(2);
        await sought.Task.WaitAsync(TimeSpan.FromSeconds(5));
        var changed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        item.AudioTracks.SelectedIndexChanged += (_, _) => changed.TrySetResult();
        Assert.InRange(item.AudioTracks.SelectedIndex, 0, 1);
        var otherTrack = 1 - item.AudioTracks.SelectedIndex;
        item.AudioTracks.SelectedIndex = otherTrack;
        await changed.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(otherTrack, item.AudioTracks.SelectedIndex);
        Assert.InRange(player.PlaybackSession.Position.TotalMilliseconds, 1950, 2050);
    }
}
