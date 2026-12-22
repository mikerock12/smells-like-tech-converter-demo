using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Rascunho de recuperação de um texto aberto no Player.</summary>
public sealed record PlayerTextDraft(string Key, string Name, string Text, DateTimeOffset SavedAt);

/// <summary>
/// Rascunhos de recuperação do editor de texto do Player. Ficam na pasta de dados
/// do aplicativo, nunca no arquivo de origem, e só voltam ao editor quando o
/// usuário escolhe restaurá-los. Cada gravação é atômica (temporário + troca).
/// </summary>
public sealed class PlayerTextDrafts(string directory)
{
    public const int Limit = 20;
    public static readonly TimeSpan MaxAge = TimeSpan.FromDays(30);

    /// <summary>Identifica o arquivo pelo nome, tamanho, data de modificação e codificação escolhida.</summary>
    public static string Key(string name, long size, DateTimeOffset modified, int encoding = 0)
    {
        var data = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new object[] { name, size, modified.ToUnixTimeMilliseconds(), encoding }));
        return Convert.ToHexStringLower(SHA256.HashData(data));
    }

    public void Save(PlayerTextDraft draft)
    {
        Directory.CreateDirectory(directory);
        var target = PathOf(draft.Key);
        var temporary = $"{target}.{Guid.NewGuid():N}.tmp";
        try
        {
            File.WriteAllBytes(temporary, JsonSerializer.SerializeToUtf8Bytes(draft));
            File.Move(temporary, target, overwrite: true);
        }
        finally { File.Delete(temporary); }
        var drafts = All().OrderByDescending(item => item.SavedAt).ToList();
        for (var index = 0; index < drafts.Count; ++index)
        {
            var item = drafts[index];
            if (item.Key != draft.Key && (index >= Limit || draft.SavedAt - item.SavedAt > MaxAge)) Delete(item.Key);
        }
    }

    /// <summary>Devolve o rascunho apenas quando difere do texto aberto e ainda está no prazo.</summary>
    public PlayerTextDraft? Recover(string key, string opened, DateTimeOffset now)
    {
        var draft = Read(PathOf(key));
        if (draft is null) return null;
        if (draft.Text == opened || now - draft.SavedAt > MaxAge) { Delete(key); return null; }
        return draft;
    }

    public void Delete(string key)
    {
        try { File.Delete(PathOf(key)); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    private IEnumerable<PlayerTextDraft> All() => Directory.Exists(directory)
        ? Directory.EnumerateFiles(directory, "*.json").Select(Read).OfType<PlayerTextDraft>()
        : [];

    private string PathOf(string key)
    {
        if (key.Length != 64 || !key.All(Uri.IsHexDigit)) throw new ArgumentException("Chave de rascunho inválida.", nameof(key));
        return Path.Combine(directory, key + ".json");
    }

    private static PlayerTextDraft? Read(string path)
    {
        try
        {
            var draft = JsonSerializer.Deserialize<PlayerTextDraft>(File.ReadAllBytes(path));
            return draft is { Key.Length: 64, Text: not null, Name: not null } && Path.GetFileNameWithoutExtension(path) == draft.Key ? draft : null;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or JsonException) { return null; }
    }
}
