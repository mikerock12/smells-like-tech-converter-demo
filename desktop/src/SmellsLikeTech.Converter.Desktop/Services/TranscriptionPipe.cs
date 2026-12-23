using System.IO.Pipes;
using System.Text;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// O SLT Player aberto sozinho roda em outro processo e não tem motor remoto: a VPS ou o Colab é
/// vigiado pelo aplicativo completo, e a máquina aceita um programa por vez. Por aqui o Player
/// pede a transcrição a ele, recebe o andamento e a legenda pronta. Só o mesmo usuário do Windows
/// consegue conectar, e fechar a conexão cancela o trabalho.
/// </summary>
internal static class TranscriptionPipe
{
    internal const string Name = "SmellsLikeTechConverter.Transcricao.v1";
    private const int MaxLine = 16 * 1024 * 1024;
    private static readonly UTF8Encoding Utf8 = new(false);

    /// <summary>A máquina do cliente vista pelo aplicativo completo. <paramref name="Motor"/> é "VPS" ou "Colab".</summary>
    internal sealed record Machine(string Motor, bool Enabled, bool Configured, bool Connected, string Label);

    internal sealed record Request(string Kind, string Path = "", string Model = "", string Language = "");

    internal sealed record Reply(string Kind, Machine? Machine = null, string? Text = null, double? Percent = null);

    /// <summary>O estado da máquina; null quando o aplicativo completo está fechado.</summary>
    internal static async Task<Machine?> StatusAsync(CancellationToken token, string name = Name)
    {
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
        limit.CancelAfter(TimeSpan.FromSeconds(3));
        try
        {
            Machine? found = null;
            await CallAsync(name, new Request("estado"), reply => found = reply.Machine, limit.Token).ConfigureAwait(false);
            return found;
        }
        catch (Exception e) when (e is IOException or TimeoutException or UnauthorizedAccessException or JsonException) { return null; }
        catch (OperationCanceledException) when (!token.IsCancellationRequested) { return null; }
    }

    /// <summary>Transcreve na máquina do cliente e devolve o SRT. O erro vem com a mensagem do aplicativo.</summary>
    internal static async Task<string> RunAsync(string path, string model, string language, IProgress<(string? Text, double? Percent)> progress,
        CancellationToken token, string name = Name)
    {
        string? srt = null;
        try
        {
            await CallAsync(name, new Request("transcrever", path, model, language), reply =>
            {
                if (reply.Kind == "andamento") progress.Report((reply.Text, reply.Percent));
                else if (reply.Kind == "erro") throw new InvalidOperationException(reply.Text ?? "Não foi possível gerar a legenda automática.");
                else if (reply.Kind == "pronto") srt = reply.Text;
            }, token).ConfigureAwait(false);
        }
        catch (Exception e) when (e is IOException or TimeoutException or UnauthorizedAccessException or JsonException)
        {
            token.ThrowIfCancellationRequested();
            throw new InvalidOperationException("O Smells Like Tech Converter foi fechado durante a transcrição. Abra-o e tente de novo.", e);
        }
        return srt ?? throw new InvalidOperationException("O Smells Like Tech Converter foi fechado durante a transcrição. Abra-o e tente de novo.");
    }

