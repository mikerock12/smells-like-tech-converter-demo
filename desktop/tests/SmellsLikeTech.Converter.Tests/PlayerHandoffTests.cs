using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Core.Studio;
using SmellsLikeTech.Converter.Infrastructure.CloudSync;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerHandoffTests
{
    private static JsonObject Fixture()
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var path = Path.Combine(dir.FullName, "packages", "player-contracts", "fixtures", "slt-player-handoff-v1.json");
            if (File.Exists(path)) return JsonNode.Parse(File.ReadAllText(path))!.AsObject();
        }
        throw new FileNotFoundException("slt-player-handoff-v1.json");
    }

    [Fact]
    public void Shared_Fixture_Covers_Validation_Errors_And_Lease_Lifecycle()
    {
        var fixture = Fixture();
        const long now = 1000;
        var valid = fixture["valid"]!.AsObject();
        Assert.Equal("slt.player.handoff.v1", PlayerHandoff.Validate(valid, now)["schema"]!.GetValue<string>());
        Assert.Equal(20000000, PlayerHandoff.Parse(System.Text.Encoding.UTF8.GetBytes(valid.ToJsonString()), now)["selection"]!["end_us"]!.GetValue<int>());
        var withoutSelection = valid.DeepClone().AsObject();
        withoutSelection.Remove("selection");
        Assert.False(PlayerHandoff.Validate(withoutSelection, now).ContainsKey("selection"));
        var nullSelection = valid.DeepClone().AsObject();
        nullSelection["selection"] = null;
        Assert.Null(PlayerHandoff.Validate(nullSelection, now)["selection"]);
        Assert.Equal("ResourceLimit", Assert.Throws<PlayerHandoffException>(() => PlayerHandoff.Parse([], now)).Code);
        foreach (var item in fixture["invalid"]!.AsArray())
        {
            var changed = valid.DeepClone().AsObject();
            changed[item!["field"]!.GetValue<string>()] = item["value"]!.DeepClone();
            var error = Assert.Throws<PlayerHandoffException>(() => PlayerHandoff.Validate(changed, now));
            Assert.Equal(item["error"]!.GetValue<string>(), error.Code);
        }
        var registry = new PlayerHandoffRegistry();
        var id = valid["handoff_id"]!.GetValue<string>();
        Assert.Equal("active", registry.Offer(valid, now)["state"]!.GetValue<string>());
        Assert.Equal("active", registry.Offer(valid, now)["state"]!.GetValue<string>());
        var conflict = valid.DeepClone().AsObject();
        conflict["position_us"] = 1;
        Assert.Equal("IdempotencyConflict", registry.Offer(conflict, now)["error"]!["code"]!.GetValue<string>());
        Assert.Equal("PermissionDenied", registry.Take(id, "converter", now)["error"]!["code"]!.GetValue<string>());
        Assert.Equal("consumed", registry.Take(id, "music-studio", now)["state"]!.GetValue<string>());
        Assert.Equal("consumed", registry.Take(id, "music-studio", now)["state"]!.GetValue<string>());
        Assert.Equal("revoked", registry.Revoke(id, now)["state"]!.GetValue<string>());
        Assert.Equal("HandoffRevoked", registry.Take(id, "music-studio", now)["error"]!["code"]!.GetValue<string>());
        Assert.Equal("HandoffRevoked", registry.Take(id, "music-studio", 61000)["error"]!["code"]!.GetValue<string>());
        var expired = new PlayerHandoffRegistry();
        expired.Offer(valid, now);
        Assert.Equal("HandoffExpired", expired.Take(id, "music-studio", 61000)["error"]!["code"]!.GetValue<string>());
        Assert.Equal("HandoffExpired", expired.Revoke(id, 61000)["error"]!["code"]!.GetValue<string>());
    }

    [Fact]
    public void Native_Dll_Validates_Shared_Fixture()
    {
        var fixture = Fixture();
        const ulong now = 1000;
        var valid = fixture["valid"]!.AsObject();
        var ok = PlayerHandoff.ValidateNative(System.Text.Encoding.UTF8.GetBytes(valid.ToJsonString()), now);
        Assert.Equal("active", ok["state"]!.GetValue<string>());
        Assert.Equal("slt.player.handoff.v1", ok["handoff"]!["schema"]!.GetValue<string>());
        foreach (var item in fixture["invalid"]!.AsArray())
        {
            var changed = valid.DeepClone().AsObject();
            changed[item!["field"]!.GetValue<string>()] = item["value"]!.DeepClone();
            var result = PlayerHandoff.ValidateNative(System.Text.Encoding.UTF8.GetBytes(changed.ToJsonString()), now);
            Assert.Equal(item["error"]!.GetValue<string>(), result["error"]!["code"]!.GetValue<string>());
        }
        Assert.Equal("ResourceLimit", PlayerHandoff.ValidateNative([], now)["error"]!["code"]!.GetValue<string>());
    }

    [Fact]
    public void Session_Store_And_Cloud_Backup_OptIn_Work_Without_Media_Or_Paths_And_Use_Tombstones()
    {
        var tempDir = Directory.CreateTempSubdirectory("slt-player-p09-win-");
        try
        {
            var store = new PlayerSessionStore(Path.Combine(tempDir.FullName, "player"));
            var cloud = new WindowsCloudSyncService(Path.Combine(tempDir.FullName, "cloud"));

            var initial = new PlayerStateFile(
                PlayerSessionStore.Schema,
                CloudBackupEnabled: false,
                new PlayerPreferences(0.8, 1.25, -2.0, "independent", Repeat: true, Shuffle: false),
                [new PlayerPlaylist("pl-1", "C:\\segredo\\Minha Lista", [new PlayerQueueDescriptor("C:\\Users\\privado\\faixa.flac", "audio")], 100)],
                new PlayerSessionSnapshot(
                    [@"C:\Users\privado\video.mp4", @"C:\Users\privado\faixa.flac"],
                    [new PlayerQueueDescriptor(@"C:\Users\privado\video.mp4", "video"), new PlayerQueueDescriptor("whisper-base.gguf", "unknown")],
                    1,
                    12_500_000,
                    new Dictionary<string, string> { ["audio"] = "track-audio-1", ["subtitle"] = "subtitle-pt" },
                    new PlayerSelectionRange(2_000_000, 9_500_000),
                    200));

            var saved = store.Save(initial);
            var loaded = store.Load();
            Assert.Equal(2, loaded.Session.LocalQueuePaths.Count);
            Assert.Equal(1, loaded.Session.ActiveIndex);
            Assert.Equal(12_500_000, loaded.Session.PositionUs);
            Assert.Equal("track-audio-1", loaded.Session.Tracks["audio"]);
            Assert.Equal("video.mp4", loaded.Session.Queue[0].Label);
            Assert.Equal("item", loaded.Session.Queue[1].Label);
            Assert.Equal("faixa.flac", loaded.Playlists[0].Items[0].Label);

            // Opt-in desligado: não grava nada no SLT Cloud
            var (syncedOff, tombOff) = cloud.SyncPlayerBackup(loaded, clearOnDisable: false);
            Assert.False(syncedOff);
            Assert.False(tombOff);
            Assert.Null(cloud.GetSyncableSetting(PlayerSessionStore.KeySession, "module", PlayerSessionStore.CloudModuleId));

            // Ativa opt-in: grava na tabela settings sob scope=module, moduleId=player, sem caminhos/URIs/mídia
            var enabled = store.Save(loaded with { CloudBackupEnabled = true });
            var (syncedOn, _) = cloud.SyncPlayerBackup(enabled);
            Assert.True(syncedOn);
            var sessRec = cloud.GetSyncableSetting(PlayerSessionStore.KeySession, "module", PlayerSessionStore.CloudModuleId);
            Assert.NotNull(sessRec);
            var serialized = sessRec!.ToJsonString();
            Assert.DoesNotContain(@"C:\", serialized, StringComparison.OrdinalIgnoreCase);
            Assert.DoesNotContain("privado", serialized, StringComparison.OrdinalIgnoreCase);
            Assert.DoesNotContain("file://", serialized, StringComparison.OrdinalIgnoreCase);
            Assert.Equal("track-audio-1", sessRec["value"]!["tracks"]!["audio"]!.GetValue<string>());

            // Restaura em outro estado limpo preservando preferências, playlists e sessão
            var (restored, found) = cloud.RestorePlayerBackup(PlayerStateFile.Default());
            Assert.True(found);
            Assert.Equal(1.25, restored.Preferences.Tempo);
            Assert.Equal("Minha Lista", restored.Playlists[0].Name);
            Assert.Equal(12_500_000, restored.Session.PositionUs);

            // Desativa opt-in: grava tombstones nas 3 chaves e impede restauração
            var disabled = store.Save(enabled with { CloudBackupEnabled = false });
            var (_, tombstoned) = cloud.SyncPlayerBackup(disabled, clearOnDisable: true);
            Assert.True(tombstoned);
            Assert.True(cloud.GetSyncableSetting(PlayerSessionStore.KeyPreferences, "module", PlayerSessionStore.CloudModuleId)!["tombstone"]!.GetValue<bool>());
            Assert.True(cloud.GetSyncableSetting(PlayerSessionStore.KeyPlaylists, "module", PlayerSessionStore.CloudModuleId)!["tombstone"]!.GetValue<bool>());
            Assert.True(cloud.GetSyncableSetting(PlayerSessionStore.KeySession, "module", PlayerSessionStore.CloudModuleId)!["tombstone"]!.GetValue<bool>());
            Assert.False(cloud.RestorePlayerBackup(PlayerStateFile.Default()).Restored);
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            try { tempDir.Delete(true); } catch (IOException) { }
        }
    }

    [Fact]
    public void Selection_Range_Applies_Nondestructively_To_Video_And_Music_Clips()
    {
        var range = new PlayerSelectionRange(3_000_000, 12_500_000);
        var clamped = range.ClampToDuration(10.0);
        Assert.NotNull(clamped);
        Assert.Equal(3.0, clamped!.Value.StartSeconds, 3);
        Assert.Equal(10.0, clamped.Value.EndSeconds, 3);

        var videoClip = new StudioClip
        {
            Id = "c1",
            File = "original.mp4",
            Kind = "video",
            Start = clamped.Value.StartSeconds,
            End = clamped.Value.EndSeconds,
        };
        Assert.Equal(3.0, videoClip.Start);
        Assert.Equal(10.0, videoClip.End);

        const int sampleRate = 48000;
        var sourceStart = (long)Math.Round(clamped.Value.StartSeconds * sampleRate);
        var duration = (long)Math.Round((clamped.Value.EndSeconds - clamped.Value.StartSeconds) * sampleRate);
        var musicClip = new MusicClip { Id = "m1", Media = "med1", Start = 0, SourceStart = sourceStart, Duration = duration };
        Assert.Equal(144000, musicClip.SourceStart);
        Assert.Equal(336000, musicClip.Duration);
    }
}
