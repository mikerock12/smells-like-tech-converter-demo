using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core;

namespace SmellsLikeTech.Converter.Infrastructure.Remote;

/// <summary>
/// A música cantada neste computador, com placa NVIDIA. É o mesmo programa da máquina remota
/// (<c>slt_motor.py</c>), num Python à parte instalado no primeiro uso, sem administrador.
/// </summary>
public sealed class LocalSinger(string folder, Func<HttpClient> http)
{
    /// <summary>Medido na T4: abaixo disso o modelo não cabe com folga.</summary>
    public const int MinVideoMb = 11_000;
    /// <summary>Bibliotecas e modelo, baixados uma vez; com tudo instalado ocupa perto de 14 GB.</summary>
    public const long DownloadBytes = 9_300_000_000, DiskBytes = 18_000_000_000;

    private const string Torch = "https://download-r2.pytorch.org/whl/{0}/torch-2.14.1%2B{0}-cp312-cp312-win_amd64.whl#sha256={1}";
    private static readonly string[] Libraries = ["diffusers==0.43.0", "transformers==5.27.1", "accelerate==1.16.0", "soundfile==0.14.0", "numpy==2.3.5"];

    private string Python => Path.Combine(folder, "venv", "Scripts", "python.exe");
    private string Mark => Path.Combine(folder, "pronto.txt");

    /// <summary>A placa NVIDIA deste computador: nome, memória em MB e versão do driver. Nula quando não há.</summary>
    public static (string Name, int VideoMb, int Driver)? Card => Found.Value;

