using System.Diagnostics;
using System.Formats.Tar;
using System.IO.Compression;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using SmellsLikeTech.Converter.Core;

namespace SmellsLikeTech.Converter.Infrastructure.Remote;

/// <summary>Saída de um programa do motor remoto (ssh, ssh-keygen, colab, uv).</summary>
internal sealed record ToolResult(int ExitCode, string Output, string Error)
{
    public string All => Output + "\n" + Error;
}

/// <summary>Processos sem janela e sem shell: os argumentos vão sempre em lista.</summary>
internal static class RemoteTools
{
    public static ProcessStartInfo Start(string program, IEnumerable<string> arguments, IReadOnlyDictionary<string, string>? environment = null)
    {
        var info = new ProcessStartInfo(program)
        {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8,
            WorkingDirectory = Path.GetTempPath(),
        };
        foreach (var argument in arguments) info.ArgumentList.Add(argument);
        if (environment is not null)
            foreach (var (key, value) in environment) info.Environment[key] = value;
        return info;
    }

    public static async Task<ToolResult> RunAsync(ProcessStartInfo info, TimeSpan timeout, CancellationToken token)
    {
        using var process = Process.Start(info) ?? throw new ConversionException("remote_tool", $"Não foi possível abrir {Path.GetFileName(info.FileName)}.");
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
        limit.CancelAfter(timeout);
        try
        {
            process.StandardInput.Close();
            var output = process.StandardOutput.ReadToEndAsync(limit.Token);
            var error = process.StandardError.ReadToEndAsync(limit.Token);
            await process.WaitForExitAsync(limit.Token);
            return new ToolResult(process.ExitCode, await output, await error);
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested)
        {
            throw new TimeoutException($"{Path.GetFileName(info.FileName)} demorou demais para responder.");
        }
        finally
        {
            Kill(process);
        }
    }

    public static void Kill(Process process)
    {
        try { if (!process.HasExited) process.Kill(entireProcessTree: true); }
        catch (Exception e) when (e is InvalidOperationException or System.ComponentModel.Win32Exception) { }
    }

    /// <summary>Só o usuário atual e o sistema leem: o OpenSSH do Windows recusa chave com outra permissão.</summary>
    public static void Restrict(string path)
    {
        var file = new FileInfo(path);
        var security = new FileSecurity();
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        foreach (var identity in new IdentityReference[] { WindowsIdentity.GetCurrent().User!, new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null) })
            security.AddAccessRule(new FileSystemAccessRule(identity, FileSystemRights.FullControl, AccessControlType.Allow));
        file.SetAccessControl(security);
    }
}

/// <summary>
/// O uv (Astral, MIT/Apache-2.0) instala o Python e as bibliotecas sem root nem administrador:
/// no Windows para o Colab CLI e no Linux para o motor. Versão fixa, conferida por SHA-256.
/// </summary>
internal static class PinnedUv
{
    private const string Version = "0.14.0";
    private sealed record Asset(string File, long Bytes, string Sha256);
    private static readonly Asset Windows = new("uv-x86_64-pc-windows-msvc.zip", 15_809_813, "4599e5fcab7f4eb1c1524c2ead0a95f825971b5d32015cdc22477193b4b7e27f");
    private static readonly Asset LinuxX64 = new("uv-x86_64-unknown-linux-gnu.tar.gz", 17_300_110, "5ef099434875a9c9178db4c6d058b829f9b0619aaf9258ee38dec848acc216b9");
    private static readonly Asset LinuxArm64 = new("uv-aarch64-unknown-linux-gnu.tar.gz", 16_372_297, "8c02faed8eca1fba99194a9ee56c4795ff78d894bb28559cc2898257d7a88fef");

    private static async Task<string> DownloadAsync(HttpClient http, Asset asset, string folder, CancellationToken token)
    {
        Directory.CreateDirectory(folder);
        var path = Path.Combine(folder, $"{Version}-{asset.File}");
        if (await MatchesAsync(path, asset, token)) return path;
        var temp = path + ".baixando";
        using (var response = await http.GetAsync($"https://github.com/astral-sh/uv/releases/download/{Version}/{asset.File}", HttpCompletionOption.ResponseHeadersRead, token))
        {
            response.EnsureSuccessStatusCode();
            await using var input = await response.Content.ReadAsStreamAsync(token);
            await using var output = File.Create(temp);
            await input.CopyToAsync(output, token);
        }
        if (!await MatchesAsync(temp, asset, token))
        {
            File.Delete(temp);
            throw new ConversionException("remote_download", "O instalador uv baixado não confere e foi descartado.");
        }
        File.Move(temp, path, overwrite: true);
        return path;
    }

