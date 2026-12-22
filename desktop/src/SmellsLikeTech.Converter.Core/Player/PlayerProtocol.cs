using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Adaptador serializado do protocolo JSON executado pelo núcleo Rust.</summary>
public sealed class PlayerProtocol : SafeHandleZeroOrMinusOneIsInvalid
{
    public const string Schema = "slt.player.v1";
    public const int MaxBytes = 64 * 1024;

    public PlayerProtocol() : base(ownsHandle: true)
    {
        SetHandle(slt_player_proto_new());
        if (IsInvalid) throw new InvalidOperationException("Não foi possível criar o protocolo do Player.");
    }

    public string Execute(string request)
    {
        var bytes = System.Text.Encoding.UTF8.GetBytes(request);
        if (bytes.Length == 0 || bytes.Length > MaxBytes) throw new ArgumentException("O comando excede 64 KiB.", nameof(request));
        var response = slt_player_proto_request(this, bytes, (nuint)bytes.Length);
        if (response == IntPtr.Zero) throw new InvalidDataException("O núcleo recusou o comando.");
        try
        {
            var length = checked((int)slt_player_proto_response_length(response));
            var output = new byte[length];
            Marshal.Copy(slt_player_proto_response_bytes(response), output, 0, length);
            return System.Text.Encoding.UTF8.GetString(output);
        }
        finally { slt_player_proto_response_drop(response); }
    }

    public static string Capabilities(uint platform, uint backend)
    {
        var response = slt_player_proto_capabilities(platform, backend);
        if (response == IntPtr.Zero) throw new InvalidDataException("Plataforma ou backend desconhecido.");
        try
        {
            var length = checked((int)slt_player_proto_response_length(response));
            var output = new byte[length];
            Marshal.Copy(slt_player_proto_response_bytes(response), output, 0, length);
            return System.Text.Encoding.UTF8.GetString(output);
        }
        finally { slt_player_proto_response_drop(response); }
    }

    protected override bool ReleaseHandle()
    {
        slt_player_proto_drop(handle);
        return true;
    }

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_proto_new();
    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_proto_request(PlayerProtocol protocol, byte[] input, nuint length);
    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_proto_response_bytes(IntPtr response);
    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_proto_response_length(IntPtr response);
    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_proto_response_drop(IntPtr response);
    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_proto_capabilities(uint platform, uint backend);
    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_proto_drop(IntPtr protocol);
}
