using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Engine.Music;

/// <summary>
/// Restaurador de áudio e os tratamentos novos da separação, sobre WAV float32 em fluxo (a
/// música não precisa caber na RAM): refino dos agudos (Wiener do núcleo) e restauração do arquivo inteiro (diagnóstico,
/// plano e reparo do núcleo). Mesmas regras do site e do Android.
/// </summary>
public sealed partial class MusicTools
{
    public sealed record RestorationResult(string Path, AudioRestoration.Plan Plan, IReadOnlyDictionary<string, double> Diagnosis,
        (double Clicks, double Clips, double DenoiseDb, double LimiterDb)? Stats)
    {
        /// <summary>As medidas do resultado (no volume final): o cartão mostra antes e depois.</summary>
        public IReadOnlyDictionary<string, double> After { get; init; } = Diagnosis;
        /// <summary>A medição da cadeia (BS.1770, banda, zumbido…) antes e depois.</summary>
        public IReadOnlyDictionary<string, double>? Measure { get; init; }
        public IReadOnlyDictionary<string, double>? MeasureAfter { get; init; }
        /// <summary>Os relatórios das duas metades da cadeia (o cartão diz o que foi feito).</summary>
        public IReadOnlyDictionary<string, double>? PreReport { get; init; }
        public IReadOnlyDictionary<string, double>? PostReport { get; init; }
        /// <summary>O ganho do volume final (dB), do relatório da cadeia (e do nivelamento do estúdio).</summary>
        public double FinalGainDb { get; init; }
        /// <summary>Quanto o Apollo levou nesta máquina (item 1: o tempo medido).</summary>
        public double? ApolloSeconds { get; init; }
        /// <summary>"VPS" ou "Colab" quando o Apollo rodou na máquina do cliente; null neste computador.</summary>
        public string? RemoteName { get; init; }
    }
    private const int Block = 1 << 15;

    /// <summary>Taxa de um WAV (cabeçalho fmt).</summary>
    internal static int RateOf(string wav)
    {
        using var stream = File.OpenRead(wav);
        var header = new byte[Math.Min(4096, stream.Length)];
        stream.ReadExactly(header);
        for (var p = 12; p + 8 <= header.Length;)
        {
            var id = System.Text.Encoding.ASCII.GetString(header, p, 4);
            var size = (int)BitConverter.ToUInt32(header, p + 4);
            if (id == "fmt ") return (int)BitConverter.ToUInt32(header, p + 12);
            p += 8 + size + (size & 1);
        }
        throw new ConversionException("invalid_wav", "WAV sem cabeçalho de formato.");
    }

    /// <summary>Refina os agudos de faixas separadas (WAV 44,1 kHz estéreo, mesma duração), trocando os arquivos.</summary>
    internal static void RefineHighs(IReadOnlyList<string> stems, int rate, CancellationToken token)
    {
        if (!MusicNative.HasStemRefine || stems.Count < 2) return;
        var sources = stems.Select(s => new MappedWavSource(s)).ToList();
        var temps = stems.Select(s => s + ".refinando").ToList();
        try
        {
            var frames = sources.Min(s => s.Frames);
            using var refiner = new MusicNative.StemRefiner((uint)rate, stems.Count, 8000, 0.8f);
            var latency = refiner.Latency;
            var writers = temps.Select(t => new StreamingWavWriter(t, 2, rate)).ToList();
            try
            {
                var planar = new float[Block * 2 * stems.Count];
                var channel = new float[Block];
                var left = new float[Block];
                var right = new float[Block];
                var total = frames + latency;
                for (long start = 0; start < total; start += Block)
                {
                    token.ThrowIfCancellationRequested();
                    var n = (int)Math.Min(Block, total - start);
                    for (var s = 0; s < stems.Count; s++)
                        for (var c = 0; c < 2; c++)
                        {
                            if (start < frames) sources[s].Copy(c, start, n, channel);
                            else Array.Clear(channel, 0, n);
                            if (start + n > frames) Array.Clear(channel, (int)Math.Max(0, frames - start), n - (int)Math.Max(0, frames - start));
                            Array.Copy(channel, 0, planar, (s * 2 + c) * n, n);
                        }
                    refiner.Process(planar, n);
                    // A saída vem atrasada: o começo (latência) é descartado e o fim completa a duração.
                    var from = (int)Math.Max(0, latency - start);
                    var count = (int)Math.Min(n - from, frames - (start + from - latency));
                    if (count <= 0) continue;
                    for (var s = 0; s < stems.Count; s++)
                    {
                        Array.Copy(planar, (s * 2) * n + from, left, 0, count);
                        Array.Copy(planar, (s * 2 + 1) * n + from, right, 0, count);
                        writers[s].Write([left, right], 0, count);
                    }
                }
            }
            finally
            {
                foreach (var w in writers) w.Dispose();
            }
        }
        finally
        {
            foreach (var s in sources) s.Dispose();
        }
        for (var i = 0; i < stems.Count; i++) File.Move(temps[i], stems[i], overwrite: true);
    }

