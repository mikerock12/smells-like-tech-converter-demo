using System.Text.Json.Nodes;

namespace SmellsLikeTech.Converter.Core.Remote;

/// <summary>Modelo que a máquina remota baixa do nosso site e confere pelo SHA-256.</summary>
public sealed record RemoteModel(string File, long Bytes, string Sha256);

/// <summary>
/// Uma etapa pesada (roformer, rock, dueto, guitarra, apollo, fala, dublagem ou canto) com os ajustes dela. A fala não leva
/// modelo: a máquina conhece os do Whisper pelo nome, com a revisão e o SHA-256 fixos no motor.
/// </summary>
public sealed record RemoteStage(string Kind, RemoteModel? Model, JsonObject Settings, double Weight = 1);

/// <summary>
/// Um FLAC estéreo de 24 bits a 44,1 kHz; dividir por <paramref name="Gain"/> devolve o nível original.
/// Com <paramref name="Raw"/>, o arquivo vai como está (o áudio mono da transcrição).
/// </summary>
public sealed record RemoteTrack(string Name, string Path, double Gain, bool Raw = false);

/// <summary>
/// O motor remoto do próprio cliente (uma VPS dele ou o Colab da conta dele). Os motores de
/// música pedem as etapas pesadas a ele; todo o resto continua neste computador.
/// </summary>
public interface IRemoteMotor
{
    /// <summary>O cliente ligou "Rodar na minha VPS/Colab" e existe uma máquina configurada.</summary>
    bool Enabled { get; }

    /// <summary>"VPS" ou "Colab", para as mensagens de andamento.</summary>
    string Name { get; }

    /// <summary>Envia as faixas, roda as etapas em ordem e traz as pedidas para <paramref name="folder"/>.</summary>
    Task<IReadOnlyList<RemoteTrack>> RunAsync(IReadOnlyList<RemoteTrack> inputs, IReadOnlyList<RemoteStage> stages,
        IReadOnlyList<string> deliver, string folder, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token);
}

/// <summary>Endereço SSH da VPS, validado antes de virar argumento do ssh.exe.</summary>
public sealed record RemoteHost(string Host, int Port, string User)
{
    /// <summary>Lê "usuario@servidor", "servidor" ou "usuario@servidor:porta". Null quando não é um endereço válido.</summary>
    public static RemoteHost? Parse(string? address, string? user, int port = 22)
    {
        var text = (address ?? "").Trim();
        if (text.StartsWith("ssh ", StringComparison.OrdinalIgnoreCase)) text = text[4..].Trim();
        var at = text.LastIndexOf('@');
        if (at >= 0) (user, text) = (text[..at], text[(at + 1)..]);
        var colon = text.LastIndexOf(':');
        if (colon > 0 && text.IndexOf(':') == colon)
        {
            if (!int.TryParse(text[(colon + 1)..], out port)) return null;
            text = text[..colon];
        }
        user = (user ?? "").Trim();
        if (user.Length == 0) user = "root";
        return port is > 0 and <= 65535 && ValidHost(text) && ValidUser(user) ? new(text.ToLowerInvariant(), port, user) : null;
    }

    private static bool ValidHost(string host)
    {
        if (host.Contains(':')) return System.Net.IPAddress.TryParse(host, out var ip) && !host.Contains('%') && ip.AddressFamily == System.Net.Sockets.AddressFamily.InterNetworkV6;
        return host.Length is > 0 and <= 253 && char.IsAsciiLetterOrDigit(host[0]) && char.IsAsciiLetterOrDigit(host[^1])
            && host.All(c => char.IsAsciiLetterOrDigit(c) || c is '.' or '-') && !host.Contains("..", StringComparison.Ordinal);
    }

    private static bool ValidUser(string user) => user.Length is > 0 and <= 32 && (char.IsAsciiLetter(user[0]) || user[0] == '_')
        && user.All(c => char.IsAsciiLetterOrDigit(c) || c is '.' or '-' or '_');

    /// <summary>Como o OpenSSH anota o servidor no known_hosts.</summary>
    public string KnownHostsName => Port == 22 ? Host : $"[{Host}]:{Port}";

    public override string ToString() => Port == 22 ? $"{User}@{Host}" : $"{User}@{Host}:{Port}";
}
