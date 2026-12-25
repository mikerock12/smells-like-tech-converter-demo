using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using SmellsLikeTech.Converter.Engine.Music;
using SmellsLikeTech.Converter.Engine.Speech;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using SmellsLikeTech.Converter.Infrastructure.Logging;
using SmellsLikeTech.Converter.Infrastructure.Media;
using SmellsLikeTech.Converter.Infrastructure.Remote;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using Xunit;
using Xunit.Abstractions;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>O motor remoto (VPS ou Colab do cliente): regras de gasto, endereço, identidade e o caminho completo por SSH.</summary>
public sealed class RemoteMotorTests(ITestOutputHelper output)
{
    /// <summary>O ensaio com modelos leva minutos: o registro em arquivo mostra o andamento.</summary>
    private void Log(string text)
    {
        output.WriteLine(text);
        if (Environment.GetEnvironmentVariable("SLT_TESTE_REGISTRO") is { Length: > 0 } file) File.AppendAllText(file, $"{DateTime.Now:HH:mm:ss} {text}\n");
    }

    [Theory]
    [InlineData("203.0.113.10", null, 22, "root@203.0.113.10")]
    [InlineData("ubuntu@Meu-Servidor.example.com", "outro", 22, "ubuntu@meu-servidor.example.com")]
    [InlineData("ssh deploy@10.0.0.2:2222", null, 22, "deploy@10.0.0.2:2222")]
    [InlineData("servidor", "maria", 2200, "maria@servidor:2200")]
    public void Address_IsRead(string address, string? user, int port, string expected) =>
        Assert.Equal(expected, RemoteHost.Parse(address, user, port)?.ToString());

    [Theory]
    [InlineData("")]
    [InlineData("-oProxyCommand=calc")]
    [InlineData("host; rm -rf /")]
    [InlineData("a b")]
    [InlineData("-x@servidor")]
    [InlineData("root@servidor:99999")]
    [InlineData("root@servidor:porta")]
    [InlineData("$(id)@servidor")]
    public void Address_ThatCouldBecomeAnOption_IsRefused(string address) => Assert.Null(RemoteHost.Parse(address, null));

    [Fact]
    public void Usage_AndSessions_AreRead()
    {
        var now = DateTimeOffset.UtcNow;
        Assert.Equal(new ColabUsage(198.45, 1.96, 1, now), ColabBudget.ReadUsage("Current balance: 198.45 compute units\nUsage rate: 1.96/hr\nActive assignments: 1\n", now));
        Assert.Equal(12.5, ColabBudget.ReadUsage("Current balance: 12,5 compute units", now)!.Balance);
        Assert.Null(ColabBudget.ReadUsage("erro", now));
        var session = Assert.Single(ColabBudget.ReadSessions("[slt-converter-1a2b3c4d] m-s-abc | Hardware: T4 | Shape: Standard | Variant: GPU | Status: READY\nNo active sessions"));
        Assert.Equal(new ColabSession("slt-converter-1a2b3c4d", "m-s-abc", "T4", "Standard", "READY"), session);
        Assert.Equal("m***@example.com", ColabBudget.ReadMaskedEmail("Email: maria.silva@example.com\n"));
    }

    [Fact]
    public void Budget_StopsBeforeEachLimit()
    {
        var limits = new ColabLimits();
        var fine = new ColabMeter(100, 1.32, 1, TimeSpan.FromMinutes(30), TimeSpan.FromMinutes(1), 0);
        Assert.Null(ColabBudget.WhyStop(limits, fine));
        Assert.NotNull(ColabBudget.WhyStop(limits, fine with { Balance = 20.2 }));
        Assert.NotNull(ColabBudget.WhyStop(limits, fine with { Spent = 11.8 }));
        Assert.NotNull(ColabBudget.WhyStop(limits, fine with { Elapsed = TimeSpan.FromMinutes(120) }));
        Assert.NotNull(ColabBudget.WhyStop(limits, fine with { Idle = TimeSpan.FromMinutes(10) }));
        Assert.NotNull(ColabBudget.WhyStop(limits, fine with { Failures = 2 }));
        // Uma falha isolada de leitura não derruba o trabalho.
        Assert.Null(ColabBudget.WhyStop(limits, fine with { Balance = null, Failures = 1 }));
        Assert.Equal(0, ColabBudget.SpentBetween(10, 110));
        Assert.NotNull(ColabBudget.WhyNotStart(limits, 0, "T4"));
        Assert.NotNull(ColabBudget.WhyNotStart(limits, null, "T4"));
        Assert.NotNull(ColabBudget.WhyNotStart(limits, 20.1, "T4"));
        Assert.Null(ColabBudget.WhyNotStart(limits, 100, "T4"));
        Assert.Equal(120, ColabBudget.MinutesAvailable(limits, 1000, 1.32));
        // H100: o teto de 12 CCUs chega antes das duas horas.
        Assert.InRange(ColabBudget.MinutesAvailable(limits, 1000, 26.5), 20, 27.2);
        Assert.Equal(new ColabLimits { Reserve = 20, SessionCap = 0.5, MaxMinutes = 5, IdleMinutes = 2 }, new ColabLimits { Reserve = double.NaN, SessionCap = -1, MaxMinutes = 0, IdleMinutes = 0 }.Clamp());
    }

