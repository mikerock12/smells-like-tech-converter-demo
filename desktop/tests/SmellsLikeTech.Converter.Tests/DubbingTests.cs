using System.Net.Http.Json;
using System.Text.Json;
using SmellsLikeTech.Converter.Core.Dubbing;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Engine.Dubbing;
using Xunit;
using Xunit.Abstractions;

namespace SmellsLikeTech.Converter.Tests;

public sealed class DubbingTests(ITestOutputHelper output)
{
    [Fact]
    public void Catalog_CoversTheSixLanguagesAndThreeModels()
    {
        var catalog = DubbingCatalog.Default;
        Assert.Equal(["pt", "en", "es", "zh", "hi", "ar"], catalog.Languages.Select(l => l.Id));
        Assert.Equal(["rapida", "voz", "maxima", "canto"], catalog.Models.Select(m => m.Id));
        Assert.All(catalog.Files.Values, f => { Assert.Matches("^[0-9a-f]{64}$", f.Sha256); Assert.StartsWith("dub-", f.Name); Assert.True(f.Bytes > 0); });
        foreach (var model in catalog.Models.Where(m => m.Id != "canto"))
        foreach (var language in catalog.Languages)
        {
            var here = catalog.Required(model, language.Id, remote: false).Sum(f => f.Bytes);
            Assert.InRange(here, 1_300_000_000, 6_500_000_000);
            // Com o motor remoto, o computador só baixa o identificador de vozes (e as vozes prontas, no modelo leve).
            Assert.InRange(catalog.Required(model, language.Id, remote: true).Sum(f => f.Bytes), 28_000_000, 180_000_000);
        }
    }

    [Fact]
    public void Options_AreValidatedAndSurviveTheRecoveryJournal()
    {
        var choice = new DubbingOptions { Language = "ar", Model = "rapida", People = 3, Subtitles = true, OutputFormat = "mkv" };
        choice.Validate();
        Assert.Equal(choice, JobOptionsJson.Deserialize(JobOptionsJson.Serialize(choice)));
        Assert.ThrowsAny<Exception>(() => (choice with { Language = "fr" }).Validate());
        Assert.ThrowsAny<Exception>(() => (choice with { Model = "x" }).Validate());
        Assert.ThrowsAny<Exception>(() => (choice with { OutputFormat = "exe" }).Validate());
    }

    [Fact]
    public void Singing_NeedsTheRemoteMachineAndFindsTheChorus()
    {
        var song = new DubbingOptions { Model = "canto", OutputFormat = "mp3", Remote = true, Lyrics = "[Verse]\nOlá" };
        song.Validate();
        Assert.Equal(song, JobOptionsJson.Deserialize(JobOptionsJson.Serialize(song)));
        var card = SmellsLikeTech.Converter.Infrastructure.Remote.LocalSinger.Parse("NVIDIA GeForce GTX 1050, 2048, 581.29\nNVIDIA GeForce RTX 3060, 12288, 581.29\n");
        Assert.Equal(("NVIDIA GeForce RTX 3060", 12288, 581), card);
        Assert.Null(SmellsLikeTech.Converter.Infrastructure.Remote.LocalSinger.Parse("No devices were found"));
        Assert.ThrowsAny<Exception>(() => (song with { Lyrics = new string('a', 20_001) }).Validate());
        var stanzas = DubbingEngine.Stanzas([new(0, 2, "I left the lights"), new(2, 4, "behind me"), new(8, 10, "Sing with me"), new(20, 22, "One more"), new(30, 32, "Sing, with me!")]);
        Assert.Equal(["[Verse]", "[Chorus]", "[Verse]", "[Chorus]"], stanzas.Select(s => s.Tag));
        Assert.Equal("I left the lights\nbehind me", stanzas[0].Text);
    }

