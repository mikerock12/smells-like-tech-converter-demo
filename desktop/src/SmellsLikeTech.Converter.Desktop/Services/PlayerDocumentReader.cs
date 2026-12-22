using System.Runtime.InteropServices;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal static class PlayerDocumentReader
{
    public const int InputLimit = 16 * 1024 * 1024;

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_document_open(byte[] bytes, nuint length);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr slt_player_document_bytes(IntPtr document);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_document_length(IntPtr document);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_document_drop(IntPtr document);

    public static string? Read(byte[] bytes)
    {
        var document = slt_player_document_open(bytes, (nuint)bytes.Length);
        if (document == IntPtr.Zero) return null;
        try
        {
            var length = checked((int)slt_player_document_length(document));
            return Marshal.PtrToStringUTF8(slt_player_document_bytes(document), length);
        }
        finally { slt_player_document_drop(document); }
    }
}
