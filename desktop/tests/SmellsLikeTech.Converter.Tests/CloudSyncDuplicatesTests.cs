using System.Text;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core.CloudSync;
using SmellsLikeTech.Converter.Infrastructure.CloudSync;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Cópia única por plataforma, limpeza de cópias repetidas, pesquisa e exclusão só deste PC.</summary>
public sealed class CloudSyncDuplicatesTests
{
    private static JsonObject Fixture()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null)
        {
            var p = Path.Combine(dir.FullName, "packages", "cloud-sync-contracts", "fixtures", "duplicates-v1.json");
            if (File.Exists(p)) return JsonNode.Parse(File.ReadAllText(p))!.AsObject();
            dir = dir.Parent;
        }
        throw new DirectoryNotFoundException("duplicates-v1.json não encontrado.");
    }

    [Fact]
    public void Contracts_Match_Node_And_Android()
    {
        var fx = Fixture();
        foreach (var c in fx["split"]!.AsArray())
        {
            var parts = CloudSyncDuplicates.SplitPlatformSuffixTitle(c!["title"]!.GetValue<string>());
            Assert.Equal(c["base"]!.GetValue<string>(), parts.Base);
            Assert.Equal(c["platform"]?.GetValue<string>(), parts.Platform);
            Assert.Equal(c["index"]!.GetValue<int>(), parts.Index);
        }
        foreach (var c in fx["forkIds"]!.AsArray())
        {
            var seed = CloudSyncDuplicates.ForkProjectSeed(c!["projectId"]!.GetValue<string>(), c["platform"]!.GetValue<string>());
            Assert.Equal(c["seed"]!.GetValue<string>(), seed);
            Assert.Equal(
                c["forkProjectId"]!.GetValue<string>(),
                CloudSyncDuplicates.ForkProjectId(c["projectId"]!.GetValue<string>(), c["moduleId"]!.GetValue<string>(), c["platform"]!.GetValue<string>()));
        }
        foreach (var c in fx["cleanup"]!.AsArray())
        {
            var items = c!["items"]!.AsArray().Select(i => new CloudSyncDuplicates.CleanupItem(
                i!["projectId"]!.GetValue<string>(), i["moduleId"]!.GetValue<string>(), i["title"]!.GetValue<string>(), i["contentKey"]!.GetValue<string>())).ToList();
            var expectedKeep = c["expected"]!["keep"]!.AsArray().Select(n => n!.GetValue<string>()).ToList();
            var expectedTrash = c["expected"]!["trash"]!.AsArray().Select(n => n!.GetValue<string>()).ToList();
            foreach (var input in new[] { items, Enumerable.Reverse(items).ToList() })
            {
                var plan = CloudSyncDuplicates.PlanDuplicateCleanup(input);
                Assert.Equal(expectedKeep, plan.Keep);
                Assert.Equal(expectedTrash, plan.Trash);
            }
        }
        foreach (var c in fx["search"]!.AsArray())
        {
            Assert.Equal(c!["normalizedTitle"]!.GetValue<string>(), CloudSyncDuplicates.NormalizeSearchText(c["title"]!.GetValue<string>()));
            Assert.Equal(c["matches"]!.GetValue<bool>(), CloudSyncDuplicates.MatchesProjectSearch(c["title"]!.GetValue<string>(), c["query"]!.GetValue<string>()));
        }
    }

    private static string NovaMusica(string root, string id, string titulo, string conteudo = "RIFF")
    {
        var dir = Path.Combine(root, "musica", id);
        Directory.CreateDirectory(Path.Combine(dir, "midias"));
        File.WriteAllBytes(Path.Combine(dir, "midias", "voz.wav"), Encoding.UTF8.GetBytes($"{conteudo}-{id}"));
        File.WriteAllText(Path.Combine(dir, "projeto.json"), $$"""{"id":"{{id}}","titulo":"{{titulo}}","midias":[{"id":"voz"}]}""", Encoding.UTF8);
        return dir;
    }

    private static string Sha(string text) =>
        Convert.ToHexStringLower(System.Security.Cryptography.SHA256.HashData(Encoding.UTF8.GetBytes(text)));

    [Fact]
    public void Small_Change_Does_Not_Reread_Media()
    {
        var root = Path.Combine(Path.GetTempPath(), $"slt-cs-inc-{Guid.NewGuid():N}");
        try
        {
            var dir = NovaMusica(root, "m1", "Lithium", "RIFF-AAAA");
            var voz = Path.Combine(dir, "midias", "voz.wav");
            var svc = new WindowsCloudSyncService(root);
            Assert.Equal(1, svc.IngestAllLocalProjects());
            Assert.NotNull(svc.GetBlobFilePath(Sha("RIFF-AAAA-m1")));

            // Mudança de volume: só o projeto.json muda. A mídia, com o mesmo tamanho e data, sai do cache
            // de hashes; nem um conteúdo trocado por fora com a mesma data é relido.
            var data = File.GetLastWriteTimeUtc(voz);
            File.WriteAllBytes(voz, Encoding.UTF8.GetBytes("RIFF-BBBB-m1"));
            File.SetLastWriteTimeUtc(voz, data);
            File.WriteAllText(Path.Combine(dir, "projeto.json"), """{"id":"m1","titulo":"Lithium","volume":0.5,"midias":[{"id":"voz"}]}""", Encoding.UTF8);
            Assert.Equal(1, svc.IngestAllLocalProjects());
            Assert.Null(svc.GetBlobFilePath(Sha("RIFF-BBBB-m1")));

            // O cache sobrevive a uma nova instância (app reaberto).
            File.WriteAllText(Path.Combine(dir, "projeto.json"), """{"id":"m1","titulo":"Lithium","volume":0.4,"midias":[{"id":"voz"}]}""", Encoding.UTF8);
            Assert.Equal(1, new WindowsCloudSyncService(root).IngestAllLocalProjects());
            Assert.Null(svc.GetBlobFilePath(Sha("RIFF-BBBB-m1")));

            // Mídia com data nova (faixa separada, restauração): é lida e guardada uma vez.
            File.SetLastWriteTimeUtc(voz, data.AddSeconds(10));
            Assert.Equal(1, svc.IngestAllLocalProjects());
            Assert.NotNull(svc.GetBlobFilePath(Sha("RIFF-BBBB-m1")));
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
        }
    }

    [Fact]
    public void Indexing_Only_Rehashes_Changed_Projects()
    {
        var root = Path.Combine(Path.GetTempPath(), $"slt-cs-qfp-{Guid.NewGuid():N}");
        try
        {
            var dir = NovaMusica(root, "m1", "Wolf");
            var svc = new WindowsCloudSyncService(root);
            Assert.Equal(1, svc.IngestAllLocalProjects());
            Assert.Equal(0, svc.IngestAllLocalProjects());

            // Arquivo solto que o projeto não usa não conta como alteração.
            File.WriteAllBytes(Path.Combine(dir, "midias", "sobra.wav"), Encoding.UTF8.GetBytes("RIFF-sobra"));
            Assert.Equal(0, svc.IngestAllLocalProjects());

            var voz = Path.Combine(dir, "midias", "voz.wav");
            File.WriteAllBytes(voz, Encoding.UTF8.GetBytes("RIFF-editada"));
            File.SetLastWriteTimeUtc(voz, DateTime.UtcNow.AddSeconds(5));
            Assert.Equal(1, svc.IngestAllLocalProjects());
            Assert.Equal(0, svc.IngestAllLocalProjects());
            var head = svc.ListProjects().Single().HeadRevisionId;

            // Vindo da versão anterior (sem registro do disco): adota o disco atual sem revisão nova.
            File.Delete(Path.Combine(root, "cloud-sync-disk-state.json"));
            Assert.Equal(0, svc.IngestAllLocalProjects());
            Assert.Equal(head, svc.ListProjects().Single().HeadRevisionId);
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
        }
    }

    [Fact]
    public void Remove_From_Device_Keeps_Cloud_And_Can_Download_Again()
    {
        var root = Path.Combine(Path.GetTempPath(), $"slt-cs-dev-{Guid.NewGuid():N}");
        try
        {
            var dir = NovaMusica(root, "m1", "Wolf");
            var dir2 = NovaMusica(root, "m2", "Drain You");
            var svc = new WindowsCloudSyncService(root);
            Assert.Equal(2, svc.IngestAllLocalProjects());

            // Ainda não está na nuvem: "só deste PC" é recusado.
            Assert.False(svc.ListProjects().Single(p => p.ProjectId == "m1").InCloud);
            Assert.False(svc.RemoveFromDevice("m1"));
            Assert.True(Directory.Exists(dir));

            svc.MarkSyncedForTests();
            Assert.True(svc.RemoveFromDevice("m1"));
            Assert.False(Directory.Exists(dir));
            var p1 = svc.ListProjects().Single(p => p.ProjectId == "m1");
            Assert.False(p1.LocalAvailable);
            Assert.Equal("remoteOnly", p1.SyncState);
            Assert.Equal("ACTIVE", p1.Lifecycle);
            Assert.Equal(0, svc.IngestAllLocalProjects());
            Assert.Empty(svc.ListTrash());

            svc.DownloadToDevice("m1");
            Assert.True(svc.ListProjects().Single(p => p.ProjectId == "m1").LocalAvailable);

            // Pasta apagada no próprio estúdio: vira "só na nuvem", sem revisão nova nem Lixeira.
            var head2 = svc.ListProjects().Single(p => p.ProjectId == "m2").HeadRevisionId;
            Directory.Delete(dir2, recursive: true);
            Assert.Equal(0, svc.IngestAllLocalProjects());
            var p2 = svc.ListProjects().Single(p => p.ProjectId == "m2");
            Assert.False(p2.LocalAvailable);
            Assert.Equal(head2, p2.HeadRevisionId);

            // A pasta voltou: volta a ficar neste PC sem revisão nova.
            NovaMusica(root, "m2", "Drain You");
            Assert.Equal(0, svc.IngestAllLocalProjects());
            var p2b = svc.ListProjects().Single(p => p.ProjectId == "m2");
            Assert.True(p2b.LocalAvailable);
            Assert.Equal(head2, p2b.HeadRevisionId);
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
        }
    }
    [Fact]
    public void ForkMerge_And_LastWriterWins_Match_Node_And_Android()
    {
        var fx = Fixture();
        foreach (var c in fx["forkMerge"]!.AsArray())
        {
            var items = c!["items"]!.AsArray().Select(i => new CloudSyncDuplicates.ForkMergeItem(
                i!["projectId"]!.GetValue<string>(), i["moduleId"]!.GetValue<string>(), i["title"]!.GetValue<string>(),
                i["editedAtMs"]!.GetValue<long>(), i["contentKey"]?.GetValue<string>())).ToList();
            var expectedPromote = c["expected"]!["promote"]!.AsArray().Select(e => new CloudSyncDuplicates.ForkPromotion(
                e!["fromProjectId"]!.GetValue<string>(), e["intoProjectId"]!.GetValue<string>(), e["title"]!.GetValue<string>())).ToList();
            var expectedTrash = c["expected"]!["trash"]!.AsArray().Select(n => n!.GetValue<string>()).ToList();
            foreach (var input in new[] { items, Enumerable.Reverse(items).ToList() })
            {
                var plan = CloudSyncDuplicates.PlanForkMerge(input);
                Assert.Equal(expectedPromote, plan.Promote);
                Assert.Equal(expectedTrash, plan.Trash);
            }
        }
        foreach (var c in fx["lastWriterWins"]!.AsArray())
        {
            long? current = c!["current"] is null ? null : c["current"]!.GetValue<long>();
            Assert.Equal(c["winner"]!.GetValue<string>(), CloudSyncDuplicates.DecideLastWriterWins(c["incoming"]!.GetValue<long>(), current));
        }
    }

    [Fact]
    public void Deleted_Project_Edited_Later_Is_Sent_Again()
    {
        var root = Path.Combine(Path.GetTempPath(), $"slt-cs-lww-{Guid.NewGuid():N}");
        try
        {
            var dir = NovaMusica(root, "dy", "Drain You");
            var svc = new WindowsCloudSyncService(root);
            Assert.Equal(1, svc.IngestAllLocalProjects());
            svc.MarkSyncedForTests();
            svc.MoveToTrash("dy");
            svc.PurgeFromTrash(["dy"]);
            var deletedAt = DateTime.UtcNow;

            // Sem edição depois da exclusão: continua excluído e não volta a ser enviado.
            File.SetLastWriteTimeUtc(Path.Combine(dir, "projeto.json"), deletedAt.AddMinutes(-1));
            File.SetLastWriteTimeUtc(Path.Combine(dir, "midias", "voz.wav"), deletedAt.AddMinutes(-1));
            Assert.Equal(0, svc.IngestAllLocalProjects());
            Assert.DoesNotContain(svc.ListProjects(), p => p.ProjectId == "dy" && p.Lifecycle == "ACTIVE");

            // Editado depois da exclusão: a última alteração vale e o MESMO projeto volta (sem cópia).
            File.WriteAllText(Path.Combine(dir, "projeto.json"), """{"id":"dy","titulo":"Drain You","volume":0.8,"midias":[{"id":"voz"}]}""", Encoding.UTF8);
            File.SetLastWriteTimeUtc(Path.Combine(dir, "projeto.json"), deletedAt.AddMinutes(1));
            Assert.Equal(1, svc.IngestAllLocalProjects());
            var p = Assert.Single(svc.ListProjects());
            Assert.Equal("dy", p.ProjectId);
            Assert.Equal("ACTIVE", p.Lifecycle);
            Assert.Empty(svc.ListTrash());
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
        }
    }
}
