using System.ComponentModel;
using System.Diagnostics;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Jobs;

namespace SmellsLikeTech.Converter.Engine.Dubbing;

/// <summary>
/// O llama-server (llama.cpp) como processo à parte, só para este computador e com uma chave
/// aleatória: uma falha do modelo ou do driver de vídeo não derruba o aplicativo. O Windows
/// encerra o processo junto com o aplicativo.
/// </summary>
public sealed partial class LlamaServer : IDisposable
{
    private readonly Process process;
    private readonly HttpClient http;
    private readonly StringBuilder errors = new();

    public static string Folder { get; set; } = Path.Combine(AppContext.BaseDirectory, "dublagem");
    private static string Executable => Path.Combine(Folder, "llama-server.exe");
    public static bool Available => File.Exists(Executable);

    /// <summary>A placa de vídeo dedicada usada, ou null no processador.</summary>
    public string? Gpu { get; }

    private LlamaServer(Process process, HttpClient http, string? gpu) => (this.process, this.http, Gpu) = (process, http, gpu);

    private static Process Launch(IEnumerable<string> arguments, bool gpu, string key)
    {
        var info = new ProcessStartInfo(Executable)
        {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
            WorkingDirectory = Folder, StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8,
        };
        foreach (var argument in arguments) info.ArgumentList.Add(argument);
        // A chave vai pelo ambiente: na linha de comando qualquer programa a leria.
        info.Environment["LLAMA_API_KEY"] = key;
        // A DLL da placa de vídeo fica numa subpasta: em alguns drivers antigos só carregá-la derruba o processo.
        if (gpu) info.Environment["GGML_BACKEND_PATH"] = Path.Combine(Folder, "gpu", "ggml-vulkan.dll");
        var process = Process.Start(info) ?? throw new Win32Exception();
        ChildJob.Attach(process);
        process.StandardInput.Close();
        return process;
    }

    [GeneratedRegex(@"^\s*(Vulkan\d+):\s*(.+?)\s*\((\d+) MiB, (\d+) MiB free\)", RegexOptions.Multiline)]
    private static partial Regex DeviceLine();

    [GeneratedRegex(@"NVIDIA|GeForce|RTX|GTX|Quadro|Radeon (RX|Pro|VII)|Arc", RegexOptions.IgnoreCase)]
    private static partial Regex Dedicated();

    /// <summary>A placa dedicada com memória livre para o modelo. As integradas são mais lentas que o processador.</summary>
    public static (string Id, string Name)? PickGpu(string listing, int neededMb) => DeviceLine().Matches(listing)
        .Where(m => Dedicated().IsMatch(m.Groups[2].Value) && int.Parse(m.Groups[4].ValueSpan) >= neededMb)
        .OrderByDescending(m => int.Parse(m.Groups[4].ValueSpan))
        .Select(m => ((string, string)?)(m.Groups[1].Value, m.Groups[2].Value)).FirstOrDefault();

    private static async Task<(string Id, string Name)?> FindGpuAsync(int neededMb, CancellationToken token)
    {
        if (!File.Exists(Path.Combine(Folder, "gpu", "ggml-vulkan.dll"))) return null;
        using var probe = Launch(["--list-devices"], gpu: true, "x");
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
        limit.CancelAfter(TimeSpan.FromSeconds(30));
        try
        {
            var output = probe.StandardOutput.ReadToEndAsync(limit.Token);
            var error = probe.StandardError.ReadToEndAsync(limit.Token);
            await probe.WaitForExitAsync(limit.Token);
            return probe.ExitCode == 0 ? PickGpu(await output + "\n" + await error, neededMb) : null;
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested) { return null; }
        finally { if (!probe.HasExited) probe.Kill(true); }
    }

    public static async Task<LlamaServer> StartAsync(string model, string? projector, int gpuMemoryMb, CancellationToken token)
    {
        if (!Available) throw new ConversionException("dubbing_engine_missing", "O motor de dublagem não veio nesta instalação. Reinstale o aplicativo completo.");
        var gpu = await FindGpuAsync(gpuMemoryMb, token);
        try { return await OpenAsync(model, projector, gpu, token); }
        catch (ConversionException) when (gpu is not null) { return await OpenAsync(model, projector, null, token); }
    }

