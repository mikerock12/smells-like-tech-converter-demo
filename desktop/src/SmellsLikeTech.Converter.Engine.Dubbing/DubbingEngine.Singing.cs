using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Dubbing;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Engine.Music;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using SmellsLikeTech.Converter.Infrastructure.Remote;

namespace SmellsLikeTech.Converter.Engine.Dubbing;

/// <summary>
/// Música cantada (experimental): a letra é entendida, traduzida e a máquina do cliente recria a
/// música com ela. Diferente da dublagem, a voz e os instrumentos do resultado são novos.
/// </summary>
public sealed partial class DubbingEngine
{
    public const string Singing = "canto";
    /// <summary>A execução neste computador, para quem tem placa NVIDIA com memória suficiente.</summary>
    public LocalSinger Singer { get; } = new(Path.Combine(modelsRoot, "dublagem", "canto"), http);

    private long SingingDownload(DubbingOptions choice) => choice.Remote ? 0
        : (Singer.Installed ? 0 : LocalSinger.DownloadBytes) + (choice.Lyrics.Trim().Length > 0 ? 0 : Models.Missing([DubbingCatalog.Default.Files["traducao"]]));

    private const int MinSong = 10, MaxSong = 360;

    private async Task<(string Song, string Lyrics)> SingAsync(EngineContext context, DubbingOptions choice, DubbingModel model, IReadOnlyList<DubbingLine>? own, string input, string work, double seconds, State state, string statePath, DubbingClock clock, CancellationToken token)
    {
        var lyrics = choice.Lyrics.Trim();
        if (lyrics.Length == 0)
        {
            if (state.Lyrics is null)
            {
                if (state.Lines is null)
                {
                    if (own is null) await SeparateAsync(context, choice, model, input, work, seconds, clock, token);
                    clock.Begin("escuta");
                    clock.Report(0, "Entendendo a letra");
                    // Canto é bem mais difícil de entender que fala: vale o maior modelo, que roda na máquina remota.
                    state.Lines = [.. (own ?? await HearAsync(context, choice.Remote ? choice with { SpeechModel = "large" } : choice, Path.Combine(work, "voz.wav"), "Entendendo a letra", clock, token)).Where(l => l.Text.Length > 0)];
                    if (state.Lines.Count == 0) throw new ConversionException("no_speech_detected", "Nenhuma letra foi reconhecida nesta música. Escreva a letra no idioma novo e tente de novo.");
                    Save(statePath, state);
                }
                state.Lyrics = await TranslateLyricsAsync(choice, work, Stanzas(state.Lines), clock, token);
                Save(statePath, state);
            }
            lyrics = state.Lyrics;
        }
        if (!lyrics.StartsWith('[')) lyrics = "[Verse]\n" + lyrics;

        var song = Path.Combine(work, "cantada.flac");
        if (!File.Exists(song))
        {
            clock.Begin("vozes");
            clock.Report(0, "Preparando a música");
            var source = Path.Combine(work, "musica.flac");
            await FfmpegAsync(context, ["-i", input, "-map", "0:a:0", "-vn", "-ac", "2", "-ar", "48000", "-c:a", "flac", "-sample_fmt", "s32", source], "Não foi possível ler a música.", token);
            var singer = choice.Style.Trim().Length > 0 ? "" : await SingerAsync(work, state, token);
            var request = new JsonObject
            {
                ["letra"] = lyrics, ["idioma"] = choice.Language, ["semente"] = 7,
                ["estilo"] = choice.Style.Trim() is { Length: > 0 } style ? style : $"studio recording of a song, clear and expressive {singer}lead vocals, same melody, rhythm and instruments as the reference",
            };
            if (choice.Remote)
            {
                request["entrada"] = "musica";
                var result = await remote!.RunAsync([new RemoteTrack("musica", source, 1, Raw: true)], [new RemoteStage(Singing, null, request)], ["cantada"], work,
                    clock.Follow<(string Stage, double Fraction)>(p => (p.Fraction, p.Stage)), token);
                File.Move(result.Single().Path, song, overwrite: true);
            }
            else
            {
                (request["arquivo"], request["saida"]) = (source, song + ".parcial.flac");
                // Instalar e baixar o modelo contam como uma parte da barra só na primeira vez.
                var share = Singer.Installed ? 0 : 0.6;
                await Singer.PrepareAsync(LocalSinger.Card!.Value.Driver, (text, f) => clock.Report(f * share * 0.3, text), token);
                await Singer.SingAsync(request, (text, f) => clock.Report(text.StartsWith("Baixando") ? share * (0.3 + 0.7 * f) : share + (1 - share) * f, text), token);
                File.Move(song + ".parcial.flac", song, overwrite: true);
            }
            File.Delete(source);
            clock.Learn("vozes", seconds);
        }
        return (song, lyrics);
    }

    /// <summary>O tom da voz original, para a nova não trocar um cantor por uma cantora.</summary>
    private async Task<string> SingerAsync(string work, State state, CancellationToken token)
    {
        var voice = Path.Combine(work, "voz.wav");
        if (state.Lines is null || !File.Exists(voice)) return "";
        var low = Path.Combine(work, "voz16.wav");
        await music.ResampleAsync(voice, low, 16_000, token);
        var tones = await Task.Run(() =>
        {
            using var source = new MappedWavSource(low);
            return state.Lines.Select(l => DubbingRules.Pitch(Mono(source, 16_000, l.Start, l.End)).Pitch).Where(p => p > 0).Order().ToList();
        }, token);
        File.Delete(low);
        return tones.Count == 0 ? "" : tones[tones.Count / 2] >= 230 ? "female " : tones[tones.Count / 2] < 190 ? "male " : "";
    }

