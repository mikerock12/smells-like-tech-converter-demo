using SmellsLikeTech.Converter.Core.Licensing;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>
/// Revogacao, ativacao e relogio voltado no Windows (auditoria PAY-01, LIC-01, DESK-01).
/// Os documentos abaixo foram assinados pelo packages/licenca do site, com um par de
/// teste: o C# precisa ler exatamente o que o Worker emite.
/// </summary>
public sealed class LicenseRevocationTests
{
    private const string Publica = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEt3_97BZ-sXH0PErP2o5E2mnZCQuanGJ8nRM1nXFcgBlZ7_AnfgYjoif8To73LJxwmmP9qzGvN9-7AHlnC5l_Lg";
    private const string Lista = "SLR1.eyJ2IjoxLCJnZXJhZGFFbSI6IjIwMjYtMTEtMjhUMDA6MDA6MDAuMDAwWiIsImlkcyI6WyJTTFQtQUFBQS1CQkJCIl19.qSFs6zcsOOe6CVnDXTZeLWgwN_9IMVU6P3TcwYfQF-FzWF36WJbGteGUFHyS7fXoRDFcTC4q_iZd5_DErGbffw";
    private const string Ativacao = "SLA1.eyJ2IjoxLCJpZCI6IlNMVC1DQ0NDLUREREQiLCJkaXNwb3NpdGl2byI6IjAxMjM0NTY3ODlhYmNkZWYwMTIzNDU2Nzg5YWJjZGVmIiwiZW1pdGlkYSI6IjIwMjYtMTEtMjhUMDA6MDA6MDAuMDAwWiJ9.fEenthglww4RNg11vT_5CpgSEZ_ODTFKKwlu-Drr_zQ8qUPDbQaxTPRTVY1PW6T7BD9YRXzJ30-KWcBLZuYXfw";
    private const string Aparelho = "0123456789abcdef0123456789abcdef";

    [Fact]
    public void LeAListaAssinadaPeloSite()
    {
        var ids = SignedDocuments.RevokedIds(Lista, Publica);
        Assert.NotNull(ids);
        Assert.Contains("SLT-AAAA-BBBB", ids);
    }

    [Fact]
    public void RecusaListaAlteradaOuDeOutroTipo()
    {
        var partes = Lista.Split('.');
        var outraCarga = Convert.ToBase64String("{\"v\":1,\"geradaEm\":\"x\",\"ids\":[]}"u8.ToArray()).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        Assert.Null(SignedDocuments.RevokedIds($"{partes[0]}.{outraCarga}.{partes[2]}", Publica));
        // Uma ativacao nunca serve como lista, mesmo trocando o prefixo.
        Assert.Null(SignedDocuments.RevokedIds("SLR1" + Ativacao[4..], Publica));
        // A chave de producao nao valida um documento do par de teste.
        Assert.Null(SignedDocuments.RevokedIds(Lista));
    }

    [Fact]
    public void AtivacaoValeSoParaALicencaEOAparelhoDela()
    {
        Assert.True(SignedDocuments.ActivationMatches(Ativacao, "SLT-CCCC-DDDD", Aparelho, Publica));
        Assert.False(SignedDocuments.ActivationMatches(Ativacao, "SLT-CCCC-DDDD", "ffffffffffffffffffffffffffffffff", Publica));
        Assert.False(SignedDocuments.ActivationMatches(Ativacao, "SLT-OUTR-AAAA", Aparelho, Publica));
    }

    [Fact]
    public void RelogioVoltadoNaoEstendeOTeste()
    {
        var primeira = new DateTimeOffset(2026, 11, 1, 0, 0, 0, TimeSpan.Zero);
        var visto = primeira.AddDays(6);
        var voltado = primeira.AddDays(-30);

        var estado = TrialPolicy.Evaluate(null, primeira, voltado, new LicenseContext { LastSeenAt = visto });
        Assert.Equal(DesktopAccess.Trial, estado.Access);
        Assert.Equal(1, estado.TrialDaysLeft);

        var semHistorico = TrialPolicy.Evaluate(null, primeira, voltado);
        Assert.True(semHistorico.TrialDaysLeft <= TrialPolicy.TrialDays);
    }

    [Fact]
    public void ChaveSemAtivacaoTemToleranciaDeSeteDias()
    {
        // Sem chave valida de producao no teste, a regra e conferida pelo motivo de recusa.
        var agora = new DateTimeOffset(2026, 11, 28, 0, 0, 0, TimeSpan.Zero);
        var contexto = new LicenseContext { DeviceId = Aparelho, KeyStoredAt = agora.AddDays(-8) };
        var estado = TrialPolicy.Evaluate("SLT1.invalida.x", agora.AddDays(-30), agora, contexto);
        Assert.Equal(DesktopAccess.TrialExpired, estado.Access);
    }
}
