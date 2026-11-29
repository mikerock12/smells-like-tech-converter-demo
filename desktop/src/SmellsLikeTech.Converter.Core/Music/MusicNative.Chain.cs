using System.Runtime.InteropServices;

namespace SmellsLikeTech.Converter.Core.Music;

/// <summary>
/// ABI 1.5 do núcleo: o restaurador v4 sobre o arquivo inteiro. A medição (BS.1770, pico
/// verdadeiro, banda, "parede × rampa", zumbido por Welch, plateia e terços) e as duas
/// metades da cadeia (antes e depois do Apollo), no lugar. Os nomes são os do JS
/// (CAMPOS_DA_MEDIDA, PARAMETROS_DA_CADEIA_* e RELATORIO_DA_CADEIA_* de restaurador.mjs).
/// </summary>
public static partial class MusicNative
{
    private const uint ChainCapability = 1u << 14;

    public static readonly IReadOnlyList<double> Thirds = [63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600, 2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000];

    public static readonly IReadOnlyList<string> MeasureFields =
        ["lufs", "picoVerdadeiroDb", "overs", "bandaHz", "quedaNaBordaDb", "zumbidoHz", "zumbidoDb", "plateia",
         .. Thirds.Select(f => $"terco{f:0}")];
    public static readonly IReadOnlyList<string> ChainPreParameters = ["hpfHz", "dehum", "humHz", "declip", "ruido", "pisoDb"];
    public static readonly IReadOnlyList<string> ChainPreReport = ["zumbidoHz", "zumbidoAntesDb", "zumbidoDepoisDb", "filtrosDeZumbido", "recortes", "ruidoDb"];
    public static readonly IReadOnlyList<string> ChainPostParameters = ["eq", "bandaHz", "exciter", "alvoLufs", "tetoDbtp"];
    public static readonly IReadOnlyList<string> ChainPostReport = ["eqMaximoDb", "bandaHz", "exciter", "lufsAntes", "ganhoDb", "limitadorDb", "picoVerdadeiroDb", "lufsDepois"];

    public static bool HasAudioChain => IsAvailable && (Capabilities() & ChainCapability) != 0;

    [LibraryImport(Library, EntryPoint = "slt_audio_measure")]
    private static unsafe partial int AudioMeasure(uint rate, float* left, float* right, uint frames, float* values, uint capacity);
    [LibraryImport(Library, EntryPoint = "slt_audio_chain_pre")]
    private static unsafe partial int AudioChainPre(uint rate, float* left, float* right, uint frames, float* parameters, uint count, float* report, uint capacity);
    [LibraryImport(Library, EntryPoint = "slt_audio_chain_post")]
    private static unsafe partial int AudioChainPost(uint rate, float* left, float* right, uint frames, float* parameters, uint count, float* report, uint capacity);

    private static void ConferirCanais(float[] left, float[]? right)
    {
        if (left.Length == 0) throw new ArgumentException("Áudio vazio.");
        if (right is not null && right.Length != left.Length) throw new ArgumentException("Canais com tamanhos diferentes.");
        if (!HasAudioChain) throw new PlatformNotSupportedException("A cadeia do restaurador v4 precisa do núcleo nativo 1.5.");
    }

    /// <summary>A medição do arquivo inteiro (mono: right nulo).</summary>
    public static unsafe IReadOnlyDictionary<string, double> MeasureAudio(uint rate, float[] left, float[]? right)
    {
        ConferirCanais(left, right);
        var valores = new float[MeasureFields.Count];
        fixed (float* e = left, d = right, v = valores) Conferir(AudioMeasure(rate, e, right is null ? null : d, (uint)left.Length, v, (uint)valores.Length));
        return MeasureFields.Select((nome, i) => (nome, (double)valores[i])).ToDictionary(x => x.nome, x => x.Item2);
    }

    /// <summary>Uma metade da cadeia ("pre" ou "pos"), no lugar. Devolve o relatório por nome.</summary>
    public static unsafe IReadOnlyDictionary<string, double> AudioChain(string stage, uint rate, float[] left, float[]? right, IReadOnlyDictionary<string, double> parameters)
    {
        ConferirCanais(left, right);
        var pre = stage == "pre";
        var nomes = pre ? ChainPreParameters : ChainPostParameters;
        var campos = pre ? ChainPreReport : ChainPostReport;
        var lista = nomes.Select(n => parameters.TryGetValue(n, out var v) && double.IsFinite(v) ? (float)v : 0f).ToArray();
        var relatorio = new float[campos.Count];
        fixed (float* e = left, d = right, p = lista, r = relatorio)
        {
            var dir = right is null ? null : d;
            Conferir(pre ? AudioChainPre(rate, e, dir, (uint)left.Length, p, (uint)lista.Length, r, (uint)relatorio.Length)
                : AudioChainPost(rate, e, dir, (uint)left.Length, p, (uint)lista.Length, r, (uint)relatorio.Length));
        }
        return campos.Select((nome, i) => (nome, (double)relatorio[i])).ToDictionary(x => x.nome, x => x.Item2);
    }
}