    /// <summary>
    /// Restaura um arquivo de áudio (qualquer formato que o FFmpeg leia) e grava no formato
    /// pedido, pela cadeia do v4: diagnóstico e medição → plano → reparo em fluxo (estalos,
    /// brilho, transientes) → cadeia pre → Apollo → cadeia post. `levelMatch`: iguala o RMS ao
    /// do original no fim (A/B do Estúdio de Música). O original não muda.
    /// </summary>
    public async Task<RestorationResult> RestoreAudioAsync(string input, string output, AudioRestoration.Options options,
        IProgress<(string Stage, double Fraction)>? progress, CancellationToken token, bool levelMatch = false, int? rate = null,
        HttpClient? http = null)
    {
        if (!MusicNative.HasAudioRestoration || !MusicNative.HasAudioChain)
            throw new ConversionException("operation_not_available", "O restaurador precisa do núcleo nativo (slt_native.dll) 1.5 ou mais novo.");
        var work = Path.Combine(tempRoot, $"restauracao-{Guid.NewGuid():N}");
        Directory.CreateDirectory(work);
        try
        {
            progress?.Report(("Lendo o áudio", 0));
            var decoded = Path.Combine(work, "entrada.wav");
            string[] taxa = rate is { } r ? ["-ar", r.ToString(System.Globalization.CultureInfo.InvariantCulture)] : [];
            await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", input, "-vn", "-af", "aformat=channel_layouts=mono|stereo", .. taxa, "-c:a", "pcm_f32le", decoded], token);
            var sampleRate = RateOf(decoded);
            var (left, right) = await Task.Run(() => ReadAll(decoded, token), token);
            var (diagnosis, profile) = await Task.Run(() => Diagnose(left, right, sampleRate, f => progress?.Report(("Analisando a qualidade", 0.15 * f)), token), token);
            var measure = MusicNative.MeasureAudio((uint)sampleRate, left, right);
            var plan = AudioRestoration.Build(diagnosis, options, measure);
            var restored = Path.Combine(work, "restaurado.wav");
            if (plan.NoChange)
            {
                progress?.Report(("Gravando o arquivo", 0.97));
                await EncodeAsync(decoded, output, options.Format, token);
                return new RestorationResult(output, plan, diagnosis, null) { Measure = measure, MeasureAfter = measure };
            }
            (double, double, double, double)? stats = null;
            if (plan.Repair)
            {
                stats = await Task.Run(() => RepairInMemory(left, right, sampleRate, plan.Parameters, profile, f => progress?.Report(("Tirando estalos", 0.15 + 0.1 * f)), token), token);
            }
            token.ThrowIfCancellationRequested();
            progress?.Report(("Zumbido, recorte e ruído", 0.25));
            var preReport = await Task.Run(() => MusicNative.AudioChain("pre", (uint)sampleRate, left, right, plan.Chain.Pre), token);
            double? apolloSeconds = null;
            var remoteName = UsesRemote ? remote!.Name : null;
            if (plan.Ai is { } ai)
            {
                // Reparo de compressão por IA (Apollo), depois da limpeza e antes do timbre, a 44,1 kHz
                // estéreo; depois volta à taxa e aos canais do arquivo.
                if (!UsesRemote && !await VerifyAsync(ApolloPath, MusicApollo.Bytes, MusicApollo.Sha256, token))
                {
                    if (http is null) throw new ConversionException("model_missing", "O modelo Apollo não está baixado. Baixe-o nas opções do restaurador.");
                    await EnsureApolloAsync(http, new DirectProgress<double>(f => progress?.Report(("Baixando o modelo Apollo (só na primeira vez)", f))), token);
                }
                var limpo = Path.Combine(work, "limpo.wav");
                WriteAll(limpo, left, right, sampleRate);
                var at44 = Path.Combine(work, "apollo-entrada.wav");
                await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", limpo, "-ac", "2", "-ar", "44100", "-c:a", "pcm_f32le", at44], token);
                var apollo = Path.Combine(work, "apollo.wav");
                var relogio = System.Diagnostics.Stopwatch.StartNew();
                if (UsesRemote) await RestoreRemotelyAsync(at44, apollo, ai.CutoffHz, ai.Mix, work,
                    new DirectProgress<(string Stage, double Fraction)>(p => progress?.Report((p.Stage, 0.35 + 0.55 * p.Fraction))), token);
                else await Task.Run(() => MusicApollo.Restore(ApolloPath, at44, apollo, ai.CutoffHz, ai.Mix, new DirectProgress<double>(f =>
                {
                    // Item 1: o "faltam" pelo ritmo medido aqui.
                    var passado = relogio.Elapsed.TotalSeconds;
                    var faltam = f > 0.02 ? passado * (1 - f) / f : double.NaN;
                    var texto = double.IsFinite(faltam) ? $"Reparando a compressão (Apollo) · faltam ~{(faltam < 90 ? $"{faltam:0} s" : $"{faltam / 60:0} min")}" : "Reparando a compressão (Apollo)";
                    progress?.Report((texto, 0.35 + 0.55 * f));
                }), token), token);
                apolloSeconds = relogio.Elapsed.TotalSeconds;
                var deVolta = Path.Combine(work, "apollo-de-volta.wav");
                await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", apollo, "-ac", (right is null ? 1 : 2).ToString(System.Globalization.CultureInfo.InvariantCulture),
                    "-ar", sampleRate.ToString(System.Globalization.CultureInfo.InvariantCulture), "-c:a", "pcm_f32le", deVolta], token);
                FitLength(deVolta, left.Length, right is null ? 1 : 2, sampleRate, token);
                (left, right) = ReadAll(deVolta, token);
            }
            token.ThrowIfCancellationRequested();
            progress?.Report(("Timbre e volume", 0.92));
            var postReport = await Task.Run(() => MusicNative.AudioChain("pos", (uint)sampleRate, left, right, plan.Chain.Post), token);
            var finalGainDb = postReport.TryGetValue("ganhoDb", out var gdb) ? gdb : 0;
            if (left.Any(v => !float.IsFinite(v)) || (right is not null && right.Any(v => !float.IsFinite(v))))
                throw new ConversionException("restore_invalid", "A restauração produziu amostras inválidas; o original não foi alterado.");
            if (levelMatch) finalGainDb += MatchLevel(diagnosis, left, right);
            var (after, _) = Diagnose(left, right, sampleRate, null, token);
            // Item 12: nada de devolver um arquivo quase mudo no lugar do áudio.
            if (AudioRestoration.NearlySilent(diagnosis.GetValueOrDefault("rmsDb", double.NaN), after.GetValueOrDefault("rmsDb", double.NaN)))
                throw new ConversionException("restore_invalid", AudioRestoration.WarningText("saida_quase_silenciosa"));
            var measureAfter = MusicNative.MeasureAudio((uint)sampleRate, left, right);
            WriteAll(restored, left, right, sampleRate);
            progress?.Report(("Gravando o arquivo", 0.97));
            await EncodeAsync(restored, output, options.Format, token);
            return new RestorationResult(output, plan, diagnosis, stats)
            {
                After = after, Measure = measure, MeasureAfter = measureAfter, PreReport = preReport, PostReport = postReport, FinalGainDb = finalGainDb, ApolloSeconds = apolloSeconds, RemoteName = apolloSeconds is null ? null : remoteName,
            };
        }
        finally
        {
            try { Directory.Delete(work, true); } catch (IOException) { }
        }
    }

    /// <summary>O WAV inteiro em memória (mono: direito nulo). A cadeia do v4 trabalha sobre o arquivo todo.</summary>
    private static (float[] Left, float[]? Right) ReadAll(string wav, CancellationToken token)
    {
        using var source = new MappedWavSource(wav);
        if (source.Frames <= 0) throw new ConversionException("invalid_wav", "O arquivo não tem áudio.");
        if (source.Frames > int.MaxValue / 2) throw new ConversionException("too_long", "O áudio é longo demais para restaurar de uma vez.");
        var frames = (int)source.Frames;
        var left = new float[frames];
        var right = source.Channels > 1 ? new float[frames] : null;
        var bloco = new float[Block];
        for (var i = 0; i < frames; i += Block)
        {
            token.ThrowIfCancellationRequested();
            var n = Math.Min(Block, frames - i);
            source.Copy(0, i, n, bloco);
            Array.Copy(bloco, 0, left, i, n);
            if (right is null) continue;
            source.Copy(1, i, n, bloco);
            Array.Copy(bloco, 0, right, i, n);
        }
        return (left, right);
    }

    private static void WriteAll(string wav, float[] left, float[]? right, int rate)
    {
        using var writer = new StreamingWavWriter(wav, right is null ? 1 : 2, rate);
        var l = new float[Block];
        var r = new float[Block];
        for (var i = 0; i < left.Length; i += Block)
        {
            var n = Math.Min(Block, left.Length - i);
            Array.Copy(left, i, l, 0, n);
            if (right is not null) Array.Copy(right, i, r, 0, n);
            writer.Write(right is null ? [l] : [l, r], 0, n);
        }
    }

    /// <summary>Diagnóstico (e perfil de ruído) de canais em memória.</summary>
    private static (IReadOnlyDictionary<string, double>, float[]) Diagnose(float[] left, float[]? right, int rate, Action<double>? progress, CancellationToken token)
    {
        using var analyzer = new MusicNative.AudioAnalyzer((uint)rate);
        for (var i = 0; i < left.Length; i += Block)
        {
            token.ThrowIfCancellationRequested();
            var n = Math.Min(Block, left.Length - i);
            analyzer.Feed(left.AsSpan(i, n), right is null ? default : right.AsSpan(i, n));
            progress?.Invoke((i + n) / (double)left.Length);
        }
        return (analyzer.Result(), analyzer.NoiseProfile());
    }

    /// <summary>O reparo em fluxo sobre os canais em memória, no lugar, com a latência descontada.</summary>
    private static (double, double, double, double) RepairInMemory(float[] left, float[]? right, int rate, IReadOnlyDictionary<string, double> parameters, float[] profile,
        Action<double> progress, CancellationToken token)
    {
        using var repair = new MusicNative.AudioRepair((uint)rate, parameters, profile);
        var latency = repair.Latency;
        var frames = left.Length;
        var outL = new float[frames];
        var outR = right is null ? null : new float[frames];
        var l = new float[Block];
        var r = new float[Block];
        var total = frames + latency;
        for (var start = 0; start < total; start += Block)
        {
            token.ThrowIfCancellationRequested();
            var n = Math.Min(Block, total - start);
            var have = Math.Clamp(frames - start, 0, n);
            Array.Clear(l, 0, n);
            Array.Clear(r, 0, n);
            if (have > 0) { Array.Copy(left, start, l, 0, have); if (right is not null) Array.Copy(right, start, r, 0, have); }
            repair.Process(l.AsSpan(0, n), right is null ? default : r.AsSpan(0, n));
            var de = start - latency;
            var primeiro = Math.Max(0, -de);
            var ultimo = Math.Min(n, frames - de);
            if (ultimo > primeiro)
            {
                Array.Copy(l, primeiro, outL, de + primeiro, ultimo - primeiro);
                if (outR is not null) Array.Copy(r, primeiro, outR, de + primeiro, ultimo - primeiro);
            }
            progress(Math.Min(1, (start + n) / (double)total));
        }
        Array.Copy(outL, left, frames);
        if (right is not null && outR is not null) Array.Copy(outR, right, frames);
        return repair.Stats();
    }

    /// <summary>A/B do estúdio: o RMS do original (de −6 a +12 dB), sem passar de −1 dBFS de pico. Devolve o ganho em dB.</summary>
    private static double MatchLevel(IReadOnlyDictionary<string, double> original, float[] left, float[]? right)
    {
        double energia = 0, pico = 0;
        foreach (var v in left) { energia += v * v; pico = Math.Max(pico, Math.Abs(v)); }
        if (right is not null) foreach (var v in right) { energia += v * v; pico = Math.Max(pico, Math.Abs(v)); }
        var rms = Math.Sqrt(energia / (left.Length * (right is null ? 1 : 2)));
        var alvo = Math.Pow(10, original.GetValueOrDefault("rmsDb", double.NaN) / 20);
        if (!(rms > 0) || !double.IsFinite(alvo)) return 0;
        const double ceiling = 0.8912509381337456;
        var ganho = Math.Clamp(alvo / rms, 0.5, 4);
        if (ganho > 1 && pico > 0) ganho = Math.Max(1, Math.Min(ganho, ceiling / pico));
        if (Math.Abs(ganho - 1) < 1e-4) return 0;
        var g = (float)ganho;
        for (var i = 0; i < left.Length; i++) left[i] *= g;
        if (right is not null) for (var i = 0; i < right.Length; i++) right[i] *= g;
        return 20 * Math.Log10(ganho);
    }

    /// <summary>Só o diagnóstico de um WAV (o do resultado).</summary>
    private static IReadOnlyDictionary<string, double> DiagnoseFile(string wav, int rate, CancellationToken token)
    {
        using var source = new MappedWavSource(wav);
        var stereo = source.Channels > 1;
        var left = new float[Block];
        var right = new float[Block];
        using var analyzer = new MusicNative.AudioAnalyzer((uint)rate);
        for (long i = 0; i < source.Frames; i += Block)
        {
            token.ThrowIfCancellationRequested();
            var n = (int)Math.Min(Block, source.Frames - i);
            source.Copy(0, i, n, left);
            source.Copy(1, i, n, right);
            analyzer.Feed(left.AsSpan(0, n), stereo ? right.AsSpan(0, n) : default);
        }
        return analyzer.Result();
    }

    /// <summary>Acerta a duração depois da troca de taxa (o FFmpeg pode deixar uma amostra a mais ou a menos).</summary>
    private static void FitLength(string wav, long frames, int channels, int rate, CancellationToken token)
    {
        var temp = wav + ".ajuste";
        using (var source = new MappedWavSource(wav))
        {
            if (source.Frames == frames) return;
            using var writer = new StreamingWavWriter(temp, channels, rate);
            var buffers = Enumerable.Range(0, channels).Select(_ => new float[Block]).ToArray();
            for (long i = 0; i < frames; i += Block)
            {
                token.ThrowIfCancellationRequested();
                var n = (int)Math.Min(Block, frames - i);
                var have = (int)Math.Clamp(source.Frames - i, 0, n);
                for (var c = 0; c < channels; c++)
                {
                    if (have > 0) source.Copy(c, i, have, buffers[c]);
                    Array.Clear(buffers[c], have, n - have);
                }
                writer.Write(buffers, 0, n);
            }
        }
        File.Move(temp, wav, overwrite: true);
    }

    /// <summary>WAV float → formato do restaurador (WAV 24/32f, FLAC 24, MP3 320).</summary>
    private Task EncodeAsync(string wav, string output, string format, CancellationToken token)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(output)!);
        string[] codec = format switch
        {
            "flac" => ["-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24"],
            "mp3" => ["-c:a", "libmp3lame", "-b:a", "320k"],
            "wav-32f" => ["-c:a", "pcm_f32le"],
            _ => ["-c:a", "pcm_s24le"],
        };
        return FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", wav, .. codec, output], token);
    }

    /// <summary>Extensão do arquivo de cada formato do restaurador.</summary>
    public static string RestorationExtension(string format) => format switch { "flac" => "flac", "mp3" => "mp3", _ => "wav" };
}

/// <summary>Progresso entregue na hora, na mesma thread (sem a fila do Progress&lt;T&gt;).</summary>
internal sealed class DirectProgress<T>(Action<T> report) : IProgress<T>
{
    public void Report(T value) => report(value);
}
