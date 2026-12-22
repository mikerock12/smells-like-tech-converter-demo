using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core.CloudSync;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Infrastructure.CloudSync;

public sealed partial class WindowsCloudSyncService
{
    private long lastSettingWallMs;
    private int lastSettingCounter;

    private static string SettingCompositeKey(string scope, string? moduleId, string? projectId, string key) =>
        $"{scope}:{moduleId ?? ""}:{projectId ?? ""}:{key}";

    /// <summary>
    /// Grava uma configuração sincronizável com relógio HLC na tabela `settings` e enfileira no outbox
    /// (mesmo protocolo `kind: "settings"` usado pela web; nunca cria backend paralelo).
    /// </summary>
    public JsonObject SetSyncableSetting(
        string key,
        JsonNode? value,
        string scope = "global",
        string? moduleId = null,
        string? projectId = null,
        bool tombstone = false)
    {
        if (!CloudSyncConstants.IsSettingSyncable(key))
            throw new ArgumentException($"Chave estritamente local não pode ser sincronizada: {key}", nameof(key));
        if (scope is not ("global" or "module" or "project"))
            throw new ArgumentException($"Escopo inválido: {scope}", nameof(scope));

        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        long wallMs;
        int counter;
        lock (ctsGate)
        {
            if (nowMs > lastSettingWallMs)
            {
                wallMs = nowMs;
                counter = 0;
            }
            else
            {
                wallMs = lastSettingWallMs;
                counter = ++lastSettingCounter;
            }
            lastSettingWallMs = wallMs;
            lastSettingCounter = counter;
        }

        var record = new JsonObject
        {
            ["key"] = key,
            ["scope"] = scope,
            ["moduleId"] = moduleId is null ? null : JsonValue.Create(moduleId),
            ["projectId"] = projectId is null ? null : JsonValue.Create(projectId),
            ["value"] = tombstone ? null : value?.DeepClone(),
            ["schemaVersion"] = 1,
            ["hlc"] = new JsonObject
            {
                ["wallMs"] = wallMs,
                ["counter"] = counter,
                ["deviceId"] = session?.DeviceId ?? "windows-desktop",
            },
            ["tombstone"] = tombstone,
        };

        var compositeKey = SettingCompositeKey(scope, moduleId, projectId, key);
        var accountScope = AccountScope;
        using var conn = OpenDb();
        using (var cmd = conn.CreateCommand())
        {
            cmd.CommandText = """
                INSERT OR REPLACE INTO settings (account_scope, composite_key, record_json)
                VALUES ($sc, $ck, $json);
                """;
            cmd.Parameters.AddWithValue("$sc", accountScope);
            cmd.Parameters.AddWithValue("$ck", compositeKey);
            cmd.Parameters.AddWithValue("$json", record.ToJsonString());
            cmd.ExecuteNonQuery();
        }

        if (!string.IsNullOrWhiteSpace(session?.SessionToken))
        {
            var opId = Guid.NewGuid().ToString();
            var payload = new JsonObject { ["records"] = new JsonArray { record.DeepClone() } };
            using var outCmd = conn.CreateCommand();
            outCmd.CommandText = """
                INSERT OR REPLACE INTO outbox
                (op_id, account_scope, kind, entity_id, base_revision_id, payload_json, attempts, status, last_error, resumable_sessions_json, created_at_ms, updated_at_ms)
                VALUES ($op, $sc, 'settings', $ek, NULL, $pay, 0, 'queued', NULL, '{}', $now, $now);
                """;
            outCmd.Parameters.AddWithValue("$op", opId);
            outCmd.Parameters.AddWithValue("$sc", accountScope);
            outCmd.Parameters.AddWithValue("$ek", key);
            outCmd.Parameters.AddWithValue("$pay", payload.ToJsonString());
            outCmd.Parameters.AddWithValue("$now", nowMs);
            outCmd.ExecuteNonQuery();
        }

        return record;
    }

    public JsonObject? GetSyncableSetting(string key, string scope = "global", string? moduleId = null, string? projectId = null)
    {
        var compositeKey = SettingCompositeKey(scope, moduleId, projectId, key);
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT record_json FROM settings WHERE account_scope = $sc AND composite_key = $ck LIMIT 1;";
        cmd.Parameters.AddWithValue("$sc", AccountScope);
        cmd.Parameters.AddWithValue("$ck", compositeKey);
        var json = cmd.ExecuteScalar() as string;
        return string.IsNullOrWhiteSpace(json) ? null : JsonNode.Parse(json) as JsonObject;
    }

