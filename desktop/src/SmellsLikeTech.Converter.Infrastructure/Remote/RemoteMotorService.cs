using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Remote;

namespace SmellsLikeTech.Converter.Infrastructure.Remote;

public enum RemoteKind { Vps, Colab }

public enum RemotePhase { Off, Connecting, Preparing, Ready, Working, Failed }

/// <summary>O que o cliente escolheu. Não guarda senha, token nem conteúdo de chave.</summary>
public sealed record RemoteSettings
{
    /// <summary>"Rodar na minha VPS/Colab": os modelos pesados vão para a máquina do cliente.</summary>
    public bool Enabled { get; init; }
    public RemoteKind Kind { get; init; }
    public string Host { get; init; } = "";
    public int Port { get; init; } = 22;
    public string User { get; init; } = "root";
    /// <summary>Vazio = a chave criada pelo Converter.</summary>
    public string KeyPath { get; init; } = "";
    public string Gpu { get; init; } = "T4";
    public bool HighMemory { get; init; }
    public ColabLimits Limits { get; init; } = new();
}

/// <summary>A máquina em uso agora, medida nela mesma.</summary>
public sealed record RemoteMachine
{
    public bool UsesGpu { get; init; }
    public string? Gpu { get; init; }
    public double? GpuUse { get; init; }
    public double? GpuMemory { get; init; }
    public double? GpuMemoryTotal { get; init; }
    public double? GpuTemperature { get; init; }
    public double? GpuPower { get; init; }
    public int Cpus { get; init; }
    public double? CpuUse { get; init; }
    public double Ram { get; init; }
    public double RamTotal { get; init; }
    public double Disk { get; init; }
    public double DiskTotal { get; init; }
    public string Label => Gpu is { Length: > 0 } g && UsesGpu ? g : $"CPU · {Cpus} núcleos";
}

public sealed record RemoteWork(string Stage, double Fraction, double? SecondsLeft, DateTimeOffset StartedAt);

/// <summary>O Colab da conta do cliente: saldo, taxa, gasto desta máquina e tempo que resta.</summary>
public sealed record ColabStatus
{
    public bool Installed { get; init; }
    public ColabAccountState Account { get; init; }
    public string? Email { get; init; }
    public ColabLease Lease { get; init; } = new();
    public ColabUsage? Usage { get; init; }
    public double Rate { get; init; }
    public double MinutesLeft { get; init; }
    public bool OtherMachines { get; init; }
}

public sealed record RemoteStatus
{
    public RemotePhase Phase { get; init; }
    public string Message { get; init; } = "";
    public double? Fraction { get; init; }
    public RemoteMachine? Machine { get; init; }
    public RemoteWork? Work { get; init; }
    public ColabStatus Colab { get; init; } = new();
}

