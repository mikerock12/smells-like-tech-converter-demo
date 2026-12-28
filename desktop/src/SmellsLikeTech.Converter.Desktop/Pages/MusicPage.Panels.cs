using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Shapes;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Desktop.Services;
using Path = System.IO.Path;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Engine.Music;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>Os painéis de baixo: mixer, efeitos, gravação, separação e exportação.</summary>
public sealed partial class MusicPage
{
    private void BuildPanels()
    {
        if (project is null) return;
        var selected = Math.Max(0, Panels.SelectedIndex);
        Panels.TabItems.Clear();
        stripMeters.Clear();
        Panels.TabItems.Add(Tab("Mixer", MixerView()));
        Panels.TabItems.Add(Tab("Efeitos", EffectsView()));
        Panels.TabItems.Add(Tab("Gravação", RecordingView()));
        Panels.TabItems.Add(Tab("Separar por IA", SeparationView()));
        Panels.TabItems.Add(Tab("Dublar", DubbingView()));
        Panels.TabItems.Add(Tab("Tempo e tom", TempoPitchView()));
        Panels.TabItems.Add(Tab("Exportar", ExportView()));
        Panels.SelectedIndex = Math.Min(selected, Panels.TabItems.Count - 1);
    }

    private static TabViewItem Tab(string header, UIElement content)
    {
        var item = new TabViewItem { Header = Linguagem.T(header), IsClosable = false, Content = new ScrollViewer { Content = content, Padding = new Thickness(10), HorizontalScrollBarVisibility = ScrollBarVisibility.Auto } };
        AutomationProperties.SetName(item, header);
        return item;
    }

    private static TextBlock Label(string text) => new() { Text = Linguagem.T(text), FontSize = 12, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"], TextWrapping = TextWrapping.Wrap };

    // ==================== mixer ====================

    private UIElement MixerView()
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        foreach (var track in project!.Tracks.Where(t => t.Hidden != true)) row.Children.Add(Strip(track.Id, track.Name, track.GainDb, track.Pan, track.Effects.Count, track.Mute, track.Solo, isTrack: true, track));
        foreach (var bus in project.Buses) row.Children.Add(Strip(bus.Id, bus.Name, bus.GainDb, bus.Pan, bus.Effects.Count, bus.Mute, false, isTrack: false, null));
        row.Children.Add(Strip("master", "Master", project.Master.GainDb, 0, project.Master.Effects.Count, false, false, isTrack: false, null));
        var addBus = new Button { Content = Linguagem.T("+ Barramento"), VerticalAlignment = VerticalAlignment.Top };
        addBus.Click += (_, _) => Edit(p => p.Buses.Add(new MusicBus { Id = NewId("bus"), Name = $"Bus {p.Buses.Count + 1}" }));
        row.Children.Add(addBus);
        return row;
    }

    private UIElement Strip(string id, string name, double gainDb, double pan, int effects, bool mute, bool solo, bool isTrack, MusicTrack? track)
    {
        var panel = new StackPanel { Width = 150, Spacing = 4, Padding = new Thickness(8), CornerRadius = new CornerRadius(8), Background = (Brush)Application.Current.Resources["BrandSurfaceAltBrush"] };
        AutomationProperties.SetName(panel, Linguagem.T("Canal {0}", $"{name}"));
        panel.Children.Add(new TextBlock { Text = name, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis });
        void Set(Action<MusicProject, double> setter, double value, string key) => Edit(p => setter(p, value), key, false);
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 3 };
        if (id != "master")
        {
            var m = new ToggleButton { Content = "M", IsChecked = mute, Padding = new Thickness(6, 1, 6, 1) };
            m.Click += (_, _) => Edit(p => { if (isTrack) Track(p, id).Mute = m.IsChecked == true; else p.Buses.First(b => b.Id == id).Mute = m.IsChecked == true; });
            buttons.Children.Add(m);
        }

        if (isTrack)
        {
            var s = new ToggleButton { Content = "S", IsChecked = solo, Padding = new Thickness(6, 1, 6, 1) };
            s.Click += (_, _) => Edit(p => Track(p, id).Solo = s.IsChecked == true);
            buttons.Children.Add(s);
        }

