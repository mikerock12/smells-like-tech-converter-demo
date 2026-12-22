using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Remote;

namespace SmellsLikeTech.Converter.Infrastructure.Remote;

/// <summary>A máquina do Colab ligada pelo Converter. Gravada antes de pedir a VM, para nunca perder uma ligada.</summary>
public sealed record ColabLease
{
    /// <summary>ligando, ativa, parando, desconhecida ou desligada.</summary>
    public string State { get; init; } = "desligada";
    public string Name { get; init; } = "";
    public string Gpu { get; init; } = "";
    public string Endpoint { get; init; } = "";
    public DateTimeOffset StartedAt { get; init; }
    public double Spent { get; init; }
    public bool Open => State is "ligando" or "ativa" or "parando" or "desconhecida";
}

public enum ColabAccountState { Unknown, SignedOut, SignedIn }

/// <summary>
/// O CLI oficial do Google para o Colab (google-colab-cli, Apache-2.0), usado como no SLT Studio:
/// login OAuth no navegador, saldo, sessões e SSH. O acesso fica no Gerenciador de Credenciais do
/// Windows, guardado pelo próprio CLI; o Converter nunca lê nem grava o token.
/// </summary>
internal sealed partial class ColabCli(string folder, Func<HttpClient> http)
{
    public const string Package = "google-colab-cli==0.8.1";
    private const string LoginPrefix = "https://accounts.google.com/o/oauth2/";
    private static readonly string[] SignedOut = ["To authorize colab-cli", "Enter the authorization code", "EOFError", "invalid_grant", "Token has been expired or revoked"];
    private Process? login;

    [GeneratedRegex(@"https://accounts\.google\.com/o/oauth2/\S+")] private static partial Regex LoginUrl();
    [GeneratedRegex(@"^[A-Za-z0-9/_.\-]{10,512}$")] private static partial Regex LoginCode();

    private string Home => Path.Combine(folder, "cli-home");
    private string Sessions => Path.Combine(folder, "sessions.json");
    private string LeaseFile => Path.Combine(folder, "maquina.json");
    public string Program => Path.Combine(folder, "bin", "colab.exe");
    public bool Installed => File.Exists(Program);

    private Dictionary<string, string> Tools => new()
    {
        ["UV_TOOL_DIR"] = Path.Combine(folder, "ferramentas"), ["UV_TOOL_BIN_DIR"] = Path.Combine(folder, "bin"),
        ["UV_PYTHON_INSTALL_DIR"] = Path.Combine(folder, "python"), ["UV_PYTHON_BIN_DIR"] = Path.Combine(folder, "python-bin"),
        ["UV_CACHE_DIR"] = Path.Combine(folder, "cache"), ["UV_PYTHON_PREFERENCE"] = "only-managed", ["UV_NO_CONFIG"] = "1", ["UV_NO_PROGRESS"] = "1",
        ["UV_EXCLUDE_NEWER"] = "2026-12-15T00:00:00Z", ["UV_NO_MODIFY_PATH"] = "1",
    };

    /// <summary>As travas e o histórico do CLI ficam na pasta do Converter, separados de outros usos dele.</summary>
    public IReadOnlyDictionary<string, string> Environment => new Dictionary<string, string>
    {
        ["USERPROFILE"] = Home, ["PYTHONUTF8"] = "1", ["PYTHONUNBUFFERED"] = "1",
        ["COLAB_CLI_ASSIGN_RETRIES"] = "1", ["COLAB_CLI_RETRY_BACKOFF"] = "3", ["COLAB_CLI_REQUEST_TIMEOUT"] = "38",
    };

