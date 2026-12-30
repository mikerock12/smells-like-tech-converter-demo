namespace SmellsLikeTech.Converter.Core.Licensing;

/// <summary>Em que pe o aplicativo esta: licenciado, em teste, ou com o teste vencido.</summary>
public enum DesktopAccess
{
    Licensed = 0,
    Trial = 1,
    TrialExpired = 2
}

/// <summary>Por que uma chave valida nao liberou o aplicativo.</summary>
public enum LicenseRefusal
{
    None = 0,
    /// <summary>Estorno ou contestacao: a chave esta na lista assinada de revogadas.</summary>
    Revoked = 1,
    /// <summary>A chave ja esta ativa no numero maximo de aparelhos.</summary>
    DeviceLimit = 2,
    /// <summary>Sem ativacao ha mais de <see cref="TrialPolicy.ActivationGraceDays"/> dias.</summary>
    ActivationPending = 3
}

public sealed record DesktopAccessState(DesktopAccess Access, int TrialDaysLeft, LicenseClaims? Claims)
{
    public LicenseRefusal Refusal { get; init; }
}

/// <summary>
/// O que o aplicativo sabe da licenca alem da chave: a lista de revogadas mais recente,
/// o comprovante de ativacao deste aparelho e se o servidor recusou por limite.
/// Tudo opcional: sem rede nunca, a chave continua valendo (exceto a ativacao, que tem
/// uma tolerancia de sete dias antes de ser exigida).
/// </summary>
public sealed record LicenseContext
{
    public IReadOnlySet<string>? RevokedIds { get; init; }
    public string DeviceId { get; init; } = string.Empty;
    public string? ActivationReceipt { get; init; }
    public string? RefusedForDeviceLimit { get; init; }
    public DateTimeOffset? KeyStoredAt { get; init; }
    /// <summary>O maior instante ja visto por este aparelho; relogio voltado nao conta.</summary>
    public DateTimeOffset? LastSeenAt { get; init; }
}

/// <summary>
/// O aplicativo e pago, com licenca vitalicia, e comeca com sete dias de teste completo:
/// sem marca d'agua e sem funcao escondida. Depois disso, pede a chave.
/// </summary>
public static class TrialPolicy
{
    public const int TrialDays = 7;

    /// <summary>Quanto tempo uma chave nova vale sem conseguir registrar o aparelho.</summary>
    public const int ActivationGraceDays = 7;

    public static DesktopAccessState Evaluate(string? licenseKey, DateTimeOffset firstRunAt, DateTimeOffset now) =>
        Evaluate(licenseKey, firstRunAt, now, new LicenseContext());

    public static DesktopAccessState Evaluate(string? licenseKey, DateTimeOffset firstRunAt, DateTimeOffset now, LicenseContext context)
    {
        // Relogio voltado no tempo nao devolve dias: vale o maior instante ja visto.
        if (context.LastSeenAt is { } visto && visto > now) now = visto;

        var refusal = LicenseRefusal.None;
        if (!string.IsNullOrWhiteSpace(licenseKey))
        {
            var verification = LicenseVerifier.Verify(licenseKey);
            if (verification.Status == LicenseStatus.Valid && verification.Claims is { UnlocksDesktop: true } claims
                && !claims.IsExpired(now))
            {
                refusal = Refusal(claims, now, context);
                if (refusal == LicenseRefusal.None)
                {
                    return new DesktopAccessState(DesktopAccess.Licensed, 0, claims);
                }
            }
        }

        var elapsed = now - firstRunAt;
        var daysLeft = elapsed < TimeSpan.Zero ? TrialDays : TrialDays - (int)Math.Floor(elapsed.TotalDays);
        daysLeft = Math.Min(TrialDays, daysLeft);

        return daysLeft > 0
            ? new DesktopAccessState(DesktopAccess.Trial, daysLeft, null) { Refusal = refusal }
            : new DesktopAccessState(DesktopAccess.TrialExpired, 0, null) { Refusal = refusal };
    }

    private static LicenseRefusal Refusal(LicenseClaims claims, DateTimeOffset now, LicenseContext context)
    {
        if (context.RevokedIds?.Contains(claims.Id) == true) return LicenseRefusal.Revoked;
        if (claims.Version == 2) return claims.MachineCode == context.DeviceId ? LicenseRefusal.None : LicenseRefusal.DeviceLimit;
        if (string.IsNullOrEmpty(context.DeviceId)) return LicenseRefusal.None;
        if (SignedDocuments.ActivationMatches(context.ActivationReceipt, claims.Id, context.DeviceId)) return LicenseRefusal.None;
        if (context.RefusedForDeviceLimit == claims.Id) return LicenseRefusal.DeviceLimit;
        var guardada = context.KeyStoredAt ?? now;
        return now - guardada > TimeSpan.FromDays(ActivationGraceDays) ? LicenseRefusal.ActivationPending : LicenseRefusal.None;
    }
}
