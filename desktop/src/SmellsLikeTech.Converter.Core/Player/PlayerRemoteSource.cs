using System.Net;
using System.Net.Http;
using System.Net.Sockets;

namespace SmellsLikeTech.Converter.Core.Player;

public sealed class PlayerRemoteException(string code, string message) : Exception(message)
{
    public string Code { get; } = code;
}

/// <summary>Download explícito de uma URL pública, com DNS e redirects revalidados.</summary>
public static class PlayerRemoteSource
{
    public const long MaxBytes = 64L * 1024 * 1024;
    public const int MaxRedirects = 5;
    public static readonly TimeSpan Timeout = TimeSpan.FromSeconds(20);

    public static bool IsPublicIp(IPAddress address)
    {
        if (address.IsIPv4MappedToIPv6) address = address.MapToIPv4();
        if (IPAddress.IsLoopback(address)) return false;
        if (address.AddressFamily == AddressFamily.InterNetworkV6)
        {
            var bytes = address.GetAddressBytes();
            return !address.Equals(IPAddress.IPv6None) && !address.Equals(IPAddress.IPv6Any) &&
                !IPAddress.IPv6Loopback.Equals(address) && !address.IsIPv6LinkLocal && !address.IsIPv6Multicast &&
                !address.IsIPv6SiteLocal && (bytes[0] & 0xfe) != 0xfc;
        }
        var ip = address.GetAddressBytes();
        var (a, b, c) = (ip[0], ip[1], ip[2]);
        return !(a == 0 || a == 10 || a == 127 || a >= 224 || (a == 100 && b >= 64 && b <= 127) ||
            (a == 169 && b == 254) || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) ||
            (a == 192 && b == 0 && (c == 0 || c == 2)) || (a == 198 && (b == 18 || b == 19)) ||
            (a == 198 && b == 51 && c == 100) || (a == 203 && b == 0 && c == 113));
    }

    private static bool ValidDomain(string host)
    {
        host = host.TrimEnd('.').ToLowerInvariant();
        if (host is "localhost" or "metadata.google.internal" || host.EndsWith(".localhost") || host.EndsWith(".local") || host.EndsWith(".internal")) return false;
        return host.Length <= 253 && host.Split('.').All(part => part.Length is > 0 and <= 63 &&
            !part.StartsWith('-') && !part.EndsWith('-') && part.All(c => char.IsAsciiLetterOrDigit(c) || c == '-'));
    }

    public static Uri Validate(string input)
    {
        if (string.IsNullOrWhiteSpace(input) || input.Length > 2048 || input.Any(c => c <= 0x20 || c == 0x7f) ||
            !Uri.TryCreate(input, UriKind.Absolute, out var url)) throw new PlayerRemoteException("InvalidMedia", "URL inválida.");
        if (url.Scheme is not ("http" or "https") || !string.IsNullOrEmpty(url.UserInfo) || url.Port == 0)
            throw new PlayerRemoteException("PermissionDenied", "Use uma URL HTTP(S) pública, sem credenciais.");
        if (IPAddress.TryParse(url.Host, out var ip))
        {
            if (!IsPublicIp(ip)) throw new PlayerRemoteException("PermissionDenied", "Endereços locais e privados são bloqueados.");
        }
        else if (!ValidDomain(url.Host)) throw new PlayerRemoteException("PermissionDenied", "Este nome de host não é público.");
        return url;
    }

    private static async Task<IPAddress[]> ResolveAsync(DnsEndPoint endpoint, CancellationToken token)
    {
        if (!IPAddress.TryParse(endpoint.Host, out var literal))
        {
            var addresses = await Dns.GetHostAddressesAsync(endpoint.Host, token);
            if (addresses.Length == 0 || addresses.Any(address => !IsPublicIp(address)))
                throw new PlayerRemoteException("PermissionDenied", "O DNS apontou para uma rede local ou privada.");
            return addresses;
        }
        if (!IsPublicIp(literal)) throw new PlayerRemoteException("PermissionDenied", "Endereço local ou privado.");
        return [literal];
    }

    private static SocketsHttpHandler Handler(CancellationToken token) => new()
    {
        AllowAutoRedirect = false,
        UseCookies = false,
        AutomaticDecompression = DecompressionMethods.None,
        ConnectTimeout = Timeout,
        ConnectCallback = async (context, cancellation) =>
        {
            var endpoint = context.DnsEndPoint;
            using var linked = CancellationTokenSource.CreateLinkedTokenSource(token, cancellation);
            linked.CancelAfter(Timeout);
            var addresses = await ResolveAsync(endpoint, linked.Token);
            foreach (var address in addresses)
            {
                var socket = new Socket(address.AddressFamily, SocketType.Stream, ProtocolType.Tcp);
                try
                {
                    await socket.ConnectAsync(new IPEndPoint(address, endpoint.Port), linked.Token);
                    return new NetworkStream(socket, ownsSocket: true);
                }
                catch (Exception error) when (error is SocketException or OperationCanceledException)
                {
                    socket.Dispose();
                    if (linked.IsCancellationRequested) break;
                }
            }
            throw new PlayerRemoteException("NetworkFailure", "Não foi possível conectar ao endereço validado.");
        },
    };

    public static async Task<string> DownloadAsync(string input, string destination, CancellationToken token = default)
    {
        var url = Validate(input);
        using var handler = Handler(token);
        using var client = new HttpClient(handler) { Timeout = Timeout };
        for (var redirect = 0; redirect <= MaxRedirects; redirect++)
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, url);
            request.Headers.Accept.ParseAdd("*/*");
            request.Headers.UserAgent.ParseAdd("SLT-Player/1");
            using var response = await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token);
            if ((int)response.StatusCode is >= 301 and <= 303 or 307 or 308)
            {
                if (redirect == MaxRedirects || response.Headers.Location is not { } location)
                    throw new PlayerRemoteException("ResourceLimit", "A origem excedeu os redirecionamentos permitidos.");
                url = Validate(location.IsAbsoluteUri ? location.ToString() : new Uri(url, location).ToString());
                continue;
            }
            if (!response.IsSuccessStatusCode) throw new PlayerRemoteException("NetworkFailure", $"A origem respondeu HTTP {(int)response.StatusCode}.");
            if (response.Content.Headers.ContentLength > MaxBytes) throw new PlayerRemoteException("ResourceLimit", "O arquivo remoto excede 64 MiB.");
            var temporary = destination + "." + Guid.NewGuid().ToString("N") + ".tmp";
            try
            {
                await using (var inputStream = await response.Content.ReadAsStreamAsync(token))
                await using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None, 64 * 1024, true))
                {
                    var buffer = new byte[64 * 1024];
                    long total = 0;
                    while (true)
                    {
                        var read = await inputStream.ReadAsync(buffer, token);
                        if (read == 0) break;
                        total += read;
                        if (total > MaxBytes) throw new PlayerRemoteException("ResourceLimit", "O arquivo remoto excede 64 MiB.");
                        await output.WriteAsync(buffer.AsMemory(0, read), token);
                    }
                    await output.FlushAsync(token);
                }
                File.Move(temporary, destination, true);
                return destination;
            }
            finally
            {
                if (File.Exists(temporary)) File.Delete(temporary);
            }
        }
        throw new PlayerRemoteException("NetworkFailure", "A origem não respondeu.");
    }
}