    public async Task InstallAsync(CancellationToken token)
    {
        PrepareHome();
        var uv = await PinnedUv.WindowsAsync(http(), Path.Combine(folder, "uv"), token);
        var result = await RemoteTools.RunAsync(RemoteTools.Start(uv, ["tool", "install", "--quiet", "--force", "--python", "3.12", Package], Tools), TimeSpan.FromMinutes(15), token);
        if (result.ExitCode != 0 || !Installed)
            throw new ConversionException("colab_install", $"Não foi possível instalar o Colab CLI do Google. {Tail(result.Error)}");
        try { Directory.Delete(Path.Combine(folder, "cache"), true); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }

    private void PrepareHome()
    {
        var settings = Path.Combine(Home, ".config", "colab-cli");
        Directory.CreateDirectory(settings);
        // A versão é fixa e conferida com o aplicativo: o CLI não se atualiza sozinho.
        var file = Path.Combine(settings, "settings.json");
        if (!File.Exists(file)) File.WriteAllText(file, "{\"enable_update_check\": false}");
    }

    private ProcessStartInfo Command(params string[] arguments)
    {
        // "ssh" sem --proxy-mode e "stop --all" criam ou encerram máquinas que não são nossas.
        if (arguments.Contains("--all") || arguments[0] == "ssh") throw new InvalidOperationException("Comando do Colab CLI não permitido.");
        PrepareHome();
        return RemoteTools.Start(Program, ["--config", Sessions, "--auth", "oauth2", .. arguments], Environment);
    }

    private Task<ToolResult> RunAsync(int seconds, CancellationToken token, params string[] arguments) =>
        Installed ? RemoteTools.RunAsync(Command(arguments), TimeSpan.FromSeconds(seconds), token)
            : throw new ConversionException("colab_install", "Instale primeiro o Colab CLI do Google.");

    private static string Tail(string text)
    {
        // Sem endereços: o do login não pode ir para a tela nem para o log.
        var line = Regex.Replace(text.Trim().Split('\n')[^1].Trim(), @"https?://\S+", "");
        return line.Length > 240 ? line[..240] : line;
    }

    // ------------------------------------------------------------ conta

    public async Task<(ColabAccountState State, string? Email)> AccountAsync(CancellationToken token)
    {
        var result = await RunAsync(45, token, "whoami");
        if (result.ExitCode == 0) return (ColabAccountState.SignedIn, ColabBudget.ReadMaskedEmail(result.Output));
        return (SignedOut.Any(m => result.All.Contains(m, StringComparison.Ordinal)) ? ColabAccountState.SignedOut : ColabAccountState.Unknown, null);
    }

    /// <summary>Começa o login e devolve o endereço do Google para abrir no navegador; null = já estava conectada.</summary>
    public async Task<string?> StartLoginAsync(CancellationToken token)
    {
        CancelLogin();
        if (!Installed) throw new ConversionException("colab_install", "Instale primeiro o Colab CLI do Google.");
        var process = login = Process.Start(Command("whoami")) ?? throw new ConversionException("colab_login", "Não foi possível abrir o Colab CLI.");
        var found = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
        async Task Follow(StreamReader reader)
        {
            // O endereço chega sem quebra de linha garantida: procura no texto acumulado, que não vai para log nenhum.
            var text = new StringBuilder();
            var buffer = new char[2048];
            int read;
            while ((read = await reader.ReadAsync(buffer)) > 0)
            {
                if (found.Task.IsCompleted) continue;
                text.Append(buffer, 0, read);
                var match = LoginUrl().Match(text.ToString());
                if (match.Success && match.Index + match.Length < text.Length) found.TrySetResult(match.Value);
            }
        }
        var readers = Task.WhenAll(Follow(process.StandardOutput), Follow(process.StandardError));
        _ = readers.ContinueWith(_ => found.TrySetResult(null), TaskScheduler.Default);
        string? url;
        try { url = await found.Task.WaitAsync(TimeSpan.FromSeconds(45), token); }
        catch (TimeoutException) { CancelLogin(); throw new ConversionException("colab_login", "O Google não respondeu ao pedido de login. Tente de novo."); }
        catch (OperationCanceledException) { CancelLogin(); throw; }
        if (url is null) { CancelLogin(); return null; }
        if (!url.StartsWith(LoginPrefix, StringComparison.Ordinal)) { CancelLogin(); throw new ConversionException("colab_login", "O endereço de login não é do Google."); }
        _ = Task.Delay(TimeSpan.FromMinutes(10), CancellationToken.None).ContinueWith(_ => { if (ReferenceEquals(login, process)) CancelLogin(); }, TaskScheduler.Default);
        return url;
    }

    /// <summary>Entrega ao CLI o código que o Google mostrou ao cliente. O código não é guardado.</summary>
    public async Task FinishLoginAsync(string code, CancellationToken token)
    {
        if (login is not { } process || process.HasExited) throw new ConversionException("colab_login", "O login expirou. Clique em Entrar com o Google de novo.");
        code = code.Trim();
        if (!LoginCode().IsMatch(code)) throw new ConversionException("colab_login", "Código inválido. Copie o código inteiro mostrado pelo Google.");
        try
        {
            await process.StandardInput.WriteLineAsync(code.AsMemory(), token);
            process.StandardInput.Close();
            await process.WaitForExitAsync(token).WaitAsync(TimeSpan.FromSeconds(60), token);
            if (process.ExitCode != 0) throw new ConversionException("colab_login", "O Google recusou o código. Clique em Entrar com o Google e tente de novo.");
        }
        catch (Exception e) when (e is TimeoutException or IOException) { throw new ConversionException("colab_login", "O Google não confirmou o código a tempo. Tente de novo.", e); }
        finally { CancelLogin(); }
    }

    public void CancelLogin()
    {
        if (Interlocked.Exchange(ref login, null) is not { } process) return;
        RemoteTools.Kill(process);
    }

    public async Task LogoutAsync(CancellationToken token)
    {
        CancelLogin();
        var result = await RunAsync(30, token, "logout");
        if (result.ExitCode != 0) throw new ConversionException("colab_login", "O Colab CLI não conseguiu apagar o acesso salvo.");
    }

    // ------------------------------------------------------------ saldo e máquina

    public async Task<ColabUsage?> UsageAsync(CancellationToken token)
    {
        try
        {
            var result = await RunAsync(30, token, "usage");
            return result.ExitCode == 0 ? ColabBudget.ReadUsage(result.Output, DateTimeOffset.UtcNow) : null;
        }
        catch (TimeoutException) { return null; }
    }

    /// <summary>Null quando a lista não pôde ser lida (diferente de lista vazia).</summary>
    public async Task<IReadOnlyList<ColabSession>?> SessionsAsync(CancellationToken token)
    {
        try
        {
            var result = await RunAsync(30, token, "sessions");
            return result.ExitCode == 0 ? ColabBudget.ReadSessions(result.Output) : null;
        }
        catch (TimeoutException) { return null; }
    }

    public ColabLease Lease
    {
        get
        {
            try { return File.Exists(LeaseFile) ? JsonSerializer.Deserialize<ColabLease>(File.ReadAllText(LeaseFile)) ?? new() : new(); }
            // Registro ilegível: tratado como máquina em estado desconhecido, nunca como desligada.
            catch (JsonException) { return new ColabLease { State = "desconhecida" }; }
        }
        set
        {
            Directory.CreateDirectory(folder);
            File.WriteAllText(LeaseFile + ".tmp", JsonSerializer.Serialize(value));
            File.Move(LeaseFile + ".tmp", LeaseFile, overwrite: true);
        }
    }

    public async Task<ColabLease> StartAsync(string gpu, bool highMemory, CancellationToken token)
    {
        if (Lease.Open) throw new ConversionException("colab_active", "Já existe uma máquina do Colab ligada pelo Converter. Desligue antes de ligar outra.");
        if (ColabBudget.Gpus.All(g => g.Id != gpu)) throw new ConversionException("colab_start", "GPU do Colab inválida.");
        var lease = new ColabLease { State = "ligando", Name = $"slt-converter-{Guid.NewGuid().ToString("N")[..8]}", Gpu = gpu, StartedAt = DateTimeOffset.UtcNow };
        Lease = lease;
        string[] arguments = ["new", "-s", lease.Name, "--gpu", gpu, .. highMemory ? new[] { "--high-mem" } : []];
        var refusal = "";
        try
        {
            // Sem o token do cliente: cancelar no meio deixaria uma VM criada sem ninguém saber.
            var result = await RunAsync(95, CancellationToken.None, arguments);
            if (result.ExitCode != 0) refusal = Tail(result.All);
        }
        catch (TimeoutException) { refusal = "O Google não entregou a máquina a tempo."; }
        var sessions = await SessionsAsync(CancellationToken.None);
        var session = sessions?.FirstOrDefault(s => s.Name == lease.Name);
        if (session is not null) return Lease = lease with { State = "ativa", Endpoint = session.Endpoint, Gpu = session.Hardware };
        if (sessions is null)
        {
            Lease = lease with { State = "desconhecida" };
            throw new ConversionException("colab_unknown", Unknown);
        }
        Lease = lease with { State = "desligada" };
        throw new ConversionException("colab_start", $"O Colab não liberou a GPU {gpu} agora. Tente outra GPU ou mais tarde. {refusal}".Trim());
    }

    public const string Unknown = "Não foi possível confirmar o estado da máquina do Colab. Para não gastar CCUs, abra colab.research.google.com › Ambiente de execução › Gerenciar sessões e encerre a máquina.";

    /// <summary>Desliga só a máquina do Converter e confirma na lista do Google que ela saiu.</summary>
    public async Task StopAsync()
    {
        var lease = Lease;
        if (!lease.Open) return;
        Lease = lease with { State = "parando" };
        for (var attempt = 0; attempt < 3 && lease.Name.Length > 0; attempt++)
        {
            try
            {
                var target = attempt == 2 && lease.Endpoint.Length > 0 ? lease.Endpoint : lease.Name;
                var result = await RunAsync(45, CancellationToken.None, "stop", "-s", target);
                if (result.ExitCode == 0 || result.All.Contains("not found", StringComparison.OrdinalIgnoreCase)) break;
            }
            catch (TimeoutException) { }
            await Task.Delay(TimeSpan.FromSeconds(2 << attempt));
        }
        var sessions = await SessionsAsync(CancellationToken.None);
        if (sessions is null || lease.Name.Length == 0 || sessions.Any(s => s.Name == lease.Name || lease.Endpoint.Length > 0 && s.Endpoint == lease.Endpoint))
        {
            Lease = lease with { State = "desconhecida" };
            throw new ConversionException("colab_unknown", Unknown);
        }
        Lease = lease with { State = "desligada" };
    }

    /// <summary>
    /// O túnel do CLI para o ssh.exe. Com --proxy-mode, o CLI cria uma VM quando a sessão não
    /// existe: por isso o registro local e a lista do Google são conferidos aqui, logo antes.
    /// </summary>
    public async Task<string> ProxyAsync(string key, bool dropOld, CancellationToken token)
    {
        var lease = Lease;
        if (lease.State != "ativa") throw new ConversionException("colab_off", "A máquina do Colab está desligada. Ligue nas Configurações › Motor remoto.");
        var sessions = await SessionsAsync(token) ?? throw new ConversionException("colab_unknown", "O Google não confirmou a máquina do Colab agora. Tente de novo.");
        if (sessions.All(s => s.Name != lease.Name) || !File.Exists(Sessions) || !(await File.ReadAllTextAsync(Sessions, token)).Contains($"\"{lease.Name}\"", StringComparison.Ordinal))
        {
            Lease = lease with { State = "desligada" };
            throw new ConversionException("colab_off", "O Google encerrou a máquina do Colab. Ligue de novo nas Configurações › Motor remoto.");
        }
        static string Q(string path) => $"\"{path.Replace('\\', '/').Replace("%", "%%", StringComparison.Ordinal)}\"";
        return $"{Q(Program)} --config {Q(Sessions)} --auth oauth2 ssh --proxy-mode{(dropOld ? " --force" : "")} -s {lease.Name} -i {Q(key)}";
    }
}
