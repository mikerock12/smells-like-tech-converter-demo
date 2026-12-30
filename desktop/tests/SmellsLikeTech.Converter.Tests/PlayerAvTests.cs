using System.Collections.Concurrent;
using System.Numerics;
using System.Runtime.InteropServices;
using System.Text;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Engine.Image;
using Windows.Graphics.Imaging;
using Windows.Media.Core;
using Windows.Media.Editing;
using Windows.Storage;
using Windows.Storage.Streams;
using Windows.Media.Playback;
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DXGI;
using Vortice.Mathematics;
using NAudio.MediaFoundation;
using Xunit;
using Xunit.Abstractions;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerAvTests(ITestOutputHelper diagnostics)
{
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_av_chapters(nint input, uint matroska);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_text_new(nuint size);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_text_bytes(nint input);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_text_length(nint input);
    [DllImport("slt_player", CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_text_drop(nint input);

    [Theory]
    [InlineData("flash.mp4", 0u)]
    [InlineData("flash.webm", 1u)]
    public void LeOsCapitulosDosDoisConteineresPelaDll(string name, uint matroska)
    {
        var media = File.ReadAllBytes(Fixture(name));
        var input = slt_player_text_new((nuint)media.Length);
        Assert.NotEqual(0, input);
        nint output = 0;
        try
        {
            Marshal.Copy(media, 0, slt_player_text_bytes(input), media.Length);
            output = slt_player_av_chapters(input, matroska);
            Assert.NotEqual(0, output);
            Assert.Equal("0\tInício\n2000000\tRevisão\n",
                Marshal.PtrToStringUTF8(slt_player_text_bytes(output), (int)slt_player_text_length(output)));
        }
        finally
        {
            if (output != 0) slt_player_text_drop(output);
            slt_player_text_drop(input);
        }
    }

    [Fact]
    public async Task DecoderDoWindowsExibeMetadadosDoVideoEAlcancaPosicaoSemJanela()
    {
        using var source = MediaSource.CreateFromUri(new Uri(Fixture("flash.mp4")));
        using var player = new MediaPlayer { AutoPlay = false, IsMuted = true };
        player.CommandManager.IsEnabled = false;
        var item = new MediaPlaybackItem(source);
        var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        player.MediaOpened += (_, _) => opened.TrySetResult();
        player.MediaFailed += (_, failure) => opened.TrySetException(new InvalidDataException(failure.Error.ToString()));
        player.Source = item;
        await opened.Task.WaitAsync(TimeSpan.FromSeconds(15));
        var video = Assert.Single(item.VideoTracks);
        var format = video.GetEncodingProperties();
        Assert.Equal(320u, format.Width);
        Assert.Equal(180u, format.Height);
        Assert.Equal(30.0, (double)format.FrameRate.Numerator / format.FrameRate.Denominator);
        Assert.Single(item.AudioTracks);
        var seeked = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        player.PlaybackSession.SeekCompleted += (_, _) => seeked.TrySetResult();
        player.PlaybackSession.Position = TimeSpan.FromSeconds(2);
        await seeked.Task.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.InRange(player.PlaybackSession.Position.TotalMilliseconds, 1950, 2050);
    }

    [Fact]
    public async Task WinRtApresentaVideoComPcmDoRustEDuracaoAjustadaSemJanela()
    {
        var setup = new PlayerTempoSettings(.5, PlayerPitchMode.Independent, 12, 48000);
        using var dsp = new PlayerVideoDsp(Fixture("flash.mp4"), TimeSpan.FromSeconds(2), setup, new());
        using var source = MediaSource.CreateFromMediaStreamSource(dsp.Source);
        using var player = new MediaPlayer { AutoPlay = false, IsMuted = true, IsVideoFrameServerEnabled = true };
        player.CommandManager.IsEnabled = false;
        dsp.Analyze = true;
        var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var ready = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var frames = 0;
        player.MediaOpened += (_, _) => opened.TrySetResult();
        player.MediaFailed += (_, failure) =>
        {
            var error = new InvalidDataException($"{failure.Error}: {failure.ErrorMessage}", dsp.Failure);
            opened.TrySetException(error);
            ready.TrySetException(error);
        };
        player.VideoFrameAvailable += (_, _) =>
        {
            if (Interlocked.Increment(ref frames) >= 8) ready.TrySetResult();
        };
        var item = new MediaPlaybackItem(source);
        player.Source = item;
        await opened.Task.WaitAsync(TimeSpan.FromSeconds(12));
        var video = Assert.Single(item.VideoTracks);
        Assert.Equal(320u, video.GetEncodingProperties().Width);
        Assert.Equal(48000u, Assert.Single(item.AudioTracks).GetEncodingProperties().SampleRate);
        Assert.InRange(player.PlaybackSession.NaturalDuration.TotalSeconds, 10, 10.2);

        player.Play();
        await ready.Task.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.InRange(dsp.ToSourceTime(player.PlaybackSession.Position).TotalSeconds, 2, 3.5);
        Assert.NotNull(dsp.Spectrum);
        Assert.Null(dsp.Failure);
    }

    [Theory]
    [InlineData(0, 440)]
    [InlineData(1, 660)]
    public void MediaFoundationEntregaAoRustAFaixaSelecionada(int track, int frequency)
    {
        using var pcm = new PlayerPcmSource(Fixture("../two-audio-tracks.webm"), TimeSpan.FromMilliseconds(300),
            new PlayerTempoSettings(1, PlayerPitchMode.Preserve, 0, 48000, AudioTrack: track), new());
        var block = new byte[PlayerPcmSource.Block * pcm.Format.BlockAlign];
        var crossings = new List<int>();
        var index = 0;
        var previous = 0f;
        while (index < 12000)
        {
            var bytes = pcm.Read(block, CancellationToken.None);
            Assert.True(bytes > 0);
            for (var offset = 0; offset < bytes; offset += pcm.Format.BlockAlign, index++)
            {
                var sample = BitConverter.ToSingle(block, offset);
                if (index > 1000 && previous <= 0 && sample > 0) crossings.Add(index);
                previous = sample;
            }
        }
        var measured = (crossings.Count - 1) * 48000.0 / (crossings[^1] - crossings[0]);
        Assert.InRange(measured, frequency - 1.0, frequency + 1.0);
    }

    [Theory]
    [InlineData("hdr-pq.webm", 15u)]
    [InlineData("hdr-hlg.webm", 16u)]
    public void MediaFoundationPreservaPrimariasEMatrizDoVideoHdr(string fixture, uint transfer)
    {
        var source = PlayerMfMedia.Open(Fixture(fixture));
        try
        {
            var track = PlayerMfMedia.Select(source, MediaTypes.MFMediaType_Video, 0);
            source.GetNativeMediaType(track, 0, out var format);
            try
            {
                var video = PlayerVideoDsp.GetVideoEncoding(format, PlayerVideoColor.Read(Fixture(fixture), 0));
                var properties = video.Properties;
                Assert.Equal(transfer, Assert.IsType<uint>(properties[new Guid("5fb0fce9-be5c-4935-a811-ec838f8eed93")]));
                Assert.Equal(9u, Assert.IsType<uint>(properties[new Guid("dbfbe4d7-0740-4ee0-8192-850ab0e21935")]));
                Assert.Equal(4u, Assert.IsType<uint>(properties[new Guid("3e23d450-2c75-4d25-a00e-b91670d12327")]));
                Assert.Equal(2u, Assert.IsType<uint>(properties[new Guid("c21b8ee5-b956-4071-8daf-325edf5cab11")]));
            }
            finally { Marshal.ReleaseComObject(format); }
        }
        finally { Marshal.ReleaseComObject(source); }
    }

    [Fact]
    public async Task VideoSdrContinuaNoDecodificadorDoWindows()
    {
        Assert.Null(await PlayerFfmpegMedia.OpenHdrAsync(Fixture("flash.mp4"), CancellationToken.None));
    }

    // Vídeo de câmera HEVC PQ vertical, com rotação de 90° no contêiner.
    // A amostra não é distribuída. Confere pixels reais, não só o evento MediaOpened.
    [Fact]
    public async Task VideoHdrDeCelularEntregaImagemVerticalComSom()
    {
        if (Environment.GetEnvironmentVariable("SLT_TESTE_VIDEO_HDR") is not { Length: > 0 } path) return;
        using var media = await PlayerFfmpegMedia.OpenHdrAsync(path, CancellationToken.None);
        Assert.NotNull(media);
        Assert.True(media.Info.Height > media.Info.Width);
        Assert.True(media.Info.HasAudio);
        using var source = MediaSource.CreateFromMediaStreamSource(media.Source);
        using var player = new MediaPlayer { IsMuted = true, IsVideoFrameServerEnabled = true };
        player.CommandManager.IsEnabled = false;
        using var gpu = new PlayerVideoGpu(DriverType.Warp);
        gpu.Resize(90, 160);
        using var device = gpu.DxgiDevice.QueryInterface<ID3D11Device>();
        using var target = device.CreateTexture2D(new Texture2DDescription(Format.B8G8R8A8_UNorm, 90, 160, 1, 1, BindFlags.RenderTarget));
        using var surface = target.QueryInterface<IDXGISurface>();
        using var staging = device.CreateTexture2D(new Texture2DDescription(Format.B8G8R8A8_UNorm, 90, 160, 1, 1,
            BindFlags.None, ResourceUsage.Staging, CpuAccessFlags.Read));
        using var context = device.ImmediateContext;
        var ready = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var visible = 0;
        player.MediaOpened += (_, _) => player.Play();
        player.MediaFailed += (_, args) => ready.TrySetException(new InvalidDataException(args.ErrorMessage));
        player.VideoFrameAvailable += (_, _) =>
        {
            if (ready.Task.IsCompleted) return;
            try
            {
                player.CopyFrameToVideoSurface(gpu.Frame);
                gpu.Draw(surface, Vector2.Zero, new());
                context.CopyResource(staging, target);
                var mapped = context.Map(staging, 0, MapMode.Read, Vortice.Direct3D11.MapFlags.None);
                var lit = 0;
                try
                {
                    for (var y = 0; y < 160; y += 8)
                        for (var x = 0; x < 90; x += 6)
                            if (Marshal.ReadByte(mapped.DataPointer, y * (int)mapped.RowPitch + 4 * x + 1) > 24) lit++;
                }
                finally { context.Unmap(staging, 0); }
                if (lit >= 30 && Interlocked.Increment(ref visible) >= 8) ready.TrySetResult();
            }
            catch (Exception error) { ready.TrySetException(error); }
        };
        var item = new MediaPlaybackItem(source);
        player.Source = item;
        try
        {
            await ready.Task.WaitAsync(TimeSpan.FromSeconds(45));
            Assert.Single(item.AudioTracks);
            var video = Assert.Single(item.VideoTracks).GetEncodingProperties();
            Assert.True(video.Height > video.Width);
        }
        finally { player.Source = null; }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Direct2DFiltraQuadrosEComparaOsFlashesComORelogioWinRt(bool useRust)
    {
        using var gpu = new PlayerVideoGpu(DriverType.Warp);
        gpu.Resize(320, 180);
        using var device = gpu.DxgiDevice.QueryInterface<ID3D11Device>();
        using var target = device.CreateTexture2D(new Texture2DDescription(Format.B8G8R8A8_UNorm, 320, 180, 1, 1, BindFlags.RenderTarget));
        using var surface = target.QueryInterface<IDXGISurface>();
        using var staging = device.CreateTexture2D(new Texture2DDescription(Format.B8G8R8A8_UNorm, 1, 1, 1, 1,
            BindFlags.None, ResourceUsage.Staging, CpuAccessFlags.Read));
        using var context = device.ImmediateContext;
        var path = Fixture("flash.mp4");
        using var dsp = useRust ? new PlayerVideoDsp(path, TimeSpan.Zero, new(1, PlayerPitchMode.Preserve, 0), new()) : null;
        using var source = dsp is null ? MediaSource.CreateFromUri(new Uri(path)) : MediaSource.CreateFromMediaStreamSource(dsp.Source);
        using var player = new MediaPlayer { AutoPlay = false, IsMuted = true, IsVideoFrameServerEnabled = true };
        player.CommandManager.IsEnabled = false;
        var finished = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var offsets = new ConcurrentDictionary<int, double>();
        var rendered = 0;
        var look = new PlayerVideoLook(.02f, .05f, .85f, .2f, 1.25f, .1f, .1f, .05f, true);
        player.MediaOpened += (_, _) => player.Play();
        player.MediaEnded += (_, _) => finished.TrySetResult();
        player.MediaFailed += (_, args) => finished.TrySetException(new InvalidDataException(args.ErrorMessage));
        player.VideoFrameAvailable += (_, _) =>
        {
            if (finished.Task.IsCompleted) return;
            try
            {
                var moment = player.PlaybackSession.Position.TotalSeconds;
                player.CopyFrameToVideoSurface(gpu.Frame);
                gpu.Draw(surface, Vector2.Zero, look);
                context.CopySubresourceRegion(staging, 0, 0, 0, 0, target, 0, new Box(160, 90, 0, 161, 91, 1));
                var mapped = context.Map(staging, 0, MapMode.Read, Vortice.Direct3D11.MapFlags.None);
                try
                {
                    Interlocked.Increment(ref rendered);
                    if (Marshal.ReadByte(mapped.DataPointer, 1) < 220) return;
                    var flash = (int)Math.Round(moment);
                    if (flash is >= 1 and <= 4) offsets.TryAdd(flash, (moment - flash) * 1000);
                }
                finally { context.Unmap(staging, 0); }
            }
            catch (Exception error) { finished.TrySetException(error); }
        };

        player.Source = new MediaPlaybackItem(source);
        await finished.Task.WaitAsync(TimeSpan.FromSeconds(15));
        diagnostics.WriteLine($"Quadros Direct2D ({(useRust ? "PCM Rust" : "padrão")}): {rendered}; flash menos relógio nominal WinRT em ms: {string.Join(", ", offsets.OrderBy(x => x.Key).Select(x => $"{x.Key} s → {x.Value:F1}"))}");
        Assert.True(rendered >= 40);
        // This frame-server probe monitors the media clock. The muted WARP
        // session cannot certify the 80 ms budget at the physical outputs.
        Assert.True(offsets.Count >= 3, "At least three distinct flashes must reach the Direct2D surface.");
    }

    [Fact]
    public async Task CapturaUmQuadroEmPngSemJanelaESemAlterarOMp4()
    {
        var path = Fixture("flash.mp4");
        var original = await File.ReadAllBytesAsync(path);
        var source = await StorageFile.GetFileFromPathAsync(path);
        var clip = await MediaClip.CreateFromFileAsync(source);
        var composition = new MediaComposition();
        composition.Clips.Add(clip);
        using var frame = await composition.GetThumbnailAsync(TimeSpan.FromSeconds(2), 160, 90, VideoFramePrecision.NearestFrame);
        var decoder = await BitmapDecoder.CreateAsync(frame);
        using var bitmap = await decoder.GetSoftwareBitmapAsync();
        using var output = new InMemoryRandomAccessStream();
        var png = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, output);
        png.SetSoftwareBitmap(bitmap);
        await png.FlushAsync();
        output.Seek(0);
        using var bytes = output.AsStreamForRead();
        var signature = new byte[8];
        await bytes.ReadExactlyAsync(signature);
        Assert.Equal(new byte[] { 0x89, 0x50, 0x4e, 0x47, 13, 10, 26, 10 }, signature);
        Assert.Equal(160, bitmap.PixelWidth);
        Assert.Equal(90, bitmap.PixelHeight);
        if (JpegXlTools.Find() is { } codec)
        {
            var prefix = Path.Combine(Path.GetTempPath(), $"slt-player-{Guid.NewGuid():N}");
            var pngPath = prefix + ".png";
            var jxlPath = prefix + ".jxl";
            try
            {
                await using (var scratch = File.Create(pngPath))
                {
                    bytes.Position = 0;
                    await bytes.CopyToAsync(scratch);
                }
                using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(15));
                codec.Encode(pngPath, jxlPath, 0, 3, limit.Token);
                var jxl = await File.ReadAllBytesAsync(jxlPath);
                Assert.True(jxl.AsSpan().StartsWith(new byte[] { 0xff, 0x0a }) || jxl.AsSpan(4, 4).SequenceEqual("JXL "u8));
                diagnostics.WriteLine("PNG e JPEG XL aprovados na captura WinRT de 160 × 90.");
            }
            finally { File.Delete(pngPath); File.Delete(jxlPath); }
        }
        Assert.Equal(original, await File.ReadAllBytesAsync(path));
    }

    [Theory]
    [InlineData(44100)]
    [InlineData(48000)]
    [InlineData(96000)]
    [InlineData(192000)]
    public void MediaFoundationEntregaPcmAoRustNaTaxaPedida(int target)
    {
        const int sourceRate = 48_000;
        const int frames = sourceRate / 5;
        var path = Path.Combine(Path.GetTempPath(), $"slt-player-{Guid.NewGuid():N}.wav");
        try
        {
            using (var stream = new BinaryWriter(new FileStream(path, FileMode.CreateNew), Encoding.ASCII))
            {
                stream.Write("RIFF"u8);
                stream.Write(36 + frames * 4);
                stream.Write("WAVEfmt "u8);
                stream.Write(16);
                stream.Write((short)1);
                stream.Write((short)2);
                stream.Write(sourceRate);
                stream.Write(sourceRate * 4);
                stream.Write((short)4);
                stream.Write((short)16);
                stream.Write("data"u8);
                stream.Write(frames * 4);
                for (var frame = 0; frame < frames; frame++)
                {
                    var raw = (short)(15_000 * Math.Sin(2 * Math.PI * 440 * frame / sourceRate));
                    stream.Write(raw);
                    stream.Write((short)(-raw / 2));
                }
            }
            var settings = new PlayerTempoSettings(1, PlayerPitchMode.Preserve, 0, target);
            using var pcm = new PlayerPcmSource(path, TimeSpan.Zero, settings, new PlayerSoundSettings(Enabled: false));
            Assert.Equal(target, pcm.Format.SampleRate);
            pcm.Analyze = true;
            var block = new byte[PlayerPcmSource.Block * pcm.Format.BlockAlign];
            var signal = new List<float>();
            int bytes;
            while ((bytes = pcm.Read(block, CancellationToken.None)) > 0)
            {
                for (var index = 0; index < bytes; index += 8)
                {
                    var left = BitConverter.ToSingle(block, index);
                    var right = BitConverter.ToSingle(block, index + 4);
                    Assert.InRange(left + right * 2, -.0001f, .0001f);
                    signal.Add(left);
                }
            }
            Assert.Equal(target / 5, signal.Count);
            Assert.InRange(Assert.IsType<float[]>(pcm.Spectrum).Max(), .8f, 1f);
            var starts = Enumerable.Range(1, signal.Count - 1).Where(index => signal[index - 1] <= 0 && signal[index] > 0).ToArray();
            var measured = (starts.Length - 1) * (double)target / (starts[^1] - starts[0]);
            Assert.InRange(measured, 439.5, 440.5);
        }
        finally { File.Delete(path); }
    }

    private static string Fixture(string name)
    {
        for (DirectoryInfo? directory = new(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
        {
            var file = Path.Combine(directory.FullName, "fixtures", "player", "av", name);
            if (File.Exists(file)) return file;
        }
        throw new FileNotFoundException(name);
    }
}