/// <summary>
/// O motor remoto do cliente. Uma conexão SSH fica aberta com a VPS ou com o Colab dele; por ela
/// vão o áudio e o pedido, e voltam as faixas e as medidas da máquina. Nenhum servidor da
/// Smells Like Tech participa: o nosso site só fornece os modelos, como no uso local.
/// </summary>
public sealed class RemoteMotorService : IRemoteMotor, IAsyncDisposable
{
    private const int BlockSize = 1 << 18;
    private static readonly TimeSpan VpsIdle = TimeSpan.FromMinutes(15);
    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true };
    private readonly string folder;
    private readonly Func<HttpClient> http;
    private readonly Action<string> log;
    private readonly RemoteSsh ssh;
    private readonly ColabCli colab;
    private readonly SemaphoreSlim connecting = new(1, 1), working = new(1, 1), checking = new(1, 1);
    private readonly Timer timer;
    private readonly object gate = new();
    private readonly Queue<string> events = new();
    private RemoteChannel? channel;
    private CancellationTokenSource? channelEnd, jobStop;
    private Job? job;
    private string? stopReason;
    private DateTimeOffset lastUse = DateTimeOffset.UtcNow;
    private int failures;
    private bool disposed;

    public RemoteMotorService(string folder, Func<HttpClient> http, Action<string>? log = null)
    {
        this.folder = folder;
        this.http = http;
        this.log = log ?? (_ => { });
        ssh = new RemoteSsh(Path.Combine(folder, "ssh"));
        colab = new ColabCli(Path.Combine(folder, "colab"), http);
        Settings = Load();
        Status = new RemoteStatus { Colab = new ColabStatus { Installed = colab.Installed, Lease = colab.Lease } };
        timer = new Timer(_ => _ = CheckAsync(), null, TimeSpan.FromSeconds(5), TimeSpan.FromSeconds(60));
    }

    private string SettingsFile => Path.Combine(folder, "motor-remoto.json");

    public RemoteSettings Settings { get; private set; }
    public RemoteStatus Status { get; private set; }

    /// <summary>Chamado em qualquer thread quando algo muda.</summary>
    public event Action? Changed;

    /// <summary>Os últimos acontecimentos (conexão, preparo, trabalhos, gasto), sem nomes de arquivos.</summary>
    public IReadOnlyList<string> Events { get { lock (gate) return [.. events]; } }

    public string Name => Settings.Kind == RemoteKind.Vps ? "VPS" : "Colab";
    public bool Configured => Settings.Kind == RemoteKind.Vps ? Host is not null : Status.Colab.Account == ColabAccountState.SignedIn || Status.Colab.Lease.Open;
    public bool Enabled => Settings.Enabled && (Settings.Kind == RemoteKind.Colab || Host is not null);
    public bool Connected => Status.Phase is RemotePhase.Ready or RemotePhase.Working;
    public RemoteHost? Host => RemoteHost.Parse(Settings.Host, Settings.User, Settings.Port);
    private string Where => Settings.Kind == RemoteKind.Vps ? "VPS" : "máquina do Colab";

    // ------------------------------------------------------------ configuração

    private RemoteSettings Load()
    {
        try
        {
            var saved = File.Exists(SettingsFile) ? JsonSerializer.Deserialize<RemoteSettings>(File.ReadAllText(SettingsFile)) : null;
            return saved is null ? new() : saved with { Limits = saved.Limits.Clamp() };
        }
        catch (Exception e) when (e is JsonException or IOException) { return new(); }
    }

    public async Task SaveAsync(RemoteSettings settings)
    {
        settings = settings with { Limits = settings.Limits.Clamp() };
        var machine = settings.Kind != Settings.Kind || settings.Host != Settings.Host || settings.Port != Settings.Port || settings.User != Settings.User || settings.KeyPath != Settings.KeyPath;
        if (machine && job is not null) throw new ConversionException("remote_busy", "Espere o trabalho atual terminar para trocar de máquina.");
        Settings = settings;
        Directory.CreateDirectory(folder);
        await File.WriteAllTextAsync(SettingsFile + ".tmp", JsonSerializer.Serialize(settings, Json));
        File.Move(SettingsFile + ".tmp", SettingsFile, overwrite: true);
        if (machine) await DisconnectAsync();
        else Update(s => s);
    }

    private void Update(Func<RemoteStatus, RemoteStatus> change)
    {
        lock (gate) Status = change(Status);
        Changed?.Invoke();
    }

    private void Note(string text)
    {
        lock (gate)
        {
            events.Enqueue($"{DateTime.Now:HH:mm:ss}  {text}");
            while (events.Count > 60) events.Dequeue();
        }
        log($"Motor remoto: {text}");
        Changed?.Invoke();
    }

    // ------------------------------------------------------------ VPS

    /// <summary>A linha pronta para colar na VPS: autoriza só a chave do Converter, sem encaminhamentos.</summary>
    public async Task<string> AuthorizeCommandAsync(CancellationToken token)
    {
        var key = await ssh.PublicKeyAsync(token);
        return $"mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo 'no-port-forwarding,no-agent-forwarding,no-X11-forwarding,no-pty {key}' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys";
    }

    public Task<RemoteFingerprint> ScanAsync(CancellationToken token) =>
        RemoteSsh.ScanAsync(Host ?? throw BadHost(), token);

    public bool IsTrusted => Host is { } host && ssh.IsTrusted(host);

    public void Trust(RemoteFingerprint fingerprint) => ssh.Trust(Host ?? throw BadHost(), fingerprint);

    private static ConversionException BadHost() => new("remote_host", "Informe o endereço da VPS, por exemplo 203.0.113.10 ou usuario@servidor.");

    /// <summary>Apaga da VPS a pasta do motor (programa, modelos e restos). Não mexe em mais nada.</summary>
    public async Task UninstallAsync(CancellationToken token)
    {
        if (job is not null) throw new ConversionException("remote_busy", "Espere o trabalho atual terminar.");
        await DisconnectAsync();
        await using var link = RemoteChannel.Open(await CommandAsync("sh -c 'rm -rf -- \"$HOME/.slt-converter\" && echo SLT-REMOVIDO'", token));
        var ok = false;
        while (await link.ReadLineAsync(token) is { } line) ok |= line == "SLT-REMOVIDO";
        if (!ok) throw RemoteSsh.Explain(link.Errors, Where);
        Note($"motor removido da {Where}");
    }

    // ------------------------------------------------------------ conexão

    /// <summary>A máquina do Colab ainda segura um túnel que já fechou aqui: encerra o antigo antes de abrir outro.</summary>
    private bool dropOldTunnel;
    private CancellationTokenSource? connectStop;

    private async Task<ProcessStartInfo> CommandAsync(string command, CancellationToken token)
    {
        if (Settings.Kind == RemoteKind.Vps) return ssh.Vps(Host ?? throw BadHost(), Settings.KeyPath, command);
        await ssh.PublicKeyAsync(token);
        return ssh.Colab(await colab.ProxyAsync(ssh.DefaultKey, dropOldTunnel, token), colab.Environment, command);
    }

    /// <summary>Conecta, prepara a máquina na primeira vez e só fica "pronta" depois da prova do motor.</summary>
    public async Task ConnectAsync(CancellationToken asked)
    {
        await connecting.WaitAsync(asked);
        using var stop = CancellationTokenSource.CreateLinkedTokenSource(asked);
        var token = stop.Token;
        connectStop = stop;
        stopReason = null;
        try
        {
            if (channel is not null && Connected) return;
            await CloseAsync();
            if (Settings.Kind == RemoteKind.Vps && string.IsNullOrWhiteSpace(Settings.KeyPath)) await ssh.PublicKeyAsync(token);
            Update(s => s with { Phase = RemotePhase.Connecting, Message = $"Conectando à {Where}", Fraction = null, Machine = null });
            dropOldTunnel = false;
            var (prepared, busy) = (false, 0);
            while (true)
            {
                var start = $"sh -c 'cd .slt-converter 2>/dev/null && [ \"$(cat versao 2>/dev/null)\" = {MotorPackage.Version} ] && exec ./venv/bin/python slt_motor.py servir; echo SLT-PREPARAR $(uname -s) $(uname -m)'";
                var link = RemoteChannel.Open(await CommandAsync(start, token));
                try
                {
                    var answer = await GreetingAsync(link, token);
                    if (answer is null) { await StartReadingAsync(link, token); return; }
                    await link.DisposeAsync();
                    if (prepared) throw new ConversionException("remote_setup", $"O motor não abriu na {Where} depois do preparo.");
                    await PrepareAsync(answer, token);
                    prepared = true;
                }
                catch (ConversionException e) when (e.Code == "remote_busy" && busy < 5 || e.Code == "remote_ocupada" && busy < 2
                    || e.Code is "remote_unreachable" or "remote_lost" && Settings.Kind == RemoteKind.Colab && busy < 2)
                {
                    // Com o computador ocupado ou a internet instável, o túnel do Colab pode cair ou demorar logo na abertura.
                    // O Google leva alguns segundos para soltar o túnel anterior; o motor antigo, para notar que a conexão caiu.
                    await link.DisposeAsync();
                    await Task.Delay(TimeSpan.FromSeconds(3 + 3 * busy++), token);
                    dropOldTunnel = busy >= 2;
                }
                catch { await link.DisposeAsync(); throw; }
            }
        }
        catch (OperationCanceledException) when (!asked.IsCancellationRequested && token.IsCancellationRequested)
        {
            // Quem desligou a máquina cuida do estado da tela.
            await CloseAsync();
            if (stopReason is { } reason) throw new ConversionException("colab_off", reason);
            throw;
        }
        catch (Exception e)
        {
            await CloseAsync();
            var message = e is OperationCanceledException ? "" : e is ConversionException ? e.Message : $"Não foi possível conectar à {Where}. {e.Message}";
            Update(s => s with { Phase = e is OperationCanceledException ? RemotePhase.Off : RemotePhase.Failed, Message = message, Fraction = null, Machine = null });
            if (message.Length > 0) Note(message);
            if (e is IOException or System.ComponentModel.Win32Exception or HttpRequestException) throw new ConversionException("remote_connect", message, e);
            throw;
        }
        finally { connectStop = null; connecting.Release(); }
    }

    /// <summary>Interrompe uma conexão ou um preparo em andamento e espera ele soltar a máquina.</summary>
    private async Task StopConnectingAsync()
    {
        if (connectStop is not { } stop) return;
        try { await stop.CancelAsync(); } catch (ObjectDisposedException) { }
        if (await connecting.WaitAsync(TimeSpan.FromSeconds(10))) connecting.Release();
    }

    /// <summary>Null quando o motor respondeu; senão, a arquitetura da máquina que precisa de preparo.</summary>
    private async Task<string?> GreetingAsync(RemoteChannel link, CancellationToken token)
    {
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
        limit.CancelAfter(TimeSpan.FromSeconds(90));
        try
        {
            // Avisos do provedor ou do shell podem vir antes da resposta.
            for (var i = 0; i < 400 && await link.ReadLineAsync(limit.Token) is { } line; i++)
            {
                if (line == "SLT-MOTOR 1") return null;
                if (!line.StartsWith("SLT-PREPARAR ", StringComparison.Ordinal)) continue;
                var parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries);
                return parts is [_, "Linux", var architecture] ? architecture : throw new ConversionException("remote_machine", "O motor remoto precisa de uma máquina Linux.");
            }
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested) { throw new ConversionException("remote_unreachable", $"A {Where} demorou demais para responder."); }
        await link.ExitCodeAsync(TimeSpan.FromSeconds(5));
        throw RemoteSsh.Explain(link.Errors, Where);
    }

    private static readonly Dictionary<string, string> SetupSteps = new()
    {
        ["maquina"] = "Conferindo a máquina", ["python"] = "Instalando o Python", ["bibliotecas"] = "Instalando o motor de IA (pode levar alguns minutos)",
        ["prova"] = "Testando o motor", ["pronto"] = "Motor instalado",
    };

    private static readonly Dictionary<string, string> SetupErrors = new()
    {
        ["sistema"] = "O motor remoto precisa de uma máquina Linux.", ["glibc"] = "Esta distribuição Linux não é atendida (falta a glibc). Use Ubuntu, Debian, Fedora ou semelhante.",
        ["disco"] = "A máquina remota não tem espaço em disco: são necessários 9 GB livres com GPU NVIDIA ou 2,5 GB sem ela.",
        ["python"] = "A máquina remota não conseguiu baixar o Python. Confira se ela tem acesso à internet.",
        ["bibliotecas"] = "A máquina remota não conseguiu instalar o motor de IA. Confira o acesso à internet e o espaço em disco.",
    };

    /// <summary>A etapa mais longa, instalar o motor com CUDA, baixa alguns GB sem dar notícia.</summary>
    private static readonly TimeSpan SetupSilence = TimeSpan.FromMinutes(15);

    private async Task PrepareAsync(string architecture, CancellationToken token)
    {
        void Show(string text, double? fraction) => Update(s => s with { Phase = RemotePhase.Preparing, Message = text, Fraction = fraction });
        Show("Baixando o instalador do motor", null);
        Note($"preparando a {Where} ({architecture})");
        var uv = await PinnedUv.LinuxAsync(http(), Path.Combine(folder, "uv"), architecture, token);
        Show($"Enviando o motor para a {Where}", 0);
        await using var link = RemoteChannel.Open(await CommandAsync(
            $"sh -c 'umask 077; mkdir -p .slt-converter && cd .slt-converter && tar xzf - && exec sh instalar.sh {MotorPackage.Version}'", token));
        var sending = link.SendRawAsync(stream => MotorPackage.WriteAsync(stream, uv, token), token);
        var ready = false;
        using var silence = CancellationTokenSource.CreateLinkedTokenSource(token);
        silence.CancelAfter(SetupSilence);
        try
        {
            // Sem esperar o túnel fechar: no Colab ele pode ficar aberto depois do fim do preparo.
            while (!ready && await link.ReadLineAsync(silence.Token) is { } line)
            {
                silence.CancelAfter(SetupSilence);
                var parts = line.Split(' ');
                if (parts is ["SLT-ERRO", var code]) throw new ConversionException("remote_setup", SetupErrors.GetValueOrDefault(code, "O preparo da máquina remota falhou."));
                if (parts is not ["SLT", var value, var step]) continue;
                ready = step == "pronto";
                Note(SetupSteps.GetValueOrDefault(step, step));
                Show(SetupSteps.GetValueOrDefault(step, "Preparando"), double.TryParse(value, System.Globalization.CultureInfo.InvariantCulture, out var f) ? f : null);
            }
            await sending;
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested) { throw new ConversionException("remote_setup", "O preparo da máquina remota parou no meio. Tente de novo."); }
        catch (IOException) when (link.Errors.Length > 0) { throw RemoteSsh.Explain(link.Errors, Where); }
        if (!ready) throw link.Errors.Contains("tar:", StringComparison.Ordinal) ? new ConversionException("remote_setup", "O preparo da máquina remota parou no meio. Tente de novo.") : RemoteSsh.Explain(link.Errors, Where);
    }

    private async Task StartReadingAsync(RemoteChannel link, CancellationToken token)
    {
        Update(s => s with { Message = "Testando o motor da máquina", Fraction = null });
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
        limit.CancelAfter(TimeSpan.FromMinutes(2));
        RemoteMessage hello;
        try { hello = await link.ReadAsync(limit.Token) ?? throw RemoteSsh.Explain(link.Errors, Where); }
        catch (OperationCanceledException) when (!token.IsCancellationRequested) { throw new ConversionException("remote_unreachable", $"O motor da {Where} demorou demais para responder."); }
        if (hello.Type == "erro") throw new ConversionException("remote_" + hello.Text("codigo"), hello.Text("mensagem"));
        if (hello.Type != "ola" || hello.Number("protocolo") != 1) throw new ConversionException("remote_protocol", "A máquina remota respondeu algo inesperado.");
        var machine = new RemoteMachine { UsesGpu = hello.Text("dispositivo") == "GPU", Gpu = hello.Text("gpu"), Cpus = (int)(hello.Number("cpus") ?? 1) };
        channel = link;
        channelEnd = new CancellationTokenSource();
        var end = channelEnd.Token;
        lastUse = DateTimeOffset.UtcNow;
        Update(s => s with { Phase = RemotePhase.Ready, Message = "", Fraction = null, Machine = machine });
        Note($"{Where} conectada e pronta: {machine.Label}{(machine is { UsesGpu: false, Gpu.Length: > 0 } ? $" (a {machine.Gpu} não pôde ser usada: driver NVIDIA antigo ou incompatível)" : "")}");
        _ = Task.Run(() => ReadLoopAsync(link, end), CancellationToken.None);
    }

    private async Task ReadLoopAsync(RemoteChannel link, CancellationToken token)
    {
        Exception? failure = null;
        try
        {
            while (await link.ReadAsync(token) is { } message)
            {
                if (message.Type == "maquina") Measure(message);
                else if (job is { } current) await current.HandleAsync(message);
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception e) when (e is IOException or ConversionException or InvalidOperationException or ObjectDisposedException) { failure = e; }
        if (!ReferenceEquals(channel, link)) return;
        var asked = token.IsCancellationRequested;
        channel = null;
        await link.DisposeAsync();
        var error = failure as ConversionException ?? RemoteSsh.Explain(link.Errors, Where);
        job?.Fail(new ConversionException(error.Code, $"{error.Message} O áudio original não mudou; tente de novo.", failure));
        if (asked) return;
        Update(s => s with { Phase = RemotePhase.Failed, Message = error.Message, Machine = null, Work = null });
        Note(error.Message);
    }

    private void Measure(RemoteMessage m)
    {
        var gpu = m.Json.TryGetProperty("gpu", out var g) && g.ValueKind == JsonValueKind.Object ? new RemoteMessage("", g, []) : null;
        Update(s => s.Machine is null ? s : s with
        {
            Machine = s.Machine with
            {
                CpuUse = m.Number("cpu"), Ram = m.Number("ram") ?? 0, RamTotal = m.Number("ramTotal") ?? 0, Disk = m.Number("disco") ?? 0, DiskTotal = m.Number("discoTotal") ?? 0,
                GpuUse = gpu?.Number("uso"), GpuMemory = gpu?.Number("memoria"), GpuMemoryTotal = gpu?.Number("memoriaTotal"), GpuTemperature = gpu?.Number("temperatura"), GpuPower = gpu?.Number("potencia"),
            },
        });
    }

    private async Task CloseAsync()
    {
        var (link, end) = (channel, channelEnd);
        (channel, channelEnd) = (null, null);
        if (end is not null) await end.CancelAsync();
        if (link is not null) await link.DisposeAsync();
        job?.Fail(new ConversionException("remote_lost", $"A conexão com a {Where} foi encerrada."));
    }

    /// <summary>Fecha a conexão. No Colab, a máquina continua ligada: para não gastar, use <see cref="StopColabAsync"/>.</summary>
    public async Task DisconnectAsync()
    {
        await StopConnectingAsync();
        await CloseAsync();
        Update(s => s with { Phase = RemotePhase.Off, Message = "", Machine = null, Work = null, Fraction = null });
    }

    // ------------------------------------------------------------ trabalho

    private sealed class Job(string name, string folder, IProgress<(string, double)>? progress, IReadOnlyList<RemoteStage> stages, long upload, Action<RemoteWork> show) : IDisposable
    {
        private readonly TaskCompletionSource<IReadOnlyList<RemoteTrack>> done = new(TaskCreationOptions.RunContinuationsAsynchronously);
        private readonly List<RemoteTrack> tracks = [];
        private readonly DateTimeOffset started = DateTimeOffset.UtcNow;
        private readonly Dictionary<string, long> sent = [];
        private FileStream? file;
        private IncrementalHash? hash;
        private RemoteMessage? current;
        private long received;
        private double last;

        public Task<IReadOnlyList<RemoteTrack>> Done => done.Task;
        public void Fail(Exception e) => done.TrySetException(e);

        private void Show(string stage, double fraction, double? left = null)
        {
            last = Math.Max(last, Math.Clamp(fraction, 0, 1));
            show(new RemoteWork(stage, last, left, started));
            progress?.Report((left is { } s and > 1 ? $"{stage} · faltam ~{(s < 90 ? $"{s:0} s" : $"{s / 60:0} min")}" : stage, last));
        }

        private static string StageName(string kind) => kind switch
        {
            "roformer" or "rock" => "separando as faixas", "dueto" => "dividindo as vozes", "guitarra" => "dividindo as guitarras", "apollo" => "restaurando com o Apollo", "fala" => "transcrevendo", "dublagem" => "dublando", "canto" => "recriando a música", "midia" => "convertendo", _ => kind,
        };

        // Envio até 10%, processamento até 90% e volta das faixas até 100%.
        public async Task HandleAsync(RemoteMessage m)
        {
            try
            {
                switch (m.Type)
                {
                    case "recebido":
                        sent[m.Text("nome")] = (long)(m.Number("bytes") ?? 0);
                        Show($"{name}: enviando {(stages[^1].Kind == "midia" ? "o arquivo" : "o áudio")}", 0.1 * sent.Values.Sum() / Math.Max(1, upload));
                        break;
                    case "progresso":
                        var index = Math.Clamp((int)(m.Number("indice") ?? 0), 0, stages.Count - 1);
                        double total = stages.Sum(s => s.Weight), before = stages.Take(index).Sum(s => s.Weight), fraction = m.Number("fracao") ?? 0;
                        var phase = m.Text("fase");
                        var text = phase switch { "modelo" => $"baixando o modelo ({fraction:P0}, só na primeira vez)", "carregando" => "abrindo o modelo (até 4 min na primeira vez)", "motor" => $"baixando o motor ({fraction:P0}, só na primeira vez)", "preparando" => "preparando as bibliotecas (só na primeira vez)", _ => StageName(m.Text("etapa")) };
                        Show($"{name}: {text}", 0.1 + 0.8 * (before + (phase == "rodando" ? fraction * stages[index].Weight : 0)) / total, phase == "rodando" ? m.Number("falta") : null);
                        break;
                    case "arquivo":
                        var id = m.Text("nome");
                        if (id.Length is 0 or > 40 || id.Any(c => !char.IsAsciiLetterLower(c) && c != '_')) throw new ConversionException("remote_protocol", "A máquina remota devolveu uma faixa inesperada.");
                        (current, received) = (m, 0);
                        file = File.Create(Path.Combine(folder, id + (stages[^1].Kind == "fala" ? "-remota.srt" : "-remota.flac")));
                        hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
                        break;
                    case "bloco" when current is not null && file is not null && hash is not null:
                        await file.WriteAsync(m.Data);
                        hash.AppendData(m.Data);
                        received += m.Data.Length;
                        var size = (long)(current.Number("bytes") ?? 0);
                        Show($"{name}: recebendo {(stages[^1].Kind switch { "fala" => "a legenda", "dublagem" => "o resultado", "canto" => "a música", "midia" => "o arquivo", _ => "as faixas" })}", 0.9 + 0.1 * ((current.Number("indice") ?? 0) + received / (double)Math.Max(1, size)) / Math.Max(1, current.Number("quantos") ?? 1));
                        if (received < size) break;
                        var path = file.Name;
                        await file.DisposeAsync();
                        file = null;
                        var gain = current.Number("ganho") ?? 0;
                        if (received != size || Convert.ToHexStringLower(hash.GetHashAndReset()) != current.Text("sha256") || gain is not (> 0 and <= 1))
                            throw new ConversionException("remote_protocol", "Uma faixa chegou diferente da máquina remota.");
                        tracks.Add(new RemoteTrack(current.Text("nome"), path, gain));
                        current = null;
                        break;
                    case "pronto": done.TrySetResult(tracks); break;
                    case "cancelado": done.TrySetCanceled(); break;
                    case "erro": Fail(new ConversionException("remote_" + m.Text("codigo"), m.Text("mensagem"))); break;
                }
            }
            catch (Exception e) when (e is IOException or ConversionException or UnauthorizedAccessException) { Fail(e); }
        }

        public void Dispose() { file?.Dispose(); hash?.Dispose(); }
    }

    public async Task<IReadOnlyList<RemoteTrack>> RunAsync(IReadOnlyList<RemoteTrack> inputs, IReadOnlyList<RemoteStage> stages,
        IReadOnlyList<string> deliver, string folder, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token)
    {
        progress?.Report(($"{Name}: aguardando a máquina", 0));
        await working.WaitAsync(token);
        try
        {
            if (!Connected)
            {
                progress?.Report(($"{Name}: conectando", 0));
                await ConnectAsync(token);
            }
            var link = channel ?? throw new ConversionException("remote_lost", $"A {Where} não está conectada.");
            using var stop = CancellationTokenSource.CreateLinkedTokenSource(token);
            using var work = new Job(Name, folder, progress, stages, inputs.Sum(i => new FileInfo(i.Path).Length), w => Update(s => s with { Work = w }));
            stopReason = null;
            jobStop = stop;
            job = work;
            Update(s => s with { Phase = RemotePhase.Working });
            Note($"trabalho iniciado: {string.Join(" + ", stages.Select(s => s.Kind))}");
            var clock = Stopwatch.StartNew();
            try
            {
                await SendJobAsync(link, inputs, stages, deliver, work, stop.Token);
                var result = await work.Done.WaitAsync(stop.Token);
                if (!deliver.All(d => result.Any(r => r.Name == d))) throw new ConversionException("remote_protocol", "A máquina remota não devolveu todas as faixas.");
                Note($"trabalho concluído em {clock.Elapsed.TotalSeconds:0} s");
                return result;
            }
            catch (OperationCanceledException)
            {
                await CancelRemoteAsync(link, work);
                if (stopReason is { } reason) throw new ConversionException("colab_limit", $"{reason} A máquina foi desligada e o trabalho parou; o áudio original não mudou.");
                Note("trabalho cancelado");
                throw new OperationCanceledException(token);
            }
            catch (Exception e) when (e is IOException or ObjectDisposedException)
            {
                throw new ConversionException("remote_lost", $"A conexão com a {Where} caiu durante o trabalho. O áudio original não mudou; tente de novo.", e);
            }
            finally
            {
                (job, jobStop) = (null, null);
                lastUse = DateTimeOffset.UtcNow;
                Update(s => s with { Phase = s.Phase == RemotePhase.Working ? RemotePhase.Ready : s.Phase, Work = null });
            }
        }
        catch (ConversionException e) { Note(e.Message); throw; }
        finally { working.Release(); }
    }

    private static async Task SendJobAsync(RemoteChannel link, IReadOnlyList<RemoteTrack> inputs, IReadOnlyList<RemoteStage> stages, IReadOnlyList<string> deliver, Job work, CancellationToken token)
    {
        await link.SendAsync(new JsonObject { ["cmd"] = "trabalho", ["id"] = Guid.NewGuid().ToString("N") }, default, token);
        var buffer = new byte[BlockSize];
        foreach (var input in inputs)
        {
            await using var file = File.OpenRead(input.Path);
            var sha256 = Convert.ToHexStringLower(await SHA256.HashDataAsync(file, token));
            file.Position = 0;
            await link.SendAsync(new JsonObject { ["cmd"] = "arquivo", ["nome"] = input.Name, ["bytes"] = file.Length, ["sha256"] = sha256, ["ganho"] = input.Gain, ["bruto"] = input.Raw }, default, token);
            int read;
            while ((read = await file.ReadAsync(buffer, token)) > 0)
            {
                if (work.Done.IsCompleted) return;
                await link.SendAsync(new JsonObject { ["cmd"] = "bloco" }, buffer.AsMemory(0, read), token);
            }
        }
        var list = new JsonArray();
        foreach (var stage in stages)
        {
            var item = (JsonObject)stage.Settings.DeepClone();
            item["tipo"] = stage.Kind;
            if (stage.Model is not null) item["modelo"] = new JsonObject { ["arquivo"] = stage.Model.File, ["bytes"] = stage.Model.Bytes, ["sha256"] = stage.Model.Sha256 };
            list.Add(item);
        }
        await link.SendAsync(new JsonObject { ["cmd"] = "iniciar", ["etapas"] = list, ["entregar"] = new JsonArray([.. deliver.Select(d => (JsonNode)d)]) }, default, token);
    }

    /// <summary>Pede a parada e espera a confirmação; sem ela, fecha a conexão, que também cancela do outro lado.</summary>
    private async Task CancelRemoteAsync(RemoteChannel link, Job work)
    {
        try
        {
            using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(25));
            await link.SendAsync(new JsonObject { ["cmd"] = "cancelar" }, default, limit.Token);
            await ((Task)work.Done).WaitAsync(limit.Token).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
            if (!limit.IsCancellationRequested) return;
        }
        catch (Exception e) when (e is IOException or OperationCanceledException or ObjectDisposedException) { }
        await DisconnectAsync();
    }

    // ------------------------------------------------------------ Colab

    public async Task InstallColabAsync(CancellationToken token)
    {
        Update(s => s with { Message = "Instalando o Colab CLI do Google" });
        try { await colab.InstallAsync(token); Note("Colab CLI do Google instalado"); }
        finally { Update(s => s with { Message = "", Colab = s.Colab with { Installed = colab.Installed } }); }
        await RefreshColabAsync(token);
    }

    /// <summary>Endereço do Google para o cliente autorizar no navegador; null quando a conta já está conectada.</summary>
    public Task<string?> StartColabLoginAsync(CancellationToken token) => colab.StartLoginAsync(token);

    public async Task FinishColabLoginAsync(string code, CancellationToken token)
    {
        await colab.FinishLoginAsync(code, token);
        await RefreshColabAsync(token);
    }

    public void CancelColabLogin() => colab.CancelLogin();

    public async Task LogoutColabAsync(CancellationToken token)
    {
        if (colab.Lease.Open) throw new ConversionException("colab_active", "Desligue a máquina do Colab antes de sair da conta.");
        await colab.LogoutAsync(token);
        Update(s => s with { Colab = s.Colab with { Account = ColabAccountState.SignedOut, Email = null, Usage = null } });
    }

    /// <summary>Confere a conta e o saldo. Não liga nem desliga nada.</summary>
    public async Task RefreshColabAsync(CancellationToken token)
    {
        if (!colab.Installed) return;
        var (state, email) = await colab.AccountAsync(token);
        var usage = state == ColabAccountState.SignedIn ? await colab.UsageAsync(token) : null;
        Update(s => s with { Colab = s.Colab with { Installed = true, Account = state, Email = email, Usage = usage, Lease = colab.Lease } });
    }

    /// <summary>Por que não dá para ligar agora, com o saldo da última leitura (null = pode).</summary>
    public string? WhyNotStartColab() => ColabBudget.WhyNotStart(Settings.Limits, Status.Colab.Usage?.Balance, Settings.Gpu);

    /// <summary>Liga a máquina (começa a gastar CCUs) e conecta. Só roda por um clique confirmado do cliente.</summary>
    public async Task StartColabAsync(CancellationToken token)
    {
        await RefreshColabAsync(token);
        if (WhyNotStartColab() is { } reason) throw new ConversionException("colab_budget", reason);
        Update(s => s with { Phase = RemotePhase.Connecting, Message = $"Ligando a máquina do Colab ({Settings.Gpu})", Fraction = null });
        try
        {
            var lease = await colab.StartAsync(Settings.Gpu, Settings.HighMemory, token);
            (failures, lastUse) = (0, DateTimeOffset.UtcNow);
            Update(s => s with { Colab = s.Colab with { Lease = lease, Rate = ColabBudget.IndicativeRate(Settings.Gpu) } });
            Note($"máquina do Colab ligada: {lease.Gpu}");
        }
        catch (Exception e)
        {
            Update(s => s with { Phase = RemotePhase.Failed, Message = e.Message, Colab = s.Colab with { Lease = colab.Lease } });
            Note(e.Message);
            throw;
        }
        await ConnectAsync(token);
    }

    /// <summary>Desliga a máquina do Converter e confirma com o Google. Para o trabalho em andamento.</summary>
    public async Task StopColabAsync(string? reason = null)
    {
        stopReason = reason;
        if (jobStop is { } stop) try { await stop.CancelAsync(); } catch (ObjectDisposedException) { }
        await StopConnectingAsync();
        await CloseAsync();
        Update(s => s with { Phase = RemotePhase.Connecting, Message = "Desligando a máquina do Colab", Machine = null, Work = null });
        try
        {
            await colab.StopAsync();
            Update(s => s with { Phase = RemotePhase.Off, Message = reason ?? "", Colab = s.Colab with { Lease = colab.Lease, Rate = 0 } });
            Note($"máquina do Colab desligada{(reason is null ? "" : $": {reason}")}");
        }
        catch (Exception e)
        {
            Update(s => s with { Phase = RemotePhase.Failed, Message = e.Message, Colab = s.Colab with { Lease = colab.Lease } });
            Note(e.Message);
            throw;
        }
    }

    /// <summary>A cada minuto: gasto e limites do Colab; na VPS, fecha a conexão parada para não ocupar a GPU.</summary>
    private async Task CheckAsync()
    {
        if (disposed || !await checking.WaitAsync(0)) return;
        try
        {
            // Ligar, instalar e testar o motor é uso: a inatividade só conta com a máquina pronta. O teto e o tempo máximo valem sempre.
            if (Status.Phase is RemotePhase.Connecting or RemotePhase.Preparing) lastUse = DateTimeOffset.UtcNow;
            var idle = job is null ? DateTimeOffset.UtcNow - lastUse : TimeSpan.Zero;
            var lease = colab.Lease;
            if (lease.State is "ligando" or "parando" && Status.Phase == RemotePhase.Connecting) return;
            if (!lease.Open || !colab.Installed)
            {
                if (Settings.Kind == RemoteKind.Vps && Status.Phase == RemotePhase.Ready && idle > VpsIdle) { await DisconnectAsync(); Note("conexão com a VPS em repouso; ela volta sozinha no próximo trabalho"); }
                return;
            }
            if (lease.State != "ativa") { await ReconcileAsync(lease); return; }
            var usage = await colab.UsageAsync(CancellationToken.None);
            // Enquanto o saldo era lido, o cliente pode ter desligado a máquina.
            if (colab.Lease.State != "ativa") return;
            failures = usage is null ? failures + 1 : 0;
            if (usage is not null)
            {
                var before = Status.Colab.Usage;
                if (before is not null && before.At >= lease.StartedAt.AddMinutes(-5)) lease = lease with { Spent = lease.Spent + ColabBudget.SpentBetween(before.Balance, usage.Balance) };
                colab.Lease = lease;
            }
            var rate = usage?.RatePerHour is > 0 and { } r ? r : ColabBudget.IndicativeRate(Settings.Gpu);
            var elapsed = DateTimeOffset.UtcNow - lease.StartedAt;
            // O saldo do Google anda em degraus: vale o maior entre o que caiu e o que a taxa indica.
            var spent = Math.Max(lease.Spent, (usage?.Assignments ?? 1) <= 1 ? rate * elapsed.TotalHours : lease.Spent);
            Update(s => s with
            {
                Colab = s.Colab with
                {
                    Lease = lease with { Spent = spent }, Usage = usage ?? s.Colab.Usage, Rate = rate, OtherMachines = usage?.Assignments > 1, Account = usage is null ? s.Colab.Account : ColabAccountState.SignedIn,
                    MinutesLeft = ColabBudget.MinutesAvailable(Settings.Limits, usage?.Balance ?? s.Colab.Usage?.Balance ?? 0, rate, spent, elapsed.TotalMinutes),
                },
            });
            if (ColabBudget.WhyStop(Settings.Limits, new ColabMeter(usage?.Balance, rate, spent, elapsed, idle, failures)) is { } reason) await StopColabAsync(reason);
        }
        catch (Exception e) when (e is ConversionException or IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception) { Note(e.Message); }
        finally { checking.Release(); }
    }

    /// <summary>O Converter fechou ou a rede caiu no meio de ligar/desligar: a lista do Google diz o que é verdade.</summary>
    private async Task ReconcileAsync(ColabLease lease)
    {
        if (await colab.SessionsAsync(CancellationToken.None) is not { } sessions) return;
        var found = sessions.FirstOrDefault(s => lease.Name.Length > 0 && s.Name == lease.Name);
        if (lease.Name.Length == 0 && sessions.Any(s => s.Name.StartsWith("slt-converter-", StringComparison.Ordinal))) return;
        colab.Lease = lease with { State = found is null ? "desligada" : "ativa", Endpoint = found?.Endpoint ?? lease.Endpoint };
        Update(s => s with { Colab = s.Colab with { Lease = colab.Lease } });
        Note(found is null ? "o Google confirmou que a máquina do Colab está desligada" : "a máquina do Colab continuava ligada; os limites voltaram a valer");
        if (found is not null && lease.State == "parando") await StopColabAsync();
    }

    public async ValueTask DisposeAsync()
    {
        if (disposed) return;
        disposed = true;
        await timer.DisposeAsync();
        await StopConnectingAsync();
        colab.CancelLogin();
        await CloseAsync();
    }
}
