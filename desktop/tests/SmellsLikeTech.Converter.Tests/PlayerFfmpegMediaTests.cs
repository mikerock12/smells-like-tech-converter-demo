namespace SmellsLikeTech.Converter.Desktop.Services
{
    // Nos testes não há Configurações: o FFmpeg vem do PATH.
    internal sealed partial class PlayerFfmpegMedia
    {
        private static (string Ffmpeg, string Ffprobe) ConfiguredPaths() => ("ffmpeg", "ffprobe");
    }
}

namespace SmellsLikeTech.Converter.Tests
{
    using SmellsLikeTech.Converter.Desktop.Services;
    using Xunit;

    public sealed class PlayerFfmpegMediaTests
    {
        [Fact]
        public void Probe_Reads_Video_And_Audio_Streams()
        {
            const string json = """
            {"streams":[{"codec_type":"video","width":1920,"height":1080,"avg_frame_rate":"30000/1001","field_order":"progressive"},
                        {"codec_type":"audio","sample_rate":"44100","channels":2}],
             "format":{"duration":"12.5"}}
            """;
            var info = PlayerFfmpegMedia.Parse(json);
            Assert.NotNull(info);
            Assert.Equal(1920, info!.Width);
            Assert.Equal(1080, info.Height);
            Assert.Equal(12.5, info.Duration.TotalSeconds, 3);
            Assert.Equal(1, info.AudioTracks);
            Assert.Equal(44100, info.AudioRate);
        }

        [Fact]
        public void Probe_Lists_Audio_Tracks_With_Language_And_Title()
        {
            const string json = """
            {"streams":[{"codec_type":"video","width":128,"height":72,"avg_frame_rate":"24/1"},
                        {"codec_type":"audio","sample_rate":"48000","channels":6,"codec_name":"ac3","tags":{"language":"por","title":"Dublado"}},
                        {"codec_type":"audio","sample_rate":"44100","channels":2,"codec_name":"aac"}],
             "format":{"duration":"5"}}
            """;
            var info = PlayerFfmpegMedia.Parse(json, 1);
            Assert.NotNull(info);
            Assert.Equal([new("por", "Dublado", 6), new(null, null, 2)], info!.Tracks);
            Assert.Equal(("aac", 44100, 2), (info.AudioCodec, info.AudioRate, info.AudioChannels));
        }

        [Fact]
        public void Probe_Rejects_Garbage() => Assert.Null(PlayerFfmpegMedia.Parse("não é json"));
    }
}
