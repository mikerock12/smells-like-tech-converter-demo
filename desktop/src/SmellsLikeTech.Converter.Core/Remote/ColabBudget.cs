using System.Globalization;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.Remote;

/// <summary>Uma leitura de <c>colab usage</c>: saldo e taxa em unidades de computação (CCUs).</summary>
public sealed record ColabUsage(double Balance, double? RatePerHour, int? Assignments, DateTimeOffset At);

/// <summary>Uma linha de <c>colab sessions</c>.</summary>
public sealed record ColabSession(string Name, string Endpoint, string Hardware, string Shape, string Status);

/// <summary>GPU oferecida e a taxa indicativa (CCU/h); a taxa real vem do Google depois de ligar.</summary>
public sealed record ColabGpu(string Id, string Label, double IndicativeRate);

/// <summary>Limites que protegem o saldo do cliente.</summary>
public sealed record ColabLimits
{
    /// <summary>Saldo que o aplicativo nunca gasta.</summary>
    public double Reserve { get; init; } = 20;
    /// <summary>Teto de CCUs de cada vez que a máquina é ligada.</summary>
    public double SessionCap { get; init; } = 12;
    public int MaxMinutes { get; init; } = 120;
    public int IdleMinutes { get; init; } = 10;

    public ColabLimits Clamp() => new()
    {
        Reserve = double.IsFinite(Reserve) ? Math.Clamp(Reserve, 0, 100_000) : 20,
        SessionCap = double.IsFinite(SessionCap) ? Math.Clamp(SessionCap, 0.5, 1000) : 12,
        MaxMinutes = Math.Clamp(MaxMinutes, 5, 720),
        IdleMinutes = Math.Clamp(IdleMinutes, 2, 60),
    };
}

/// <summary>Estado da máquina ligada, na hora de decidir se ela deve parar.</summary>
public sealed record ColabMeter(double? Balance, double Rate, double Spent, TimeSpan Elapsed, TimeSpan Idle, int Failures);

/// <summary>
/// Leitura do Colab CLI oficial e regras de gasto, iguais às do SLT Studio (AIHub): reserva,
/// teto por sessão, tempo máximo, parada por inatividade e parada quando o saldo não pode ser lido.
/// </summary>
public static partial class ColabBudget
{
    public static readonly IReadOnlyList<ColabGpu> Gpus =
    [
        new("T4", "NVIDIA T4 (16 GB)", 1.32), new("L4", "NVIDIA L4 (24 GB)", 2.73), new("G4", "NVIDIA RTX PRO 6000 (96 GB)", 5.20),
        new("A100", "NVIDIA A100 (40 GB)", 13.08), new("H100", "NVIDIA H100 (80 GB)", 26.50),
    ];

    private const string Number = @"([0-9]+(?:[.,][0-9]+)?)";

    [GeneratedRegex(@"balance\s*[:=]\s*" + Number, RegexOptions.IgnoreCase)] private static partial Regex Balance();
    [GeneratedRegex(Number + @"\s+compute\s+units?\s+(?:remaining|available|left)", RegexOptions.IgnoreCase)] private static partial Regex Remaining();
    [GeneratedRegex(@"rate\s*[:=]\s*" + Number + @"\s*(?:ccu|cu|compute\s+units)?\s*/\s*h", RegexOptions.IgnoreCase)] private static partial Regex Rate();
    [GeneratedRegex(@"(?:assignments|sessions|runtimes|vms)\s*[:=]\s*(\d+)", RegexOptions.IgnoreCase)] private static partial Regex Assignments();
    [GeneratedRegex(@"^\[(?<nome>[^\]]+)\]\s+(?<endpoint>\S+)\s*\|\s*Hardware:\s*(?<gpu>[^|]+?)\s*\|\s*Shape:\s*(?<forma>[^|]+?)\s*\|\s*Variant:\s*[^|]+?(?:\s*\|\s*Status:\s*(?<estado>.+))?$")]
    private static partial Regex Session();
    [GeneratedRegex(@"Email:\s*(\S+@\S+)", RegexOptions.IgnoreCase)] private static partial Regex Email();

