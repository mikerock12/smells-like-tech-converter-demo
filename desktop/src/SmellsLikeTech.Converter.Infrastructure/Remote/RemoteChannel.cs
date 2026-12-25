using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core;

namespace SmellsLikeTech.Converter.Infrastructure.Remote;

/// <summary>Uma mensagem do motor remoto: o JSON e, em "bloco", os bytes que vieram com ele.</summary>
internal sealed record RemoteMessage(string Type, JsonElement Json, byte[] Data)
{
    public string Text(string name) => Json.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString()! : "";
    public double? Number(string name) => Json.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetDouble() : null;
}

/// <summary>
/// Um processo ssh.exe conversando com o motor pela entrada e pela saída padrão. Fechar o canal
/// encerra o motor do outro lado, que cancela o trabalho e apaga os áudios.
/// </summary>
internal sealed class RemoteChannel : IAsyncDisposable
{
    private const int MaxLine = 1 << 20, MaxBlock = 4 << 20;
    private readonly Process process;
    private readonly BufferedStream input;
    private readonly Stream output;
    private readonly SemaphoreSlim writing = new(1, 1);
    private readonly StringBuilder errors = new();
    private readonly byte[] buffer = new byte[1 << 16];
    private int start, end;

    private RemoteChannel(Process process)
    {
        this.process = process;
        input = new BufferedStream(process.StandardInput.BaseStream, 1 << 16);
        output = process.StandardOutput.BaseStream;
        process.ErrorDataReceived += (_, e) =>
        {
            if (e.Data is null) return;
            lock (errors)
            {
                errors.AppendLine(e.Data);
                if (errors.Length > 8192) errors.Remove(0, errors.Length - 4096);
            }
        };
        process.BeginErrorReadLine();
    }

    public static RemoteChannel Open(ProcessStartInfo info) =>
        new(Process.Start(info) ?? throw new ConversionException("remote_ssh_missing", "Não foi possível abrir o ssh do Windows."));

    public string Errors { get { lock (errors) return errors.ToString(); } }

    /// <summary>A próxima linha de texto; null no fim da conexão.</summary>
    public async Task<string?> ReadLineAsync(CancellationToken token)
    {
        using var line = new MemoryStream();
        while (true)
        {
            if (start == end && !await FillAsync(token)) return null;
            var at = Array.IndexOf(buffer, (byte)'\n', start, end - start);
            var stop = at < 0 ? end : at;
            line.Write(buffer, start, stop - start);
            start = at < 0 ? end : at + 1;
            if (at >= 0) return Encoding.UTF8.GetString(line.GetBuffer(), 0, (int)line.Length).TrimEnd('\r');
            if (line.Length > MaxLine) throw new ConversionException("remote_protocol", "A máquina remota respondeu algo inesperado.");
        }
    }

    private async Task<bool> FillAsync(CancellationToken token)
    {
        start = 0;
        end = await output.ReadAsync(buffer, token);
        return end > 0;
    }

    public async Task<RemoteMessage?> ReadAsync(CancellationToken token)
    {
        var line = await ReadLineAsync(token);
        if (line is null) return null;
        JsonElement json;
        try
        {
            using var document = JsonDocument.Parse(line);
            json = document.RootElement.Clone();
        }
        catch (JsonException e) { throw new ConversionException("remote_protocol", "A máquina remota respondeu algo inesperado.", e); }
        var size = json.TryGetProperty("n", out var n) ? n.GetInt32() : 0;
        if (size is < 0 or > MaxBlock) throw new ConversionException("remote_protocol", "A máquina remota respondeu algo inesperado.");
        var data = size == 0 ? [] : new byte[size];
        for (var got = 0; got < size;)
        {
            if (start == end && !await FillAsync(token)) return null;
            var part = Math.Min(size - got, end - start);
            Array.Copy(buffer, start, data, got, part);
            (got, start) = (got + part, start + part);
        }
        return new RemoteMessage(json.TryGetProperty("tipo", out var type) ? type.GetString() ?? "" : "", json, data);
    }

    public async Task SendAsync(JsonObject message, ReadOnlyMemory<byte> data, CancellationToken token)
    {
        if (!data.IsEmpty) message["n"] = data.Length;
        await writing.WaitAsync(token);
        try
        {
            await input.WriteAsync(Encoding.UTF8.GetBytes(message.ToJsonString() + "\n"), token);
            if (!data.IsEmpty) await input.WriteAsync(data, token);
            await input.FlushAsync(token);
        }
        finally { writing.Release(); }
    }

    public async Task SendRawAsync(Func<Stream, Task> write, CancellationToken token)
    {
        await write(input);
        await input.FlushAsync(token);
        process.StandardInput.Close();
    }

    public async Task<int> ExitCodeAsync(TimeSpan wait)
    {
        using var limit = new CancellationTokenSource(wait);
        try { await process.WaitForExitAsync(limit.Token); return process.ExitCode; }
        catch (OperationCanceledException) { return -1; }
    }

    private int closed;

    /// <summary>Pode ser chamado mais de uma vez: quem trata um erro nem sempre sabe se o canal já fechou.</summary>
    public async ValueTask DisposeAsync()
    {
        if (Interlocked.Exchange(ref closed, 1) == 1) return;
        try { process.StandardInput.Close(); } catch (Exception e) when (e is IOException or InvalidOperationException or ObjectDisposedException) { }
        await ExitCodeAsync(TimeSpan.FromSeconds(3));
        RemoteTools.Kill(process);
        process.Dispose();
    }
}
