using System.Collections.Concurrent;
using System.Security.Cryptography;

namespace SmellsLikeTech.Converter.Bridge.Hosting;

/// <summary>
/// Os arquivos do disco que o usuario escolheu pelo seletor do Windows, e so eles.
///
/// O site nunca consegue apontar um caminho qualquer desta maquina: /v1/trabalhos/caminho
/// so aceita uma ficha emitida por /v1/escolher (ou o caminho exato que o seletor
/// devolveu, para o site antigo). Assim, mesmo um script malicioso rodando numa origem
/// autorizada nao alcanca C:\Windows\win.ini nem os documentos que a pessoa nao abriu.
/// </summary>
public sealed class EscolhasDoUsuario(TimeProvider? relogio = null)
{
    /// <summary>Quanto tempo a escolha vale. Renovada a cada uso, para lotes demorados.</summary>
    public static readonly TimeSpan Validade = TimeSpan.FromHours(1);

    private readonly TimeProvider tempo = relogio ?? TimeProvider.System;
    private readonly ConcurrentDictionary<string, Escolha> porFicha = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<Guid, string> chaves = new();

    private sealed class Escolha(string caminho, string sessao, DateTimeOffset vence)
    {
        public string Sessao { get; } = sessao;
        public string Caminho { get; } = caminho;
        public DateTimeOffset Vence { get; set; } = vence;
    }

    /// <summary>Registra o arquivo que o seletor devolveu e emite a ficha dele.</summary>
    public string Registrar(string caminho, string sessao = "")
    {
        Limpar();
        var completo = Path.GetFullPath(caminho);
        var ficha = NovoSegredo();
        porFicha[ficha] = new Escolha(completo, sessao, tempo.GetUtcNow() + Validade);
        return ficha;
    }

    /// <summary>Caminho de uma ficha ainda valida, ou nulo.</summary>
    public string? PorFicha(string? ficha, string sessao = "")
    {
        if (string.IsNullOrEmpty(ficha) || !porFicha.TryGetValue(ficha, out var escolha)) return null;
        return escolha.Sessao == sessao && Renovar(escolha) ? escolha.Caminho : null;
    }

    /// <summary>Aceita o caminho cru so se for, exatamente, um que o usuario escolheu e ainda vale.</summary>
    public string? PorCaminho(string? caminho, string sessao = "")
    {
        if (string.IsNullOrWhiteSpace(caminho)) return null;
        string completo;
        try { completo = Path.GetFullPath(caminho); }
        catch (Exception e) when (e is ArgumentException or NotSupportedException or PathTooLongException) { return null; }
        foreach (var escolha in porFicha.Values)
        {
            if (escolha.Sessao == sessao && string.Equals(escolha.Caminho, completo, StringComparison.OrdinalIgnoreCase) && Renovar(escolha))
                return escolha.Caminho;
        }
        return null;
    }

    /// <summary>Chave de download de um trabalho, criada na primeira consulta.</summary>
    public string ChaveDoTrabalho(Guid id) => chaves.GetOrAdd(id, _ => NovoSegredo());

    public bool ChaveConfere(Guid id, string? chave) =>
        !string.IsNullOrEmpty(chave) && chaves.TryGetValue(id, out var esperada)
        && CryptographicOperations.FixedTimeEquals(
            System.Text.Encoding.ASCII.GetBytes(esperada), System.Text.Encoding.ASCII.GetBytes(chave));

    private bool Renovar(Escolha escolha)
    {
        var agora = tempo.GetUtcNow();
        if (escolha.Vence <= agora) return false;
        escolha.Vence = agora + Validade;
        return true;
    }

    private void Limpar()
    {
        var agora = tempo.GetUtcNow();
        foreach (var (ficha, escolha) in porFicha)
        {
            if (escolha.Vence <= agora) porFicha.TryRemove(ficha, out _);
        }
    }

    private static string NovoSegredo() =>
        Convert.ToBase64String(RandomNumberGenerator.GetBytes(18)).Replace('+', '-').Replace('/', '_');
}
