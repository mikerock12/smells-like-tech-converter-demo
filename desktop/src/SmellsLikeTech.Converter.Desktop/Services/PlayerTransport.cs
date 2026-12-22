using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal sealed class PlayerTransport : SafeHandleZeroOrMinusOneIsInvalid
{
    private uint generation;

    public PlayerTransport() : base(ownsHandle: true)
    {
        SetHandle(slt_player_session_new());
        if (IsInvalid) throw new InvalidOperationException("SLT Player session");
        generation = checked((uint)slt_player_session_command(this, Operation.Open, 0, 0));
    }

    internal enum Operation : uint
    {
        Open = 1, Close = 2, Ready = 3, Playing = 4, Paused = 5, Buffering = 6, Clock = 7,
        Ended = 8, Failed = 9, State = 14,
    }

    public long Command(Operation operation, long time = 0) => slt_player_session_command(this, operation, generation, time);

    protected override bool ReleaseHandle()
    {
        slt_player_session_drop(handle);
        return true;
    }

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_session_new();

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern long slt_player_session_command(PlayerTransport session, Operation operation, uint generation, long time);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_session_drop(IntPtr session);
}
