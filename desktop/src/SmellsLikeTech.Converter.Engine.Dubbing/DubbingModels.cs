using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Dubbing;

namespace SmellsLikeTech.Converter.Engine.Dubbing;

/// <summary>Os modelos da dublagem no disco: baixa sob demanda, retoma de onde parou e confere o SHA-256.</summary>
public sealed class DubbingModels(string folder, Func<HttpClient> http)
{
    private static readonly SemaphoreSlim Gate = new(1);

    public string PathOf(string key) => Path.Combine(folder, DubbingCatalog.Default.Files[key].Name);

    private string PathOf(DubbingFile file) => Path.Combine(folder, file.Name);

    private static string Mark(string path, DubbingFile file) => $"{file.Sha256} {new FileInfo(path).LastWriteTimeUtc.Ticks}";

    /// <summary>Presente e já conferido (a anotação evita reler gigabytes a cada dublagem).</summary>
    public bool Ready(DubbingFile file)
    {
        var path = PathOf(file);
        return File.Exists(path) && new FileInfo(path).Length == file.Bytes && File.Exists(path + ".ok") && File.ReadAllText(path + ".ok") == Mark(path, file);
    }

    public long Missing(IEnumerable<DubbingFile> files) => files.Where(f => !Ready(f) && !(File.Exists(PathOf(f)) && new FileInfo(PathOf(f)).Length == f.Bytes))
        .Sum(f => f.Bytes - (File.Exists(PathOf(f) + ".parcial") ? new FileInfo(PathOf(f) + ".parcial").Length : 0));

    public async Task EnsureAsync(IReadOnlyList<DubbingFile> files, IProgress<(long Done, long Total)>? progress, CancellationToken token)
    {
        await Gate.WaitAsync(token);
        try
        {
            var missing = files.Where(f => !Ready(f)).ToList();
            if (missing.Count == 0) return;
            Directory.CreateDirectory(folder);
            long total = missing.Sum(f => f.Bytes), before = 0;
            var drive = new DriveInfo(Path.GetPathRoot(Path.GetFullPath(folder))!);
            if (drive.AvailableFreeSpace < Missing(missing) + (512L << 20))
                throw new ConversionException("disk_full", $"Os modelos da dublagem precisam de {Missing(missing) / 1e9 + 0.5:0.0} GB livres no disco {drive.Name}.");
            foreach (var file in missing)
            {
                var path = PathOf(file);
                if (!File.Exists(path) || new FileInfo(path).Length != file.Bytes) await DownloadAsync(file, path + ".parcial", before, total, progress, token);
                else File.Move(path, path + ".parcial", overwrite: true);
                string hash;
                await using (var input = File.OpenRead(path + ".parcial")) hash = Convert.ToHexStringLower(await SHA256.HashDataAsync(input, token));
                if (hash != file.Sha256)
                {
                    File.Delete(path + ".parcial");
                    throw new ConversionException("model_mismatch", "Um modelo da dublagem não confere e foi descartado. Tente de novo.");
                }
                File.Move(path + ".parcial", path, overwrite: true);
                await File.WriteAllTextAsync(path + ".ok", Mark(path, file), token);
                before += file.Bytes;
                progress?.Report((before, total));
            }
        }
        finally { Gate.Release(); }
    }

    private async Task DownloadAsync(DubbingFile file, string partial, long before, long total, IProgress<(long, long)>? progress, CancellationToken token)
    {
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                var have = File.Exists(partial) ? new FileInfo(partial).Length : 0;
                if (have > file.Bytes) { File.Delete(partial); have = 0; }
                if (have == file.Bytes) return;
                using var request = new HttpRequestMessage(HttpMethod.Get, DubbingCatalog.Default.UrlOf(file));
                if (have > 0) request.Headers.Range = new RangeHeaderValue(have, null);
                using var response = await http().SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token);
                response.EnsureSuccessStatusCode();
                if (response.StatusCode != HttpStatusCode.PartialContent) have = 0;
                await using var input = await response.Content.ReadAsStreamAsync(token);
                await using var output = new FileStream(partial, have > 0 ? FileMode.Append : FileMode.Create, FileAccess.Write);
                var buffer = new byte[1 << 18];
                int read;
                while ((read = await input.ReadAsync(buffer, token)) > 0)
                {
                    have += read;
                    if (have > file.Bytes) throw new ConversionException("model_mismatch", "O modelo baixado é maior que o esperado.");
                    await output.WriteAsync(buffer.AsMemory(0, read), token);
                    progress?.Report((before + have, total));
                }
                if (have == file.Bytes) return;
                throw new IOException("Download interrompido.");
            }
            catch (Exception e) when (e is HttpRequestException or IOException && !token.IsCancellationRequested)
            {
                if (attempt >= 5) throw new ConversionException("model_download", "Não foi possível baixar os modelos da dublagem. Confira a internet e tente de novo: o que já baixou fica guardado.", e);
                await Task.Delay(TimeSpan.FromSeconds(2 * (attempt + 1)), token);
            }
        }
    }

    /// <summary>Apaga os arquivos que só este modelo usa.</summary>
    public async Task DeleteAsync(DubbingModel model, CancellationToken token)
    {
        await Gate.WaitAsync(token);
        try
        {
            foreach (var key in (model.Files ?? []).Concat(model.Voices?.Values.SelectMany(v => v.Files) ?? []))
                foreach (var suffix in new[] { "", ".ok", ".parcial" }) File.Delete(PathOf(key) + suffix);
        }
        finally { Gate.Release(); }
    }
}