    [Fact]
    public void Scan_ShowsTheSameFingerprintAsOpenSsh()
    {
        var host = RemoteHost.Parse("203.0.113.10:2222", null)!;
        var found = RemoteSsh.ReadScan(host, "# comentário\n[203.0.113.10]:2222 ssh-rsa AAAA\n[203.0.113.10]:2222 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl\n")!;
        // Impressão conhecida: a chave ed25519 publicada pelo GitHub.
        Assert.Equal("SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU", found.Sha256);
        Assert.StartsWith("[203.0.113.10]:2222 ssh-ed25519 ", found.KnownHostsLine, StringComparison.Ordinal);
        Assert.Null(RemoteSsh.ReadScan(host, "nada"));
    }

    [Fact]
    public async Task Package_HasUnixLineEndings()
    {
        using var stream = new MemoryStream();
        await MotorPackage.WriteAsync(stream, [1, 2, 3], default);
        stream.Position = 0;
        await using var gzip = new System.IO.Compression.GZipStream(stream, System.IO.Compression.CompressionMode.Decompress);
        await using var tar = new System.Formats.Tar.TarReader(gzip);
        var names = new List<string>();
        while (await tar.GetNextEntryAsync() is { } entry)
        {
            names.Add(entry.Name);
            using var data = new MemoryStream();
            await entry.DataStream!.CopyToAsync(data);
            Assert.DoesNotContain((byte)'\r', data.ToArray());
        }
        Assert.Equal(["slt_motor.py", "instalar.sh", "uv"], names);
        Assert.Matches("^[0-9a-f]{16}$", MotorPackage.Version);
    }

    /// <summary>
    /// O caminho inteiro contra um servidor SSH de verdade: chave, identidade, envio, modelo e volta.
    /// SLT_TESTE_VPS = usuario@host:porta; SLT_TESTE_VPS_PASTA guarda a chave já autorizada;
    /// SLT_TESTE_VPS_ETAPA = apollo, roformer ou rock. Compara com o cálculo deste computador.
    /// </summary>
    [Fact]
    public void KeyFileProblem_IsNotBlamedOnTheServer()
    {
        // O ssh.exe reclama do arquivo e, em seguida, o servidor nega: a causa é o arquivo.
        const string error = "WARNING: UNPROTECTED PRIVATE KEY FILE!\nteste@vps: Permission denied (publickey).";
        Assert.Equal("remote_key", RemoteSsh.Explain(error, "VPS").Code);
        Assert.Equal("remote_busy", RemoteSsh.Explain("[colab] Already-active SSH session (HTTP 429): another `colab ssh` is connected.", "máquina do Colab").Code);
        Assert.Equal("remote_denied", RemoteSsh.Explain("teste@vps: Permission denied (publickey).", "VPS").Code);
    }