    private static async Task<bool> MatchesAsync(string path, Asset asset, CancellationToken token)
    {
        if (!File.Exists(path)) return false;
        await using var file = File.OpenRead(path);
        return file.Length == asset.Bytes && Convert.ToHexStringLower(await SHA256.HashDataAsync(file, token)) == asset.Sha256;
    }

    public static async Task<string> WindowsAsync(HttpClient http, string folder, CancellationToken token)
    {
        var zip = await DownloadAsync(http, Windows, folder, token);
        var exe = Path.Combine(folder, $"uv-{Version}.exe");
        using var archive = ZipFile.OpenRead(zip);
        var entry = archive.GetEntry("uv.exe") ?? throw new ConversionException("remote_download", "O pacote do uv veio sem o programa.");
        if (!File.Exists(exe) || new FileInfo(exe).Length != entry.Length) entry.ExtractToFile(exe, overwrite: true);
        return exe;
    }

    /// <summary>O programa uv de Linux para a arquitetura informada por <c>uname -m</c>.</summary>
    public static async Task<byte[]> LinuxAsync(HttpClient http, string folder, string architecture, CancellationToken token)
    {
        var asset = architecture switch
        {
            "x86_64" or "amd64" => LinuxX64, "aarch64" or "arm64" => LinuxArm64,
            _ => throw new ConversionException("remote_machine", $"A arquitetura {architecture} não é atendida. Use uma VPS Linux x86-64 ou ARM64."),
        };
        await using var file = File.OpenRead(await DownloadAsync(http, asset, folder, token));
        await using var gzip = new GZipStream(file, CompressionMode.Decompress);
        await using var tar = new TarReader(gzip);
        while (await tar.GetNextEntryAsync(cancellationToken: token) is { } entry)
        {
            if (!entry.Name.EndsWith("/uv", StringComparison.Ordinal) || entry.DataStream is null) continue;
            using var memory = new MemoryStream();
            await entry.DataStream.CopyToAsync(memory, token);
            return memory.ToArray();
        }
        throw new ConversionException("remote_download", "O pacote do uv veio sem o programa.");
    }
}

/// <summary>O que vai para a máquina remota: o servidor de trabalho, o preparo e o uv.</summary>
internal static class MotorPackage
{
    internal static readonly byte[] Server = Resource("slt_motor.py");
    private static readonly byte[] Setup = Resource("instalar.sh");

    /// <summary>Muda quando qualquer arquivo muda: máquina com outra versão é preparada de novo.</summary>
    public static string Version { get; } = Convert.ToHexStringLower(SHA256.HashData([.. Server, .. Setup]))[..16];

    private static byte[] Resource(string name)
    {
        using var stream = typeof(MotorPackage).Assembly.GetManifestResourceStream($"Remoto.{name}") ?? throw new InvalidDataException($"Recurso ausente: {name}");
        using var reader = new StreamReader(stream, Encoding.UTF8);
        // O checkout do Windows pode trazer CRLF, que quebra o sh.
        return Encoding.UTF8.GetBytes(reader.ReadToEnd().Replace("\r\n", "\n", StringComparison.Ordinal));
    }

    public static async Task WriteAsync(Stream destination, byte[] uv, CancellationToken token)
    {
        await using var gzip = new GZipStream(destination, CompressionLevel.Fastest, leaveOpen: true);
        await using var tar = new TarWriter(gzip, TarEntryFormat.Ustar);
        foreach (var (name, content, mode) in new[]
        {
            ("slt_motor.py", Server, UnixFileMode.UserRead | UnixFileMode.UserWrite),
            ("instalar.sh", Setup, UnixFileMode.UserRead | UnixFileMode.UserWrite),
            ("uv", uv, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute),
        })
            await tar.WriteEntryAsync(new UstarTarEntry(TarEntryType.RegularFile, name) { DataStream = new MemoryStream(content), Mode = mode }, token);
    }
}
