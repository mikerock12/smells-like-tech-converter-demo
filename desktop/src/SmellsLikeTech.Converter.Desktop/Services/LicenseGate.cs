using SmellsLikeTech.Converter.Core.Licensing;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// A unica porta entre "clicar em converter" e a fila. Licenciado ou em teste passa;
/// com o teste vencido, a conversao nao entra e a tela explica onde ativar a chave.
/// </summary>
public static class LicenseGate
{
    public const string PurchaseUrl = "https://converter.smellsliketech.com.br/precos";

    public static bool CanConvert(out string message)
    {
        var access = App.Services.EvaluateDesktopAccess();
        switch (access.Access)
        {
            case DesktopAccess.Licensed:
                message = string.Empty;
                return true;
            case DesktopAccess.Trial:
                message = access.TrialDaysLeft == 1
                    ? Linguagem.T("Último dia de teste. Depois disso, o aplicativo pede a licença em Configurações → Licença.")
                    : Linguagem.T("Teste: faltam {0} dias. A licença (vitalícia ou mensal) é ativada em Configurações → Licença.", access.TrialDaysLeft);
                return true;
            case DesktopAccess.TrialExpired when access.Refusal == LicenseRefusal.Revoked:
                message = Linguagem.T("Esta chave foi revogada porque o pagamento foi estornado ou contestado. Compre de novo em converter.smellsliketech.com.br/precos.");
                return false;
            case DesktopAccess.TrialExpired when access.Refusal == LicenseRefusal.DeviceLimit:
                message = Linguagem.T("Esta chave já está ativa no número máximo de computadores. Libere um deles em converter.smellsliketech.com.br/conta e abra o aplicativo de novo.");
                return false;
            case DesktopAccess.TrialExpired when access.Refusal == LicenseRefusal.ActivationPending:
                message = Linguagem.T("Conecte o computador à internet uma vez para registrar a licença neste aparelho.");
                return false;
            default:
                message = Linguagem.T("O teste (ou a licença mensal) acabou. Compre a licença vitalícia ou a mensal em converter.smellsliketech.com.br/precos e cole a chave em Configurações → Licença.");
                return false;
        }
    }

    /// <summary>Uma linha para a tela de configuracoes.</summary>
    public static string Describe()
    {
        var access = App.Services.EvaluateDesktopAccess();
        return access.Access switch
        {
            DesktopAccess.Licensed when access.Claims is { ExpiresAt: { } expira } claims =>
                Linguagem.T("Licença mensal ativa até {0} · pedido {1} · {2}", Vencimento(expira), claims.Id, claims.Email),
            DesktopAccess.Licensed when access.Claims is { } claims =>
                Linguagem.T("Licença vitalícia ativa · pedido {0} · {1}", claims.Id, claims.Email),
            DesktopAccess.Trial => Linguagem.T("Em teste: faltam {0} dia(s). Depois disso o aplicativo pede a chave.", access.TrialDaysLeft),
            _ => Linguagem.T("Teste encerrado. Cole a chave da licença vitalícia ou da mensal para voltar a converter.")
        };
    }

    /// <summary>"25/11/2026", na data local de quem usa.</summary>
    public static string Vencimento(string expira) =>
        DateTimeOffset.TryParse(expira, null, System.Globalization.DateTimeStyles.AssumeUniversal, out var data)
            ? data.ToLocalTime().ToString("dd/MM/yyyy")
            : expira;
}