        var fx = new Button { Content = effects > 0 ? $"FX {effects}" : "FX", Padding = new Thickness(6, 1, 6, 1) };
        fx.Click += (_, _) => { effectsTarget = id; BuildPanels(); Panels.SelectedIndex = 1; };
        buttons.Children.Add(fx);
        panel.Children.Add(buttons);
        var faderRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, Height = 194 };
        var fader = new Slider { Orientation = Orientation.Vertical, Minimum = 0, Maximum = 100, StepFrequency = 1, Value = MusicRules.VolumePercent(gainDb), Height = 130 };
        AutomationProperties.SetName(fader, Linguagem.T("Volume do canal {0}", $"{name}"));
        var value = new TextBlock { Text = Linguagem.T("Volume {0}", $"{MusicRules.VolumePercent(gainDb)}"), FontSize = 11, FontFamily = new FontFamily("Consolas") };
        fader.ValueChanged += (_, e) =>
        {
            value.Text = Linguagem.T("Volume {0}", $"{MusicRules.VolumePercent(e.NewValue)}");
            Set((p, v) =>
            {
                if (id == "master") p.Master.GainDb = v;
                else if (isTrack) Track(p, id).GainDb = v;
                else p.Buses.First(b => b.Id == id).GainDb = v;
            }, MusicRules.VolumeDb(e.NewValue), $"vol-{id}");
        };
        Rectangle Bar() => new() { Width = 6, Height = 0, VerticalAlignment = VerticalAlignment.Bottom, Fill = new SolidColorBrush(Windows.UI.Color.FromArgb(255, 67, 160, 71)) };
        var l = Bar();
        var r = Bar();
        stripMeters[id] = (l, r);
        faderRow.Children.Add(Fine(fader, 1, false, $"volume do canal {name}", vertical: true));
        faderRow.Children.Add(new Grid { Width = 6, Height = 130, Background = new SolidColorBrush(Microsoft.UI.Colors.Black), Children = { l } });
        faderRow.Children.Add(new Grid { Width = 6, Height = 130, Background = new SolidColorBrush(Microsoft.UI.Colors.Black), Children = { r } });
        panel.Children.Add(faderRow);
        panel.Children.Add(value);
        if (id != "master")
        {
            var panSlider = new Slider { Header = Linguagem.T("Pan"), Minimum = -100, Maximum = 100, Value = pan };
            Controls.SliderValue.InHeader(panSlider, MusicRules.PanText);
            panSlider.ValueChanged += (_, e) => Set((p, v) => { if (isTrack) Track(p, id).Pan = v; else p.Buses.First(b => b.Id == id).Pan = v; }, e.NewValue, $"pan-{id}");
            panel.Children.Add(Fine(panSlider, MusicRules.StepPan, false, $"pan de {name}"));
        }

        if (track is not null)
        {
            var left = new Slider { Header = Linguagem.T("Ajuste L (dB)"), Minimum = MusicRules.MinTrimDb, Maximum = MusicRules.MaxTrimDb, StepFrequency = 0.5, Value = track.LeftTrimDb };
            left.ValueChanged += (_, e) => Set((p, v) => Track(p, id).LeftTrimDb = v, e.NewValue, $"l-{id}");
            var right = new Slider { Header = Linguagem.T("Ajuste R (dB)"), Minimum = MusicRules.MinTrimDb, Maximum = MusicRules.MaxTrimDb, StepFrequency = 0.5, Value = track.RightTrimDb };
            right.ValueChanged += (_, e) => Set((p, v) => Track(p, id).RightTrimDb = v, e.NewValue, $"r-{id}");
            var output = new ComboBox { Header = Linguagem.T("Saída"), ItemsSource = new[] { "Master" }.Concat(project!.Buses.Select(b => b.Name)).ToList(), SelectedIndex = track.Output == "master" ? 0 : project.Buses.FindIndex(b => b.Id == track.Output) + 1 };
            output.SelectionChanged += (_, _) => Edit(p => Track(p, id).Output = output.SelectedIndex <= 0 ? "master" : p.Buses[output.SelectedIndex - 1].Id, rebuild: false);
            panel.Children.Add(Fine(left, MusicRules.StepTrimDb, false, $"ajuste do canal esquerdo de {name}"));
            panel.Children.Add(Fine(right, MusicRules.StepTrimDb, false, $"ajuste do canal direito de {name}"));
            panel.Children.Add(output);
            foreach (var bus in project.Buses)
            {
                var send = track.Sends.FirstOrDefault(s => s.Bus == bus.Id);
                var level = new Slider { Header = $"→ {bus.Name}", Minimum = -61, Maximum = 6, Value = send?.LevelDb ?? -61 };
                Controls.SliderValue.InHeader(level, v => v <= -61 ? Linguagem.T("desligado") : $"{Controls.SliderValue.Format(v, -61, 6)} dB");
                level.ValueChanged += (_, e) => Edit(p =>
                {
                    var t = Track(p, id);
                    var existing = t.Sends.FirstOrDefault(s => s.Bus == bus.Id);
                    if (e.NewValue <= -61) t.Sends.RemoveAll(s => s.Bus == bus.Id);
                    else if (existing is null) t.Sends.Add(new MusicSend { Bus = bus.Id, LevelDb = e.NewValue });
                    else existing.LevelDb = e.NewValue;
                }, $"envio-{id}-{bus.Id}", false);
                var pre = new CheckBox { Content = Linguagem.T("Pré-fader"), IsChecked = send?.PreFader == true };
                pre.Click += (_, _) => Edit(p =>
                {
                    var existing = Track(p, id).Sends.FirstOrDefault(s => s.Bus == bus.Id);
                    if (existing is not null) existing.PreFader = pre.IsChecked == true;
                }, rebuild: false);
                panel.Children.Add(Fine(level, MusicRules.StepSendDb, false, $"envio de {name} para {bus.Name}"));
                panel.Children.Add(pre);
            }
        }

        return panel;
    }

    // ==================== efeitos ====================

    private List<MusicEffect> ChainOf(MusicProject p, string target) =>
        target == "master" ? p.Master.Effects : p.Tracks.FirstOrDefault(t => t.Id == target)?.Effects ?? p.Buses.FirstOrDefault(b => b.Id == target)?.Effects ?? p.Master.Effects;

    private UIElement EffectsView()
    {
        var panel = new StackPanel { Spacing = 10 };
        var targets = project!.Tracks.Select(t => (Id: t.Id, Name: $"Faixa: {t.Name}")).Concat(project.Buses.Select(b => (Id: b.Id, Name: $"Barramento: {b.Name}"))).Append((Id: "master", Name: "Master")).ToList();
        var target = new ComboBox { Header = Linguagem.T("Cadeia de"), ItemsSource = targets.Select(t => t.Name).ToList(), SelectedIndex = Math.Max(0, targets.FindIndex(t => t.Id == effectsTarget)), HorizontalAlignment = HorizontalAlignment.Stretch, MaxWidth = 560 };
        target.SelectionChanged += (_, _) => { effectsTarget = targets[target.SelectedIndex].Id; BuildPanels(); };
        var add = new ComboBox { Header = Linguagem.T("Acrescentar"), PlaceholderText = Linguagem.T("Escolha um efeito…"), ItemsSource = MusicDsp.Catalog.Select(d => $"{Linguagem.T(d.Group)}: {Linguagem.T(d.Label)}").ToList(), HorizontalAlignment = HorizontalAlignment.Stretch, MaxWidth = 560 };
        AutomationProperties.SetName(add, Linguagem.T("Acrescentar efeito"));
        add.SelectionChanged += (_, _) =>
        {
            if (add.SelectedIndex < 0) return;
            var kind = MusicDsp.Catalog[add.SelectedIndex].Kind;
            Edit(p => ChainOf(p, effectsTarget).Add(MusicDsp.NewEffect(kind, NewId("fx"))));
        };
        // Um embaixo do outro: um nome de faixa longo não empurra o "Acrescentar" para fora da tela.
        panel.Children.Add(new StackPanel { Spacing = 8, Children = { target, add } });
        panel.Children.Add(CatalogoDeEfeitos());
        var chain = ChainOf(project, effectsTarget);
        if (chain.Count == 0) panel.Children.Add(Label("Nenhum efeito nesta cadeia. A ordem conta: o sinal passa de cima para baixo. Os efeitos não têm atraso (latência zero)."));
        for (var i = 0; i < chain.Count; i++)
        {
            var effect = chain[i];
            var index = i;
            var definition = MusicDsp.Definition(effect.Kind);
            if (definition is null && effect.Kind != "vst3") continue;
            var nomeDoEfeito = definition?.Label ??
                (effect.Extra?.TryGetValue("nome", out var nome) == true && nome.ValueKind == JsonValueKind.String
                    ? nome.GetString() ?? "VST3" : "VST3");
            var box = new StackPanel { Spacing = 4, Padding = new Thickness(10), CornerRadius = new CornerRadius(8), BorderThickness = new Thickness(1), BorderBrush = (Brush)Application.Current.Resources["BrandStrokeBrush"], Opacity = effect.IsEnabled ? 1 : 0.6 };
            var enabled = new CheckBox { Content = nomeDoEfeito, IsChecked = effect.IsEnabled };
            enabled.Click += (_, _) => Edit(p => ChainOf(p, effectsTarget)[index].Enabled = enabled.IsChecked == true);
            var up = new Button { Content = "↑", IsEnabled = i > 0 };
            up.Click += (_, _) => Edit(p => { var c = ChainOf(p, effectsTarget); (c[index - 1], c[index]) = (c[index], c[index - 1]); });
            var down = new Button { Content = "↓", IsEnabled = i < chain.Count - 1 };
            down.Click += (_, _) => Edit(p => { var c = ChainOf(p, effectsTarget); (c[index + 1], c[index]) = (c[index], c[index + 1]); });
            var remove = new Button { Content = "✕" };
            AutomationProperties.SetName(remove, Linguagem.T("Remover {0}", $"{nomeDoEfeito}"));
            remove.Click += (_, _) => Edit(p => ChainOf(p, effectsTarget).RemoveAt(index));
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, Children = { enabled, up, down, remove } };
            if (effect.Kind == "vst3" && MusicNative.HasVst3Configuration)
            {
                var configure = new Button { Content = Linguagem.T("Configurar") };
                AutomationProperties.SetName(configure, Linguagem.T("Configurar {0}", nomeDoEfeito));
                configure.Click += async (_, _) => await ShowVst3Configuration(effectsTarget, effect.Id);
                buttons.Children.Add(configure);
            }
            box.Children.Add(buttons);
            if (effect.Kind == "vst3")
            {
                box.Children.Add(Label(MusicNative.HasVst3Configuration
                    ? "Abra Configurar para ajustar os parâmetros ou usar a interface original. Os ajustes ficam no projeto e valem em tempo real e na exportação."
                    : "Plugin VST3 ativo nesta cadeia (processado em tempo real e na exportação)."));
            }
            else
            {
                var grid = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, ItemWidth = 280 };
                foreach (var parameter in definition?.Parameters ?? [])
                {
                    var slider = new Slider { Header = $"{Linguagem.T(parameter.Label)}{(parameter.Unit.Length > 0 ? $" ({parameter.Unit})" : "")}", Minimum = parameter.Min, Maximum = parameter.Max, StepFrequency = parameter.Max - parameter.Min > 100 ? 1 : parameter.Max - parameter.Min > 10 ? 0.1 : 0.01, Value = MusicDsp.Param(effect, parameter.Id), Margin = new Thickness(0, 0, 12, 0) };
                    AutomationProperties.SetName(slider, $"{nomeDoEfeito}: {parameter.Label}");
                    slider.ValueChanged += (_, e) => Edit(p => ChainOf(p, effectsTarget)[index].Set(parameter.Id, e.NewValue), $"{effect.Id}-{parameter.Id}", false);
                    var (step, relative) = MusicRules.StepFor(parameter.Min, parameter.Max, parameter.Unit);
                    grid.Children.Add(Fine(slider, step, relative, $"{nomeDoEfeito}: {parameter.Label}"));
                }

                box.Children.Add(grid);
            }
            panel.Children.Add(box);
        }

        return panel;
    }

    private void AddVst3ToChain(MusicNative.PluginInfo item)
    {
        Edit(p => ChainOf(p, effectsTarget).Add(new MusicEffect
        {
            Id = NewId("fx"), Kind = "vst3", Enabled = true,
            Extra = new Dictionary<string, JsonElement>
            {
                ["caminho"] = JsonSerializer.SerializeToElement(item.Path),
                ["classe"] = JsonSerializer.SerializeToElement(item.ClassId),
                ["nome"] = JsonSerializer.SerializeToElement(item.Name),
            },
        }));
        Status(Linguagem.T("{0} adicionado à cadeia.", item.Name), InfoBarSeverity.Success);
    }

    /// <summary>
    /// A biblioteca de VST3 gratuitos e de código aberto: os incluídos já estão instalados; os
    /// extras baixam sob demanda (conferidos pelo SHA-256) e podem ser removidos.
    /// </summary>
    private UIElement BibliotecaVst3(Action? aoAtualizarLista = null)
    {
        var lista = new StackPanel { Spacing = 8 };
        lista.Children.Add(Label("Gratuitos e de código aberto, testados no host do Converter. Depois de baixar, clique em “Usar na faixa” ou escolha em “Efeitos instalados” acima. Cada um mantém a própria licença (Sobre → Avisos de terceiros)."));
        var biblioteca = App.Services.VstLibrary;
        foreach (var entrada in MusicVstLibrary.Entries)
        {
            var linha = new StackPanel { Spacing = 2 };
            linha.Children.Add(new TextBlock { Text = $"{entrada.Name} · {entrada.Group}", FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
            linha.Children.Add(Label(Linguagem.T("{0} ({1}, versão {2})", Linguagem.T(entrada.Use), entrada.License, entrada.Version)));
            var estado = Label("");
            var usar = new Button { Content = Linguagem.T("Usar na faixa") };
            var acao = new Button();
            var andamento = new ProgressBar { Maximum = 1, Width = 220, Visibility = Visibility.Collapsed };
            void Atualizar()
            {
                var instalado = biblioteca.Installed(entrada);
                usar.Visibility = instalado is not null && MusicNative.HasVst3 ? Visibility.Visible : Visibility.Collapsed;
                acao.Visibility = entrada.Preinstalled ? Visibility.Collapsed : Visibility.Visible;
                acao.Content = instalado is null ? $"Baixar ({entrada.Bytes / 1048576.0:0.0} MB)" : "Remover";
                estado.Text = entrada.Preinstalled ? (instalado is null ? "Incluído no instalador (reinstale se faltar)" : "Incluído") : instalado is null ? "Não baixado" : "Baixado";
            }
            usar.Click += async (_, _) =>
            {
                var instalado = biblioteca.Installed(entrada);
                if (instalado is null) return;
                usar.IsEnabled = false;
                try
                {
                    var encontrados = await Task.Run(() => MusicNative.ScanPlugins(instalado));
                    var escolhido = encontrados.FirstOrDefault(p => p.Name.Contains(entrada.Name, StringComparison.OrdinalIgnoreCase))
                        ?? encontrados.FirstOrDefault();
                    if (escolhido is null)
                    {
                        Status(Linguagem.T("Não foi possível carregar {0}. Clique em “Buscar plugins instalados”.", entrada.Name), InfoBarSeverity.Warning);
                        return;
                    }
                    AddVst3ToChain(escolhido);
                }
                catch (InvalidOperationException e) { Status(e.Message, InfoBarSeverity.Error); }
                finally { usar.IsEnabled = true; }
            };
            acao.Click += async (_, _) =>
            {
                acao.IsEnabled = false;
                try
                {
                    if (biblioteca.Installed(entrada) is not null)
                    {
                        biblioteca.Remove(entrada);
                        cachedVstPlugins = null;
                        aoAtualizarLista?.Invoke();
                    }
                    else
                    {
                        andamento.Visibility = Visibility.Visible;
                        await biblioteca.InstallAsync(App.Services.Http, entrada, new Progress<double>(f => andamento.Value = f), CancellationToken.None);
                        cachedVstPlugins = null;
                        aoAtualizarLista?.Invoke();
                        Status(Linguagem.T("{0} baixado e conferido. Clique em “Usar na faixa” ou escolha em “Efeitos instalados”.", entrada.Name), InfoBarSeverity.Success);
                    }
                }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException or System.Net.Http.HttpRequestException or Core.ConversionException or InvalidDataException)
                {
                    Status(e.Message, InfoBarSeverity.Error);
                }
                finally
                {
                    andamento.Visibility = Visibility.Collapsed;
                    acao.IsEnabled = true;
                    Atualizar();
                }
            };
            AutomationProperties.SetName(usar, Linguagem.T("Usar {0} na faixa", $"{entrada.Name}"));
            AutomationProperties.SetName(acao, Linguagem.T("Baixar ou remover {0}", $"{entrada.Name}"));
            Atualizar();
            linha.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { estado, usar, acao, andamento } });
            lista.Children.Add(linha);
        }
        return lista;
    }

    private UIElement CatalogoDeEfeitos()
    {
        using var stream = typeof(MusicDsp).Assembly.GetManifestResourceStream("musica-efeitos.json")
            ?? throw new InvalidOperationException("Catálogo de efeitos indisponível.");
        using var catalogo = JsonDocument.Parse(stream);
        var cadeias = new StackPanel { Spacing = 6 };
        string? grupo = null;
        foreach (var item in catalogo.RootElement.GetProperty("cadeias").EnumerateArray())
        {
            var proximoGrupo = item.GetProperty("grupo").GetString();
            if (grupo != proximoGrupo)
            {
                grupo = proximoGrupo;
                cadeias.Children.Add(Label(grupo ?? "Efeitos"));
                if (grupo == "Texturas de instrumento")
                    cadeias.Children.Add(Label("Use em solos de guitarra. Ajuste a transposição no clipe para escolher o registro."));
            }
            var efeitos = item.GetProperty("efeitos").Clone();
            var botao = new Button { Content = item.GetProperty("nome").GetString() };
            botao.Click += (_, _) => Edit(p =>
            {
                var cadeia = ChainOf(p, effectsTarget);
                foreach (var etapa in efeitos.EnumerateArray())
                {
                    var tipo = etapa.GetProperty("tipo").GetString()!;
                    var efeito = MusicDsp.NewEffect(tipo, NewId("fx"));
                    foreach (var parametro in MusicDsp.Definition(tipo)!.Parameters)
                        if (etapa.TryGetProperty(parametro.Id, out var valor))
                            efeito.Set(parametro.Id, valor.GetDouble());
                    cadeia.Add(efeito);
                }
            });
            cadeias.Children.Add(botao);
        }
        var plugins = new StackPanel { Spacing = 8 };
        Action? recarregarInstalados = null;
        if (MusicNative.HasVst3)
        {
            var instalados = new ComboBox { Header = Linguagem.T("Efeitos instalados"), PlaceholderText = Linguagem.T("Escolha um plugin VST3 instalado…"), MinWidth = 280 };
            var buscar = new Button { Content = Linguagem.T("Buscar plugins instalados") };
            var adicionar = new Button { Content = Linguagem.T("Adicionar à cadeia"), IsEnabled = false };
            void Preencher(IReadOnlyList<MusicNative.PluginInfo> lista)
            {
                instalados.ItemsSource = lista.Select(p => new ComboBoxItem { Content = p.Name, Tag = p }).ToList();
                adicionar.IsEnabled = instalados.SelectedItem is ComboBoxItem;
            }
            async Task BuscarAsync(bool avisarSeVazio)
            {
                buscar.IsEnabled = false;
                try
                {
                    var encontrados = await Task.Run(() => App.Services.VstLibrary.Scan());
                    cachedVstPlugins = encontrados;
                    Preencher(encontrados);
                    if (avisarSeVazio && encontrados.Count == 0)
                        Status("Nenhum efeito VST3 encontrado.", InfoBarSeverity.Informational);
                }
                catch (InvalidOperationException e) { Status(e.Message, InfoBarSeverity.Error); }
                finally { buscar.IsEnabled = true; }
            }
            recarregarInstalados = () => _ = BuscarAsync(avisarSeVazio: false);
            buscar.Click += async (_, _) => await BuscarAsync(avisarSeVazio: true);
            instalados.SelectionChanged += (_, _) => adicionar.IsEnabled = instalados.SelectedItem is ComboBoxItem;
            adicionar.Click += (_, _) =>
            {
                if (instalados.SelectedItem is not ComboBoxItem { Tag: MusicNative.PluginInfo item }) return;
                AddVst3ToChain(item);
            };
            if (cachedVstPlugins is not null) Preencher(cachedVstPlugins);
            else _ = BuscarAsync(avisarSeVazio: false);
            plugins.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { buscar, adicionar } });
            plugins.Children.Add(instalados);
        }
        plugins.Children.Add(BibliotecaVst3(recarregarInstalados));
        return new StackPanel
        {
            Spacing = 8,
            Children =
            {
                new Expander { Header = Linguagem.T("Cadeias prontas"), Content = cadeias },
                new Expander { Header = Linguagem.T("Plugins VST3 (biblioteca gratuita)"), Content = plugins },
            },
        };
    }

    // ==================== gravação ====================

    private UIElement RecordingView()
    {
        var panel = new StackPanel { Spacing = 8, MaxWidth = 900, HorizontalAlignment = HorizontalAlignment.Left };
        IReadOnlyList<MusicDevice> inputs;
        try
        {
            inputs = MusicAudioEngine.Inputs();
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            inputs = [];
        }

        var device = new ComboBox { Header = Linguagem.T("Entrada"), ItemsSource = new[] { "Padrão do sistema" }.Concat(inputs.Select(i => i.Name)).Append("Som do computador (loopback)").ToList(), SelectedIndex = 0, MinWidth = 320 };
        AutomationProperties.SetName(device, Linguagem.T("Dispositivo de entrada"));
        var channels = new ComboBox { Header = Linguagem.T("Canais"), ItemsSource = new[] { "Mono", "Estéreo" }, SelectedIndex = 0 };
        var open = new Button { Content = engine?.Input is null ? "Usar esta entrada" : "Trocar a entrada" };
        AutomationProperties.SetName(open, Linguagem.T("Usar esta entrada"));
        var info = Label(engine?.Input is { } current ? $"{current.Name} · {current.Channels} canal(is) · {current.DeviceRate} Hz no dispositivo" : "Nenhuma entrada aberta.");
        open.Click += (_, _) =>
        {
            try
            {
                var loopback = device.SelectedIndex == inputs.Count + 1;
                var chosen = device.SelectedIndex is > 0 && !loopback ? inputs[device.SelectedIndex - 1].Id : null;
                var result = loopback ? engine!.OpenLoopbackInput() : engine!.OpenInput(chosen, channels.SelectedIndex + 1);
                info.Text = Linguagem.T("{0} · {1} canal(is) · {2} Hz no dispositivo", $"{result.Name}", $"{result.Channels}", $"{result.DeviceRate}");
                open.Content = Linguagem.T("Trocar a entrada");
            }
            catch (Exception e) when (e is System.Runtime.InteropServices.COMException or ArgumentException or InvalidOperationException)
            {
                info.Text = Linguagem.T("Não foi possível abrir: {0}", $"{e.Message}");
            }
        };
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { device, channels, open } });
        panel.Children.Add(info);
        panel.Children.Add(Label("Use fones com fio ou uma interface de áudio. Com fone Bluetooth o atraso varia. Sem fones, deixe o MON desligado para evitar microfonia. A gravação usa WASAPI compartilhado e salva o sinal seco. A saída nativa experimental com WASAPI ou ASIO e os efeitos VST3 ficam disponíveis durante a reprodução."));
        var latency = project!.Latency.Measured
            ? $"Latência medida: {(project.Latency.Input + project.Latency.Output) * 1000 / Rate:0.0} ms de ida e volta."
            : engine?.Input is not null ? $"A tomada é alinhada pelo relógio do dispositivo: os {engine.OutputBufferMs:0} ms de buffer do Windows já são descontados. Calibre para descontar também o atraso dos conversores." : "Abra a entrada para gravar.";
        panel.Children.Add(Label(latency));
        var calibrate = new Button { Content = Linguagem.T("Calibrar com cliques") };
        AutomationProperties.SetName(calibrate, Linguagem.T("Calibrar latência"));
        calibrate.Click += async (_, _) => await CalibrateAsync();
        var adjust = new NumberBox { Header = Linguagem.T("Correção manual (ms)"), Value = Math.Round((project.Latency.Adjust ?? 0) * 1000.0 / Rate, 1), SmallChange = 0.5, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
        adjust.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) Edit(p => p.Latency.Adjust = MusicRules.Round(e.NewValue / 1000 * Rate), "ajuste", false); };
        var monitor = new CheckBox { Content = Linguagem.T("Ouvir a entrada com o transporte parado") };
        monitor.Click += (_, _) => engine?.MonitorWhileStopped(monitor.IsChecked == true);
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { calibrate, adjust, monitor } });
        var punch = new CheckBox { Content = Linguagem.T("Gravar só entre a entrada e a saída do punch (região do loop)"), IsChecked = project.Punch.Enabled, IsEnabled = project.Loop.End > project.Loop.Start };
        punch.Click += (_, _) => Edit(p => { p.Punch.Enabled = punch.IsChecked == true; p.Punch.In = p.Loop.Start; p.Punch.Out = p.Loop.End; }, rebuild: false);
        var metronomeVolume = new Slider { Header = Linguagem.T("Volume do metrônomo (dB)"), Minimum = -40, Maximum = 6, Value = project.Metronome.VolumeDb };
        metronomeVolume.ValueChanged += (_, e) => Edit(p => p.Metronome.VolumeDb = e.NewValue, "metro", false);
        var inExport = new CheckBox { Content = Linguagem.T("Metrônomo também na exportação"), IsChecked = project.Metronome.InExport };
        inExport.Click += (_, _) => Edit(p => p.Metronome.InExport = inExport.IsChecked == true, rebuild: false);
        var marker = new Button { Content = Linguagem.T("+ Marcador no cursor") };
        marker.Click += (_, _) => Edit(p => p.Markers.Add(new MusicMarker { Id = NewId("marca"), Frame = engine?.Position ?? 0, Name = $"Marca {p.Markers.Count + 1}" }));
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { punch, Fine(metronomeVolume, MusicRules.StepMetronomeDb, false, "volume do metrônomo", width: 300), inExport, marker } });
        return panel;
    }

    private async Task CalibrateAsync()
    {
        if (engine?.Input is null)
        {
            Status("Abra a entrada antes de calibrar.", InfoBarSeverity.Warning);
            return;
        }

        Status("Calibrando: deixe o microfone perto do alto-falante (ou um cabo da saída para a entrada) e fique em silêncio por 3 segundos.", InfoBarSeverity.Informational);
        long[] pulses = [12000, 36000, 60000, 84000];
        var (recorded, aligned) = await engine.CaptureClicksAsync(pulses, 2700);
        engine.SetProject(project!);
        var measured = MusicRules.MeasureLatency(recorded, [.. pulses.Select(p => p - aligned)], Rate);
        if (measured is null)
        {
            Status("Não deu para ouvir os cliques de volta. Com fones a calibração não funciona: use a estimativa ou a correção manual.", InfoBarSeverity.Warning);
            return;
        }

        Edit(p => p.Latency = new MusicLatency { Input = measured.Value, Output = 0, Measured = true, Adjust = p.Latency.Adjust });
        Status(Linguagem.T("Latência de ida e volta medida: {0} ms. As próximas tomadas entram compensadas.", $"{measured.Value * 1000.0 / Rate:0.0}"), InfoBarSeverity.Success);
    }

    // ==================== separação ====================

    private UIElement SeparationView()
    {
        var panel = new StackPanel { Spacing = 8, MaxWidth = 900, HorizontalAlignment = HorizontalAlignment.Left };
        var rockLabel = App.IsRockPrecisionStudio ? "SLT Rock Precision" : Linguagem.T("Rock · vozes e guitarras divididas");
        const string dualityLabel = "Vozes e instrumental · Duality";
        var remoto = Tools.UsesRemote;
        var duetAvailable = Tools.DuetUsable;
        var guitarAvailable = Tools.GuitarUsable;
        var modelos = new List<string>();
        if (!App.IsRockPrecisionStudio)
        {
            modelos.Add(Linguagem.T("Rápido · 4 faixas (recomendado)"));
            if (MusicTools.SupportsRoFormer) modelos.Add(Linguagem.T("Qualidade máxima · 6 faixas (experimental)"));
        }
        var rockPronto = Tools.RockUsable;
        var bateriaEspecialista = App.IsRockPrecisionStudio && MusicTools.HasRockDrumSpecialist;
        var vozesEspecialistas = App.IsRockPrecisionStudio && MusicTools.HasRockBackingSpecialist;
        if (MusicTools.SupportsRockPrecision) modelos.Add(rockLabel);
        if (App.IsRockPrecisionStudio && MusicTools.HasRockDuality) modelos.Add(dualityLabel);
        var indiceRock = modelos.IndexOf(rockLabel);
        var indiceDuality = modelos.IndexOf(dualityLabel);
        var usarRock = App.IsRockPrecisionStudio || indiceRock >= 0 && project?.Separations.LastOrDefault()?.QualityProfile == MusicTools.RockProfile;
        var modelo = new ComboBox { Header = Linguagem.T("Qualidade da separação"), ItemsSource = modelos,
            SelectedIndex = duetAvailable && rockPronto ? indiceRock : indiceDuality >= 0 ? indiceDuality : usarRock ? indiceRock : 0 };
        bool RockSelecionado() => indiceRock >= 0 && modelo.SelectedIndex == indiceRock;
        bool DualitySelecionado() => indiceDuality >= 0 && modelo.SelectedIndex == indiceDuality;
        bool PodeSeparar() => !RockSelecionado() || Tools.RockUsable;
        Button? separarBotao = null;
        var detalhes = Label("");
        // O nome técnico do motor fica em texto menor, para quem conhece o modelo.
        var motor = new TextBlock { FontSize = 11, Opacity = 0.7, TextWrapping = TextWrapping.Wrap };
        var instalado = Label("");
        var baixar = new Button { Content = Linguagem.T("Baixar modelo") };
        var apagar = new Button { Content = Linguagem.T("Excluir modelo baixado") };
        var cancelarBaixa = new Button { Content = Linguagem.T("Cancelar download"), Visibility = Visibility.Collapsed };
        var operando = false;
        var isolarVozes = new ToggleSwitch { Header = Linguagem.T("Isolar voz principal e segunda voz"), IsOn = true };
        void AtualizarControlesVoz()
        {
            bool voz = DualitySelecionado();
            isolarVozes.Visibility = voz ? Visibility.Visible : Visibility.Collapsed;
            isolarVozes.IsEnabled = voz && !operando;
        }
        void AtualizarModelo()
        {
            motor.Text = Linguagem.T("Motor {0}", DualitySelecionado() ? "Duality (Musetric)"
                : RockSelecionado() ? "Rock Precision (BS-RoFormer Mega 53)"
                : modelo.SelectedIndex == 1 ? "BS-RoFormer Mega 53" : "Spleeter");
            AtualizarControlesVoz();
            if (separarBotao is not null) separarBotao.IsEnabled = !operando && PodeSeparar();
            if (DualitySelecionado())
            {
                detalhes.Text = Linguagem.T("Separe o instrumental e escolha se quer ouvir as vozes juntas ou em pistas próprias.");
                instalado.Text = Linguagem.T("Duality local · CPU");
                baixar.Visibility = apagar.Visibility = Visibility.Collapsed;
                modelo.IsEnabled = !operando;
                return;
            }
            if (remoto && (RockSelecionado() || modelo.SelectedIndex == 1))
            {
                detalhes.Text = Linguagem.T("Este modelo roda na sua máquina remota, que baixa os pesos sozinha na primeira vez.");
                instalado.Text = "";
                baixar.Visibility = apagar.Visibility = Visibility.Collapsed;
                modelo.IsEnabled = !operando;
                return;
            }
            if (RockSelecionado())
            {
                detalhes.Text = bateriaEspecialista
                    ? "A bateria recebe uma segunda estimativa da música completa pelo SCNet."
                    : Linguagem.T("{0} MB no disco para o RoFormer. Cada divisão habilitada acrescenta uma faixa. O processamento ocorre na CPU.", $"{MusicTools.RockDownloadBytes / 1e6:0}");
                instalado.Text = Linguagem.T(Tools.RockDownloaded ? "Baixado neste computador" : "Disponível para baixar");
                baixar.Content = Linguagem.T("Baixar e instalar Rock Precision");
                baixar.Visibility = apagar.Visibility = Visibility.Visible;
                baixar.IsEnabled = !operando && !Tools.RockDownloaded;
                apagar.IsEnabled = !operando && Tools.RockDownloaded;
                modelo.IsEnabled = !operando;
                return;
            }
            baixar.Visibility = apagar.Visibility = Visibility.Visible;
            baixar.Content = Linguagem.T("Baixar modelo");
            var premium = modelo.SelectedIndex == 1;
            detalhes.Text = premium
                ? Linguagem.T("357 MB no disco. Separa guitarra e piano, além de voz, bateria, baixo e resíduo. Pode melhorar voz e baixo, com qualidade variável em guitarra. Em CPU i5-6500, 8 s de áudio levaram 5 min e atingiram cerca de 3,9 GiB de RAM. Músicas inteiras podem levar muito mais.")
                : Linguagem.T("78 MB no disco. Voz e instrumental ou quatro faixas, com guitarra e piano em Outros. Na bancada do PC, 8 s levaram cerca de 5 s e usaram cerca de 0,5 GiB de RAM. Tempos e memória variam.");
            var pronto = Tools.ModelInstalled(premium);
            instalado.Text = Linguagem.T(pronto ? "Baixado neste computador" : "Disponível para baixar");
            baixar.IsEnabled = !operando && !pronto;
            apagar.IsEnabled = !operando && pronto;
            modelo.IsEnabled = !operando;
        }
        async Task AlterarModelo(bool excluir, string? especialista = null)
        {
            var rock = RockSelecionado();
            var premium = modelo.SelectedIndex == 1;
            if (excluir && !await Confirm("Excluir o modelo baixado? As faixas já criadas ficam no projeto.")) return;
            operando = true;
            AtualizarModelo();
            using var cancelamento = new CancellationTokenSource();
            void CancelarBaixa(object sender, RoutedEventArgs e) => cancelamento.Cancel();
            cancelarBaixa.Click += CancelarBaixa;
            cancelarBaixa.Visibility = excluir ? Visibility.Collapsed : Visibility.Visible;
            try
            {
                var progresso = new Progress<double>(f => instalado.Text = Linguagem.T("Baixando · {0}", $"{f:P0}"));
                if (excluir && rock) await Tools.DeleteRockAsync(cancelamento.Token, especialista);
                else if (excluir) await Tools.DeleteModelAsync(premium, cancelamento.Token);
                else if (rock && especialista is not null) await Tools.DownloadRockSpecialistAsync(App.Services.Http, especialista, progresso, cancelamento.Token);
                else if (rock) await Tools.DownloadRockAsync(App.Services.Http, progresso, cancelamento.Token);
                else await Tools.EnsureModelAsync(App.Services.Http, progresso, cancelamento.Token, premium);
            }
            catch (OperationCanceledException) { Status("Download cancelado.", InfoBarSeverity.Informational); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or System.Net.Http.HttpRequestException or Core.ConversionException)
            { Status(e.Message, InfoBarSeverity.Error); }
            finally
            {
                cancelarBaixa.Click -= CancelarBaixa;
                cancelarBaixa.Visibility = Visibility.Collapsed;
                operando = false;
                AtualizarModelo();
            }
        }
        baixar.Click += async (_, _) => await AlterarModelo(false);
        apagar.Click += async (_, _) => await AlterarModelo(true);
        modelo.SelectionChanged += (_, _) => AtualizarModelo();
        AtualizarModelo();
        panel.Children.Add(modelo);
        if (Controls.RemoteMotorToggle.Create(() => { if (!operando) { BuildPanels(); Panels.SelectedIndex = 3; } }) is { } motorRemoto) panel.Children.Add(motorRemoto);
        panel.Children.Add(detalhes);
        panel.Children.Add(motor);
        panel.Children.Add(instalado);
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { baixar, apagar, cancelarBaixa } });
        var especialistas = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        foreach (var (chave, rotulo) in new[] { ("dueto", "Duas vozes (Dry Paint)"), ("guitarra", "Guitarra base e solo (Dry Paint)") })
        {
            var baixado = MusicTools.RockSpecialistDownloaded(chave);
            if (!baixado && MusicTools.HasRockSpecialistElsewhere(chave))
            {
                var avisoLocal = new Border
                {
                    Padding = new Thickness(10, 6, 10, 6),
                    CornerRadius = new CornerRadius(6),
                    BorderThickness = new Thickness(1),
                    BorderBrush = (Brush)Application.Current.Resources["BrandStrokeBrush"],
                    Background = (Brush)Application.Current.Resources["BrandSurfaceAltBrush"],
                    Child = new TextBlock
                    {
                        Text = Linguagem.T("{0}: em uso via pasta local", rotulo),
                        FontSize = 12,
                        VerticalAlignment = VerticalAlignment.Center,
                    },
                };
                ToolTipService.SetToolTip(avisoLocal, Linguagem.T("Modelo detectado em pasta local já instalada neste PC e reaproveitado automaticamente sem precisar baixar novamente."));
                especialistas.Children.Add(avisoLocal);
                continue;
            }
            var nome = $"{rotulo} · {MusicTools.RockSpecialistBytes(chave) / 1_000_000} MB";
            var botaoEspecialista = new Button { Content = Linguagem.T(baixado ? "Excluir {0}" : "Baixar {0}", nome) };
            botaoEspecialista.Click += async (_, _) =>
            {
                if (operando) return;
                await AlterarModelo(baixado, chave);
                if (MusicTools.RockSpecialistDownloaded(chave) != baixado)
                {
                    BuildPanels();
                    Panels.SelectedIndex = 3;
                }
            };
            especialistas.Children.Add(botaoEspecialista);
        }
        especialistas.Children.Add(new TextBlock { Text = Linguagem.T("Modelos Dry Paint por Dry Paint Dealer Undr, distribuídos com crédito ao autor."), FontSize = 12, TextWrapping = TextWrapping.Wrap, VerticalAlignment = VerticalAlignment.Center, MaxWidth = 360 });
        void AtualizarEspecialistas() => especialistas.Visibility = RockSelecionado() && !remoto ? Visibility.Visible : Visibility.Collapsed;
        modelo.SelectionChanged += (_, _) => AtualizarEspecialistas();
        AtualizarEspecialistas();
        panel.Children.Add(especialistas);
        var clips = project!.Tracks.SelectMany(t => t.Clips.Where(c => !c.Mute).Select(c => (Track: t, Clip: c))).ToList();
        if (clips.Count == 0)
        {
            panel.Children.Add(Label("Importe ou grave um áudio primeiro."));
            return panel;
        }

        // Uma opção por clipe: a faixa em cima, o clipe e a duração embaixo; nomes longos são cortados.
        var source = new RadioButtons { Header = Linguagem.T("1. Escolha o áudio"), SelectedIndex = 0, MaxWidth = 620, HorizontalAlignment = HorizontalAlignment.Left };
        foreach (var (t, c) in clips)
        {
            var text = new StackPanel { MaxWidth = 560 };
            text.Children.Add(new TextBlock { Text = t.Name, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis });
            text.Children.Add(new TextBlock { Text = $"{c.Name ?? "Clipe"} · {c.Duration / (double)Rate:0.0} s", FontSize = 12, TextTrimming = TextTrimming.CharacterEllipsis, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"] });
            ToolTipService.SetToolTip(text, $"{t.Name} — {c.Name ?? "Clipe"}");
            source.Items.Add(text);
        }

        var modes = MusicSeparation.Modes.ToList();
        var mode = new RadioButtons { Header = Linguagem.T("2. Em quantas faixas") };
        var dividirVoz = new ToggleSwitch
        {
            Header = duetAvailable ? "Isolar primeira e segunda voz · Dry Paint"
                : vozesEspecialistas ? "Separar voz principal e backing com UVR (experimental)"
                    : "Separar voz principal e backing vocal (experimental)",
            IsOn = duetAvailable,
        };
        var ocultarAusentes = new ToggleSwitch { Header = Linguagem.T("Ocultar faixas provavelmente ausentes"), IsOn = true };
        var dividirGuitarra = new ToggleSwitch { Header = Linguagem.T("Separar guitarra base e guitarra solo"), IsEnabled = guitarAvailable };
        var guitarHint = Label("Baixe o modelo de guitarra base e solo para ativar esta divisão.");
        var bateria = new ComboBox
        {
            Header = bateriaEspecialista ? "Modelo de bateria" : "Recuperação de bateria",
            ItemsSource = bateriaEspecialista
                ? new[] { "Mega 53", "50% SCNet + 50% Mega 53", "75% SCNet + 25% Mega 53", "Só SCNet" }
                : new[] { "Desligada", "Conservadora", "Equilibrada", "Máxima" },
            SelectedIndex = 2,
        };
        void AtualizarFaixas()
        {
            modes = DualitySelecionado()
                ? [isolarVozes.IsOn
                    ? new(MusicTools.RockDualityId, "Voz principal, backing e instrumental", MusicTools.RockDualityStems)
                    : new(MusicTools.RockDualityId, "Vozes e instrumental", MusicTools.RockGroupedVoiceStems)]
                : RockSelecionado()
                ? [new(MusicTools.RockProfile, "Rock Precision", MusicTools.RockStems(dividirVoz.IsOn, dividirGuitarra.IsOn))]
                : modelo.SelectedIndex == 1
                ? [new("6", "Voz, bateria, baixo, guitarra, piano e resíduo", MusicTools.ExperimentalRoFormerStems)]
                : MusicSeparation.Modes.ToList();
            mode.ItemsSource = modes.Select(m => $"{m.Stems.Count} faixas: {m.Label}").ToList();
            mode.SelectedIndex = modes.Count - 1;
            bateria.Visibility = dividirVoz.Visibility = ocultarAusentes.Visibility = RockSelecionado() ? Visibility.Visible : Visibility.Collapsed;
            dividirGuitarra.Visibility = RockSelecionado() ? Visibility.Visible : Visibility.Collapsed;
            guitarHint.Visibility = RockSelecionado() && !guitarAvailable ? Visibility.Visible : Visibility.Collapsed;
            AtualizarControlesVoz();
        }
        AtualizarFaixas();
        modelo.SelectionChanged += (_, _) => AtualizarFaixas();
        dividirVoz.Toggled += (_, _) => AtualizarFaixas();
        dividirGuitarra.Toggled += (_, _) => AtualizarFaixas();
        isolarVozes.Toggled += (_, _) => AtualizarFaixas();
        var names = Label("");
        var warning = Label("");
        var refine = new ToggleSwitch { Header = Linguagem.T("Refinar agudos (experimental)"), IsEnabled = MusicNative.IsAvailable };
        var refineHelp = Label("");
        void ShowNames()
        {
            var selected = modes[Math.Max(0, mode.SelectedIndex)];
            // No RoFormer, o refino é o Wiener do núcleo; no Spleeter, a máscara refinada.
            var duality = selected.Id == MusicTools.RockDualityId;
            refine.Visibility = refineHelp.Visibility = duality ? Visibility.Collapsed : Visibility.Visible;
            refine.IsEnabled = !duality && MusicNative.IsAvailable && (selected.Id != "6" || MusicNative.HasStemRefine);
            refineHelp.Text = selected.Id == "6"
                ? "No RoFormer, refaz os agudos (acima de 8 kHz) de cada faixa pela energia de todas: menos pratos e chiado vazando na voz. A soma das faixas continua a música original."
                : "No Spleeter, divide a oitava de cima pela energia da mistura, em vez de repetir a média.";
            names.Text = Linguagem.T("As faixas novas entram com o nome do que são: ") + string.Join(", ", selected.Stems.Select(st => MusicRules.SeparatedTrackName(st.Label, "…"))) + ".";
            if (selected.Id == "6") names.Text += Linguagem.T(" A separação pode demorar e usar vários gigabytes de RAM.");
            warning.Text = duality
                ? (isolarVozes.IsOn ? "Use Solo na voz principal ou no backing para ouvir cada pista." : "As vozes ficam juntas em uma única faixa vocal.")
                : selected.Id == MusicTools.RockProfile
                ? (duetAvailable && dividirVoz.IsOn
                    ? "O RoFormer separa a música. O Dry Paint divide apenas a faixa de vozes."
                    : vozesEspecialistas && dividirVoz.IsOn
                    ? "O backing experimental pode reter voz principal ou perder dobras. Compare com o clipe original."
                    : "Pode haver vazamento entre as faixas separadas. O clipe original fica no projeto para comparação.")
                : selected.Id == "6"
                ? "Pode haver vazamento entre as faixas separadas. A faixa original fica no projeto para comparação."
                : MusicSeparation.Warning;
        }
        ShowNames();
        mode.SelectionChanged += (_, _) => ShowNames();
        var restore = new Slider { Header = Linguagem.T("Restauração por instrumento (%)"), Minimum = 0, Maximum = 100, StepFrequency = 1, IsEnabled = MusicNative.IsAvailable };
        Controls.SliderValue.InHeader(restore);
        var clean = new ToggleSwitch { Header = Linguagem.T("Reduzir ruído nas faixas separadas"), IsOn = false };
        var cleanHelp = Label("Tira o chiado e o ruído constante que a separação costuma deixar em cada faixa (mais útil na voz). Deixe desligado se a música original já é limpa.");
        var progress = new ProgressBar { Maximum = 1, Width = 320, Visibility = Visibility.Collapsed };
        var stage = Label("");
        var run = new Button { Content = Linguagem.T("Separar"), IsEnabled = PodeSeparar(), Style = (Style)Application.Current.Resources["BrandActionButtonStyle"] };
        separarBotao = run;
        modelo.SelectionChanged += (_, _) => run.IsEnabled = !operando && PodeSeparar();
        AutomationProperties.SetName(run, Linguagem.T("Separar faixas"));
        var cancel = new Button { Content = Linguagem.T("Cancelar"), Visibility = Visibility.Collapsed };
        cancel.Click += (_, _) => work?.Cancel();
        run.Click += async (_, _) =>
        {
            if (operando) return;
            var (track, clip) = clips[Math.Max(0, source.SelectedIndex)];
            var modeId = modes[Math.Max(0, mode.SelectedIndex)].Id;
            var rock = modeId == MusicTools.RockProfile;
            var duality = modeId == MusicTools.RockDualityId;
            var detalhada = rock || duality;
            var roformer = rock || modeId == "6";
            var useDuet = rock && dividirVoz.IsOn && duetAvailable;
            var splitGuitar = rock && dividirGuitarra.IsOn && guitarAvailable;
            var modelId = duality ? MusicTools.RockDualityId : rock ? MusicTools.RockModelId
                : roformer ? MusicTools.ExperimentalRoFormerId : MusicSeparation.ModelId;
            var forcaBateria = bateria.SelectedIndex;
            var vozDividida = dividirVoz.IsOn;
            var vozComUvr = rock && vozesEspecialistas && vozDividida && !useDuet;
            var ocultar = ocultarAusentes.IsOn;
            var presenca = new Dictionary<string, string>();
            var refined = refine.IsOn;
            var intensity = (int)restore.Value;
            work = new CancellationTokenSource();
            operando = true;
            AtualizarModelo();
            run.IsEnabled = false;
            cancel.Visibility = progress.Visibility = Visibility.Visible;
            // Porcentagem e tempo na tela; o PC não dorme e a barra de tarefas mostra o andamento.
            using var background = BackgroundWork.Begin("Separando faixas");
            var estimate = new Core.Jobs.ProgressEstimate();
            void Show(string text, double fraction)
            {
                progress.Value = fraction;
                stage.Text = $"{Linguagem.Andamento(text)} · {Linguagem.Andamento(estimate.Text(fraction))}";
                background.Report(fraction);
            }
            try
            {
                if (!detalhada && !(roformer && Tools.UsesRemote))
                {
                    if (!Tools.ModelInstalled(roformer)) stage.Text = Linguagem.T("Baixando o modelo");
                    await Tools.EnsureModelAsync(App.Services.Http, new Progress<double>(f => Show("Baixando o modelo", f)), work.Token, roformer);
                }

                var folder = Path.Combine(Library.Folder(project.Id), "midias");
                var input = Library.MediaPath(project.Id, clip.Media);
                var reports = new Progress<(string Stage, double Fraction)>(p => Show(p.Stage, p.Fraction));
                var stems = (duality ? await Tools.SeparateRockDualityAsync(input, folder, Rate, reports, work.Token, isolarVozes.IsOn)
                    : rock ? await Tools.SeparateRockPrecisionAsync(input, folder, Rate, reports, work.Token,
                        forcaBateria, vozDividida, refined, presenca, useDrumSpecialist: bateriaEspecialista,
                        useBackingSpecialist: vozComUvr, useVocalDuet: useDuet, splitGuitar: splitGuitar) : roformer
                    ? await Tools.SeparateRoFormerAsync(input, folder, Rate, reports, work.Token, refined)
                    : await Tools.SeparateAsync(input, folder, modeId, Rate, reports, work.Token, refined)).ToList();
                var originals = new Dictionary<string, string>();
                if (clean.IsOn)
                {
                    // Cada faixa separada passa pela redução de ruído antes de entrar no projeto.
                    for (var k = 0; k < stems.Count; k++)
                    {
                        var (stem, raw) = stems[k];
                        stage.Text = Linguagem.T("Reduzindo o ruído: {0}", $"{stem.Label}");
                        progress.Value = (k + 0.5) / stems.Count;
                        var cleaned = Path.Combine(folder, $"{Path.GetFileNameWithoutExtension(raw)}-limpa.wav");
                        await MusicTools.ReduceNoiseAsync(raw, cleaned, Rate, work.Token);
                        if (detalhada) originals.Add(stem.Id, raw);
                        else File.Delete(raw);
                        stems[k] = (stem, cleaned);
                    }
                }
                var restored = new Dictionary<string, string>();
                if (intensity > 0)
                {
                    foreach (var (stem, raw) in stems)
                    {
                        var output = Path.Combine(folder, $"{Path.GetFileNameWithoutExtension(raw)}-restaurada.wav");
                        stage.Text = Linguagem.T("Restaurando {0}", $"{stem.Label}");
                        await MusicTools.RestoreStemAsync(raw, output, Rate, stem.Id, intensity, work.Token);
                        restored[stem.Id] = output;
                    }
                }
                var added = new List<MusicMedia>();
                var active = new List<MusicMedia>();
                Edit(p =>
                {
                    var i = p.Tracks.FindIndex(t => t.Id == track.Id);
                    if (detalhada) p.Tracks[i].Clips.Single(c => c.Id == clip.Id).Mute = true;
                    else p.Tracks[i].Mute = true;
                    var origin = p.Media.FirstOrDefault(m => m.Id == clip.Media);
                    for (var k = 0; k < stems.Count; k++)
                    {
                        var (stem, path) = stems[k];
                        var stemModel = stem.Id switch
                        {
                            "bateria" when rock && bateriaEspecialista && forcaBateria > 0 => MusicTools.RockDrumSpecialistId,
                            "voz_principal" or "backing_vocal" when useDuet => MusicTools.RockDuetId,
                            "voz_principal" or "backing_vocal" when vozComUvr => MusicTools.RockBackingSpecialistId,
                            "guitarra_base" or "guitarra_solo" when splitGuitar => MusicTools.DryPaintGuitarId,
                            _ => modelId,
                        };
                        var mediaId = NewId("stem");
                        File.Move(path, Library.MediaPath(p.Id, mediaId), true);
                        using var wav = new MappedWavSource(Library.MediaPath(p.Id, mediaId));
                        var originId = origin?.Id;
                        if (originals.TryGetValue(stem.Id, out var rawPath))
                        {
                            var rawId = NewId("stem-bruta");
                            File.Move(rawPath, Library.MediaPath(p.Id, rawId), true);
                            var rawMedia = new MusicMedia { Id = rawId, Name = $"{stem.Label} bruta.wav", SampleRate = Rate, Channels = 2,
                                Frames = wav.Frames, Origin = originId, Instrument = stem.Id, Model = stemModel, ModelVersion = "1" };
                            p.Media.Add(rawMedia);
                            added.Add(rawMedia);
                            originId = rawId;
                        }
                        var media = new MusicMedia { Id = mediaId, Name = $"{stem.Label}.wav", SampleRate = Rate, Channels = 2, Frames = wav.Frames, Origin = originId, Instrument = stem.Id, Model = stemModel, ModelVersion = "1" };
                        p.Media.Add(media);
                        added.Add(media);
                        if (restored.TryGetValue(stem.Id, out var derived))
                        {
                            var derivedId = NewId("restaurada");
                            File.Move(derived, Library.MediaPath(p.Id, derivedId), true);
                            media = new MusicMedia { Id = derivedId, Name = $"{stem.Label} restaurada.wav", SampleRate = Rate,
                                Channels = 2, Frames = wav.Frames, Origin = mediaId, Instrument = stem.Id, Model = stemModel,
                                ModelVersion = "1", Restoration = new MusicRestoration(intensity, 1) };
                            p.Media.Add(media);
                            added.Add(media);
                        }
                        active.Add(media);
                        var newTrack = MusicRules.NewTrack(NewId("faixa"), MusicRules.SeparatedTrackName(stem.Label, track.Name), i + k + 1);
                        if (rock && ocultar && !(vozComUvr && stem.Id == "backing_vocal") &&
                            presenca.GetValueOrDefault(stem.Id) == "likely_absent") newTrack.Hidden = true;
                        var c = clip.Copy();
                        c.Id = NewId("clipe");
                        c.Media = media.Id;
                        c.Name = stem.Label;
                        c.Mute = false;
                        newTrack.Clips.Add(c);
                        p.Tracks.Insert(i + k + 1, newTrack);
                    }

                    p.Separations.Add(new MusicSeparationRecord { Id = NewId("sep"), Media = clip.Media, Mode = modeId, Model = modelId,
                        Tracks = [.. active.Select(m => m.Id)], QualityProfile = detalhada ? modeId : roformer ? "maximum" : "legacy",
                        RockPrecision = rock ? new(1, MusicTools.RockModelSha256, forcaBateria, vozDividida, presenca, splitGuitar) : null,
                        MaskProfile = roformer || duality ? null : refined ? "refinada" : "classica", HighsRefined = roformer && refined ? true : null });
                });
                foreach (var media in added) LoadMedia(media);
                Status($"Pronto: {stems.Count} faixas novas abaixo de “{track.Name}”. {(detalhada ? "O clipe original ficou mudo como referência." : "A faixa original ficou muda como referência.")}{(clean.IsOn ? " O ruído de fundo foi reduzido em cada uma." : "")}", InfoBarSeverity.Success);
            }
            catch (OperationCanceledException)
            {
                Status("Separação cancelada.", InfoBarSeverity.Informational);
            }
            catch (Exception e) when (e is Core.ConversionException or IOException or System.Net.Http.HttpRequestException or Microsoft.ML.OnnxRuntime.OnnxRuntimeException)
            {
                Status(e.Message, InfoBarSeverity.Error);
            }
            finally
            {
                operando = false;
                AtualizarModelo();
                run.IsEnabled = PodeSeparar();
                cancel.Visibility = progress.Visibility = Visibility.Collapsed;
            }
        };
        panel.Children.Add(source);
        panel.Children.Add(mode);
        panel.Children.Add(dividirVoz);
        panel.Children.Add(dividirGuitarra);
        panel.Children.Add(guitarHint);
        panel.Children.Add(isolarVozes);
        panel.Children.Add(bateria);
        panel.Children.Add(ocultarAusentes);
        if (MusicNative.IsAvailable) { panel.Children.Add(refine); panel.Children.Add(refineHelp); }
        if (restore.IsEnabled) panel.Children.Add(restore);
        panel.Children.Add(names);
        panel.Children.Add(clean);
        panel.Children.Add(cleanHelp);
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { run, cancel } });
        panel.Children.Add(progress);
        panel.Children.Add(stage);
        panel.Children.Add(warning);
        panel.Children.Add(Label(remoto ? "Com o motor remoto ligado, o áudio vai só para a sua VPS ou o seu Colab e é apagado lá no fim. Os pesos são conferidos por SHA-256."
            : "A separação roda neste computador e os pesos são conferidos por SHA-256."));
        panel.Children.Add(Label("Separar músicas de outras pessoas não muda os direitos autorais delas: use em gravações suas ou que você tem direito de usar."));
        return panel;
    }

    /// <summary>
    /// Barra com − e + nas pontas: a barra para o gesto largo, os botões para o passo fino
    /// (MusicRules.FineStep, encaixado na grade do passo). Na vertical, o + fica em cima.
    /// </summary>
    internal static FrameworkElement Fine(Slider slider, double step, bool relative, string name, bool vertical = false, double width = 0)
    {
        if (!relative) slider.StepFrequency = step;
        AutomationProperties.SetName(slider, name);
        Controls.SliderValue.InHeader(slider);
        Button Step(string text, int direction, string verb)
        {
            var button = new Button { Content = Linguagem.T(text), Padding = new Thickness(8, 0, 8, 2), MinWidth = 30, VerticalAlignment = vertical ? VerticalAlignment.Center : VerticalAlignment.Bottom, HorizontalAlignment = HorizontalAlignment.Center };
            AutomationProperties.SetName(button, $"{verb} {name}");
            button.Click += (_, _) => slider.Value = MusicRules.FineStep(slider.Value, direction, step, slider.Minimum, slider.Maximum, relative);
            return button;
        }

        var minus = Step("−", -1, "Diminuir");
        var plus = Step("+", 1, "Aumentar");
        if (vertical) return new StackPanel { Spacing = 4, Children = { plus, slider, minus } };
        var grid = new Grid { ColumnSpacing = 4 };
        if (width > 0) grid.Width = width;
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        Grid.SetColumn(slider, 1);
        Grid.SetColumn(plus, 2);
        grid.Children.Add(minus);
        grid.Children.Add(slider);
        grid.Children.Add(plus);
        return grid;
    }

    // ==================== exportação ====================

    private UIElement ExportView()
    {
        var panel = new StackPanel { Spacing = 8, MaxWidth = 900, HorizontalAlignment = HorizontalAlignment.Left };
        var selectedName = project!.Tracks.FirstOrDefault(t => t.Id == selectedTrack)?.Name;
        var what = new ComboBox { Header = Linguagem.T("O quê"), ItemsSource = new List<string> { "A mistura, com o master", "Cada faixa num arquivo (stems, sem o master)" }.Concat(selectedName is null ? [] : [$"Só a faixa “{selectedName}”"]).ToList(), SelectedIndex = 0 };
        var format = new ComboBox { Header = Linguagem.T("Formato"), ItemsSource = MusicMastering.Formats.Select(f => f.Label).ToList(), SelectedIndex = 0 };
        var master = new ComboBox { Header = Linguagem.T("Master"), ItemsSource = MusicMastering.Presets.Select(p => p.Label).ToList(), SelectedIndex = 0 };
        var range = new ComboBox { Header = Linguagem.T("Trecho"), ItemsSource = new[] { "O projeto inteiro", "Só a região do loop" }, SelectedIndex = 0 };
        var tail = new CheckBox { Content = Linguagem.T("Incluir a cauda do reverb e do delay"), IsChecked = true };
        var run = new Button { Content = Linguagem.T("Exportar"), Style = (Style)Application.Current.Resources["BrandActionButtonStyle"] };
        AutomationProperties.SetName(run, Linguagem.T("Exportar música"));
        var progress = new ProgressBar { Maximum = 1, Width = 320, Visibility = Visibility.Collapsed };
        var result = Label("");
        var openInPlayer = new Button { Content = Linguagem.T("Abrir no SLT Player"), Visibility = Visibility.Collapsed };
        string? lastExportPath = null;
        openInPlayer.Click += async (_, _) =>
        {
            if (string.IsNullOrWhiteSpace(lastExportPath) || !File.Exists(lastExportPath)) return;
            Services.PlayerHandoffService.OfferReturnToPlayer(lastExportPath, "audio");
            if (App.MainWindow is MainWindow main) await main.OpenPlayerAsync([lastExportPath]);
        };
        run.Click += async (_, _) =>
        {
            if (!CanUseMusic(out var license))
            {
                Status(license, InfoBarSeverity.Warning);
                return;
            }

            run.IsEnabled = false;
            progress.Visibility = Visibility.Visible;
            using var background = BackgroundWork.Begin("Exportando a música");
            var estimate = new Core.Jobs.ProgressEstimate();
            try
            {
                var request = new MusicExportRequest(MusicMastering.Formats[format.SelectedIndex].Id, MusicMastering.Presets[master.SelectedIndex].Id, range.SelectedIndex == 1, what.SelectedIndex == 1, tail.IsChecked == true, what.SelectedIndex == 2 ? selectedTrack : null);
                var folder = Path.Combine(App.Services.OutputDirectory, "Criação musical");
                var files = await Tools.ExportAsync(project, m => Library.MediaPath(project.Id, m.Id), request, folder, new Progress<(string Stage, double Fraction)>(p => { result.Text = $"{Linguagem.Andamento(p.Stage)} · {Linguagem.Andamento(estimate.Text(p.Fraction))}"; progress.Value = p.Fraction; background.Report(p.Fraction); }), CancellationToken.None);
                result.Text = string.Join(Environment.NewLine, files.Select(f => $"{f.Path}{(f.Measures is { } m ? $" · {(double.IsFinite(m.Lufs) ? $"{m.Lufs:0.0} LUFS" : "silêncio")} · pico real {m.TruePeakDb:0.0} dBTP" : "")}"));
                lastExportPath = files.FirstOrDefault()?.Path;
                openInPlayer.Visibility = !string.IsNullOrWhiteSpace(lastExportPath) ? Visibility.Visible : Visibility.Collapsed;
                Status(Linguagem.T("Exportado em {0}", folder), InfoBarSeverity.Success);
            }
            catch (Exception e) when (e is Core.ConversionException or IOException)
            {
                result.Text = Linguagem.Andamento(e.Message);
            }
            finally
            {
                run.IsEnabled = true;
                progress.Visibility = Visibility.Collapsed;
            }
        };
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { what, format, master, range } });
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { tail, run, progress } });
        panel.Children.Add(result);
        panel.Children.Add(openInPlayer);
        panel.Children.Add(Label("WAV de 16 e 24 bits leva dither; o float32 não. FLAC, MP3, AAC e Opus saem pelo FFmpeg. Nenhum alvo de volume é imposto: escolha o master pela finalidade e confira a medida."));
        return panel;
    }
}