    [Fact]
    public void Gpu_OnlyDedicatedCardsWithRoomAreUsed()
    {
        const string list = "Available devices:\n  Vulkan0: Intel(R) UHD Graphics 770 (16000 MiB, 15000 MiB free)\n  Vulkan1: NVIDIA GeForce RTX 3060 (12288 MiB, 11000 MiB free)\n";
        Assert.Equal("Vulkan1", LlamaServer.PickGpu(list, 3000)?.Id);
        Assert.Null(LlamaServer.PickGpu(list, 12000));
        Assert.Null(LlamaServer.PickGpu("Available devices:\n  (none)\n", 1));
    }

    [Fact]
    public void Clock_WeighsStagesAndLearnsThePace()
    {
        var folder = Directory.CreateTempSubdirectory("slt-dub").FullName;
        try
        {
            var reports = new List<JobProgress>();
            var clock = new DubbingClock(folder, false, new Direct(reports.Add));
            clock.Plan("separacao", 25);
            clock.Plan("vozes", 75);
            clock.Begin("separacao");
            clock.Report(0.5, "a");
            clock.Begin("vozes");
            clock.Report(0, "b");
            Assert.Equal(0.125, reports[0].Percent!.Value, 3);
            Assert.Equal(0.25, reports[1].Percent!.Value, 3);
            Assert.Equal(75, reports[1].Eta!.Value.TotalSeconds, 1);
            var before = clock.Pace("separacao");
            clock.Begin("separacao");
            clock.Learn("separacao", 100);
            Assert.True(new DubbingClock(folder, false).Pace("separacao") < before);
            Assert.True(clock.Estimate(600, "voz") > clock.Estimate(600, "rapida"));
        }
        finally { Directory.Delete(folder, true); }
    }

    private sealed class Direct(Action<JobProgress> send) : IProgress<JobProgress> { public void Report(JobProgress value) => send(value); }

    [Fact]
    public void LinesNobodyCouldSay_KeepTheOriginalVoice()
    {
        DubbingLine Part(double a, double b, double from, double to) => new(a, b, "x") { Phrase = [from, to] };
        DubbingLine[] lines = [Part(0, 1, 0, 3), Part(2, 3, 0, 3), new(4, 5, "x"), new(6, 7, "x"), new(8, 9, "x")];
        // A segunda parte ficou sem palavras porque a primeira diz a frase toda; a quarta não teve tradução; a quinta não teve voz.
        Assert.Equal([3, 4], DubbingRules.Unspoken(lines, ["tudo", "", "ok", null, "sem voz"], [1, 0, 1, 0, 0]));

        const int rate = 1000, frames = 4000;
        var data = new float[frames * 5];
        Array.Fill(data, 0.2f, frames * 2, frames * 2);
        var mixed = DubbingRules.Mix(data, rate, 0, [new DubbingLine(1, 2, "")], 1);
        Assert.InRange(mixed[1500 * 2], 0.19f, 0.21f);
        Assert.InRange(Math.Abs(mixed[500 * 2]), 0f, 0.02f);
        Assert.InRange(Math.Abs(mixed[3000 * 2]), 0f, 0.02f);
    }

