using System.Text;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core.CloudSync;
using SmellsLikeTech.Converter.Infrastructure.CloudSync;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class CloudSyncTests
{
    private static string FindRepoRoot()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null)
        {
            if (File.Exists(Path.Combine(dir.FullName, "packages", "cloud-sync-contracts", "fixtures", "golden-v1.json")))
                return dir.FullName;
            dir = dir.Parent;
        }
        throw new DirectoryNotFoundException("Não foi possível localizar golden-v1.json no repositório.");
    }

    [Fact]
    public void CanonicalJson_And_GoldenBackup_Interoperate_BitForBit_With_Web()
    {
        var goldenPath = Path.Combine(FindRepoRoot(), "packages", "cloud-sync-contracts", "fixtures", "golden-v1.json");
        var golden = JsonNode.Parse(File.ReadAllText(goldenPath))!.AsObject();

        // 1. Canonicalização RFC 8785 + SHA-256 idênticos ao Node/Web
        var input = golden["canonicalTest"]!["input"];
        var expectedJson = golden["canonicalTest"]!["expectedJson"]!.GetValue<string>();
        var expectedSha = golden["canonicalTest"]!["expectedSha256"]!.GetValue<string>();
        var actualJson = CanonicalJson.Serialize(input);
        Assert.Equal(expectedJson, actualJson);
        Assert.Equal(expectedSha, CanonicalJson.Sha256Hex(actualJson));

        var manifest = golden["manifestTest"]!["manifest"];
        var actualManifestJson = CanonicalJson.Serialize(manifest);
        Assert.Equal(golden["manifestTest"]!["expectedCanonicalJson"]!.GetValue<string>(), actualManifestJson);
        Assert.Equal(golden["manifestTest"]!["expectedSha256"]!.GetValue<string>(), CanonicalJson.Sha256Hex(actualManifestJson));

        // 2. Backup portátil .sltbackup plain gerado pelo Node/Web abre e verifica no .NET 10
        var plainBytes = Convert.FromBase64String(golden["backupPlainBase64"]!.GetValue<string>());
        var plainRes = PortableBackupCodec.ReadAndVerify(plainBytes);
        Assert.Equal(golden["backupPlainManifestSha256"]!.GetValue<string>(), plainRes.ManifestSha256);
        Assert.Equal(1, plainRes.Report.ProjectsCount);
        Assert.Equal(2, plainRes.Report.AssetsCount);

        // 3. Backup portátil .sltbackup criptografado (AES-256-GCM + PBKDF2-HMAC-SHA256) gerado pelo Node/Web abre no .NET 10
        var encBytes = Convert.FromBase64String(golden["backupEncryptedBase64"]!.GetValue<string>());
        var pwd = golden["backupEncryptedPassword"]!.GetValue<string>();
        var encRes = PortableBackupCodec.ReadAndVerify(encBytes, pwd);
        Assert.Equal(golden["backupEncryptedManifestSha256"]!.GetValue<string>(), encRes.ManifestSha256);
        Assert.True(encRes.Report.Encrypted);

        // 4. Senha incorreta e adulteração de byte devem ser rejeitadas
        var wrongEx = Assert.Throws<PortableBackupException>(() => PortableBackupCodec.ReadAndVerify(encBytes, "senha-errada"));
        Assert.Equal("BACKUP_WRONG_PASSWORD", wrongEx.Code);

        var tampered = (byte[])encBytes.Clone();
        tampered[tampered.Length / 2] ^= 0x01;
        Assert.ThrowsAny<Exception>(() => PortableBackupCodec.ReadAndVerify(tampered, pwd));
    }

    [Fact]
    public void WindowsService_LocalFirst_Trash90Days_Dpapi_And_BackupRoundTrip()
    {
        var tempRoot = Path.Combine(Path.GetTempPath(), $"slt-cs-test-{Guid.NewGuid():N}");
        try
        {
            // DPAPI protege e recupera dados por usuário Windows
            var secret = Encoding.UTF8.GetBytes("slt-session-token-test-123456");
            var wrapped = WindowsDpapiVault.Protect(secret);
            Assert.NotEqual(secret, wrapped);
            Assert.Equal(secret, WindowsDpapiVault.Unprotect(wrapped));

            // Configurações sensíveis/locais jamais são sincronizáveis
            Assert.True(CloudSyncConstants.IsSettingSyncable("ui.language"));
            Assert.False(CloudSyncConstants.IsSettingSyncable("license.key"));
            Assert.False(CloudSyncConstants.IsSettingSyncable("path.outputDirectory"));
            Assert.False(CloudSyncConstants.IsSettingSyncable("auth.token"));

            // Salva projeto local no Windows (Estúdio Musical) com stem sintético
            var svc = new WindowsCloudSyncService(tempRoot);
            var stem = Encoding.UTF8.GetBytes("RIFF-synthetic-wav-stem-windows");
            var state = new JsonObject { ["bpm"] = 132, ["tracks"] = new JsonArray("drums", "guitar") };
            var manifest = svc.SaveProjectLocal("music-studio", "Ensaio Windows", state, [("drums", "audio/wav", stem, "drums.wav")]);

            var projects = svc.ListProjects();
            Assert.Single(projects);
            Assert.Equal("localOnly", projects[0].SyncState);

            // Exporta backup criptografado sem conta Google e verifica/importa em outra pasta limpa
            var backupPath = Path.Combine(tempRoot, "win-export.sltbackup");
            var (_, sha, count) = svc.ExportPortableBackupToFile(backupPath, "full", "win-secret-2026!");
            Assert.Equal(1, count);
            Assert.Equal(64, sha.Length);

            var secondRoot = Path.Combine(tempRoot, "clean-reinstall");
            var svc2 = new WindowsCloudSyncService(secondRoot);
            var report = svc2.VerifyBackupFile(backupPath, "win-secret-2026!");
            Assert.True(report.Encrypted);
            Assert.Equal(1, report.ProjectsCount);
            Assert.Equal(1, svc2.ImportPortableBackupFile(backupPath, "win-secret-2026!"));

            // Lixeira 90 dias: mover, restaurar, mover novamente e purgar
            svc.MoveToTrash(manifest.ProjectId);
            var trash = svc.ListTrash();
            Assert.Single(trash);
            Assert.Equal(CloudSyncConstants.TrashRetentionMs, trash[0].PurgeAfterMs - trash[0].DeletedAtMs);

            svc.RestoreFromTrash([manifest.ProjectId]);
            Assert.Empty(svc.ListTrash());
            Assert.Single(svc.ListProjects(), p => p.Lifecycle == "ACTIVE");

            svc.MoveToTrash(manifest.ProjectId);
            svc.PurgeFromTrash([manifest.ProjectId]);
            Assert.Empty(svc.ListTrash());
            Assert.Empty(svc.ListProjects());
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(tempRoot)) Directory.Delete(tempRoot, recursive: true);
        }
    }

    [Fact]
    public void HostileBackupPaths_AreRejected()
    {
        Assert.Throws<PortableBackupException>(() => PortableBackupCodec.ValidateEntryPath("../evil.txt"));
        Assert.Throws<PortableBackupException>(() => PortableBackupCodec.ValidateEntryPath("/etc/passwd"));
        Assert.Throws<PortableBackupException>(() => PortableBackupCodec.ValidateEntryPath("objects/CON"));
        Assert.Throws<PortableBackupException>(() => PortableBackupCodec.ValidateEntryPath("bin/malware.exe"));
    }

    [Fact]
    public void WindowsService_Ingests_Local_MusicStudio_Projects_Without_Duplicating()
    {
        var tempRoot = Path.Combine(Path.GetTempPath(), $"slt-cs-ingest-{Guid.NewGuid():N}");
        try
        {
            var projDir = Path.Combine(tempRoot, "musica", "proj-wolf-1");
            var midiasDir = Path.Combine(projDir, "midias");
            Directory.CreateDirectory(midiasDir);
            File.WriteAllText(
                Path.Combine(projDir, "projeto.json"),
                """{"id":"proj-wolf-1","titulo":"Wolf","bpm":120,"faixas":[],"midias":[{"id":"m1","nome":"voz.wav"}]}""",
                Encoding.UTF8);
            File.WriteAllBytes(Path.Combine(midiasDir, "m1.wav"), Encoding.UTF8.GetBytes("RIFF-WAV-WOLF-VOCAL-TEST"));

            var svc = new WindowsCloudSyncService(tempRoot);
            Assert.Equal(1, svc.IngestLocalMusicProjects());
            var listed = svc.ListProjects("music-studio");
            Assert.Single(listed);
            Assert.Equal("proj-wolf-1", listed[0].ProjectId);
            Assert.Equal("Wolf", listed[0].Title);

            // Segunda passagem sem alterações não cria revisão duplicada
            Assert.Equal(0, svc.IngestLocalMusicProjects());
            Assert.Single(svc.ListProjects("music-studio"));

            // Ao alterar projeto.json no disco, gera nova revisão incremental
            File.WriteAllText(
                Path.Combine(projDir, "projeto.json"),
                """{"id":"proj-wolf-1","titulo":"Wolf Mix 2","bpm":124,"faixas":[],"midias":[{"id":"m1","nome":"voz.wav"}]}""",
                Encoding.UTF8);
            Assert.Equal(1, svc.IngestLocalMusicProjects());
            var updated = svc.GetProject("proj-wolf-1");
            Assert.NotNull(updated);
            Assert.Equal("Wolf Mix 2", updated!.Title);
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(tempRoot)) Directory.Delete(tempRoot, recursive: true);
        }
    }

    [Fact]
    public void WindowsService_Ingests_And_Restores_All_Four_Modules()
    {
        var tempRoot = Path.Combine(Path.GetTempPath(), $"slt-cs-all4-{Guid.NewGuid():N}");
        var restoreRoot = Path.Combine(Path.GetTempPath(), $"slt-cs-all4-dst-{Guid.NewGuid():N}");
        try
        {
            // 1. Estúdio Musical
            var musicDir = Path.Combine(tempRoot, "musica", "m-all4");
            Directory.CreateDirectory(Path.Combine(musicDir, "midias"));
            var wavBytes = Encoding.UTF8.GetBytes("RIFF-WAV-ALL4");
            File.WriteAllBytes(Path.Combine(musicDir, "midias", "voz.wav"), wavBytes);
            File.WriteAllText(Path.Combine(musicDir, "projeto.json"), """{"id":"m-all4","titulo":"Musica 1"}""", Encoding.UTF8);

            // 2. Estúdio de Vídeo (workspace atual com mídia real)
            var videoDir = Path.Combine(tempRoot, "estudio");
            var clipPath = Path.Combine(videoDir, "clipe.mp4");
            Directory.CreateDirectory(videoDir);
            var mp4Bytes = Encoding.UTF8.GetBytes("MP4-VIDEO-ALL4");
            File.WriteAllBytes(clipPath, mp4Bytes);
            File.WriteAllText(Path.Combine(videoDir, "cloud_id.txt"), "video-all4", Encoding.UTF8);
            var clipJson = System.Text.Json.JsonSerializer.Serialize(clipPath);
            File.WriteAllText(
                Path.Combine(videoDir, "projeto.json"),
                $$"""{"versao":5,"destino":"reels","largura":1080,"altura":1920,"fps":30,"saida":"video","clipes":[{"id":"c1","arquivo":{{clipJson}},"tipo":"video"}],"textos":[],"audios":[],"camadas":[]}""",
                Encoding.UTF8);

            // 3. Estúdio de Imagem (manifest v2 + asset por SHA-256)
            var imgBytes = Encoding.UTF8.GetBytes("PNG-IMAGE-ALL4");
            var imgSha = CanonicalJson.Sha256Hex(imgBytes);
            var imgDir = Path.Combine(tempRoot, "imagem", "img-all4");
            Directory.CreateDirectory(Path.Combine(imgDir, "assets"));
            File.WriteAllBytes(Path.Combine(imgDir, "assets", imgSha), imgBytes);
            File.WriteAllText(
                Path.Combine(imgDir, "manifest.json"),
                $$"""{"schemaVersion":2,"documentId":"img-all4","title":"Banner PC","canvas":{"width":1080,"height":1080,"colorSpace":"sRGB","pixelFormat":"RGBA8","fundo":null},"layers":[{"id":"l1","tipo":"foto","nome":"Foto","asset":"{{imgSha}}"}]}""",
                Encoding.UTF8);

            // 4. Pacote de Figurinhas (sincronizado do Android)
            var packDir = Path.Combine(tempRoot, "figurinhas", "slt_pack_win");
            Directory.CreateDirectory(Path.Combine(packDir, "projetos", "01"));
            var webpBytes = Encoding.UTF8.GetBytes("RIFFWEBP-ALL4");
            var somBytes = Encoding.UTF8.GetBytes("M4A-ALL4");
            File.WriteAllBytes(Path.Combine(packDir, "01.webp"), webpBytes);
            File.WriteAllText(Path.Combine(packDir, "projetos", "01", "projeto.json"), """{"versao":6,"animada":false}""", Encoding.UTF8);
            File.WriteAllBytes(Path.Combine(packDir, "projetos", "01", "som-1.m4a"), somBytes);
            File.WriteAllText(Path.Combine(packDir, "pacote.json"), """{"nome":"Pack Rock","autor":"SLT","animado":false,"versao":1,"figurinhas":[{"arquivo":"01.webp","emojis":["🎸"]}]}""", Encoding.UTF8);

            var svc = new WindowsCloudSyncService(tempRoot);
            Assert.Equal(4, svc.IngestAllLocalProjects());
            Assert.Equal(0, svc.IngestAllLocalProjects());

            var backupPath = Path.Combine(tempRoot, "all4.sltbackup");
            var (_, _, count) = svc.ExportPortableBackupToFile(backupPath, "full");
            Assert.Equal(4, count);

            var svcRestore = new WindowsCloudSyncService(restoreRoot);
            Assert.Equal(4, svcRestore.ImportPortableBackupFile(backupPath, copyOnConflict: false));

            Assert.Equal(wavBytes, File.ReadAllBytes(Path.Combine(restoreRoot, "musica", "m-all4", "midias", "voz.wav")));
            Assert.True(File.Exists(Path.Combine(restoreRoot, "estudio", "projetos", "video-all4", "projeto.json")));
            Assert.Equal(mp4Bytes, File.ReadAllBytes(Path.Combine(restoreRoot, "estudio", "projetos", "video-all4", "midias", "000.mp4")));
            Assert.True(File.Exists(Path.Combine(restoreRoot, "imagem", "img-all4", "manifest.json")));
            Assert.Equal(imgBytes, File.ReadAllBytes(Path.Combine(restoreRoot, "imagem", "img-all4", "assets", imgSha)));
            Assert.True(File.Exists(Path.Combine(restoreRoot, "figurinhas", "slt_pack_win", "pacote.json")));
            Assert.Equal(webpBytes, File.ReadAllBytes(Path.Combine(restoreRoot, "figurinhas", "slt_pack_win", "01.webp")));
            Assert.Equal(somBytes, File.ReadAllBytes(Path.Combine(restoreRoot, "figurinhas", "slt_pack_win", "projetos", "01", "som-1.m4a")));
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(tempRoot)) Directory.Delete(tempRoot, recursive: true);
            if (Directory.Exists(restoreRoot)) Directory.Delete(restoreRoot, recursive: true);
        }
    }

    [Fact]
    public void PlatformSuffixTitle_DisambiguatesWithoutDuplicatingSuffix()
    {
        Assert.Equal("Wolf-desktop", WindowsCloudSyncService.BuildPlatformSuffixTitle("Wolf", "windows"));
        Assert.Equal("Wolf-android", WindowsCloudSyncService.BuildPlatformSuffixTitle("Wolf", "android"));
        Assert.Equal("Wolf-web", WindowsCloudSyncService.BuildPlatformSuffixTitle("Wolf", "web"));
        Assert.Equal("Wolf-desktop-2", WindowsCloudSyncService.BuildPlatformSuffixTitle("Wolf-desktop", "windows", ["Wolf-desktop"]));
        Assert.Equal("Wolf-android-3", WindowsCloudSyncService.BuildPlatformSuffixTitle("Wolf", "android", ["Wolf-android", "Wolf-android-2"]));

        var musicRaw = Encoding.UTF8.GetBytes("""{"id":"orig","titulo":"Wolf","bpm":120}""");
        var musicRenamed = WindowsCloudSyncService.ApplyTitleToStateJson("music-studio", musicRaw, "fork-1", "Wolf-desktop");
        var parsed = System.Text.Json.Nodes.JsonNode.Parse(musicRenamed)!.AsObject();
        Assert.Equal("fork-1", parsed["id"]!.GetValue<string>());
        Assert.Equal("Wolf-desktop", parsed["titulo"]!.GetValue<string>());
    }

    private sealed class StubHttpHandler(Func<HttpRequestMessage, HttpResponseMessage> responder) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(responder(request));
    }

    [Fact]
    public async Task AccountDeletion_RequestConfirmPausesSyncAndCancelRestores()
    {
        var tempRoot = Path.Combine(Path.GetTempPath(), $"slt-cs-del-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempRoot);
        try
        {
            var pending = false;
            var scheduledFor = DateTimeOffset.UtcNow.AddDays(30).ToUnixTimeMilliseconds();
            var handler = new StubHttpHandler(req =>
            {
                var path = req.RequestUri!.AbsolutePath;
                if (path == "/api/cloud-sync/v1/session")
                {
                    return new HttpResponseMessage(System.Net.HttpStatusCode.OK)
                    {
                        Content = new StringContent(
                            $$"""{"authenticated":true,"accountId":"acc1","deviceId":"dev1","emailMasked":"u***@gmail.com","driveNamespace":"slt-converter-v1","generation":1,"maintenanceEnabled":true,"grantStatus":"active","deletionPending":{{(pending ? "true" : "false")}},"deletionRequestedAt":{{(pending ? scheduledFor - 30L * 86400_000 : "null")}},"deletionScheduledFor":{{(pending ? scheduledFor : "null")}}}""",
                            Encoding.UTF8, "application/json"),
                    };
                }
                if (path == "/api/cloud-sync/v1/account/delete/request")
                {
                    return new HttpResponseMessage(System.Net.HttpStatusCode.OK)
                    {
                        Content = new StringContent(
                            """{"sent":true,"emailMasked":"u***@gmail.com","expiresAt":9999999999999,"maxAttempts":5}""",
                            Encoding.UTF8, "application/json"),
                    };
                }
                if (path == "/api/cloud-sync/v1/account/delete/confirm")
                {
                    var body = req.Content!.ReadAsStringAsync().Result;
                    if (!body.Contains("ABCD2345", StringComparison.Ordinal))
                    {
                        return new HttpResponseMessage(System.Net.HttpStatusCode.BadRequest)
                        {
                            Content = new StringContent("""{"error":"DELETION_CODE_INVALID","message":"Código incorreto."}""", Encoding.UTF8, "application/json"),
                        };
                    }
                    pending = true;
                    return new HttpResponseMessage(System.Net.HttpStatusCode.OK)
                    {
                        Content = new StringContent(
                            $$"""{"deletionPending":true,"deletionRequestedAt":1700000000000,"deletionScheduledFor":{{scheduledFor}},"scheduledDateLabel":"20/01/2027"}""",
                            Encoding.UTF8, "application/json"),
                    };
                }
                if (path == "/api/cloud-sync/v1/account/delete/cancel")
                {
                    pending = false;
                    return new HttpResponseMessage(System.Net.HttpStatusCode.OK)
                    {
                        Content = new StringContent("""{"deletionPending":false,"cancelled":true}""", Encoding.UTF8, "application/json"),
                    };
                }
                return new HttpResponseMessage(System.Net.HttpStatusCode.NotFound);
            });

            // Grava sessão inicial via DPAPI para exercitar o cliente HTTP real
            var initial = new WindowsCloudSession("tok-12345678901234567890123456", "acc1", "dev1", "u***@gmail.com", "slt-converter-v1", 1, true, "active");
            File.WriteAllBytes(
                Path.Combine(tempRoot, "cloud-sync-session.dpapi"),
                WindowsDpapiVault.Protect(Encoding.UTF8.GetBytes(System.Text.Json.JsonSerializer.Serialize(initial))));

            using var http = new HttpClient(handler);
            var svc = new WindowsCloudSyncService(tempRoot, http, "https://converter.smellsliketech.com.br");
            Assert.NotNull(svc.CurrentSession);
            Assert.False(svc.CurrentSession!.DeletionPending);

            var reqRes = await svc.RequestAccountDeletionAsync();
            Assert.True(reqRes.Sent);
            Assert.Equal(5, reqRes.MaxAttempts);

            // Código errado lança mensagem da API
            var wrongEx = await Assert.ThrowsAsync<InvalidOperationException>(() => svc.ConfirmAccountDeletionAsync("ZZZZ9999"));
            Assert.Contains("Código incorreto", wrongEx.Message);
            Assert.False(svc.CurrentSession!.DeletionPending);

            // Código certo marca exclusão pendente e pausa sincronização
            var confRes = await svc.ConfirmAccountDeletionAsync("ABCD2345");
            Assert.True(confRes.DeletionPending);
            Assert.Equal("20/01/2027", confRes.ScheduledDateLabel);
            Assert.True(svc.CurrentSession!.DeletionPending);
            Assert.False(svc.StartBackgroundSync());
            Assert.False(await svc.RunAutoBackupIfDueAsync());

            // Desfazer exclusão reativa a conta
            Assert.True(await svc.CancelAccountDeletionAsync());
            Assert.False(svc.CurrentSession!.DeletionPending);
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(tempRoot)) Directory.Delete(tempRoot, recursive: true);
        }
    }
}