    /// <summary>Null quando a saída não traz um saldo legível.</summary>
    public static ColabUsage? ReadUsage(string output, DateTimeOffset now)
    {
        var balance = Balance().Match(output);
        if (!balance.Success) balance = Remaining().Match(output);
        if (!balance.Success) return null;
        var rate = Rate().Match(output);
        var active = Assignments().Match(output);
        return new(Value(balance), rate.Success ? Value(rate) : null,
            active.Success && int.TryParse(active.Groups[1].Value, out var n) ? n : null, now);
    }

    private static double Value(Match m) => double.Parse(m.Groups[1].Value.Replace(',', '.'), CultureInfo.InvariantCulture);

    public static IReadOnlyList<ColabSession> ReadSessions(string output) =>
        [.. output.Split('\n').Select(l => Session().Match(l.Trim())).Where(m => m.Success).Select(m =>
            new ColabSession(m.Groups["nome"].Value.Trim(), m.Groups["endpoint"].Value, m.Groups["gpu"].Value, m.Groups["forma"].Value, m.Groups["estado"].Value.Trim()))];

    /// <summary>O e-mail da conta, já mascarado: o endereço inteiro não fica em tela, log nem disco.</summary>
    public static string? ReadMaskedEmail(string output)
    {
        var m = Email().Match(output);
        if (!m.Success) return null;
        var mail = m.Groups[1].Value;
        return $"{mail[0]}***{mail[mail.IndexOf('@')..]}";
    }

    /// <summary>
    /// CCUs gastas entre duas leituras. Saldo que sobe é recarga, não gasto negativo.
    /// </summary>
    public static double SpentBetween(double before, double after) => Math.Max(0, before - after);

    /// <summary>Folga para desligar antes do limite: dois minutos da taxa atual, no mínimo 0,25 CCU.</summary>
    public static double StopMargin(double rate) => Math.Max(0.25, rate * 2 / 60);

    public static double IndicativeRate(string gpu) => Gpus.FirstOrDefault(g => g.Id == gpu)?.IndicativeRate ?? Gpus[^1].IndicativeRate;

    /// <summary>Quantos minutos a máquina pode ficar ligada antes do primeiro limite.</summary>
    public static double MinutesAvailable(ColabLimits limits, double balance, double rate, double spent = 0, double elapsedMinutes = 0)
    {
        var byTime = limits.MaxMinutes - elapsedMinutes;
        if (rate <= 0) return Math.Max(0, byTime);
        var margin = StopMargin(rate);
        var byBalance = (balance - limits.Reserve - margin) / rate * 60;
        var byCap = (limits.SessionCap - spent - margin) / rate * 60;
        return Math.Max(0, Math.Min(byTime, Math.Min(byBalance, byCap)));
    }

    /// <summary>Por que não dá para ligar agora (null = pode).</summary>
    public static string? WhyNotStart(ColabLimits limits, double? balance, string gpu)
    {
        if (balance is not { } b) return "Não foi possível ler o saldo do Colab. Confira a conta e tente de novo.";
        if (b <= 0) return "O controle remoto do Colab exige saldo pago de unidades de computação. Esta conta está sem saldo.";
        return MinutesAvailable(limits, b, IndicativeRate(gpu)) < 2
            ? $"Com {b:0.##} CCUs, a reserva de {limits.Reserve:0.##} e o teto de {limits.SessionCap:0.##} não deixam tempo para ligar esta GPU." : null;
    }

    /// <summary>Motivo para desligar agora, ou null para continuar.</summary>
    public static string? WhyStop(ColabLimits limits, ColabMeter m)
    {
        var margin = StopMargin(m.Rate);
        if (m.Failures >= 2) return "O saldo do Colab não pôde ser lido duas vezes seguidas.";
        if (m.Balance is { } b && b <= limits.Reserve + margin) return $"O saldo chegou à reserva de {limits.Reserve:0.##} CCUs.";
        if (m.Spent >= limits.SessionCap - margin) return $"O gasto chegou ao teto de {limits.SessionCap:0.##} CCUs.";
        if (m.Elapsed.TotalMinutes >= limits.MaxMinutes) return $"A máquina chegou ao tempo máximo de {limits.MaxMinutes} minutos.";
        if (m.Idle.TotalMinutes >= limits.IdleMinutes) return $"A máquina ficou {limits.IdleMinutes} minutos sem uso.";
        return null;
    }
}