    [Fact]
    public async Task Remote_MatchesThisComputer()
    {
        var address = Environment.GetEnvironmentVariable("SLT_TESTE_VPS");
        if (string.IsNullOrEmpty(address)) return;
        var folder = Environment.GetEnvironmentVariable("SLT_TESTE_VPS_PASTA")!;
        var kind = Environment.GetEnvironmentVariable("SLT_TESTE_VPS_ETAPA") ?? "apollo";
        var models = Environment.GetEnvironmentVariable("SLT_TESTE_MODELOS")!;
        var work = Directory.CreateTempSubdirectory("slt motor remoto ").FullName;
        using var http = new HttpClient();
        await using var service = new RemoteMotorService(folder, () => http, Log);
        try
        {
            await service.SaveAsync(new RemoteSettings { Enabled = true, Host = address });
            await Assert.ThrowsAsync<ConversionException>(() => service.ConnectAsync(default));
            var identity = await service.ScanAsync(default);
            Log($"{identity.KeyType} {identity.Sha256}");
            service.Trust(identity);
            await service.ConnectAsync(default);
            Assert.True(service.Connected);

            var wav = Path.Combine(work, "música.wav");
            // 1,6 s: tons, ataques e ruído, com pico acima de 0 dBFS para exercitar o ganho do FLAC.
            WriteSong(wav, 1.6);
            var last = "";
            var progress = new Direct(p => { if (p.Stage != last) Log($"{p.Fraction:P0} {last = p.Stage}"); });
            MusicTools Tools(string name, IRemoteMotor? remote) => new(() => "ffmpeg", new ProcessRunner(), Path.Combine(work, name), models, remote: remote);
            var (here, there) = (Tools("local", null), Tools("remoto", service));
            var clock = System.Diagnostics.Stopwatch.StartNew();
            if (kind == "apollo")
            {
                var options = AudioRestoration.ReadOptions("{\"perfil\":\"lossy\",\"formato\":\"wav-32f\",\"ia\":true}");
                var remote = await there.RestoreAudioAsync(wav, Path.Combine(work, "r.wav"), options, progress, default);
                Log($"remoto {clock.Elapsed.TotalSeconds:0.0} s");
                Assert.Equal("VPS", remote.RemoteName);
                await here.RestoreAudioAsync(wav, Path.Combine(work, "l.wav"), options, null, default);
                Compare("apollo", Path.Combine(work, "l.wav"), Path.Combine(work, "r.wav"));
                return;
            }
            Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> Run(MusicTools tools, string name) => kind == "rock"
                ? tools.SeparateRockPrecisionAsync(wav, Path.Combine(work, name), 44100, progress, default, splitGuitar: true, useVocalDuet: true,
                    refineHighs: Environment.GetEnvironmentVariable("SLT_TESTE_VPS_REFINO") == "1")
                : tools.SeparateRoFormerAsync(wav, Path.Combine(work, name), 44100, progress, default);
            var separated = await Run(there, "r");
            Log($"remoto {clock.Elapsed.TotalSeconds:0.0} s");
            var local = await Run(here, "l");
            Assert.Equal(local.Select(s => s.Stem.Id), separated.Select(s => s.Stem.Id));
            foreach (var (l, r) in local.Zip(separated)) Compare(l.Stem.Id, l.Path, r.Path);
        }
        finally
        {
            await service.DisposeAsync();
            Directory.Delete(work, true);
        }
    }

    /// <summary>
    /// A transcrição inteira pela máquina remota: áudio extraído aqui, Whisper lá e SRT normalizado aqui, com cancelamento.
    /// SLT_TESTE_VPS_FALA = usuario@host:porta; SLT_TESTE_VPS_PASTA guarda a chave já autorizada.
    /// </summary>
    [Fact]
    public async Task Remote_TranscribesSpeech()
    {
        var address = Environment.GetEnvironmentVariable("SLT_TESTE_VPS_FALA");
        if (string.IsNullOrEmpty(address)) return;
        using var http = new HttpClient();
        await using var service = new RemoteMotorService(Environment.GetEnvironmentVariable("SLT_TESTE_VPS_PASTA")!, () => http, Log);
        await service.SaveAsync(new RemoteSettings { Enabled = true, Host = address });
        service.Trust(await service.ScanAsync(default));
        await TranscribeAsync(service, "tiny", repeats: 4);
    }

