using System.Runtime.InteropServices;

namespace SmellsLikeTech.Converter.Core.Music;

/// <summary>
/// ABI 1.6 do núcleo: o preenchimento de áreas da imagem (método de Telea), usado pelo editor
/// de imagem para remover objetos, manchas e fios. É a mesma função do site (WebAssembly) e do
/// Android (JNI).
/// </summary>
public static partial class MusicNative
{
    private const uint InpaintCapability = 1u << 15;

    public static bool HasInpaint => IsAvailable && (Capabilities() & InpaintCapability) != 0;

    [LibraryImport(Library, EntryPoint = "slt_image_inpaint")]
    private static unsafe partial int ImageInpaint(byte* rgba, uint width, uint height, byte* mask, uint radius);

    /// <summary>Preenche no lugar os pixels de <paramref name="rgba"/> (RGBA8 sem pré-multiplicar) onde a máscara não é zero.</summary>
    public static unsafe void Inpaint(byte[] rgba, int width, int height, byte[] mask, int radius = 5)
    {
        if (width < 1 || height < 1 || rgba.Length != (long)width * height * 4 || mask.Length != (long)width * height)
            throw new ArgumentException("Preenchimento: tamanhos incompatíveis.");
        if (!HasInpaint) throw new PlatformNotSupportedException("O preenchimento precisa do núcleo nativo 1.6.");
        fixed (byte* p = rgba)
        fixed (byte* m = mask)
        {
            var resultado = ImageInpaint(p, (uint)width, (uint)height, m, (uint)radius);
            if (resultado != 0) throw new InvalidOperationException(resultado == 1
                ? "Não há pixels conhecidos para preencher a área marcada."
                : $"O núcleo nativo recusou o preenchimento (código {resultado}).");
        }
    }
}