    [Fact]
    public void Rules_JoinFitAndMixThroughTheSharedCore()
    {
        // Voz de 0,1 a 1,2 s, de 1,7 a 2,8 s e de 6 a 8 s: a primeira frase tem uma pausa no meio.
        var loud = Enumerable.Range(0, 500).Select(i => i / 50.0 is (>= 0.1 and < 1.2) or (>= 1.7 and < 2.8) or (>= 6 and < 8) ? 0.2f : 0f).ToArray();
        var lines = DubbingRules.Phrases(loud, [new(0, 1.2, "Hello there,"), new(1.3, 2.4, "my dear friend."), new(4, 5, "[Music]"), new(6, 8, "Come with me right now.")], 1.5, keep: false);
        Assert.Equal(["Hello there,", "my dear friend."], lines[0].Parts!.Select(p => p.Text));
        Assert.Equal((2, 1.7), (lines.Count, Math.Round(lines[0].Parts![1].Start, 2)));
        Assert.EndsWith("Hello there, | my dear friend.", DubbingRules.Prompt("pt", lines[0]));
        var text = DubbingRules.Reply("pt", "\"Olá, | meu querido amigo.\"", lines[0]).Text;
        Assert.Equal("Olá, | meu querido amigo.", text);
        var cast = new DubbingCast([0, 0], [new(120, false, 5, 4, [0, 1])]);
        var parts = DubbingRules.Parts(lines, [text, "Venha comigo agora."], [0.1f, 0.2f], cast);
        Assert.Equal(["Olá,", "meu querido amigo.", "Venha comigo agora."], parts.Texts);
        Assert.Equal((0.1, 2.8), (Math.Round(parts.Lines[1].PhraseStart, 2), Math.Round(parts.Lines[1].PhraseEnd, 2)));
        Assert.Equal([0, 1, 2], parts.Cast.People[0].Reference);
        Assert.Equal(["Olá, meu querido amigo.", "Venha comigo agora."], parts.Subtitles.Select(s => s.Text));
        // Com harmônicos, como uma voz: um apito puro é o defeito que o núcleo recusa.
        static float[] Voice(int rate, int seconds) => [.. Enumerable.Range(0, rate * seconds).Select(i => (MathF.Sin(i * MathF.Tau * 180 / rate) + MathF.Sin(i * MathF.Tau * 540 / rate) + MathF.Sin(i * MathF.Tau * 1260 / rate)) * 0.1f)];
        var tone = Voice(24000, 2);
        Assert.Equal("La noche es joven, el viento llama;\nmi corazón vuela como un cohete.", DubbingEngine.Verses("La noche es joven, el viento llama; mi corazón vuela como un cohete."));
        var (take, pcm) = DubbingRules.Fit(tone, 24000, 44100, "pt", "Uma frase de teste normal.", 1.8, 2.5, 0.1f);
        // Uma voz que não para de falar é cortada, em vez de derrubar a dublagem inteira.
        var endless = Voice(48000, 60);
        Assert.InRange(DubbingRules.Fit(endless, 48000, 44100, "zh", "你好", 1.8, 2.5, 0.1f).Pcm.Length, 1, (int)(2.6 * 44100));
        var whistle = DubbingRules.Fit([.. Enumerable.Range(0, 48000).Select(i => MathF.Sin(i * MathF.Tau * 620 / 24000) * 0.3f)], 24000, 44100, "pt", "Uma frase de teste normal.", 1.8, 2.5, 0.1f);
        Assert.True(whistle.Take.Retry && whistle.Pcm.Length == 0);
        Assert.False(take.Retry);
        Assert.InRange(pcm.Length / 44100.0, 1.8, 1.9);
        Assert.InRange(take.Ratio, 1.05, 1.15);
        var mixed = DubbingRules.Mix(new float[1000 * 5], 44100, 0, [], 1);
        Assert.Equal(2000, mixed.Length);
    }