    /// <summary>
    /// Backup opt-in de preferências, playlists e sessão do SLT Player (sem mídia, bytes, modelos, caminhos ou URIs).
    /// Ao desativar com <paramref name="clearOnDisable"/> = true, grava tombstones para remover as cópias sincronizadas.
    /// </summary>
    public (bool Synced, bool Tombstoned) SyncPlayerBackup(PlayerStateFile state, bool clearOnDisable = false)
    {
        var clean = PlayerSessionStore.Sanitize(state);
        if (!clean.CloudBackupEnabled)
        {
            if (!clearOnDisable) return (false, false);
            SetSyncableSetting(PlayerSessionStore.KeyPreferences, null, "module", PlayerSessionStore.CloudModuleId, tombstone: true);
            SetSyncableSetting(PlayerSessionStore.KeyPlaylists, null, "module", PlayerSessionStore.CloudModuleId, tombstone: true);
            SetSyncableSetting(PlayerSessionStore.KeySession, null, "module", PlayerSessionStore.CloudModuleId, tombstone: true);
            return (false, true);
        }

        var (prefs, playlists, sess) = PlayerSessionStore.BuildCloudPayload(clean);
        SetSyncableSetting(PlayerSessionStore.KeyPreferences, prefs, "module", PlayerSessionStore.CloudModuleId);
        SetSyncableSetting(PlayerSessionStore.KeyPlaylists, playlists, "module", PlayerSessionStore.CloudModuleId);
        SetSyncableSetting(PlayerSessionStore.KeySession, sess, "module", PlayerSessionStore.CloudModuleId);
        return (true, false);
    }

    public (PlayerStateFile State, bool Restored) RestorePlayerBackup(PlayerStateFile current)
    {
        var prefRec = GetSyncableSetting(PlayerSessionStore.KeyPreferences, "module", PlayerSessionStore.CloudModuleId);
        var listRec = GetSyncableSetting(PlayerSessionStore.KeyPlaylists, "module", PlayerSessionStore.CloudModuleId);
        var sessRec = GetSyncableSetting(PlayerSessionStore.KeySession, "module", PlayerSessionStore.CloudModuleId);

        var prefVal = prefRec?["tombstone"]?.GetValue<bool>() == true ? null : prefRec?["value"];
        var listVal = listRec?["tombstone"]?.GetValue<bool>() == true ? null : listRec?["value"];
        var sessVal = sessRec?["tombstone"]?.GetValue<bool>() == true ? null : sessRec?["value"];
        if (prefVal is null && listVal is null && sessVal is null)
            return (PlayerSessionStore.Sanitize(current), false);

        return (PlayerSessionStore.ApplyCloudPayload(current, prefVal, listVal, sessVal), true);
    }

    private async Task PushPendingSettingsAsync(int generation, CancellationToken ct)
    {
        var pending = new List<(string OpId, string PayloadJson)>();
        using (var conn = OpenDb())
        using (var cmd = conn.CreateCommand())
        {
            cmd.CommandText = "SELECT op_id, payload_json FROM outbox WHERE account_scope = $sc AND kind = 'settings' ORDER BY created_at_ms ASC;";
            cmd.Parameters.AddWithValue("$sc", AccountScope);
            using var rd = cmd.ExecuteReader();
            while (rd.Read()) pending.Add((rd.GetString(0), rd.GetString(1)));
        }

        foreach (var (opId, payloadJson) in pending)
        {
            ct.ThrowIfCancellationRequested();
            if (JsonNode.Parse(payloadJson) is not JsonObject pay || pay["records"] is not JsonArray records) continue;
            var body = new JsonObject
            {
                ["kind"] = "settings",
                ["opId"] = opId,
                ["generation"] = generation,
                ["records"] = records.DeepClone(),
            };
            var (code, _) = await PostJsonAsync("/api/cloud-sync/v1/commits", body, opId, ct).ConfigureAwait(false);
            if (code is >= 200 and < 300)
            {
                using var conn = OpenDb();
                using var del = conn.CreateCommand();
                del.CommandText = "DELETE FROM outbox WHERE op_id = $op;";
                del.Parameters.AddWithValue("$op", opId);
                del.ExecuteNonQuery();
            }
        }
    }

    private void ApplyRemoteSettings(JsonArray? remoteSettings)
    {
        if (remoteSettings is null || remoteSettings.Count == 0) return;
        using var conn = OpenDb();
        foreach (var node in remoteSettings)
        {
            if (node is not JsonObject rec) continue;
            var key = rec["key"]?.GetValue<string>();
            var scope = rec["scope"]?.GetValue<string>() ?? "global";
            if (!CloudSyncConstants.IsSettingSyncable(key)) continue;
            var moduleId = rec["moduleId"]?.GetValue<string>();
            var projectId = rec["projectId"]?.GetValue<string>();
            var compositeKey = SettingCompositeKey(scope, moduleId, projectId, key!);

            var incomingWall = rec["hlc"]?["wallMs"]?.GetValue<long>() ?? 0L;
            using (var check = conn.CreateCommand())
            {
                check.CommandText = "SELECT record_json FROM settings WHERE account_scope = $sc AND composite_key = $ck LIMIT 1;";
                check.Parameters.AddWithValue("$sc", AccountScope);
                check.Parameters.AddWithValue("$ck", compositeKey);
                if (check.ExecuteScalar() is string existingJson &&
                    JsonNode.Parse(existingJson) is JsonObject existing &&
                    (existing["hlc"]?["wallMs"]?.GetValue<long>() ?? 0L) > incomingWall)
                {
                    continue;
                }
            }

            using var up = conn.CreateCommand();
            up.CommandText = "INSERT OR REPLACE INTO settings (account_scope, composite_key, record_json) VALUES ($sc, $ck, $json);";
            up.Parameters.AddWithValue("$sc", AccountScope);
            up.Parameters.AddWithValue("$ck", compositeKey);
            up.Parameters.AddWithValue("$json", rec.ToJsonString());
            up.ExecuteNonQuery();
        }
    }
}
