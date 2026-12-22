using System.Text.Json;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Arquivo aberto há pouco no Player: só o caminho e o nome, o arquivo continua onde estava.</summary>
public sealed record PlayerRecent(string Path, string Name, string Kind, DateTimeOffset OpenedAt);

/// <summary>
/// Lista dos últimos arquivos abertos no SLT Player. O Player nunca reabre sozinho o último
/// arquivo: ele começa vazio e mostra esta lista, que o usuário toca para reabrir ou limpa.
/// </summary>
public sealed class PlayerRecents
{
    public const int Limit = 40;
    private const long FileLimit = 512 * 1024;
    private readonly string filePath;
    private readonly object gate = new();

    public PlayerRecents(string rootDirectory)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(rootDirectory);
        filePath = System.IO.Path.Combine(rootDirectory, "recentes.json");
    }

    /// <summary>"audio", "video", "image", "document" ou "text", pela extensão.</summary>
    public static string KindOf(string path) => PlayerFileKinds.KindOf(path);

    public IReadOnlyList<PlayerRecent> List()
    {
        lock (gate)
        {
            try
            {
                var info = new FileInfo(filePath);
                if (!info.Exists || info.Length > FileLimit) return [];
                using var json = JsonDocument.Parse(File.ReadAllBytes(filePath));
                var list = new List<PlayerRecent>();
                foreach (var item in json.RootElement.EnumerateArray())
                {
                    if (list.Count >= Limit) break;
                    var path = item.TryGetProperty("path", out var p) ? p.GetString() : null;
                    if (string.IsNullOrWhiteSpace(path) || !System.IO.Path.IsPathFullyQualified(path)) continue;
                    var name = item.TryGetProperty("name", out var n) ? n.GetString() : null;
                    var opened = item.TryGetProperty("openedAt", out var o) && o.TryGetInt64(out var ms)
                        ? DateTimeOffset.FromUnixTimeMilliseconds(Math.Clamp(ms, 0, 253402300799999)) : DateTimeOffset.UnixEpoch;
                    list.Add(new PlayerRecent(path, string.IsNullOrWhiteSpace(name) ? System.IO.Path.GetFileName(path) : name[..Math.Min(name.Length, 512)],
                        KindOf(path), opened));
                }
                return list;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException or InvalidOperationException)
            {
                return [];
            }
        }
    }

    /// <summary>Põe o arquivo no topo, sem repetir, e corta a lista no limite.</summary>
    public IReadOnlyList<PlayerRecent> Add(string path, DateTimeOffset now)
    {
        if (string.IsNullOrWhiteSpace(path) || !System.IO.Path.IsPathFullyQualified(path)) return List();
        lock (gate)
        {
            var next = new List<PlayerRecent> { new(path, System.IO.Path.GetFileName(path), KindOf(path), now) };
            next.AddRange(List().Where(r => !string.Equals(r.Path, path, StringComparison.OrdinalIgnoreCase)));
            if (next.Count > Limit) next.RemoveRange(Limit, next.Count - Limit);
            Write(next);
            return next;
        }
    }

    public IReadOnlyList<PlayerRecent> Remove(string path)
    {
        lock (gate)
        {
            var next = List().Where(r => !string.Equals(r.Path, path, StringComparison.OrdinalIgnoreCase)).ToList();
            Write(next);
            return next;
        }
    }

    public void Clear()
    {
        lock (gate)
        {
            try { File.Delete(filePath); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
        }
    }

    private void Write(IReadOnlyList<PlayerRecent> list)
    {
        try
        {
            Directory.CreateDirectory(System.IO.Path.GetDirectoryName(filePath)!);
            var bytes = JsonSerializer.SerializeToUtf8Bytes(list.Select(r => new
            {
                path = r.Path,
                name = r.Name,
                openedAt = r.OpenedAt.ToUnixTimeMilliseconds(),
            }));
            var temporary = filePath + ".tmp";
            File.WriteAllBytes(temporary, bytes);
            File.Move(temporary, filePath, overwrite: true);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }
}

/// <summary>
/// Tipo de mídia pela extensão, o mesmo usado nos ícones e nas associações do instalador:
/// música, vídeo, imagem e documento têm cada um o seu ícone do guaxinim.
/// </summary>
public static class PlayerFileKinds
{
    public static readonly string[] Audio = [".mp3", ".m4a", ".aac", ".wav", ".flac", ".ogg", ".oga", ".opus", ".wma", ".aif", ".aiff", ".alac", ".mka", ".ape", ".wv"];
    public static readonly string[] Video = [".mp4", ".m4v", ".mkv", ".webm", ".mov", ".avi", ".wmv", ".mpg", ".mpeg", ".ts", ".m2ts", ".3gp", ".flv", ".ogv"];
    public static readonly string[] Image = [".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".tif", ".tiff", ".heic", ".heif", ".avif", ".jxl", ".svg", ".ico"];
    public static readonly string[] Text = [".txt", ".md", ".csv", ".tsv", ".json", ".xml", ".log", ".ini", ".srt", ".vtt", ".ass", ".yaml", ".yml"];

    public static string KindOf(string path)
    {
        var extension = System.IO.Path.GetExtension(path).ToLowerInvariant();
        if (Audio.Contains(extension)) return "audio";
        if (Video.Contains(extension)) return "video";
        if (Image.Contains(extension)) return "image";
        if (Text.Contains(extension)) return "text";
        return "document";
    }
}
