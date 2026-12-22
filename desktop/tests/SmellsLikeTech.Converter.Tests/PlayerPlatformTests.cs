using System.Diagnostics;
using System.Net;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using System.Xml.Linq;
using SmellsLikeTech.Converter.Bridge;
using SmellsLikeTech.Converter.Bridge.Hosting;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using Windows.Media.Core;
using Windows.Media.Playback;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerPlatformTests
{
    private static string RepoRoot()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !File.Exists(Path.Combine(dir.FullName, "package.json")))
            dir = dir.Parent;
        return dir?.FullName ?? throw new InvalidOperationException("Raiz do repositório não encontrada.");
    }

    [Fact]
    public void TodosOsPresetsDeTemaCumpremContrasteWcagAa()
    {
        foreach (var (id, _) in PlayerThemePresets.All)
        {
            var theme = PlayerThemePresets.FromPreset(id);
            var palette = PlayerThemePresets.DerivePalette(theme);

            var fgRatio = PlayerThemePresets.ContrastRatio(palette.Foreground, palette.Background);
            var surfaceRatio = PlayerThemePresets.ContrastRatio(palette.Foreground, palette.Surface);
            var accentRatio = PlayerThemePresets.ContrastRatio(palette.AccentForeground, palette.Accent);

            Assert.True(fgRatio >= 4.5, $"Preset {id}: fg/bg {fgRatio:F2} < 4.5");
            Assert.True(surfaceRatio >= 4.5, $"Preset {id}: fg/surface {surfaceRatio:F2} < 4.5");
            Assert.True(accentRatio >= 4.5, $"Preset {id}: accentFg/accent {accentRatio:F2} < 4.5");
        }
    }

    [Fact]
    public void TemaRejeitaCssArbitrarioESerializaComIdaEVolta()
    {
        var hostile = new PlayerThemeConfig
        {
            Preset = PlayerThemePresets.Custom,
            Accent = "red; background:url(javascript:alert(1))",
            Background = "not-a-color",
            BorderStyle = "invalid",
            Radius = 999,
            Density = "unknown",
            Opacity = 0.01,
            ControlSize = "huge",
        };
        var normalized = PlayerThemePresets.Normalize(hostile);
        Assert.Equal("#ffad56", normalized.Accent);
        Assert.Equal("#18181f", normalized.Background);
        Assert.Equal(24, normalized.Radius);
        Assert.Equal(0.5, normalized.Opacity);

        var tempDir = Path.Combine(Path.GetTempPath(), $"slt-theme-{Guid.NewGuid():N}");
        var path = Path.Combine(tempDir, "player-theme.json");
        try
        {
            var custom = PlayerThemePresets.FromPreset(PlayerThemePresets.Custom) with
            {
                Accent = "#00cc88",
                Background = "#101418",
                BorderStyle = "soft",
                Radius = 18,
                Density = "comfortable",
                Opacity = 0.85,
                ControlSize = "large",
            };
            PlayerThemePresets.SaveToFile(path, custom);
            var reloaded = PlayerThemePresets.LoadFromFile(path);
            Assert.Equal(custom, reloaded);

            var reset = PlayerThemePresets.ResetFile(path);
            Assert.Equal(PlayerThemePresets.SltClassic, reset.Preset);
            Assert.False(File.Exists(path));
        }
        finally
        {
            if (Directory.Exists(tempDir)) Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void AtalhosNaoInterceptamDigitacaoEPersistemEmDisco()
    {
        var shortcuts = new PlayerShortcutBindings();
        Assert.Equal(PlayerShortcutAction.PlayPause, shortcuts.Match("Space", isTyping: false));
        Assert.Null(shortcuts.Match("Space", isTyping: true));
        Assert.Null(shortcuts.Match("F", isTyping: true));
        Assert.Null(shortcuts.Match("M", isTyping: true));
        Assert.Null(shortcuts.Match("J", isTyping: true));
        Assert.Null(shortcuts.Match("K", isTyping: true));
        Assert.Null(shortcuts.Match("L", isTyping: true));
        Assert.Equal(PlayerShortcutAction.SaveText, shortcuts.Match("Ctrl+S", isTyping: true));
        Assert.Equal(PlayerShortcutAction.Escape, shortcuts.Match("Escape", isTyping: true));

        var custom = shortcuts.With(PlayerShortcutAction.Mute, "Ctrl+M");
        Assert.Equal(PlayerShortcutAction.Mute, custom.Match("Ctrl+M", isTyping: false));

        var tempDir = Path.Combine(Path.GetTempPath(), $"slt-keys-{Guid.NewGuid():N}");
        var path = Path.Combine(tempDir, "player-shortcuts.json");
        try
        {
            PlayerShortcutBindings.SaveToFile(path, custom);
            var loaded = PlayerShortcutBindings.LoadFromFile(path);
            Assert.Equal("Ctrl+M", loaded.Get(PlayerShortcutAction.Mute));
            Assert.Equal("Space", loaded.Get(PlayerShortcutAction.PlayPause));

            var restored = PlayerShortcutBindings.ResetFile(path);
            Assert.Equal("M", restored.Get(PlayerShortcutAction.Mute));
        }
        finally
        {
            if (Directory.Exists(tempDir)) Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void SessaoRestauravelGuardaFilaPosicaoEFiltraCaminhosInvalidos()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), $"slt-session-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        var fileA = Path.Combine(tempDir, "clipe a.mp4");
        var fileB = Path.Combine(tempDir, "faixa b.wav");
        var deleted = Path.Combine(tempDir, "removido.txt");
        File.WriteAllText(fileA, "a");
        File.WriteAllText(fileB, "b");
        File.WriteAllText(deleted, "c");

        try
        {
            var store = new PlayerSessionStore(tempDir);
            store.Save(PlayerStateFile.Default() with
            {
                Preferences = new PlayerPreferences(Volume: 0.75, Tempo: 1.5),
                Session = new PlayerSessionSnapshot(
                    [fileA, fileB, deleted, @"\\.\PhysicalDrive0", @"C:\teste.txt:ads", "relativo.mp3"],
                    [], 1, 42_500_000, new Dictionary<string, string>(), null, 0)
            });
            File.Delete(deleted);

            var restored = store.Load();
            Assert.Equal([fileA, fileB], restored.Session.LocalQueuePaths.Where(File.Exists));
            Assert.Equal(3, restored.Session.LocalQueuePaths.Count);
            Assert.Equal(fileB, restored.Session.LocalQueuePaths[restored.Session.ActiveIndex]);
            Assert.Equal(42_500_000, restored.Session.PositionUs);
            Assert.Equal(0.75, restored.Preferences.Volume);
            Assert.Equal(1.5, restored.Preferences.Tempo);

            store.Save(PlayerStateFile.Default());
            Assert.Empty(store.Load().Session.LocalQueuePaths);
        }
        finally
        {
            if (Directory.Exists(tempDir)) Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void AuditoriaNaoInterativaDeAutomacaoNosXamlDoPlayer()
    {
        var root = RepoRoot();
        var xamlFiles = new[]
        {
            Path.Combine(root, "desktop", "src", "SmellsLikeTech.Converter.Desktop", "Pages", "PlayerPage.xaml"),
            Path.Combine(root, "desktop", "src", "SmellsLikeTech.Converter.Desktop", "Controls", "PlayerThemePanel.xaml"),
        };

        var interactiveTypes = new HashSet<string>(StringComparer.Ordinal)
        {
            "Button", "ToggleButton", "CheckBox", "ComboBox", "TextBox", "NumberBox", "Slider", "ListView", "Expander",
        };
        var missingNames = new List<string>();

        foreach (var file in xamlFiles)
        {
            var doc = XDocument.Load(file);
            foreach (var grid in doc.Descendants().Where(el => el.Name.LocalName == "Grid"))
            {
                var rows = grid.Elements().FirstOrDefault(el => el.Name.LocalName == "Grid.RowDefinitions");
                if (rows is null) continue;
                foreach (var child in grid.Elements())
                    if (int.TryParse(child.Attribute("Grid.Row")?.Value, out var row))
                        Assert.InRange(row, 0, rows.Elements().Count() - 1);
            }
            foreach (var el in doc.Descendants())
            {
                if (!interactiveTypes.Contains(el.Name.LocalName)) continue;
                var hasAccessibleLabel = el.Attributes().Any(a =>
                    a.Name.LocalName is "AutomationProperties.Name" or "Content" or "Header" or "PlaceholderText"
                    && !string.IsNullOrWhiteSpace(a.Value));
                if (!hasAccessibleLabel)
                {
                    var name = el.Attributes().FirstOrDefault(a => a.Name.LocalName == "Name")?.Value ?? "(sem x:Name)";
                    missingNames.Add($"{Path.GetFileName(file)}:{el.Name.LocalName}:{name}");
                }
            }
        }

        Assert.Empty(missingNames);
    }

    [Fact]
    public async Task PonteAnunciaCapacidadesDoPlayerEValidaPareamentoEAutorizacao()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), $"slt-bridge-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        var authorizedFile = Path.Combine(tempDir, "amostra.txt");
        await File.WriteAllTextAsync(authorizedFile, "conteudo-autorizado-slt-player", Encoding.UTF8);

        var origin = "http://127.0.0.1:4372";
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(30));

        try
        {
            await using var services = await AppServices.StartAsync(initialPaths: new ConverterPaths(tempDir), cancellationToken: cts.Token);
            var options = new BridgeOptions { Port = 0, AllowedOrigins = new HashSet<string>(StringComparer.Ordinal) { origin } };
            await using var server = new BridgeServer(services, options, null!);
            await server.IniciarAsync(cts.Token);

            using var http = new HttpClient { BaseAddress = server.Endereco };

            // 1. Sem pareamento: /v1/ola indica pareamento necessário e não vaza capacidades internas.
            using (var req = new HttpRequestMessage(HttpMethod.Get, "/v1/ola"))
            {
                req.Headers.Add("Origin", origin);
                using var res = await http.SendAsync(req, cts.Token);
                Assert.Equal(HttpStatusCode.OK, res.StatusCode);
                var doc = JsonDocument.Parse(await res.Content.ReadAsStringAsync(cts.Token));
                Assert.True(doc.RootElement.GetProperty("pareamentoNecessario").GetBoolean());
            }

            // 2. Código inválido é recusado (403).
            using (var badPair = new HttpRequestMessage(HttpMethod.Post, "/v1/parear"))
            {
                badPair.Headers.Add("Origin", origin);
                badPair.Headers.Add("X-Smells-Like-Tech", "1");
                badPair.Content = JsonContent.Create(new { codigo = "INVALIDO" });
                using var res = await http.SendAsync(badPair, cts.Token);
                Assert.Equal(HttpStatusCode.Forbidden, res.StatusCode);
            }

            // 3. Pareamento válido devolve sessão e /v1/ola anuncia player.disponivel e comandos.
            var code = server.NovoCodigoDePareamento();
            string sessionToken;
            using (var pair = new HttpRequestMessage(HttpMethod.Post, "/v1/parear"))
            {
                pair.Headers.Add("Origin", origin);
                pair.Headers.Add("X-Smells-Like-Tech", "1");
                pair.Content = JsonContent.Create(new { codigo = code });
                using var res = await http.SendAsync(pair, cts.Token);
                Assert.Equal(HttpStatusCode.OK, res.StatusCode);
                var doc = JsonDocument.Parse(await res.Content.ReadAsStringAsync(cts.Token));
                sessionToken = doc.RootElement.GetProperty("sessao").GetString()!;
                Assert.False(string.IsNullOrWhiteSpace(sessionToken));
            }

            using (var hello = new HttpRequestMessage(HttpMethod.Get, "/v1/ola"))
            {
                hello.Headers.Add("Origin", origin);
                hello.Headers.Add("X-SLT-Pareamento", sessionToken);
                using var res = await http.SendAsync(hello, cts.Token);
                Assert.Equal(HttpStatusCode.OK, res.StatusCode);
                var doc = JsonDocument.Parse(await res.Content.ReadAsStringAsync(cts.Token));
                var playerCaps = doc.RootElement.GetProperty("player");
                Assert.True(playerCaps.GetProperty("disponivel").GetBoolean());
                Assert.Equal(BridgeServer.LimiteLeituraPlayerBytes, playerCaps.GetProperty("tamanhoMaximoBytes").GetInt64());
                var cmds = playerCaps.GetProperty("comandos").EnumerateArray().Select(e => e.GetString()).ToArray();
                Assert.Contains("openAuthorizedAsset", cmds);
                Assert.Contains("handoff", cmds);
                Assert.Contains("status", cmds);
            }

            // 4. Ficha inexistente é recusada (403).
            using (var badAsset = new HttpRequestMessage(HttpMethod.Get, "/v1/player/autorizado/ficha-falsa"))
            {
                badAsset.Headers.Add("Origin", origin);
                badAsset.Headers.Add("X-SLT-Pareamento", sessionToken);
                using var res = await http.SendAsync(badAsset, cts.Token);
                Assert.Equal(HttpStatusCode.Forbidden, res.StatusCode);
            }

            // 5. Ficha emitida para esta sessão devolve exatamente o arquivo autorizado.
            var token = server.AutorizarArquivoLocal(authorizedFile, sessionToken);
            using (var okAsset = new HttpRequestMessage(HttpMethod.Get, $"/v1/player/autorizado/{token}"))
            {
                okAsset.Headers.Add("Origin", origin);
                okAsset.Headers.Add("X-SLT-Pareamento", sessionToken);
                using var res = await http.SendAsync(okAsset, cts.Token);
                Assert.Equal(HttpStatusCode.OK, res.StatusCode);
                Assert.Equal("conteudo-autorizado-slt-player", await res.Content.ReadAsStringAsync(cts.Token));
            }

            // 6. Origem não autorizada é recusada (403).
            using (var evil = new HttpRequestMessage(HttpMethod.Get, $"/v1/player/autorizado/{token}"))
            {
                evil.Headers.Add("Origin", "https://exemplo-nao-autorizado.invalid");
                evil.Headers.Add("X-SLT-Pareamento", sessionToken);
                using var res = await http.SendAsync(evil, cts.Token);
                Assert.Equal(HttpStatusCode.Forbidden, res.StatusCode);
            }
        }
        finally
        {
            try { if (Directory.Exists(tempDir)) Directory.Delete(tempDir, recursive: true); }
            catch (IOException) { }
        }
    }

    [Fact]
    public async Task P01_EquivalenciaMediaFoundationWindows()
    {
        var root = RepoRoot();
        var query = new CodecQuery();
        var videoDecoders = await query.FindAllAsync(CodecKind.Video, CodecCategory.Decoder, string.Empty);
        var audioDecoders = await query.FindAllAsync(CodecKind.Audio, CodecCategory.Decoder, string.Empty);

        Assert.NotEmpty(audioDecoders);

        var videoInfo = videoDecoders.Select(c => new
        {
            nome = c.DisplayName,
            subtipos = c.Subtypes.ToArray(),
            confiavel = c.IsTrusted,
            hardwareProvavel = c.DisplayName.Contains("Hardware", StringComparison.OrdinalIgnoreCase)
                || c.DisplayName.Contains("NVIDIA", StringComparison.OrdinalIgnoreCase)
                || c.DisplayName.Contains("Intel", StringComparison.OrdinalIgnoreCase)
                || c.DisplayName.Contains("AMD", StringComparison.OrdinalIgnoreCase)
                || c.DisplayName.Contains("Direct3D", StringComparison.OrdinalIgnoreCase)
                || c.DisplayName.Contains("DXVA", StringComparison.OrdinalIgnoreCase),
        }).ToArray();

        var audioInfo = audioDecoders.Select(c => new
        {
            nome = c.DisplayName,
            subtipos = c.Subtypes.ToArray(),
            confiavel = c.IsTrusted,
        }).ToArray();

        static double Percentil(List<double> sorted, double p)
        {
            if (sorted.Count == 0) return 0;
            var idx = (int)Math.Ceiling(p * sorted.Count) - 1;
            return sorted[Math.Clamp(idx, 0, sorted.Count - 1)];
        }

        async Task<(double OpenMs, double SeekMs)> MedirCicloAsync(string filePath, TimeSpan seekTo, bool isVideo)
        {
            var swOpen = Stopwatch.StartNew();
            var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            using var source = MediaSource.CreateFromUri(new Uri(filePath));
            using var player = new MediaPlayer { AutoPlay = false, IsMuted = true, IsVideoFrameServerEnabled = isVideo };
            player.CommandManager.IsEnabled = false;
            player.MediaOpened += (_, _) => opened.TrySetResult();
            player.MediaFailed += (_, problem) => opened.TrySetException(new InvalidDataException(problem.Error.ToString()));
            player.Source = new MediaPlaybackItem(source);
            await opened.Task.WaitAsync(TimeSpan.FromSeconds(10));
            swOpen.Stop();

            var swSeek = Stopwatch.StartNew();
            var sought = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            player.PlaybackSession.SeekCompleted += (_, _) => sought.TrySetResult();
            player.PlaybackSession.Position = seekTo;
            await sought.Task.WaitAsync(TimeSpan.FromSeconds(5));
            swSeek.Stop();

            player.Source = null;
            return (swOpen.Elapsed.TotalMilliseconds, swSeek.Elapsed.TotalMilliseconds);
        }

        var audioPath = Path.Combine(AppContext.BaseDirectory, "two-audio-tracks.m4a");
        var videoPath = Path.Combine(root, "android", "app", "src", "androidTest", "assets", "video-com-audio.mp4");
        if (!File.Exists(videoPath)) videoPath = Path.Combine(root, "fixtures", "player", "subtitles", "mov-text.mp4");
        Assert.True(File.Exists(audioPath));
        Assert.True(File.Exists(videoPath));

        // Warm-up
        _ = await MedirCicloAsync(audioPath, TimeSpan.FromMilliseconds(500), isVideo: false);
        _ = await MedirCicloAsync(videoPath, TimeSpan.FromMilliseconds(300), isVideo: true);

        GC.Collect();
        GC.WaitForPendingFinalizers();
        GC.Collect();
        var proc = Process.GetCurrentProcess();
        var memAntes = proc.PrivateMemorySize64;
        var cpuAntes = proc.TotalProcessorTime;

        var audioOpen = new List<double>();
        var audioSeek = new List<double>();
        var videoOpen = new List<double>();
        var videoSeek = new List<double>();

        for (var i = 0; i < 20; i++)
        {
            var (ao, asMs) = await MedirCicloAsync(audioPath, TimeSpan.FromMilliseconds(500 + (i % 4) * 200), isVideo: false);
            audioOpen.Add(ao);
            audioSeek.Add(asMs);
            var (vo, vsMs) = await MedirCicloAsync(videoPath, TimeSpan.FromMilliseconds(200 + (i % 3) * 150), isVideo: true);
            videoOpen.Add(vo);
            videoSeek.Add(vsMs);
        }

        GC.Collect();
        GC.WaitForPendingFinalizers();
        GC.Collect();
        proc.Refresh();
        var memDepois = proc.PrivateMemorySize64;
        var cpuMs = (proc.TotalProcessorTime - cpuAntes).TotalMilliseconds;

        audioOpen.Sort();
        audioSeek.Sort();
        videoOpen.Sort();
        videoSeek.Sort();

        Assert.True(Percentil(audioOpen, 0.95) < 1500, $"P95 abertura áudio alto: {Percentil(audioOpen, 0.95):F1} ms");
        Assert.True(Percentil(videoOpen, 0.95) < 1500, $"P95 abertura vídeo alto: {Percentil(videoOpen, 0.95):F1} ms");
        Assert.True(Percentil(audioSeek, 0.95) < 500, $"P95 seek áudio alto: {Percentil(audioSeek, 0.95):F1} ms");
        Assert.True(Percentil(videoSeek, 0.95) < 500, $"P95 seek vídeo alto: {Percentil(videoSeek, 0.95):F1} ms");

        var outPath = Path.Combine(root, "build", "player", "gemini-p01-windows.json");
        Directory.CreateDirectory(Path.GetDirectoryName(outPath)!);
        var payload = new
        {
            plataforma = Environment.OSVersion.VersionString,
            arquitetura = System.Runtime.InteropServices.RuntimeInformation.OSArchitecture.ToString(),
            processadores = Environment.ProcessorCount,
            ciclosPorFixture = 20,
            audioM4a = new
            {
                aberturaP50Ms = Math.Round(Percentil(audioOpen, 0.50), 2),
                aberturaP95Ms = Math.Round(Percentil(audioOpen, 0.95), 2),
                seekP50Ms = Math.Round(Percentil(audioSeek, 0.50), 2),
                seekP95Ms = Math.Round(Percentil(audioSeek, 0.95), 2),
            },
            videoMp4H264 = new
            {
                fixture = Path.GetFileName(videoPath),
                aberturaP50Ms = Math.Round(Percentil(videoOpen, 0.50), 2),
                aberturaP95Ms = Math.Round(Percentil(videoOpen, 0.95), 2),
                seekP50Ms = Math.Round(Percentil(videoSeek, 0.50), 2),
                seekP95Ms = Math.Round(Percentil(videoSeek, 0.95), 2),
            },
            memoriaPrivadaAntesBytes = memAntes,
            memoriaPrivadaDepoisBytes = memDepois,
            deltaMemoriaBytes = memDepois - memAntes,
            cpuTotalCiclosMs = Math.Round(cpuMs, 2),
            decodificadoresVideoTotal = videoInfo.Length,
            decodificadoresVideoHardware = videoInfo.Count(v => v.hardwareProvavel),
            decodificadoresAudioTotal = audioInfo.Length,
            decodificadoresVideo = videoInfo,
            decodificadoresAudio = audioInfo,
        };
        await File.WriteAllTextAsync(outPath, JsonSerializer.Serialize(payload, new JsonSerializerOptions { WriteIndented = true }));
    }
}