    /// <summary>Uma pausa longa ou quatro versos fecham a estrofe; a que se repete é o refrão.</summary>
    public static List<(string Tag, string Text)> Stanzas(IReadOnlyList<DubbingLine> lines)
    {
        var groups = new List<List<DubbingLine>>();
        foreach (var line in lines)
        {
            if (groups.Count == 0 || groups[^1].Count >= 4 || line.Start - groups[^1][^1].End > 2.5) groups.Add([]);
            groups[^1].Add(line);
        }
        static string Plain(string text) => string.Concat(text.ToLowerInvariant().Where(char.IsLetterOrDigit));
        var texts = groups.Select(g => string.Join('\n', g.Select(l => l.Text.Trim()))).ToList();
        return [.. texts.Select(t => (texts.Count(o => Plain(o) == Plain(t)) > 1 ? "[Chorus]" : "[Verse]", t))];
    }

    /// <summary>Um verso comprido demais para um fôlego é dividido nos sinais.</summary>
    public static string Verses(string text)
    {
        var verses = new List<string>();
        foreach (var line in text.Split('\n', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries))
        {
            if (line.Length <= 48) { verses.Add(line); continue; }
            var verse = "";
            foreach (var part in PartEnd().Split(line))
            {
                if (verse.Length > 0 && verse.Length + part.Length > 48) { verses.Add(verse); verse = ""; }
                verse = verse.Length == 0 ? part.Trim() : $"{verse} {part.Trim()}";
            }
            if (verse.Length > 0) verses.Add(verse);
        }
        return string.Join('\n', verses);
    }

    [System.Text.RegularExpressions.GeneratedRegex(@"(?<=[;.!?,:؛،؟।])\s+|(?<=[，。；！？])")]
    private static partial System.Text.RegularExpressions.Regex PartEnd();

    private static readonly Dictionary<string, string> English = new() { ["pt"] = "Brazilian Portuguese", ["en"] = "English", ["es"] = "Latin American Spanish", ["zh"] = "Simplified Chinese", ["hi"] = "Hindi", ["ar"] = "Modern Standard Arabic" };

    private async Task<string> TranslateLyricsAsync(DubbingOptions choice, string work, List<(string Tag, string Text)> stanzas, DubbingClock clock, CancellationToken token)
    {
        clock.Begin("traducao");
        clock.Report(0, "Traduzindo a letra");
        using var server = choice.Remote ? null : await LlamaServer.StartAsync(Models.PathOf("traducao"), null, 2500, token);
        // O refrão é traduzido uma vez só, para sair igual todas as vezes.
        var texts = stanzas.Select(s => s.Text).Distinct().ToList();
        var translated = new Dictionary<string, string>();
        await RunAsync("texto", DubbingCatalog.Default.Shared["traducao"], choice.Remote, [.. texts.Select(t => new Ask(new JsonObject
        {
            ["messages"] = new JsonArray(new JsonObject
            {
                ["role"] = "user",
                ["content"] = $"Translate the following song lyrics into {English[choice.Language]}. Note that you should **only output the translated result without any additional explanation**. Keep one translated line for each original line, short and natural to sing, with about the same number of syllables:\n\n{t}",
            }),
            ["temperature"] = 0, ["max_tokens"] = 600,
        }, 1))], work, (k, answer) =>
        {
            if (answer is null) return;
            using var body = JsonDocument.Parse(answer);
            var text = body.RootElement.GetProperty("choices")[0].GetProperty("message").GetProperty("content").GetString() ?? "";
            translated[texts[k]] = Verses(string.Join('\n', text.Split('\n', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries).Select(l => l.Trim('"', '“', '”', '*')).Where(l => l.Length > 0 && l[0] is not ('(' or '['))));
        }, (f, d) => clock.Report(f, $"Traduzindo a letra{d}"), server, token);
        var lyrics = string.Join("\n\n", stanzas.Where(s => translated.GetValueOrDefault(s.Text, "").Length > 0).Select(s => $"{s.Tag}\n{translated[s.Text]}"));
        if (lyrics.Length == 0) throw new ConversionException("translation_failed", "Não foi possível traduzir a letra. Escreva a letra no idioma novo e tente de novo.");
        clock.Learn("traducao", texts.Count);
        return lyrics;
    }

    private async Task FfmpegAsync(EngineContext context, IReadOnlyList<string> arguments, string failure, CancellationToken token)
    {
        var result = await runner.RunAsync(new CommandSpec(options().FfmpegPath, ["-hide_banner", "-nostdin", "-y", .. arguments]), context.Workspace.WorkDirectory, context.Workspace.TempDirectory, cancellationToken: token);
        if (result.ExitCode != 0) throw new ConversionException("ffmpeg_failed", $"{failure} {(result.StandardError.Length > 300 ? result.StandardError[^300..] : result.StandardError).Trim()}");
    }
}
