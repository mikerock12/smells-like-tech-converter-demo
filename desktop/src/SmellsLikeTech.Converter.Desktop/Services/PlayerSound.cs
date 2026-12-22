using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal sealed record PlayerSoundSettings(uint Route = 0, float Width = 1, float Compression = 0, float Crossfeed = 0,
    float Gain = 0, float Balance = 0, bool Enabled = true, float[]? Bands = null, float Center = 1, float Lfe = 0,
    bool Normalize = false, double FadeIn = 0, double FadeOut = 0);

internal sealed class PlayerSound : SafeHandleZeroOrMinusOneIsInvalid
{
    private const string Library = "slt_player";
    private PlayerSoundSettings? parameters;

    public PlayerSound(int sampleRate) : base(true) => SetHandle(slt_player_dsp_new((uint)sampleRate));

    public void Configure(PlayerSoundSettings settings, float tagGain = 0)
    {
        if (IsInvalid || ReferenceEquals(parameters, settings)) return;
        var previous = parameters;
        parameters = settings;
        slt_player_dsp_gain(this, Math.Clamp(settings.Gain + (settings.Normalize ? tagGain : 0), -60, 12), settings.Balance);
        if (!ReferenceEquals(previous?.Bands, settings.Bands))
            for (var band = 0; band < 10; band++)
                slt_player_dsp_band(this, (nuint)band, settings.Bands?[band] ?? 0);
        slt_player_dsp_options(this, settings.Route, settings.Width, settings.Compression, settings.Crossfeed, settings.Enabled ? 1u : 0u);
    }

    public void Process(float[] samples, int frames)
    {
        if (!IsInvalid && parameters?.Enabled == true) slt_player_dsp_process(this, samples, (nuint)frames);
    }

    protected override bool ReleaseHandle()
    {
        slt_player_dsp_drop(handle);
        return true;
    }

    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_dsp_new(uint rate);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_dsp_drop(nint handle);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_dsp_process(PlayerSound handle, [In, Out] float[] frames, nuint count);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_dsp_gain(PlayerSound handle, float gain, float balance);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_dsp_band(PlayerSound handle, nuint band, float db);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_dsp_options(PlayerSound handle, uint route, float width, float compression, float crossfeed, uint enabled);
}
