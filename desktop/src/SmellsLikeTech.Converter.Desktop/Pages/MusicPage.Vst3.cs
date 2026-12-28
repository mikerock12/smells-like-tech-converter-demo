using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class MusicPage
{
    private sealed record VstOption(double Value, string Text)
    {
        public override string ToString() => Text;
    }

    private MusicNative.Plugin? activeVstPlugin;
    private DispatcherTimer? vstSyncTimer;
    private string? activeVstTarget;
    private string? activeVstEffect;
    private bool activeVstChanged;
    private bool activeVstEditorUsed;
    private bool syncingVstControls;

    private async Task ShowVst3Configuration(string target, string effectId)
    {
        if (project is null || !MusicNative.HasVst3Configuration) return;
        var effect = ChainOf(project, target).FirstOrDefault(e => e.Id == effectId);
        if (effect is null) return;
        CloseVst3Configuration();
        MusicNative.Plugin? plugin = null;
        try
        {
            plugin = MusicVst3.Open(effect, Rate);
            var name = effect.Extra?.TryGetValue("nome", out var json) == true
                ? json.GetString() ?? "VST3" : "VST3";
            var parametersHost = new StackPanel { Spacing = 10 };
            var refreshers = new Dictionary<uint, Action<double>>();
            var latest = plugin.Parameters().Where(p => !p.IsReadOnly).ToDictionary(p => p.Id, p => p.Value);
            var search = new TextBox { PlaceholderText = Linguagem.T("Buscar parâmetro…"), Width = 360 };
            var nativeEditor = new Button
            {
                Content = Linguagem.T("Abrir interface do plugin"),
                IsEnabled = plugin.HasEditor,
            };
            AutomationProperties.SetName(nativeEditor, Linguagem.T("Abrir interface de {0}", name));
            var reset = new Button { Content = Linguagem.T("Restaurar padrões") };
            var status = Label(Linguagem.T("{0} parâmetros · latência {1} amostras", plugin.Parameters().Count, plugin.Latency));
            var dialog = new ContentDialog
            {
                Title = name,
                CloseButtonText = Linguagem.T("Fechar"),
                XamlRoot = XamlRoot,
            };

            void RenderParameters()
            {
                parametersHost.Children.Clear();
                refreshers.Clear();
                var parameters = plugin.Parameters();
                var visible = parameters.Where(p => string.IsNullOrWhiteSpace(search.Text) ||
                    p.Name.Contains(search.Text.Trim(), StringComparison.CurrentCultureIgnoreCase)).ToList();
                if (visible.Count == 0)
                {
                    parametersHost.Children.Add(Label("Nenhum parâmetro encontrado."));
                    return;
                }
                foreach (var parameter in visible)
                {
                    var id = parameter.Id;
                    var title = parameter.Name + (parameter.Units.Length > 0 ? $" ({parameter.Units})" : "");
                    if (parameter.IsReadOnly)
                    {
                        parametersHost.Children.Add(new TextBlock
                        {
                            Text = $"{title}: {parameter.ValueText}",
                            TextWrapping = TextWrapping.Wrap,
                            Opacity = 0.7,
                        });
                        continue;
                    }

                    void SetValue(double value, string merge)
                    {
                        if (syncingVstControls) return;
                        try
                        {
                            plugin.SetParameter(id, value);
                            latest[id] = value;
                            activeVstChanged = true;
                            Edit(_ => MusicVst3.SetParameter(effect, id, value), merge, rebuild: false);
                        }
                        catch (InvalidOperationException exception) { Status(exception.Message, InfoBarSeverity.Error); }
                    }

                    if (parameter.StepCount == 1)
                    {
                        var toggle = new CheckBox { Content = title, IsChecked = parameter.Value >= 0.5 };
                        AutomationProperties.SetName(toggle, title);
                        toggle.Click += (_, _) => SetValue(toggle.IsChecked == true ? 1 : 0, $"vst3-{effectId}-{id}");
                        refreshers[id] = value => toggle.IsChecked = value >= 0.5;
                        parametersHost.Children.Add(toggle);
                        continue;
                    }

                    if (parameter.IsDiscrete && parameter.StepCount <= 64)
                    {
                        var options = Enumerable.Range(0, parameter.StepCount + 1)
                            .Select(i => new VstOption(i / (double)parameter.StepCount,
                                plugin.FormatParameter(id, i / (double)parameter.StepCount)))
                            .ToList();
                        var combo = new ComboBox
                        {
                            Header = title,
                            ItemsSource = options,
                            SelectedIndex = Math.Clamp((int)Math.Round(parameter.Value * parameter.StepCount), 0, parameter.StepCount),
                            MinWidth = 320,
                            HorizontalAlignment = HorizontalAlignment.Left,
                        };
                        AutomationProperties.SetName(combo, title);
                        combo.SelectionChanged += (_, _) =>
                        {
                            if (combo.SelectedItem is VstOption option) SetValue(option.Value, $"vst3-{effectId}-{id}");
                        };
                        refreshers[id] = value =>
                        {
                            var index = Math.Clamp((int)Math.Round(value * parameter.StepCount), 0, parameter.StepCount);
                            if (combo.SelectedIndex != index) combo.SelectedIndex = index;
                        };
                        parametersHost.Children.Add(combo);
                        continue;
                    }

                    var slider = new Slider { Minimum = 0, Maximum = 1, Value = parameter.Value, MinWidth = 360 };
                    Controls.SliderValue.InHeader(slider, value =>
                    {
                        try { return plugin.FormatParameter(id, value); }
                        catch (InvalidOperationException) { return Controls.SliderValue.Percent(value); }
                    });
                    var step = parameter.IsDiscrete ? 1.0 / parameter.StepCount : 0.001;
                    slider.ValueChanged += (_, e) => SetValue(e.NewValue, $"vst3-{effectId}-{id}");
                    refreshers[id] = value =>
                    {
                        if (Math.Abs(slider.Value - value) > 1e-9) slider.Value = value;
                    };
                    parametersHost.Children.Add(Fine(slider, step, false, $"{name}: {title}"));
                }
            }

            search.TextChanged += (_, _) => RenderParameters();
            nativeEditor.Click += (_, _) =>
            {
                try
                {
                    var owner = App.MainWindow is null ? 0 : WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow);
                    plugin.OpenEditor(owner, $"{name} — Smells Like Tech");
                    activeVstEditorUsed = true;
                    nativeEditor.Content = Linguagem.T("Interface do plugin aberta");
                }
                catch (InvalidOperationException exception) { Status(exception.Message, InfoBarSeverity.Error); }
            };
            reset.Click += (_, _) =>
            {
                try
                {
                    Edit(_ => MusicVst3.ResetAll(plugin, effect), rebuild: false);
                    activeVstChanged = true;
                    latest = plugin.Parameters().Where(p => !p.IsReadOnly).ToDictionary(p => p.Id, p => p.Value);
                    RenderParameters();
                }
                catch (InvalidOperationException exception) { Status(exception.Message, InfoBarSeverity.Error); }
            };

            RenderParameters();
            var content = new StackPanel
            {
                Spacing = 10,
                Children =
                {
                    Label("Ajuste os parâmetros abaixo ou abra a interface original. As configurações ficam no projeto e valem na reprodução e na exportação."),
                    new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { nativeEditor, reset } },
                    status,
                    search,
                    new ScrollViewer { Content = parametersHost, MaxHeight = 480, VerticalScrollBarVisibility = ScrollBarVisibility.Auto },
                },
            };
            dialog.Content = content;
            activeVstPlugin = plugin;
            activeVstTarget = target;
            activeVstEffect = effectId;
            activeVstChanged = false;
            activeVstEditorUsed = false;
            vstSyncTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(200) };
            vstSyncTimer.Tick += (_, _) =>
            {
                if (activeVstPlugin != plugin) return;
                try
                {
                    var changed = plugin.Parameters().Where(p => !p.IsReadOnly && latest.TryGetValue(p.Id, out var value) &&
                        Math.Abs(value - p.Value) > 1e-9).ToList();
                    if (changed.Count > 0)
                    {
                        activeVstChanged = true;
                        Edit(_ =>
                        {
                            foreach (var parameter in changed) MusicVst3.SetParameter(effect, parameter.Id, parameter.Value);
                        }, $"vst3-editor-{effectId}", rebuild: false);
                        syncingVstControls = true;
                        try
                        {
                            foreach (var parameter in changed)
                            {
                                latest[parameter.Id] = parameter.Value;
                                if (refreshers.TryGetValue(parameter.Id, out var refresh)) refresh(parameter.Value);
                            }
                        }
                        finally { syncingVstControls = false; }
                    }
                    if (activeVstEditorUsed)
                        nativeEditor.Content = plugin.IsEditorOpen
                            ? Linguagem.T("Interface do plugin aberta")
                            : Linguagem.T("Abrir interface do plugin novamente");
                }
                catch (InvalidOperationException exception) { Status(exception.Message, InfoBarSeverity.Error); }
            };
            vstSyncTimer.Start();
            await dialog.ShowAsync();
        }
        catch (Exception exception) when (exception is InvalidOperationException or InvalidDataException or PlatformNotSupportedException)
        {
            Status(Linguagem.T("Não foi possível configurar o VST3: {0}", Linguagem.Andamento(exception.Message)), InfoBarSeverity.Error);
            plugin?.Dispose();
        }
        finally
        {
            if (ReferenceEquals(activeVstPlugin, plugin)) CloseVst3Configuration();
        }
    }

    private void CloseVst3Configuration()
    {
        vstSyncTimer?.Stop();
        vstSyncTimer = null;
        var plugin = activeVstPlugin;
        activeVstPlugin = null;
        if (plugin is null) return;
        try
        {
            if (project is not null && activeVstTarget is not null && activeVstEffect is not null &&
                (activeVstChanged || activeVstEditorUsed) &&
                ChainOf(project, activeVstTarget).FirstOrDefault(e => e.Id == activeVstEffect) is { } effect)
                Edit(_ => MusicVst3.Capture(plugin, effect), rebuild: false);
        }
        catch (Exception exception) when (exception is InvalidOperationException or InvalidDataException)
        {
            Status(Linguagem.T("Não foi possível guardar a configuração do VST3: {0}", Linguagem.Andamento(exception.Message)), InfoBarSeverity.Warning);
        }
        finally
        {
            try { plugin.Dispose(); }
            catch (InvalidOperationException exception)
            {
                Status(Linguagem.T("Não foi possível fechar a interface do VST3: {0}", Linguagem.Andamento(exception.Message)), InfoBarSeverity.Warning);
            }
            activeVstTarget = activeVstEffect = null;
            activeVstChanged = activeVstEditorUsed = false;
        }
    }
}
