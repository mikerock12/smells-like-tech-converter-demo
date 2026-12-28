using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Dubbing;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Engine.Dubbing;
using SmellsLikeTech.Converter.Infrastructure.Remote;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>
/// As escolhas da dublagem, com o que cada qualidade exige neste computador e quanto deve
/// demorar. O mesmo painel serve ao conversor, ao SLT Player e ao Estúdio de Vídeo.
/// </summary>
public sealed class DubbingEditor : UserControl
{
    private readonly StackPanel root = new() { Spacing = 12 };
    private DubbingOptions choice = new();
    private double seconds;
    private bool audioOnly;

    public DubbingEditor() => Content = root;

    public DubbingOptions Options(string format) => choice with { OutputFormat = format, Remote = Remote && Model.Places.Contains("remoto") };

    public void Load(DubbingOptions options, MediaInfo? file)
    {
        choice = options;
        seconds = file?.Duration?.TotalSeconds ?? 0;
        audioOnly = file is { HasVideo: false };
        Build();
    }

    /// <summary>Um clipe do Estúdio Musical: só o som, com a duração já conhecida.</summary>
    public void LoadAudio(DubbingOptions options, double length)
    {
        (choice, seconds, audioOnly) = (options, length, true);
        Build();
    }

    private static bool Remote => App.Services.Remote?.Enabled == true;

    private bool Singing => choice.Model == DubbingEngine.Singing;

    private static bool CanSing => Remote || LocalSinger.Fits;

    private DubbingModel Model => DubbingCatalog.Default.Model(choice.Model)!;

    private static TextBlock Muted(string text) => new()
    {
        Text = Linguagem.T(text), TextWrapping = TextWrapping.Wrap, FontSize = 12, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"],
    };

    private static ComboBox Pick(string header, IReadOnlyList<(string Id, string Label)> items, string chosen, Action<string> changed)
    {
        var box = new ComboBox { Header = Linguagem.T(header), HorizontalAlignment = HorizontalAlignment.Left, MinWidth = 320, MaxWidth = 560, ItemsSource = items.Select(i => Linguagem.T(i.Label)).ToList() };
        box.SelectedIndex = Math.Max(0, items.ToList().FindIndex(i => i.Id == chosen));
        box.SelectionChanged += (_, _) => { if (box.SelectedIndex >= 0) changed(items[box.SelectedIndex].Id); };
        return box;
    }

    private static string Size(double megabytes) => megabytes >= 1000 ? $"{megabytes / 1000:0.0} GB" : $"{megabytes:0} MB";

    /// <summary>Download que falta, memória e tempo de uma qualidade, para a duração do arquivo escolhido.</summary>
    private string Needs(DubbingModel model)
    {
        var remote = Remote && model.Places.Contains("remoto");
        var (download, memory, time) = App.Services.Dubbing.Requirements(choice with { Model = model.Id, Remote = remote }, seconds > 0 ? seconds : 60);
        var singing = model.Id == DubbingEngine.Singing;
        var lines = new List<string>
        {
            $"{model.Technical} · {(download > 0 ? Linguagem.T("baixa {0} uma vez", Size(download / 1e6)) : Linguagem.T("modelos já baixados"))}{(singing && !remote ? $" · {Linguagem.T("{0} de espaço em disco", Size(LocalSinger.DiskBytes / 1e6))}" : "")}",
            $"{Linguagem.T("Precisa de cerca de {0} de memória livre", Size(memory))} · " + Linguagem.T(remote ? "roda na sua VPS ou no Colab, com internet durante todo o trabalho"
                : singing ? "placa NVIDIA com 12 GB ou mais" : model.VideoMemoryMb > 0 ? "placa de vídeo dedicada com 8 GB ou mais" : "placa de vídeo não é obrigatória"),
            Linguagem.T(seconds > 0 ? "Tempo estimado para este arquivo: cerca de {0}" : "Tempo estimado: cerca de {0} para cada minuto", StudioTime(time)),
        };
        if (singing && remote) lines.Add(Linguagem.T("A máquina remota precisa de placa NVIDIA com 12 GB ou mais (a T4 do Colab serve)"));
        var installed = GC.GetGCMemoryInfo().TotalAvailableMemoryBytes / 1e6;
        if (memory + 3000 > installed) lines.Add(Linguagem.T("Este computador tem {0} de memória: pode não bastar", Size(installed)));
        if (singing && !remote && !LocalSinger.Fits)
            lines.Add(LocalSinger.Card is { } card ? Linguagem.T("A sua placa ({0}, {1}) não é suficiente: use a VPS ou o Colab, na chave abaixo", card.Name, Size(card.VideoMb)) : Linguagem.T("Este computador não tem placa NVIDIA: use a VPS ou o Colab, na chave abaixo"));
        return string.Join("\n", lines);
    }