    private static async Task CallAsync(string name, Request request, Action<Reply> receive, CancellationToken token)
    {
        using var pipe = new NamedPipeClientStream(".", name, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
        await pipe.ConnectAsync(TimeSpan.FromSeconds(1), token).ConfigureAwait(false);
        await SendAsync(pipe, request, token).ConfigureAwait(false);
        using var reader = new StreamReader(pipe, Utf8, false, 4096, leaveOpen: true);
        while (await reader.ReadLineAsync(token).ConfigureAwait(false) is { } line)
        {
            if (line.Length > MaxLine) throw new IOException("Resposta grande demais.");
            if (JsonSerializer.Deserialize<Reply>(line) is { } reply) receive(reply);
        }
    }

    private static async Task SendAsync<T>(Stream pipe, T message, CancellationToken token)
    {
        await pipe.WriteAsync(Utf8.GetBytes(JsonSerializer.Serialize(message) + "\n"), token).ConfigureAwait(false);
        await pipe.FlushAsync(token).ConfigureAwait(false);
    }

    /// <summary>Atende os pedidos no aplicativo completo, até <paramref name="stop"/>. O estado responde mesmo com um trabalho rodando.</summary>
    internal static async Task ListenAsync(Func<Machine?> machine, Func<Request, IProgress<(string? Text, double? Percent)>, CancellationToken, Task<string>> transcribe,
        CancellationToken stop, string name = Name)
    {
        while (!stop.IsCancellationRequested)
        {
            NamedPipeServerStream? pipe = null;
            try
            {
                pipe = new NamedPipeServerStream(name, PipeDirection.InOut, 8, PipeTransmissionMode.Byte, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
                await pipe.WaitForConnectionAsync(stop).ConfigureAwait(false);
                _ = AnswerAsync(pipe, machine, transcribe, stop);
            }
            catch (OperationCanceledException) { pipe?.Dispose(); return; }
            catch (UnauthorizedAccessException) { pipe?.Dispose(); return; }
            catch (IOException)
            {
                pipe?.Dispose();
                await Task.Delay(200, CancellationToken.None).ConfigureAwait(false);
            }
        }
    }

    private static async Task AnswerAsync(NamedPipeServerStream pipe, Func<Machine?> machine,
        Func<Request, IProgress<(string? Text, double? Percent)>, CancellationToken, Task<string>> transcribe, CancellationToken stop)
    {
        using var work = CancellationTokenSource.CreateLinkedTokenSource(stop);
        await using var owned = pipe;
        try
        {
            using var reader = new StreamReader(pipe, Utf8, false, 4096, leaveOpen: true);
            var line = await reader.ReadLineAsync(work.Token).AsTask().WaitAsync(TimeSpan.FromSeconds(3), work.Token).ConfigureAwait(false);
            if (line is null || line.Length > 64 * 1024 || JsonSerializer.Deserialize<Request>(line) is not { } request) return;
            if (request.Kind != "transcrever")
            {
                await SendAsync(pipe, new Reply("estado", machine()), work.Token).ConfigureAwait(false);
                return;
            }
            // O Player não manda mais nada: o fim da leitura é ele fechando a conexão.
            var watching = WatchAsync(reader, work);
            using var writing = new SemaphoreSlim(1, 1);
            async Task Send(Reply reply)
            {
                await writing.WaitAsync(work.Token).ConfigureAwait(false);
                try { await SendAsync(pipe, reply, work.Token).ConfigureAwait(false); }
                finally { writing.Release(); }
            }
            Reply end;
            try { end = new Reply("pronto", Text: await transcribe(request, new Relay(p => _ = Quiet(Send(new Reply("andamento", Text: p.Text, Percent: p.Percent)))), work.Token).ConfigureAwait(false)); }
            catch (Exception e) when (e is not OperationCanceledException) { end = new Reply("erro", Text: e.Message); }
            await Send(end).ConfigureAwait(false);
        }
        catch (Exception e) when (e is IOException or OperationCanceledException or JsonException or TimeoutException or ObjectDisposedException) { }
        finally { await work.CancelAsync().ConfigureAwait(false); }
    }

    private static async Task WatchAsync(StreamReader reader, CancellationTokenSource work)
    {
        try { await reader.ReadLineAsync(work.Token).ConfigureAwait(false); }
        catch (Exception e) when (e is IOException or OperationCanceledException or ObjectDisposedException) { }
        try { await work.CancelAsync().ConfigureAwait(false); }
        catch (ObjectDisposedException) { }
    }

    private static async Task Quiet(Task task)
    {
        try { await task.ConfigureAwait(false); }
        catch (Exception e) when (e is IOException or OperationCanceledException or ObjectDisposedException) { }
    }

    /// <summary>Entrega na mesma ordem e na mesma thread, sem o contexto que o Progress captura.</summary>
    private sealed class Relay(Action<(string? Text, double? Percent)> send) : IProgress<(string? Text, double? Percent)>
    {
        public void Report((string? Text, double? Percent) value) => send(value);
    }
}
