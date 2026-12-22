namespace SmellsLikeTech.Converter.Engine.Image;

/// <summary>Usa a IFD RGB da prévia, sem pedir demosaic do plano CFA.</summary>
public static class PlayerRawPreview
{
    public static string Create(string source)
    {
        var bytes = File.ReadAllBytes(source);
        if (bytes.Length < 8) throw new InvalidDataException("RAW sem prévia TIFF.");
        var little = bytes[0] == 73 && bytes[1] == 73;
        if (!little && !(bytes[0] == 77 && bytes[1] == 77)) throw new InvalidDataException("RAW sem prévia TIFF.");
        ushort U16(int offset) => little ? BitConverter.ToUInt16(bytes, offset) : System.Buffers.Binary.BinaryPrimitives.ReadUInt16BigEndian(bytes.AsSpan(offset, 2));
        uint U32(int offset) => little ? BitConverter.ToUInt32(bytes, offset) : System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(bytes.AsSpan(offset, 4));
        if (U16(2) != 42) throw new InvalidDataException("RAW sem prévia TIFF.");
        var ifd = checked((int)U32(4));
        var count = U16(ifd);
        if (count > 512) throw new InvalidDataException("Diretório da prévia grande demais.");
        var changed = false;
        for (var index = 0; index < count; index++)
        {
            var entry = ifd + 2 + index * 12;
            if (entry + 12 > bytes.Length) throw new InvalidDataException("Diretório da prévia truncado.");
            var tag = U16(entry);
            if (tag >= 50700)
            {
                bytes[entry] = little ? (byte)0x00 : (byte)0x64;
                bytes[entry + 1] = little ? (byte)0x64 : (byte)0x00;
                changed = true;
            }
        }
        if (!changed) throw new InvalidDataException("O RAW não tem uma prévia DNG identificável.");
        var destination = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N") + ".tif");
        File.WriteAllBytes(destination, bytes);
        return destination;
    }
}