    private static string StudioTime(TimeSpan time) => time.TotalMinutes < 1 ? $"{Math.Max(1, time.TotalSeconds):0} s"
        : time.TotalHours < 1 ? $"{Math.Ceiling(time.TotalMinutes):0} min" : $"{(int)time.TotalHours} h {time.Minutes:00} min";

    private void Build()
    {
        root.Children.Clear();
        var catalog = DubbingCatalog.Default;
        if (Singing && !CanSing) choice = choice with { Model = "voz" };
        if (!Model.Speaks(choice.Language)) choice = choice with { Model = "rapida" };
        root.Children.Add(Pick("Dublar para", [.. catalog.Languages.Select(l => (l.Id, l.Label))], choice.Language, id => { choice = choice with { Language = id }; if (!Model.Speaks(id)) choice = choice with { Model = Remote ? "maxima" : "rapida" }; Build(); }));

        var models = new RadioButtons { Header = Linguagem.T("Qualidade da dublagem") };
        foreach (var model in catalog.Models)
        {
            var body = new StackPanel { Spacing = 2, MaxWidth = 620 };
            body.Children.Add(new TextBlock { Text = $"{Linguagem.T(model.Label)} — {Linguagem.T(model.Summary)}", TextWrapping = TextWrapping.Wrap });
            var speaks = model.Speaks(choice.Language);
            body.Children.Add(Muted(speaks ? Needs(model) : $"{model.Technical} · {Linguagem.T("disponível em português, inglês e espanhol")}"));
            var option = new RadioButton { Content = body, Tag = model.Id, IsEnabled = speaks && (CanSing || model.Id != DubbingEngine.Singing) };
            AutomationProperties.SetName(option, Linguagem.T(model.Label));
            models.Items.Add(option);
        }
        models.SelectedIndex = catalog.Models.ToList().FindIndex(m => m.Id == choice.Model);
        // O RadioButtons avisa a seleção também quando aparece: sem comparar, a tela se refaria para sempre.
        models.SelectionChanged += (_, _) =>
        {
            if (models.SelectedIndex < 0 || catalog.Models[models.SelectedIndex].Id == choice.Model) return;
            choice = choice with { Model = catalog.Models[models.SelectedIndex].Id };
            Build();
        };
        root.Children.Add(models);
        if (RemoteMotorToggle.Create(Build) is { } remote) root.Children.Add(remote);

        if (Singing)
        {
            var lyrics = new TextBox
            {
                Header = Linguagem.T("Letra no idioma novo (opcional)"), Text = choice.Lyrics.Replace('\n', '\r'), AcceptsReturn = true, TextWrapping = TextWrapping.Wrap, MinHeight = 120, MaxHeight = 260, MaxLength = 20_000,
                PlaceholderText = Linguagem.T("Em branco, a letra é entendida e traduzida sozinha."),
            };
            ScrollViewer.SetVerticalScrollBarVisibility(lyrics, ScrollBarVisibility.Auto);
            lyrics.TextChanged += (_, _) => choice = choice with { Lyrics = lyrics.Text.Replace("\r\n", "\n").Replace('\r', '\n') };
            root.Children.Add(lyrics);
            root.Children.Add(Muted(Linguagem.T("A letra usada sai num arquivo de texto ao lado da música. Para melhorar um verso, corrija nele, cole aqui e refaça. Use [Verse] e [Chorus] para marcar estrofe e refrão.")));
            var style = new TextBox { Header = Linguagem.T("Estilo e voz (opcional)"), Text = choice.Style, MaxLength = 1_000, PlaceholderText = Linguagem.T("Ex.: indie rock, male lead vocal, electric guitar, drums") };
            style.TextChanged += (_, _) => choice = choice with { Style = style.Text };
            root.Children.Add(style);
        }

        var speech = Remote ? null : App.Services.Models.ListModels();
        var more = new StackPanel { Spacing = 12 };
        more.Children.Add(Pick("Idioma falado no original", [.. TranscribeOptions.Languages.Select(l => (l.Key, l.Value))], choice.SourceLanguage, id => choice = choice with { SourceLanguage = id }));
        if (!Singing || !Remote) more.Children.Add(Pick("Como entender as falas",
            [.. TranscribeOptions.Models.Select(m => (m, speech?.FirstOrDefault(s => s.Id == m) is { } known
                ? $"{Linguagem.T(known.DisplayName)} · {Linguagem.T(known.IsInstalled ? "instalado" : "baixar")}" : m))],
            choice.SpeechModel, id => choice = choice with { SpeechModel = id }));
        more.Children.Add(Muted(Linguagem.T("Se o arquivo já tem legenda salva no SLT Player, ela é usada no lugar da transcrição.")));
        var people = new NumberBox { Header = Linguagem.T("Quantas pessoas falam (0 descobre sozinho)"), Minimum = 0, Maximum = 20, Value = choice.People, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, MaxWidth = 300, HorizontalAlignment = HorizontalAlignment.Left };
        people.ValueChanged += (_, _) => choice = choice with { People = double.IsFinite(people.Value) ? (int)people.Value : 0 };
        if (!Singing) more.Children.Add(people);
        var background = new Slider { Minimum = 0, Maximum = 200, StepFrequency = 5, Value = choice.Background, MaxWidth = 560, HorizontalAlignment = HorizontalAlignment.Stretch };
        var level = new TextBlock();
        void ShowLevel() => level.Text = Linguagem.T("Música e efeitos: {0}", $"{choice.Background}%");
        ShowLevel();
        background.Header = level;
        background.ValueChanged += (_, _) => { choice = choice with { Background = (int)background.Value }; ShowLevel(); };
        if (!Singing) more.Children.Add(background);
        if (!audioOnly)
        {
            var keep = new CheckBox { Content = Linguagem.T("Guardar o áudio original como segunda faixa"), IsChecked = choice.KeepOriginal };
            keep.Click += (_, _) => choice = choice with { KeepOriginal = keep.IsChecked == true };
            more.Children.Add(keep);
            var subtitles = new CheckBox { Content = Linguagem.T("Acrescentar a tradução como legenda"), IsChecked = choice.Subtitles };
            subtitles.Click += (_, _) => choice = choice with { Subtitles = subtitles.IsChecked == true };
            if (!Singing) more.Children.Add(subtitles);
        }
        if (Singing && App.Services.Dubbing.Singer.Installed)
        {
            var remove = new Button { Content = Linguagem.T("Apagar a música cantada deste computador ({0})", Size(14_000)) };
            remove.Click += (_, _) => { try { App.Services.Dubbing.Singer.Remove(); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { remove.Content = Linguagem.T("Os modelos estão em uso. Espere a dublagem terminar."); return; } Build(); };
            more.Children.Add(remove);
        }
        root.Children.Add(Muted(Linguagem.T("Os tempos são estimativas: cada dublagem mede a velocidade desta máquina e a próxima previsão fica mais certa.")));
        root.Children.Add(new Expander { Header = Linguagem.T("Mais ajustes da dublagem"), Content = more, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch });
        root.Children.Add(Muted(Linguagem.T("A dublagem continua em segundo plano, com o andamento na barra de tarefas e na área de notificação. Se o computador desligar, ela retoma de onde parou.")));
        if (Singing) root.Children.Add(Muted(Linguagem.T("É uma versão nova da música, não o cantor original em outro idioma. Aceita de 10 segundos a 6 minutos. Publique só com autorização de quem tem os direitos da música.")));
        if (Singing) root.Children.Add(Muted(Linguagem.T("Na música cantada, a letra sai mais clara em português. Nos nossos testes, em espanhol parte dos versos se perdeu e, em hindi, árabe e chinês, pouco se entendeu.")));
        root.Children.Add(Muted(Linguagem.T("As vozes são criadas por IA. Use em gravações suas ou que você tem direito de usar, e não imite a voz de alguém sem autorização.")));
        root.Children.Add(AiContentReport.Create(() => (choice.Model, choice.Language)));
    }
}
