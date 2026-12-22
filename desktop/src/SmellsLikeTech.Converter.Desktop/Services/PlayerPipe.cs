using System.Buffers.Binary;
using System.IO.Pipes;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal static class PlayerPipe
{
    // CurrentUserOnly checks the SID in both directions. Group policy may also
    // prevent a non-elevated caller from reaching an elevated instance.
    private const int Limit = 64 * 1024;
    /// <summary>Launcher: o aplicativo completo, com a abertura, a fila e o SLT Cloud.</summary>
    internal const string LauncherName = "SmellsLikeTechConverter.Player.v1";
    /// <summary>SLT Player aberto sozinho, em processo e janela próprios.</summary>
    internal const string PlayerName = "SmellsLikeTechConverter.SltPlayer.v1";

    internal static async Task<bool> TryForwardAsync(string name, LaunchRequest request)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(request.ToArguments());
        if (bytes.Length > Limit) return false;
        using var connection = new NamedPipeClientStream(".", name, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
        using var deadline = new CancellationTokenSource(TimeSpan.FromMilliseconds(500));
        try
        {
            await connection.ConnectAsync(deadline.Token);
            var header = new byte[4];
            BinaryPrimitives.WriteInt32LittleEndian(header, bytes.Length);
            await connection.WriteAsync(header, deadline.Token);
            await connection.WriteAsync(bytes, deadline.Token);
            await connection.ReadExactlyAsync(header.AsMemory(0, 1), deadline.Token);
            return header[0] == 1;
        }
        catch (Exception e) when (e is IOException or OperationCanceledException or UnauthorizedAccessException or TimeoutException) { return false; }
    }

    internal static async Task ListenAsync(string name, Func<LaunchRequest, bool> receive, CancellationToken stop)
    {
        while (!stop.IsCancellationRequested)
        {
            try
            {
                using var connection = new NamedPipeServerStream(name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte,
                    PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
                await connection.WaitForConnectionAsync(stop).ConfigureAwait(false);
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(stop);
                deadline.CancelAfter(TimeSpan.FromSeconds(2));
                var header = new byte[4];
                await connection.ReadExactlyAsync(header, deadline.Token).ConfigureAwait(false);
                var size = BinaryPrimitives.ReadInt32LittleEndian(header);
                if (size is < 2 or > Limit) continue;
                var bytes = new byte[size];
                await connection.ReadExactlyAsync(bytes, deadline.Token).ConfigureAwait(false);
                var arguments = JsonSerializer.Deserialize<string[]>(bytes);
                if (arguments is null || arguments.Length is < 1 or > 40 || arguments.Any(string.IsNullOrEmpty)) continue;
                if (LaunchRequest.Parse(arguments) is { } request && receive(request)) await connection.WriteAsync(new byte[] { 1 }, deadline.Token).ConfigureAwait(false);
            }
            catch (OperationCanceledException) when (stop.IsCancellationRequested) { return; }
            catch (UnauthorizedAccessException) { return; }
            catch (Exception e) when (e is IOException or JsonException or OperationCanceledException)
            {
                if (stop.IsCancellationRequested) return;
                await Task.Delay(100).ConfigureAwait(false);
            }
        }
    }
}
