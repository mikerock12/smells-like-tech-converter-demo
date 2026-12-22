using System.Runtime.InteropServices;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal readonly record struct PlayerVideoColor(uint Primaries, uint Transfer, uint Matrix, uint Range, bool Mastering)
{
    private const int Window = 2 * 1024 * 1024;

    public uint[] MediaFoundationValues() =>
    [
        Transfer switch { 1 or 6 => 5, 16 => 15, 18 => 16, _ => 0 },
        Primaries switch { 1 => 2, 4 => 3, 5 => 4, 6 => 5, 9 => 9, _ => 0 },
        Matrix switch { 1 => 1, 5 or 6 => 2, 7 => 3, 9 => 4, 10 => 5, _ => 0 },
        Range switch { 1 => 2, 2 => 1, _ => 0 },
    ];

    public static PlayerVideoColor? Read(string path, int track)
    {
        if (path.Length == 0 || track is < 0 or >= 64) return null;
        try
        {
            using var stream = File.OpenRead(path);
            var bytes = new byte[(int)Math.Min(stream.Length, Window)];
            if (bytes.Length < 16) return null;
            var values = new uint[5];
            stream.ReadExactly(bytes);
            if (slt_player_av_color(bytes, (nuint)bytes.Length, (nuint)track, values) == 0)
            {
                if (stream.Length <= Window || !bytes.AsSpan(4, 4).SequenceEqual("ftyp"u8)) return null;
                stream.Position = stream.Length - Window;
                stream.ReadExactly(bytes);
                if (slt_player_av_color(bytes, (nuint)bytes.Length, (nuint)track, values) == 0) return null;
            }
            return new(values[0], values[1], values[2], values[3], values[4] != 0);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return null; }
    }

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_av_color([In] byte[] bytes, nuint length, nuint track, [Out] uint[] metadata);
}
