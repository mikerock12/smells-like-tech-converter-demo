using System.Runtime.InteropServices;
using SmellsLikeTech.Converter.Desktop.Services;

if (args.Length != 2) throw new ArgumentException("Use AudioSmoke <slt_player.dll> <audio.m4a>.");
var nativePath = Path.GetFullPath(args[0]);
NativeLibrary.SetDllImportResolver(typeof(PlayerPcmSource).Assembly, (name, _, _) =>
    name == "slt_player" ? NativeLibrary.Load(nativePath) : nint.Zero);

var wave = Path.Combine(Path.GetTempPath(), $"slt-audio-{Guid.NewGuid():N}.wav");
const int Rate = 48000;
const int Duration = 4;
try
{
    WriteTone(wave);
    var results = new List<(double Speed, double Pitch)>
    {
        (0.5, 880.0), (2.0, 220.0), (1.0, 440.0)
    };
    foreach (var (speed, pitch) in results)
    {
        var semitones = pitch > 440 ? 12 : pitch < 440 ? -12 : 0;
        var settings = new PlayerTempoSettings(speed, PlayerPitchMode.Independent, semitones);
        Check(wave, settings, TimeSpan.FromSeconds(.5), (Duration - .5) / speed, pitch);
    }
    using (var aac = new PlayerPcmSource(Path.GetFullPath(args[1]), TimeSpan.Zero, new(1.0, PlayerPitchMode.Preserve, 0.0)))
    {
        var block = new byte[PlayerPcmSource.Block * aac.Format.BlockAlign];
        if (aac.Read(block, default) <= 0) throw new InvalidDataException("AAC produced no PCM.");
        Console.WriteLine($"Media Foundation AAC: {aac.Format.SampleRate} Hz, {aac.Format.Channels} channels.");
    }
    using var sink = await PlayerAdvancedAudio.OpenAsync(wave, TimeSpan.FromSeconds(.5), new(1.0, PlayerPitchMode.Preserve, 0.0), default);
    sink.Volume = 0;
    sink.Play();
    var deadline = DateTime.UtcNow.AddSeconds(8);
    while (sink.Position < TimeSpan.FromSeconds(.75) && sink.Failure is null && DateTime.UtcNow < deadline)
        await Task.Delay(20);
    if (sink.Position < TimeSpan.FromSeconds(.75) || sink.Failure is not null)
        throw new InvalidOperationException("Muted WASAPI clock did not advance.", sink.Failure);
    sink.Pause();
    var paused = sink.Position;
    await Task.Delay(150);
    if (sink.IsPlaying || Math.Abs((sink.Position - paused).TotalSeconds) > .04)
        throw new InvalidOperationException("Muted WASAPI pause did not preserve position.");
    Console.WriteLine($"Muted WASAPI rendered to {paused.TotalSeconds:F3}s and paused.");
}
finally { File.Delete(wave); }

static void WriteTone(string path)
{
    using var stream = File.Create(path);
    using var writer = new BinaryWriter(stream);
    const int Size = Rate * Duration * sizeof(short);
    writer.Write("RIFF"u8);
    writer.Write(36 + Size);
    writer.Write("WAVEfmt "u8);
    writer.Write(16);
    writer.Write((short)1);
    writer.Write((short)1);
    writer.Write(Rate);
    writer.Write(Rate * sizeof(short));
    writer.Write((short)sizeof(short));
    writer.Write((short)16);
    writer.Write("data"u8);
    writer.Write(Size);
    for (var i = 0; i < Rate * Duration; i++) writer.Write((short)(12000 * Math.Sin(Math.Tau * i * 440 / Rate)));
}

static void Check(string path, PlayerTempoSettings settings, TimeSpan start, double duration, double expectedPitch)
{
    using var source = new PlayerPcmSource(path, start, settings);
    var block = new byte[PlayerPcmSource.Block * source.Format.BlockAlign];
    var frames = 0;
    var crossings = new List<double>();
    var previous = 0.0f;
    int bytes;
    while ((bytes = source.Read(block, default)) > 0)
    {
        foreach (var value in MemoryMarshal.Cast<byte, float>(block.AsSpan(0, bytes)))
        {
            if (frames > Rate * .25 && frames < (duration - .25) * Rate && previous <= 0 && value > 0)
                crossings.Add(frames - value / (value - previous));
            frames++;
            previous = value;
        }
    }
    var seconds = frames / (double)Rate;
    var frequency = Rate * (crossings.Count - 1) / (crossings[^1] - crossings[0]);
    if (Math.Abs(seconds - duration) > duration * .01 || Math.Abs(frequency - expectedPitch) > expectedPitch * .01)
        throw new InvalidDataException($"Expected {duration}s at {expectedPitch}Hz, got {seconds}s at {frequency}Hz.");
    Console.WriteLine($"Media Foundation WAV → Rust: {settings.Speed:F2}x, {seconds:F3}s, {frequency:F2}Hz.");
}
