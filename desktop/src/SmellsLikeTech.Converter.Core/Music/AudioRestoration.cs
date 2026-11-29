using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace SmellsLikeTech.Converter.Core.Music;

/// <summary>
/// Restaurar áudio com IA (experimental), versão 4: o diagnóstico e a medição do núcleo
/// nativo viram a cadeia por perfil (reparo em fluxo → cadeia pre → Apollo → cadeia post).
/// Espelho de packages/converter-core/restaurador.mjs, conferido pelos casos de
/// restaurador-casos.json. Conservador: cada etapa só liga se o diagnóstico pedir; o que a
/// gravação perdeu não volta com filtro; o Apollo, fora do perfil MP3, só roda quando os
/// agudos param "em parede" (compressão), nunca em microfone ou fita.
/// </summary>
public static class AudioRestoration
{
    public const int Version = 4;
    public const double DefaultLoudness = -14;
    public const double CeilingDbtp = -1;

    /// <summary>As oitavas do diagnóstico e a referência antiga (dB ÷ 1 kHz), para quando não há a medição.</summary>
    public static readonly double[] Octaves = [31.5, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
    private static readonly string[] Suffixes = ["31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"];
    public static readonly double[] ToneReference = [3, 5, 4.5, 2.5, 1, 0, -2, -4.5, -7.5, -13];
    /// <summary>A curva-alvo por terço (restaurador-curva.json; a mesma do núcleo e do JS).</summary>
    public static readonly double[] TargetCurve = [13.3, 14.5, 8.5, 11.6, 9.5, 9.8, 10.8, 7.2, 8.4, 6.7, 5.2, 2.0, -1.7, -1.8, -4.6, -6.1, -6.8, -11.5, -15.6, -17.4, -20.1, -24.2, -28.2, -37.1, -43.5];

    public static readonly IReadOnlyList<(string Id, string Label, string Summary)> Profiles =
    [
        ("auto", "Automático", "Analisa e trata só o que encontrar, com cuidado."),
        ("lossy", "MP3 / música comprimida", "Com a IA ligada, o Apollo refaz o que a compressão destruiu; depois, timbre e volume."),
        ("live", "Show ao vivo / gravação de fã", "Ruído, zumbido, recorte e timbre. Não recria os agudos que o microfone não gravou."),
        ("archive", "Fita, vinil ou gravação antiga", "Zumbido, estalos, chiado e timbre."),
        ("manual", "Avançado (eu escolho)", "Você liga e dosa cada etapa."),
    ];

    /// <summary>As etapas que o Avançado dosa (uma barra cada).</summary>
    public static readonly IReadOnlyList<(string Id, string Label)> Steps =
    [
        ("compressao", "Reparo de compressão por IA (Apollo)"), ("dc", "Deslocamento DC"), ("zumbido", "Zumbido da rede (50/60 Hz)"), ("estalos", "Estalos e cliques"),
        ("recorte", "Recorte (distorção por volume alto)"), ("ruido", "Chiado e ruído de fundo"),
        ("grave", "Ronco e vento (corte de grave)"), ("brilho", "Brilho (agudos)"),
        ("transientes", "Ataque e dinâmica (gravação esmagada)"), ("timbre", "Equilíbrio tonal (graves, médios e agudos)"),
    ];
    private static readonly IReadOnlyList<(string Id, string Label)> ResultSteps =
        [("exciter", "Harmônicos nos agudos (exciter)"), ("volume", "Volume final (BS.1770) e teto de pico")];

    public static readonly IReadOnlyList<string> Formats = ["wav-24", "flac", "wav-32f", "mp3"];

    public sealed record Options(string Profile, int Intensity, int PreserveAmbience, string Format, IReadOnlyDictionary<string, int> Steps, bool Report, bool Ai = false, bool KeepVolume = false);

    /// <summary>O reparo de compressão por IA (Apollo) e quanto dele entra na mistura.</summary>
    public sealed record AiStep(string Model, double Mix, double CutoffHz);

    public sealed record Problem(double Severity, double Confidence, double? Hz = null, bool Wall = false);

    public sealed record Evaluation(IReadOnlyDictionary<string, Problem> Problems, IReadOnlyList<string> Recommendations, IReadOnlyList<string> Warnings, bool NoDefects);

    /// <summary>As duas metades da cadeia (PARAMETROS_DA_CADEIA_PRE e _POS).</summary>
    public sealed record Chain(IReadOnlyDictionary<string, double> Pre, IReadOnlyDictionary<string, double> Post);

    /// <summary>
    /// O plano. <see cref="Parameters"/>: o reparo em fluxo (só estalos, brilho e transientes no v4),
    /// que roda primeiro quando <see cref="Repair"/>. <see cref="Chain"/>: a cadeia offline.
    /// </summary>
    public sealed record Plan(string Profile, IReadOnlyList<(string Id, double Amount)> Steps, IReadOnlyDictionary<string, double> Parameters,
        IReadOnlyList<string> Warnings, bool NoChange, Evaluation Evaluation, AiStep? Ai = null)
    {
        public string AppliedProfile { get; init; } = Profile;
        public bool Repair { get; init; }
        public Chain Chain { get; init; } = new(new Dictionary<string, double>(), new Dictionary<string, double>());
    }

    private static double Clamp(double v, double a, double b) => Math.Min(b, Math.Max(a, v));
    // Como o Math.round do JavaScript (metade para cima), para os três núcleos baterem.
    private static double Round4(double v) => Math.Floor(v * 1e4 + 0.5) / 1e4;
    private static int RoundJs(double v) => (int)Math.Floor(v + 0.5);

    private static double Number(JsonNode? node, double fallback)
    {
        if (node is null) return fallback;
        try
        {
            if (node is JsonValue value)
            {
                if (value.TryGetValue<double>(out var d) && double.IsFinite(d)) return d;
                if (value.TryGetValue<string>(out var s) && double.TryParse(s, NumberStyles.Float, CultureInfo.InvariantCulture, out var p) && double.IsFinite(p)) return p;
            }
        }
        catch (InvalidOperationException) { }
        return fallback;
    }

    /// <summary>As opções como viajam na conversão (texto JSON), normalizadas.</summary>
    public static Options ReadOptions(string? json)
    {
        JsonObject o;
        try { o = string.IsNullOrWhiteSpace(json) ? [] : JsonNode.Parse(json) as JsonObject ?? []; }
        catch (JsonException) { throw new ConversionException("invalid_options", "As opções da restauração estão corrompidas. Escolha de novo."); }
        var profile = o["perfil"] is JsonValue pv && pv.TryGetValue<string>(out var p) && Profiles.Any(x => x.Id == p) ? p : "auto";
        var etapas = o["etapas"] as JsonObject;
        var steps = Steps.ToDictionary(s => s.Id, s => (int)Clamp(RoundJs(Number(etapas?[s.Id], 0)), s.Id == "brilho" ? -100 : 0, 100));
        var format = o["formato"] is JsonValue fv && fv.TryGetValue<string>(out var f) && Formats.Contains(f) ? f : "wav-24";
        var report = o["relatorio"] is JsonValue rv && rv.TryGetValue<bool>(out var r) && r;
        var ai = o["ia"] is JsonValue iv && iv.TryGetValue<bool>(out var ia) && ia;
        // v4: padrão −14 LUFS; só "true" mantém o loudness da entrada (como o JS).
        var keep = o["manterVolume"] is JsonValue kv && kv.TryGetValue<bool>(out var k) && k;
        return new Options(profile, (int)Clamp(RoundJs(Number(o["intensidade"], 35)), 0, 100), (int)Clamp(RoundJs(Number(o["preservarAmbiencia"], 80)), 0, 100), format, steps, report, ai, keep);
    }

    private static double Get(IReadOnlyDictionary<string, double> d, string k) => d.TryGetValue(k, out var v) ? v : 0;
    private static bool Has(IReadOnlyDictionary<string, double> d, string k) => d.TryGetValue(k, out var v) && double.IsFinite(v);

    /// <summary>
    /// A medição da cadeia, ou a aproximação pelo diagnóstico (sem a ABI 1.5): "parede × rampa",
    /// plateia e terços ficam desconhecidos (NaN / −200), como o medidaOuReserva do JS.
    /// </summary>
    public static (IReadOnlyDictionary<string, double> Values, bool Real) MeasureOrFallback(IReadOnlyDictionary<string, double> d, IReadOnlyDictionary<string, double>? m)
    {
        if (m is not null && Has(m, "lufs")) return (m, true);
        var r = new Dictionary<string, double>
        {
            ["lufs"] = Has(d, "rmsDb") ? Get(d, "rmsDb") - 0.7 : -200,
            ["picoVerdadeiroDb"] = Get(d, "picoDb"),
            ["overs"] = Get(d, "picoDb") > 0 ? 1 : 0,
            ["bandaHz"] = Get(d, "bandaHz"),
            ["quedaNaBordaDb"] = double.NaN,
            ["zumbidoHz"] = Get(d, "zumbidoHz"),
            ["zumbidoDb"] = double.NaN,
            ["plateia"] = 0,
        };
        foreach (var f in MusicNative.Thirds) r[$"terco{f:0}"] = -200;
        return (r, false);
    }

    private static double BandOf(IReadOnlyDictionary<string, double> d, IReadOnlyDictionary<string, double> m) => Get(m, "bandaHz") > 0 ? Get(m, "bandaHz") : Get(d, "bandaHz");

    private static bool CodecWall(IReadOnlyDictionary<string, double> d, IReadOnlyDictionary<string, double> m)
    {
        var nyquist = Get(d, "taxa") / 2;
        var banda = BandOf(d, m);
        if (!(banda > 0) || banda >= 0.95 * nyquist || banda >= 19500) return false;
        if (!Has(m, "quedaNaBordaDb")) return banda < 0.85 * nyquist && banda < 17000;
        return Get(m, "quedaNaBordaDb") >= 25;
    }

    private static double? ThirdDeviation(IReadOnlyDictionary<string, double> m)
    {
        double sum = 0;
        var n = 0;
        for (var i = 1; i <= 21; i++)
        {
            var f = MusicNative.Thirds[i];
            var k = $"terco{f:0}";
            if (!Has(m, k) || m[k] < -60 || (Get(m, "bandaHz") > 0 && f > 0.9 * Get(m, "bandaHz"))) continue;
            var x = m[k] - TargetCurve[i];
            sum += x * x;
            n++;
        }
        return n >= 10 ? Math.Sqrt(sum / n) : null;
    }

    private static bool OctaveValid(IReadOnlyDictionary<string, double> d, int i)
    {
        var k = $"oitava{Suffixes[i]}";
        return Has(d, k) && d[k] > -59 && (!(Get(d, "bandaHz") > 0) || Octaves[i] <= 0.9 * Get(d, "bandaHz"));
    }

    private static double? OctaveDeviation(IReadOnlyDictionary<string, double> d)
    {
        double sum = 0;
        var n = 0;
        for (var i = 1; i <= 8; i++)
        {
            if (!OctaveValid(d, i)) continue;
            var x = d[$"oitava{Suffixes[i]}"] - ToneReference[i];
            sum += x * x;
            n++;
        }
        return n >= 5 ? Math.Sqrt(sum / n) : null;
    }

    /// <summary>A estabilidade dos agudos nas bandas que o arquivo tem; com banda curta, a de 4–8 kHz (item 5).</summary>
    private static double? HighStability(IReadOnlyDictionary<string, double> d, double banda)
    {
        bool Inside(string k, double top) => Has(d, k) && d[k] > -59 && (!(banda > 0) || top <= banda * 1.05);
        var high = new[] { ("estabilidade8k", 12000.0), ("estabilidade12k", 16000.0) }.Where(b => Inside(b.Item1, b.Item2)).ToList();
        if (high.Count > 0) return high.Max(b => d[b.Item1]);
        return Inside("estabilidade4k", 8000) ? d["estabilidade4k"] : null;
    }

    public static Evaluation Evaluate(IReadOnlyDictionary<string, double> d, IReadOnlyDictionary<string, double>? measure = null)
    {
        var (m, real) = MeasureOrFallback(d, measure);
        var nyquist = Get(d, "taxa") / 2;
        var banda = BandOf(d, m);
        var recorte = Get(d, "recorte") > 1e-4 ? Clamp(Math.Log10(Get(d, "recorte") / 1e-4) / 2, 0, 1) : 0;
        var zumbido = Has(m, "zumbidoDb") ? Clamp((Get(m, "zumbidoDb") - 5) / 10, 0, 1) : Clamp((Get(d, "zumbidoDb") - 6) / 14, 0, 1);
        var zumbidoHz = real && (Get(m, "zumbidoHz") == 50 || Get(m, "zumbidoHz") == 60) ? Get(m, "zumbidoHz") : Get(d, "zumbidoHz");
        var plano = Clamp((Get(d, "planuraDoRuido") - 0.15) / 0.45, 0, 1);
        var ruido = Clamp((Get(d, "pisoDeRuidoDb") + 70) / 30, 0, 1) * plano;
        var estalos = Clamp((Get(d, "estalosPorMinuto") - 3) / 40, 0, 1);
        var dc = Clamp((Math.Abs(Get(d, "dc")) - 0.003) / 0.027, 0, 1);
        var bandaCurta = banda > 0 && banda < 0.85 * nyquist && banda < 17000 ? Clamp((17000 - banda) / 7000, 0, 1) : 0;
        var wall = CodecWall(d, m);
        var limitado = Has(d, "limiteDb") && Get(d, "limiteDb") > -60
            ? Clamp((16 - Get(d, "cristaDb")) / 7, 0, 1) * Clamp((14 - (Get(d, "limiteDb") - Get(d, "rmsDb"))) / 6, 0, 1) * Clamp((15 - Get(d, "dinamicaDb")) / 6, 0, 1) : 0;
        var stability = HighStability(d, banda);
        var chiado = stability is null ? 0 : Clamp((stability.Value + 12) / 8, 0, 1);
        var deviation = real ? ThirdDeviation(m) : OctaveDeviation(d);
        // Acima de 12 dB de desvio não é uma mixagem (voz sozinha, um tom, instrumento solo): não se equaliza.
        var timbre = deviation is null || deviation.Value > 12 ? 0 : Clamp((deviation.Value - 4) / 3.5, 0, 1);
        var plateia = real ? Clamp((Get(m, "plateia") - 0.25) / 0.3, 0, 1) : 0;
        var problems = new Dictionary<string, Problem>
        {
            ["recorte"] = new(Round4(recorte), Get(d, "picoDb") > -1 ? 0.8 : 0.6),
            ["zumbido"] = new(Round4(zumbido), real ? 0.85 : 0.7, zumbidoHz),
            ["ruido"] = new(Round4(ruido), Round4(0.4 + 0.4 * plano)),
            ["estalos"] = new(Round4(estalos), 0.6),
            ["dc"] = new(Round4(dc), 0.9),
            ["banda"] = new(Round4(bandaCurta), real ? 0.8 : 0.5, Math.Floor(banda + 0.5), wall),
            ["limitado"] = new(Round4(limitado), 0.5),
            ["chiado"] = new(Round4(chiado), 0.6),
            ["timbre"] = new(Round4(timbre), 0.5, deviation is null ? 0 : Round4(deviation.Value)),
            ["plateia"] = new(Round4(plateia), real ? 0.6 : 0),
        };
        var recommendations = new[] { "recorte", "zumbido", "ruido", "chiado", "estalos", "dc", "timbre" }.Where(id => problems[id].Severity >= 0.15).ToList();
        var warnings = new List<string> { "o_diagnostico_nao_garante_a_origem" };
        if (bandaCurta >= 0.15) warnings.Add(wall ? "banda_cortada_por_compressao" : "banda_limitada");
        if (Get(d, "silencio") > 0.9) warnings.Add("quase_silencio");
        if (Get(m, "overs") > 0) warnings.Add("picos_acima_de_0_dbfs");
        return new Evaluation(problems, recommendations, warnings, recommendations.Count == 0);
    }

    private static string AutoProfile(Evaluation a)
    {
        double G(string id) => a.Problems[id].Severity;
        if (a.Problems["banda"].Wall && G("banda") >= 0.15) return "lossy";
        if (G("plateia") >= 0.15) return "live";
        if (new[] { "zumbido", "chiado", "ruido", "estalos", "recorte" }.Any(id => G(id) >= 0.15)) return "archive";
        return "leve";
    }

    public static Plan Build(IReadOnlyDictionary<string, double> d, Options options, IReadOnlyDictionary<string, double>? measure = null)
    {
        var (m, _) = MeasureOrFallback(d, measure);
        var evaluation = Evaluate(d, measure);
        var p = MusicNative.RepairParameters.ToDictionary(n => n, _ => 0.0);
        var pre = MusicNative.ChainPreParameters.ToDictionary(n => n, _ => 0.0);
        var pos = MusicNative.ChainPostParameters.ToDictionary(n => n, _ => 0.0);
        var warnings = new List<string>(evaluation.Warnings);
        var s = options.Intensity / 100.0;
        double G(string id) => evaluation.Problems[id].Severity;
        var banda = BandOf(d, m);
        var wall = evaluation.Problems["banda"].Wall;
        var hum = evaluation.Problems["zumbido"].Hz == 60 ? 60 : 50;
        var level = Math.Min(1, Math.Pow(10, Get(d, "picoDb") / 20)) * 0.995;
        var applied = options.Profile;
        var useApollo = false;
        var mix = 1.0;

        if (options.Profile == "manual")
        {
            var e = options.Steps;
            if (e["dc"] > 0) pre["hpfHz"] = 20;
            if (e["grave"] > 0) pre["hpfHz"] = Round4(20 + 0.4 * e["grave"]);
            if (e["zumbido"] > 0) { pre["dehum"] = 1; pre["humHz"] = hum; }
            if (e["recorte"] > 0) pre["declip"] = 1;
            pre["ruido"] = e["ruido"] / 100.0;
            // Item 3: o interpolador de estalos não roda sem detecção.
            if (e["estalos"] > 0)
            {
                if (Get(d, "estalosPorMinuto") >= 3) p["estalos"] = e["estalos"] / 100.0;
                else warnings.Add("estalos_nao_detectados");
            }
            p["arDb"] = 6.0 * e["brilho"] / 100;
            // Item 8: transientes só aqui, e começam em 0.
            p["transientes"] = e["transientes"] / 100.0;
            if (p["transientes"] > 0)
            {
                p["entradaDb"] = Round4(-(Math.Max(0, Get(d, "picoDb") + 1.5) + 9 * p["transientes"]));
                p["recorte"] = p["transientes"];
                p["nivelDoRecorte"] = Has(d, "limiteDb") && Get(d, "limiteDb") > -40 ? Math.Pow(10, (Get(d, "limiteDb") + p["entradaDb"] - 2) / 20) : level * Math.Pow(10, p["entradaDb"] / 20);
            }
            pos["eq"] = e["timbre"] / 100.0;
            if (e["compressao"] > 0) { useApollo = true; mix = e["compressao"] / 100.0; }
            else if (options.Ai) useApollo = true;
            if (useApollo && !wall) warnings.Add(G("banda") >= 0.15 ? "apollo_em_gravacao_de_microfone" : "apollo_com_banda_cheia");
        }
        else if (s > 0)
        {
            var f = Clamp(0.4 + 1.2 * s, 0, 1);
            if (options.Profile == "auto") applied = AutoProfile(evaluation);
            var profile = applied;
            var measured = Math.Max(G("ruido"), G("chiado"));
            if (profile == "lossy")
            {
                if (G("dc") > 0) pre["hpfHz"] = 20;
                if (G("zumbido") >= 0.15) { pre["dehum"] = 1; pre["humHz"] = hum; }
                pos["eq"] = Round4(Clamp(0.7 + 0.3 * s, 0, 1));
                if (options.Ai) useApollo = true;
                else warnings.Add("reparo_de_compressao_por_ia_desligado");
            }
            else if (profile is "live" or "archive")
            {
                pre["hpfHz"] = 30;
                if (G("zumbido") >= 0.15) { pre["dehum"] = 1; pre["humHz"] = hum; }
                if (G("recorte") >= 0.15) pre["declip"] = 1;
                if (measured >= 0.15) pre["ruido"] = Round4((profile == "live" ? 0.3 : 0.5) * f);
                if (profile == "archive" && G("estalos") >= 0.15 && G("limitado") < 0.15) p["estalos"] = Round4(Clamp(G("estalos") * f, 0, 1));
                pos["eq"] = Round4(profile == "live" ? f : 0.7 * f);
                // Item 11: o Apollo não roda em microfone ou fita achando que é codec.
                if (options.Ai && wall) useApollo = true;
                else if (options.Ai) warnings.Add("apollo_so_em_compressao");
                if (!useApollo && banda >= 7000 && banda < 13000) pos["exciter"] = 1;
                if (profile == "live") warnings.Add("show_nao_recria_agudos");
            }
            else
            {
                if (G("dc") > 0) pre["hpfHz"] = 20;
                if (G("timbre") >= 0.25) pos["eq"] = Round4(0.4 * f);
                if (options.Ai && wall) useApollo = true;
            }
            if (pos["eq"] > 0 && G("timbre") < 0.15 && profile != "lossy") pos["eq"] = Round4(pos["eq"] * 0.5);
            var desvio = evaluation.Problems["timbre"].Hz ?? 0;
            if (!(desvio > 0) || desvio > 12) pos["eq"] = 0;
            mix = Math.Min(1, 0.4 + s);
            if (profile is "lossy" or "leve") mix = 1;
        }
        else if (options.Ai && (options.Profile == "lossy" || wall))
        {
            // Intensidade zero com a IA ligada: o Apollo roda sozinho (ligado é usado), e só ele.
            useApollo = true;
            if (options.Profile == "auto") applied = "lossy";
        }

        var cut = Math.Clamp(Math.Floor(((banda > 0 ? banda : 16000) - 3000) / 100 + 0.5) * 100, 4000, 16000);
        var ai = useApollo ? new AiStep("apollo", Round4(mix), cut) : null;
        foreach (var k in p.Keys.ToList()) p[k] = Round4(p[k]);
        foreach (var k in pre.Keys.ToList()) pre[k] = Round4(pre[k]);
        foreach (var k in pos.Keys.ToList()) pos[k] = Round4(pos[k]);
        var repair = p["estalos"] > 0 || p["arDb"] != 0 || p["transientes"] > 0;
        var active = new List<(string, double)>();
        if (ai is not null) active.Add(("compressao", ai.Mix));
        if (pre["hpfHz"] > 0) active.Add(pre["hpfHz"] > 25 ? ("grave", pre["hpfHz"]) : ("dc", 1));
        if (pre["dehum"] > 0) active.Add(("zumbido", 1));
        if (p["estalos"] > 0) active.Add(("estalos", p["estalos"]));
        if (pre["declip"] > 0 || p["recorte"] > 0) active.Add(("recorte", 1));
        if (pre["ruido"] > 0) active.Add(("ruido", pre["ruido"]));
        if (p["arDb"] != 0) active.Add(("brilho", p["arDb"]));
        if (p["transientes"] > 0) active.Add(("transientes", p["transientes"]));
        if (pos["eq"] > 0) active.Add(("timbre", pos["eq"]));
        if (pos["exciter"] > 0) active.Add(("exciter", 1));
        // Item 7: amostras acima de 0 dBFS sem mais nada a fazer: só o teto, no loudness da entrada.
        var lufs = Get(m, "lufs");
        var onlyCeiling = active.Count == 0 && Get(m, "overs") > 0 && (options.Profile == "manual" || s > 0) && double.IsFinite(lufs) && lufs > -70;
        var noChange = active.Count == 0 && !onlyCeiling;
        if (onlyCeiling)
        {
            pos["alvoLufs"] = Round4(lufs);
            pos["tetoDbtp"] = CeilingDbtp;
            active.Add(("volume", pos["alvoLufs"]));
        }
        else if (!noChange)
        {
            // Item 12: sempre com alvo de loudness (o Avançado não sai 20 LU mais baixo) e teto.
            pos["alvoLufs"] = options.KeepVolume && double.IsFinite(lufs) && lufs > -70 ? Round4(lufs) : DefaultLoudness;
            pos["tetoDbtp"] = CeilingDbtp;
            active.Add(("volume", pos["alvoLufs"]));
        }
        else
        {
            warnings.Add(options.Profile == "manual" || s == 0 ? "nada_ligado" : "sem_defeitos_suficientes");
        }
        return new Plan(options.Profile, active, p, warnings, noChange, evaluation, ai) { AppliedProfile = applied, Repair = repair, Chain = new Chain(pre, pos) };
    }

    private static readonly IReadOnlyDictionary<string, string> WarningTexts = new Dictionary<string, string>
    {
        ["o_diagnostico_nao_garante_a_origem"] = "O diagnóstico mede o arquivo; não garante como ele foi gravado ou comprimido.",
        ["banda_limitada"] = "Os agudos param cedo e descem aos poucos (microfone ou fita): o que não foi gravado não volta com filtros nem com o Apollo.",
        ["banda_cortada_por_compressao"] = "Os agudos param de repente, como na compressão (MP3/AAC): o Apollo, se ligado, refaz parte deles.",
        ["quase_silencio"] = "O áudio é quase todo silêncio.",
        ["picos_acima_de_0_dbfs"] = "O arquivo tem amostras acima de 0 dBFS: o teto final de pico verdadeiro as traz para baixo.",
        ["reparo_de_compressao_por_ia_desligado"] = "O reparo de compressão por IA (Apollo) está desligado: este perfil faz só a limpeza, o timbre e o volume. Ligue a IA para refazer o que a compressão destruiu.",
        ["apollo_so_em_compressao"] = "O Apollo não foi usado: os agudos desta gravação descem aos poucos (microfone ou fita), e ele só refaz o que a compressão cortou.",
        ["apollo_com_banda_cheia"] = "Os agudos desta gravação já vão até o fim: o Apollo vai rodar como você pediu, mas tem pouco a refazer.",
        ["apollo_em_gravacao_de_microfone"] = "Os agudos descem aos poucos (microfone ou fita): o Apollo vai rodar como você pediu, mas ele foi feito para compressão e pode não ajudar.",
        ["show_nao_recria_agudos"] = "Melhora ruído, zumbido, recorte e timbre; não recria os agudos que o microfone não gravou.",
        ["estalos_nao_detectados"] = "Nenhum estalo foi detectado: a remoção de estalos ficou desligada para não criar estalos novos.",
        ["saida_quase_silenciosa"] = "O resultado ficou quase em silêncio: a restauração foi descartada e o original não mudou.",
        ["volume_nao_alcancado"] = "O volume pedido não coube sem passar do teto de pico: o resultado ficou um pouco mais baixo.",
        ["sem_defeitos_suficientes"] = "O diagnóstico não encontrou defeitos suficientes para recomendar uma restauração: o áudio sai como entrou.",
        ["nada_ligado"] = "Nenhuma etapa ligada: o áudio sai como entrou.",
    };

    public static string WarningText(string id) => WarningTexts.TryGetValue(id, out var t) ? t : id;

    private static string F1(double v) => double.IsFinite(v) ? v.ToString("0.0", CultureInfo.GetCultureInfo("pt-BR")) : "?";
    private static string KHz(double hz) => $"{Math.Round(hz / 1000, 1).ToString(CultureInfo.GetCultureInfo("pt-BR"))} kHz";

    public static string Summary(IReadOnlyDictionary<string, double> d, IReadOnlyDictionary<string, double>? measure = null)
    {
        var a = Evaluate(d, measure);
        var (m, real) = MeasureOrFallback(d, measure);
        string Strength(double g) => g >= 0.66 ? "forte" : g >= 0.33 ? "médio" : "leve";
        var names = new Dictionary<string, string>
        {
            ["recorte"] = "Recorte", ["zumbido"] = $"Zumbido de {a.Problems["zumbido"].Hz:0} Hz", ["ruido"] = "Ruído de fundo", ["chiado"] = "Chiado nos agudos", ["estalos"] = "Estalos",
            ["dc"] = "Deslocamento DC", ["timbre"] = "Timbre desequilibrado",
        };
        var found = a.Recommendations.Select(id => $"{names[id]} ({Strength(a.Problems[id].Severity)})").ToList();
        if (a.Problems["plateia"].Severity >= 0.15) found.Add("Plateia (show ao vivo)");
        var b = a.Problems["banda"];
        var band = b.Hz > 0 ? $" · agudos até ~{KHz(b.Hz.Value)}{(b.Severity >= 0.15 ? (b.Wall ? " (corte de compressão)" : " (microfone ou fita)") : "")}" : "";
        var volume = real ? $" · {F1(Get(m, "lufs"))} LUFS · pico {F1(Get(m, "picoVerdadeiroDb"))} dBTP" : $" · pico {F1(Get(d, "picoDb"))} dBFS";
        return $"{(found.Count > 0 ? string.Join(" · ", found) : "Sem defeitos fortes")}{band}{volume} · piso de ruído {Get(d, "pisoDeRuidoDb"):0} dB";
    }

    /// <summary>As medidas do resultado ao lado das da entrada (item 9; como resumoAntesEDepois do JS).</summary>
    public static string BeforeAfter(IReadOnlyDictionary<string, double> before, IReadOnlyDictionary<string, double> after,
        IReadOnlyDictionary<string, double>? measureBefore = null, IReadOnlyDictionary<string, double>? measureAfter = null)
    {
        var parts = new List<string>();
        if (measureBefore is not null && measureAfter is not null && Has(measureBefore, "lufs") && Has(measureAfter, "lufs"))
        {
            parts.Add($"volume {F1(measureBefore["lufs"])} → {F1(measureAfter["lufs"])} LUFS");
            parts.Add($"pico {F1(Get(measureBefore, "picoVerdadeiroDb"))} → {F1(Get(measureAfter, "picoVerdadeiroDb"))} dBTP");
            if (Get(measureBefore, "bandaHz") > 0 && Get(measureAfter, "bandaHz") > 0) parts.Add($"agudos até {KHz(measureBefore["bandaHz"])} → {KHz(measureAfter["bandaHz"])}");
            if (Has(measureBefore, "zumbidoDb") && measureBefore["zumbidoDb"] > 5) parts.Add($"zumbido {F1(measureBefore["zumbidoDb"])} → {F1(Get(measureAfter, "zumbidoDb"))} dB");
        }
        else
        {
            parts.Add($"pico {F1(Get(before, "picoDb"))} → {F1(Get(after, "picoDb"))} dBFS");
        }
        parts.Add($"piso de ruído {F1(Get(before, "pisoDeRuidoDb"))} → {F1(Get(after, "pisoDeRuidoDb"))} dB");
        parts.Add($"crista {F1(Get(before, "cristaDb"))} → {F1(Get(after, "cristaDb"))} dB");
        return string.Join(" · ", parts);
    }

    /// <summary>O que foi feito, pelos relatórios da cadeia e do reparo (item 10).</summary>
    public static string WhatWasDone(Plan plan, IReadOnlyDictionary<string, double>? pre, IReadOnlyDictionary<string, double>? post, double clicks = 0)
    {
        var done = new List<string>();
        if (plan.Ai is { } ai) done.Add($"Apollo (mistura {Math.Round(ai.Mix * 100):0}%, acima de {KHz(ai.CutoffHz)})");
        if (Get(plan.Chain.Pre, "hpfHz") > 25) done.Add($"corte de grave em {Get(plan.Chain.Pre, "hpfHz"):0} Hz");
        if (clicks > 0) done.Add($"{clicks:0} estalos removidos");
        if (pre is not null && Get(pre, "filtrosDeZumbido") > 0)
            done.Add($"zumbido de {Get(pre, "zumbidoHz"):0} Hz {F1(Get(pre, "zumbidoAntesDb"))} → {F1(Get(pre, "zumbidoDepoisDb"))} dB ({Get(pre, "filtrosDeZumbido"):0} filtros)");
        else if (Get(plan.Chain.Pre, "dehum") > 0) done.Add("zumbido fraco demais para filtrar");
        if (pre is not null && Get(pre, "recortes") > 0) done.Add($"{Get(pre, "recortes"):0} recortes refeitos");
        if (Get(plan.Chain.Pre, "ruido") > 0 && pre is not null) done.Add($"ruído {F1(Get(pre, "ruidoDb"))} dB em média");
        if (post is not null && Get(post, "eqMaximoDb") >= 0.1) done.Add($"equilíbrio tonal até {F1(Get(post, "eqMaximoDb"))} dB");
        if (post is not null && Get(post, "exciter") > 0) done.Add("harmônicos nos agudos");
        if (post is not null)
        {
            var g = Get(post, "ganhoDb");
            done.Add($"volume {F1(Get(post, "lufsAntes"))} → {F1(Get(post, "lufsDepois"))} LUFS ({(g >= 0 ? "+" : "")}{F1(g)} dB)");
            if (Get(post, "limitadorDb") < -0.1) done.Add($"limitador {F1(Get(post, "limitadorDb"))} dB");
            done.Add($"pico {F1(Get(post, "picoVerdadeiroDb"))} dBTP");
        }
        return string.Join(" · ", done);
    }

    /// <summary>Quanto faltou para o loudness pedido (item 2), em LU; 0 quando chegou.</summary>
    public static double MissingLoudness(Plan plan, IReadOnlyDictionary<string, double>? post)
    {
        if (post is null || !(Get(plan.Chain.Post, "alvoLufs") < 0)) return 0;
        var falta = Get(plan.Chain.Post, "alvoLufs") - Get(post, "lufsDepois");
        return falta > 0.5 ? Round4(falta) : 0;
    }

    /// <summary>Item 12: o resultado quase em silêncio frente à entrada (RMS 20 dB abaixo).</summary>
    public static bool NearlySilent(double inputRmsDb, double outputRmsDb) =>
        double.IsFinite(inputRmsDb) && inputRmsDb > -80 && (!double.IsFinite(outputRmsDb) || outputRmsDb < inputRmsDb - 20);

    public static string StepLabel(string id) => Steps.Concat(ResultSteps).FirstOrDefault(s => s.Id == id).Label ?? id;

    public static string OutputName(string name, string extension)
    {
        var baseName = Path.GetFileNameWithoutExtension(name);
        return $"{(string.IsNullOrEmpty(baseName) ? "audio" : baseName)}-restaurado.{extension}";
    }
}
