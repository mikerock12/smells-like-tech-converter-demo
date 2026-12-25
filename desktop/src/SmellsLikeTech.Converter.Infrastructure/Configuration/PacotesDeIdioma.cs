using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Infrastructure.Configuration;

public sealed record IdiomaDisponivel(string Id, string Nome, bool Rtl, int Bytes, string? Sha256);

public sealed class PacotesDeIdioma
{
    private sealed record Catalogo(int Versao, string Base, IdiomaDisponivel[] Idiomas);
    private sealed record Pacote(int Versao, string Idioma, Dictionary<string, string> Mensagens);
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private static readonly Catalogo Indice = JsonSerializer.Deserialize<Catalogo>(
        typeof(PacotesDeIdioma).Assembly.GetManifestResourceStream("Idiomas.Indice.json")!, Json)!;
    private static readonly Lazy<Dictionary<string, Dictionary<string, string>>> MensagensDoPlayer = new(() =>
    {
        using var fonte = typeof(PacotesDeIdioma).Assembly.GetManifestResourceStream("Idiomas.Player.json")!;
        return JsonSerializer.Deserialize<Dictionary<string, Dictionary<string, string>>>(fonte, Json)!;
    });
    private static readonly HttpClient RedePadrao = new() { Timeout = TimeSpan.FromSeconds(30) };
    private static readonly Regex Espacos = new(@"\s+", RegexOptions.Compiled);
    private static readonly Regex Argumento = new(@"\{(\d+)\}", RegexOptions.Compiled);
    private readonly string pasta;
    private readonly string preferencia;
    private readonly HttpClient rede;
    private IReadOnlyDictionary<string, string> mensagens = new Dictionary<string, string>();

    public PacotesDeIdioma(string produto) : this(new DirectoryInfo(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "Smells Like Tech", produto, "Idiomas"))) { }

    internal PacotesDeIdioma(DirectoryInfo raiz, HttpClient? rede = null)
    {
        pasta = Path.Combine(raiz.FullName, $"v{Indice.Versao}");
        preferencia = Path.Combine(raiz.FullName, "idioma.txt");
        this.rede = rede ?? RedePadrao;
        Aplicar(Preferido);
    }

    public static string Base => Indice.Base;
    public static IReadOnlyList<IdiomaDisponivel> Disponiveis => Indice.Idiomas;
    public string Atual { get; private set; } = Base;
    public bool DaDireitaParaEsquerda => Encontrar(Atual).Rtl;

    public string Preferido
    {
        get
        {
            try
            {
                var salvo = File.ReadAllText(preferencia);
                return Disponiveis.Any(i => i.Id == salvo) && Instalado(salvo) ? salvo : Base;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException) { return Base; }
        }
    }

    public string Texto(string original, params object?[] partes)
    {
        var aparado = original.Trim();
        var chave = Espacos.Replace(aparado, " ");
        var frase = mensagens.TryGetValue(chave, out var traduzida) ? original.Replace(aparado, traduzida, StringComparison.Ordinal) : original;
        return partes.Length == 0 ? frase : Argumento.Replace(frase, refArg =>
            int.TryParse(refArg.Groups[1].Value, NumberStyles.None, CultureInfo.InvariantCulture, out var i) && i < partes.Length
                ? Convert.ToString(partes[i], CultureInfo.CurrentCulture) ?? "" : refArg.Value);
    }

    public bool Instalado(string id)
    {
        var idioma = Encontrar(id);
        return id == Base || (idioma.Bytes > 0 && Tamanho(Caminho(id)) == idioma.Bytes);
    }

    public async Task BaixarAsync(string id, CancellationToken parar = default)
    {
        var idioma = Encontrar(id);
        if (id == Base) return;
        if (idioma.Bytes <= 0 || idioma.Sha256 is null) throw new InvalidDataException("Pacote de idioma indisponível.");
        using var resposta = await rede.GetAsync($"https://converter.smellsliketech.com.br/idiomas/v{Indice.Versao}/{id}.json",
            HttpCompletionOption.ResponseHeadersRead, parar).ConfigureAwait(false);
        resposta.EnsureSuccessStatusCode();
        using var fonte = await resposta.Content.ReadAsStreamAsync(parar).ConfigureAwait(false);
        var dados = new byte[idioma.Bytes];
        await fonte.ReadExactlyAsync(dados, parar).ConfigureAwait(false);
        if (await fonte.ReadAsync(new byte[1], parar).ConfigureAwait(false) != 0) throw new InvalidDataException("Pacote de idioma incompatível.");
        _ = Ler(idioma, dados);
        parar.ThrowIfCancellationRequested();
        Gravar(Caminho(id), dados);
    }

    public void Escolher(string id, bool aplicarAgora = false)
    {
        var idioma = Encontrar(id);
        Dictionary<string, string> traducoes = id == Base ? [] : LerLocal(idioma).Mensagens;
        Gravar(preferencia, System.Text.Encoding.UTF8.GetBytes(id));
        if (aplicarAgora)
        {
            mensagens = traducoes;
            Atual = id;
        }
    }

    public void Excluir(string id)
    {
        _ = Encontrar(id);
        if (id == Base) return;
        if (Preferido == id) Escolher(Base);
        File.Delete(Caminho(id));
    }

    private void Aplicar(string id)
    {
        if (id == Base) return;
        try
        {
            mensagens = LerLocal(Encontrar(id)).Mensagens;
            Atual = id;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException or InvalidDataException) { }
    }

    private static IdiomaDisponivel Encontrar(string id) => Indice.Idiomas.First(i => i.Id == id);

    private Pacote LerLocal(IdiomaDisponivel idioma)
    {
        if (idioma.Bytes <= 0) throw new InvalidDataException("Pacote de idioma incompatível.");
        using var fonte = File.OpenRead(Caminho(idioma.Id));
        if (fonte.Length != idioma.Bytes) throw new InvalidDataException("Pacote de idioma incompatível.");
        var bytes = new byte[idioma.Bytes];
        fonte.ReadExactly(bytes);
        return Ler(idioma, bytes);
    }

    private static Pacote Ler(IdiomaDisponivel idioma, byte[] conteudo)
    {
        if (conteudo.Length != idioma.Bytes || !Convert.ToHexString(SHA256.HashData(conteudo)).Equals(idioma.Sha256, StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("Pacote de idioma inválido.");
        var pacote = JsonSerializer.Deserialize<Pacote>(conteudo, Json);
        if (pacote is null || pacote.Versao != Indice.Versao || pacote.Idioma != idioma.Id || pacote.Mensagens is null)
            throw new InvalidDataException("Pacote de idioma incompatível.");
        if (MensagensDoPlayer.Value.TryGetValue(idioma.Id, out var adicionais))
            // Os textos do app são revisados depois do pacote distribuído, então valem sobre ele.
            foreach (var (original, traducao) in adicionais) pacote.Mensagens[original] = traducao;
        return pacote;
    }

    private string Caminho(string id) => Path.Combine(pasta, id + ".json");

    private static long Tamanho(string caminho)
    {
        try { return new FileInfo(caminho).Length; }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { return 0; }
    }

    private static void Gravar(string destino, byte[] dados)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(destino)!);
        var temporario = destino + Guid.NewGuid().ToString("N") + ".partial";
        try
        {
            File.WriteAllBytes(temporario, dados);
            File.Move(temporario, destino, true);
        }
        finally { File.Delete(temporario); }
    }
}
