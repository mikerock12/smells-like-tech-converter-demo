namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// Vez do SLT Cloud entre processos: o Launcher e o SLT Player aberto sozinho podem rodar
/// juntos, mas só um deles faz a sincronização automática de cada vez.
/// </summary>
internal static class CloudSyncTurn
{
    private const string Name = @"Local\SmellsLikeTechConverter.CloudSync.v1";

    public static async Task RunIfFreeAsync(Func<Task> work)
    {
        using var turn = new Semaphore(1, 1, Name);
        if (!turn.WaitOne(0)) return;
        try { await work().ConfigureAwait(false); }
        finally { turn.Release(); }
    }
}
