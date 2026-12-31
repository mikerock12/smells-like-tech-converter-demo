using System.IO.Compression;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Dubbing;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using SmellsLikeTech.Converter.Engine.Music;
using SmellsLikeTech.Converter.Engine.Speech;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using SmellsLikeTech.Converter.Infrastructure.Remote;

namespace SmellsLikeTech.Converter.Engine.Dubbing;

/// <summary>
/// Dublagem: separa a voz, entende as falas e quem fala, traduz, cria as vozes no outro idioma e
/// mistura sobre a música e os efeitos originais. Cada etapa pronta fica guardada numa pasta do
/// vídeo: cancelar, fechar o aplicativo ou uma queda não perde o que já foi feito.
/// </summary>
public sealed partial class DubbingEngine(
    Func<FfmpegOptions> options,
    ProcessRunner runner,
    FfprobeInspector inspector,
    MusicTools music,
    WhisperTranscriptionEngine transcriber,
    WhisperModelCatalog whisper,
    WhisperModelInstaller whisperInstaller,
    PlayerSavedSubtitles saved,
    string root,
    string modelsRoot,
    Func<HttpClient> http,
    IConverterLog log,
    IRemoteMotor? remote = null) : IConversionEngine
{
    private const int Rate = 44100;
    private static readonly SemaphoreSlim OneAtATime = new(1);
    private readonly string folder = Path.Combine(root, "dublagem");

    public DubbingModels Models { get; } = new(Path.Combine(modelsRoot, "dublagem"), http);

    public string Name => "Dublagem";

    public bool CanExecute(string operation) => operation == OperationIds.VideoDub;

    /// <summary>O que a tela mostra antes de começar: quanto baixar, a memória e o tempo.</summary>
    public (long Download, int MemoryMb, TimeSpan Time) Requirements(DubbingOptions choice, double seconds)
    {
        var model = DubbingCatalog.Default.Model(choice.Model)!;
        return (model.Id == Singing ? SingingDownload(choice) : Models.Missing(DubbingCatalog.Default.Required(model, choice.Language, choice.Remote)), choice.Remote ? 1500 : model.MemoryMb,
            new DubbingClock(folder, choice.Remote).Estimate(seconds, model.Id));
    }

    private sealed class State
    {
        [JsonPropertyName("falas")] public List<DubbingLine>? Lines { get; set; }
        [JsonPropertyName("volumes")] public List<float>? Levels { get; set; }
        [JsonPropertyName("elenco")] public DubbingCast? Cast { get; set; }
        [JsonPropertyName("textos")] public List<string?> Texts { get; set; } = [];
        [JsonPropertyName("tomadas")] public List<double> Takes { get; set; } = [];
        [JsonPropertyName("tentativas")] public List<int>? Tries { get; set; }
        [JsonPropertyName("notas")] public List<double>? Scores { get; set; }
        /// <summary>Clareza e semelhança com a pessoa, juntas: decide qual tomada fica.</summary>
        [JsonPropertyName("escolhas")] public List<double>? Choices { get; set; }
        /// <summary>Tomadas geradas que ainda não foram ouvidas (segundos).</summary>
        [JsonPropertyName("esperando")] public List<double>? Waiting { get; set; }
        /// <summary>Duração natural de cada uma delas sobre a da voz original.</summary>
        [JsonPropertyName("razoes")] public List<double>? Ratios { get; set; }
        /// <summary>As frases traduzidas. Com elas, <see cref="Lines"/> já são as partes que as vozes dizem.</summary>
        [JsonPropertyName("legendas")] public List<DubbingLine>? Subtitles { get; set; }
        /// <summary>A letra traduzida de uma música cantada.</summary>
        [JsonPropertyName("letra")] public string? Lyrics { get; set; }
    }

    public async Task<EngineResult> ExecuteAsync(EngineContext context, CancellationToken cancellationToken)
    {
        if (context.Job.Options is not DubbingOptions choice || context.Job.InputPath is not { } input)
            throw new ConversionException("operation_not_available", "Opções inválidas para a dublagem.");
        choice.Validate();
        var model = DubbingCatalog.Default.Model(choice.Model)!;
        if (choice.Remote && remote is not { Enabled: true })
            throw new ConversionException("remote_missing", "Conecte uma VPS ou o Colab em Configurações → Motor remoto.");
        if (model.Id == Singing && !choice.Remote && !LocalSinger.Fits)
            throw new ConversionException("remote_missing", "A música cantada precisa de uma placa NVIDIA com 12 GB de memória neste computador, ou da sua VPS ou do Colab (Configurações → Motor remoto).");
        if (!choice.Remote && !LlamaServer.Available)
            throw new ConversionException("dubbing_engine_missing", "O motor de dublagem não veio nesta instalação. Reinstale o aplicativo completo.");

        var info = context.Job.Input ?? await inspector.InspectAsync(input, cancellationToken);
        if (!info.HasAudio) throw new ConversionException("audio_stream_not_found", "Este arquivo não tem som para dublar.");
        if (!choice.AudioOnly && !info.HasVideo) throw new ConversionException("video_stream_not_found", "Este arquivo só tem áudio. Escolha M4A, MP3 ou WAV na saída.");
        var seconds = info.Duration?.TotalSeconds ?? 0;
        var singing = model.Id == Singing;
        if (singing && seconds is < MinSong or > MaxSong) throw new ConversionException("invalid_options", "A versão cantada aceita músicas de 10 segundos a 6 minutos.");

        var own = SavedCues(input);
        var clock = new DubbingClock(folder, choice.Remote, context.Progress);
        clock.Plan("espera", 0.5);
        clock.Begin("espera");
        clock.Report(0, "Esperando outra dublagem terminar");
        await OneAtATime.WaitAsync(cancellationToken);
        try
        {
            CleanOld();
            var key = PlayerAsrCache.Fingerprint(input, $"dublagem-6:{model.Id}:{choice.SpeechModel}:{choice.People}:{choice.Remote}:{Digest(own)}{(singing ? $":{choice.Lyrics}:{choice.Style}" : "")}", $"{choice.SourceLanguage}>{choice.Language}");
            var work = Path.Combine(folder, "trabalhos", key);
            Directory.CreateDirectory(work);
            Directory.SetLastWriteTimeUtc(work, DateTime.UtcNow);
            var statePath = Path.Combine(work, "trabalho.json");
            var state = Load(statePath);

            IReadOnlyList<DubbingFile> files = !singing ? DubbingCatalog.Default.Required(model, choice.Language, choice.Remote)
                : choice.Remote || choice.Lyrics.Trim().Length > 0 ? [] : [DubbingCatalog.Default.Files["traducao"]];
            var missing = Models.Missing(files);
            var speechInstalled = choice.Remote || singing && choice.Lyrics.Trim().Length > 0 || own is not null || whisper.ListModels().Any(m => m.IsInstalled);
            var listening = speechInstalled ? 0 : whisper.Descriptor(choice.SpeechModel)?.ApproximateBytes ?? 0;
            var share = missing + listening == 0 ? 1 : missing / (double)(missing + listening);
            clock.Plan("modelos", (missing + listening) / 6e6);
            clock.Plan("separacao", File.Exists(Path.Combine(work, "voz.wav")) ? 0.5 : seconds * clock.Pace("separacao") + 5);
            clock.Plan("escuta", state.Lines is null && own is null ? seconds * clock.Pace("escuta") + 5 : 0.5);
            clock.Plan("traducao", seconds * 0.15 * clock.Pace("traducao") + 8);
            clock.Plan("vozes", singing ? seconds * clock.Pace(model.Id) + 150 : seconds * 0.6 * clock.Pace(model.Id) + 5);
            clock.Plan("mistura", seconds * clock.Pace("mistura") + 2);

            clock.Begin("modelos");
            clock.Report(0, "Conferindo os modelos da dublagem");
            await Models.EnsureAsync(files, clock.Follow<(long Done, long Total)>(p =>
                (p.Done / (double)p.Total * share, $"Baixando os modelos, só na primeira vez ({p.Done / 1e6:0} de {p.Total / 1e6:0} MB)")), cancellationToken);
            if (!speechInstalled)
                await whisperInstaller.InstallAsync(choice.SpeechModel, clock.Follow<double>(f => (share + (1 - share) * f, "Baixando o modelo que entende as falas, só na primeira vez")), cancellationToken);

            if (singing)
            {
                foreach (var stage in new[] { "separacao", "escuta", "traducao" }.Where(_ => choice.Lyrics.Trim().Length > 0)) clock.Plan(stage, 0.5);
                var (song, lyrics) = await SingAsync(context, choice, model, own, input, work, seconds, state, statePath, clock, cancellationToken);
                var version = await FinishAsync(context, choice with { Subtitles = false }, info, input, work, state, clock, cancellationToken, song);
                // A letra vai junto: dá para corrigir um verso e refazer com ela.
                var text = Path.ChangeExtension(version, ".letra.txt");
                await File.WriteAllTextAsync(text, lyrics + "\n", new UTF8Encoding(false), cancellationToken);
                log.Write(LogChannel.Speech, $"{context.Job.Id:N} · versão cantada concluída · {(choice.Remote ? remote!.Name : "neste computador")}");
                try { Directory.Delete(work, true); } catch (IOException) { }
                return new EngineResult([version, text], $"Música cantada (experimental) · {model.Technical}{(choice.Remote ? $" · {remote!.Name}" : "")} · voz e instrumentos criados por IA");
            }

            await SeparateAsync(context, choice, model, input, work, seconds, clock, cancellationToken);
            await ListenAsync(context, choice, own, work, state, statePath, clock, cancellationToken);
            await CastAsync(choice, model, work, state, statePath, clock, cancellationToken);
            var spoken = state.Lines!.Sum(l => l.Seconds);
            clock.Plan("traducao", state.Texts.Count(t => t is null) * clock.Pace("traducao") + 3);
            clock.Plan("vozes", spoken * clock.Pace(model.Id) + 3);
            var phrases = state.Subtitles?.Count ?? state.Lines!.Count;
            if (state.Subtitles is null)
            {
                await TranslateAsync(choice, work, state, statePath, clock, cancellationToken);
                // Daqui em diante cada parte da voz original tem a sua tomada.
                var parts = DubbingRules.Parts(state.Lines!, state.Texts, state.Levels!, state.Cast!);
                (state.Lines, state.Texts, state.Levels, state.Cast, state.Subtitles) = ([.. parts.Lines], [.. parts.Texts], [.. parts.Levels], parts.Cast, [.. parts.Subtitles]);
                state.Takes = [.. parts.Lines.Select(_ => 0.0)];
                Save(statePath, state);
            }
            await SpeakAsync(choice, model, work, state, statePath, clock, cancellationToken);
            var output = await FinishAsync(context, choice, info, input, work, state, clock, cancellationToken);

            log.Write(LogChannel.Speech, $"{context.Job.Id:N} · dublagem concluída · {phrases} fala(s) · {state.Cast!.People.Count} voz(es) · {model.Id}{(choice.Remote ? $" · {remote!.Name}" : "")}");
            try { Directory.Delete(work, true); } catch (IOException) { }
            var unclear = state.Scores?.Count(s => s is >= 0 and < 0.6) ?? 0;
            var kept = DubbingRules.Unspoken(state.Lines!, state.Texts, state.Takes).Count;
            return new EngineResult([output], $"{phrases} fala(s) · {state.Cast!.People.Count} voz(es) · {model.Technical}{(choice.Remote ? $" · {remote!.Name}" : "")} · vozes criadas por IA{(unclear > 0 ? $" · {unclear} fala(s) pouco clara(s)" : "")}{(kept > 0 ? $" · {kept} trecho(s) ficaram com a voz original" : "")}");
        }
        finally { OneAtATime.Release(); }
    }

    /// <summary>A legenda que a pessoa salvou para este vídeo no SLT Player (já revisada) vale mais que transcrever de novo.</summary>
    private IReadOnlyList<DubbingLine>? SavedCues(string input)
    {
        try
        {
            var track = saved.Find(input)?.FirstOrDefault(t => t is { Translated: false, Cues.Count: > 0 });
            return track is null ? null : [.. PlayerSubtitles.Adjusted(track.Cues, track.Timing).Select(c => new DubbingLine(c.Start / 1e6, c.End / 1e6, c.Text))];
        }
        catch (Exception e) when (e is IOException or InvalidDataException or JsonException) { return null; }
    }

    private static string Digest(IReadOnlyList<DubbingLine>? lines) => lines is null ? "asr"
        : Convert.ToHexStringLower(System.Security.Cryptography.SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(lines)));

    private static State Load(string path)
    {
        try { return File.Exists(path) ? JsonSerializer.Deserialize<State>(File.ReadAllText(path)) ?? new State() : new State(); }
        catch (JsonException) { return new State(); }
    }

    private static void Save(string path, State state)
    {
        File.WriteAllText(path + ".parcial", JsonSerializer.Serialize(state));
        Replace(path + ".parcial", path);
    }

    /// <summary>Um antivírus ou a busca do Windows pode segurar o arquivo por um instante: isso não derruba a dublagem.</summary>
    private static void Replace(string from, string to)
    {
        for (var tries = 0; ; tries++)
            try { File.Move(from, to, overwrite: true); return; }
            catch (Exception e) when (tries < 20 && e is (IOException or UnauthorizedAccessException)) { Thread.Sleep(100); }
    }

    /// <summary>Trabalhos parados há mais de uma semana saem do disco.</summary>
    private void CleanOld()
    {
        var works = Path.Combine(folder, "trabalhos");
        if (!Directory.Exists(works)) return;
        foreach (var old in Directory.EnumerateDirectories(works).Where(d => Directory.GetLastWriteTimeUtc(d) < DateTime.UtcNow.AddDays(-7)))
            try { Directory.Delete(old, true); } catch (IOException) { }
    }

    private async Task SeparateAsync(EngineContext context, DubbingOptions choice, DubbingModel model, string input, string work, double seconds, DubbingClock clock, CancellationToken token)
    {
        string audio = Path.Combine(work, "audio.wav"), voice = Path.Combine(work, "voz.wav");
        if (File.Exists(voice) && File.Exists(audio)) return;
        clock.Begin("separacao");
        clock.Report(0, "Lendo o som do arquivo");
        await music.ImportAsync(input, audio + ".parcial.wav", Rate, token, inTime: true);
        // O RoFormer separa melhor, mas num processador levaria horas: ele só roda na máquina remota.
        var strong = choice.Remote && (model.Id is "maxima" or Singing) && music.UsesRemote;
        if (!strong) await music.EnsureModelAsync(http(), null, token);
        var stems = Path.Combine(context.Workspace.WorkDirectory, "faixas");
        var progress = clock.Follow<(string Stage, double Fraction)>(p => (p.Fraction, $"Separando as vozes da música e dos efeitos · {p.Stage}"));
        var tracks = strong
            ? await music.SeparateRoFormerAsync(audio + ".parcial.wav", stems, Rate, progress, token, false)
            : await music.SeparateAsync(audio + ".parcial.wav", stems, "2", Rate, progress, token);
        File.Move(audio + ".parcial.wav", audio, overwrite: true);
        File.Move(tracks.First(t => t.Stem.Id is "voz" or "vozes").Path, voice, overwrite: true);
        foreach (var (_, path) in tracks) File.Delete(path);
        clock.Learn("separacao", seconds);
    }

    private async Task ListenAsync(EngineContext context, DubbingOptions choice, IReadOnlyList<DubbingLine>? own, string work, State state, string statePath, DubbingClock clock, CancellationToken token)
    {
        if (state.Lines is not null) return;
        clock.Begin("escuta");
        clock.Report(0, "Entendendo as falas");
        var cues = own;
        var voice = Path.Combine(work, "voz.wav");
        cues ??= await HearAsync(context, choice, voice, "Entendendo as falas", clock, token);
        // Os tempos da transcrição são aproximados: valem os da própria voz separada.
        clock.Report(0.88, "Acertando o tempo das falas");
        var low = Path.Combine(work, "voz16.wav");
        await music.ResampleAsync(voice, low, 16_000, token);
        var lines = await Task.Run(() =>
        {
            using var source = new MappedWavSource(low);
            var loud = new List<float>();
            for (double at = 0; at < source.Frames / 16_000.0; at += 60) loud.AddRange(DubbingRules.Envelope(Mono(source, 16_000, at, at + 60)));
            return DubbingRules.Phrases(System.Runtime.InteropServices.CollectionsMarshal.AsSpan(loud), cues, own is null ? 1.5 : 0.5, keep: own is not null);
        }, token);
        if (lines.Count == 0) throw new ConversionException("no_speech_detected", "Nenhuma fala foi reconhecida neste arquivo.");
        state.Lines = [.. lines];
        Save(statePath, state);
    }

    /// <summary>Transcreve a voz separada, com o Whisper daqui ou da máquina do cliente.</summary>
    private async Task<IReadOnlyList<DubbingLine>> HearAsync(EngineContext context, DubbingOptions choice, string voice, string message, DubbingClock clock, CancellationToken token)
    {
        var job = new ConversionJob
        {
            Id = context.Job.Id, InputPath = voice, OutputDirectory = context.Job.OutputDirectory,
            Options = new TranscribeOptions { OutputFormat = "srt", Language = choice.SourceLanguage, Model = choice.SpeechModel, Remote = choice.Remote },
        };
        var relay = clock.Follow<JobProgress>(p => (p.Percent ?? 0, choice.Remote ? p.Message ?? message : message));
        var srt = (await transcriber.ExecuteAsync(new EngineContext(job, context.Workspace, relay), token)).OutputFiles[0];
        IReadOnlyList<DubbingLine> cues = [.. PlayerSubtitles.Read("falas.srt", await File.ReadAllBytesAsync(srt, token)).Cues.Select(c => new DubbingLine(c.Start / 1e6, c.End / 1e6, c.Text))];
        File.Delete(srt);
        using var source = new MappedWavSource(voice);
        clock.Learn("escuta", source.Frames / (double)Rate);
        return cues;
    }

    private static float[] Mono(MappedWavSource source, int rate, double start, double end)
    {
        var from = Math.Max(0, (long)(start * rate));
        var count = (int)Math.Clamp((long)(end * rate) - from, 0, Math.Max(0, source.Frames - from));
        float[] left = new float[count], right = new float[count];
        if (count == 0) return left;
        source.Copy(0, from, count, left);
        source.Copy(1, from, count, right);
        for (var i = 0; i < count; i++) left[i] = (left[i] + right[i]) / 2;
        return left;
    }

    private async Task CastAsync(DubbingOptions choice, DubbingModel model, string work, State state, string statePath, DubbingClock clock, CancellationToken token)
    {
        if (state.Cast is not null) return;
        clock.Begin("escuta", 0.9);
        clock.Report(0.95, "Descobrindo quem fala");
        var low = Path.Combine(work, "voz16.wav");
        if (!File.Exists(low)) await music.ResampleAsync(Path.Combine(work, "voz.wav"), low, 16_000, token);
        await Task.Run(() =>
        {
            using var speaker = new DubbingSpeakerModel(Models.PathOf("personagens"));
            using var source = new MappedWavSource(low);
            var embeddings = new List<float[]>();
            var tones = new List<DubbingTone>();
            // O reconhecedor pode juntar a pergunta e a resposta na mesma frase.
            var turns = state.Lines!.SelectMany(l => l.Parts is { Count: > 0 } parts ? parts : new[] { l }).ToList();
            if (turns.Count > 4000) turns = state.Lines!;
            foreach (var line in turns)
            {
                token.ThrowIfCancellationRequested();
                var pcm = Mono(source, 16_000, line.Start, line.End);
                embeddings.Add(speaker.Compute(pcm));
                tones.Add(DubbingRules.Pitch(pcm));
            }
            state.Levels = [.. tones.Select(t => t.Rms)];
            state.Cast = DubbingRules.Speakers(embeddings, [.. turns.Select((l, i) => (l.Seconds, tones[i].Pitch))], choice.People, model.VoicesFor(choice.Language));
            state.Texts = [.. state.Lines!.Select(_ => (string?)null)];
            state.Takes = [.. state.Lines!.Select(_ => 0.0)];
        }, token);
        File.Delete(low);
        Save(statePath, state);
    }

    /// <summary>Um pedido ao motor: o corpo, o peso no andamento e o WAV da voz a imitar.</summary>
    private sealed record Ask(JsonObject Body, double Weight, byte[]? Reference = null);

    /// <summary>Roda os pedidos neste computador ou na máquina do cliente. Uma resposta nula é uma fala recusada.</summary>
    private async Task RunAsync(string task, IReadOnlyList<string> keys, bool away, IReadOnlyList<Ask> asks, string work, Action<int, byte[]?> done, Action<double, string> report, LlamaServer? server, CancellationToken token)
    {
        if (!away)
        {
            for (var i = 0; i < asks.Count; i++)
            {
                byte[]? answer = null;
                try
                {
                    answer = task == "escuta" ? await server!.ListenAsync(asks[i].Body, asks[i].Reference!, token)
                        : await server!.PostAsync(task == "voz" ? "/tts" : "/v1/chat/completions", Body(asks[i]), token);
                }
                catch (ConversionException e) when (e.Message.Contains("recusou")) { }
                await Task.Run(() => done(i, answer), token);
                report(asks.Take(i + 1).Sum(a => a.Weight) / asks.Sum(a => a.Weight), server!.Gpu is { } gpu ? $" · {gpu}" : "");
            }
            return;
        }

        static JsonObject Body(Ask ask)
        {
            var body = (JsonObject)ask.Body.DeepClone();
            if (ask.Reference is not null)
            {
                body["speaker_ref_b64"] = Convert.ToBase64String(ask.Reference);
                body["response_format"] = "wav";
            }
            return body;
        }

        var catalog = DubbingCatalog.Default;
        var stage = new RemoteStage("dublagem", null, new JsonObject
        {
            ["entrada"] = "pedidos", ["tarefa"] = task,
            ["arquivos"] = new JsonArray([.. keys.Select(k => catalog.Files[k]).Select(f => (JsonNode)new JsonObject { ["arquivo"] = f.Name, ["bytes"] = f.Bytes, ["sha256"] = f.Sha256, ["url"] = f.Origin ?? catalog.UrlOf(f) })]),
        });
        // Em lotes: se a conexão cair, só o lote atual é refeito.
        const int Batch = 40;
        double total = asks.Sum(a => a.Weight), before = 0;
        for (var from = 0; from < asks.Count; from += Batch)
        {
            var part = asks.Skip(from).Take(Batch).ToList();
            var package = Path.Combine(work, "pedidos.zip");
            await using (var stream = File.Create(package))
            using (var zip = new ZipArchive(stream, ZipArchiveMode.Create))
            {
                var references = new List<byte[]>();
                var list = new JsonArray();
                foreach (var ask in part)
                {
                    string? name = null;
                    if (ask.Reference is not null)
                    {
                        var index = references.IndexOf(ask.Reference);
                        if (index < 0) { index = references.Count; references.Add(ask.Reference); }
                        name = $"voz{index}.wav";
                    }
                    list.Add(new JsonObject { ["corpo"] = ask.Body.DeepClone(), ["peso"] = ask.Weight, ["referencia"] = name });
                }
                for (var i = 0; i < references.Count; i++) Write(zip, $"voz{i}.wav", references[i]);
                Write(zip, "pedidos.json", Encoding.UTF8.GetBytes(list.ToJsonString()));
            }
            var weight = part.Sum(a => a.Weight);
            var start = before;
            var result = await remote!.RunAsync([new RemoteTrack("pedidos", package, 1, Raw: true)], [stage], ["respostas"], work,
                new Relays(p => report((start + weight * p.Fraction) / total, $" · {p.Stage}")), token);
            using (var zip = ZipFile.OpenRead(result.Single().Path))
                for (var i = 0; i < part.Count; i++)
                {
                    var entry = zip.GetEntry($"{i}.{(task == "voz" ? "wav" : "json")}");
                    byte[]? answer = null;
                    if (entry is not null)
                    {
                        using var memory = new MemoryStream();
                        using (var open = entry.Open()) open.CopyTo(memory);
                        answer = memory.ToArray();
                    }
                    var index = from + i;
                    await Task.Run(() => done(index, answer), token);
                }
            File.Delete(package);
            File.Delete(result.Single().Path);
            before += weight;
        }

        static void Write(ZipArchive zip, string name, byte[] bytes)
        {
            using var stream = zip.CreateEntry(name, CompressionLevel.Fastest).Open();
            stream.Write(bytes);
        }
    }

    private sealed class Relays(Action<(string Stage, double Fraction)> send) : IProgress<(string Stage, double Fraction)> { public void Report((string Stage, double Fraction) value) => send(value); }

    private async Task TranslateAsync(DubbingOptions choice, string work, State state, string statePath, DubbingClock clock, CancellationToken token)
    {
        var lines = state.Lines!;
        var pending = Enumerable.Range(0, lines.Count).Where(i => state.Texts[i] is null).ToList();
        if (pending.Count == 0) return;
        clock.Begin("traducao", 1 - pending.Count / (double)lines.Count);
        var from = 1 - pending.Count / (double)lines.Count;
        void Report(double f, string detail) => clock.Report(from + (1 - from) * f, $"Traduzindo as falas{detail}");
        Report(0, "");
        using var server = choice.Remote ? null : await LlamaServer.StartAsync(Models.PathOf("traducao"), null, 2500, token);
        Ask Request(int i, string tooLong) => new(new JsonObject
        {
            ["messages"] = new JsonArray(new JsonObject
            {
                ["role"] = "user",
                ["content"] = DubbingRules.Prompt(choice.Language, lines[i], tooLong),
            }),
            ["temperature"] = 0, ["max_tokens"] = 400,
        }, 1);
        DubbingText? Read(int i, byte[]? answer)
        {
            if (answer is null) return null;
            using var body = JsonDocument.Parse(answer);
            return DubbingRules.Reply(choice.Language, body.RootElement.GetProperty("choices")[0].GetProperty("message").GetProperty("content").GetString() ?? "", lines[i]);
        }
        var shorten = new List<(int Index, string Text, double Expected)>();
        var first = new Dictionary<int, string>();
        await RunAsync("texto", DubbingCatalog.Default.Shared["traducao"], choice.Remote, [.. pending.Select(i => Request(i, ""))], work, (k, answer) =>
        {
            var i = pending[k];
            var text = Read(i, answer);
            first[i] = text?.Text ?? "";
            if (string.IsNullOrWhiteSpace(first[i])) shorten.Add((i, "|", double.MaxValue));
            else if (text is { TooLong: true }) shorten.Add((i, text.Text, text.Expected));
            else { state.Texts[i] = first[i]; if (k % 5 == 4) Save(statePath, state); }
        }, (f, d) => Report(f * 0.85, d), server, token);
        // As que não cabem na fala original ganham uma segunda versão, mais curta.
        if (shorten.Count > 0)
            await RunAsync("texto", DubbingCatalog.Default.Shared["traducao"], choice.Remote, [.. shorten.Select(s => Request(s.Index, s.Text))], work, (k, answer) =>
            {
                var (i, text, expected) = shorten[k];
                if (Read(i, answer) is { Text.Length: > 0 } shorter && shorter.Expected < expected) state.Texts[i] = shorter.Text;
                else if (first[i].Length > 0) state.Texts[i] = first[i];
                // Se nem a segunda vier no idioma certo, só esta frase fica com a voz original.
                else state.Texts[i] = "";
            }, (f, d) => Report(0.85 + f * 0.15, d), server, token);
        Save(statePath, state);
        if (state.Texts.All(string.IsNullOrWhiteSpace)) throw new ConversionException("translation_failed", "Não foi possível traduzir as falas deste arquivo.");
        clock.Learn("traducao", pending.Count);
    }

    /// <summary>Quantas vezes uma voz imitada pode tentar a mesma fala até ficar clara.</summary>
    private const int Tries = 4;

    /// <summary>E quantas a mais com o modelo de reserva, quando o principal não acertou nenhuma.</summary>
    private const int SpareTries = 2;

    [System.Text.RegularExpressions.GeneratedRegex(@"^language\s+\S+\s*<asr_text>", System.Text.RegularExpressions.RegexOptions.IgnoreCase)]
    private static partial System.Text.RegularExpressions.Regex Prefix();

    private static string TakePath(string work, int index) => Path.Combine(work, $"tomada-{index}.f32");

    private async Task SpeakAsync(DubbingOptions choice, DubbingModel model, string work, State state, string statePath, DubbingClock clock, CancellationToken token)
    {
        var lines = state.Lines!;
        using var source = new MappedWavSource(Path.Combine(work, "voz.wav"));
        var end = source.Frames / (double)Rate;
        // O VoxCPM2 às vezes não entende a amostra de uma cena barulhenta: a fala vai para o Qwen3-TTS, que imita a mesma voz.
        var spare = model.Id == "maxima" && DubbingCatalog.Default.Model("voz") is { } other && other.Speaks(choice.Language)
            && (choice.Remote || Models.Missing(other.Files!.Select(f => DubbingCatalog.Default.Files[f])) == 0) ? other : null;
        var limit = spare is null ? Tries : Tries + SpareTries;
        var pending = Enumerable.Range(0, lines.Count).Where(i => !string.IsNullOrWhiteSpace(state.Texts[i]) &&
            (state.Takes[i] <= 0 || model.Clones && (state.Tries?[i] ?? 0) < limit)).ToList();
        if (pending.Count == 0) return;
        var people = new Dictionary<int, float[]>();
        double all = lines.Sum(l => l.Seconds), ready = 1 - pending.Sum(i => lines[i].Seconds) / all;
        clock.Begin("vozes", ready);
        var count = lines.Count - pending.Count;
        void Report(double f, string detail) => clock.Report(ready + (1 - ready) * f, $"Criando as vozes · fala {Math.Min(count + 1, lines.Count)} de {lines.Count}{detail}");
        Report(0, "");

        (DubbingTake Take, float[] Pcm) Fitted(int i, float[] pcm, int rate)
        {
            var next = i + 1 < lines.Count ? lines[i + 1].Start : end;
            var room = Math.Max(lines[i].Seconds, next - lines[i].Start - 0.05);
            return DubbingRules.Fit(pcm, rate, Rate, choice.Language, state.Texts[i]!, lines[i].Seconds, room, state.Levels![i],
                model.Clones ? state.Cast!.People[state.Cast.Lines[i]].Pitch : 0);
        }

        if (!model.Clones)
        {
            await Task.Run(() =>
            {
                using var voices = new DubbingVoicesEngine(Models, model, choice.Language);
                double done = 0, total = pending.Sum(i => lines[i].Seconds);
                foreach (var i in pending)
                {
                    var voice = state.Cast!.People[state.Cast.Lines[i]].Voice ?? 0;
                    var (pcm, rate) = voices.Speak(state.Texts[i]!, voice, 1, token);
                    var (take, fitted) = Fitted(i, pcm, rate);
                    // Falar mais rápido ou mais devagar soa melhor que esticar o som pronto.
                    if (fitted.Length == 0 || take.Pace != 1)
                    {
                        (pcm, rate) = voices.Speak(state.Texts[i]!, voice, fitted.Length == 0 ? 0.85 : take.Pace, token);
                        var (again, better) = Fitted(i, pcm, rate);
                        if (better.Length > 0 && (fitted.Length == 0 || Math.Abs(Math.Log(again.Ratio + 1e-3)) < Math.Abs(Math.Log(take.Ratio + 1e-3)))) fitted = better;
                    }
                    if (fitted.Length > 0)
                    {
                        File.WriteAllBytes(TakePath(work, i), System.Runtime.InteropServices.MemoryMarshal.AsBytes(fitted.AsSpan()).ToArray());
                        state.Takes[i] = fitted.Length / (double)Rate;
                    }
                    count++;
                    Save(statePath, state);
                    done += lines[i].Seconds;
                    Report(done / total, "");
                }
            }, token);
        }
        else
        {
            // Na Qualidade máxima a amostra é a própria fala, pela emoção; se não ficou clara, a tentativa seguinte usa a amostra da pessoa.
            bool Base(int i) => model.Id == "maxima" && (spare is null || state.Tries![i] < Tries);
            byte[] ReferenceOf(int i) => model.Reference == "fala" && state.Tries![i] is 0 or 2 && lines[i].PhraseEnd - lines[i].PhraseStart >= 2.5 ? Wave(Mono(source, Rate, lines[i].PhraseStart, lines[i].PhraseEnd)) : Sample(i);
            // Um trecho longo com a transcrição dele imita melhor o timbre; se não ficar claro, a tentativa seguinte usa só o som.
            DubbingLine? QuoteOf(int i) => !Base(i) && state.Tries![i] % 2 == 0 && state.Tries[i] < limit ? lines[i].Quote : null;
            byte[] Sample(int i)
            {
                if (QuoteOf(i) is { } quote) return Wave(Mono(source, Rate, quote.Start, quote.End));
                if (state.Tries![i] >= limit && state.Tries[i] % 2 == 0)
                {
                    // A mesma pessoa já falando no idioma de destino, com uma tomada conferida.
                    var other = Enumerable.Range(0, lines.Count).Where(k => k != i && state.Cast!.Lines[k] == state.Cast.Lines[i]
                        && state.Scores![k] >= 0.75 && state.Takes[k] is >= 1 and <= 12)
                        .OrderByDescending(k => state.Takes[k]).FirstOrDefault(-1);
                    if (other >= 0) return Wave(System.Runtime.InteropServices.MemoryMarshal.Cast<byte, float>(File.ReadAllBytes(TakePath(work, other))).ToArray());
                }
                // O timbre fica mais fiel com vários trechos da pessoa do que com um só, quase sempre curto.
                // O VoxCPM2 também copia o ritmo da amostra e se perde com pedaços colados: ele continua com um trecho só.
                var several = Base(i) ? [] : state.Cast!.People[state.Cast.Lines[i]].Reference.Where(k => k < lines.Count).Select(k => lines[k]).ToList();
                if (several.Count > 1 && (state.Tries[i] % 2 == 0 || lines[i].Quote is not null))
                    return Wave([.. several.SelectMany(l => Mono(source, Rate, l.Start, l.End).Concat(new float[Rate / 10]))]);
                var turn = Base(i) ? state.Tries[i] : state.Tries[i] / 2;
                var stretch = lines[i].Samples is { Length: > 0 } all ? all[turn % all.Length] : [lines[i].Start, lines[i].End];
                return Wave(Mono(source, Rate, stretch[0], stretch[1]));
            }
            await PerformAsync(i =>
            {
                var body = new JsonObject { ["input"] = state.Texts[i], ["lang"] = choice.Language, ["seed"] = 7 + state.Tries![i] };
                // No VoxCPM2 a temperatura é a escala do ruído, treinada em 1: com 0,5 as falas saem ininteligíveis.
                if (Base(i)) body["temperature"] = 1.0;
                // Uma voz que não para de falar não gasta minutos: 160 quadros do VoxCPM2 são 25 s, e os do Qwen3-TTS têm 80 ms.
                body["n_predict"] = Base(i) ? 160 : Math.Clamp((int)((lines[i].Seconds * 2.5 + 3) * 12.5), 50, 320);
                if (QuoteOf(i) is { } quote) body["speaker_ref_text"] = quote.Text;
                return new Ask(body, lines[i].Seconds, ReferenceOf(i));
            });
        }

        // A voz original de cada pessoa, para medir o quanto uma tomada se parece com ela.
        float[] PersonOf(DubbingSpeakerModel speaker, int i)
        {
            var who = state.Cast!.Lines[i];
            if (people.TryGetValue(who, out var known)) return known;
            var own = state.Cast.People[who].Reference.Where(k => k < lines.Count).Select(k => lines[k]).DefaultIfEmpty(lines[i]);
            var pcm = own.SelectMany(l => Mono(source, Rate, l.Start, l.End)).Take(Rate * 12).ToArray();
            return people[who] = speaker.Compute(DubbingRules.Voice(pcm, Rate));
        }

        // Vozes imitadas às vezes saem ininteligíveis ou com outro timbre: cada tomada é ouvida, e as ruins ganham outra chance.
        async Task PerformAsync(Func<int, Ask> request)
        {
            state.Tries ??= [.. lines.Select(_ => 0)];
            state.Scores ??= [.. lines.Select(_ => -1.0)];
            state.Choices ??= [.. state.Scores!];
            state.Waiting ??= [.. lines.Select(_ => 0.0)];
            state.Ratios ??= [.. lines.Select(_ => 0.0)];
            // Na retomada, manter as sementes já usadas fora da nova dupla de tentativas.
            var limits = state.Tries.Select(n => Math.Max(limit, n - n % 2) + 2).ToArray();
            string FreshPath(int i) => Path.Combine(work, $"nova-{i}.f32");
            for (double from = 0; ;)
            {
                var open = pending.Where(i => state.Tries[i] < Tries).ToList();
                var voices = model;
                if (open.Count == 0 && spare is not null) (open, voices) = (pending.Where(i => state.Tries[i] < limit).ToList(), spare);
                if (open.Count == 0) open = pending.Where(i => state.Takes[i] <= 0 && state.Tries[i] < limits[i]).ToList();
                if (open.Count == 0) break;
                var part = (1 - from) * 0.65;
                void Step(string text, double f) => clock.Report(ready + (1 - ready) * (from + part * f), text);
                var make = open.Where(i => state.Waiting[i] <= 0).ToList();
                if (make.Count > 0)
                {
                    using var server = choice.Remote ? null : await LlamaServer.StartAsync(Models.PathOf(voices.Files![0]), Models.PathOf(voices.Files[1]), voices.MemoryMb, token);
                    var made = 0;
                    string Text(string detail) => from > 0 ? $"Refazendo as falas que não ficaram claras{detail}" : $"Criando as vozes · fala {Math.Min(lines.Count - make.Count + made + 1, lines.Count)} de {lines.Count}{detail}";
                    Step(Text(""), 0);
                    await RunAsync("voz", voices.Files!, choice.Remote, [.. make.Select(request)], work, (k, answer) =>
                    {
                        var i = make[k];
                        made++;
                        if (answer is not null && ReadWave(answer) is { } wave && Fitted(i, wave.Pcm, wave.Rate) is { Pcm: { Length: > 0 } pcm } fitted)
                        {
                            File.WriteAllBytes(FreshPath(i), System.Runtime.InteropServices.MemoryMarshal.AsBytes(pcm.AsSpan()).ToArray());
                            state.Waiting[i] = pcm.Length / (double)Rate;
                            state.Ratios[i] = fitted.Take.Ratio;
                        }
                        else state.Tries[i]++;
                        Save(statePath, state);
                    }, (f, d) => Step(Text(d), f * 0.85), server, token);
                }
                var check = pending.Where(i => state.Waiting[i] > 0).ToList();
                if (check.Count > 0)
                {
                    var ears = DubbingCatalog.Default.Shared["escuta"];
                    using var server = choice.Remote ? null : await LlamaServer.StartAsync(Models.PathOf(ears[0]), Models.PathOf(ears[1]), 2000, token);
                    using var speaker = new DubbingSpeakerModel(Models.PathOf("personagens"));
                    const string Listening = "Conferindo se as vozes ficaram claras";
                    Step(Listening, 0.85);
                    float[] Fresh(int i) => System.Runtime.InteropServices.MemoryMarshal.Cast<byte, float>(File.ReadAllBytes(FreshPath(i))).ToArray();
                    await RunAsync("escuta", ears, choice.Remote, [.. check.Select(i => new Ask(new JsonObject { ["language"] = choice.Language, ["temperature"] = "0", ["max_tokens"] = "300" }, lines[i].Seconds, Wave(Fresh(i), whole: true)))], work, (k, answer) =>
                    {
                        var i = check[k];
                        var heard = answer is null ? "" : Prefix().Replace(JsonDocument.Parse(answer).RootElement.GetProperty("text").GetString() ?? "", "");
                        var likeness = DubbingRules.Likeness(PersonOf(speaker, i), speaker.Compute(DubbingRules.Voice(Fresh(i), Rate)));
                        var result = DubbingRules.Check(state.Texts[i]!, heard, state.Ratios[i], choice.Language, likeness, state.Tries[i]);
                        log.Write(LogChannel.Speech, $"dublagem · fala {i + 1} · tentativa {state.Tries[i] + 1} · {voices.Technical} · clareza {result.Score:0.00} · voz {likeness:0.00} · duração {state.Ratios[i]:0.00}");
                        if (result.Choice > state.Choices[i])
                        {
                            Replace(FreshPath(i), TakePath(work, i));
                            state.Takes[i] = state.Waiting[i];
                            state.Scores[i] = result.Score;
                            state.Choices[i] = result.Choice;
                        }
                        state.Waiting[i] = 0;
                        state.Tries[i] = result.Clear ? limit : state.Tries[i] + 1;
                        Save(statePath, state);
                    }, (f, d) => Step(Listening + d, 0.85 + f * 0.15), server, token);
                }
                from += part;
            }
        }

        // Uma fala que nenhuma tentativa resolveu fica com a voz original: ela não derruba a dublagem inteira.
        if (!state.Takes.Any(t => t > 0)) throw new ConversionException("dubbing_failed", "Não foi possível criar as vozes deste arquivo. Tente novamente ou escolha outra qualidade.");
        clock.Learn(model.Id, pending.Sum(i => lines[i].Seconds));
    }

    /// <summary>WAV mono de 16 bits, o formato que o motor lê.</summary>
    private static byte[] Wave(float[] pcm, bool whole = false)
    {
        // Doze segundos bastam para imitar uma voz; mais que isso só gasta memória.
        var count = whole ? pcm.Length : Math.Min(pcm.Length, Rate * 12);
        using var memory = new MemoryStream();
        using var writer = new BinaryWriter(memory);
        writer.Write("RIFF"u8); writer.Write(36 + count * 2); writer.Write("WAVEfmt "u8); writer.Write(16); writer.Write((short)1); writer.Write((short)1);
        writer.Write(Rate); writer.Write(Rate * 2); writer.Write((short)2); writer.Write((short)16); writer.Write("data"u8); writer.Write(count * 2);
        for (var i = 0; i < count; i++) writer.Write((short)Math.Round(Math.Clamp(pcm[i], -1, 1) * 32767));
        return memory.ToArray();
    }

    internal static (float[] Pcm, int Rate)? ReadWave(byte[] wav)
    {
        if (wav.Length < 44 || Encoding.ASCII.GetString(wav, 0, 4) != "RIFF") return null;
        int rate = 0, bits = 0, channels = 1, type = 1;
        for (var at = 12; at + 8 <= wav.Length;)
        {
            var size = BitConverter.ToUInt32(wav, at + 4);
            var id = Encoding.ASCII.GetString(wav, at, 4);
            if (id == "fmt ") (type, channels, rate, bits) = (BitConverter.ToUInt16(wav, at + 8), BitConverter.ToUInt16(wav, at + 10), BitConverter.ToInt32(wav, at + 12), BitConverter.ToUInt16(wav, at + 22));
            else if (id == "data")
            {
                var bytes = wav.AsSpan(at + 8, (int)Math.Min(size, (uint)(wav.Length - at - 8)));
                if (channels != 1 || rate <= 0) return null;
                if (bits == 32 && type is 3 or 0xfffe) return (System.Runtime.InteropServices.MemoryMarshal.Cast<byte, float>(bytes).ToArray(), rate);
                if (bits != 16) return null;
                var samples = System.Runtime.InteropServices.MemoryMarshal.Cast<byte, short>(bytes);
                var pcm = new float[samples.Length];
                for (var i = 0; i < pcm.Length; i++) pcm[i] = samples[i] / 32768f;
                return (pcm, rate);
            }
            at += 8 + (int)size + (int)(size & 1);
        }
        return null;
    }

    private static readonly Dictionary<string, string> Iso = new() { ["pt"] = "por", ["en"] = "eng", ["es"] = "spa", ["zh"] = "zho", ["hi"] = "hin", ["ar"] = "ara" };

    private async Task<string> FinishAsync(EngineContext context, DubbingOptions choice, MediaInfo info, string input, string work, State state, DubbingClock clock, CancellationToken token, string? ready = null)
    {
        clock.Begin("mistura");
        var mixed = ready ?? context.Workspace.WorkPath("dublado.wav");
        if (ready is null) await Task.Run(() => Mix(work, state, choice.Background / 100.0, mixed, f => clock.Report(f * 0.7, "Misturando as vozes com a música e os efeitos"), token), token);
        clock.Report(0.75, "Gravando o arquivo dublado", JobStage.WritingOutput);
        var output = context.Workspace.OutputPath($"{Path.GetFileNameWithoutExtension(context.Job.InputPath!)}-{(ready is null ? "dublado" : "cantado")}-{choice.Language}.{choice.OutputExtension}");
        var label = DubbingCatalog.Default.Languages.First(l => l.Id == choice.Language).Label;
        List<string> arguments = ["-hide_banner", "-nostdin", "-y", "-i", input, "-i", mixed];
        var web = choice.OutputFormat == "webm";
        string[] codec = choice.OutputFormat switch { "webm" => ["libopus", "192k"], "mp3" => ["libmp3lame", "224k"], "wav" => ["pcm_s16le", ""], _ => ["aac", "224k"] };
        if (choice.AudioOnly)
        {
            arguments.AddRange(["-map", "1:a:0", "-c:a", codec[0]]);
            if (codec[1].Length > 0) arguments.AddRange(["-b:a", codec[1]]);
        }
        else
        {
            var subtitles = context.Workspace.WorkPath("traducao.srt");
            if (choice.Subtitles)
            {
                await File.WriteAllTextAsync(subtitles, PlayerSubtitles.Write(state.Subtitles!.Select(l => new SubtitleCue((long)(l.Start * 1e6), (long)(l.End * 1e6), l.Text)), SubtitleTiming.None, PlayerSubtitles.Srt), new UTF8Encoding(false), token);
                arguments.AddRange(["-i", subtitles]);
            }
            arguments.AddRange(["-map", "0:v:0", "-map", "1:a:0"]);
            if (choice.KeepOriginal) arguments.AddRange(["-map", "0:a:0"]);
            if (choice.Subtitles) arguments.AddRange(["-map", "2:s:0", "-c:s", web ? "webvtt" : choice.OutputFormat == "mkv" ? "srt" : "mov_text", "-metadata:s:s:0", $"language={Iso[choice.Language]}"]);
            arguments.AddRange(["-c:v", "copy", "-c:a", codec[0], "-b:a", codec[1], "-metadata:s:a:0", $"language={Iso[choice.Language]}", "-metadata:s:a:0", $"title={label} ({(ready is null ? "dublagem" : "versão")} por IA)", "-disposition:a:0", "default"]);
            if (choice.KeepOriginal) arguments.AddRange(["-metadata:s:a:1", "title=Original", "-disposition:a:1", "0"]);
        }
        // Quem recebe o arquivo consegue saber que as vozes são sintéticas.
        arguments.AddRange(["-map_metadata", "0", "-metadata", $"comment={(ready is null ? "Dublagem criada" : "Versão cantada criada")} por IA com o Smells Like Tech Converter"]);
        // A letra no idioma antigo não vale mais para a versão cantada.
        if (ready is not null) arguments.AddRange(["-metadata", "lyrics=", "-metadata", "lyrics-eng=", "-metadata", "lyrics-XXX=", "-metadata", "unsyncedlyrics="]);
        if (choice.OutputFormat is "mp4" or "mov" or "m4a") arguments.AddRange(["-movflags", "+faststart"]);
        arguments.Add(output);
        var result = await runner.RunAsync(new CommandSpec(options().FfmpegPath, arguments), context.Workspace.WorkDirectory, context.Workspace.TempDirectory, cancellationToken: token);
        if (result.ExitCode != 0)
        {
            var tail = result.StandardError.Length > 300 ? result.StandardError[^300..] : result.StandardError;
            throw new ConversionException("ffmpeg_failed", $"Não foi possível gravar a dublagem em {choice.OutputFormat.ToUpperInvariant()}. {(choice.AudioOnly ? "" : "Tente a saída MKV, que aceita qualquer vídeo. ")}{tail.Trim()}");
        }
        clock.Report(1, "Pronto", JobStage.Done);
        return output;
    }

    /// <summary>A voz separada fica fora da trilha dublada inclusive nas pausas; só volta nas falas que nenhuma voz conseguiu dizer.</summary>
    private static void Mix(string work, State state, double background, string output, Action<double> report, CancellationToken token)
    {
        using var audio = new MappedWavSource(Path.Combine(work, "audio.wav"));
        using var voice = new MappedWavSource(Path.Combine(work, "voz.wav"));
        using var writer = new StreamingWavWriter(output, 2, Rate);
        const int Block = Rate * 5;
        var dubbed = state.Lines!.Select((line, i) => (line, i, frames: (long)Math.Round(state.Takes[i] * Rate), start: (long)(line.Start * Rate))).Where(t => t.frames > 0).ToList();
        var originals = DubbingRules.Unspoken(state.Lines!, state.Texts, state.Takes).Select(i => state.Lines![i]).ToList();
        float[] a = new float[Block], v = new float[Block];
        float[][] channels = [new float[Block], new float[Block]];
        for (long at = 0; at < audio.Frames; at += Block)
        {
            token.ThrowIfCancellationRequested();
            var n = (int)Math.Min(Block, audio.Frames - at);
            var data = new float[n * 5];
            for (var c = 0; c < 2; c++)
            {
                audio.Copy(c, at, n, a);
                voice.Copy(c, at, n, v);
                for (var i = 0; i < n; i++) { data[i * 2 + c] = a[i] - v[i]; data[n * 2 + i * 2 + c] = v[i]; }
            }
            foreach (var take in dubbed.Where(t => t.start < at + n && t.start + t.frames > at))
            {
                var skip = Math.Max(0, at - take.start);
                var to = (int)Math.Max(0, take.start - at);
                var length = (int)Math.Min(take.frames - skip, n - to);
                using var file = File.OpenRead(TakePath(work, take.i));
                file.Position = skip * 4;
                var bytes = new byte[length * 4];
                file.ReadExactly(bytes);
                var pcm = System.Runtime.InteropServices.MemoryMarshal.Cast<byte, float>(bytes);
                for (var i = 0; i < length; i++) data[n * 4 + to + i] += pcm[i];
            }
            double from = at / (double)Rate - 1, until = (at + n) / (double)Rate + 1;
            var mixed = DubbingRules.Mix(data, Rate, at, originals.Where(l => l.End > from && l.Start < until), background);
            for (var i = 0; i < n; i++) { channels[0][i] = mixed[i * 2]; channels[1][i] = mixed[i * 2 + 1]; }
            writer.Write(channels, 0, n);
            report((at + n) / (double)audio.Frames);
        }
    }
}