    private static readonly Lazy<(string, int, int)?> Found = new(() =>
    {
        var program = Path.Combine(Environment.SystemDirectory, "nvidia-smi.exe");
        if (!File.Exists(program)) return null;
        try
        {
            using var process = Process.Start(RemoteTools.Start(program, ["--query-gpu=name,memory.total,driver_version", "--format=csv,noheader,nounits"]))!;
            var text = process.StandardOutput.ReadToEndAsync();
            if (!process.WaitForExit(4000)) { RemoteTools.Kill(process); return null; }
            return Parse(text.Result);
        }
        catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException or IOException) { return null; }
    });

    /// <summary>Lê a resposta do nvidia-smi e fica com a placa de maior memória.</summary>
    public static (string Name, int VideoMb, int Driver)? Parse(string text)
    {
        (string, int, int)? best = null;
        foreach (var line in text.Split('\n', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries))
            if (line.Split(',', StringSplitOptions.TrimEntries) is [var name, var memory, var driver] && int.TryParse(memory, out var mb) && int.TryParse(driver.Split('.')[0], out var major) && (best is null || mb > best.Value.Item2))
                best = (name, mb, major);
        return best;
    }

    public static bool Fits => Card is { VideoMb: >= MinVideoMb, Driver: >= 560 };

    public bool Installed => File.Exists(Python) && File.Exists(Mark) && Directory.Exists(Path.Combine(folder, "modelos"));

    public void Remove() { if (Directory.Exists(folder)) Directory.Delete(folder, true); }

    /// <summary>As placas da série 50 pedem CUDA 13; drivers antigos só têm a 12.</summary>
    internal static string[] Packages(int driver) => [string.Format(Torch, driver >= 580 ? "cu130" : "cu126", driver >= 580
        ? "0a09031e93632d14ef49553acd6211ece3ae9cdc0969a369b8c24e3cc4d15be9" : "97e3bc87ea74367518b740d912a7f5259c25a3c8115bf5916abee1d53ff115a4"), .. Libraries];

    /// <summary>Python e bibliotecas. Uma instalação interrompida recomeça do que já baixou.</summary>
    public async Task PrepareAsync(int driver, Action<string, double> report, CancellationToken token)
    {
        Directory.CreateDirectory(folder);
        await File.WriteAllBytesAsync(Path.Combine(folder, "slt_motor.py"), MotorPackage.Server, token);
        var packages = Packages(driver);
        var wanted = string.Join(' ', packages);
        if (File.Exists(Python) && File.Exists(Mark) && await File.ReadAllTextAsync(Mark, token) == wanted) return;
        var drive = new DriveInfo(Path.GetPathRoot(Path.GetFullPath(folder))!);
        if (drive.AvailableFreeSpace < DiskBytes)
            throw new ConversionException("disk_full", $"A música cantada precisa de {DiskBytes / 1e9:0} GB livres no disco {drive.Name} para instalar.");
        report("Instalando as bibliotecas da música cantada, só na primeira vez (cerca de 3 GB)", 0);
        var uv = await PinnedUv.WindowsAsync(http(), Path.Combine(folder, "uv"), token);
        var environment = new Dictionary<string, string>
        {
            ["UV_CACHE_DIR"] = Path.Combine(folder, "cache"), ["UV_PYTHON_INSTALL_DIR"] = Path.Combine(folder, "python"), ["UV_PYTHON_PREFERENCE"] = "only-managed",
            ["UV_NO_PROGRESS"] = "1", ["UV_NO_CONFIG"] = "1", ["UV_LINK_MODE"] = "hardlink", ["UV_EXCLUDE_NEWER"] = "2026-12-15T00:00:00Z", ["UV_HTTP_TIMEOUT"] = "120",
        };
        string[][] steps = [["venv", "--quiet", "--clear", "--python", "3.12", Path.Combine(folder, "venv")], ["pip", "install", "--quiet", "--only-binary", ":all:", "--python", Python, .. packages]];
        foreach (var step in steps)
        {
            var result = await RemoteTools.RunAsync(RemoteTools.Start(uv, step, environment), TimeSpan.FromHours(3), token);
            if (result.ExitCode != 0) throw new ConversionException("singing_setup", $"Não foi possível instalar a música cantada: {Tail(result.Error)}");
        }
        await File.WriteAllTextAsync(Mark, wanted, token);
        try { Directory.Delete(Path.Combine(folder, "cache"), true); } catch (IOException) { }
    }

    /// <summary>Baixa o modelo, se faltar, e recria a música. <paramref name="request"/> leva arquivo, saida, letra, idioma, estilo e semente.</summary>
    public async Task SingAsync(JsonObject request, Action<string, double> report, CancellationToken token)
    {
        var info = RemoteTools.Start(Python, [Path.Combine(folder, "slt_motor.py"), "cantar-local"], new Dictionary<string, string> { ["HF_HUB_OFFLINE"] = "1", ["PYTHONIOENCODING"] = "utf-8", ["PYTHONUTF8"] = "1" });
        info.StandardInputEncoding = new UTF8Encoding(false);
        using var process = Process.Start(info) ?? throw new ConversionException("singing_start", "Não foi possível abrir a música cantada.");
        try
        {
            var errors = process.StandardError.ReadToEndAsync(token);
            await process.StandardInput.WriteAsync(request.ToJsonString());
            process.StandardInput.Close();
            string? failure = null;
            while (await process.StandardOutput.ReadLineAsync(token) is { } line)
            {
                if (!line.StartsWith('{')) continue;
                try
                {
                    using var message = JsonDocument.Parse(line);
                    if (message.RootElement.TryGetProperty("erro", out var error)) failure = error.GetString();
                    else if (message.RootElement.TryGetProperty("modelo", out var model)) report("Baixando o modelo da música cantada, só na primeira vez (6,3 GB)", model.GetDouble());
                    else if (message.RootElement.TryGetProperty("f", out var fraction)) report("Recriando a música com a letra nova", fraction.GetDouble());
                }
                catch (JsonException) { }
            }
            await process.WaitForExitAsync(token);
            var output = await errors;
            if (failure is null && process.ExitCode != 0) failure = Tail(output);
            if (failure is null) return;
            throw new ConversionException("singing_failed", failure.Contains("out of memory", StringComparison.OrdinalIgnoreCase)
                ? "A placa de vídeo ficou sem memória. Feche outros programas que usam a placa ou rode na sua VPS ou no Colab." : $"Não foi possível recriar a música: {failure}");
        }
        finally { RemoteTools.Kill(process); }
    }

    private static string Tail(string text) => text.Trim().Split('\n')[^1].Trim() is { Length: > 300 } long_ ? long_[..300] : text.Trim().Split('\n')[^1].Trim();
}
