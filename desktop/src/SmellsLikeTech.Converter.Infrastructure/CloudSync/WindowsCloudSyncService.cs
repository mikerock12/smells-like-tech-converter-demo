using System.Diagnostics;
using System.Net;
using System.Net.Http.Headers;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Microsoft.Data.Sqlite;
using SmellsLikeTech.Converter.Core.CloudSync;
using SmellsLikeTech.Converter.Core.Studio;

namespace SmellsLikeTech.Converter.Infrastructure.CloudSync;

public sealed record WindowsCloudSession(
    string SessionToken,
    string AccountId,
    string DeviceId,
    string EmailMasked,
    string DriveNamespace,
    int Generation,
    bool MaintenanceEnabled,
    string GrantStatus,
    bool DeletionPending = false,
    long? DeletionRequestedAt = null,
    long? DeletionScheduledFor = null);

public sealed record WindowsDeletionRequestResult(
    bool Sent,
    string EmailMasked,
    long ExpiresAt,
    int MaxAttempts);

public sealed record WindowsDeletionConfirmResult(
    bool DeletionPending,
    long DeletionRequestedAt,
    long DeletionScheduledFor,
    string ScheduledDateLabel);

public sealed record WindowsCloudProject(
    string ProjectId,
    string AccountScope,
    string ModuleId,
    string Title,
    string Lifecycle,
    string SyncState,
    string? HeadRevisionId,
    string ConflictHeadsJson,
    string RevisionIdsJson,
    bool LocalAvailable,
    bool KeepOffline,
    string UpdatedAt,
    string? LastSyncedAt,
    string? LastError,
    long EstimatedBytes,
    string? MigrationId)
{
    /// <summary>Já tem revisão confirmada na nuvem e nada pendente (excluir "só deste PC" não perde nada).</summary>
    public bool InCloud => !string.IsNullOrEmpty(HeadRevisionId) && SyncState is "synced" or "remoteOnly";
}

public sealed record WindowsCloudTrashItem(
    string ProjectId,
    string ModuleId,
    string Title,
    string LastRevisionId,
    string DeletedAt,
    long DeletedAtMs,
    string PurgeAfter,
    long PurgeAfterMs,
    string Lifecycle,
    int Generation,
    long EstimatedBytes);

public sealed record WindowsCloudQuota(
    bool Available,
    long? LimitBytes,
    long? UsageBytes,
    bool UnlimitedOrUnspecified,
    long ConverterUniqueBytes,
    long TrashReclaimableBytes);

public sealed record WindowsAutoBackupConfig(
    string Schedule = "on_open",
    long LastSyncAtMs = 0,
    long LastBackupAtMs = 0);

public sealed record WindowsSyncSummary(
    int PushedProjects,
    int PulledProjects,
    long RemoteCursor,
    WindowsCloudQuota? Quota,
    int CleanedDuplicates = 0);

public sealed record WindowsCloudBackupSummary(
    int PushedProjects,
    int PulledProjects,
    int TotalActiveProjects,
    WindowsCloudQuota? Quota,
    int CleanedDuplicates = 0);

public sealed record WindowsSyncProgress(
    string Phase,
    string Detail,
    double Percent,
    long BytesTransferred,
    long TotalBytes,
    double? EtaSeconds,
    double? BytesPerSecond,
    bool IsActive);

public sealed record WindowsSyncCompletedEvent(
    long EventId,
    bool Success,
    string Message,
    WindowsCloudQuota? Quota = null,
    bool Automatic = false);

internal sealed class WindowsSpeedTracker
{
    private readonly Queue<(long TimestampMs, long CumulativeBytes)> samples = new();
    private readonly Stopwatch clock = Stopwatch.StartNew();

    public (double? BytesPerSecond, double? EtaSeconds) Compute(long cumulativeBytes, long totalBytes)
    {
        if (cumulativeBytes <= 0) return (null, null);
        var now = clock.ElapsedMilliseconds;
        samples.Enqueue((now, cumulativeBytes));
        while (samples.Count > 2 && now - samples.Peek().TimestampMs > 6000)
            samples.Dequeue();

        var first = samples.Peek();
        var windowSec = (now - first.TimestampMs) / 1000.0;
        var totalSec = now / 1000.0;
        double bps;
        if (windowSec >= 0.8 && cumulativeBytes > first.CumulativeBytes)
            bps = (cumulativeBytes - first.CumulativeBytes) / windowSec;
        else if (totalSec >= 0.4)
            bps = cumulativeBytes / totalSec;
        else
            return (null, null);

        if (bps <= 1.0) return (null, null);
        var eta = totalBytes > cumulativeBytes ? (totalBytes - cumulativeBytes) / bps : 0.0;
        return (bps, eta);
    }
}

/// <summary>
/// Proteção de credenciais locais por usuário do Windows via DPAPI nativo (crypt32.dll).
/// Jamais grava tokens de sessão em texto plano no disco ou SQLite.
/// </summary>
public static class WindowsDpapiVault
{
    [StructLayout(LayoutKind.Sequential)]
    private struct DataBlob
    {
        public int cbData;
        public IntPtr pbData;
    }

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptProtectData(
        ref DataBlob pDataIn,
        string? szDataDescr,
        IntPtr pOptionalEntropy,
        IntPtr pvReserved,
        IntPtr pPromptStruct,
        int dwFlags,
        out DataBlob pDataOut);

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptUnprotectData(
        ref DataBlob pDataIn,
        IntPtr ppszDataDescr,
        IntPtr pOptionalEntropy,
        IntPtr pvReserved,
        IntPtr pPromptStruct,
        int dwFlags,
        out DataBlob pDataOut);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr LocalFree(IntPtr hMem);

    public static byte[] Protect(byte[] plain)
    {
        var input = new DataBlob { cbData = plain.Length, pbData = Marshal.AllocHGlobal(plain.Length) };
        Marshal.Copy(plain, 0, input.pbData, plain.Length);
        try
        {
            if (!CryptProtectData(ref input, "SLTCloudSyncSession", IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, 0, out var output))
                throw new InvalidOperationException($"DPAPI CryptProtectData falhou: {Marshal.GetLastWin32Error()}");
            try
            {
                var result = new byte[output.cbData];
                Marshal.Copy(output.pbData, result, 0, output.cbData);
                return result;
            }
            finally { LocalFree(output.pbData); }
        }
        finally { Marshal.FreeHGlobal(input.pbData); }
    }

    public static byte[] Unprotect(byte[] encrypted)
    {
        var input = new DataBlob { cbData = encrypted.Length, pbData = Marshal.AllocHGlobal(encrypted.Length) };
        Marshal.Copy(encrypted, 0, input.pbData, encrypted.Length);
        try
        {
            if (!CryptUnprotectData(ref input, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, 0, out var output))
                throw new InvalidOperationException($"DPAPI CryptUnprotectData falhou: {Marshal.GetLastWin32Error()}");
            try
            {
                var result = new byte[output.cbData];
                Marshal.Copy(output.pbData, result, 0, output.cbData);
                return result;
            }
            finally { LocalFree(output.pbData); }
        }
        finally { Marshal.FreeHGlobal(input.pbData); }
    }
}

/// <summary>
/// Motor completo do SLT Cloud Sync para Windows (.NET 10):
/// - Banco SQLite isolado (`cloud-sync.db`), blobs atômicos (`CloudSyncBlobs/<sha256>`),
///   sessão SLT cifrada com DPAPI (`cloud-sync-session.dpapi`).
/// - OAuth seguro pelo navegador padrão com PKCE S256 + callback loopback em `127.0.0.1:<porta>`.
/// - Upload resumable e download direto do Google Drive com validação SHA-256.
/// - Backup portátil `.sltbackup` 100% funcional mesmo sem conta Google.
/// </summary>
public sealed partial class WindowsCloudSyncService
{
    private const string DefaultApiBase = "https://converter.smellsliketech.com.br";
    private readonly string rootDir;
    private readonly string dbPath;
    private readonly string blobsDir;
    private readonly string sessionFilePath;
    private readonly HttpClient http;
    private readonly string apiBase;
    private readonly SemaphoreSlim syncLock = new(1, 1);
    private readonly object ctsGate = new();
    private CancellationTokenSource? activeSyncCts;
    private int syncRunningFlag;
    private long completionEventSeq;

    public event Action<WindowsSyncProgress>? ProgressChanged;
    public event Action<WindowsSyncCompletedEvent>? SyncCompleted;
    public event Action<bool>? OperationStarted;
    public WindowsSyncProgress? CurrentProgress { get; private set; }
    public WindowsSyncCompletedEvent? LastCompletionEvent { get; private set; }
    public bool IsSyncRunning => Volatile.Read(ref syncRunningFlag) != 0;
    /// <summary>A operação em curso foi disparada sozinha (salvamento no estúdio): a UI não mostra avisos de início nem de sucesso.</summary>
    public bool IsAutomaticRun => Volatile.Read(ref automaticRunFlag) != 0;
    private int automaticRunFlag;

    private void ReportProgress(
        string phase,
        string detail,
        double percent,
        long bytesTransferred,
        long totalBytes,
        WindowsSpeedTracker? speed = null,
        bool isActive = true)
    {
        double? bps = null;
        double? eta = null;
        if (isActive && speed is not null && totalBytes > 0)
        {
            (bps, eta) = speed.Compute(bytesTransferred, totalBytes);
        }
        var clamped = totalBytes > 0 && bytesTransferred < totalBytes
            ? Math.Clamp(percent, 0, 99.9)
            : Math.Clamp(percent, 0, 100);
        var snap = new WindowsSyncProgress(phase, detail, clamped, bytesTransferred, totalBytes, eta, bps, isActive);
        CurrentProgress = isActive ? snap : null;
        try { ProgressChanged?.Invoke(snap); } catch { /* ouvinte UI descartado */ }
    }

    private void RaiseSyncCompleted(bool success, string message, WindowsCloudQuota? quota = null)
    {
        var ev = new WindowsSyncCompletedEvent(Interlocked.Increment(ref completionEventSeq), success, message, quota, IsAutomaticRun);
        LastCompletionEvent = ev;
        try { SyncCompleted?.Invoke(ev); } catch { /* ouvinte UI descartado */ }
    }

    private static string CleanedText(int cleaned) =>
        cleaned > 0 ? $" {cleaned} cópia(s) repetida(s) foram para a Lixeira (recuperáveis por 90 dias)." : "";

    public bool StartBackgroundSync() => StartBackgroundOperation(isBackup: false, automatic: false);
    public bool StartBackgroundBackup() => StartBackgroundOperation(isBackup: true, automatic: false);
    /// <summary>Sincronização disparada pelo app (exclusão num estúdio, abertura): em segundo plano, sem balões.</summary>
    public bool StartAutomaticSync() => StartBackgroundOperation(isBackup: false, automatic: true);

    // ---- "A cada alteração": cada salvamento do estúdio agenda um envio em segundo plano ----

    /// <summary>Espera depois do último salvamento antes de enviar, para juntar alterações seguidas (arrastar volume etc.).</summary>
    public static TimeSpan ChangeDebounce { get; set; } = TimeSpan.FromSeconds(4);
    private readonly object changeGate = new();
    private Timer? changeTimer;
    private int pendingChangeFlag;

    /// <summary>
    /// Chamado pelos estúdios depois de gravar um projeto. Com a conta ligada e o agendamento "A cada alteração",
    /// agenda uma sincronização silenciosa em segundo plano. A indexação relê só o que mudou: numa mudança de
    /// volume, efeito ou corte, apenas o projeto.json é lido; mídias novas (faixas separadas, restauração) são
    /// lidas e enviadas uma vez. Nunca bloqueia quem chamou.
    /// </summary>
    public void NotifyProjectSaved()
    {
        if (session is null || session.DeletionPending) return;
        lock (changeGate)
        {
            changeTimer ??= new Timer(_ => FireChangeSync(), null, Timeout.Infinite, Timeout.Infinite);
            changeTimer.Change(ChangeDebounce, Timeout.InfiniteTimeSpan);
        }
    }

    private void FireChangeSync()
    {
        if (session is null || session.DeletionPending) return;
        // O agendamento é conferido aqui, fora da thread da interface (o estúdio salva a cada ajuste).
        try { if (LoadAutoBackupConfig().Schedule != "on_change") return; } catch { return; }
        if (IsSyncRunning || !StartBackgroundOperation(isBackup: false, automatic: true))
        {
            // Já há uma sincronização: a alteração vai na seguinte, logo que esta acabar.
            Volatile.Write(ref pendingChangeFlag, 1);
        }
    }

    private bool StartBackgroundOperation(bool isBackup, bool automatic)
    {
        if (session?.DeletionPending == true)
            return false;
        if (Interlocked.CompareExchange(ref syncRunningFlag, 1, 0) != 0)
            return false;
        Volatile.Write(ref automaticRunFlag, automatic ? 1 : 0);
        if (automatic) Volatile.Write(ref pendingChangeFlag, 0);

        try { OperationStarted?.Invoke(isBackup); } catch { /* ouvinte descartado */ }

        var cts = new CancellationTokenSource();
        lock (ctsGate) { activeSyncCts = cts; }

        _ = Task.Run(async () =>
        {
            try
            {
                if (isBackup)
                {
                    var sync = await SyncNowCoreAsync(cts.Token).ConfigureAwait(false);
                    var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                    var cfg = LoadAutoBackupConfig();
                    SaveAutoBackupConfig(cfg with { LastBackupAtMs = now, LastSyncAtMs = now });
                    var totalActive = ListProjects().Count(p => p.Lifecycle == "ACTIVE");
                    RaiseSyncCompleted(
                        true,
                        $"Backup na nuvem concluído: {sync.PushedProjects} enviado(s), {sync.PulledProjects} recebido(s), {totalActive} projeto(s) protegido(s) no Google Drive.{CleanedText(sync.CleanedDuplicates)}",
                        sync.Quota);
                }
                else
                {
                    var sync = await SyncNowCoreAsync(cts.Token).ConfigureAwait(false);
                    RaiseSyncCompleted(
                        true,
                        $"Sincronização e backup concluídos: {sync.PushedProjects} enviado(s), {sync.PulledProjects} recebido(s).{CleanedText(sync.CleanedDuplicates)}",
                        sync.Quota);
                }
            }
            catch (OperationCanceledException)
            {
                RaiseSyncCompleted(false, "Sincronização cancelada.");
            }
            catch (Exception ex)
            {
                RaiseSyncCompleted(false, ex.Message);
            }
            finally
            {
                lock (ctsGate)
                {
                    if (ReferenceEquals(activeSyncCts, cts)) activeSyncCts = null;
                }
                cts.Dispose();
                Volatile.Write(ref automaticRunFlag, 0);
                Volatile.Write(ref syncRunningFlag, 0);
                if (Interlocked.Exchange(ref pendingChangeFlag, 0) != 0)
                {
                    lock (changeGate)
                    {
                        changeTimer ??= new Timer(_ => FireChangeSync(), null, Timeout.Infinite, Timeout.Infinite);
                        changeTimer.Change(ChangeDebounce, Timeout.InfiniteTimeSpan);
                    }
                }
            }
        });
        return true;
    }

    public void CancelActiveSync()
    {
        lock (ctsGate)
        {
            try { activeSyncCts?.Cancel(); } catch { }
        }
    }

    private WindowsCloudSession? session;
    private string? googleAccessToken;
    private DateTimeOffset googleTokenExpiresAt = DateTimeOffset.MinValue;

