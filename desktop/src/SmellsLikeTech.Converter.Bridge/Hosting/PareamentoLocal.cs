using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Http;

namespace SmellsLikeTech.Converter.Bridge.Hosting;

public sealed class PareamentoLocal
{
    public const string Cabecalho = "X-SLT-Pareamento";
    private const string Item = "slt.sessaoDoPlugin";
    private readonly byte[] segredo;
    private readonly object trava = new();
    private string? codigoAtual;
    private DateTimeOffset vence;

    public PareamentoLocal(string? arquivo = null)
    {
        if (arquivo is null)
        {
            segredo = RandomNumberGenerator.GetBytes(32);
            return;
        }
        Directory.CreateDirectory(Path.GetDirectoryName(arquivo)!);
        try
        {
            using var saida = new FileStream(arquivo, FileMode.CreateNew, FileAccess.Write, FileShare.None);
            segredo = RandomNumberGenerator.GetBytes(32);
            saida.Write(segredo);
        }
        catch (IOException) when (File.Exists(arquivo))
        {
            segredo = File.ReadAllBytes(arquivo);
            if (segredo.Length != 32) throw new IOException("O segredo de pareamento do plugin está corrompido.");
        }
    }

    public string NovoCodigo()
    {
        lock (trava)
        {
            codigoAtual = Convert.ToHexString(RandomNumberGenerator.GetBytes(16));
            vence = DateTimeOffset.UtcNow.AddMinutes(5);
            return codigoAtual;
        }
    }

    public string? Confirmar(string origem, string? codigo)
    {
        lock (trava)
        {
            if (codigoAtual is null || codigo is null || codigo.Length != 32 || DateTimeOffset.UtcNow >= vence ||
                !Iguais(codigoAtual, codigo)) return null;
            codigoAtual = null;
        }
        var id = Convert.ToHexString(RandomNumberGenerator.GetBytes(16));
        return id + Assinar(origem, id);
    }

    public bool Confere(HttpContext contexto)
    {
        var token = contexto.Request.Headers[Cabecalho].ToString();
        if (token.Length != 96 || !token.All(Uri.IsHexDigit) || !LocalGuard.OrigemAutorizada(contexto)) return false;
        var id = token[..32];
        if (!Iguais(Assinar(contexto.Request.Headers.Origin.ToString(), id), token[32..])) return false;
        contexto.Items[Item] = id;
        return true;
    }

    public static string Sessao(HttpContext contexto) => contexto.Items[Item] as string ?? string.Empty;

    private string Assinar(string origem, string id) =>
        Convert.ToHexString(HMACSHA256.HashData(segredo, Encoding.UTF8.GetBytes(origem + "|" + id)));

    private static bool Iguais(string um, string outro) =>
        CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(um), Encoding.ASCII.GetBytes(outro));
}
