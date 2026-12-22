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
        public void Probe_Rejects_Garbage() => Assert.Null(PlayerFfmpegMedia.Parse("não é json"));
    }
}
