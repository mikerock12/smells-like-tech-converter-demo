using System.Net;
using SmellsLikeTech.Converter.Infrastructure.Configuration;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PacotesDeIdiomaTests
{
    [Fact]
    public async Task BaixaValidaEscolheReabreSemRedeEExclui()
    {
        using var pasta = new PastaDeTeste();
        var conteudo = File.ReadAllBytes(Path.Combine(AppContext.BaseDirectory, "idiomas", "ar.json"));
        using var rede = new HttpClient(new RespostaDeIdioma(conteudo));
        var gerenciador = new PacotesDeIdioma(pasta.Raiz, rede);

        Assert.False(gerenciador.Instalado("ar"));
        await gerenciador.BaixarAsync("ar");
        gerenciador.Escolher("ar");
        Assert.Equal("pt-BR", gerenciador.Atual);
        Assert.Equal("ar", gerenciador.Preferido);

        var reaberto = new PacotesDeIdioma(pasta.Raiz);
        Assert.True(reaberto.DaDireitaParaEsquerda);
        Assert.Equal("اللغة", reaberto.Texto("Idioma"));
        Assert.Contains("5199", reaberto.Texto("Escutando em 127.0.0.1:{0}", 5199));
        reaberto.Excluir("ar");

        var limpo = new PacotesDeIdioma(pasta.Raiz);
        Assert.False(limpo.Instalado("ar"));
        Assert.True(limpo.Instalado("pt-BR"));
        Assert.Equal("pt-BR", limpo.Atual);
    }

    [Fact]
    public async Task RejeitaPacoteModificadoSemGuardarArquivoParcial()
    {
        using var pasta = new PastaDeTeste();
        var conteudo = File.ReadAllBytes(Path.Combine(AppContext.BaseDirectory, "idiomas", "ar.json"));
        conteudo[30] ^= 1;
        using var rede = new HttpClient(new RespostaDeIdioma(conteudo));
        var gerenciador = new PacotesDeIdioma(pasta.Raiz, rede);
        await Assert.ThrowsAsync<InvalidDataException>(() => gerenciador.BaixarAsync("ar"));
        Assert.False(gerenciador.Instalado("ar"));
        Assert.Empty(pasta.Raiz.EnumerateFiles("*", SearchOption.AllDirectories));
    }

    private sealed class RespostaDeIdioma(byte[] dados) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Assert.Equal("https://converter.smellsliketech.com.br/idiomas/v1/ar.json", request.RequestUri?.AbsoluteUri);
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent(dados) });
        }
    }

    private sealed class PastaDeTeste : IDisposable
    {
        public DirectoryInfo Raiz { get; } = Directory.CreateTempSubdirectory("converter-idiomas-");
        public void Dispose() => Raiz.Delete(recursive: true);
    }
}
