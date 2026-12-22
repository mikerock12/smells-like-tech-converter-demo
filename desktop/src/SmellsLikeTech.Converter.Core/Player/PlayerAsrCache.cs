using System.Security.Cryptography;
using System.Text;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>
/// Cache da legenda automática do Player. O Whisper do Converter transcreve no computador
/// e a legenda fica guardada pela impressão digital do arquivo, do modelo e do idioma; abrir
/// o mesmo vídeo de novo carrega a legenda pronta. A chave é a mesma da web e do Android
/// (<c>fixtures/player/asr/impressao.json</c>). O original nunca é alterado.
/// </summary>
public sealed class PlayerAsrCache(string directory)
{
    public const int Limit = 64;
    private const int Edge = 1 << 20;

    /// <summary>
    /// SHA-256 de "slt-player-asr-v1", tamanho, modelo e idioma, seguidos do primeiro e do
    /// último MiB do arquivo (sem sobrepor).
    /// </summary>
    public static string Fingerprint(Stream stream, long size, string model, string language)
    {
        using var sha = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        sha.AppendData(Encoding.UTF8.GetBytes($"slt-player-asr-v1\n{size}\n{model}\n{language}\n"));
        var head = (int)Math.Min(size, Edge);
        sha.AppendData(ReadExactly(stream, head));
        var tail = (int)Math.Min(size - head, Edge);
        if (tail > 0)
        {
            if (stream.CanSeek) stream.Seek(size - tail, SeekOrigin.Begin);
            else for (var skip = size - head - tail; skip > 0; skip--) if (stream.ReadByte() < 0) throw new EndOfStreamException();
            sha.AppendData(ReadExactly(stream, tail));
        }
        return Convert.ToHexStringLower(sha.GetHashAndReset());
    }

    public static string Fingerprint(string path, string model, string language)
    {
        using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
        return Fingerprint(stream, stream.Length, model, language);
    }

    private static byte[] ReadExactly(Stream stream, int count)
    {
        var bytes = new byte[count];
        stream.ReadExactly(bytes);
        return bytes;
    }

    private string PathOf(string key) =>
        key.Length == 64 && key.All(char.IsAsciiHexDigitLower)
            ? Path.Combine(directory, key + ".srt")
            : throw new ArgumentException("Chave inválida para a legenda automática.", nameof(key));

    /// <summary>Legenda já transcrita para esta chave, se houver.</summary>
    public string? Find(string key)
    {
        var path = PathOf(key);
        if (!File.Exists(path)) return null;
        File.SetLastWriteTimeUtc(path, DateTime.UtcNow);
        return File.ReadAllText(path, Encoding.UTF8);
    }

    /// <summary>Grava a legenda (temporário + troca) e mantém só as 64 usadas mais recentemente.</summary>
    public void Store(string key, string srt)
    {
        Directory.CreateDirectory(directory);
        var path = PathOf(key);
        var temporary = path + ".parcial";
        File.WriteAllText(temporary, srt, new UTF8Encoding(false));
        File.Move(temporary, path, overwrite: true);
        foreach (var old in new DirectoryInfo(directory).GetFiles("*.srt").OrderByDescending(file => file.LastWriteTimeUtc).Skip(Limit))
        {
            old.Delete();
        }
    }
}
