using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Um modelo de tradução aberto: gera os ids de saída de uma frase já tokenizada.</summary>
public interface IPlayerTranslationModel : IDisposable
{
    int[] Generate(int[] ids, CancellationToken token);
}

/// <summary>
/// Tradução local de legendas para português (P08.5) com os modelos OPUS-MT, igual ao site e ao
/// Android: o núcleo Rust (operações 17 e 18) divide as falas em frases, tokeniza e remonta; o
/// modelo ONNX (aberto por quem chama, no projeto que tem o ONNX Runtime) gera os ids. Os tempos
/// não mudam e o texto não sai do computador. Sem inglês na origem, passa pelo inglês (pivô).
/// </summary>
public sealed class PlayerTranslation(string folder, HttpClient http, Func<PlayerTranslation.Model, string, IPlayerTranslationModel> open)
{
    private const uint EncodeOp = 17, DecodeOp = 18;
    private static readonly SemaphoreSlim Downloads = new(1, 1);

    public sealed record FileEntry(string Name, long Bytes, string Sha256);
    public sealed record Model(string Key, string Id, int Start, int End, int Padding, FileEntry Encoder, FileEntry Decoder, FileEntry Tokenizer)
    {
        public IEnumerable<FileEntry> Files => [Encoder, Decoder, Tokenizer];
    }
    public readonly record struct Progress(int Done, int Total, int Step, int Steps);

    public static readonly string Address;
    public static readonly IReadOnlyDictionary<string, Model> Models;

    static PlayerTranslation()
    {
        using var stream = typeof(PlayerTranslation).Assembly.GetManifestResourceStream("player-traducao-modelos.json")!;
        using var document = JsonDocument.Parse(stream);
        Address = document.RootElement.GetProperty("endereco").GetString()!;
        var models = new Dictionary<string, Model>();
        foreach (var entry in document.RootElement.GetProperty("modelos").EnumerateObject())
        {
            var files = entry.Value.GetProperty("arquivos");
            FileEntry Read(string name)
            {
                var file = files.GetProperty(name);
                return new(file.GetProperty("nome").GetString()!, file.GetProperty("bytes").GetInt64(), file.GetProperty("sha256").GetString()!);
            }
            models[entry.Name] = new Model(entry.Name, entry.Value.GetProperty("id").GetString()!, entry.Value.GetProperty("inicio").GetInt32(),
                entry.Value.GetProperty("fim").GetInt32(), entry.Value.GetProperty("vazio").GetInt32(), Read("encoder"), Read("decoder"), Read("tokenizer"));
        }
        Models = models;
    }

    /// <summary>Modelos usados a partir do idioma da legenda, na ordem.</summary>
    public static IReadOnlyList<Model> Steps(bool english) => english ? [Models["en-pt"]] : [Models["mul-en"], Models["en-pt"]];
    public static long DownloadBytes(bool english) => Steps(english).SelectMany(model => model.Files).Sum(file => file.Bytes);

    public string PathOf(FileEntry file) => Path.Combine(folder, file.Name);
    public bool IsInstalled(bool english) =>
        Steps(english).SelectMany(model => model.Files).All(file => new FileInfo(PathOf(file)) is { Exists: true } info && info.Length == file.Bytes);

    /// <summary>Baixa o que faltar, conferindo tamanho e SHA-256 antes de guardar cada arquivo.</summary>
    public async Task DownloadAsync(bool english, IProgress<double>? progress, CancellationToken token)
    {
        var files = Steps(english).SelectMany(model => model.Files).ToList();
        var total = files.Sum(file => file.Bytes);
        long done = 0;
        await Downloads.WaitAsync(token);
        try
        {
            Directory.CreateDirectory(folder);
            foreach (var file in files)
            {
                var path = PathOf(file);
                if (new FileInfo(path) is { Exists: true } info && info.Length == file.Bytes) { done += file.Bytes; continue; }
                var temp = path + $".{Guid.NewGuid():N}.baixando";
                try
                {
                    using var response = await http.GetAsync(Address + file.Name, HttpCompletionOption.ResponseHeadersRead, token);
                    if (!response.IsSuccessStatusCode)
                        throw new ConversionException("model_download", "Não foi possível baixar o tradutor. Confira a conexão e tente de novo.");
                    using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
                    await using (var input = await response.Content.ReadAsStreamAsync(token))
                    await using (var output = File.Create(temp))
                    {
                        var buffer = new byte[1 << 16];
                        long received = 0;
                        int read;
                        while ((read = await input.ReadAsync(buffer, token)) > 0)
                        {
                            received += read;
                            if (received > file.Bytes) throw new ConversionException("model_mismatch", "O tradutor baixado é maior que o esperado.");
                            await output.WriteAsync(buffer.AsMemory(0, read), token);
                            hash.AppendData(buffer, 0, read);
                            progress?.Report((done + received) / (double)total);
                        }
                        if (received != file.Bytes || Convert.ToHexStringLower(hash.GetHashAndReset()) != file.Sha256)
                            throw new ConversionException("model_mismatch", "O tradutor baixado não confere e foi descartado.");
                    }
                    File.Move(temp, path, overwrite: true);
                }
                finally
                {
                    if (File.Exists(temp)) File.Delete(temp);
                }
                done += file.Bytes;
            }
            progress?.Report(1);
        }
        finally { Downloads.Release(); }
    }