    private static async Task<LlamaServer> OpenAsync(string model, string? projector, (string Id, string Name)? gpu, CancellationToken token)
    {
        int port;
        using (var listener = new TcpListener(IPAddress.Loopback, 0)) { listener.Start(); port = ((IPEndPoint)listener.LocalEndpoint).Port; }
        var key = Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(24));
        List<string> arguments = ["-m", model, "--host", "127.0.0.1", "--port", $"{port}", "--no-ui", "-np", "1", "-c", "4096", "-t", $"{InferenceProcessors.InferenceThreads()}"];
        if (projector is not null) arguments.AddRange(["--mmproj", projector]);
        arguments.AddRange(gpu is { } g ? ["-dev", g.Id, "-ngl", "999"] : ["-ngl", "0"]);
        var client = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{port}"), Timeout = TimeSpan.FromMinutes(20) };
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", key);
        Process process;
        try { process = Launch(arguments, gpu is not null, key); }
        catch (Win32Exception e) { client.Dispose(); throw new ConversionException("dubbing_engine_missing", "Não foi possível abrir o motor de dublagem.", e); }
        // O aplicativo continua fluido: a dublagem usa o processador que sobra.
        try { process.PriorityClass = ProcessPriorityClass.BelowNormal; } catch (Exception e) when (e is Win32Exception or InvalidOperationException) { }
        var server = new LlamaServer(process, client, gpu?.Name);
        process.OutputDataReceived += (_, _) => { };
        process.ErrorDataReceived += (_, e) => { lock (server.errors) { server.errors.AppendLine(e.Data); if (server.errors.Length > 8000) server.errors.Remove(0, 4000); } };
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
        try
        {
            for (var clock = Stopwatch.StartNew(); ; await Task.Delay(200, token))
            {
                if (process.HasExited || clock.Elapsed > TimeSpan.FromMinutes(5))
                    throw new ConversionException("dubbing_engine_failed", "O motor de dublagem não abriu. Feche outros programas para liberar memória e tente de novo.");
                try { using var health = await client.GetAsync("/health", token); if (health.IsSuccessStatusCode) return server; }
                catch (HttpRequestException) { }
            }
        }
        catch { server.Dispose(); throw; }
    }

    public async Task<byte[]> PostAsync(string route, JsonObject body, CancellationToken token)
    {
        using var content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json");
        return await SendAsync(route, content, token);
    }

    /// <summary>Transcreve um WAV (só com o modelo de escuta aberto).</summary>
    public async Task<byte[]> ListenAsync(JsonObject fields, byte[] wav, CancellationToken token)
    {
        using var content = new MultipartFormDataContent();
        foreach (var (name, value) in fields) content.Add(new StringContent(value!.GetValue<string>()), name);
        content.Add(new ByteArrayContent(wav), "file", "fala.wav");
        return await SendAsync("/v1/audio/transcriptions", content, token);
    }

    private async Task<byte[]> SendAsync(string route, HttpContent content, CancellationToken token)
    {
        try
        {
            using var response = await http.PostAsync(route, content, token);
            var bytes = await response.Content.ReadAsByteArrayAsync(token);
            if (response.IsSuccessStatusCode) return bytes;
            throw new ConversionException("dubbing_engine_failed", $"O motor de dublagem recusou uma fala ({(int)response.StatusCode}).");
        }
        catch (HttpRequestException e)
        {
            throw new ConversionException("dubbing_engine_failed", "O motor de dublagem parou. As falas prontas ficam guardadas: tente de novo para continuar.", e);
        }
    }

    public void Dispose()
    {
        try { if (!process.HasExited) { process.Kill(true); process.WaitForExit(5000); } }
        catch (Exception e) when (e is Win32Exception or InvalidOperationException) { }
        process.Dispose();
        http.Dispose();
    }

    /// <summary>Um "job" do Windows que encerra os processos filhos quando o aplicativo termina, mesmo por queda.</summary>
    private static partial class ChildJob
    {
        private static readonly IntPtr Handle = Create();

        public static void Attach(Process process) { if (Handle != IntPtr.Zero) AssignProcessToJobObject(Handle, process.Handle); }

        private static IntPtr Create()
        {
            var job = CreateJobObjectW(IntPtr.Zero, IntPtr.Zero);
            var limits = new ExtendedLimits { LimitFlags = 0x2000 };
            return SetInformationJobObject(job, 9, ref limits, Marshal.SizeOf<ExtendedLimits>()) ? job : IntPtr.Zero;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct ExtendedLimits
        {
            public long PerProcessUserTime, PerJobUserTime;
            public uint LimitFlags;
            public nuint MinimumWorkingSet, MaximumWorkingSet;
            public uint ActiveProcessLimit;
            public nuint Affinity;
            public uint PriorityClass, SchedulingClass;
            public ulong Io0, Io1, Io2, Io3, Io4, Io5;
            public nuint ProcessMemory, JobMemory, PeakProcess, PeakJob;
        }

        [LibraryImport("kernel32.dll")] private static partial IntPtr CreateJobObjectW(IntPtr attributes, IntPtr name);
        [LibraryImport("kernel32.dll")][return: MarshalAs(UnmanagedType.Bool)] private static partial bool SetInformationJobObject(IntPtr job, int kind, ref ExtendedLimits limits, int size);
        [LibraryImport("kernel32.dll")][return: MarshalAs(UnmanagedType.Bool)] private static partial bool AssignProcessToJobObject(IntPtr job, IntPtr process);
    }
}
