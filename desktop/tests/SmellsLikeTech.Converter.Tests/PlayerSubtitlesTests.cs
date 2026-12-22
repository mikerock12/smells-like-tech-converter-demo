using System.Text;
using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Legendas do núcleo Rust pela mesma ABI C que o Player WinUI usa.</summary>
public sealed class PlayerSubtitlesTests
{
    [Fact]
    public void Reads_Srt_Ass_Ttml_And_Legacy_Encodings()
    {
        var srt = PlayerSubtitles.Read("a.srt", Encoding.UTF8.GetBytes("1\r\n00:00:01,000 --> 00:00:02,500\r\nOlá\r\nmundo\r\n"));
        Assert.Equal(PlayerSubtitles.Srt, srt.Format);
        Assert.Equal([new SubtitleCue(1_000_000, 2_500_000, "Olá\nmundo")], srt.Cues);

        var ass = PlayerSubtitles.Read("a.ass", Encoding.UTF8.GetBytes(
            "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,{\\i1}x{\\i0}\\Ny\n"));
        Assert.Equal(PlayerSubtitles.Ass, ass.Format);
        Assert.Equal("x\ny", ass.Cues[0].Text);

        var ttml = PlayerSubtitles.Read("a.ttml", Encoding.UTF8.GetBytes(
            "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"00:00:05.000\" end=\"00:00:06.000\">t</p></div></body></tt>"));
        Assert.Equal(PlayerSubtitles.Ttml, ttml.Format);
        Assert.Equal(5_000_000, ttml.Cues[0].Start);

        byte[] latin = [.. Encoding.ASCII.GetBytes("1\n00:00:01,000 --> 00:00:02,000\nA"), 0xE7, 0xE3, 0x6F, 0x0A];
        Assert.Throws<InvalidDataException>(() => PlayerSubtitles.Read("l.srt", latin));
        Assert.Equal("Ação", PlayerSubtitles.Read("l.srt", latin, 1).Cues[0].Text);
        Assert.Throws<InvalidDataException>(() => PlayerSubtitles.Read("x.srt", Encoding.UTF8.GetBytes("<html>")));
    }

    [Fact]
    public void Edits_Split_Merge_And_Exports_With_Timing()
    {
        List<SubtitleCue> cues = [new(1_000_000, 3_000_000, "Olá mundo")];
        var (split, selected) = PlayerSubtitles.Change(cues, 0, cues[0], 2_000_000, 3);
        Assert.Equal(0, selected);
        Assert.Equal([new SubtitleCue(1_000_000, 2_000_000, "Olá"), new SubtitleCue(2_000_000, 3_000_000, "mundo")], split);
        Assert.Throws<ArgumentException>(() => PlayerSubtitles.Change(cues, 0, cues[0], 2_000_000, 0));
        Assert.Throws<ArgumentException>(() => PlayerSubtitles.Change(cues, 0, cues[0] with { Text = "a\n\nb" }));
        var (merged, _) = PlayerSubtitles.Merge(split, 0);
        Assert.Equal([new SubtitleCue(1_000_000, 3_000_000, "Olá\nmundo")], merged);

        var timing = new SubtitleTiming(-500_000, 1);
        Assert.Single(PlayerSubtitles.Active(merged, timing, 600_000));
        Assert.Empty(PlayerSubtitles.Active(merged, timing, 2_600_000));
        foreach (var format in new[] { PlayerSubtitles.Srt, PlayerSubtitles.Vtt, PlayerSubtitles.Ass })
        {
            var text = PlayerSubtitles.Write(merged, timing, format);
            Assert.Equal([new SubtitleCue(500_000, 2_500_000, "Olá\nmundo")], PlayerSubtitles.Read("x", Encoding.UTF8.GetBytes(text)).Cues);
        }
        Assert.Throws<InvalidDataException>(() => PlayerSubtitles.Write([new(0, 1000, "{x}")], SubtitleTiming.None, PlayerSubtitles.Ass));
        Assert.Throws<InvalidDataException>(() => PlayerSubtitles.Write(merged, new SubtitleTiming(-5_000_000, 1), PlayerSubtitles.Srt));
    }

    [Fact]
    public void Parses_Typed_Times_And_Searches_Without_Accents()
    {
        Assert.Equal(3_723_456_000L, PlayerSubtitles.ParseClock("1:02:03.456"));
        Assert.Equal(83_500_000L, PlayerSubtitles.ParseClock("1:23,5"));
        Assert.Equal(1_250_000L, PlayerSubtitles.ParseClock("1.25"));
        Assert.Null(PlayerSubtitles.ParseClock("1:75"));
        Assert.Null(PlayerSubtitles.ParseClock("abc"));
        Assert.Equal("1:02:03.456", PlayerSubtitles.Clock(3_723_456_000));
        List<SubtitleCue> cues = [new(0, 1, "Ação rápida"), new(1, 2, "outra")];
        Assert.Equal([0], PlayerSubtitles.Search(cues, "ACAO"));
    }
}