    public void Remove()
    {
        foreach (var file in Models.Values.SelectMany(model => model.Files))
        {
            if (File.Exists(PathOf(file))) File.Delete(PathOf(file));
        }
    }

    /// <summary>Traduz o texto das falas e devolve falas novas com os mesmos tempos.</summary>
    public IReadOnlyList<SubtitleCue> Translate(IReadOnlyList<SubtitleCue> cues, bool english, IProgress<Progress>? progress, CancellationToken token)
    {
        var steps = Steps(english);
        var texts = cues.Select(cue => cue.Text).ToList();
        for (var step = 0; step < steps.Count; step++)
        {
            var model = steps[step];
            var tokenizer = File.ReadAllBytes(PathOf(model.Tokenizer));
            texts = Run(tokenizer, texts, (sentences, report) =>
            {
                using var opened = open(model, folder);
                var generated = new List<int[]>(sentences.Count);
                for (var index = 0; index < sentences.Count; index++)
                {
                    token.ThrowIfCancellationRequested();
                    generated.Add(sentences[index].Length == 0 ? [] : opened.Generate(sentences[index], token));
                    report(index + 1);
                }
                return generated;
            }, done => progress?.Report(new Progress(done.Done, done.Total, step, steps.Count))).ToList();
        }
        return cues.Select((cue, index) => cue with { Text = texts[index] }).ToList();
    }

    /// <summary>Prepara as falas, gera cada frase e remonta; separado para testar sem o modelo.</summary>
    public static IReadOnlyList<string> Run(byte[] tokenizer, IReadOnlyList<string> texts,
        Func<IReadOnlyList<int[]>, Action<int>, IReadOnlyList<int[]>> generate, Action<(int Done, int Total)>? progress = null)
    {
        var packed = Pack(texts);
        var sentences = Sentences(PlayerTextTools.RunBytes(EncodeOp, tokenizer, packed));
        var generated = generate(sentences, done => progress?.Invoke((done, sentences.Count)));
        var output = PlayerTextTools.RunBytes(DecodeOp, tokenizer, PackGenerated(packed, generated));
        if (output.Length == 0 || output[0] != PlayerTextTools.Ok)
            throw new ConversionException("translation_failed", "A tradução não pôde ser remontada.");
        var reader = new PlayerTextTools.Reader(output);
        var count = reader.U32();
        var result = new List<string>(count);
        for (var index = 0; index < count; index++) result.Add(reader.Text());
        if (result.Count != texts.Count) throw new ConversionException("translation_failed", "A tradução não pôde ser remontada.");
        return result;
    }

    /// <summary>Busca gulosa: o maior logit a cada passo, nunca o token de preenchimento.</summary>
    public static int Pick(ReadOnlySpan<float> logits, int padding)
    {
        var best = -1;
        var score = float.NegativeInfinity;
        for (var index = 0; index < logits.Length; index++)
        {
            if (index != padding && logits[index] > score) { score = logits[index]; best = index; }
        }
        return best;
    }

    public static int Limit(int inputLength) => Math.Min(256, inputLength * 3 + 10);

    private static byte[] Pack(IReadOnlyList<string> texts)
    {
        using var stream = new MemoryStream();
        Span<byte> number = stackalloc byte[4];
        BinaryPrimitives.WriteUInt32LittleEndian(number, (uint)texts.Count);
        stream.Write(number);
        foreach (var text in texts)
        {
            var bytes = Encoding.UTF8.GetBytes(text.Normalize(NormalizationForm.FormKC));
            BinaryPrimitives.WriteUInt32LittleEndian(number, (uint)bytes.Length);
            stream.Write(number);
            stream.Write(bytes);
        }
        return stream.ToArray();
    }

    private static List<int[]> Sentences(byte[] output)
    {
        if (output.Length == 0 || output[0] != PlayerTextTools.Ok)
            throw new ConversionException("translation_failed", "A legenda não pôde ser preparada para a tradução.");
        var reader = new PlayerTextTools.Reader(output);
        var count = reader.U32();
        var sentences = new List<int[]>(count);
        for (var index = 0; index < count; index++)
        {
            var ids = new int[reader.U32()];
            for (var at = 0; at < ids.Length; at++) ids[at] = reader.U32();
            sentences.Add(ids);
        }
        return sentences;
    }

    private static byte[] PackGenerated(byte[] packed, IReadOnlyList<int[]> generated)
    {
        using var stream = new MemoryStream();
        stream.Write(packed);
        Span<byte> number = stackalloc byte[4];
        BinaryPrimitives.WriteUInt32LittleEndian(number, (uint)generated.Count);
        stream.Write(number);
        foreach (var ids in generated)
        {
            BinaryPrimitives.WriteUInt32LittleEndian(number, (uint)ids.Length);
            stream.Write(number);
            foreach (var id in ids)
            {
                BinaryPrimitives.WriteUInt32LittleEndian(number, (uint)id);
                stream.Write(number);
            }
        }
        return stream.ToArray();
    }
}