    /// <summary>
    /// Gasta CCUs da conta conectada: só com SLT_TESTE_COLAB=dublagem e a autorização do titular. Liga uma T4, dubla um
    /// vídeo com a Qualidade máxima, faz as versões cantadas da lista SLT_TESTE_CANTO (arquivo|idioma|letra) e sempre desliga.
    /// </summary>
    [Fact]
    public async Task Colab_DubsAndSings()
    {
        if (Environment.GetEnvironmentVariable("SLT_TESTE_COLAB") != "dublagem") return;
        void Log(string text) { output.WriteLine(text); File.AppendAllText(Environment.GetEnvironmentVariable("SLT_TESTE_LOG")!, $"{DateTime.Now:HH:mm:ss} {text}\n"); }
        var root = Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM_RAIZ")!;
        var paths = new SmellsLikeTech.Converter.Infrastructure.Storage.ConverterPaths(root);
        await using var services = await SmellsLikeTech.Converter.Composition.AppServices.StartAsync(initialPaths: paths, remoteMotor: true, remoteFolder: Environment.GetEnvironmentVariable("SLT_TESTE_VPS_PASTA")!);
        var service = services.Remote!;
        try
        {
            await service.SaveAsync(new() { Enabled = true, Kind = SmellsLikeTech.Converter.Infrastructure.Remote.RemoteKind.Colab, Gpu = "T4", Limits = new() { SessionCap = 4, MaxMinutes = 150, IdleMinutes = 5 } });
            await service.StartColabAsync(default);
            Log($"ligada · {service.Status.Machine?.Label}");
            var works = new List<(string Input, DubbingOptions Options)>();
            // "arquivo|de|para|qualidade" separados por ";".
            foreach (var line in (Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM") ?? "").Split(';', StringSplitOptions.RemoveEmptyEntries))
                if (line.Split('|') is [var video, var from, var to, var quality])
                    works.Add((video, new() { Remote = true, Language = to, Model = quality, SourceLanguage = from, SpeechModel = "small", OutputFormat = Path.GetExtension(video)[1..] }));
            foreach (var line in (Environment.GetEnvironmentVariable("SLT_TESTE_CANTO") ?? "").Split(';', StringSplitOptions.RemoveEmptyEntries))
                if (line.Split('|') is [var song, var language, var lyrics])
                    works.Add((song, new() { Remote = true, Language = language, Model = "canto", OutputFormat = "mp3", Lyrics = lyrics.Length > 0 ? File.ReadAllText(lyrics) : "" }));
            // Conversões comuns pela mesma máquina: músicas igualadas e vídeos em H.265.
            var tools = SmellsLikeTech.Converter.Engine.FFmpeg.FfmpegOptions.Resolve(SmellsLikeTech.Converter.Infrastructure.Execution.ExecutableGuard.Locate("ffmpeg")!, SmellsLikeTech.Converter.Infrastructure.Execution.ExecutableGuard.Locate("ffprobe")!, [], HardwareAcceleration.Cpu);
            var probe = new SmellsLikeTech.Converter.Engine.FFmpeg.FfprobeInspector(() => tools, services.Processes);
            foreach (var place in new[] { service, null })
                foreach (var input in (Environment.GetEnvironmentVariable("SLT_TESTE_LOTE") ?? "").Split(';', StringSplitOptions.RemoveEmptyEntries))
                {
                    var clock = System.Diagnostics.Stopwatch.StartNew();
                    var info = await probe.InspectAsync(input, default);
                    JobOptions options = info.HasVideo ? new VideoConvertOptions { Remote = place is not null, VideoCodec = VideoCodecChoice.H265 } : new AudioNormalizeOptions { Remote = place is not null };
                    var job = new ConversionJob { Options = options, InputPath = input, Input = info, OutputDirectory = root };
                    using var workspace = new SmellsLikeTech.Converter.Infrastructure.Storage.JobWorkspaceFactory(paths).Create(job.Id);
                    try
                    {
                        var result = await new SmellsLikeTech.Converter.Engine.FFmpeg.FfmpegEngine(() => tools, services.Processes, probe, services.Log, place).ExecuteAsync(new(job, workspace, new Direct(_ => { })), default);
                        var kept = Path.Combine(root, "saida", $"lote-{(place is null ? "pc" : "t4")}-{Path.GetFileNameWithoutExtension(input)}{Path.GetExtension(result.OutputFiles[0])}");
                        File.Copy(result.OutputFiles[0], kept, true);
                        Log($"LOTE {clock.Elapsed.TotalSeconds:0.0} s · {result.Note} · {Path.GetFileName(kept)} · {new FileInfo(kept).Length / 1e6:0.0} MB");
                    }
                    catch (Exception e) when (e is not OutOfMemoryException) { Log($"FALHOU lote {Path.GetFileName(input)}: {e.Message}"); }
                }
            foreach (var (input, options) in works)
            {
                var clock = System.Diagnostics.Stopwatch.StartNew();
                var last = "";
                double top = 0;
                var job = new ConversionJob { Options = options, InputPath = input, OutputDirectory = Path.Combine(root, "saida") };
                using var workspace = new SmellsLikeTech.Converter.Infrastructure.Storage.JobWorkspaceFactory(paths).Create(job.Id);
                try
                {
                    var result = await services.Dubbing.ExecuteAsync(new(job, workspace, new Direct(p =>
                    {
                        if (p.Percent < top - 0.02) Log($"VOLTOU de {top:P1} para {p.Percent:P1}");
                        top = Math.Max(top, p.Percent ?? 0);
                        var line = $"{p.Message?.Split('(')[0].Split(" · faltam")[0]}";
                        if (line != last) Log($"{clock.Elapsed.TotalSeconds,6:0.0} s {p.Percent,6:P1} falta {p.Eta?.TotalSeconds:0} s · {p.Message}");
                        last = line;
                    })), CancellationToken.None);
                    Directory.CreateDirectory(job.OutputDirectory);
                    foreach (var file in result.OutputFiles) File.Copy(file, Path.Combine(job.OutputDirectory, $"{Path.GetFileNameWithoutExtension(file)}-{options.Model}{Path.GetExtension(file)}"), true);
                    var machine = service.Status.Machine;
                    Log($"OK {clock.Elapsed.TotalSeconds:0} s · {result.Note} · {string.Join(", ", result.OutputFiles.Select(Path.GetFileName))} · {machine?.GpuMemory}/{machine?.GpuMemoryTotal} MiB");
                }
                catch (Exception e) when (e is not OutOfMemoryException) { Log($"FALHOU {options.Model} {options.Language} em {clock.Elapsed.TotalSeconds:0} s: {e.Message}"); }
            }
            var colab = service.Status.Colab;
            Log($"saldo {colab.Usage?.Balance} · taxa {colab.Rate} · gasto {colab.Lease.Spent:0.000} · outras máquinas {colab.OtherMachines}");
        }
        finally
        {
            for (var i = 0; i < 3 && service.Status.Colab.Lease.Open; i++) try { await service.StopColabAsync(); } catch (Exception e) { Log(e.Message); }
            Log($"máquina aberta no fim: {service.Status.Colab.Lease.Open}");
        }
    }

    /// <summary>
    /// Dublagem de verdade, sem tocar som: SLT_TESTE_DUBLAGEM aponta um vídeo, _MODELO, _ORIGEM e _IDIOMA escolhem o que rodar
    /// e SLT_TESTE_DUBLAGEM_RAIZ guarda os modelos entre as rodadas.
    /// </summary>
    [Fact]
    public async Task RealVideo_IsDubbed()
    {
        var video = Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM");
        if (string.IsNullOrEmpty(video)) return;
        var root = Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM_RAIZ")!;
        var paths = new SmellsLikeTech.Converter.Infrastructure.Storage.ConverterPaths(root);
        await using var services = await SmellsLikeTech.Converter.Composition.AppServices.StartAsync(initialPaths: paths, remoteMotor: false);
        var extension = Path.GetExtension(video).TrimStart('.').ToLowerInvariant();
        var options = new DubbingOptions
        {
            Language = Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM_IDIOMA") ?? "pt",
            Model = Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM_MODELO") ?? "voz",
            SourceLanguage = Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM_ORIGEM") ?? "en", SpeechModel = "small", Subtitles = true, OutputFormat = extension is "mov" or "mkv" or "webm" ? extension : "mp4",
        };
        var clock = System.Diagnostics.Stopwatch.StartNew();
        var last = "";
        double top = 0;
        var job = new ConversionJob { Options = options, InputPath = video, OutputDirectory = Path.Combine(root, "saida") };
        using var workspace = new SmellsLikeTech.Converter.Infrastructure.Storage.JobWorkspaceFactory(paths).Create(job.Id);
        var result = await services.Dubbing.ExecuteAsync(new(job, workspace, new Direct(p =>
        {
            Assert.True(p.Percent >= top - 0.02, $"a porcentagem voltou de {top:P1} para {p.Percent:P1} em {p.Message}");
            top = Math.Max(top, p.Percent ?? 0);
            var line = $"{p.Message?.Split('·')[0]}";
            if (line != last) output.WriteLine($"{clock.Elapsed.TotalSeconds,6:0.0} s {p.Percent,6:P1} falta {p.Eta?.TotalSeconds:0} s · {p.Message}");
            last = line;
        })), CancellationToken.None);
        Directory.CreateDirectory(job.OutputDirectory);
        var final = Path.Combine(job.OutputDirectory, $"{Path.GetFileNameWithoutExtension(video)}-{options.Model}-{options.Language}-local{Path.GetExtension(result.OutputFiles[0])}");
        File.Copy(result.OutputFiles[0], final, true);
        output.WriteLine($"{clock.Elapsed.TotalSeconds:0} s · {result.Note} · {final}");
    }

    /// <summary>A mesma dublagem pedida pelo site ao plugin: pareamento, envio do arquivo, andamento e resultado (SLT_TESTE_DUBLAGEM_PLUGIN aponta o arquivo).</summary>
    [Fact]
    public async Task Plugin_DubsOverHttp()
    {
        var input = Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM_PLUGIN");
        if (string.IsNullOrEmpty(input)) return;
        var paths = new SmellsLikeTech.Converter.Infrastructure.Storage.ConverterPaths(Environment.GetEnvironmentVariable("SLT_TESTE_DUBLAGEM_RAIZ")!);
        await using var services = await SmellsLikeTech.Converter.Composition.AppServices.StartAsync(initialPaths: paths, remoteMotor: false);
        await Task.Run(() =>
        {
            var previous = SynchronizationContext.Current;
            using var ui = new SmellsLikeTech.Converter.Bridge.Tray.UiThread();
            SynchronizationContext.SetSynchronizationContext(previous);
            RunAsync().GetAwaiter().GetResult();

            async Task RunAsync()
            {
                await using var bridge = new SmellsLikeTech.Converter.Bridge.Hosting.BridgeServer(services, new SmellsLikeTech.Converter.Bridge.BridgeOptions { Port = 0 }, ui);
                await bridge.IniciarAsync(CancellationToken.None);
                using var client = new HttpClient { BaseAddress = bridge.Endereco };
                client.DefaultRequestHeaders.Add(SmellsLikeTech.Converter.Bridge.BridgeOptions.RequiredHeader, "1");
                client.DefaultRequestHeaders.Add("Origin", "https://converter.smellsliketech.com.br");
                using var paired = await client.PostAsJsonAsync("/v1/parear", new { codigo = bridge.NovoCodigoDePareamento() });
                client.DefaultRequestHeaders.Add(SmellsLikeTech.Converter.Bridge.Hosting.PareamentoLocal.Cabecalho, (await paired.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("sessao").GetString());
                var extension = Path.GetExtension(input).TrimStart('.');
                using var content = new MultipartFormDataContent { { new ByteArrayContent(await File.ReadAllBytesAsync(input)), "arquivo", Path.GetFileName(input) } };
                // O mesmo formato de lib/plugin/trabalhos.ts.
                content.Add(new StringContent(JsonSerializer.Serialize(new
                {
                    operation = "video.dub", Language = "en", Model = "rapida", SourceLanguage = "pt", SpeechModel = "small", People = 0,
                    Background = 100, KeepOriginal = true, Subtitles = false, OutputFormat = extension,
                })), "opcoes");
                using var response = await client.PostAsync("/v1/trabalhos", content);
                Assert.True(response.IsSuccessStatusCode, await response.Content.ReadAsStringAsync());
                var job = await response.Content.ReadFromJsonAsync<JsonElement>();
                var url = "/v1/trabalhos/" + job.GetProperty("id").GetString();
                for (var last = ""; !job.GetProperty("encerrado").GetBoolean();)
                {
                    await Task.Delay(1000);
                    job = await client.GetFromJsonAsync<JsonElement>(url);
                    if (job.ToString() is var line && line != last) output.WriteLine(last = line);
                }
                Assert.True(job.GetProperty("arquivos").GetArrayLength() >= 1, job.ToString());
                var bytes = await client.GetByteArrayAsync(url + "/arquivo/0");
                Assert.True(bytes.Length > 10_000);
                File.WriteAllBytes(Path.Combine(paths.Root, "saida", $"{Path.GetFileNameWithoutExtension(input)}-plugin-en.{extension}"), bytes);
            }
        });
    }
}
