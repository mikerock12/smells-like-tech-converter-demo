using System.Diagnostics;
using System.Text.Json;
using SmellsLikeTech.Converter.Core.Dubbing;
using SmellsLikeTech.Converter.Core.Jobs;

namespace SmellsLikeTech.Converter.Engine.Dubbing;

/// <summary>
/// Porcentagem e tempo restante da dublagem. Cada etapa pesa os segundos que deve levar, e o ritmo
/// medido nesta máquina fica guardado para a próxima estimativa.
/// </summary>
public sealed class DubbingClock
{
    private readonly string paceFile;
    private readonly IProgress<JobProgress>? progress;
    private readonly bool remote;
    private readonly Dictionary<string, double> pace;
    private readonly List<(string Stage, double Seconds)> plan = [];
    private readonly Stopwatch clock = new();
    private string current = "";
    private double currentFrom, top;

    public DubbingClock(string folder, bool remote, IProgress<JobProgress>? progress = null)
    {
        paceFile = Path.Combine(folder, "ritmos.json");
        this.remote = remote;
        this.progress = progress;
        try { pace = File.Exists(paceFile) ? JsonSerializer.Deserialize<Dictionary<string, double>>(File.ReadAllText(paceFile)) ?? [] : []; }
        catch (Exception e) when (e is JsonException or IOException) { pace = []; }
    }

    private string Key(string stage) => remote ? $"remoto:{stage}" : stage;

    public double Pace(string stage) => pace.TryGetValue(Key(stage), out var measured) && measured is > 0 and < 1000 ? measured : DubbingCatalog.Default.PaceOf(stage, remote);

    /// <summary>Quanto a dublagem deve levar: falas em uns 60% do tempo, uma a cada 4 segundos.</summary>
    public TimeSpan Estimate(double seconds, string model, bool transcribe = true) => model == DubbingEngine.Singing
        ? TimeSpan.FromSeconds(180 + seconds * (Pace("separacao") + Pace("escuta") + Pace(model)))
        : TimeSpan.FromSeconds(
        15 + seconds * (Pace("separacao") + (transcribe ? Pace("escuta") : 0) + Pace("mistura") + 0.6 * Pace(model)) + seconds * 0.6 / 4 * Pace("traducao"));

    public void Plan(string stage, double seconds)
    {
        var entry = (stage, Math.Max(0.5, seconds));
        var index = plan.FindIndex(p => p.Stage == stage);
        if (index < 0) plan.Add(entry);
        else plan[index] = entry;
    }

    public void Begin(string stage, double from = 0)
    {
        current = stage;
        currentFrom = from;
        clock.Restart();
    }

    public void Report(double fraction, string message, JobStage stage = JobStage.Dubbing)
    {
        if (progress is null) return;
        fraction = Math.Clamp(fraction, 0, 1);
        var index = Math.Max(0, plan.FindIndex(p => p.Stage == current));
        double total = plan.Sum(p => p.Seconds), before = plan.Take(index).Sum(p => p.Seconds), now = plan.Count > 0 ? plan[index].Seconds : 1;
        var left = now * (1 - fraction);
        // Com um pedaço feito, vale a velocidade observada; antes disso, a prevista.
        var done = fraction - currentFrom;
        if (done > 0.03 && clock.Elapsed.TotalSeconds > 3) left = clock.Elapsed.TotalSeconds / done * (1 - fraction);
        var rest = left + plan.Skip(index + 1).Sum(p => p.Seconds);
        // O plano muda quando as falas aparecem; a barra, não: ela só avança.
        top = Math.Max(top, Math.Min(0.995, (before + now * fraction) / Math.Max(0.001, total)));
        progress.Report(new JobProgress
        {
            Percent = top, Stage = stage, Message = message, Eta = TimeSpan.FromSeconds(Math.Max(1, rest)),
        });
    }

    /// <summary>Liga o andamento de outro motor a esta etapa; avisos que chegam depois que ela acabou são ignorados.</summary>
    public IProgress<T> Follow<T>(Func<T, (double Fraction, string Message)> read)
    {
        var stage = current;
        return new Link<T>(value =>
        {
            if (stage != current) return;
            var (fraction, message) = read(value);
            Report(fraction, message);
        });
    }

    private sealed class Link<T>(Action<T> send) : IProgress<T> { public void Report(T value) => send(value); }

    /// <summary>Guarda o ritmo desta etapa: metade do valor novo, metade do que já se sabia.</summary>
    public void Learn(string stage, double units)
    {
        if (units < 1 || currentFrom > 0) return;
        var measured = clock.Elapsed.TotalSeconds / units;
        pace[Key(stage)] = pace.TryGetValue(Key(stage), out var old) ? (old + measured) / 2 : measured;
        try { Directory.CreateDirectory(Path.GetDirectoryName(paceFile)!); File.WriteAllText(paceFile, JsonSerializer.Serialize(pace)); }
        catch (IOException) { }
    }
}
