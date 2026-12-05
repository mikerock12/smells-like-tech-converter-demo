using System.IO.Compression;
using System.Net.Http.Json;
using System.Text.Json;
using SmellsLikeTech.Converter.Bridge;
using SmellsLikeTech.Converter.Bridge.Hosting;
using SmellsLikeTech.Converter.Bridge.Tray;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Engine.Music;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

[Collection("Rock Precision CPU")]
public sealed class RockPrecisionBridgeTests
{
    [Fact]
    public async Task PluginProcessaZipRockPorHttpComMusicaReal()
    {
        var fixture = Environment.GetEnvironmentVariable("SLT_MUSIC_ROCK_PRECISION_WAV");
        if (string.IsNullOrEmpty(fixture)) return;
        var baixar = Environment.GetEnvironmentVariable("SLT_QA_ROCK_DOWNLOAD") == "1";
        Assert.True((baixar || MusicTools.HasLocalRockPrecision) && File.Exists(fixture));
        var root = Directory.CreateTempSubdirectory("slt-rock-bridge-");
        try
        {
            await using var services = await AppServices.StartAsync(initialPaths: new ConverterPaths(root.FullName));
            await Task.Run(() =>
            {
                var previous = SynchronizationContext.Current;
                using var ui = new UiThread();
                SynchronizationContext.SetSynchronizationContext(previous);
                TestHttpAsync(services, ui, fixture, baixar).GetAwaiter().GetResult();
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

    private static async Task TestHttpAsync(AppServices services, UiThread ui, string fixture, bool baixar)
    {
        var dryPaint = Environment.GetEnvironmentVariable("SLT_QA_DRYPAINT") == "1";
        using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(dryPaint ? 20 : 9));
        var token = timeout.Token;
        await using var bridge = new BridgeServer(services, new BridgeOptions { Port = 0 }, ui);
        await bridge.IniciarAsync(token);
        using var client = new HttpClient { BaseAddress = bridge.Endereco };
        client.DefaultRequestHeaders.Add(BridgeOptions.RequiredHeader, "1");
        client.DefaultRequestHeaders.Add("Origin", "https://converter.smellsliketech.com.br");
        using var pareou = await client.PostAsJsonAsync("/v1/parear", new { codigo = bridge.NovoCodigoDePareamento() }, token);
        pareou.EnsureSuccessStatusCode();
        var sessao = await pareou.Content.ReadFromJsonAsync<JsonElement>(token);
        client.DefaultRequestHeaders.Add(PareamentoLocal.Cabecalho, sessao.GetProperty("sessao").GetString());
        var hello = await client.GetFromJsonAsync<JsonElement>("/v1/ola", token);
        Assert.Contains(hello.GetProperty("perfisDaSeparacaoMusical").EnumerateArray(), p => p.GetString() == MusicTools.RockProfile);
        var baixarDryPaint = dryPaint && Environment.GetEnvironmentVariable("SLT_QA_DRYPAINT_DOWNLOAD") == "1";
        if (dryPaint && !baixarDryPaint)
        {
            Assert.Contains(hello.GetProperty("recursosDaSeparacaoMusical").EnumerateArray(), p => p.GetString() == "drypaint-dueto");
            Assert.Contains(hello.GetProperty("recursosDaSeparacaoMusical").EnumerateArray(), p => p.GetString() == "drypaint-guitarra");
        }
        Assert.Contains(hello.GetProperty("recursosDaSeparacaoMusical").EnumerateArray(), v => v.GetString() == "gerencia-rock-precision");
        if (baixar)
        {
            var estado = await client.GetFromJsonAsync<JsonElement>("/v1/musica/modelos", token);
            Assert.False(estado.GetProperty("rock").GetBoolean());
            using var download = await client.PostAsync($"/v1/musica/modelos/{MusicTools.RockProfile}/baixar", null, token);
            download.EnsureSuccessStatusCode();
            Assert.True((await download.Content.ReadFromJsonAsync<JsonElement>(token)).GetProperty("rock").GetBoolean());
        }
        // Baixa pelo plugin só o que ainda não está na pasta do Converter, para não apagar uma instalação de quem testa.
        var baixados = new List<string>();
        if (baixarDryPaint)
            foreach (var chave in new[] { "dueto", "guitarra" })
            {
                if (MusicTools.RockSpecialistDownloaded(chave)) continue;
                using var download = await client.PostAsync($"/v1/musica/modelos/{chave}/baixar", null, token);
                Assert.True(download.IsSuccessStatusCode, await download.Content.ReadAsStringAsync(token));
                var estado = await download.Content.ReadFromJsonAsync<JsonElement>(token);
                Assert.True(estado.GetProperty(chave).GetBoolean());
                Assert.True(estado.GetProperty(chave + "Excluivel").GetBoolean());
                baixados.Add(chave);
            }
        if (baixarDryPaint)
        {
            var depois = await client.GetFromJsonAsync<JsonElement>("/v1/ola", token);
            Assert.Contains(depois.GetProperty("recursosDaSeparacaoMusical").EnumerateArray(), p => p.GetString() == "drypaint-dueto");
            Assert.Contains(depois.GetProperty("recursosDaSeparacaoMusical").EnumerateArray(), p => p.GetString() == "drypaint-guitarra");
        }
        var modelo = dryPaint ? $"{MusicTools.RockProfile}-completo" : MusicTools.RockProfile;
        var pacote = MusicStemPackage.ToJson(new MusicStemPackageRequest
        {
            Model = modelo, Configuration = MusicStemPackage.Configuration(modelo), Format = "wav-32f",
            Groups = MusicStemPackage.Combinations(modelo)[0].Groups.ToList(),
        });
        using var content = new MultipartFormDataContent();
        var fixtureBytes = await File.ReadAllBytesAsync(fixture, token);
        content.Add(new ByteArrayContent(fixtureBytes), "arquivo", "rock-qa.wav");
        content.Add(new StringContent(JsonSerializer.Serialize(new { operation = "music.stemsPackage", Package = pacote })), "opcoes");
        using var response = await client.PostAsync("/v1/trabalhos", content, token);
        response.EnsureSuccessStatusCode();
        var job = await response.Content.ReadFromJsonAsync<JsonElement>(token);
        var url = "/v1/trabalhos/" + job.GetProperty("id").GetString();
        while (!job.GetProperty("encerrado").GetBoolean())
        {
            await Task.Delay(500, token);
            job = await client.GetFromJsonAsync<JsonElement>(url, token);
        }
        Assert.True(job.GetProperty("arquivos").GetArrayLength() == 1, job.ToString());
        using var dados = new MemoryStream(await client.GetByteArrayAsync(url + "/arquivo/0", token));
        using var zip = new ZipArchive(dados);
        Assert.Equal(dryPaint ? 8 : 7, zip.Entries.Count);
        if (baixar)
        {
            using var exclusao = await client.PostAsync($"/v1/musica/modelos/{MusicTools.RockProfile}/excluir", null, token);
            exclusao.EnsureSuccessStatusCode();
            Assert.False((await exclusao.Content.ReadFromJsonAsync<JsonElement>(token)).GetProperty("rock").GetBoolean());
            Assert.True(File.Exists(fixture));
        }
        foreach (var chave in baixados)
        {
            using var exclusao = await client.PostAsync($"/v1/musica/modelos/{chave}/excluir", null, token);
            exclusao.EnsureSuccessStatusCode();
            Assert.False((await exclusao.Content.ReadFromJsonAsync<JsonElement>(token)).GetProperty(chave + "Excluivel").GetBoolean());
        }
        var reference = MusicMastering.ReadWav(fixtureBytes).Channels;
        var sum = reference.Select(c => new double[c.Length]).ToArray();
        foreach (var entry in zip.Entries)
        {
            using var wav = new MemoryStream();
            using var stream = entry.Open();
            await stream.CopyToAsync(wav, token);
            var leaf = MusicMastering.ReadWav(wav.ToArray());
            Assert.Equal(44100, leaf.SampleRate);
            if (!dryPaint) continue;
            Assert.Equal(2, leaf.Channels.Length);
            for (var c = 0; c < 2; c++)
            {
                Assert.Equal(reference[c].Length, leaf.Channels[c].Length);
                for (var i = 0; i < sum[c].Length; i++) sum[c][i] += leaf.Channels[c][i];
            }
        }
        if (dryPaint)
            for (var c = 0; c < 2; c++)
                Assert.InRange(sum[c].Select((x, i) => Math.Abs(x - reference[c][i])).Max(), 0, 1e-4);
    }
}