    public async Task<string> GetGoogleAccessTokenAsync(bool forceRefresh = false, CancellationToken ct = default)
    {
        if (session is null) throw new InvalidOperationException("Conta Google não conectada.");
        if (!forceRefresh && !string.IsNullOrEmpty(googleAccessToken) && DateTimeOffset.UtcNow < googleTokenExpiresAt.AddSeconds(-60))
            return googleAccessToken;
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/auth/access-token");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
        using var res = await http.SendAsync(req, ct);
        res.EnsureSuccessStatusCode();
        var doc = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))!.AsObject();
        googleAccessToken = doc["accessToken"]!.GetValue<string>();
        var exp = doc["expiresIn"]?.GetValue<int>() ?? 3000;
        googleTokenExpiresAt = DateTimeOffset.UtcNow.AddSeconds(exp);
        return googleAccessToken;
    }

    public WindowsCloudSyncService(string rootDirectory, HttpClient? httpClient = null, string? apiBaseUrl = null)
    {
        rootDir = rootDirectory;
        Directory.CreateDirectory(rootDir);
        dbPath = Path.Combine(rootDir, "cloud-sync.db");
        blobsDir = Path.Combine(rootDir, "CloudSyncBlobs");
        Directory.CreateDirectory(blobsDir);
        sessionFilePath = Path.Combine(rootDir, "cloud-sync-session.dpapi");
        http = httpClient ?? new HttpClient();
        apiBase = (apiBaseUrl ?? Environment.GetEnvironmentVariable("SLT_CLOUD_SYNC_API") ?? DefaultApiBase).TrimEnd('/');
        InitDatabase();
        session = LoadSessionFromDpapi();
    }

    public WindowsCloudSession? CurrentSession => session;
    public string AccountScope => session?.AccountId ?? "local";

    private SqliteConnection OpenDb()
    {
        var conn = new SqliteConnection($"Data Source={dbPath};Mode=ReadWriteCreate");
        conn.Open();
        using var pragma = conn.CreateCommand();
        pragma.CommandText = "PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000; PRAGMA foreign_keys=ON;";
        pragma.ExecuteNonQuery();
        return conn;
    }

    private void InitDatabase()
    {
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            CREATE TABLE IF NOT EXISTS projects (
                account_scope TEXT NOT NULL,
                project_id TEXT NOT NULL,
                module_id TEXT NOT NULL,
                title TEXT NOT NULL,
                lifecycle TEXT NOT NULL,
                sync_state TEXT NOT NULL,
                head_revision_id TEXT,
                conflict_heads_json TEXT NOT NULL DEFAULT '[]',
                revision_ids_json TEXT NOT NULL DEFAULT '[]',
                local_available INTEGER NOT NULL DEFAULT 1,
                keep_offline INTEGER NOT NULL DEFAULT 1,
                updated_at TEXT NOT NULL,
                last_synced_at TEXT,
                last_error TEXT,
                estimated_bytes INTEGER NOT NULL DEFAULT 0,
                migration_id TEXT,
                PRIMARY KEY (account_scope, project_id)
            );
            CREATE TABLE IF NOT EXISTS revisions (
                revision_id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL,
                manifest_json TEXT NOT NULL,
                drive_file_id TEXT,
                pinned INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS settings (
                account_scope TEXT NOT NULL,
                composite_key TEXT NOT NULL,
                record_json TEXT NOT NULL,
                PRIMARY KEY (account_scope, composite_key)
            );
            CREATE TABLE IF NOT EXISTS trash (
                account_scope TEXT NOT NULL,
                project_id TEXT NOT NULL,
                module_id TEXT NOT NULL,
                title TEXT NOT NULL,
                last_revision_id TEXT NOT NULL,
                deleted_at TEXT NOT NULL,
                deleted_at_ms INTEGER NOT NULL,
                purge_after TEXT NOT NULL,
                purge_after_ms INTEGER NOT NULL,
                lifecycle TEXT NOT NULL,
                generation INTEGER NOT NULL,
                estimated_bytes INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (account_scope, project_id)
            );
            CREATE TABLE IF NOT EXISTS tombstones (
                account_scope TEXT NOT NULL,
                entity_id TEXT NOT NULL,
                entity_kind TEXT NOT NULL,
                generation INTEGER NOT NULL,
                sequence INTEGER NOT NULL,
                purged_at TEXT NOT NULL,
                PRIMARY KEY (account_scope, entity_id)
            );
            CREATE TABLE IF NOT EXISTS outbox (
                op_id TEXT PRIMARY KEY,
                account_scope TEXT NOT NULL,
                kind TEXT NOT NULL,
                entity_id TEXT NOT NULL,
                base_revision_id TEXT,
                payload_json TEXT NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL,
                last_error TEXT,
                resumable_sessions_json TEXT NOT NULL DEFAULT '{}',
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS blobs (
                sha256 TEXT PRIMARY KEY,
                bytes INTEGER NOT NULL,
                drive_file_id TEXT,
                last_accessed_ms INTEGER NOT NULL
            );
            """;
        cmd.ExecuteNonQuery();
    }

    private void SaveSessionToDpapi(WindowsCloudSession? value)
    {
        if (value is null)
        {
            if (File.Exists(sessionFilePath)) File.Delete(sessionFilePath);
            return;
        }
        var json = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(value));
        var protectedBytes = WindowsDpapiVault.Protect(json);
        var tmp = sessionFilePath + ".tmp";
        File.WriteAllBytes(tmp, protectedBytes);
        File.Move(tmp, sessionFilePath, overwrite: true);
    }

    private WindowsCloudSession? LoadSessionFromDpapi()
    {
        if (!File.Exists(sessionFilePath)) return null;
        try
        {
            var raw = WindowsDpapiVault.Unprotect(File.ReadAllBytes(sessionFilePath));
            return JsonSerializer.Deserialize<WindowsCloudSession>(raw);
        }
        catch
        {
            return null;
        }
    }

    /// <summary>
    /// Autenticação OAuth segura pelo navegador padrão com PKCE S256 + loopback exclusivo 127.0.0.1.
    /// </summary>
    public async Task<WindowsCloudSession> SignInWithBrowserAsync(CancellationToken ct = default)
    {
        var verifier = Base64Url(RandomNumberGenerator.GetBytes(48));
        var challenge = Base64Url(SHA256.HashData(Encoding.UTF8.GetBytes(verifier)));

        // Escolhe porta efêmera livre em 127.0.0.1
        using var probe = new System.Net.Sockets.TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        var port = ((IPEndPoint)probe.LocalEndpoint).Port;
        probe.Stop();

        var callbackUrl = $"http://127.0.0.1:{port}/callback";
        using var listener = new HttpListener();
        listener.Prefixes.Add($"http://127.0.0.1:{port}/");
        listener.Start();

        var startUrl = $"{apiBase}/api/cloud-sync/v1/auth/start?platform=windows&challenge={Uri.EscapeDataString(challenge)}&callback={Uri.EscapeDataString(callbackUrl)}&consent=1";
        Process.Start(new ProcessStartInfo(startUrl) { UseShellExecute = true });

        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(TimeSpan.FromMinutes(5));
        using var reg = cts.Token.Register(() => { try { listener.Stop(); } catch { } });

        string? ticket = null;
        try
        {
            while (true)
            {
                var ctx = await listener.GetContextAsync();
                var reqPath = ctx.Request.Url?.AbsolutePath ?? "";
                if (!string.Equals(reqPath, "/callback", StringComparison.OrdinalIgnoreCase))
                {
                    // Ignora pedidos paralelos do navegador como /favicon.ico sem abortar o pareamento.
                    ctx.Response.StatusCode = 204;
                    ctx.Response.Close();
                    continue;
                }

                ticket = ctx.Request.QueryString["ticket"];
                var html = Encoding.UTF8.GetBytes("<!doctype html><html><body style='font-family:sans-serif;background:#111;color:#eee;padding:2rem'><h2>SLT Cloud Sync</h2><p>Autenticação concluída. Você já pode voltar para o Smells Like Tech Converter.</p></body></html>");
                ctx.Response.ContentType = "text/html; charset=utf-8";
                ctx.Response.ContentLength64 = html.Length;
                await ctx.Response.OutputStream.WriteAsync(html, cts.Token);
                ctx.Response.Close();
                break;
            }
        }
        finally
        {
            try { listener.Stop(); } catch { }
        }

        if (string.IsNullOrEmpty(ticket))
            throw new InvalidOperationException("Callback OAuth não retornou ticket de pareamento.");

        var exchBody = JsonSerializer.Serialize(new
        {
            ticket,
            codeVerifier = verifier,
            label = $"Windows · {Environment.MachineName}",
            appVersion = typeof(WindowsCloudSyncService).Assembly.GetName().Version?.ToString(3) ?? "0.9.33",
        });
        using var exchRes = await http.PostAsync($"{apiBase}/api/cloud-sync/v1/auth/device/exchange", new StringContent(exchBody, Encoding.UTF8, "application/json"), ct);
        exchRes.EnsureSuccessStatusCode();
        var exchJson = JsonNode.Parse(await exchRes.Content.ReadAsStringAsync(ct))!.AsObject();
        var sessionToken = exchJson["sessionToken"]!.GetValue<string>();
        var deviceId = exchJson["deviceId"]!.GetValue<string>();
        var accountId = exchJson["accountId"]!.GetValue<string>();

        session = new WindowsCloudSession(sessionToken, accountId, deviceId, "***", CloudSyncConstants.DriveNamespaceProd, 1, true, "active");
        SaveSessionToDpapi(session);
        try { await RefreshSessionAsync(ct); } catch { /* sessão já persistida; atualização posterior completa os metadados */ }
        return session!;
    }

    public async Task<WindowsCloudSession?> RefreshSessionAsync(CancellationToken ct = default)
    {
        if (session is null) return null;
        using var req = new HttpRequestMessage(HttpMethod.Get, $"{apiBase}/api/cloud-sync/v1/session");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
        using var res = await http.SendAsync(req, ct);
        if (!res.IsSuccessStatusCode)
        {
            googleAccessToken = null;
            return null;
        }
        var data = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))!.AsObject();
        session = session with
        {
            AccountId = data["accountId"]!.GetValue<string>(),
            DeviceId = data["deviceId"]!.GetValue<string>(),
            EmailMasked = data["emailMasked"]?.GetValue<string>() ?? "***",
            DriveNamespace = data["driveNamespace"]?.GetValue<string>() ?? CloudSyncConstants.DriveNamespaceProd,
            Generation = data["generation"]?.GetValue<int>() ?? 1,
            MaintenanceEnabled = data["maintenanceEnabled"]?.GetValue<bool>() == true,
            GrantStatus = data["grantStatus"]?.GetValue<string>() ?? "active",
            DeletionPending = data["deletionPending"]?.GetValue<bool>() == true,
            DeletionRequestedAt = data["deletionRequestedAt"]?.GetValue<long?>(),
            DeletionScheduledFor = data["deletionScheduledFor"]?.GetValue<long?>(),
        };
        SaveSessionToDpapi(session);
        return session;
    }

    private static string ExtractApiErrorMessage(string body, string fallback)
    {
        try
        {
            if (JsonNode.Parse(body) is JsonObject obj)
            {
                var msg = obj["message"]?.GetValue<string>();
                if (!string.IsNullOrWhiteSpace(msg)) return msg;
                var err = obj["error"]?.GetValue<string>();
                if (!string.IsNullOrWhiteSpace(err)) return err;
            }
        }
        catch { /* corpo não é JSON */ }
        return fallback;
    }

    /// <summary>
    /// Solicita o envio do código aleatório de 8 caracteres para o e-mail da conta Google conectada.
    /// </summary>
    public async Task<WindowsDeletionRequestResult> RequestAccountDeletionAsync(CancellationToken ct = default)
    {
        var cur = session ?? throw new InvalidOperationException("Conta Google não conectada.");
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/account/delete/request")
        {
            Content = new StringContent("{}", Encoding.UTF8, "application/json"),
        };
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", cur.SessionToken);
        using var res = await http.SendAsync(req, ct).ConfigureAwait(false);
        var body = await res.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        if (!res.IsSuccessStatusCode)
            throw new InvalidOperationException(ExtractApiErrorMessage(body, "Não foi possível enviar o código de confirmação."));

        var data = JsonNode.Parse(body)!.AsObject();
        return new WindowsDeletionRequestResult(
            Sent: data["sent"]?.GetValue<bool>() == true,
            EmailMasked: data["emailMasked"]?.GetValue<string>() ?? cur.EmailMasked,
            ExpiresAt: data["expiresAt"]?.GetValue<long>() ?? 0,
            MaxAttempts: data["maxAttempts"]?.GetValue<int>() ?? 5);
    }

    /// <summary>
    /// Confirma o código de 8 caracteres e coloca a conta do SLT Cloud Sync em exclusão pendente por 30 dias.
    /// </summary>
    public async Task<WindowsDeletionConfirmResult> ConfirmAccountDeletionAsync(string code, CancellationToken ct = default)
    {
        var cur = session ?? throw new InvalidOperationException("Conta Google não conectada.");
        var payload = JsonSerializer.Serialize(new { code });
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/account/delete/confirm")
        {
            Content = new StringContent(payload, Encoding.UTF8, "application/json"),
        };
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", cur.SessionToken);
        using var res = await http.SendAsync(req, ct).ConfigureAwait(false);
        var body = await res.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        if (!res.IsSuccessStatusCode)
            throw new InvalidOperationException(ExtractApiErrorMessage(body, "Código incorreto ou vencido."));

        var data = JsonNode.Parse(body)!.AsObject();
        var reqAt = data["deletionRequestedAt"]?.GetValue<long>() ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var schedFor = data["deletionScheduledFor"]?.GetValue<long>() ?? 0;
        var label = data["scheduledDateLabel"]?.GetValue<string>() ?? "";

        CancelActiveSync();
        googleAccessToken = null;
        session = cur with
        {
            DeletionPending = true,
            DeletionRequestedAt = reqAt,
            DeletionScheduledFor = schedFor,
        };
        SaveSessionToDpapi(session);
        return new WindowsDeletionConfirmResult(true, reqAt, schedFor, label);
    }

    /// <summary>
    /// Desfaz a exclusão pendente dentro dos 30 dias e reativa a sincronização.
    /// </summary>
    public async Task<bool> CancelAccountDeletionAsync(CancellationToken ct = default)
    {
        var cur = session ?? throw new InvalidOperationException("Conta Google não conectada.");
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/account/delete/cancel")
        {
            Content = new StringContent("{}", Encoding.UTF8, "application/json"),
        };
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", cur.SessionToken);
        using var res = await http.SendAsync(req, ct).ConfigureAwait(false);
        var body = await res.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        if (!res.IsSuccessStatusCode)
            throw new InvalidOperationException(ExtractApiErrorMessage(body, "Não foi possível desfazer a exclusão."));

        var data = JsonNode.Parse(body)!.AsObject();
        session = cur with
        {
            DeletionPending = false,
            DeletionRequestedAt = null,
            DeletionScheduledFor = null,
        };
        SaveSessionToDpapi(session);
        return data["cancelled"]?.GetValue<bool>() == true;
    }

    public async Task LogoutThisDeviceAsync(CancellationToken ct = default)
    {
        if (session is not null)
        {
            try
            {
                using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/session/logout");
                req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
                await http.SendAsync(req, ct);
            }
            catch { /* offline ok */ }
        }
        session = null;
        googleAccessToken = null;
        SaveSessionToDpapi(null);
    }

    public (string Sha256, long Bytes) PutBlobAtomic(byte[] bytes, string? driveFileId = null)
    {
        var sha = CanonicalJson.Sha256Hex(bytes);
        var target = Path.Combine(blobsDir, sha);
        if (!File.Exists(target))
        {
            var tmp = target + $".{Guid.NewGuid():N}.tmp";
            File.WriteAllBytes(tmp, bytes);
            File.Move(tmp, target, overwrite: true);
        }
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            INSERT INTO blobs (sha256, bytes, drive_file_id, last_accessed_ms)
            VALUES ($s, $b, $d, $t)
            ON CONFLICT(sha256) DO UPDATE SET last_accessed_ms = excluded.last_accessed_ms,
                drive_file_id = COALESCE(excluded.drive_file_id, blobs.drive_file_id)
            """;
        cmd.Parameters.AddWithValue("$s", sha);
        cmd.Parameters.AddWithValue("$b", bytes.Length);
        cmd.Parameters.AddWithValue("$d", (object?)driveFileId ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        cmd.ExecuteNonQuery();
        return (sha, bytes.Length);
    }

    public byte[]? GetBlob(string sha256)
    {
        var path = Path.Combine(blobsDir, sha256);
        return File.Exists(path) ? File.ReadAllBytes(path) : null;
    }

    public string? GetBlobFilePath(string sha256)
    {
        var path = Path.Combine(blobsDir, sha256);
        return File.Exists(path) ? path : null;
    }

    private static string ComputeFileSha256(string filePath)
    {
        using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 65536);
        return Convert.ToHexStringLower(SHA256.HashData(fs));
    }

    // ---- Cache de SHA-256 por arquivo (caminho + tamanho + data): mídia que não mudou nunca é relida ----

    private string FileHashPath => Path.Combine(rootDir, "cloud-sync-file-hashes.json");
    private readonly object fileHashGate = new();
    private Dictionary<string, (long Size, long Mtime, string Sha)>? fileHashes;
    private bool fileHashesDirty;

    private Dictionary<string, (long Size, long Mtime, string Sha)> FileHashesLocked()
    {
        if (fileHashes is not null) return fileHashes;
        var map = new Dictionary<string, (long, long, string)>(StringComparer.OrdinalIgnoreCase);
        try
        {
            if (File.Exists(FileHashPath) && JsonNode.Parse(File.ReadAllText(FileHashPath, Encoding.UTF8)) is JsonObject o)
            {
                foreach (var (k, v) in o)
                {
                    if (v is JsonObject e && e["h"]?.GetValue<string>() is { Length: 64 } h)
                        map[k] = (e["s"]?.GetValue<long>() ?? -1, e["m"]?.GetValue<long>() ?? -1, h);
                }
            }
        }
        catch { /* cache corrompido: recomeça vazio */ }
        fileHashes = map;
        return map;
    }

    private static (long Size, long Mtime)? FileSignature(string path)
    {
        try
        {
            var fi = new FileInfo(path);
            return fi.Exists ? (fi.Length, fi.LastWriteTimeUtc.Ticks) : null;
        }
        catch { return null; }
    }

    /// <summary>SHA-256 do arquivo, reaproveitado quando tamanho e data não mudaram desde a última leitura.</summary>
    private string CachedSha256(string path)
    {
        var full = Path.GetFullPath(path);
        var sig = FileSignature(full);
        if (sig is { } before)
        {
            lock (fileHashGate)
            {
                if (FileHashesLocked().TryGetValue(full, out var e) && e.Size == before.Size && e.Mtime == before.Mtime)
                    return e.Sha;
            }
        }
        var sha = ComputeFileSha256(full);
        // Só guarda se o arquivo não mudou durante a leitura.
        if (sig is { } s0 && FileSignature(full) is { } s1 && s0 == s1)
        {
            lock (fileHashGate)
            {
                FileHashesLocked()[full] = (s1.Size, s1.Mtime, sha);
                fileHashesDirty = true;
            }
        }
        return sha;
    }

    private void RememberFileSha(string path, string sha)
    {
        var full = Path.GetFullPath(path);
        if (FileSignature(full) is not { } sig) return;
        lock (fileHashGate)
        {
            FileHashesLocked()[full] = (sig.Size, sig.Mtime, sha);
            fileHashesDirty = true;
        }
    }

    private void FlushFileHashes()
    {
        lock (fileHashGate)
        {
            if (!fileHashesDirty || fileHashes is null) return;
            if (fileHashes.Count > 4000)
            {
                foreach (var k in fileHashes.Keys.Where(k => !File.Exists(k)).ToList()) fileHashes.Remove(k);
            }
            var o = new JsonObject();
            foreach (var (k, v) in fileHashes) o[k] = new JsonObject { ["s"] = v.Size, ["m"] = v.Mtime, ["h"] = v.Sha };
            try
            {
                var tmp = FileHashPath + $".{Guid.NewGuid():N}.tmp";
                File.WriteAllText(tmp, o.ToJsonString(), Encoding.UTF8);
                File.Move(tmp, FileHashPath, overwrite: true);
                fileHashesDirty = false;
            }
            catch { /* tenta de novo na próxima */ }
        }
    }

    public (string Sha256, long Bytes) PutBlobFromFileAtomic(string sourceFilePath, string? knownSha256 = null, string? driveFileId = null)
    {
        var sha = string.IsNullOrEmpty(knownSha256) ? ComputeFileSha256(sourceFilePath) : knownSha256.ToLowerInvariant();
        var info = new FileInfo(sourceFilePath);
        var len = info.Length;
        var target = Path.Combine(blobsDir, sha);
        if (!File.Exists(target))
        {
            var tmp = target + $".{Guid.NewGuid():N}.tmp";
            try
            {
                using (var src = new FileStream(sourceFilePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 65536))
                using (var dst = new FileStream(tmp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 65536))
                {
                    src.CopyTo(dst, 65536);
                }
                File.Move(tmp, target, overwrite: true);
            }
            catch
            {
                try { if (File.Exists(tmp)) File.Delete(tmp); } catch { }
                throw;
            }
        }
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            INSERT INTO blobs (sha256, bytes, drive_file_id, last_accessed_ms)
            VALUES ($s, $b, $d, $t)
            ON CONFLICT(sha256) DO UPDATE SET last_accessed_ms = excluded.last_accessed_ms,
                drive_file_id = COALESCE(excluded.drive_file_id, blobs.drive_file_id)
            """;
        cmd.Parameters.AddWithValue("$s", sha);
        cmd.Parameters.AddWithValue("$b", len);
        cmd.Parameters.AddWithValue("$d", (object?)driveFileId ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        cmd.ExecuteNonQuery();
        return (sha, len);
    }

    private ProjectManifest SaveProjectLocalFromFiles(
        string moduleId,
        string title,
        JsonObject state,
        IReadOnlyList<(string Role, string Mime, string FilePath, string KnownSha256, string? OriginalName)> assets,
        string? projectId = null,
        string? migrationId = null,
        long editedAtMs = 0)
    {
        if (!CloudSyncConstants.RegisteredModules.TryGetValue(moduleId, out var reg))
            throw new ArgumentException($"Módulo não registrado: {moduleId}");

        var scope = AccountScope;
        var pid = projectId ?? Guid.NewGuid().ToString();
        var existing = GetProject(pid);
        var baseRev = existing?.HeadRevisionId;
        var stateBytes = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(state));
        var (stateSha, stateLen) = PutBlobAtomic(stateBytes);

        var assetRefs = new List<ProjectAssetRef>(assets.Count);
        long totalBytes = stateLen;
        foreach (var a in assets)
        {
            var (sha, len) = PutBlobFromFileAtomic(a.FilePath, a.KnownSha256);
            totalBytes += len;
            assetRefs.Add(new ProjectAssetRef
            {
                AssetId = Guid.NewGuid().ToString(),
                Sha256 = sha,
                Bytes = len,
                Mime = a.Mime,
                Role = a.Role,
                Required = true,
                OriginalName = a.OriginalName is null ? null : Path.GetFileName(a.OriginalName),
            });
        }

        var manifest = new ProjectManifest
        {
            ProjectId = pid,
            ModuleId = moduleId,
            ModuleSchemaVersion = reg.SchemaVersion,
            Title = title.Length > 256 ? title[..256] : title,
            CreatedAt = DateTimeOffset.UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fffZ"),
            RevisionId = Guid.NewGuid().ToString(),
            Parents = baseRev is null ? [] : [baseRev],
            AuthorDeviceId = session?.DeviceId ?? Guid.NewGuid().ToString(),
            StateObject = new StateObjectRef { Sha256 = stateSha, Bytes = stateLen },
            Assets = assetRefs,
            RequiredCapabilities = [reg.Capabilities[0]],
            OptionalCapabilities = [.. reg.Capabilities.Skip(1)],
            Extensions = new JsonObject { ["editedAtMs"] = editedAtMs > 0 ? editedAtMs : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() },
        };

        var revIds = existing is null ? new List<string>() : JsonSerializer.Deserialize<List<string>>(existing.RevisionIdsJson) ?? [];
        revIds.Add(manifest.RevisionId);

        using var conn = OpenDb();
        using var tx = conn.BeginTransaction();

        using (var rCmd = conn.CreateCommand())
        {
            rCmd.Transaction = tx;
            rCmd.CommandText = "INSERT OR REPLACE INTO revisions (revision_id, project_id, manifest_json, pinned) VALUES ($r, $p, $m, 0)";
            rCmd.Parameters.AddWithValue("$r", manifest.RevisionId);
            rCmd.Parameters.AddWithValue("$p", pid);
            rCmd.Parameters.AddWithValue("$m", CanonicalJson.SerializeObject(manifest));
            rCmd.ExecuteNonQuery();
        }

        var syncState = session is not null ? "queued" : "localOnly";
        using (var pCmd = conn.CreateCommand())
        {
            pCmd.Transaction = tx;
            pCmd.CommandText = """
                INSERT OR REPLACE INTO projects
                (account_scope, project_id, module_id, title, lifecycle, sync_state, head_revision_id, conflict_heads_json, revision_ids_json, local_available, keep_offline, updated_at, last_synced_at, last_error, estimated_bytes, migration_id)
                VALUES ($sc, $id, $mod, $tit, 'ACTIVE', $st, $head, $conf, $revs, 1, 1, $upd, $ls, NULL, $bytes, $mig)
                """;
            pCmd.Parameters.AddWithValue("$sc", scope);
            pCmd.Parameters.AddWithValue("$id", pid);
            pCmd.Parameters.AddWithValue("$mod", moduleId);
            pCmd.Parameters.AddWithValue("$tit", manifest.Title);
            pCmd.Parameters.AddWithValue("$st", syncState);
            pCmd.Parameters.AddWithValue("$head", manifest.RevisionId);
            pCmd.Parameters.AddWithValue("$conf", existing?.ConflictHeadsJson ?? "[]");
            pCmd.Parameters.AddWithValue("$revs", JsonSerializer.Serialize(revIds));
            pCmd.Parameters.AddWithValue("$upd", manifest.CreatedAt);
            pCmd.Parameters.AddWithValue("$ls", (object?)existing?.LastSyncedAt ?? DBNull.Value);
            pCmd.Parameters.AddWithValue("$bytes", totalBytes);
            pCmd.Parameters.AddWithValue("$mig", (object?)(migrationId ?? existing?.MigrationId) ?? DBNull.Value);
            pCmd.ExecuteNonQuery();
        }

        if (session is not null)
        {
            var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            using var oCmd = conn.CreateCommand();
            oCmd.Transaction = tx;
            oCmd.CommandText = """
                INSERT INTO outbox (op_id, account_scope, kind, entity_id, base_revision_id, payload_json, attempts, status, created_at_ms, updated_at_ms)
                VALUES ($op, $sc, 'project', $ent, $base, $pay, 0, 'queued', $now, $now)
                """;
            oCmd.Parameters.AddWithValue("$op", Guid.NewGuid().ToString());
            oCmd.Parameters.AddWithValue("$sc", scope);
            oCmd.Parameters.AddWithValue("$ent", pid);
            oCmd.Parameters.AddWithValue("$base", (object?)baseRev ?? DBNull.Value);
            oCmd.Parameters.AddWithValue("$pay", JsonSerializer.Serialize(new { projectId = pid, revisionId = manifest.RevisionId }));
            oCmd.Parameters.AddWithValue("$now", nowMs);
            oCmd.ExecuteNonQuery();
        }

        tx.Commit();
        return manifest;
    }

    public ProjectManifest SaveProjectLocal(
        string moduleId,
        string title,
        JsonObject state,
        IReadOnlyList<(string Role, string Mime, byte[] Bytes, string? OriginalName)>? assets = null,
        string? projectId = null,
        string? migrationId = null)
    {
        if (!CloudSyncConstants.RegisteredModules.TryGetValue(moduleId, out var reg))
            throw new ArgumentException($"Módulo não registrado: {moduleId}");

        var scope = AccountScope;
        var pid = projectId ?? Guid.NewGuid().ToString();
        var existing = GetProject(pid);
        var baseRev = existing?.HeadRevisionId;
        var stateBytes = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(state));
        var (stateSha, stateLen) = PutBlobAtomic(stateBytes);

        var assetRefs = new List<ProjectAssetRef>();
        long totalBytes = stateLen;
        if (assets is not null)
        {
            foreach (var a in assets)
            {
                var (sha, len) = PutBlobAtomic(a.Bytes);
                totalBytes += len;
                assetRefs.Add(new ProjectAssetRef
                {
                    AssetId = Guid.NewGuid().ToString(),
                    Sha256 = sha,
                    Bytes = len,
                    Mime = a.Mime,
                    Role = a.Role,
                    Required = true,
                    OriginalName = a.OriginalName is null ? null : Path.GetFileName(a.OriginalName),
                });
            }
        }

        var manifest = new ProjectManifest
        {
            ProjectId = pid,
            ModuleId = moduleId,
            ModuleSchemaVersion = reg.SchemaVersion,
            Title = title.Length > 256 ? title[..256] : title,
            CreatedAt = DateTimeOffset.UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fffZ"),
            RevisionId = Guid.NewGuid().ToString(),
            Parents = baseRev is null ? [] : [baseRev],
            AuthorDeviceId = session?.DeviceId ?? Guid.NewGuid().ToString(),
            StateObject = new StateObjectRef { Sha256 = stateSha, Bytes = stateLen },
            Assets = assetRefs,
            RequiredCapabilities = [reg.Capabilities[0]],
            OptionalCapabilities = [.. reg.Capabilities.Skip(1)],
        };

        var revIds = existing is null ? new List<string>() : JsonSerializer.Deserialize<List<string>>(existing.RevisionIdsJson) ?? [];
        revIds.Add(manifest.RevisionId);

        using var conn = OpenDb();
        using var tx = conn.BeginTransaction();

        using (var rCmd = conn.CreateCommand())
        {
            rCmd.Transaction = tx;
            rCmd.CommandText = "INSERT OR REPLACE INTO revisions (revision_id, project_id, manifest_json, pinned) VALUES ($r, $p, $m, 0)";
            rCmd.Parameters.AddWithValue("$r", manifest.RevisionId);
            rCmd.Parameters.AddWithValue("$p", pid);
            rCmd.Parameters.AddWithValue("$m", CanonicalJson.SerializeObject(manifest));
            rCmd.ExecuteNonQuery();
        }

        var syncState = session is not null ? "queued" : "localOnly";
        using (var pCmd = conn.CreateCommand())
        {
            pCmd.Transaction = tx;
            pCmd.CommandText = """
                INSERT OR REPLACE INTO projects
                (account_scope, project_id, module_id, title, lifecycle, sync_state, head_revision_id, conflict_heads_json, revision_ids_json, local_available, keep_offline, updated_at, last_synced_at, last_error, estimated_bytes, migration_id)
                VALUES ($sc, $id, $mod, $tit, 'ACTIVE', $st, $head, $conf, $revs, 1, 1, $upd, $ls, NULL, $bytes, $mig)
                """;
            pCmd.Parameters.AddWithValue("$sc", scope);
            pCmd.Parameters.AddWithValue("$id", pid);
            pCmd.Parameters.AddWithValue("$mod", moduleId);
            pCmd.Parameters.AddWithValue("$tit", manifest.Title);
            pCmd.Parameters.AddWithValue("$st", syncState);
            pCmd.Parameters.AddWithValue("$head", manifest.RevisionId);
            pCmd.Parameters.AddWithValue("$conf", existing?.ConflictHeadsJson ?? "[]");
            pCmd.Parameters.AddWithValue("$revs", JsonSerializer.Serialize(revIds));
            pCmd.Parameters.AddWithValue("$upd", manifest.CreatedAt);
            pCmd.Parameters.AddWithValue("$ls", (object?)existing?.LastSyncedAt ?? DBNull.Value);
            pCmd.Parameters.AddWithValue("$bytes", totalBytes);
            pCmd.Parameters.AddWithValue("$mig", (object?)(migrationId ?? existing?.MigrationId) ?? DBNull.Value);
            pCmd.ExecuteNonQuery();
        }

        if (session is not null)
        {
            var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            using var oCmd = conn.CreateCommand();
            oCmd.Transaction = tx;
            oCmd.CommandText = """
                INSERT INTO outbox (op_id, account_scope, kind, entity_id, base_revision_id, payload_json, attempts, status, created_at_ms, updated_at_ms)
                VALUES ($op, $sc, 'project', $ent, $base, $pay, 0, 'queued', $now, $now)
                """;
            oCmd.Parameters.AddWithValue("$op", Guid.NewGuid().ToString());
            oCmd.Parameters.AddWithValue("$sc", scope);
            oCmd.Parameters.AddWithValue("$ent", pid);
            oCmd.Parameters.AddWithValue("$base", (object?)baseRev ?? DBNull.Value);
            oCmd.Parameters.AddWithValue("$pay", JsonSerializer.Serialize(new { projectId = pid, revisionId = manifest.RevisionId }));
            oCmd.Parameters.AddWithValue("$now", nowMs);
            oCmd.ExecuteNonQuery();
        }

        tx.Commit();
        return manifest;
    }

    public WindowsCloudProject? GetProject(string projectId) =>
        ListProjects().FirstOrDefault(p => p.ProjectId == projectId);

    public List<WindowsCloudProject> ListProjects(string? moduleFilter = null, bool includePurged = false)
    {
        var list = new List<WindowsCloudProject>();
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        var purgedFilter = includePurged ? "" : " AND lifecycle != 'PURGED'";
        cmd.CommandText = moduleFilter is null
            ? $"SELECT * FROM projects WHERE account_scope = $sc{purgedFilter} ORDER BY updated_at DESC"
            : $"SELECT * FROM projects WHERE account_scope = $sc AND module_id = $mod{purgedFilter} ORDER BY updated_at DESC";
        cmd.Parameters.AddWithValue("$sc", AccountScope);
        if (moduleFilter is not null) cmd.Parameters.AddWithValue("$mod", moduleFilter);
        using var rd = cmd.ExecuteReader();
        while (rd.Read())
        {
            list.Add(new WindowsCloudProject(
                rd.GetString(1), rd.GetString(0), rd.GetString(2), rd.GetString(3),
                rd.GetString(4), rd.GetString(5), rd.IsDBNull(6) ? null : rd.GetString(6),
                rd.GetString(7), rd.GetString(8), rd.GetInt32(9) == 1, rd.GetInt32(10) == 1,
                rd.GetString(11), rd.IsDBNull(12) ? null : rd.GetString(12),
                rd.IsDBNull(13) ? null : rd.GetString(13), rd.GetInt64(14),
                rd.IsDBNull(15) ? null : rd.GetString(15)));
        }
        return list;
    }

    public List<WindowsCloudTrashItem> ListTrash(string? moduleFilter = null)
    {
        var list = new List<WindowsCloudTrashItem>();
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = moduleFilter is null
            ? "SELECT project_id, module_id, title, last_revision_id, deleted_at, deleted_at_ms, purge_after, purge_after_ms, lifecycle, generation, estimated_bytes FROM trash WHERE account_scope = $sc AND lifecycle != 'PURGED' ORDER BY deleted_at_ms DESC"
            : "SELECT project_id, module_id, title, last_revision_id, deleted_at, deleted_at_ms, purge_after, purge_after_ms, lifecycle, generation, estimated_bytes FROM trash WHERE account_scope = $sc AND module_id = $mod AND lifecycle != 'PURGED' ORDER BY deleted_at_ms DESC";
        cmd.Parameters.AddWithValue("$sc", AccountScope);
        if (moduleFilter is not null) cmd.Parameters.AddWithValue("$mod", moduleFilter);
        using var rd = cmd.ExecuteReader();
        while (rd.Read())
        {
            list.Add(new WindowsCloudTrashItem(
                rd.GetString(0), rd.GetString(1), rd.GetString(2), rd.GetString(3),
                rd.GetString(4), rd.GetInt64(5), rd.GetString(6), rd.GetInt64(7),
                rd.GetString(8), rd.GetInt32(9), rd.GetInt64(10)));
        }
        return list;
    }

    public void MoveToTrash(string projectId)
    {
        var proj = GetProject(projectId) ?? throw new InvalidOperationException("Projeto não encontrado.");
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var purgeAfterMs = CloudSyncConstants.ComputeTrashPurgeAfter(nowMs);
        using var conn = OpenDb();
        using var tx = conn.BeginTransaction();
        using (var u = conn.CreateCommand())
        {
            u.Transaction = tx;
            u.CommandText = "UPDATE projects SET lifecycle = 'TRASHED', sync_state = $st WHERE account_scope = $sc AND project_id = $id";
            u.Parameters.AddWithValue("$st", session is not null ? "queued" : "trashed");
            u.Parameters.AddWithValue("$sc", AccountScope);
            u.Parameters.AddWithValue("$id", projectId);
            u.ExecuteNonQuery();
        }
        using (var ins = conn.CreateCommand())
        {
            ins.Transaction = tx;
            ins.CommandText = """
                INSERT OR REPLACE INTO trash (account_scope, project_id, module_id, title, last_revision_id, deleted_at, deleted_at_ms, purge_after, purge_after_ms, lifecycle, generation, estimated_bytes)
                VALUES ($sc, $id, $mod, $tit, $rev, $da, $dams, $pa, $pams, 'TRASHED', $gen, $bytes)
                """;
            ins.Parameters.AddWithValue("$sc", AccountScope);
            ins.Parameters.AddWithValue("$id", proj.ProjectId);
            ins.Parameters.AddWithValue("$mod", proj.ModuleId);
            ins.Parameters.AddWithValue("$tit", proj.Title);
            ins.Parameters.AddWithValue("$rev", proj.HeadRevisionId ?? "");
            ins.Parameters.AddWithValue("$da", DateTimeOffset.FromUnixTimeMilliseconds(nowMs).ToString("yyyy-MM-ddTHH:mm:ss.fffZ"));
            ins.Parameters.AddWithValue("$dams", nowMs);
            ins.Parameters.AddWithValue("$pa", DateTimeOffset.FromUnixTimeMilliseconds(purgeAfterMs).ToString("yyyy-MM-ddTHH:mm:ss.fffZ"));
            ins.Parameters.AddWithValue("$pams", purgeAfterMs);
            ins.Parameters.AddWithValue("$gen", session?.Generation ?? 1);
            ins.Parameters.AddWithValue("$bytes", proj.EstimatedBytes);
            ins.ExecuteNonQuery();
        }
        tx.Commit();
    }

    /// <summary>
    /// Apaga só a cópia deste PC de um projeto que já está no SLT Cloud. A nuvem, os outros aparelhos e a
    /// Lixeira não mudam; o projeto aparece como "Só na nuvem" e pode ser baixado de novo com <see cref="DownloadToDevice"/>.
    /// Devolve <c>false</c> se o projeto ainda não tem cópia confirmada na nuvem (aí só a Lixeira é segura).
    /// </summary>
    public bool RemoveFromDevice(string projectId)
    {
        var p = GetProject(projectId);
        if (p is null || p.Lifecycle != "ACTIVE" || !p.InCloud) return false;
        var dir = MaterializedDirFor(projectId, p.ModuleId);
        if (dir is not null && Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        SetDeviceRemoved(projectId, true);
        ForgetDisk(projectId);
        return true;
    }

    /// <summary>O projeto ativo como o SLT Cloud o conhece (para a pergunta de exclusão dos estúdios).</summary>
    public WindowsCloudProject? FindActiveProject(string projectId) =>
        GetProject(projectId) is { Lifecycle: "ACTIVE" } p ? p : null;

    /// <summary>
    /// "Do SLT Cloud também" pela lista de um estúdio: Lixeira de 90 dias (sai de todos os aparelhos na próxima
    /// sincronização) e a cópia deste PC é apagada na hora, para sumir da lista do estúdio.
    /// </summary>
    public void MoveToTrashAndRemoveLocal(string projectId)
    {
        var p = GetProject(projectId);
        if (p is null) return;
        MoveToTrash(projectId);
        var dir = MaterializedDirFor(projectId, p.ModuleId);
        if (dir is not null && Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        ForgetDisk(projectId);
    }

    /// <summary>Volta a baixar neste PC um projeto tirado com <see cref="RemoveFromDevice"/> (na próxima sincronização).</summary>
    public void DownloadToDevice(string projectId) => SetDeviceRemoved(projectId, false);

    private void SetDeviceRemoved(string projectId, bool removed)
    {
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = removed
            ? "UPDATE projects SET local_available = 0, sync_state = 'remoteOnly' WHERE account_scope = $sc AND project_id = $id"
            : "UPDATE projects SET local_available = 1, sync_state = CASE WHEN sync_state = 'remoteOnly' THEN 'synced' ELSE sync_state END WHERE account_scope = $sc AND project_id = $id AND local_available = 0";
        cmd.Parameters.AddWithValue("$sc", AccountScope);
        cmd.Parameters.AddWithValue("$id", projectId);
        cmd.ExecuteNonQuery();
    }

    /// <summary>Só para testes: simula que todos os projetos já foram confirmados na nuvem.</summary>
    internal void MarkSyncedForTests()
    {
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = "UPDATE projects SET sync_state = 'synced' WHERE account_scope = $sc AND lifecycle = 'ACTIVE'";
        cmd.Parameters.AddWithValue("$sc", AccountScope);
        cmd.ExecuteNonQuery();
    }

    private void UpsertTrashRow(string projectId, string moduleId, string title, string lastRevisionId, long deletedAtMs, long purgeAfterMs, long estimatedBytes)
    {
        var purgeAt = purgeAfterMs > 0 ? purgeAfterMs : CloudSyncConstants.ComputeTrashPurgeAfter(deletedAtMs);
        using var conn = OpenDb();
        using var ins = conn.CreateCommand();
        ins.CommandText = """
            INSERT OR REPLACE INTO trash (account_scope, project_id, module_id, title, last_revision_id, deleted_at, deleted_at_ms, purge_after, purge_after_ms, lifecycle, generation, estimated_bytes)
            VALUES ($sc, $id, $mod, $tit, $rev, $da, $dams, $pa, $pams, 'TRASHED', $gen, $bytes)
            """;
        ins.Parameters.AddWithValue("$sc", AccountScope);
        ins.Parameters.AddWithValue("$id", projectId);
        ins.Parameters.AddWithValue("$mod", moduleId);
        ins.Parameters.AddWithValue("$tit", title);
        ins.Parameters.AddWithValue("$rev", lastRevisionId);
        ins.Parameters.AddWithValue("$da", DateTimeOffset.FromUnixTimeMilliseconds(deletedAtMs).ToString("yyyy-MM-ddTHH:mm:ss.fffZ"));
        ins.Parameters.AddWithValue("$dams", deletedAtMs);
        ins.Parameters.AddWithValue("$pa", DateTimeOffset.FromUnixTimeMilliseconds(purgeAt).ToString("yyyy-MM-ddTHH:mm:ss.fffZ"));
        ins.Parameters.AddWithValue("$pams", purgeAt);
        ins.Parameters.AddWithValue("$gen", session?.Generation ?? 1);
        ins.Parameters.AddWithValue("$bytes", estimatedBytes);
        ins.ExecuteNonQuery();
    }

    private static long ParseIsoMs(string? iso) =>
        DateTimeOffset.TryParse(iso, System.Globalization.CultureInfo.InvariantCulture,
            System.Globalization.DateTimeStyles.AssumeUniversal, out var d) ? d.ToUnixTimeMilliseconds() : 0;

    /// <summary>Instante da edição de uma revisão: <c>extensions.editedAtMs</c> do manifesto, senão a data de criação.</summary>
    private static long EditedAtOf(JsonObject? manifest, long fallbackMs = 0)
    {
        if (manifest is null) return fallbackMs;
        var ext = (manifest["extensions"] as JsonObject)?["editedAtMs"];
        if (ext is JsonValue ev && ev.TryGetValue<long>(out var e) && e > 0) return e;
        if (manifest["editedAtMs"] is JsonValue tv && tv.TryGetValue<long>(out var t) && t > 0) return t;
        var created = ParseIsoMs(manifest["createdAt"]?.GetValue<string>());
        return created > 0 ? created : fallbackMs;
    }

    /// <summary>Projeto excluído que foi editado depois: volta a ficar ativo (sem lixeira nem tombstone locais).</summary>
    private void ResurrectLocally(string projectId)
    {
        using var conn = OpenDb();
        using var tx = conn.BeginTransaction();
        foreach (var sql in new[]
        {
            "DELETE FROM trash WHERE account_scope = $sc AND project_id = $id",
            "DELETE FROM tombstones WHERE account_scope = $sc AND entity_id = $id",
            "UPDATE projects SET lifecycle = 'ACTIVE', sync_state = 'queued', head_revision_id = CASE WHEN lifecycle IN ('PURGED','PURGE_PENDING') THEN NULL ELSE head_revision_id END WHERE account_scope = $sc AND project_id = $id",
        })
        {
            using var cmd = conn.CreateCommand();
            cmd.Transaction = tx;
            cmd.CommandText = sql;
            cmd.Parameters.AddWithValue("$sc", AccountScope);
            cmd.Parameters.AddWithValue("$id", projectId);
            cmd.ExecuteNonQuery();
        }
        tx.Commit();
    }

    private void AddTombstone(string projectId, long purgedAtMs)
    {
        using var conn = OpenDb();
        using var tomb = conn.CreateCommand();
        tomb.CommandText = "INSERT OR REPLACE INTO tombstones (account_scope, entity_id, entity_kind, generation, sequence, purged_at) VALUES ($sc, $id, 'project', $gen, 0, $at)";
        tomb.Parameters.AddWithValue("$sc", AccountScope);
        tomb.Parameters.AddWithValue("$id", projectId);
        tomb.Parameters.AddWithValue("$gen", session?.Generation ?? 1);
        tomb.Parameters.AddWithValue("$at", DateTimeOffset.FromUnixTimeMilliseconds(purgedAtMs).ToString("yyyy-MM-ddTHH:mm:ss.fffZ"));
        tomb.ExecuteNonQuery();
    }

    private void DeleteTrashRow(string projectId)
    {
        using var conn = OpenDb();
        using var del = conn.CreateCommand();
        del.CommandText = "DELETE FROM trash WHERE account_scope = $sc AND project_id = $id";
        del.Parameters.AddWithValue("$sc", AccountScope);
        del.Parameters.AddWithValue("$id", projectId);
        del.ExecuteNonQuery();
    }

    private void SetProjectState(string projectId, string lifecycle, string syncState)
    {
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = "UPDATE projects SET lifecycle = $lc, sync_state = $st WHERE account_scope = $sc AND project_id = $id";
        cmd.Parameters.AddWithValue("$lc", lifecycle);
        cmd.Parameters.AddWithValue("$st", syncState);
        cmd.Parameters.AddWithValue("$sc", AccountScope);
        cmd.Parameters.AddWithValue("$id", projectId);
        cmd.ExecuteNonQuery();
    }

    public void RestoreFromTrash(IEnumerable<string> projectIds)
    {
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        using var conn = OpenDb();
        using var tx = conn.BeginTransaction();
        foreach (var id in projectIds)
        {
            using var check = conn.CreateCommand();
            check.Transaction = tx;
            check.CommandText = "SELECT purge_after_ms, lifecycle FROM trash WHERE account_scope = $sc AND project_id = $id";
            check.Parameters.AddWithValue("$sc", AccountScope);
            check.Parameters.AddWithValue("$id", id);
            using var rd = check.ExecuteReader();
            if (!rd.Read()) continue;
            var purgeAfter = rd.GetInt64(0);
            var lc = rd.GetString(1);
            rd.Close();
            if (lc != "TRASHED" || CloudSyncConstants.IsTrashExpired(purgeAfter, nowMs)) continue;

            using var up = conn.CreateCommand();
            up.Transaction = tx;
            up.CommandText = "UPDATE projects SET lifecycle = 'ACTIVE', sync_state = $st WHERE account_scope = $sc AND project_id = $id";
            // A restauração na nuvem é enviada na próxima sincronização (sem rede na thread da interface).
            up.Parameters.AddWithValue("$st", session is not null ? "restorePending" : "localOnly");
            up.Parameters.AddWithValue("$sc", AccountScope);
            up.Parameters.AddWithValue("$id", id);
            up.ExecuteNonQuery();

            using var del = conn.CreateCommand();
            del.Transaction = tx;
            del.CommandText = "DELETE FROM trash WHERE account_scope = $sc AND project_id = $id";
            del.Parameters.AddWithValue("$sc", AccountScope);
            del.Parameters.AddWithValue("$id", id);
            del.ExecuteNonQuery();
        }
        tx.Commit();
    }

    public void PurgeFromTrash(IEnumerable<string> projectIds)
    {
        var nowStr = DateTimeOffset.UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fffZ");
        using var conn = OpenDb();
        using var tx = conn.BeginTransaction();
        foreach (var id in projectIds)
        {
            using var up = conn.CreateCommand();
            up.Transaction = tx;
            up.CommandText = "UPDATE projects SET lifecycle = 'PURGED', sync_state = CASE WHEN $hasSession = 1 AND sync_state != 'localOnly' THEN 'purgePending' ELSE 'purged' END WHERE account_scope = $sc AND project_id = $id";
            up.Parameters.AddWithValue("$hasSession", session is not null ? 1 : 0);
            up.Parameters.AddWithValue("$sc", AccountScope);
            up.Parameters.AddWithValue("$id", id);
            up.ExecuteNonQuery();

            using var del = conn.CreateCommand();
            del.Transaction = tx;
            del.CommandText = "DELETE FROM trash WHERE account_scope = $sc AND project_id = $id";
            del.Parameters.AddWithValue("$sc", AccountScope);
            del.Parameters.AddWithValue("$id", id);
            del.ExecuteNonQuery();

            using var tomb = conn.CreateCommand();
            tomb.Transaction = tx;
            tomb.CommandText = "INSERT OR REPLACE INTO tombstones (account_scope, entity_id, entity_kind, generation, sequence, purged_at) VALUES ($sc, $id, 'project', $gen, 0, $at)";
            tomb.Parameters.AddWithValue("$sc", AccountScope);
            tomb.Parameters.AddWithValue("$id", id);
            tomb.Parameters.AddWithValue("$gen", session?.Generation ?? 1);
            tomb.Parameters.AddWithValue("$at", nowStr);
            tomb.ExecuteNonQuery();
        }
        tx.Commit();
    }

    /// <summary>
    /// Exporta backup portátil `.sltbackup` / `.sltproject` completamente independente do Google Drive.
    /// </summary>
    public (string FilePath, string Sha256, int ProjectsCount) ExportPortableBackupToFile(
        string destinationPath,
        string kind = "full",
        string? password = null,
        bool includeTrash = false)
    {
        var projects = ListProjects().Where(p => p.Lifecycle == "ACTIVE" || (includeTrash && p.Lifecycle == "TRASHED")).ToList();
        var projectsArr = new JsonArray();
        var revisionsArr = new JsonArray();
        var objects = new Dictionary<string, byte[]>(StringComparer.Ordinal);

        using var conn = OpenDb();
        if (kind != "settings")
        {
            foreach (var p in projects)
            {
                projectsArr.Add(new JsonObject
                {
                    ["projectId"] = p.ProjectId,
                    ["moduleId"] = p.ModuleId,
                    ["title"] = p.Title,
                    ["headRevisionId"] = p.HeadRevisionId,
                    ["lifecycle"] = p.Lifecycle,
                });
                if (p.HeadRevisionId is null) continue;
                using var cmd = conn.CreateCommand();
                cmd.CommandText = "SELECT manifest_json FROM revisions WHERE revision_id = $r";
                cmd.Parameters.AddWithValue("$r", p.HeadRevisionId);
                var raw = cmd.ExecuteScalar() as string;
                if (raw is null) continue;
                var revNode = JsonNode.Parse(raw)!.AsObject();
                revisionsArr.Add(revNode);

                var stateSha = revNode["stateObject"]!["sha256"]!.GetValue<string>();
                if (!objects.ContainsKey(stateSha))
                {
                    var stateBytes = GetBlob(stateSha) ?? throw new InvalidOperationException($"Blob ausente localmente: {stateSha}");
                    objects[stateSha] = stateBytes;
                }
                if (revNode["assets"] is JsonArray assets)
                {
                    foreach (var a in assets)
                    {
                        var sha = a!["sha256"]!.GetValue<string>();
                        if (!objects.ContainsKey(sha))
                        {
                            var data = GetBlob(sha) ?? throw new InvalidOperationException($"Asset ausente localmente: {sha}");
                            objects[sha] = data;
                        }
                    }
                }
            }
        }

        var settingsArr = new JsonArray();
        using (var sCmd = conn.CreateCommand())
        {
            sCmd.CommandText = "SELECT record_json FROM settings WHERE account_scope = $sc";
            sCmd.Parameters.AddWithValue("$sc", AccountScope);
            using var rd = sCmd.ExecuteReader();
            while (rd.Read()) settingsArr.Add(JsonNode.Parse(rd.GetString(0))!);
        }

        var (archive, sha256, _, _) = PortableBackupCodec.Create(kind, projectsArr, revisionsArr, objects, settingsArr, password: password);
        var tmp = destinationPath + ".tmp";
        File.WriteAllBytes(tmp, archive);
        File.Move(tmp, destinationPath, overwrite: true);
        return (destinationPath, sha256, projectsArr.Count);
    }

    public BackupVerificationReport VerifyBackupFile(string path, string? password = null)
    {
        var verified = PortableBackupCodec.ReadAndVerify(File.ReadAllBytes(path), password);
        return verified.Report;
    }

    public int ImportPortableBackupFile(string path, string? password = null, bool copyOnConflict = true)
    {
        var verified = PortableBackupCodec.ReadAndVerify(File.ReadAllBytes(path), password);
        foreach (var (sha, bytes) in verified.Objects) PutBlobAtomic(bytes);

        var imported = 0;
        var revisionsById = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        if (verified.Manifest["revisions"] is JsonArray revs)
        {
            foreach (var r in revs)
            {
                if (r is JsonObject ro && ro["revisionId"]?.GetValue<string>() is { } rid)
                    revisionsById[rid] = ro;
            }
        }

        if (verified.Manifest["projects"] is JsonArray projs)
        {
            foreach (var pNode in projs)
            {
                if (pNode is not JsonObject po) continue;
                var origId = po["projectId"]!.GetValue<string>();
                var headId = po["headRevisionId"]?.GetValue<string>();
                if (headId is null || !revisionsById.TryGetValue(headId, out var rev)) continue;

                var existing = GetProject(origId);
                var needNewId = existing is not null && copyOnConflict;
                var targetId = needNewId ? Guid.NewGuid().ToString() : origId;
                var stateSha = rev["stateObject"]!["sha256"]!.GetValue<string>();
                var stateObj = JsonNode.Parse(verified.Objects[stateSha])!.AsObject();
                var assetsList = new List<(string Role, string Mime, byte[] Bytes, string? OriginalName)>();
                if (rev["assets"] is JsonArray aArr)
                {
                    foreach (var a in aArr)
                    {
                        var sha = a!["sha256"]!.GetValue<string>();
                        assetsList.Add((
                            a["role"]?.GetValue<string>() ?? "media",
                            a["mime"]?.GetValue<string>() ?? "application/octet-stream",
                            verified.Objects[sha],
                            a["originalName"]?.GetValue<string>()));
                    }
                }
                var title = rev["title"]?.GetValue<string>() ?? "Projeto importado";
                var modId = rev["moduleId"]!.GetValue<string>();
                SaveProjectLocal(
                    modId,
                    needNewId ? $"{title} (importado)" : title,
                    stateObj,
                    assetsList,
                    targetId);
                try
                {
                    var matAssets = new List<(string OriginalName, string BlobPath)>();
                    var matBySha = new Dictionary<string, string>(StringComparer.Ordinal);
                    if (rev["assets"] is JsonArray maArr)
                    {
                        foreach (var a in maArr)
                        {
                            var sha = a!["sha256"]!.GetValue<string>();
                            var bp = GetBlobFilePath(sha);
                            if (bp is null) continue;
                            matBySha[sha] = bp;
                            matAssets.Add((a["originalName"]?.GetValue<string>() ?? $"{sha[..12]}.bin", bp));
                        }
                    }
                    MaterializeProjectLocal(targetId, modId, verified.Objects[stateSha], matAssets, matBySha);
                }
                catch { /* materialização local opcional em fallback */ }
                imported++;
            }
        }
        return imported;
    }

    /// <summary>
    /// Descobre projetos locais existentes do Estúdio Musical (`<Root>\musica\<id>\projeto.json`)
    /// para o assistente de migração não-destrutiva.
    /// </summary>
    public List<(string MigrationId, string Title, string Folder, long Bytes)> DiscoverLocalMusicProjects()
    {
        var list = new List<(string, string, string, long)>();
        var musicDir = Path.Combine(rootDir, "musica");
        if (!Directory.Exists(musicDir)) return list;
        foreach (var dir in Directory.GetDirectories(musicDir))
        {
            var projFile = Path.Combine(dir, "projeto.json");
            if (!File.Exists(projFile)) continue;
            try
            {
                var doc = JsonNode.Parse(File.ReadAllText(projFile))?.AsObject();
                var title = doc?["title"]?.GetValue<string>() ?? doc?["titulo"]?.GetValue<string>() ?? Path.GetFileName(dir);
                var bytes = Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories).Sum(f => new FileInfo(f).Length);
                list.Add(($"win-music:{Path.GetFileName(dir)}", title, dir, bytes));
            }
            catch { /* ignora pasta inválida */ }
        }
        return list;
    }

    private string ConfigFilePath => Path.Combine(rootDir, "cloud-sync-config.json");

    public WindowsAutoBackupConfig LoadAutoBackupConfig()
    {
        if (!File.Exists(ConfigFilePath)) return new WindowsAutoBackupConfig();
        try
        {
            return JsonSerializer.Deserialize<WindowsAutoBackupConfig>(File.ReadAllText(ConfigFilePath)) ?? new WindowsAutoBackupConfig();
        }
        catch { return new WindowsAutoBackupConfig(); }
    }

    public void SaveAutoBackupConfig(WindowsAutoBackupConfig config)
    {
        var tmp = ConfigFilePath + ".tmp";
        File.WriteAllText(tmp, JsonSerializer.Serialize(config));
        File.Move(tmp, ConfigFilePath, overwrite: true);
    }

    public async Task<WindowsCloudQuota> FetchDriveQuotaAsync(CancellationToken ct = default)
    {
        var token = await GetGoogleAccessTokenAsync(false, ct);
        using var req = new HttpRequestMessage(HttpMethod.Get, "https://www.googleapis.com/drive/v3/about?fields=storageQuota");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        using var res = await http.SendAsync(req, ct);
        if (!res.IsSuccessStatusCode)
            return new WindowsCloudQuota(false, null, null, false, 0, 0);
        var doc = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))?.AsObject();
        var sq = doc?["storageQuota"]?.AsObject();
        if (sq is null) return new WindowsCloudQuota(false, null, null, false, 0, 0);
        long? usage = long.TryParse(sq["usage"]?.GetValue<string>(), out var u) ? u : null;
        long? limit = long.TryParse(sq["limit"]?.GetValue<string>(), out var l) ? l : null;
        var activeBytes = ListProjects().Where(p => p.Lifecycle == "ACTIVE").Sum(p => p.EstimatedBytes);
        var trashBytes = ListTrash().Sum(t => t.EstimatedBytes);
        return new WindowsCloudQuota(true, limit, usage, limit is null, activeBytes, trashBytes);
    }

    private static bool IsSafeRelPath(string? relPath)
    {
        if (string.IsNullOrWhiteSpace(relPath) || relPath.StartsWith('/') || relPath.StartsWith('\\') || relPath.Contains(':') || relPath.Contains('\\'))
            return false;
        foreach (var seg in relPath.Split('/'))
        {
            if (string.IsNullOrEmpty(seg) || seg == "." || seg == ".." || seg.Any(ch => ch < 32))
                return false;
        }
        return true;
    }

    private static bool IsValidStickerPackId(string? id) =>
        !string.IsNullOrEmpty(id) && id.Length <= 128 && id.All(ch => char.IsLetterOrDigit(ch) || ch is '_' or '-' or '.' or ' ');

    private static string GuessMime(string name) => Path.GetExtension(name).TrimStart('.').ToLowerInvariant() switch
    {
        "wav" => "audio/wav",
        "mp3" => "audio/mpeg",
        "m4a" or "aac" => "audio/mp4",
        "ogg" or "oga" or "opus" => "audio/ogg",
        "flac" => "audio/flac",
        "mp4" => "video/mp4",
        "mov" => "video/quicktime",
        "mkv" => "video/x-matroska",
        "webm" => "video/webm",
        "png" => "image/png",
        "jpg" or "jpeg" => "image/jpeg",
        "webp" => "image/webp",
        "gif" => "image/gif",
        "jxl" => "image/jxl",
        "json" => "application/json",
        _ => "application/octet-stream",
    };

    private static List<(string RelPath, string FullPath)> CollectFilesRecursively(string root, HashSet<string>? excludeTopLevel = null)
    {
        var list = new List<(string, string)>();
        if (!Directory.Exists(root)) return list;
        void Walk(string dir, string prefix)
        {
            foreach (var sub in Directory.GetDirectories(dir).OrderBy(d => d, StringComparer.OrdinalIgnoreCase))
            {
                var name = Path.GetFileName(sub);
                var rel = string.IsNullOrEmpty(prefix) ? name : $"{prefix}/{name}";
                Walk(sub, rel);
            }
            foreach (var f in Directory.GetFiles(dir).OrderBy(x => x, StringComparer.OrdinalIgnoreCase))
            {
                var name = Path.GetFileName(f);
                if (name.EndsWith(".tmp", StringComparison.OrdinalIgnoreCase)) continue;
                if (string.IsNullOrEmpty(prefix) && excludeTopLevel is not null && excludeTopLevel.Contains(name)) continue;
                var rel = string.IsNullOrEmpty(prefix) ? name : $"{prefix}/{name}";
                if (IsSafeRelPath(rel)) list.Add((rel, f));
            }
        }
        Walk(root, "");
        list.Sort((a, b) => string.CompareOrdinal(a.Item1, b.Item1));
        return list;
    }

    private bool IsAlreadyUpToDate(string projId, string stateSha, List<string> sortedAssetHashes)
    {
        var existing = GetProject(projId);
        if (existing is null || existing.Lifecycle != "ACTIVE" || string.IsNullOrEmpty(existing.HeadRevisionId))
            return false;
        var existingRevJson = GetRevisionManifestJson(existing.HeadRevisionId);
        if (existingRevJson is null || JsonNode.Parse(existingRevJson) is not JsonObject revObj)
            return false;
        var prevStateSha = revObj["stateObject"]?["sha256"]?.GetValue<string>();
        if (prevStateSha != stateSha) return false;
        var prevAssetHashes = (revObj["assets"] as JsonArray)?
            .Select(a => a?["sha256"]?.GetValue<string>() ?? "")
            .Where(s => s.Length > 0)
            .OrderBy(s => s, StringComparer.Ordinal)
            .ToList() ?? [];
        return prevAssetHashes.SequenceEqual(sortedAssetHashes, StringComparer.Ordinal);
    }

    public Task<int> IngestLocalMusicProjectsAsync(CancellationToken ct = default) => IngestAllLocalProjectsAsync(ct);

    public Task<int> IngestAllLocalProjectsAsync(CancellationToken ct = default) =>
        Task.Run(() =>
        {
            if (IsSyncRunning || !syncLock.Wait(0)) return 0;
            try
            {
                return IngestAllLocalProjectsInternal(emitStandaloneProgress: true);
            }
            finally
            {
                ReportProgress("Concluído", "", 100, 0, 0, isActive: false);
                syncLock.Release();
            }
        }, ct);

    /// <summary>
    /// Alias retrocompatível para <see cref="IngestAllLocalProjects"/>.
    /// </summary>
    public int IngestLocalMusicProjects() => IngestAllLocalProjects();

    /// <summary>
    /// Ingere automaticamente todos os projetos locais suportados (Estúdio Musical, Estúdio de Vídeo,
    /// Estúdio de Imagem e Pacotes de Figurinhas) em streaming, respeitando lixeira e tombstones.
    /// </summary>
    public int IngestAllLocalProjects() => IngestAllLocalProjectsInternal(emitStandaloneProgress: false);

    private sealed record IngestFile(string RelPath, string FullPath, string Mime, string Role, string OriginalName);

    /// <summary>
    /// Projeto local candidato a indexação. <c>QuickFingerprint</c> usa só metadados (estado + nome, tamanho e
    /// data de cada mídia): conferir dezenas de GiB leva milissegundos e o SHA-256 só roda quando o projeto muda.
    /// </summary>
    private sealed record IngestCandidate(
        string DiskKey,
        string ModuleId,
        string ProjectId,
        string Title,
        string QuickFingerprint,
        IReadOnlyList<IngestFile> Files,
        bool DedupeAssets,
        string MigrationId,
        Func<Dictionary<string, string>, JsonObject> BuildState)
    {
        /// <summary>Arquivo de estado (projeto.json, manifest.json...): sua data entra na data da última alteração.</summary>
        public string? StatePath { get; init; }

        /// <summary>Instante da última alteração no PC (estado ou mídia): base da regra "a última alteração vale".</summary>
        public long EditedAtMs
        {
            get
            {
                long max = 0;
                if (StatePath is not null && File.Exists(StatePath)) max = MtimeMs(StatePath);
                foreach (var f in Files)
                {
                    if (File.Exists(f.FullPath)) max = Math.Max(max, MtimeMs(f.FullPath));
                }
                return max;
            }
        }
    }

    private static long MtimeMs(string path) => new DateTimeOffset(File.GetLastWriteTimeUtc(path)).ToUnixTimeMilliseconds();

    private static string QuickFingerprintOf(string moduleId, string stateKey, IReadOnlyList<IngestFile> files)
    {
        var sb = new StringBuilder();
        sb.Append("slt-disk:v1\n").Append(moduleId).Append('\n').Append(CanonicalJson.Sha256Hex(stateKey)).Append('\n');
        foreach (var f in files)
        {
            var fi = new FileInfo(f.FullPath);
            sb.Append(f.RelPath).Append(':').Append(fi.Length).Append(':')
              .Append(new DateTimeOffset(fi.LastWriteTimeUtc).ToUnixTimeMilliseconds()).Append('\n');
        }
        return CanonicalJson.Sha256Hex(sb.ToString());
    }

    private static JsonArray FilesManifest(IReadOnlyList<IngestFile> files, Dictionary<string, string> shas)
    {
        var arr = new JsonArray();
        foreach (var f in files)
        {
            arr.Add(new JsonObject
            {
                ["relPath"] = f.RelPath,
                ["sha256"] = shas[f.RelPath],
                ["bytes"] = new FileInfo(f.FullPath).Length,
                ["mime"] = f.Mime,
            });
        }
        return arr;
    }

    private IngestCandidate? MusicCandidate(string dir)
    {
        var projFile = Path.Combine(dir, "projeto.json");
        if (!File.Exists(projFile)) return null;
        if (JsonNode.Parse(File.ReadAllText(projFile, Encoding.UTF8)) is not JsonObject stateObj) return null;
        var dirName = Path.GetFileName(dir);
        var projId = stateObj["id"]?.GetValue<string>();
        if (string.IsNullOrWhiteSpace(projId)) projId = dirName;
        var title = stateObj["titulo"]?.GetValue<string>() ?? stateObj["title"]?.GetValue<string>() ?? dirName;
        var midiasDir = Path.Combine(dir, "midias");
        var referenced = new List<string>();
        if (stateObj["midias"] is JsonArray midias)
        {
            foreach (var m in midias)
            {
                var id = (m as JsonObject)?["id"]?.GetValue<string>();
                if (!string.IsNullOrEmpty(id) && IsSafeRelPath(id) && !id.Contains('/')) referenced.Add($"{id}.wav");
            }
        }
        IEnumerable<string> wavs = referenced.Count > 0
            ? referenced.Select(n => Path.Combine(midiasDir, n)).Where(File.Exists)
            : Directory.Exists(midiasDir) ? Directory.GetFiles(midiasDir, "*.wav") : [];
        var files = wavs
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .OrderBy(f => Path.GetFileName(f).ToLowerInvariant(), StringComparer.Ordinal)
            .Select(f => new IngestFile(Path.GetFileName(f), f, "audio/wav", "audio", Path.GetFileName(f)))
            .ToList();
        var stateKey = CanonicalJson.Serialize(stateObj);
        return new IngestCandidate(projId, "music-studio", projId, title, QuickFingerprintOf("music-studio", stateKey, files),
            files, false, $"win-music:{dirName}", _ => stateObj) { StatePath = projFile };
    }

    private IngestCandidate? VideoAtualCandidate()
    {
        var videoDir = Path.Combine(rootDir, "estudio");
        var activeVideoJson = Path.Combine(videoDir, "projeto.json");
        if (!File.Exists(activeVideoJson)) return null;
        var projText = File.ReadAllText(activeVideoJson, Encoding.UTF8);
        var upgraded = StudioCreation.Upgrade(StudioProject.Parse(projText));
        var hasContent = upgraded.Clips.Count > 0 || upgraded.Layers.Count > 0 || upgraded.Texts.Count > 0 || upgraded.Audios.Count > 0;
        if (!hasContent) return null;
        var cloudIdPath = Path.Combine(videoDir, "cloud_id.txt");
        string pid;
        if (File.Exists(cloudIdPath))
        {
            var existingId = File.ReadAllText(cloudIdPath, Encoding.UTF8).Trim();
            pid = IsSafeRelPath(existingId) && !existingId.Contains('/') ? existingId : $"video-{Guid.NewGuid()}";
        }
        else
        {
            pid = $"video-{Guid.NewGuid()}";
            Directory.CreateDirectory(videoDir);
            File.WriteAllText(cloudIdPath, pid, Encoding.UTF8);
        }
        var title = $"Estúdio de Vídeo · {upgraded.Destination} ({upgraded.Output})";
        var metaPath = Path.Combine(videoDir, "meta.json");
        if (File.Exists(metaPath))
        {
            try
            {
                var mt = JsonNode.Parse(File.ReadAllText(metaPath, Encoding.UTF8))?["title"]?.GetValue<string>();
                if (!string.IsNullOrWhiteSpace(mt)) title = mt;
            }
            catch { }
        }
        var mediaFiles = StudioCreation.Files(upgraded);
        if (!mediaFiles.All(File.Exists)) return null;
        var pathMap = new Dictionary<string, string>(StringComparer.Ordinal);
        var files = new List<IngestFile>();
        for (var i = 0; i < mediaFiles.Count; i++)
        {
            var mf = mediaFiles[i];
            var ext = Regex.Replace(Path.GetExtension(mf).TrimStart('.').ToLowerInvariant(), "[^a-z0-9]", "");
            if (ext.Length == 0) ext = "bin";
            ext = ext[..Math.Min(10, ext.Length)];
            var relPath = $"midias/{i:000}.{ext}";
            pathMap[mf] = relPath;
            files.Add(new IngestFile(relPath, mf, GuessMime(relPath), "video-media", Path.GetFileName(relPath)));
        }
        var finalTitle = title;
        return new IngestCandidate($"video-atual:{pid}", "video-studio", pid, finalTitle,
            QuickFingerprintOf("video-studio", $"{projText}\n{finalTitle}", files), files, true, $"win-video:{pid}",
            shas => new JsonObject
            {
                ["format"] = "slt.video-studio.v1",
                ["title"] = finalTitle,
                ["projeto"] = JsonNode.Parse(StudioCreation.MapFiles(upgraded, p => pathMap[p]).ToJson())!,
                ["files"] = FilesManifest(files, shas),
            }) { StatePath = activeVideoJson };
    }

    private IngestCandidate? VideoLibCandidate(string dir)
    {
        var pid = Path.GetFileName(dir);
        var projFile = Path.Combine(dir, "projeto.json");
        if (!File.Exists(projFile)) return null;
        var projText = File.ReadAllText(projFile, Encoding.UTF8);
        var parsed = StudioCreation.Upgrade(StudioProject.Parse(projText));
        var title = $"Estúdio de Vídeo · {parsed.Destination} ({parsed.Output})";
        var metaPath = Path.Combine(dir, "meta.json");
        if (File.Exists(metaPath))
        {
            try
            {
                var mt = JsonNode.Parse(File.ReadAllText(metaPath, Encoding.UTF8))?["title"]?.GetValue<string>();
                if (!string.IsNullOrWhiteSpace(mt)) title = mt;
            }
            catch { }
        }
        var files = new List<IngestFile>();
        foreach (var relPath in StudioCreation.Files(parsed).OrderBy(s => s, StringComparer.Ordinal))
        {
            if (!IsSafeRelPath(relPath)) return null;
            var mf = Path.Combine(dir, relPath.Replace('/', Path.DirectorySeparatorChar));
            if (!File.Exists(mf)) return null;
            files.Add(new IngestFile(relPath, mf, GuessMime(relPath), "video-media", Path.GetFileName(relPath)));
        }
        var finalTitle = title;
        return new IngestCandidate(pid, "video-studio", pid, finalTitle,
            QuickFingerprintOf("video-studio", $"{projText}\n{finalTitle}", files), files, true, $"win-video:{pid}",
            shas => new JsonObject
            {
                ["format"] = "slt.video-studio.v1",
                ["title"] = finalTitle,
                ["projeto"] = JsonNode.Parse(parsed.ToJson())!,
                ["files"] = FilesManifest(files, shas),
            }) { StatePath = projFile };
    }

    private IngestCandidate? ImageCandidate(string dir)
    {
        var manifestPath = Path.Combine(dir, "manifest.json");
        if (!File.Exists(manifestPath)) return null;
        var manifestText = File.ReadAllText(manifestPath, Encoding.UTF8);
        if (JsonNode.Parse(manifestText) is not JsonObject manifestObj) return null;
        var docId = manifestObj["documentId"]?.GetValue<string>();
        if (string.IsNullOrWhiteSpace(docId)) docId = Path.GetFileName(dir);
        var title = manifestObj["title"]?.GetValue<string>();
        if (string.IsNullOrWhiteSpace(title)) title = "Projeto de imagem";
        var referenced = new SortedSet<string>(StringComparer.Ordinal);
        if (manifestObj["layers"] is JsonArray layers)
        {
            foreach (var l in layers)
            {
                var aid = l?["asset"]?.GetValue<string>();
                if (!string.IsNullOrEmpty(aid) && Regex.IsMatch(aid, @"\A[a-f0-9]{64}\z")) referenced.Add(aid);
            }
        }
        var files = new List<IngestFile>();
        foreach (var aid in referenced)
        {
            var af = Path.Combine(dir, "assets", aid);
            if (!File.Exists(af)) return null;
            files.Add(new IngestFile($"assets/{aid}", af, "application/octet-stream", "image-asset", aid));
        }
        var finalDocId = docId;
        return new IngestCandidate(finalDocId, "image-editor", finalDocId, title,
            QuickFingerprintOf("image-editor", manifestText, files), files, false, $"win-image:{finalDocId}",
            shas => new JsonObject
            {
                ["format"] = "slt.image-editor.v1",
                ["documentId"] = finalDocId,
                ["manifest"] = manifestObj.DeepClone(),
                ["files"] = FilesManifest(files, shas),
            }) { StatePath = manifestPath };
    }

    private IngestCandidate? StickerCandidate(string dir)
    {
        var packId = Path.GetFileName(dir);
        if (!IsValidStickerPackId(packId)) return null;
        var pacotePath = Path.Combine(dir, "pacote.json");
        if (!File.Exists(pacotePath)) return null;
        var pacoteText = File.ReadAllText(pacotePath, Encoding.UTF8);
        if (JsonNode.Parse(pacoteText) is not JsonObject pacoteObj) return null;
        var title = pacoteObj["nome"]?.GetValue<string>();
        if (string.IsNullOrWhiteSpace(title)) title = packId;
        var files = CollectFilesRecursively(dir, new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "pacote.json" })
            .Select(t => new IngestFile(t.RelPath, t.FullPath, GuessMime(t.RelPath), "sticker-file", Path.GetFileName(t.RelPath)))
            .ToList();
        var pid = $"sticker-{packId}";
        return new IngestCandidate(pid, "stickers", pid, title, QuickFingerprintOf("stickers", pacoteText, files), files, true,
            $"sticker:{packId}",
            shas => new JsonObject
            {
                ["format"] = "slt.sticker-pack.v1",
                ["packId"] = packId,
                ["pacote"] = pacoteObj.DeepClone(),
                ["files"] = FilesManifest(files, shas),
            }) { StatePath = pacotePath };
    }

    private string? MaterializedDirFor(string projectId, string moduleId)
    {
        if (!IsSafeRelPath(projectId) || projectId.Contains('/')) return null;
        return moduleId switch
        {
            "music-studio" => Path.Combine(rootDir, "musica", projectId),
            "video-studio" => Path.Combine(rootDir, "estudio", "projetos", projectId),
            "image-editor" => Path.Combine(rootDir, "imagem", projectId),
            "stickers" => projectId.StartsWith("sticker-", StringComparison.Ordinal) && IsValidStickerPackId(projectId["sticker-".Length..])
                ? Path.Combine(rootDir, "figurinhas", projectId["sticker-".Length..])
                : null,
            _ => null,
        };
    }

    private IngestCandidate? CandidateFor(string projectId, string moduleId)
    {
        var dir = MaterializedDirFor(projectId, moduleId);
        if (dir is null || !Directory.Exists(dir)) return null;
        try
        {
            return moduleId switch
            {
                "music-studio" => MusicCandidate(dir),
                "video-studio" => VideoLibCandidate(dir),
                "image-editor" => ImageCandidate(dir),
                "stickers" => StickerCandidate(dir),
                _ => null,
            };
        }
        catch
        {
            return null;
        }
    }

    // ---- Estado do disco: qual revisão cada pasta local espelha e com qual impressão digital ----

    private string DiskStatePath => Path.Combine(rootDir, "cloud-sync-disk-state.json");
    private readonly object diskStateGate = new();

    private JsonObject LoadDiskState()
    {
        lock (diskStateGate)
        {
            try
            {
                return File.Exists(DiskStatePath) && JsonNode.Parse(File.ReadAllText(DiskStatePath, Encoding.UTF8)) is JsonObject o ? o : new JsonObject();
            }
            catch
            {
                return new JsonObject();
            }
        }
    }

    private void SaveDiskState(JsonObject obj)
    {
        lock (diskStateGate)
        {
            var tmp = DiskStatePath + $".{Guid.NewGuid():N}.tmp";
            File.WriteAllText(tmp, CanonicalJson.Serialize(obj), Encoding.UTF8);
            File.Move(tmp, DiskStatePath, overwrite: true);
        }
    }

    private void RecordDisk(string diskKey, string quickFingerprint, string? revisionId)
    {
        var ds = LoadDiskState();
        ds[diskKey] = new JsonObject { ["qfp"] = quickFingerprint, ["rev"] = revisionId ?? "" };
        SaveDiskState(ds);
    }

    private string? DiskRevisionOf(string diskKey) =>
        (LoadDiskState()[diskKey] as JsonObject)?["rev"]?.GetValue<string>();

    private void ForgetDisk(string diskKey)
    {
        var ds = LoadDiskState();
        if (ds.Remove(diskKey)) SaveDiskState(ds);
    }

    private void RetargetDiskRevision(string projectId, string fromRev, string toRev)
    {
        var ds = LoadDiskState();
        var changed = false;
        foreach (var key in new[] { projectId, $"video-atual:{projectId}" })
        {
            if (ds[key] is JsonObject rec && rec["rev"]?.GetValue<string>() == fromRev)
            {
                rec["rev"] = toRev;
                changed = true;
            }
        }
        if (changed) SaveDiskState(ds);
    }

    /// <summary>Depois de gravar uma revisão vinda da nuvem no disco, registra que a pasta espelha essa revisão.</summary>
    private void RecordMaterialized(string projectId, string moduleId, string revisionId)
    {
        var cand = CandidateFor(projectId, moduleId);
        if (cand is not null) RecordDisk(cand.DiskKey, cand.QuickFingerprint, revisionId);
    }

    private int IngestAllLocalProjectsInternal(bool emitStandaloneProgress)
    {
        try { return IngestAllLocalProjectsCore(emitStandaloneProgress); }
        finally { FlushFileHashes(); }
    }

    private int IngestAllLocalProjectsCore(bool emitStandaloneProgress)
    {
        var trash = ListTrash();
        var trashedIds = trash.Select(t => t.ProjectId).ToHashSet(StringComparer.Ordinal);
        var purgedIds = new HashSet<string>(StringComparer.Ordinal);
        var deletedAtById = new Dictionary<string, long>(StringComparer.Ordinal);
        var projsById = ListProjects(includePurged: true).ToDictionary(p => p.ProjectId, StringComparer.Ordinal);
        foreach (var p in projsById.Values)
        {
            if (p.Lifecycle == "TRASHED") trashedIds.Add(p.ProjectId);
            if (p.Lifecycle is "PURGED" or "PURGE_PENDING") purgedIds.Add(p.ProjectId);
            deletedAtById[p.ProjectId] = ParseIsoMs(p.UpdatedAt);
        }
        foreach (var t in trash) deletedAtById[t.ProjectId] = t.DeletedAtMs;
        using (var conn = OpenDb())
        using (var cmd = conn.CreateCommand())
        {
            cmd.CommandText = "SELECT entity_id, purged_at FROM tombstones WHERE account_scope = $s;";
            cmd.Parameters.AddWithValue("$s", AccountScope);
            using var r = cmd.ExecuteReader();
            while (r.Read())
            {
                var id = r.GetString(0);
                purgedIds.Add(id);
                deletedAtById[id] = Math.Max(deletedAtById.GetValueOrDefault(id), ParseIsoMs(r.GetString(1)));
            }
        }

        // Fase A: descobre os projetos e compara só metadados com o último estado conhecido do disco.
        // Projeto excluído (Lixeira ou de vez) só volta se foi editado DEPOIS da exclusão: a última alteração vale.
        var candidates = new List<IngestCandidate>();
        var resurrected = new HashSet<string>(StringComparer.Ordinal);
        void Collect(Func<IngestCandidate?> make)
        {
            IngestCandidate? c = null;
            try { c = make(); } catch { /* pasta inválida */ }
            if (c is null) return;
            var deleted = trashedIds.Contains(c.ProjectId) || purgedIds.Contains(c.ProjectId);
            if (!deleted)
            {
                candidates.Add(c);
            }
            else if (!c.DiskKey.StartsWith("video-atual:", StringComparison.Ordinal) &&
                CloudSyncDuplicates.DecideLastWriterWins(c.EditedAtMs, deletedAtById.GetValueOrDefault(c.ProjectId) + 1) == "incoming")
            {
                resurrected.Add(c.ProjectId);
                candidates.Add(c);
            }
        }
        IEnumerable<string> Dirs(params string[] parts)
        {
            var d = Path.Combine([rootDir, .. parts]);
            return Directory.Exists(d) ? Directory.GetDirectories(d).OrderBy(x => x, StringComparer.Ordinal) : [];
        }
        foreach (var d in Dirs("musica")) Collect(() => MusicCandidate(d));
        Collect(VideoAtualCandidate);
        var atualIds = candidates.Where(c => c.DiskKey.StartsWith("video-atual:", StringComparison.Ordinal)).Select(c => c.ProjectId).ToHashSet(StringComparer.Ordinal);
        foreach (var d in Dirs("estudio", "projetos"))
        {
            if (!atualIds.Contains(Path.GetFileName(d))) Collect(() => VideoLibCandidate(d));
        }
        foreach (var d in Dirs("imagem")) Collect(() => ImageCandidate(d));
        foreach (var d in Dirs("figurinhas")) Collect(() => StickerCandidate(d));

        var diskState = LoadDiskState();
        var diskChanged = false;

        foreach (var pid in resurrected)
        {
            // Editado neste PC depois de excluído: volta a ser um projeto ativo e é enviado de novo.
            ResurrectLocally(pid);
            diskState.Remove(pid);
            diskChanged = true;
            projsById.Remove(pid);
        }

        // Pasta apagada no próprio estúdio (fora da Central): a cópia da nuvem fica intacta e não volta a ser
        // baixada sozinha. A Central mostra "Só na nuvem" com "Baixar aqui" ou "Excluir do SLT Cloud".
        var presentKeys = candidates.Select(c => c.DiskKey).ToHashSet(StringComparer.Ordinal);
        var goneKeys = new List<string>();
        foreach (var kv in diskState)
        {
            var key = kv.Key;
            if (presentKeys.Contains(key) || key.StartsWith("video-atual:", StringComparison.Ordinal)) continue;
            if (!projsById.TryGetValue(key, out var p) || p.Lifecycle != "ACTIVE" || !p.LocalAvailable)
            {
                goneKeys.Add(key);
                continue;
            }
            if (IsProjectMaterializedLocally(key, p.ModuleId)) continue;
            if (!string.IsNullOrEmpty(p.HeadRevisionId) && p.SyncState == "synced")
            {
                SetDeviceRemoved(key, true);
            }
            else
            {
                // Sem cópia confirmada na nuvem: vai para a Lixeira deste PC em vez de ser enviado depois.
                var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                SetProjectState(key, "TRASHED", "trashed");
                UpsertTrashRow(key, p.ModuleId, p.Title, p.HeadRevisionId ?? "", nowMs, 0, p.EstimatedBytes);
            }
            goneKeys.Add(key);
        }
        foreach (var k in goneKeys) diskState.Remove(k);
        if (goneKeys.Count > 0) diskChanged = true;

        var toHash = new List<IngestCandidate>();
        foreach (var c in candidates)
        {
            if (projsById.TryGetValue(c.ProjectId, out var removedProj) && !removedProj.LocalAvailable)
            {
                // O espaço de trabalho do vídeo não "traz de volta" um projeto tirado deste PC.
                if (c.DiskKey.StartsWith("video-atual:", StringComparison.Ordinal)) continue;
                // A pasta voltou (cópia manual ou "Baixar aqui"): o projeto volta a ficar neste PC.
                SetDeviceRemoved(c.ProjectId, false);
            }
            var rec = diskState[c.DiskKey] as JsonObject;
            var catalogued = projsById.TryGetValue(c.ProjectId, out var cat) && cat.Lifecycle == "ACTIVE";
            // Impressão digital igual, mas sem projeto ativo no catálogo: precisa ser indexado de novo.
            if (rec is not null && rec["qfp"]?.GetValue<string>() == c.QuickFingerprint && catalogued) continue;
            if (rec is null && projsById.TryGetValue(c.ProjectId, out var existing) && existing.Lifecycle == "ACTIVE")
            {
                // Primeira execução desta versão para um projeto já catalogado: adota o disco atual como referência
                // sem gerar revisão (evita reenviar e ramificar cópias que só diferiam em arquivos soltos).
                diskState[c.DiskKey] = new JsonObject { ["qfp"] = c.QuickFingerprint, ["rev"] = existing.HeadRevisionId ?? "" };
                diskChanged = true;
                continue;
            }
            toHash.Add(c);
        }
        if (diskChanged) SaveDiskState(diskState);
        if (toHash.Count == 0) return 0;

        // Fase B: SHA-256 em streaming só dos projetos alterados, com progresso real.
        long totalScanBytes = 0;
        foreach (var c in toHash) foreach (var f in c.Files) { try { totalScanBytes += new FileInfo(f.FullPath).Length; } catch { } }
        var scanSpeed = new WindowsSpeedTracker();
        long scannedBytes = 0;
        var ingested = 0;
        foreach (var c in toHash)
        {
            try
            {
                var shas = new Dictionary<string, string>(StringComparer.Ordinal);
                foreach (var f in c.Files)
                {
                    if (emitStandaloneProgress && totalScanBytes > 0)
                    {
                        ReportProgress("Indexando alterações locais", $"\"{c.Title}\" · {f.RelPath}",
                            scannedBytes * 100.0 / totalScanBytes, scannedBytes, totalScanBytes, scanSpeed);
                    }
                    shas[f.RelPath] = CachedSha256(f.FullPath);
                    try { scannedBytes += new FileInfo(f.FullPath).Length; } catch { }
                }
                var stateObj = c.BuildState(shas);
                var stateSha = CanonicalJson.Sha256Hex(Encoding.UTF8.GetBytes(CanonicalJson.Serialize(stateObj)));
                var assetFiles = new List<(string Role, string Mime, string FilePath, string KnownSha256, string? OriginalName)>();
                var seen = new HashSet<string>(StringComparer.Ordinal);
                foreach (var f in c.Files)
                {
                    var sha = shas[f.RelPath];
                    if (c.DedupeAssets && !seen.Add(sha)) continue;
                    assetFiles.Add((f.Role, f.Mime, f.FullPath, sha, f.OriginalName));
                }
                var assetHashes = assetFiles.Select(a => a.KnownSha256).OrderBy(s => s, StringComparer.Ordinal).ToList();
                if (IsAlreadyUpToDate(c.ProjectId, stateSha, assetHashes))
                {
                    RecordDisk(c.DiskKey, c.QuickFingerprint, GetProject(c.ProjectId)?.HeadRevisionId);
                    continue;
                }
                var manifest = SaveProjectLocalFromFiles(c.ModuleId, c.Title, stateObj, assetFiles, projectId: c.ProjectId, migrationId: c.MigrationId, editedAtMs: c.EditedAtMs);
                RecordDisk(c.DiskKey, c.QuickFingerprint, manifest.RevisionId);
                ingested++;
            }
            catch (OperationCanceledException)
            {
                throw;
            }
            catch
            {
                /* ignora projeto inválido */
            }
        }
        return ingested;
    }

    private string? GetRevisionManifestJson(string revisionId)
    {
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT manifest_json FROM revisions WHERE revision_id = $r;";
        cmd.Parameters.AddWithValue("$r", revisionId);
        return cmd.ExecuteScalar() as string;
    }

    private void SaveBlobDriveFileId(string sha256, long bytes, string driveFileId)
    {
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            INSERT INTO blobs (sha256, bytes, drive_file_id, last_accessed_ms)
            VALUES ($s, $b, $d, $t)
            ON CONFLICT(sha256) DO UPDATE SET drive_file_id = excluded.drive_file_id, last_accessed_ms = excluded.last_accessed_ms;
            """;
        cmd.Parameters.AddWithValue("$s", sha256);
        cmd.Parameters.AddWithValue("$b", bytes);
        cmd.Parameters.AddWithValue("$d", driveFileId);
        cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        cmd.ExecuteNonQuery();
    }

    private string? GetBlobDriveFileId(string sha256)
    {
        using var conn = OpenDb();
        using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT drive_file_id FROM blobs WHERE sha256 = $s;";
        cmd.Parameters.AddWithValue("$s", sha256);
        return cmd.ExecuteScalar() as string;
    }

    private async Task<string> UploadDriveObjectAsync(
        string? preallocatedFileId,
        string name,
        string mimeType,
        byte[] contentBytes,
        Dictionary<string, string> appProperties,
        CancellationToken ct)
    {
        var token = await GetGoogleAccessTokenAsync(false, ct);
        var metaObj = new JsonObject
        {
            ["name"] = name,
            ["parents"] = new JsonArray("appDataFolder"),
            ["appProperties"] = JsonSerializer.SerializeToNode(appProperties),
        };
        if (!string.IsNullOrEmpty(preallocatedFileId)) metaObj["id"] = preallocatedFileId;
        var metaJson = metaObj.ToJsonString();

        if (contentBytes.Length <= 256 * 1024)
        {
            var boundary = $"slt_cloud_{Guid.NewGuid():N}";
            var header = Encoding.UTF8.GetBytes($"--{boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{metaJson}\r\n--{boundary}\r\nContent-Type: {mimeType}\r\n\r\n");
            var footer = Encoding.UTF8.GetBytes($"\r\n--{boundary}--\r\n");
            var payload = new byte[header.Length + contentBytes.Length + footer.Length];
            Buffer.BlockCopy(header, 0, payload, 0, header.Length);
            Buffer.BlockCopy(contentBytes, 0, payload, header.Length, contentBytes.Length);
            Buffer.BlockCopy(footer, 0, payload, header.Length + contentBytes.Length, footer.Length);

            using var req = new HttpRequestMessage(HttpMethod.Post, "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id");
            req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
            req.Content = new ByteArrayContent(payload);
            req.Content.Headers.ContentType = MediaTypeHeaderValue.Parse($"multipart/related; boundary={boundary}");
            using var res = await http.SendAsync(req, ct);
            res.EnsureSuccessStatusCode();
            var doc = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))!.AsObject();
            return doc["id"]!.GetValue<string>();
        }

        // Upload resumable em blocos de 4 MiB para mídias grandes (stems WAV, etc.)
        using var initReq = new HttpRequestMessage(HttpMethod.Post, "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id");
        initReq.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        initReq.Headers.Add("X-Upload-Content-Type", mimeType);
        initReq.Headers.Add("X-Upload-Content-Length", contentBytes.Length.ToString());
        initReq.Content = new StringContent(metaJson, Encoding.UTF8, "application/json");
        using var initRes = await http.SendAsync(initReq, ct);
        initRes.EnsureSuccessStatusCode();
        var sessionUri = initRes.Headers.Location?.ToString()
            ?? throw new InvalidOperationException("Google Drive não retornou Location de upload resumable.");

        const int chunkSize = 4 * 1024 * 1024;
        var offset = 0;
        while (offset < contentBytes.Length)
        {
            var len = Math.Min(chunkSize, contentBytes.Length - offset);
            using var putReq = new HttpRequestMessage(HttpMethod.Put, sessionUri);
            putReq.Content = new ByteArrayContent(contentBytes, offset, len);
            putReq.Content.Headers.ContentType = new MediaTypeHeaderValue(mimeType);
            putReq.Content.Headers.ContentRange = new ContentRangeHeaderValue(offset, offset + len - 1, contentBytes.Length);
            using var putRes = await http.SendAsync(putReq, ct);
            if ((int)putRes.StatusCode == 308)
            {
                offset += len;
                continue;
            }
            putRes.EnsureSuccessStatusCode();
            var finalDoc = JsonNode.Parse(await putRes.Content.ReadAsStringAsync(ct))!.AsObject();
            return finalDoc["id"]!.GetValue<string>();
        }
        throw new InvalidOperationException("Upload resumable encerrado sem confirmação do Drive.");
    }

    private async Task<byte[]> DownloadDriveFileAsync(string driveFileId, string? expectedSha256, CancellationToken ct)
    {
        var token = await GetGoogleAccessTokenAsync(false, ct);
        using var req = new HttpRequestMessage(HttpMethod.Get, $"https://www.googleapis.com/drive/v3/files/{Uri.EscapeDataString(driveFileId)}?alt=media");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        using var res = await http.SendAsync(req, ct);
        res.EnsureSuccessStatusCode();
        var bytes = await res.Content.ReadAsByteArrayAsync(ct);
        if (!string.IsNullOrEmpty(expectedSha256))
        {
            var actual = CanonicalJson.Sha256Hex(bytes);
            if (!string.Equals(actual, expectedSha256, StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException($"SHA-256 divergente ao baixar blob {expectedSha256[..12]}.");
        }
        return bytes;
    }

    private async Task<string> UploadDriveFileAsync(
        string? preallocatedFileId,
        string name,
        string mimeType,
        string filePath,
        Dictionary<string, string> appProperties,
        CancellationToken ct,
        Action<long>? onBytesSent = null)
    {
        var totalLen = new FileInfo(filePath).Length;
        if (totalLen <= 256 * 1024)
        {
            var smallBytes = await File.ReadAllBytesAsync(filePath, ct).ConfigureAwait(false);
            var idSmall = await UploadDriveObjectAsync(preallocatedFileId, name, mimeType, smallBytes, appProperties, ct).ConfigureAwait(false);
            onBytesSent?.Invoke(totalLen);
            return idSmall;
        }

        var token = await GetGoogleAccessTokenAsync(false, ct).ConfigureAwait(false);
        var metaObj = new JsonObject
        {
            ["name"] = name,
            ["parents"] = new JsonArray("appDataFolder"),
            ["appProperties"] = JsonSerializer.SerializeToNode(appProperties),
        };
        if (!string.IsNullOrEmpty(preallocatedFileId)) metaObj["id"] = preallocatedFileId;
        var metaJson = metaObj.ToJsonString();

        using var initReq = new HttpRequestMessage(HttpMethod.Post, "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id");
        initReq.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        initReq.Headers.Add("X-Upload-Content-Type", mimeType);
        initReq.Headers.Add("X-Upload-Content-Length", totalLen.ToString());
        initReq.Content = new StringContent(metaJson, Encoding.UTF8, "application/json");
        using var initRes = await http.SendAsync(initReq, ct).ConfigureAwait(false);
        initRes.EnsureSuccessStatusCode();
        var sessionUri = initRes.Headers.Location?.ToString()
            ?? throw new InvalidOperationException("Google Drive não retornou Location de upload resumable.");

        const int chunkSize = 4 * 1024 * 1024;
        var buffer = new byte[chunkSize];
        long offset = 0;
        await using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 65536, useAsync: true);
        while (offset < totalLen)
        {
            var toRead = (int)Math.Min(chunkSize, totalLen - offset);
            var read = 0;
            while (read < toRead)
            {
                var n = await fs.ReadAsync(buffer.AsMemory(read, toRead - read), ct).ConfigureAwait(false);
                if (n <= 0) break;
                read += n;
            }
            if (read <= 0) break;
            using var putReq = new HttpRequestMessage(HttpMethod.Put, sessionUri);
            putReq.Content = new ByteArrayContent(buffer, 0, read);
            putReq.Content.Headers.ContentType = new MediaTypeHeaderValue(mimeType);
            putReq.Content.Headers.ContentRange = new ContentRangeHeaderValue(offset, offset + read - 1, totalLen);
            using var putRes = await http.SendAsync(putReq, ct).ConfigureAwait(false);
            if ((int)putRes.StatusCode == 308)
            {
                offset += read;
                onBytesSent?.Invoke(read);
                continue;
            }
            putRes.EnsureSuccessStatusCode();
            onBytesSent?.Invoke(read);
            var finalDoc = JsonNode.Parse(await putRes.Content.ReadAsStringAsync(ct).ConfigureAwait(false))!.AsObject();
            return finalDoc["id"]!.GetValue<string>();
        }
        throw new InvalidOperationException("Upload resumable encerrado sem confirmação do Drive.");
    }

    private async Task<(string FilePath, long Bytes)> DownloadDriveFileToBlobAsync(
        string driveFileId,
        string expectedSha256,
        CancellationToken ct,
        Action<long>? onBytesReceived = null)
    {
        var token = await GetGoogleAccessTokenAsync(false, ct).ConfigureAwait(false);
        using var req = new HttpRequestMessage(HttpMethod.Get, $"https://www.googleapis.com/drive/v3/files/{Uri.EscapeDataString(driveFileId)}?alt=media");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        using var res = await http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
        res.EnsureSuccessStatusCode();

        var shaLower = expectedSha256.ToLowerInvariant();
        var target = Path.Combine(blobsDir, shaLower);
        var tmp = target + $".{Guid.NewGuid():N}.tmp";
        long total = 0;
        long pendingReport = 0;
        try
        {
            using var hasher = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            await using (var src = await res.Content.ReadAsStreamAsync(ct).ConfigureAwait(false))
            await using (var dst = new FileStream(tmp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 65536, useAsync: true))
            {
                var buf = new byte[65536];
                int n;
                while ((n = await src.ReadAsync(buf, ct).ConfigureAwait(false)) > 0)
                {
                    hasher.AppendData(buf, 0, n);
                    await dst.WriteAsync(buf.AsMemory(0, n), ct).ConfigureAwait(false);
                    total += n;
                    pendingReport += n;
                    if (pendingReport >= 256 * 1024)
                    {
                        onBytesReceived?.Invoke(pendingReport);
                        pendingReport = 0;
                    }
                }
            }
            if (pendingReport > 0) onBytesReceived?.Invoke(pendingReport);
            var actual = Convert.ToHexStringLower(hasher.GetHashAndReset());
            if (!string.Equals(actual, shaLower, StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException($"SHA-256 divergente ao baixar blob {shaLower[..12]}.");

            if (!File.Exists(target)) File.Move(tmp, target, overwrite: true);
            else File.Delete(tmp);

            SaveBlobDriveFileId(shaLower, total, driveFileId);
            return (target, total);
        }
        catch
        {
            try { if (File.Exists(tmp)) File.Delete(tmp); } catch { }
            throw;
        }
    }

    private void MaterializeMusicProjectLocalFromFiles(string projectId, byte[] stateBytes, IReadOnlyList<(string OriginalName, string BlobPath)> assets)
    {
        var dir = Path.Combine(rootDir, "musica", projectId);
        var midiasDir = Path.Combine(dir, "midias");
        Directory.CreateDirectory(midiasDir);
        foreach (var (origName, blobPath) in assets)
        {
            var safe = Path.GetFileName(origName);
            if (string.IsNullOrWhiteSpace(safe) || !File.Exists(blobPath)) continue;
            var target = Path.Combine(midiasDir, safe);
            var tmp = target + $".{Guid.NewGuid():N}.tmp";
            try
            {
                using (var src = new FileStream(blobPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 65536))
                using (var dst = new FileStream(tmp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 65536))
                {
                    src.CopyTo(dst, 65536);
                }
                File.Move(tmp, target, overwrite: true);
            }
            catch
            {
                try { if (File.Exists(tmp)) File.Delete(tmp); } catch { }
                throw;
            }
        }
        var projPath = Path.Combine(dir, "projeto.json");
        var projTmp = projPath + ".tmp";
        File.WriteAllBytes(projTmp, stateBytes);
        File.Move(projTmp, projPath, overwrite: true);
    }

    private void CopyFileAtomic(string src, string dest)
    {
        CopyFileAtomicCore(src, dest);
        // Arquivo materializado a partir de um blob: o hash já é conhecido (o nome do blob), então
        // a próxima indexação não precisa reler esta mídia.
        var name = Path.GetFileName(src);
        if (name.Length == 64 && name.All(Uri.IsHexDigit)
            && string.Equals(Path.GetDirectoryName(Path.GetFullPath(src))?.TrimEnd('\\', '/'), Path.GetFullPath(blobsDir).TrimEnd('\\', '/'), StringComparison.OrdinalIgnoreCase))
        {
            RememberFileSha(dest, name.ToLowerInvariant());
        }
    }

    private static void CopyFileAtomicCore(string src, string dest)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(dest)!);
        var tmp = $"{dest}.{Guid.NewGuid():N}.tmp";
        try
        {
            File.Copy(src, tmp, overwrite: true);
            File.Move(tmp, dest, overwrite: true);
        }
        catch
        {
            try { if (File.Exists(tmp)) File.Delete(tmp); } catch { }
            throw;
        }
    }

    private bool IsProjectMaterializedLocally(string pid, string mod) => mod switch
    {
        "music-studio" => File.Exists(Path.Combine(rootDir, "musica", pid, "projeto.json")),
        "video-studio" => File.Exists(Path.Combine(rootDir, "estudio", "projetos", pid, "projeto.json")),
        "image-editor" => File.Exists(Path.Combine(rootDir, "imagem", pid, "manifest.json")),
        "stickers" => pid.StartsWith("sticker-", StringComparison.Ordinal)
            && IsValidStickerPackId(pid["sticker-".Length..])
            && File.Exists(Path.Combine(rootDir, "figurinhas", pid["sticker-".Length..], "pacote.json")),
        _ => true,
    };

    private void MaterializeProjectLocal(
        string projectId,
        string moduleId,
        byte[] stateBytes,
        List<(string OriginalName, string BlobPath)> materializedAssets,
        Dictionary<string, string> blobPathsBySha)
    {
        switch (moduleId)
        {
            case "music-studio":
                MaterializeMusicProjectLocalFromFiles(projectId, stateBytes, materializedAssets);
                break;
            case "video-studio":
                MaterializeVideoProjectLocalFromFiles(projectId, stateBytes, blobPathsBySha);
                break;
            case "image-editor":
                MaterializeImageProjectLocalFromFiles(projectId, stateBytes, blobPathsBySha);
                break;
            case "stickers":
                MaterializeStickerPackLocalFromFiles(stateBytes, blobPathsBySha);
                break;
        }
    }

    private void MaterializeVideoProjectLocalFromFiles(string projectId, byte[] stateBytes, Dictionary<string, string> blobPathsBySha)
    {
        if (!IsSafeRelPath(projectId) || projectId.Contains('/')) return;
        if (JsonNode.Parse(stateBytes) is not JsonObject stateObj || stateObj["projeto"] is not JsonObject projObj) return;
        var title = stateObj["title"]?.GetValue<string>() ?? "Estúdio de Vídeo";
        var dir = Path.Combine(rootDir, "estudio", "projetos", projectId);
        Directory.CreateDirectory(dir);
        if (stateObj["files"] is JsonArray filesArr)
        {
            foreach (var fNode in filesArr)
            {
                if (fNode is not JsonObject fo) continue;
                var relPath = fo["relPath"]?.GetValue<string>();
                var sha = fo["sha256"]?.GetValue<string>();
                if (!IsSafeRelPath(relPath) || string.IsNullOrEmpty(sha)) continue;
                var blobPath = blobPathsBySha.GetValueOrDefault(sha) ?? GetBlobFilePath(sha);
                if (blobPath is null || !File.Exists(blobPath)) continue;
                var dest = Path.Combine(dir, relPath!.Replace('/', Path.DirectorySeparatorChar));
                CopyFileAtomic(blobPath, dest);
            }
        }
        var metaTmp = Path.Combine(dir, "meta.json.tmp");
        File.WriteAllText(metaTmp, new JsonObject { ["title"] = title, ["projectId"] = projectId }.ToJsonString(), Encoding.UTF8);
        File.Move(metaTmp, Path.Combine(dir, "meta.json"), overwrite: true);
        var projTmp = Path.Combine(dir, "projeto.json.tmp");
        File.WriteAllText(projTmp, projObj.ToJsonString(), Encoding.UTF8);
        File.Move(projTmp, Path.Combine(dir, "projeto.json"), overwrite: true);
    }

    private void MaterializeImageProjectLocalFromFiles(string projectId, byte[] stateBytes, Dictionary<string, string> blobPathsBySha)
    {
        if (JsonNode.Parse(stateBytes) is not JsonObject stateObj || stateObj["manifest"] is not JsonObject manifestObj) return;
        var docId = stateObj["documentId"]?.GetValue<string>() ?? manifestObj["documentId"]?.GetValue<string>() ?? projectId;
        if (!IsSafeRelPath(docId) || docId.Contains('/')) return;
        var dir = Path.Combine(rootDir, "imagem", docId);
        Directory.CreateDirectory(dir);
        if (stateObj["files"] is JsonArray filesArr)
        {
            foreach (var fNode in filesArr)
            {
                if (fNode is not JsonObject fo) continue;
                var relPath = fo["relPath"]?.GetValue<string>();
                var sha = fo["sha256"]?.GetValue<string>();
                if (!IsSafeRelPath(relPath) || string.IsNullOrEmpty(sha)) continue;
                var blobPath = blobPathsBySha.GetValueOrDefault(sha) ?? GetBlobFilePath(sha);
                if (blobPath is null || !File.Exists(blobPath)) continue;
                var dest = Path.Combine(dir, relPath!.Replace('/', Path.DirectorySeparatorChar));
                CopyFileAtomic(blobPath, dest);
            }
        }
        var mfTmp = Path.Combine(dir, "manifest.json.tmp");
        File.WriteAllText(mfTmp, manifestObj.ToJsonString(), Encoding.UTF8);
        File.Move(mfTmp, Path.Combine(dir, "manifest.json"), overwrite: true);
    }

    private void MaterializeStickerPackLocalFromFiles(byte[] stateBytes, Dictionary<string, string> blobPathsBySha)
    {
        if (JsonNode.Parse(stateBytes) is not JsonObject stateObj || stateObj["pacote"] is not JsonObject pacoteObj) return;
        var packId = stateObj["packId"]?.GetValue<string>();
        if (!IsValidStickerPackId(packId)) return;
        var dir = Path.Combine(rootDir, "figurinhas", packId!);
        Directory.CreateDirectory(dir);
        if (stateObj["files"] is JsonArray filesArr)
        {
            foreach (var fNode in filesArr)
            {
                if (fNode is not JsonObject fo) continue;
                var relPath = fo["relPath"]?.GetValue<string>();
                var sha = fo["sha256"]?.GetValue<string>();
                if (!IsSafeRelPath(relPath) || string.IsNullOrEmpty(sha)) continue;
                var blobPath = blobPathsBySha.GetValueOrDefault(sha) ?? GetBlobFilePath(sha);
                if (blobPath is null || !File.Exists(blobPath)) continue;
                var dest = Path.Combine(dir, relPath!.Replace('/', Path.DirectorySeparatorChar));
                CopyFileAtomic(blobPath, dest);
            }
        }
        var packTmp = Path.Combine(dir, "pacote.json.tmp");
        File.WriteAllText(packTmp, pacoteObj.ToJsonString(), Encoding.UTF8);
        File.Move(packTmp, Path.Combine(dir, "pacote.json"), overwrite: true);
    }

    public Task<WindowsSyncSummary> SyncNowAsync(CancellationToken ct = default) =>
        Task.Run(() => SyncNowCoreAsync(ct), ct);

    private async Task<WindowsSyncSummary> SyncNowCoreAsync(CancellationToken ct)
    {
        await syncLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            ReportProgress("Preparando sincronização", "Verificando projetos locais (Música, Vídeo, Imagem e Figurinhas)…", 0, 0, 0);
            await RefreshSessionAsync(ct).ConfigureAwait(false);
            if (session is null) throw new InvalidOperationException("Conta Google não conectada.");
            if (session.DeletionPending)
                throw new InvalidOperationException("A sincronização está pausada porque sua conta do SLT Cloud Sync está em exclusão pendente.");

            // 0. Descobre projetos locais existentes de todos os módulos (em streaming, sem bloquear UI)
            IngestAllLocalProjects();

            var ns = session.DriveNamespace;
            var gen = session.Generation;
            // Mover para a Lixeira, restaurar e excluir de vez feitos neste PC seguem para a nuvem.
            var pushed = await PushLifecycleOpsAsync(gen, ct).ConfigureAwait(false);

            // 1. PUSH: reserva todos os blobs primeiro para calcular o total EXATO de bytes a enviar
            // Figurinhas são exclusivas do Android; projetos em conflito legado também entram para autocura.
            var pending = ListProjects()
                .Where(p => p.Lifecycle == "ACTIVE" && p.ModuleId != "stickers"
                    && p.SyncState is "queued" or "localOnly" or "failedRetryable" or "conflict")
                .ToList();

            var pushPlan = new List<(
                WindowsCloudProject Proj,
                JsonObject ManifestObj,
                JsonObject StateObjRef,
                JsonArray AssetsArr,
                Dictionary<string, string> MimeBySha,
                string OpId,
                JsonArray Reservations)>();
            var seenUploadShas = new HashSet<string>(StringComparer.Ordinal);
            long totalUploadBytes = 0;
            var totalUploadFiles = 0;

            foreach (var proj in pending)
            {
                ct.ThrowIfCancellationRequested();
                if (string.IsNullOrEmpty(proj.HeadRevisionId)) continue;
                var revJson = GetRevisionManifestJson(proj.HeadRevisionId);
                if (revJson is null || JsonNode.Parse(revJson) is not JsonObject manifestObj) continue;

                var stateObjRef = manifestObj["stateObject"]!.AsObject();
                var stateSha = stateObjRef["sha256"]!.GetValue<string>();
                var stateLen = stateObjRef["bytes"]!.GetValue<long>();
                var assetsArr = manifestObj["assets"] as JsonArray ?? new JsonArray();

                var blobList = new JsonArray
                {
                    new JsonObject { ["sha256"] = stateSha, ["bytes"] = stateLen },
                };
                var mimeBySha = new Dictionary<string, string>(StringComparer.Ordinal) { [stateSha] = "application/json" };
                foreach (var a in assetsArr)
                {
                    if (a is not JsonObject ao) continue;
                    var sha = ao["sha256"]!.GetValue<string>();
                    var len = ao["bytes"]!.GetValue<long>();
                    if (!mimeBySha.ContainsKey(sha))
                    {
                        mimeBySha[sha] = ao["mime"]?.GetValue<string>() ?? "application/octet-stream";
                        blobList.Add(new JsonObject { ["sha256"] = sha, ["bytes"] = len });
                    }
                }

                var opId = Guid.NewGuid().ToString();
                var reserveBody = new JsonObject
                {
                    ["opId"] = opId,
                    ["generation"] = gen,
                    ["blobs"] = blobList,
                }.ToJsonString();

                using var resReq = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/blobs/reserve");
                resReq.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
                resReq.Content = new StringContent(reserveBody, Encoding.UTF8, "application/json");
                using var resResp = await http.SendAsync(resReq, ct).ConfigureAwait(false);
                resResp.EnsureSuccessStatusCode();
                var resDoc = JsonNode.Parse(await resResp.Content.ReadAsStringAsync(ct).ConfigureAwait(false))!.AsObject();
                var reservations = resDoc["reservations"]!.AsArray();

                foreach (var rNode in reservations)
                {
                    var rObj = rNode!.AsObject();
                    if (rObj["alreadyUploaded"]?.GetValue<bool>() != true)
                    {
                        var sha = rObj["sha256"]!.GetValue<string>();
                        if (seenUploadShas.Add(sha))
                        {
                            var bPath = GetBlobFilePath(sha);
                            var fileLen = bPath is not null ? new FileInfo(bPath).Length : rObj["bytes"]!.GetValue<long>();
                            totalUploadBytes += fileLen;
                            totalUploadFiles++;
                        }
                    }
                }

                pushPlan.Add((proj, manifestObj, stateObjRef, assetsArr, mimeBySha, opId, reservations));
            }

            var uploadSpeed = new WindowsSpeedTracker();
            var uploadedShasThisRun = new HashSet<string>(StringComparer.Ordinal);
            long uploadedTotal = 0;
            var uploadedFileIdx = 0;

            for (var pIdx = 0; pIdx < pushPlan.Count; pIdx++)
            {
                ct.ThrowIfCancellationRequested();
                var item = pushPlan[pIdx];
                var proj = item.Proj;

                foreach (var rNode in item.Reservations)
                {
                    ct.ThrowIfCancellationRequested();
                    var rObj = rNode!.AsObject();
                    var sha = rObj["sha256"]!.GetValue<string>();
                    var bLen = rObj["bytes"]!.GetValue<long>();
                    var driveFileId = rObj["driveFileId"]?.GetValue<string>() ?? "";
                    var driveName = rObj["driveName"]!.GetValue<string>();
                    var already = rObj["alreadyUploaded"]?.GetValue<bool>() == true;
                    if (already || uploadedShasThisRun.Contains(sha))
                    {
                        if (!string.IsNullOrEmpty(driveFileId)) SaveBlobDriveFileId(sha, bLen, driveFileId);
                        continue;
                    }

                    uploadedFileIdx++;
                    var fileNum = uploadedFileIdx;
                    var blobPath = GetBlobFilePath(sha) ?? throw new InvalidOperationException($"Blob local ausente: {sha}");
                    var appProps = new Dictionary<string, string>
                    {
                        ["sltNamespace"] = ns,
                        ["kind"] = "blob",
                        ["schema"] = "1",
                        ["opaqueId"] = sha,
                        ["gen"] = gen.ToString(),
                        ["hash"] = sha,
                    };
                    var uploadedId = await UploadDriveFileAsync(
                        string.IsNullOrEmpty(driveFileId) ? null : driveFileId,
                        driveName,
                        item.MimeBySha.GetValueOrDefault(sha, "application/octet-stream"),
                        blobPath,
                        appProps,
                        ct,
                        onBytesSent: delta =>
                        {
                            uploadedTotal += delta;
                            var denom = Math.Max(totalUploadBytes, uploadedTotal);
                            var pct = denom > 0 ? uploadedTotal * 100.0 / denom : 100.0;
                            ReportProgress(
                                $"Enviando ao Google Drive ({pIdx + 1}/{pushPlan.Count})",
                                $"\"{proj.Title}\" · arquivo {fileNum}/{Math.Max(1, totalUploadFiles)}",
                                pct,
                                uploadedTotal,
                                denom,
                                uploadSpeed);
                        }).ConfigureAwait(false);

                    var confirmBody = new JsonObject { ["sha256"] = sha, ["driveFileId"] = uploadedId }.ToJsonString();
                    using var confReq = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/blobs/confirm");
                    confReq.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
                    confReq.Content = new StringContent(confirmBody, Encoding.UTF8, "application/json");
                    using var confResp = await http.SendAsync(confReq, ct).ConfigureAwait(false);
                    confResp.EnsureSuccessStatusCode();
                    SaveBlobDriveFileId(sha, bLen, uploadedId);
                    uploadedShasThisRun.Add(sha);
                }

                ReportProgress(
                    $"Confirmando ({pIdx + 1}/{pushPlan.Count})",
                    $"Registrando revisão de \"{proj.Title}\" na nuvem…",
                    totalUploadBytes > 0 ? Math.Min(99.5, uploadedTotal * 100.0 / Math.Max(1, totalUploadBytes)) : 95.0,
                    uploadedTotal,
                    Math.Max(totalUploadBytes, uploadedTotal),
                    uploadSpeed);

                var activeManifest = item.ManifestObj;
                var activeTitle = proj.Title;
                var activeStateRef = item.StateObjRef;
                var parentsArr = activeManifest["parents"] as JsonArray ?? new JsonArray();
                var baseRevId = parentsArr.Count > 0 ? parentsArr[0]?.GetValue<string>() : null;

                var revBytes = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(activeManifest));
                var revProps = new Dictionary<string, string>
                {
                    ["sltNamespace"] = ns,
                    ["kind"] = "rev",
                    ["schema"] = "1",
                    ["opaqueId"] = proj.HeadRevisionId!,
                    ["gen"] = gen.ToString(),
                };
                var manifestDriveFileId = await UploadDriveObjectAsync(
                    null,
                    $"SLTC1.rev.{proj.HeadRevisionId}",
                    "application/json",
                    revBytes,
                    revProps,
                    ct).ConfigureAwait(false);

                var commitObj = new JsonObject
                {
                    ["kind"] = "project",
                    ["opId"] = item.OpId,
                    ["generation"] = gen,
                    ["projectId"] = proj.ProjectId,
                    ["moduleId"] = proj.ModuleId,
                    ["revisionId"] = proj.HeadRevisionId,
                    ["parents"] = parentsArr.DeepClone(),
                    ["baseRevisionId"] = baseRevId is null ? null : JsonValue.Create(baseRevId),
                    ["stateObject"] = activeStateRef.DeepClone(),
                    ["assets"] = item.AssetsArr.DeepClone(),
                    ["manifestDriveFileId"] = manifestDriveFileId,
                    ["lastWriterWins"] = true,
                    ["editedAtMs"] = EditedAtOf(activeManifest, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()),
                };

                var (comCode, comDoc) = await PostJsonAsync("/api/cloud-sync/v1/commits", commitObj, item.OpId, ct).ConfigureAwait(false);
                if (comCode == 409 && comDoc?["error"]?.GetValue<string>() == "ENTITY_PURGED")
                {
                    // Excluído de vez em outro aparelho depois desta edição: a exclusão vale aqui também.
                    SetProjectState(proj.ProjectId, "PURGED", "purged");
                    AddTombstone(proj.ProjectId, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                    continue;
                }
                if (comCode is < 200 or >= 300 || comDoc is null) throw new InvalidOperationException($"Commit falhou (HTTP {comCode}).");
                var committedAt = comDoc["committedAt"]?.GetValue<string>() ?? DateTimeOffset.UtcNow.ToString("O");
                var head = comDoc["head"]?.GetValue<string>() ?? proj.HeadRevisionId;
                var superseded = comDoc["superseded"]?.GetValue<bool>() == true || comDoc["forkRequired"]?.GetValue<bool>() == true;
                if (superseded && comDoc["lifecycle"]?.GetValue<string>() == "TRASHED")
                {
                    // A exclusão feita em outro aparelho é mais recente que esta edição: o projeto sai deste PC também
                    // (continua 90 dias na Lixeira do SLT Cloud).
                    SetProjectState(proj.ProjectId, "TRASHED", "trashed");
                    UpsertTrashRow(proj.ProjectId, proj.ModuleId, proj.Title, head ?? "", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), 0, proj.EstimatedBytes);
                    var gone = MaterializedDirFor(proj.ProjectId, proj.ModuleId);
                    if (gone is not null && Directory.Exists(gone))
                    {
                        try { Directory.Delete(gone, recursive: true); } catch { /* arquivo em uso: fica para depois */ }
                    }
                    ForgetDisk(proj.ProjectId);
                    continue;
                }
                using (var conn = OpenDb())
                using (var cmd = conn.CreateCommand())
                {
                    // Um projeto só em todos os aparelhos: se a versão da nuvem é mais nova, ela vale e o Pull grava
                    // essa versão aqui (a impressão digital do disco aponta para a revisão antiga).
                    cmd.CommandText = "UPDATE projects SET sync_state = 'synced', head_revision_id = $h, conflict_heads_json = '[]', last_synced_at = $at, last_error = NULL WHERE account_scope = $sc AND project_id = $id;";
                    cmd.Parameters.AddWithValue("$h", string.IsNullOrEmpty(head) ? DBNull.Value : head);
                    cmd.Parameters.AddWithValue("$at", committedAt);
                    cmd.Parameters.AddWithValue("$sc", AccountScope);
                    cmd.Parameters.AddWithValue("$id", proj.ProjectId);
                    cmd.ExecuteNonQuery();
                }
                // Conteúdo idêntico ao que já estava na nuvem (deduplicado): a pasta espelha o head remoto.
                if (!superseded && !string.IsNullOrEmpty(head) && head != proj.HeadRevisionId)
                    RetargetDiskRevision(proj.ProjectId, proj.HeadRevisionId!, head);
                pushed++;
            }

            // Limpa eventual cache local antigo de figurinhas no Windows (figurinhas são exclusivas do Android; nuvem permanece intacta).
            using (var connClean = OpenDb())
            using (var cmdClean = connClean.CreateCommand())
            {
                cmdClean.CommandText = """
                    DELETE FROM projects WHERE account_scope = $sc AND module_id = 'stickers';
                    DELETE FROM trash WHERE account_scope = $sc AND module_id = 'stickers';
                    """;
                cmdClean.Parameters.AddWithValue("$sc", AccountScope);
                cmdClean.ExecuteNonQuery();
            }

            // 2. PULL: busca estado e manifestos de TODOS os projetos a baixar primeiro para somar o total EXATO de bytes
            ct.ThrowIfCancellationRequested();
            await PushPendingSettingsAsync(gen, ct).ConfigureAwait(false);
            ReportProgress("Verificando atualizações", "Consultando estado da conta no SLT Cloud…", 0, 0, 0);
            using var stReq = new HttpRequestMessage(HttpMethod.Get, $"{apiBase}/api/cloud-sync/v1/state");
            stReq.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
            using var stRes = await http.SendAsync(stReq, ct).ConfigureAwait(false);
            stRes.EnsureSuccessStatusCode();
            var stDoc = JsonNode.Parse(await stRes.Content.ReadAsStringAsync(ct).ConfigureAwait(false))!.AsObject();
            var cursor = stDoc["meta"]?["sequence"]?.GetValue<long>() ?? stDoc["cursor"]?.GetValue<long>() ?? 0L;

            var devicePlatforms = new Dictionary<string, string>(StringComparer.Ordinal);
            if (stDoc["devicePlatforms"] is JsonObject dpObj)
            {
                foreach (var kv in dpObj)
                {
                    if (kv.Value?.GetValue<string>() is string plat && !string.IsNullOrEmpty(plat))
                        devicePlatforms[kv.Key] = plat;
                }
            }

            var blobMap = new Dictionary<string, string>(StringComparer.Ordinal);
            var blobSizeMap = new Dictionary<string, long>(StringComparer.Ordinal);
            if (stDoc["blobs"] is JsonArray remoteBlobs)
            {
                foreach (var bNode in remoteBlobs)
                {
                    if (bNode is not JsonObject bo) continue;
                    var sha = bo["sha256"]?.GetValue<string>();
                    var fid = bo["driveFileId"]?.GetValue<string>();
                    var bBytes = bo["bytes"]?.GetValue<long>() ?? 0L;
                    var status = bo["status"]?.GetValue<string>();
                    if (!string.IsNullOrEmpty(sha) && !string.IsNullOrEmpty(fid) && status == "confirmed")
                    {
                        blobMap[sha] = fid;
                        blobSizeMap[sha] = bBytes;
                        SaveBlobDriveFileId(sha, bBytes, fid);
                    }
                }
            }

            var remoteTombstoneMs = new Dictionary<string, long>(StringComparer.Ordinal);
            ApplyRemoteSettings(stDoc["settings"] as JsonArray);
            if (stDoc["tombstones"] is JsonArray remoteTombs)
            {
                foreach (var tNode in remoteTombs)
                {
                    if (tNode is JsonObject to && to["entityId"]?.GetValue<string>() is string tid)
                        remoteTombstoneMs[tid] = ParseIsoMs(to["purgedAt"]?.GetValue<string>());
                }
            }

            var revMap = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
            if (stDoc["revisions"] is JsonArray remoteRevs)
            {
                foreach (var rNode in remoteRevs)
                {
                    if (rNode is JsonObject ro && ro["revisionId"]?.GetValue<string>() is string rid)
                        revMap[rid] = ro;
                }
            }

            var pulled = 0;
            var pullPlan = new List<(string Pid, string Mod, string HeadRevId, string? ManifestDriveId, JsonObject FullManifest, string Title, string StateSha)>();
            var seenDownloadShas = new HashSet<string>(StringComparer.Ordinal);
            long totalDownloadBytes = 0;
            var totalDownloadFiles = 0;

            if (stDoc["projects"] is JsonArray remoteProjects)
            {
                var remoteProjectIds = new HashSet<string>(StringComparer.Ordinal);
                foreach (var pNode in remoteProjects)
                {
                    if (pNode is JsonObject po && po["projectId"]?.GetValue<string>() is string id && !string.IsNullOrEmpty(id))
                        remoteProjectIds.Add(id);
                }

                // Conflitos antigos no coordenador: nada de cópias. A versão editada por último vira o head e o resto sai.
                foreach (var pNode in remoteProjects)
                {
                    ct.ThrowIfCancellationRequested();
                    if (pNode is not JsonObject po) continue;
                    var pid = po["projectId"]?.GetValue<string>();
                    var mod = po["moduleId"]?.GetValue<string>() ?? "music-studio";
                    var lifecycle = po["lifecycle"]?.GetValue<string>() ?? "ACTIVE";
                    var headRevId = po["headRevisionId"]?.GetValue<string>();
                    if (string.IsNullOrEmpty(pid) || lifecycle != "ACTIVE" || mod == "stickers") continue;
                    if (po["conflictHeads"] is not JsonArray chArr || chArr.Count == 0) continue;
                    try
                    {
                        static long RevEdited(Dictionary<string, JsonObject> map, string? id) =>
                            id is not null && map.TryGetValue(id, out var r) && r["editedAtMs"] is JsonValue v && v.TryGetValue<long>(out var ms) ? ms : 0;
                        var newestRev = headRevId;
                        var newestAt = RevEdited(revMap, headRevId);
                        foreach (var cNode in chArr)
                        {
                            var cRev = cNode?.GetValue<string>();
                            var at = RevEdited(revMap, cRev);
                            if (!string.IsNullOrEmpty(cRev) && at > newestAt) { newestRev = cRev; newestAt = at; }
                        }
                        if (newestRev != headRevId && newestRev is not null && revMap.TryGetValue(newestRev, out var cMeta))
                        {
                            var cDriveId = cMeta["driveFileId"]?.GetValue<string>();
                            var cManifest = !string.IsNullOrEmpty(cDriveId)
                                ? JsonNode.Parse(await DownloadDriveFileAsync(cDriveId, null, ct).ConfigureAwait(false))?.AsObject()
                                : cMeta;
                            var cStateSha = cManifest?["stateObject"]?["sha256"]?.GetValue<string>();
                            byte[]? cStateBytes = string.IsNullOrEmpty(cStateSha) ? null : GetBlob(cStateSha);
                            if (cStateBytes is null && !string.IsNullOrEmpty(cStateSha))
                            {
                                var fid = blobMap.GetValueOrDefault(cStateSha) ?? GetBlobDriveFileId(cStateSha);
                                if (!string.IsNullOrEmpty(fid))
                                {
                                    cStateBytes = await DownloadDriveFileAsync(fid, cStateSha, ct).ConfigureAwait(false);
                                    PutBlobAtomic(cStateBytes, fid);
                                }
                            }
                            if (cManifest is not null && cStateBytes is not null)
                            {
                                var title = (headRevId is not null && revMap.TryGetValue(headRevId, out var hm) ? hm["title"]?.GetValue<string>() : null)
                                    ?? cManifest["title"]?.GetValue<string>() ?? "Projeto";
                                var newHead = await CommitContentAsHeadAsync(mod, pid, title, cStateBytes,
                                    cManifest["assets"] as JsonArray ?? new JsonArray(), headRevId, newestAt, ns, gen, ct).ConfigureAwait(false);
                                if (newHead is not null)
                                {
                                    po["headRevisionId"] = newHead;
                                    headRevId = newHead;
                                    pushed++;
                                }
                            }
                        }
                        foreach (var cNode in chArr)
                        {
                            var cRev = cNode?.GetValue<string>();
                            if (!string.IsNullOrEmpty(cRev)) await ClearRemoteConflictAsync(pid, cRev, ct).ConfigureAwait(false);
                        }
                    }
                    catch (OperationCanceledException) { throw; }
                    catch { /* segue para os demais itens sem abortar o sync */ }
                }

                foreach (var pNode in remoteProjects)
                {
                    ct.ThrowIfCancellationRequested();
                    if (pNode is not JsonObject po) continue;
                    var pid = po["projectId"]?.GetValue<string>();
                    var mod = po["moduleId"]?.GetValue<string>() ?? "music-studio";
                    var lifecycle = po["lifecycle"]?.GetValue<string>() ?? "ACTIVE";
                    var headRevId = po["headRevisionId"]?.GetValue<string>();
                    if (string.IsNullOrEmpty(pid) || mod == "stickers") continue;
                    if (lifecycle == "TRASHED" || lifecycle == "PURGED")
                    {
                        var known = GetProject(pid);
                        if (known is not null && !(known.Lifecycle == lifecycle && known.SyncState is "trashed" or "purged"))
                        {
                            SetProjectState(pid, lifecycle, lifecycle == "PURGED" ? "purged" : "trashed");
                            if (lifecycle == "TRASHED")
                            {
                                var deletedAt = po["deletedAtMs"]?.GetValue<long?>() ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                                UpsertTrashRow(
                                    pid, mod, known.Title, headRevId ?? known.HeadRevisionId ?? "",
                                    deletedAt,
                                    po["purgeAfterMs"]?.GetValue<long?>() ?? 0,
                                    known.EstimatedBytes);
                                // Excluído em outro aparelho e sem edição posterior aqui: sai deste PC também
                                // (Restaurar na Lixeira traz de volta). Editado depois: fica e volta na próxima sincronização.
                                var local = CandidateFor(pid, mod);
                                if (local is not null &&
                                    CloudSyncDuplicates.DecideLastWriterWins(local.EditedAtMs, deletedAt + 1) != "incoming")
                                {
                                    var gone = MaterializedDirFor(pid, mod);
                                    if (gone is not null && Directory.Exists(gone))
                                    {
                                        try { Directory.Delete(gone, recursive: true); } catch { /* arquivo em uso: fica para depois */ }
                                    }
                                    ForgetDisk(pid);
                                }
                            }
                            else
                            {
                                DeleteTrashRow(pid);
                                AddTombstone(pid, remoteTombstoneMs.GetValueOrDefault(pid, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));
                            }
                            pulled++;
                        }
                        continue;
                    }
                    if (lifecycle != "ACTIVE" || string.IsNullOrEmpty(headRevId)) continue;

                    var localProj = GetProject(pid);
                    if (localProj is not null && localProj.Lifecycle != "ACTIVE")
                    {
                        // Exclusão feita aqui ainda não confirmada na nuvem: não ressuscita o projeto.
                        if (localProj.SyncState is "queued" or "purgePending") continue;
                        // Restaurado em outro aparelho: sai da Lixeira deste PC.
                        DeleteTrashRow(pid);
                    }
                    // Tirado só deste PC: a nuvem guarda, mas não baixa de novo até o usuário pedir.
                    if (localProj is not null && !localProj.LocalAvailable) continue;
                    var localMaterialized = IsProjectMaterializedLocally(pid, mod);
                    var diskRev = DiskRevisionOf(pid);
                    var diskMatchesHead = diskRev is null
                        || (diskRev.Length == 0 && localProj?.HeadRevisionId == headRevId)
                        || diskRev == headRevId;
                    if (localProj is not null && localProj.Lifecycle == "ACTIVE" && localProj.HeadRevisionId == headRevId
                        && localMaterialized && localProj.SyncState == "synced" && diskMatchesHead) continue;
                    if (!revMap.TryGetValue(headRevId, out var revMeta)) continue;

                    var manifestDriveId = revMeta["driveFileId"]?.GetValue<string>();
                    JsonObject fullManifest;
                    if (!string.IsNullOrEmpty(manifestDriveId))
                    {
                        var rawManifest = await DownloadDriveFileAsync(manifestDriveId, null, ct).ConfigureAwait(false);
                        fullManifest = JsonNode.Parse(rawManifest)!.AsObject();
                    }
                    else
                    {
                        fullManifest = revMeta.DeepClone().AsObject();
                    }

                    var title = fullManifest["title"]?.GetValue<string>() ?? localProj?.Title ?? $"Projeto {mod}";
                    var stateSha = fullManifest["stateObject"]?["sha256"]?.GetValue<string>();
                    if (string.IsNullOrEmpty(stateSha)) continue;

                    if (fullManifest["assets"] is JsonArray aCountArr)
                    {
                        foreach (var aNode in aCountArr)
                        {
                            if (aNode is not JsonObject ao) continue;
                            var aSha = ao["sha256"]?.GetValue<string>();
                            if (!string.IsNullOrEmpty(aSha) && GetBlobFilePath(aSha) is null
                                && (blobMap.ContainsKey(aSha) || GetBlobDriveFileId(aSha) is not null)
                                && seenDownloadShas.Add(aSha))
                            {
                                var manifestLen = ao["bytes"]?.GetValue<long>() ?? 0L;
                                totalDownloadBytes += manifestLen > 0 ? manifestLen : blobSizeMap.GetValueOrDefault(aSha, 0L);
                                totalDownloadFiles++;
                            }
                        }
                    }

                    pullPlan.Add((pid, mod, headRevId, manifestDriveId, fullManifest, title, stateSha));
                }
            }

            var downloadSpeed = new WindowsSpeedTracker();
            long downloadedTotal = 0;
            var downloadedFileIdx = 0;

            foreach (var item in pullPlan)
            {
                ct.ThrowIfCancellationRequested();
                var stateBytes = GetBlob(item.StateSha);
                if (stateBytes is null)
                {
                    var stateDriveId = blobMap.GetValueOrDefault(item.StateSha) ?? GetBlobDriveFileId(item.StateSha)
                        ?? throw new InvalidOperationException($"Blob de estado não localizado no Drive: {item.StateSha[..12]}");
                    stateBytes = await DownloadDriveFileAsync(stateDriveId, item.StateSha, ct).ConfigureAwait(false);
                    PutBlobAtomic(stateBytes, stateDriveId);
                }

                long totalBytes = stateBytes.Length;
                var materializedAssets = new List<(string OriginalName, string BlobPath)>();
                var blobPathsBySha = new Dictionary<string, string>(StringComparer.Ordinal);
                if (item.FullManifest["assets"] is JsonArray aArr)
                {
                    foreach (var aNode in aArr)
                    {
                        ct.ThrowIfCancellationRequested();
                        if (aNode is not JsonObject ao) continue;
                        var aSha = ao["sha256"]?.GetValue<string>();
                        if (string.IsNullOrEmpty(aSha)) continue;
                        var blobPath = GetBlobFilePath(aSha);
                        long assetLen;
                        if (blobPath is null)
                        {
                            var aDriveId = blobMap.GetValueOrDefault(aSha) ?? GetBlobDriveFileId(aSha);
                            if (string.IsNullOrEmpty(aDriveId)) continue;
                            downloadedFileIdx++;
                            var fileNum = downloadedFileIdx;
                            (blobPath, assetLen) = await DownloadDriveFileToBlobAsync(
                                aDriveId,
                                aSha,
                                ct,
                                onBytesReceived: delta =>
                                {
                                    downloadedTotal += delta;
                                    var denom = Math.Max(totalDownloadBytes, downloadedTotal);
                                    var pct = denom > 0 ? downloadedTotal * 100.0 / denom : 100.0;
                                    ReportProgress(
                                        "Baixando do Google Drive",
                                        $"\"{item.Title}\" · arquivo {fileNum}/{Math.Max(1, totalDownloadFiles)}",
                                        pct,
                                        downloadedTotal,
                                        denom,
                                        downloadSpeed);
                                }).ConfigureAwait(false);
                        }
                        else
                        {
                            assetLen = new FileInfo(blobPath).Length;
                        }
                        totalBytes += assetLen;
                        var origName = ao["originalName"]?.GetValue<string>() ?? $"{aSha[..12]}.bin";
                        materializedAssets.Add((origName, blobPath));
                        blobPathsBySha[aSha] = blobPath;
                    }
                }

                using (var conn = OpenDb())
                using (var tx = conn.BeginTransaction())
                {
                    using (var rCmd = conn.CreateCommand())
                    {
                        rCmd.Transaction = tx;
                        rCmd.CommandText = "INSERT OR REPLACE INTO revisions (revision_id, project_id, manifest_json, drive_file_id, pinned) VALUES ($r, $p, $m, $d, 0);";
                        rCmd.Parameters.AddWithValue("$r", item.HeadRevId);
                        rCmd.Parameters.AddWithValue("$p", item.Pid);
                        rCmd.Parameters.AddWithValue("$m", CanonicalJson.Serialize(item.FullManifest));
                        rCmd.Parameters.AddWithValue("$d", (object?)item.ManifestDriveId ?? DBNull.Value);
                        rCmd.ExecuteNonQuery();
                    }
                    using (var pCmd = conn.CreateCommand())
                    {
                        pCmd.Transaction = tx;
                        pCmd.CommandText = """
                            INSERT OR REPLACE INTO projects
                            (account_scope, project_id, module_id, title, lifecycle, sync_state, head_revision_id, conflict_heads_json, revision_ids_json, local_available, keep_offline, updated_at, last_synced_at, last_error, estimated_bytes, migration_id)
                            VALUES ($sc, $id, $mod, $tit, 'ACTIVE', 'synced', $head, '[]', $revs, 1, 1, $upd, $ls, NULL, $bytes, NULL);
                            """;
                        pCmd.Parameters.AddWithValue("$sc", AccountScope);
                        pCmd.Parameters.AddWithValue("$id", item.Pid);
                        pCmd.Parameters.AddWithValue("$mod", item.Mod);
                        pCmd.Parameters.AddWithValue("$tit", item.Title);
                        pCmd.Parameters.AddWithValue("$head", item.HeadRevId);
                        pCmd.Parameters.AddWithValue("$revs", JsonSerializer.Serialize(new[] { item.HeadRevId }));
                        var nowIso = DateTimeOffset.UtcNow.ToString("O");
                        pCmd.Parameters.AddWithValue("$upd", item.FullManifest["createdAt"]?.GetValue<string>() ?? nowIso);
                        pCmd.Parameters.AddWithValue("$ls", nowIso);
                        pCmd.Parameters.AddWithValue("$bytes", totalBytes);
                        pCmd.ExecuteNonQuery();
                    }
                    tx.Commit();
                }

                MaterializeProjectLocal(item.Pid, item.Mod, stateBytes, materializedAssets, blobPathsBySha);
                RecordMaterialized(item.Pid, item.Mod, item.HeadRevId);
                pulled++;
            }

            // 3. Limpeza das cópias repetidas (`-android-2`, `-desktop-3`...) de conteúdo idêntico (Lixeira de 90 dias).
            var cleaned = 0;
            try { cleaned = await ConsolidateDuplicateCopiesAsync(ns, gen, ct).ConfigureAwait(false); }
            catch (OperationCanceledException) { throw; }
            catch { /* a limpeza é tentada de novo na próxima sincronização */ }

            WindowsCloudQuota? quota = null;
            try { quota = await FetchDriveQuotaAsync(ct).ConfigureAwait(false); } catch { /* quota opcional */ }
            // Toda sincronização completa também é o backup na nuvem: os dois horários avançam juntos.
            var nowDone = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var cfg = LoadAutoBackupConfig();
            SaveAutoBackupConfig(cfg with { LastSyncAtMs = nowDone, LastBackupAtMs = nowDone });
            return new WindowsSyncSummary(pushed, pulled, cursor, quota, cleaned);
        }
        finally
        {
            FlushFileHashes();
            ReportProgress("Concluído", "", 100, 0, 0, isActive: false);
            syncLock.Release();
        }
    }

    public Task<WindowsCloudBackupSummary> BackupNowToCloudAsync(CancellationToken ct = default) =>
        Task.Run(async () =>
        {
            var sync = await SyncNowCoreAsync(ct).ConfigureAwait(false);
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var cfg = LoadAutoBackupConfig();
            SaveAutoBackupConfig(cfg with { LastBackupAtMs = now, LastSyncAtMs = now });
            var totalActive = ListProjects().Count(p => p.Lifecycle == "ACTIVE");
            return new WindowsCloudBackupSummary(sync.PushedProjects, sync.PulledProjects, totalActive, sync.Quota, sync.CleanedDuplicates);
        }, ct);

    public Task<bool> RunAutoBackupIfDueAsync(CancellationToken ct = default) =>
        Task.Run(() =>
        {
            if (session is null || session.DeletionPending || IsSyncRunning) return false;
            var cfg = LoadAutoBackupConfig();
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var elapsed = now - Math.Max(cfg.LastBackupAtMs, cfg.LastSyncAtMs);
            var due = cfg.Schedule switch
            {
                "on_open" => elapsed >= 5L * 60 * 1000,
                "daily" => elapsed >= 24L * 3600 * 1000,
                "weekly" => elapsed >= 7L * 24 * 3600 * 1000,
                "on_change" => ListProjects().Any(p => p.SyncState == "queued"),
                _ => false,
            };
            if (!due) return false;
            // Automática: segue em segundo plano sem balões; só o ícone discreto e o rodapé mostram o andamento.
            return StartBackgroundOperation(isBackup: false, automatic: true);
        }, ct);

    public static string NormalizePlatformSuffix(string? platform)
    {
        var p = (platform ?? "").Trim().ToLowerInvariant();
        return p switch
        {
            "android" => "android",
            "windows" or "desktop" or "pc" => "desktop",
            "web" or "pwa" or "browser" => "web",
            _ => "copia",
        };
    }

    public static string BuildPlatformSuffixTitle(string? baseTitle, string? platform, IEnumerable<string>? existingTitles = null)
    {
        var suffix = NormalizePlatformSuffix(platform);
        var raw = string.IsNullOrWhiteSpace(baseTitle) ? "Projeto" : baseTitle.Trim();
        var taken = new HashSet<string>(
            (existingTitles ?? []).Select(t => (t ?? "").Trim().ToLowerInvariant()).Where(t => t.Length > 0),
            StringComparer.Ordinal);
        var stripped = Regex.Replace(raw, $"-{Regex.Escape(suffix)}(?:-\\d+)?$", "", RegexOptions.IgnoreCase).Trim();
        if (string.IsNullOrEmpty(stripped)) stripped = raw;

        var first = $"{stripped}-{suffix}";
        if (!taken.Contains(first.ToLowerInvariant())) return first;
        var n = 2;
        while (taken.Contains($"{first}-{n}".ToLowerInvariant())) n++;
        return $"{first}-{n}";
    }

    public static byte[] ApplyTitleToStateJson(string moduleId, byte[] stateBytes, string newProjectId, string newTitle)
    {
        try
        {
            if (JsonNode.Parse(stateBytes) is not JsonObject obj) return stateBytes;
            switch (moduleId)
            {
                case "music-studio":
                    obj["id"] = newProjectId;
                    obj["titulo"] = newTitle;
                    break;
                case "video-studio":
                    obj["title"] = newTitle;
                    break;
                case "image-editor":
                    obj["documentId"] = newProjectId;
                    obj["title"] = newTitle;
                    if (obj["manifest"] is JsonObject m)
                    {
                        m["documentId"] = newProjectId;
                        m["title"] = newTitle;
                    }
                    break;
                default:
                    if (obj.ContainsKey("titulo")) obj["titulo"] = newTitle;
                    else obj["title"] = newTitle;
                    break;
            }
            return Encoding.UTF8.GetBytes(CanonicalJson.Serialize(obj));
        }
        catch
        {
            return stateBytes;
        }
    }

    private void UpdateLocalProjectTitleAndRevision(string projectId, string revisionId, string newTitle, JsonObject newManifest)
    {
        using var conn = OpenDb();
        using var tx = conn.BeginTransaction();
        using (var rCmd = conn.CreateCommand())
        {
            rCmd.Transaction = tx;
            rCmd.CommandText = "UPDATE revisions SET manifest_json = $m WHERE revision_id = $r;";
            rCmd.Parameters.AddWithValue("$m", CanonicalJson.Serialize(newManifest));
            rCmd.Parameters.AddWithValue("$r", revisionId);
            rCmd.ExecuteNonQuery();
        }
        using (var pCmd = conn.CreateCommand())
        {
            pCmd.Transaction = tx;
            pCmd.CommandText = "UPDATE projects SET title = $t WHERE account_scope = $sc AND project_id = $id;";
            pCmd.Parameters.AddWithValue("$t", newTitle);
            pCmd.Parameters.AddWithValue("$sc", AccountScope);
            pCmd.Parameters.AddWithValue("$id", projectId);
            pCmd.ExecuteNonQuery();
        }
        tx.Commit();
    }

    private async Task EnsureJsonBlobUploadedAsync(string sha, byte[] bytes, string ns, int gen, CancellationToken ct)
    {
        if (session is null) return;
        var resBody = new JsonObject
        {
            ["opId"] = Guid.NewGuid().ToString(),
            ["generation"] = gen,
            ["blobs"] = new JsonArray { new JsonObject { ["sha256"] = sha, ["bytes"] = bytes.Length } },
        }.ToJsonString();
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/blobs/reserve");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
        req.Content = new StringContent(resBody, Encoding.UTF8, "application/json");
        using var resp = await http.SendAsync(req, ct).ConfigureAwait(false);
        resp.EnsureSuccessStatusCode();
        var doc = JsonNode.Parse(await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false))!.AsObject();
        var r = doc["reservations"]?[0]?.AsObject();
        if (r is null) return;
        if (r["alreadyUploaded"]?.GetValue<bool>() == true)
        {
            if (r["driveFileId"]?.GetValue<string>() is string existingFid && !string.IsNullOrEmpty(existingFid))
                SaveBlobDriveFileId(sha, bytes.Length, existingFid);
            return;
        }
        var driveFileId = r["driveFileId"]?.GetValue<string>() ?? "";
        var driveName = r["driveName"]!.GetValue<string>();
        var appProps = new Dictionary<string, string>
        {
            ["sltNamespace"] = ns,
            ["kind"] = "blob",
            ["schema"] = "1",
            ["opaqueId"] = sha,
            ["gen"] = gen.ToString(),
            ["hash"] = sha,
        };
        var uploadedId = await UploadDriveObjectAsync(
            string.IsNullOrEmpty(driveFileId) ? null : driveFileId,
            driveName,
            "application/json",
            bytes,
            appProps,
            ct).ConfigureAwait(false);
        using var confReq = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/blobs/confirm");
        confReq.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
        confReq.Content = new StringContent(new JsonObject { ["sha256"] = sha, ["driveFileId"] = uploadedId }.ToJsonString(), Encoding.UTF8, "application/json");
        using var confResp = await http.SendAsync(confReq, ct).ConfigureAwait(false);
        confResp.EnsureSuccessStatusCode();
        SaveBlobDriveFileId(sha, bytes.Length, uploadedId);
    }

    private async Task ClearRemoteConflictAsync(string projectId, string conflictHead, CancellationToken ct)
    {
        if (session is null) return;
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}/api/cloud-sync/v1/conflicts/clear");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.SessionToken);
        req.Content = new StringContent(
            new JsonObject { ["projectId"] = projectId, ["conflictHead"] = conflictHead }.ToJsonString(),
            Encoding.UTF8,
            "application/json");
        using var res = await http.SendAsync(req, ct).ConfigureAwait(false);
        _ = res.IsSuccessStatusCode;
    }

    private async Task<(int Status, JsonObject? Body)> PostJsonAsync(string path, JsonObject body, string? idempotencyKey, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, $"{apiBase}{path}");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session!.SessionToken);
        if (idempotencyKey is not null) req.Headers.Add("Idempotency-Key", idempotencyKey);
        req.Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json");
        using var res = await http.SendAsync(req, ct).ConfigureAwait(false);
        var text = await res.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        JsonObject? doc = null;
        try { doc = string.IsNullOrWhiteSpace(text) ? null : JsonNode.Parse(text) as JsonObject; } catch { /* corpo não JSON */ }
        return ((int)res.StatusCode, doc);
    }

    /// <summary>
    /// Envia à nuvem as ações da Lixeira feitas neste PC (mover, restaurar, excluir de vez). Antes desta versão
    /// a Lixeira do Windows ficava só no PC e o projeto voltava no Pull.
    /// </summary>
    private async Task<int> PushLifecycleOpsAsync(int gen, CancellationToken ct)
    {
        var ops = new List<(string Pid, string Mod, string Title, string Lifecycle, string SyncState, string? Head, long Bytes)>();
        using (var conn = OpenDb())
        using (var cmd = conn.CreateCommand())
        {
            cmd.CommandText = """
                SELECT project_id, module_id, title, lifecycle, sync_state, head_revision_id, estimated_bytes FROM projects
                WHERE account_scope = $sc AND ((lifecycle = 'TRASHED' AND sync_state = 'queued') OR sync_state IN ('restorePending', 'purgePending'))
                """;
            cmd.Parameters.AddWithValue("$sc", AccountScope);
            using var rd = cmd.ExecuteReader();
            while (rd.Read())
            {
                ops.Add((rd.GetString(0), rd.GetString(1), rd.GetString(2), rd.GetString(3), rd.GetString(4),
                    rd.IsDBNull(5) ? null : rd.GetString(5), rd.GetInt64(6)));
            }
        }
        var done = 0;
        foreach (var op in ops)
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                if (op.Lifecycle == "TRASHED" && op.SyncState == "queued")
                {
                    var opId = Guid.NewGuid().ToString();
                    var (code, res) = await PostJsonAsync("/api/cloud-sync/v1/commits",
                        new JsonObject { ["kind"] = "trash", ["opId"] = opId, ["generation"] = gen, ["projectId"] = op.Pid }, opId, ct).ConfigureAwait(false);
                    if (code is >= 200 and < 300 or 404 or 409)
                    {
                        SetProjectState(op.Pid, "TRASHED", "trashed");
                        if (code is >= 200 and < 300 && res is not null)
                        {
                            UpsertTrashRow(op.Pid, op.Mod, op.Title, op.Head ?? "",
                                res["deletedAtMs"]?.GetValue<long>() ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                                res["purgeAfterMs"]?.GetValue<long>() ?? 0, op.Bytes);
                            done++;
                        }
                    }
                }
                else if (op.SyncState == "restorePending")
                {
                    var (code, res) = await PostJsonAsync("/api/cloud-sync/v1/trash/restore",
                        new JsonObject { ["opId"] = Guid.NewGuid().ToString(), ["generation"] = gen, ["projectIds"] = new JsonArray(op.Pid) }, null, ct).ConfigureAwait(false);
                    if (code is >= 200 and < 300)
                    {
                        var restored = (res?["restored"] as JsonArray)?.Any(n => n?.GetValue<string>() == op.Pid) == true;
                        // Não existe na nuvem (projeto só local): reenvia como projeto normal.
                        SetProjectState(op.Pid, "ACTIVE", restored ? "synced" : "queued");
                        done++;
                    }
                }
                else if (op.Lifecycle == "PURGED" && op.SyncState == "purgePending")
                {
                    var (code, _) = await PostJsonAsync("/api/cloud-sync/v1/trash/purge",
                        new JsonObject { ["opId"] = Guid.NewGuid().ToString(), ["generation"] = gen, ["projectIds"] = new JsonArray(op.Pid) }, null, ct).ConfigureAwait(false);
                    if (code is >= 200 and < 300 or 404)
                    {
                        SetProjectState(op.Pid, "PURGED", "purged");
                        done++;
                    }
                }
            }
            catch (OperationCanceledException) { throw; }
            catch { /* nova tentativa na próxima sincronização */ }
        }
        return done;
    }

    /// <summary>
    /// Grava <paramref name="stateBytes"/> + <paramref name="assetsArr"/> (mídias já confirmadas no Drive) como a nova
    /// versão de <paramref name="targetId"/>, pela regra "a última alteração vale". Usado para juntar as cópias antigas
    /// por plataforma e resolver conflitos antigos: o projeto continua UM só. Devolve o novo head ou <c>null</c> se a
    /// nuvem já tinha uma versão mais nova.
    /// </summary>
    private async Task<string?> CommitContentAsHeadAsync(
        string moduleId,
        string targetId,
        string title,
        byte[] stateBytes,
        JsonArray assetsArr,
        string? parentHead,
        long editedAtMs,
        string ns,
        int gen,
        CancellationToken ct)
    {
        var updatedStateBytes = ApplyTitleToStateJson(moduleId, stateBytes, targetId, title);
        var stateSha = CanonicalJson.Sha256Hex(updatedStateBytes);
        PutBlobAtomic(updatedStateBytes, null);
        await EnsureJsonBlobUploadedAsync(stateSha, updatedStateBytes, ns, gen, ct).ConfigureAwait(false);
        var stateObjRef = new JsonObject { ["sha256"] = stateSha, ["bytes"] = updatedStateBytes.Length };

        var revId = Guid.NewGuid().ToString();
        var parents = new JsonArray();
        if (!string.IsNullOrEmpty(parentHead)) parents.Add(parentHead);
        var manifest = new JsonObject
        {
            ["format"] = "slt.project",
            ["schemaVersion"] = 1,
            ["projectId"] = targetId,
            ["moduleId"] = moduleId,
            ["moduleSchemaVersion"] = 1,
            ["title"] = title,
            ["createdAt"] = DateTimeOffset.UtcNow.ToString("O"),
            ["revisionId"] = revId,
            ["parents"] = parents.DeepClone(),
            ["authorDeviceId"] = session?.DeviceId ?? "windows-desktop",
            ["stateObject"] = stateObjRef.DeepClone(),
            ["assets"] = assetsArr.DeepClone(),
            ["requiredCapabilities"] = new JsonArray(),
            ["optionalCapabilities"] = new JsonArray(),
            ["extensions"] = new JsonObject { ["editedAtMs"] = editedAtMs },
        };
        var manifestDriveFileId = await UploadDriveObjectAsync(
            null,
            $"SLTC1.rev.{revId}",
            "application/json",
            Encoding.UTF8.GetBytes(CanonicalJson.Serialize(manifest)),
            new Dictionary<string, string>
            {
                ["sltNamespace"] = ns,
                ["kind"] = "rev",
                ["schema"] = "1",
                ["opaqueId"] = revId,
                ["gen"] = gen.ToString(),
            },
            ct).ConfigureAwait(false);
        var opId = Guid.NewGuid().ToString();
        var (code, res) = await PostJsonAsync("/api/cloud-sync/v1/commits", new JsonObject
        {
            ["kind"] = "project",
            ["opId"] = opId,
            ["generation"] = gen,
            ["projectId"] = targetId,
            ["moduleId"] = moduleId,
            ["revisionId"] = revId,
            ["parents"] = parents.DeepClone(),
            ["baseRevisionId"] = string.IsNullOrEmpty(parentHead) ? null : JsonValue.Create(parentHead),
            ["stateObject"] = stateObjRef.DeepClone(),
            ["assets"] = assetsArr.DeepClone(),
            ["manifestDriveFileId"] = manifestDriveFileId,
            ["lastWriterWins"] = true,
            ["editedAtMs"] = editedAtMs,
        }, opId, ct).ConfigureAwait(false);
        if (code is < 200 or >= 300 || res is null) throw new InvalidOperationException($"Falha ao gravar a versão de {title} (HTTP {code}).");
        if (res["superseded"]?.GetValue<bool>() == true) return null;
        var finalHead = res["head"]?.GetValue<string>();
        if (string.IsNullOrEmpty(finalHead)) finalHead = revId;
        var committedAt = res["committedAt"]?.GetValue<string>() ?? DateTimeOffset.UtcNow.ToString("O");

        long totalBytes = updatedStateBytes.Length;
        var materializedAssets = new List<(string OriginalName, string BlobPath)>();
        var blobPathsBySha = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var aNode in assetsArr)
        {
            if (aNode is not JsonObject ao) continue;
            var aSha = ao["sha256"]?.GetValue<string>();
            if (string.IsNullOrEmpty(aSha)) continue;
            totalBytes += ao["bytes"]?.GetValue<long>() ?? 0L;
            var bPath = GetBlobFilePath(aSha);
            if (bPath is null) continue;
            materializedAssets.Add((ao["originalName"]?.GetValue<string>() ?? $"{aSha[..12]}.bin", bPath));
            blobPathsBySha[aSha] = bPath;
        }

        var existing = GetProject(targetId);
        var revIds = existing is null ? new List<string>() : JsonSerializer.Deserialize<List<string>>(existing.RevisionIdsJson) ?? [];
        if (!revIds.Contains(finalHead)) revIds.Add(finalHead);
        var onDevice = existing?.LocalAvailable ?? true;
        using (var conn = OpenDb())
        using (var tx = conn.BeginTransaction())
        {
            using (var rCmd = conn.CreateCommand())
            {
                rCmd.Transaction = tx;
                rCmd.CommandText = "INSERT OR REPLACE INTO revisions (revision_id, project_id, manifest_json, drive_file_id, pinned) VALUES ($r, $p, $m, $d, 0);";
                rCmd.Parameters.AddWithValue("$r", revId);
                rCmd.Parameters.AddWithValue("$p", targetId);
                rCmd.Parameters.AddWithValue("$m", CanonicalJson.Serialize(manifest));
                rCmd.Parameters.AddWithValue("$d", manifestDriveFileId);
                rCmd.ExecuteNonQuery();
            }
            using (var pCmd = conn.CreateCommand())
            {
                pCmd.Transaction = tx;
                pCmd.CommandText = """
                    INSERT OR REPLACE INTO projects
                    (account_scope, project_id, module_id, title, lifecycle, sync_state, head_revision_id, conflict_heads_json, revision_ids_json, local_available, keep_offline, updated_at, last_synced_at, last_error, estimated_bytes, migration_id)
                    VALUES ($sc, $id, $mod, $tit, 'ACTIVE', 'synced', $head, '[]', $revs, $local, 1, $upd, $ls, NULL, $bytes, $mig);
                    """;
                pCmd.Parameters.AddWithValue("$sc", AccountScope);
                pCmd.Parameters.AddWithValue("$id", targetId);
                pCmd.Parameters.AddWithValue("$mod", moduleId);
                pCmd.Parameters.AddWithValue("$tit", title);
                pCmd.Parameters.AddWithValue("$head", finalHead);
                pCmd.Parameters.AddWithValue("$revs", JsonSerializer.Serialize(revIds));
                pCmd.Parameters.AddWithValue("$local", onDevice ? 1 : 0);
                pCmd.Parameters.AddWithValue("$upd", committedAt);
                pCmd.Parameters.AddWithValue("$ls", committedAt);
                pCmd.Parameters.AddWithValue("$bytes", totalBytes);
                pCmd.Parameters.AddWithValue("$mig", (object?)existing?.MigrationId ?? DBNull.Value);
                pCmd.ExecuteNonQuery();
            }
            tx.Commit();
        }

        if (onDevice && materializedAssets.Count == assetsArr.Count)
        {
            MaterializeProjectLocal(targetId, moduleId, updatedStateBytes, materializedAssets, blobPathsBySha);
            RecordMaterialized(targetId, moduleId, finalHead);
        }
        return finalHead;
    }

    /// <summary>Chave do conteúdo sem id/título: estado normalizado + mídias. Igual para cópias idênticas.</summary>
    private string? ContentKeyOf(string moduleId, JsonObject manifest)
    {
        var stateSha = manifest["stateObject"]?["sha256"]?.GetValue<string>();
        if (string.IsNullOrEmpty(stateSha)) return null;
        var stateBytes = GetBlob(stateSha);
        if (stateBytes is null) return null;
        var normalized = ApplyTitleToStateJson(moduleId, stateBytes, "__slt_norm__", "__slt_norm__");
        var assets = (manifest["assets"] as JsonArray ?? new JsonArray())
            .Select(a => a?["sha256"]?.GetValue<string>() ?? "")
            .Where(x => x.Length > 0)
            .Distinct(StringComparer.Ordinal)
            .OrderBy(x => x, StringComparer.Ordinal);
        return CanonicalJson.Sha256Hex($"{CanonicalJson.Sha256Hex(normalized)}|{string.Join(",", assets)}");
    }

    /// <summary>
    /// Junta ao projeto original as cópias <c>-android</c>, <c>-desktop</c>, <c>-web</c> criadas pelas versões anteriores
    /// (<see cref="CloudSyncDuplicates.PlanForkMerge"/>): a alteração mais recente do grupo vira a versão do original e as
    /// cópias vão para a Lixeira (90 dias, recuperável), liberando a pasta local delas.
    /// </summary>
    private async Task<int> ConsolidateDuplicateCopiesAsync(string ns, int gen, CancellationToken ct)
    {
        var items = new List<CloudSyncDuplicates.ForkMergeItem>();
        var byId = new Dictionary<string, (WindowsCloudProject Project, JsonObject Manifest)>(StringComparer.Ordinal);
        foreach (var p in ListProjects())
        {
            if (p.Lifecycle != "ACTIVE" || p.SyncState != "synced" || p.ModuleId == "stickers" || string.IsNullOrEmpty(p.HeadRevisionId)) continue;
            var json = GetRevisionManifestJson(p.HeadRevisionId);
            if (json is null || JsonNode.Parse(json) is not JsonObject manifest) continue;
            items.Add(new CloudSyncDuplicates.ForkMergeItem(p.ProjectId, p.ModuleId, p.Title, EditedAtOf(manifest), ContentKeyOf(p.ModuleId, manifest)));
            byId[p.ProjectId] = (p, manifest);
        }
        var plan = CloudSyncDuplicates.PlanForkMerge(items);
        var keepFromTrash = new HashSet<string>(StringComparer.Ordinal);
        foreach (var pr in plan.Promote)
        {
            ct.ThrowIfCancellationRequested();
            if (!byId.TryGetValue(pr.FromProjectId, out var from) || !byId.TryGetValue(pr.IntoProjectId, out var into)) continue;
            var ok = false;
            try
            {
                var stateSha = from.Manifest["stateObject"]?["sha256"]?.GetValue<string>();
                var stateBytes = string.IsNullOrEmpty(stateSha) ? null : GetBlob(stateSha);
                if (stateBytes is not null)
                {
                    await CommitContentAsHeadAsync(into.Project.ModuleId, pr.IntoProjectId, pr.Title, stateBytes,
                        from.Manifest["assets"] as JsonArray ?? new JsonArray(), into.Project.HeadRevisionId,
                        EditedAtOf(from.Manifest), ns, gen, ct).ConfigureAwait(false);
                    ok = true;
                }
            }
            catch (OperationCanceledException) { throw; }
            catch { ok = false; }
            // Sem conseguir levar a alteração mais nova para o original, a cópia fica (nada se perde).
            if (!ok) keepFromTrash.Add(pr.FromProjectId);
        }
        var cleaned = 0;
        foreach (var pid in plan.Trash)
        {
            if (keepFromTrash.Contains(pid)) continue;
            ct.ThrowIfCancellationRequested();
            var opId = Guid.NewGuid().ToString();
            var (code, res) = await PostJsonAsync("/api/cloud-sync/v1/commits",
                new JsonObject { ["kind"] = "trash", ["opId"] = opId, ["generation"] = gen, ["projectId"] = pid }, opId, ct).ConfigureAwait(false);
            if (code is < 200 or >= 300) continue;
            var p = byId[pid].Project;
            SetProjectState(pid, "TRASHED", "trashed");
            UpsertTrashRow(pid, p.ModuleId, p.Title, p.HeadRevisionId ?? "",
                res?["deletedAtMs"]?.GetValue<long>() ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                res?["purgeAfterMs"]?.GetValue<long>() ?? 0, p.EstimatedBytes);
            // O conteúdo continua no Drive (e na Lixeira); só a cópia materializada sai deste PC.
            var dir = MaterializedDirFor(pid, p.ModuleId);
            if (dir is not null && Directory.Exists(dir))
            {
                try { Directory.Delete(dir, recursive: true); } catch { /* arquivo em uso: fica para depois */ }
            }
            ForgetDisk(pid);
            cleaned++;
        }
        return cleaned;
    }

    private static string Base64Url(byte[] bytes) =>
        Convert.ToBase64String(bytes).Replace('+', '-').Replace('/', '_').TrimEnd('=');
}
