using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using SmellsLikeTech.Converter.Bridge;
using SmellsLikeTech.Converter.Bridge.Hosting;
using SmellsLikeTech.Converter.Bridge.Tray;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>
/// O site so converte arquivos do disco que o usuario escolheu no seletor do Windows
/// (auditoria SEC-02). Um caminho qualquer, mesmo vindo da origem autorizada, e recusado.
/// </summary>
public sealed class PluginEscolhasTests
{
    private sealed class RelogioDeTeste : TimeProvider
    {
        public DateTimeOffset Agora { get; set; } = new(2026, 11, 28, 12, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Agora;
    }

    [Fact]
    public void SoOCaminhoEscolhidoValeEVenceSemUso()
    {
        var relogio = new RelogioDeTeste();
        var escolhas = new EscolhasDoUsuario(relogio);
        var arquivo = Path.Combine(Path.GetTempPath(), "slt-escolha-teste.mp4");
        var ficha = escolhas.Registrar(arquivo);

        Assert.Equal(Path.GetFullPath(arquivo), escolhas.PorFicha(ficha));
        Assert.Equal(Path.GetFullPath(arquivo), escolhas.PorCaminho(arquivo.ToUpperInvariant()));
        Assert.Null(escolhas.PorCaminho(@"C:\Windows\win.ini"));
        Assert.Null(escolhas.PorFicha("ficha-inventada"));
        Assert.Null(escolhas.PorFicha(null));

        relogio.Agora += EscolhasDoUsuario.Validade + TimeSpan.FromSeconds(1);
        Assert.Null(escolhas.PorFicha(ficha));
        Assert.Null(escolhas.PorCaminho(arquivo));
    }

    [Fact]
    public void UsoRenovaAEscolha()
    {
        var relogio = new RelogioDeTeste();
        var escolhas = new EscolhasDoUsuario(relogio);
        var ficha = escolhas.Registrar(Path.Combine(Path.GetTempPath(), "slt-lote.wav"));

        relogio.Agora += EscolhasDoUsuario.Validade - TimeSpan.FromMinutes(1);
        Assert.NotNull(escolhas.PorFicha(ficha));
        relogio.Agora += EscolhasDoUsuario.Validade - TimeSpan.FromMinutes(1);
        Assert.NotNull(escolhas.PorFicha(ficha));
    }

    [Fact]
    public void ChaveDeDownloadEPorTrabalho()
    {
        var escolhas = new EscolhasDoUsuario();
        var um = Guid.NewGuid();
        var outro = Guid.NewGuid();
        var chave = escolhas.ChaveDoTrabalho(um);

        Assert.Equal(chave, escolhas.ChaveDoTrabalho(um));
        Assert.True(escolhas.ChaveConfere(um, chave));
        Assert.False(escolhas.ChaveConfere(outro, chave));
        Assert.False(escolhas.ChaveConfere(um, null));
        Assert.False(escolhas.ChaveConfere(um, chave + "x"));
    }

    [Fact]
    public async Task ServidorRecusaCaminhoNaoEscolhidoEDownloadSemChave()
    {
        var root = Directory.CreateTempSubdirectory("slt-escolhas-");
        try
        {
            await using var services = await AppServices.StartAsync(initialPaths: new ConverterPaths(root.FullName));
            await Task.Run(() =>
            {
                var context = SynchronizationContext.Current;
                using var ui = new UiThread();
                SynchronizationContext.SetSynchronizationContext(context);
                ExercitarAsync(services, ui).GetAwaiter().GetResult();
            });
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            for (int tentativa = 0; ; tentativa++)
            {
                try { root.Delete(true); break; }
                catch (IOException) when (tentativa < 5) { await Task.Delay(100 * (tentativa + 1)); }
            }
        }
    }

    private static async Task ExercitarAsync(AppServices services, UiThread ui)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(1));
        await using var bridge = new BridgeServer(services, new BridgeOptions { Port = 0 }, ui);
        await bridge.IniciarAsync(timeout.Token);
        using var client = new HttpClient { BaseAddress = bridge.Endereco };
        client.DefaultRequestHeaders.Add(BridgeOptions.RequiredHeader, "1");
        client.DefaultRequestHeaders.Add("Origin", "https://converter.smellsliketech.com.br");
        using var dadosPareamento = new StringContent(
            JsonSerializer.Serialize(new { codigo = bridge.NovoCodigoDePareamento() }), System.Text.Encoding.UTF8, "application/json");
        using var pareou = await client.PostAsync("/v1/parear", dadosPareamento, timeout.Token);
        pareou.EnsureSuccessStatusCode();
        using var sessao = JsonDocument.Parse(await pareou.Content.ReadAsStringAsync(timeout.Token));
        client.DefaultRequestHeaders.Add(PareamentoLocal.Cabecalho, sessao.RootElement.GetProperty("sessao").GetString());

        var winIni = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "win.ini");
        using var pedido = JsonContent.Create(new
        {
            caminho = winIni,
            opcoes = JsonDocument.Parse("""{"operation":"pdf.extractText","OutputFormat":"txt"}""").RootElement
        });
        using var resposta = await client.PostAsync("/v1/trabalhos/caminho", pedido, timeout.Token);
        Assert.Equal(HttpStatusCode.Forbidden, resposta.StatusCode);
        var erro = await resposta.Content.ReadFromJsonAsync<JsonElement>(timeout.Token);
        Assert.Equal("arquivo_nao_escolhido", erro.GetProperty("codigo").GetString());

        using var semOrigem = new HttpClient { BaseAddress = bridge.Endereco };
        using var lista = await semOrigem.GetAsync("/v1/trabalhos", timeout.Token);
        Assert.Equal(HttpStatusCode.Forbidden, lista.StatusCode);

        using var download = await semOrigem.GetAsync($"/v1/trabalhos/{Guid.NewGuid()}/arquivo/0", timeout.Token);
        Assert.Equal(HttpStatusCode.Forbidden, download.StatusCode);
    }
}