    private async Task TranscribeAsync(RemoteMotorService service, string model, int repeats = 0)
    {
        var root = Directory.CreateTempSubdirectory("slt fala remota ").FullName;
        try
        {
            var speech = Path.Combine(AppContext.BaseDirectory, "fala-ensaio.flac");
            var options = FfmpegOptions.Resolve("ffmpeg", "ffprobe", [], HardwareAcceleration.Cpu);
            var runner = new ProcessRunner();
            // Nenhum modelo neste computador: quem baixa é a máquina.
            var engine = new WhisperTranscriptionEngine(() => options, runner, new FfprobeInspector(() => options, runner),
                new WhisperModelCatalog(Path.Combine(root, "sem-modelos")), () => 240, new FileLog(new ConverterPaths(root)), service);
            async Task<string> Run(IProgress<JobProgress> progress, CancellationToken token, string? input = null)
            {
                using var workspace = JobWorkspace.Create(root, Guid.NewGuid());
                var job = new ConversionJob
                {
                    InputPath = input ?? speech, OutputDirectory = root,
                    Options = new TranscribeOptions { Model = model, Language = "pt", OutputFormat = "srt", Remote = true },
                };
                var result = await engine.ExecuteAsync(new EngineContext(job, workspace, progress), token);
                Assert.EndsWith(service.Name, result.Note);
                return await File.ReadAllTextAsync(result.OutputFiles[0], token);
            }
            var (last, highest) = ("", 0d);
            var clock = System.Diagnostics.Stopwatch.StartNew();
            var srt = await Run(new Steps(p =>
            {
                highest = Math.Max(highest, p.Percent ?? 0);
                if (p.Message is { } text && text != last) Log($"{p.Percent:P0} {last = text}");
            }), default);
            Log($"{clock.Elapsed.TotalSeconds:0.0} s\n{srt}");
            Assert.StartsWith("1", srt);
            Assert.Contains("legenda", srt, StringComparison.OrdinalIgnoreCase);
            Assert.InRange(srt.Split(" --> ").Length - 1, 1, 6);
            Assert.InRange(highest, 0.9, 1);

            using var stop = new CancellationTokenSource();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Run(new Steps(p => { if (p.Message?.Contains("abrindo", StringComparison.Ordinal) == true) stop.Cancel(); }), stop.Token));
            Log("cancelado no meio");
            // Depois de cancelar, a mesma conexão atende o próximo pedido.
            Assert.Contains("legenda", await Run(new Steps(_ => { }), default), StringComparison.OrdinalIgnoreCase);
            if (repeats == 0) return;
            var longer = Path.Combine(root, "longa.flac");
            using (var ffmpeg = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("ffmpeg",
                ["-v", "error", "-stream_loop", $"{repeats - 1}", "-i", speech, "-c:a", "flac", longer]) { CreateNoWindow = true, UseShellExecute = false })!)
                await ffmpeg.WaitForExitAsync();
            clock.Restart();
            var all = await Run(new Steps(_ => { }), default, longer);
            var last2 = all.Split('\n').Last(line => line.Contains(" --> "));
            Log($"{repeats} repetições em {clock.Elapsed.TotalSeconds:0.0} s, {all.Split(" --> ").Length - 1} trechos, último {last2.Trim()}");
            // Frase repetida faz o Whisper refazer cada trecho com outras temperaturas: o tempo só vale com fala variada.
            if (Environment.GetEnvironmentVariable("SLT_TESTE_FALA_LONGA") is { Length: > 0 } varied)
            {
                clock.Restart();
                var text = await Run(new Steps(_ => { }), default, varied);
                Log($"fala variada em {clock.Elapsed.TotalSeconds:0.0} s, {text.Split(" --> ").Length - 1} trechos\n{text}");
            }
            Assert.InRange(all.Split(" --> ").Length - 1, repeats, repeats * 6);
        }
        finally { Directory.Delete(root, true); }
    }

    private sealed class Steps(Action<JobProgress> show) : IProgress<JobProgress>
    {
        public void Report(JobProgress value) => show(value);
    }

    /// <summary>
    /// Só a transcrição numa T4 do Colab, com o maior modelo. Gasta CCUs: exige SLT_TESTE_COLAB=fala e a autorização do
    /// titular, com teto de 1 CCU e 20 minutos, e sempre desliga no fim.
    /// </summary>
    [Fact]
    public async Task Colab_TranscribesSpeech()
    {
        if (Environment.GetEnvironmentVariable("SLT_TESTE_COLAB") != "fala") return;
        using var http = new HttpClient();
        await using var service = new RemoteMotorService(Environment.GetEnvironmentVariable("SLT_TESTE_VPS_PASTA")!, () => http, Log);
        try
        {
            await service.SaveAsync(new RemoteSettings { Enabled = true, Kind = RemoteKind.Colab, Gpu = "T4", Limits = new ColabLimits { SessionCap = 1, MaxMinutes = 20, IdleMinutes = 5 } });
            await service.InstallColabAsync(default);
            Assert.Equal(ColabAccountState.SignedIn, service.Status.Colab.Account);
            var clock = System.Diagnostics.Stopwatch.StartNew();
            await service.StartColabAsync(default);
            Log($"ligada e preparada em {clock.Elapsed.TotalSeconds:0} s · {service.Status.Machine?.Label}");
            Assert.True(service.Status.Machine is { UsesGpu: true });
            await TranscribeAsync(service, "large", repeats: 4);
            var (machine, colab) = (service.Status.Machine!, service.Status.Colab);
            Log($"GPU {machine.Gpu} · {machine.GpuUse}% · {machine.GpuMemory}/{machine.GpuMemoryTotal} MiB");
            Log($"saldo {colab.Usage?.Balance} · taxa {colab.Rate} · gasto {colab.Lease.Spent:0.000} · outras máquinas {colab.OtherMachines}");
        }
        finally
        {
            for (var i = 0; i < 3 && service.Status.Colab.Lease.Open; i++) try { await service.StopColabAsync(); } catch (ConversionException e) { Log(e.Message); }
            Log($"máquina aberta no fim: {service.Status.Colab.Lease.Open}");
        }
    }

    /// <summary>
    /// Gasta CCUs da conta conectada: só com SLT_TESTE_COLAB=1 e a autorização do titular, com teto de 1 CCU e 30 minutos.
    /// Liga uma T4, separa e restaura, confere a leitura da máquina e do saldo e sempre desliga no fim.
    /// </summary>
    [Fact]
    public async Task Colab_RealMachine()
    {
        if (Environment.GetEnvironmentVariable("SLT_TESTE_COLAB") != "1") return;
        var folder = Environment.GetEnvironmentVariable("SLT_TESTE_VPS_PASTA")!;
        var models = Environment.GetEnvironmentVariable("SLT_TESTE_MODELOS")!;
        var work = Directory.CreateTempSubdirectory("slt motor colab ").FullName;
        using var http = new HttpClient();
        await using var service = new RemoteMotorService(folder, () => http, Log);
        MusicTools Tools(string name, IRemoteMotor? remote) => new(() => "ffmpeg", new ProcessRunner(), Path.Combine(work, name), models, remote: remote);
        var last = "";
        var progress = new Direct(p => { if (p.Stage != last) Log($"{p.Fraction:P0} {last = p.Stage}"); });
        var options = AudioRestoration.ReadOptions("{\"perfil\":\"lossy\",\"formato\":\"wav-32f\",\"ia\":true}");
        var (small, song) = (Path.Combine(work, "curto.wav"), Path.Combine(work, "longo.wav"));
        WriteSong(small, 1.6);
        WriteSong(song, 180);
        try
        {
            await service.SaveAsync(new RemoteSettings { Enabled = true, Kind = RemoteKind.Colab, Gpu = "T4", Limits = new ColabLimits { SessionCap = 1, MaxMinutes = 30, IdleMinutes = 5 } });
            var clock = System.Diagnostics.Stopwatch.StartNew();
            await service.StartColabAsync(default);
            Log($"ligada e preparada em {clock.Elapsed.TotalSeconds:0} s · {service.Status.Message}");
            Assert.True(service.Connected);

            var there = Tools("remoto", service);
            await there.RestoreAudioAsync(small, Path.Combine(work, "r.wav"), options, progress, default);
            var separated = await there.SeparateRockPrecisionAsync(small, Path.Combine(work, "r"), 44100, progress, default, splitGuitar: true, useVocalDuet: true, refineHighs: false);

            clock.Restart();
            await there.SeparateRoFormerAsync(song, Path.Combine(work, "l3"), 44100, progress, default);
            Log($"3 min de áudio no RoFormer: {clock.Elapsed.TotalSeconds:0.0} s");
            var machine = service.Status.Machine!;
            Log($"GPU {machine.Gpu} · {machine.GpuUse}% · {machine.GpuMemory}/{machine.GpuMemoryTotal} MiB · {machine.GpuTemperature} °C");
            Assert.True(machine.UsesGpu);

            using (var stop = new CancellationTokenSource(TimeSpan.FromSeconds(12)))
                await Assert.ThrowsAnyAsync<OperationCanceledException>(() => there.SeparateRoFormerAsync(song, Path.Combine(work, "c"), 44100, null, stop.Token));
            Log("cancelado no meio");
            clock.Restart();
            await there.RestoreAudioAsync(song, Path.Combine(work, "r3.wav"), options, progress, default);
            Log($"3 min de áudio no Apollo: {clock.Elapsed.TotalSeconds:0.0} s");
            var colab = service.Status.Colab;
            Log($"saldo {colab.Usage?.Balance} · taxa {colab.Rate} · gasto {colab.Lease.Spent:0.000} · outras máquinas {colab.OtherMachines}");
            await service.StopColabAsync();
            Assert.False(service.Status.Colab.Lease.Open);

            // A conta deste computador só depois de desligar, para não gastar à toa.
            var here = Tools("local", null);
            await here.RestoreAudioAsync(small, Path.Combine(work, "l.wav"), options, null, default);
            Compare("apollo", Path.Combine(work, "l.wav"), Path.Combine(work, "r.wav"), 2e-3);
            var local = await here.SeparateRockPrecisionAsync(small, Path.Combine(work, "l"), 44100, null, default, splitGuitar: true, useVocalDuet: true, refineHighs: false);
            foreach (var (l, r) in local.Zip(separated)) Compare(l.Stem.Id, l.Path, r.Path, 2e-3);
        }
        finally
        {
            for (var i = 0; i < 3 && service.Status.Colab.Lease.Open; i++) try { await service.StopColabAsync(); } catch (ConversionException e) { Log(e.Message); }
            Log($"máquina aberta no fim: {service.Status.Colab.Lease.Open}");
            await service.DisposeAsync();
            Directory.Delete(work, true);
        }
    }

    private static void WriteSong(string path, double seconds)
    {
        var random = new Random(7);
        using var writer = new StreamingWavWriter(path, 2, 44100);
        var frames = (int)(seconds * 44100);
        float[][] pcm = [new float[frames], new float[frames]];
        for (var i = 0; i < frames; i++)
        {
            var t = i / 44100.0;
            var hit = Math.Exp(-(t % 0.4) * 30);
            pcm[0][i] = (float)(0.6 * Math.Sin(2 * Math.PI * 110 * t) + 0.3 * Math.Sin(2 * Math.PI * 660 * t) + 0.8 * hit * (random.NextDouble() - 0.5));
            pcm[1][i] = (float)(0.5 * Math.Sin(2 * Math.PI * 110 * t) + 0.4 * Math.Sin(2 * Math.PI * 880 * t) + 0.7 * hit * (random.NextDouble() - 0.5));
        }
        writer.Write(pcm, 0, frames);
    }

    /// <summary>Fechar de novo um canal já fechado escondia o erro da conexão e impedia a nova tentativa.</summary>
    [Fact]
    public async Task Channel_ClosesTwiceWithoutHidingTheError()
    {
        var link = RemoteChannel.Open(RemoteTools.Start("cmd.exe", ["/c", "exit 0"]));
        await link.DisposeAsync();
        await link.DisposeAsync();
    }

    private sealed class Direct(Action<(string Stage, double Fraction)> report) : IProgress<(string Stage, double Fraction)>
    {
        public void Report((string Stage, double Fraction) value) => report(value);
    }

    private void Compare(string name, string local, string remote, double limit = 5e-4)
    {
        using var a = new MappedWavSource(local);
        using var b = new MappedWavSource(remote);
        Assert.Equal(a.Frames, b.Frames);
        float[] x = new float[a.Frames], y = new float[a.Frames];
        double worst = 0, peak = 0, error = 0, energy = 0;
        for (var c = 0; c < 2; c++)
        {
            a.Copy(c, 0, x.Length, x);
            b.Copy(c, 0, y.Length, y);
            for (var i = 0; i < x.Length; i++) { worst = Math.Max(worst, Math.Abs(x[i] - y[i])); peak = Math.Max(peak, Math.Abs(x[i])); error += Math.Pow(x[i] - y[i], 2); energy += (double)x[i] * x[i]; }
        }
        Log($"{name}: maior diferença {worst:E2}, pico {peak:F3}, erro RMS {10 * Math.Log10(error / x.Length / 2 + 1e-20):F1} dBFS, sinal {10 * Math.Log10(energy / x.Length / 2 + 1e-20):F1} dBFS");
        Assert.True(worst < limit, $"{name}: {worst:E2}");
    }
}
