using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Remote;

namespace SmellsLikeTech.Converter.Infrastructure.Remote;

/// <summary>Identidade de um servidor SSH, para o cliente conferir antes de confiar.</summary>
public sealed record RemoteFingerprint(string KeyType, string Sha256, string KnownHostsLine);

/// <summary>
/// O OpenSSH do próprio Windows. A chave é criada neste computador só para o Converter, sem
/// senha guardada; o servidor precisa estar confirmado, e nenhum encaminhamento é aberto.
/// </summary>
internal sealed class RemoteSsh(string folder)
{
    private static string Program(string name) =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "OpenSSH", name + ".exe") is var path && File.Exists(path) ? path
            : throw new ConversionException("remote_ssh_missing", "Falta o Cliente OpenSSH do Windows. Instale em Configurações do Windows › Aplicativos › Recursos opcionais › Cliente OpenSSH.");

    public string DefaultKey => Path.Combine(folder, "id_ed25519");
    private string KnownHosts => Path.Combine(folder, "known_hosts");

    private static string Quote(string path) => $"\"{path.Replace('\\', '/')}\"";

    /// <summary>Cria o par de chaves do Converter na primeira vez e devolve a parte pública.</summary>
    public async Task<string> PublicKeyAsync(CancellationToken token)
    {
        Directory.CreateDirectory(folder);
        if (!File.Exists(DefaultKey) || !File.Exists(DefaultKey + ".pub"))
        {
            File.Delete(DefaultKey);
            File.Delete(DefaultKey + ".pub");
            var result = await RemoteTools.RunAsync(RemoteTools.Start(Program("ssh-keygen"),
                ["-q", "-t", "ed25519", "-N", "", "-C", "slt-converter", "-f", DefaultKey]), TimeSpan.FromSeconds(30), token);
            if (result.ExitCode != 0 || !File.Exists(DefaultKey)) throw new ConversionException("remote_key", "Não foi possível criar a chave SSH do Converter.");
            RemoteTools.Restrict(DefaultKey);
        }
        return (await File.ReadAllTextAsync(DefaultKey + ".pub", token)).Trim();
    }

    /// <summary>Pergunta a identidade do servidor. Nada é confiado aqui: o cliente confere e confirma.</summary>
    public static async Task<RemoteFingerprint> ScanAsync(RemoteHost host, CancellationToken token)
    {
        ToolResult result;
        try
        {
            result = await RemoteTools.RunAsync(RemoteTools.Start(Program("ssh-keyscan"),
                ["-T", "10", "-p", host.Port.ToString(System.Globalization.CultureInfo.InvariantCulture), "-t", "ed25519,ecdsa,rsa", host.Host]), TimeSpan.FromSeconds(40), token);
        }
        catch (TimeoutException) { result = new ToolResult(1, "", ""); }
        return ReadScan(host, result.Output)
            ?? throw new ConversionException("remote_unreachable", $"{host.Host} não respondeu na porta {host.Port}. Confira o endereço, a porta do SSH e o firewall da VPS.");
    }

    internal static RemoteFingerprint? ReadScan(RemoteHost host, string output)
    {
        foreach (var type in new[] { "ssh-ed25519", "ecdsa-sha2-nistp256", "ssh-rsa" })
            foreach (var line in output.Split('\n'))
            {
                var parts = line.Trim().Split(' ');
                if (parts.Length < 3 || parts[0].StartsWith('#') || parts[1] != type) continue;
                byte[] key;
                try { key = Convert.FromBase64String(parts[2]); }
                catch (FormatException) { continue; }
                return new RemoteFingerprint(type, "SHA256:" + Convert.ToBase64String(SHA256.HashData(key)).TrimEnd('='), $"{host.KnownHostsName} {type} {parts[2]}");
            }
        return null;
    }

    /// <summary>O cliente conferiu a identidade: só ela passa a valer para este servidor.</summary>
    public void Trust(RemoteHost host, RemoteFingerprint fingerprint)
    {
        Directory.CreateDirectory(folder);
        var others = File.Exists(KnownHosts) ? File.ReadAllLines(KnownHosts).Where(l => !l.StartsWith(host.KnownHostsName + " ", StringComparison.Ordinal)) : [];
        File.WriteAllLines(KnownHosts, [.. others, fingerprint.KnownHostsLine]);
    }

    public bool IsTrusted(RemoteHost host) => File.Exists(KnownHosts) && File.ReadLines(KnownHosts).Any(l => l.StartsWith(host.KnownHostsName + " ", StringComparison.Ordinal));

    public ProcessStartInfo Vps(RemoteHost host, string? key, string command) => RemoteTools.Start(Program("ssh"),
    [
        .. Common(string.IsNullOrWhiteSpace(key) ? DefaultKey : key, 20), "-p", host.Port.ToString(System.Globalization.CultureInfo.InvariantCulture),
        "-o", "StrictHostKeyChecking=yes", "-o", $"UserKnownHostsFile={Quote(KnownHosts)}", "-l", host.User, "--", host.Host, command,
    ]);

    /// <summary>
    /// Colab: o canal é o da conta do cliente, pelo CLI oficial do Google. A máquina é nova a cada
    /// vez, por isso não há identidade de servidor para guardar; quem autentica é o Google. A
    /// primeira conexão ainda instala o SSH na máquina e demora mais.
    /// </summary>
    public ProcessStartInfo Colab(string proxy, IReadOnlyDictionary<string, string> environment, string command) => RemoteTools.Start(Program("ssh"),
    [
        .. Common(DefaultKey, 60), "-o", $"ProxyCommand={proxy}", "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=NUL", "-o", "LogLevel=ERROR",
        "--", "root@colab-runtime", command,
    ], environment);

    private static IEnumerable<string> Common(string key, int timeout) =>
    [
        "-F", "none", "-T", "-i", key, "-o", "IdentitiesOnly=yes", "-o", "BatchMode=yes", "-o", $"ConnectTimeout={timeout}", "-o", "ServerAliveInterval=20",
        "-o", "ServerAliveCountMax=3", "-o", "ForwardAgent=no", "-o", "ClearAllForwardings=yes",
    ];

    /// <summary>Traduz a queixa do ssh.exe para o que o cliente pode fazer.</summary>
    public static ConversionException Explain(string error, string where)
    {
        bool Has(string text) => error.Contains(text, StringComparison.OrdinalIgnoreCase);
        var (code, message) =
            Has("Already-active SSH session") || Has("SSH session limit reached") ? ("remote_busy", "O Colab ainda não liberou a conexão anterior. Espere um minuto e tente de novo.") :
            Has("REMOTE HOST IDENTIFICATION") || Has("Host key verification failed") ? ("remote_host_changed", $"A identidade SSH da {where} mudou ou não foi confirmada. Confira com o provedor e conecte de novo nas Configurações.") :
            Has("UNPROTECTED PRIVATE KEY") || Has("invalid format") || Has("incorrect passphrase") || Has("No such file") ? ("remote_key", "O Windows não conseguiu usar o arquivo de chave SSH. Use uma chave sem senha, só sua, ou a chave criada pelo Converter.") :
            Has("Permission denied") ? ("remote_denied", $"A {where} recusou a chave do Converter. Cole o comando de autorização nela e tente de novo.") :
            Has("Could not resolve") || Has("Name or service") ? ("remote_unreachable", "O endereço da VPS não foi encontrado. Confira o nome.") :
            Has("timed out") || Has("refused") || Has("unreachable") ? ("remote_unreachable", $"A {where} não respondeu. Confira se ela está ligada e se a porta do SSH está aberta.") :
            ("remote_lost", $"A conexão com a {where} caiu.");
        var tail = error.Trim().Split('\n')[^1].Trim();
        return new ConversionException(code, code == "remote_lost" && tail.Length is > 0 and < 200 ? $"{message} ({tail})" : message);
    }
}
