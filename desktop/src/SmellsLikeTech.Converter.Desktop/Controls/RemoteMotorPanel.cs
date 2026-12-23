using System.Globalization;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Infrastructure.Remote;
using Windows.ApplicationModel.DataTransfer;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>
/// Configurações › Motor remoto: a VPS ou o Colab do próprio cliente como motor dos modelos
/// pesados. Mostra a conexão, a máquina ao vivo e, no Colab, as CCUs e o tempo que resta.
/// </summary>
public sealed class RemoteMotorPanel : UserControl
{
    private readonly RemoteMotorService motor;
    private readonly StackPanel root = new() { Spacing = 14 };
    private readonly StackPanel form = new() { Spacing = 10 };
    private readonly StackPanel live = new() { Spacing = 8 };
    private readonly InfoBar state = new() { IsOpen = true, IsClosable = false };
    private readonly ProgressBar stateBar = new() { Maximum = 1, MaxWidth = 560, HorizontalAlignment = HorizontalAlignment.Stretch };
    private readonly ToggleSwitch use = new();
    private readonly TextBlock problem = Text("");
    private readonly TextBlock history = Text("");
    private CancellationTokenSource? work;
    private bool filling, awaitingCode;
    private string formShape = "";

    public RemoteMotorPanel(RemoteMotorService motor)
    {
        this.motor = motor;
        Content = root;
        root.Children.Add(Text("Use a sua própria máquina para os modelos pesados: separar as faixas das músicas (RoFormer, Rock Precision, Dry Paint), recuperar áudio (Apollo) e transcrever (Whisper). O áudio vai direto deste computador para ela, por conexão SSH criptografada, e é apagado quando o trabalho termina. Nenhum servidor da Smells Like Tech recebe o arquivo."));
        var kind = new RadioButtons { MaxColumns = 2, SelectedIndex = (int)motor.Settings.Kind };
        kind.Items.Add(Linguagem.T("Minha VPS (Linux, por SSH)"));
        kind.Items.Add(Linguagem.T("Google Colab (minha conta)"));
        AutomationProperties.SetName(kind, Linguagem.T("Máquina"));
        kind.SelectionChanged += async (_, _) =>
        {
            if (filling || kind.SelectedIndex < 0 || kind.SelectedIndex == (int)motor.Settings.Kind) return;
            if (motor.Status.Colab.Lease.Open && motor.Settings.Kind == RemoteKind.Colab)
            {
                Problem("Desligue a máquina do Colab antes de trocar.");
                (filling, kind.SelectedIndex) = (true, (int)motor.Settings.Kind);
                filling = false;
                return;
            }
            awaitingCode = false;
            await RunAsync(_ => motor.SaveAsync(motor.Settings with { Kind = (RemoteKind)kind.SelectedIndex, Enabled = false }));
            if (motor.Settings.Kind == RemoteKind.Colab && motor.Status.Colab.Installed) await RunAsync(motor.RefreshColabAsync);
        };
        root.Children.Add(kind);
        AutomationProperties.SetLiveSetting(state, AutomationLiveSetting.Polite);
        root.Children.Add(state);
        root.Children.Add(stateBar);
        use.Toggled += async (_, _) => { if (!filling) await RunAsync(_ => motor.SaveAsync(motor.Settings with { Enabled = use.IsOn })); };
        root.Children.Add(use);
        problem.Foreground = Brush("BrandAmberBrush");
        AutomationProperties.SetLiveSetting(problem, AutomationLiveSetting.Assertive);
        root.Children.Add(problem);
        root.Children.Add(live);
        root.Children.Add(form);
        root.Children.Add(new Expander { Header = Linguagem.T("Registro da máquina"), Content = history, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Left });
        Loaded += async (_, _) =>
        {
            motor.Changed += OnChanged;
            Refresh();
            if (motor.Settings.Kind == RemoteKind.Colab && motor.Status.Colab is { Installed: true, Account: ColabAccountState.Unknown }) await RunAsync(motor.RefreshColabAsync);
        };
        Unloaded += (_, _) => { motor.Changed -= OnChanged; motor.CancelColabLogin(); };
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(Refresh);

    private static Brush Brush(string key) => (Brush)Application.Current.Resources[key];

    private static TextBlock Text(string text, bool strong = false) => new()
    {
        Text = Linguagem.T(text), TextWrapping = TextWrapping.Wrap, FontSize = strong ? 14 : 12, IsTextSelectionEnabled = true,
        FontWeight = strong ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal, Foreground = Brush(strong ? "BrandTextBrush" : "BrandTextMutedBrush"),
    };

    private static StackPanel Row(params UIElement[] items)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        foreach (var item in items) row.Children.Add(item);
        return row;
    }

    private Button Action(string text, Func<CancellationToken, Task> run, bool main = false, bool enabled = true)
    {
        var button = new Button { Content = Linguagem.T(text), IsEnabled = enabled };
        if (main) button.Style = (Style)Application.Current.Resources["BrandActionButtonStyle"];
        button.Click += async (_, _) => await RunAsync(run);
        return button;
    }

    private void Problem(string text)
    {
        problem.Text = Linguagem.T(text);
        problem.Visibility = text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    /// <summary>Uma ação por vez; o erro aparece no cartão em vez de derrubar a tela.</summary>
    private async Task RunAsync(Func<CancellationToken, Task> run)
    {
        if (work is not null) return;
        using var cancel = new CancellationTokenSource();
        work = cancel;
        Problem("");
        Refresh();
        try { await run(cancel.Token); }
        catch (OperationCanceledException) { }
        catch (Exception e) when (e is ConversionException or IOException or HttpRequestException or TimeoutException or UnauthorizedAccessException or InvalidOperationException or System.ComponentModel.Win32Exception)
        {
            Problem(e.Message);
        }
        finally
        {
            work = null;
            Refresh();
        }
    }

    private Task<ContentDialogResult> AskAsync(string title, UIElement content, string yes, string no = "Cancelar") => new ContentDialog
    {
        Title = Linguagem.T(title), Content = content, PrimaryButtonText = Linguagem.T(yes), CloseButtonText = Linguagem.T(no), DefaultButton = ContentDialogButton.Close, XamlRoot = XamlRoot,
    }.ShowAsync().AsTask();

    // ------------------------------------------------------------ situação

    private void Refresh()
    {
        var (status, colab) = (motor.Status, motor.Settings.Kind == RemoteKind.Colab);
        var name = Linguagem.T(colab ? "Colab" : "VPS");
        (state.Severity, state.Title, state.Message) = status.Phase switch
        {
            RemotePhase.Ready => (InfoBarSeverity.Success, Linguagem.T(colab ? "Colab conectado e pronto para ser usado como motor dos modelos" : "VPS conectada e pronta para ser usada como motor dos modelos"),
                status.Machine?.Label ?? ""),
            RemotePhase.Working => (InfoBarSeverity.Success, Linguagem.T(colab ? "Colab trabalhando" : "VPS trabalhando"), status.Machine?.Label ?? ""),
            RemotePhase.Connecting => (InfoBarSeverity.Informational, Linguagem.T(status.Message), ""),
            RemotePhase.Preparing => (InfoBarSeverity.Informational, Linguagem.T(status.Message), Linguagem.T("O preparo acontece só na primeira vez.")),
            RemotePhase.Failed => (InfoBarSeverity.Error, Linguagem.T("{0} sem conexão", name), Linguagem.T(status.Message)),
            _ when status.Message.Length > 0 => (InfoBarSeverity.Informational, Linguagem.T(status.Message), ""),
            _ when !colab && motor.Host is not null && motor.IsTrusted => (InfoBarSeverity.Informational, Linguagem.T("VPS configurada"), Linguagem.T("Ela conecta sozinha quando um trabalho começar, ou agora pelo botão Conectar.")),
            _ => (InfoBarSeverity.Informational, Linguagem.T(colab ? "Nenhuma máquina do Colab ligada" : "Nenhuma VPS conectada"), Linguagem.T("Os modelos rodam neste computador.")),
        };
        var busy = status.Phase is RemotePhase.Connecting or RemotePhase.Preparing || work is not null;
        stateBar.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        stateBar.IsIndeterminate = status.Fraction is null;
        stateBar.Value = status.Fraction ?? 0;
        filling = true;
        use.Header = Linguagem.T(colab ? "Rodar os modelos pesados no meu Colab" : "Rodar os modelos pesados na minha VPS");
        use.IsOn = motor.Settings.Enabled;
        use.IsEnabled = motor.Configured || motor.Settings.Enabled;
        filling = false;
        history.Text = string.Join("\n", motor.Events.Reverse());
        BuildLive(status);
        // O formulário só é refeito quando muda de forma: quem está digitando não perde o texto.
        var shape = string.Join('|', motor.Settings.Kind, status.Colab.Installed, status.Colab.Account, status.Colab.Lease.State, awaitingCode, status.Phase, work is not null, motor.IsTrusted, status.Colab.Usage?.Balance);
        if (shape == formShape) return;
        formShape = shape;
        form.Children.Clear();
        if (colab) BuildColab(status.Colab);
        else BuildVps(status);
    }

    private static string Time(double seconds) => seconds >= 3600 ? $"{(int)(seconds / 3600)} h {(int)(seconds % 3600 / 60)} min" : seconds >= 90 ? $"{seconds / 60:0} min" : $"{seconds:0} s";
    private static string Gb(double bytes) => $"{bytes / (1L << 30):0.0} GB";

    private void Meter(string label, double fraction, string value)
    {
        var line = new Grid { ColumnSpacing = 10, MaxWidth = 560, HorizontalAlignment = HorizontalAlignment.Left };
        foreach (var width in new[] { 130, 200, 230 }) line.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(width) });
        var bar = new ProgressBar { Maximum = 1, Value = Math.Clamp(double.IsFinite(fraction) ? fraction : 0, 0, 1), VerticalAlignment = VerticalAlignment.Center };
        var number = Text(value);
        AutomationProperties.SetName(bar, $"{Linguagem.T(label)}: {value}");
        Grid.SetColumn(bar, 1);
        Grid.SetColumn(number, 2);
        line.Children.Add(Text(label));
        line.Children.Add(bar);
        line.Children.Add(number);
        live.Children.Add(line);
    }

    private void BuildLive(RemoteStatus status)
    {
        live.Children.Clear();
        if (status.Work is { } job)
        {
            live.Children.Add(Text("Trabalho em andamento", strong: true));
            Meter("Andamento", job.Fraction, $"{job.Fraction:P0}{(job.SecondsLeft is > 1 and { } left ? " · " + Linguagem.T("faltam ~{0}", Time(left)) : "")}");
            live.Children.Add(Text($"{job.Stage} · {Linguagem.T("há {0}", Time((DateTimeOffset.UtcNow - job.StartedAt).TotalSeconds))}"));
        }
        if (motor.Settings.Kind == RemoteKind.Colab && status.Colab is { Lease.Open: true } c)
        {
            live.Children.Add(Text("Unidades de computação (CCUs)", strong: true));
            var limits = motor.Settings.Limits;
            Meter("Gasto desta máquina", c.Lease.Spent / limits.SessionCap, Linguagem.T("{0} de {1} CCUs", $"{c.Lease.Spent:0.00}", $"{limits.SessionCap:0.##}"));
            var up = (DateTimeOffset.UtcNow - c.Lease.StartedAt).TotalSeconds;
            Meter("Tempo ligada", up / 60 / limits.MaxMinutes, Linguagem.T("{0} de {1}", Time(up), Time(limits.MaxMinutes * 60)));
            if (c.Usage is { } u) live.Children.Add(Text(Linguagem.T("Saldo: {0} CCUs · taxa: {1} CCU/h · lido às {2}", $"{u.Balance:0.00}", $"{c.Rate:0.00}", u.At.ToLocalTime().ToString("HH:mm", CultureInfo.InvariantCulture))));
            if (c.MinutesLeft > 0) live.Children.Add(Text(Linguagem.T("Desliga sozinha em até {0}, pelo primeiro limite que chegar.", Time(c.MinutesLeft * 60))));
            if (c.OtherMachines) live.Children.Add(Text("Há outra máquina ligada nesta conta do Colab: a taxa e o saldo somam todas. O Converter só desliga a dele."));
        }
        if (status.Machine is { } m && m.RamTotal > 0)
        {
            live.Children.Add(Text("Máquina ao vivo", strong: true));
            if (m is { UsesGpu: true, GpuUse: { } gpu })
            {
                Meter("GPU", gpu / 100, string.Join(" · ", new[] { $"{gpu:0}%", m.GpuTemperature is { } t ? $"{t:0} °C" : null, m.GpuPower is { } w ? $"{w:0} W" : null }.OfType<string>()));
                if (m is { GpuMemory: { } used, GpuMemoryTotal: > 0 and { } total }) Meter("Memória da GPU", used / total, $"{Gb(used)} / {Gb(total)}");
            }
            if (m.CpuUse is { } cpu) Meter("CPU", cpu / 100, $"{cpu:0}% · {Linguagem.T("{0} núcleos", m.Cpus)}");
            Meter("Memória", m.Ram / m.RamTotal, $"{Gb(m.Ram)} / {Gb(m.RamTotal)}");
            if (m.DiskTotal > 0) Meter("Disco", m.Disk / m.DiskTotal, $"{Gb(m.Disk)} / {Gb(m.DiskTotal)}");
        }
        if (status.Machine is { UsesGpu: false })
            live.Children.Add(Text("Esta máquina está usando a CPU. O ganho depende do processador dela; com GPU NVIDIA a diferença é muito maior."));
        live.Visibility = live.Children.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    // ------------------------------------------------------------ VPS

    private void BuildVps(RemoteStatus status)
    {
        var settings = motor.Settings;
        var free = work is null && status.Phase is not RemotePhase.Working;
        var host = new TextBox { Header = Linguagem.T("Endereço da VPS"), PlaceholderText = "203.0.113.10", Text = settings.Host, Width = 260, IsEnabled = free };
        var user = new TextBox { Header = Linguagem.T("Usuário"), Text = settings.User, Width = 130, IsEnabled = free };
        var port = new NumberBox { Header = Linguagem.T("Porta SSH"), Minimum = 1, Maximum = 65535, Value = settings.Port, Width = 110, IsEnabled = free };
        var key = new TextBox { Header = Linguagem.T("Arquivo de chave SSH (opcional)"), PlaceholderText = Linguagem.T("Vazio: a chave criada pelo Converter"), Text = settings.KeyPath, Width = 420, IsEnabled = free };
        var pick = new Button { Content = Linguagem.T("Procurar"), VerticalAlignment = VerticalAlignment.Bottom, IsEnabled = free };
        pick.Click += (_, _) =>
        {
            if (NativeFileDialog.PickFile(WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow), Linguagem.T("Escolher a chave SSH"), [new FileDialogFilter(Linguagem.T("Todos os arquivos"), [])]) is { } path) key.Text = path;
        };
        Task SaveAsync()
        {
            var text = host.Text.Trim();
            var parsed = RemoteHost.Parse(text, user.Text, double.IsFinite(port.Value) ? (int)port.Value : 22)
                ?? throw new ConversionException("remote_host", Linguagem.T("Informe o endereço da VPS, por exemplo 203.0.113.10 ou usuario@servidor."));
            return motor.SaveAsync(motor.Settings with { Host = parsed.Host, User = parsed.User, Port = parsed.Port, KeyPath = key.Text.Trim() });
        }

        form.Children.Add(Text("1. Endereço", strong: true));
        form.Children.Add(Row(host, user, port));
        form.Children.Add(Row(key, pick));
        form.Children.Add(Text("2. Autorizar este computador", strong: true));
        form.Children.Add(Text("Copie o comando e cole no terminal da VPS, uma vez. Ele autoriza só a chave deste computador, sem abrir portas. O Converter não pede nem guarda a senha da VPS."));
        form.Children.Add(Row(Action("Copiar comando de autorização", async token =>
        {
            var command = await motor.AuthorizeCommandAsync(token);
            var package = new DataPackage();
            package.SetText(command);
            Clipboard.SetContent(package);
            Problem("Comando copiado. Cole no terminal da VPS e depois clique em Conectar.");
        }, enabled: free)));
        form.Children.Add(Text("3. Conectar", strong: true));
        form.Children.Add(Text("Na primeira vez, o Converter instala o motor na pasta .slt-converter do seu usuário, sem precisar de administrador. São necessários uns 2,5 GB livres, ou 9 GB com GPU NVIDIA. Os modelos são baixados pela própria VPS quando forem usados."));
        var buttons = new List<UIElement>();
        if (work is not null)
        {
            var stop = new Button { Content = Linguagem.T("Cancelar") };
            stop.Click += (_, _) => work?.Cancel();
            buttons.Add(stop);
        }
        else if (motor.Connected) buttons.Add(Action("Desconectar", _ => motor.DisconnectAsync(), enabled: free));
        else
            buttons.Add(Action("Conectar", async token =>
            {
                await SaveAsync();
                if (!motor.IsTrusted && !await ConfirmIdentityAsync(changed: false, token)) return;
                try { await motor.ConnectAsync(token); }
                catch (ConversionException e) when (e.Code == "remote_host_changed")
                {
                    if (!await ConfirmIdentityAsync(changed: true, token)) throw;
                    await motor.ConnectAsync(token);
                }
                if (!motor.Settings.Enabled) await motor.SaveAsync(motor.Settings with { Enabled = true });
            }, main: true));
        if (motor.IsTrusted && free)
            buttons.Add(Action("Remover o motor da VPS", async token =>
            {
                if (await AskAsync("Remover o motor da VPS?", Text("Apaga a pasta .slt-converter da VPS, com o motor e os modelos baixados. O resto da VPS não muda."), "Remover") != ContentDialogResult.Primary) return;
                await motor.UninstallAsync(token);
                await motor.SaveAsync(motor.Settings with { Enabled = false });
            }));
        form.Children.Add(Row([.. buttons]));
    }

    private async Task<bool> ConfirmIdentityAsync(bool changed, CancellationToken token)
    {
        var identity = await motor.ScanAsync(token);
        var body = new StackPanel { Spacing = 10 };
        if (changed) body.Children.Add(Text("A identidade desta VPS mudou desde a última conexão. Isso é normal se você reinstalou o servidor. Se não reinstalou, não continue: alguém pode estar no meio da conexão."));
        body.Children.Add(Text("Confira se esta é a impressão digital da sua VPS. O painel do provedor costuma mostrar, ou rode nela:"));
        body.Children.Add(new TextBlock { Text = "ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub", FontFamily = new FontFamily("Consolas"), FontSize = 12, IsTextSelectionEnabled = true, TextWrapping = TextWrapping.Wrap });
        body.Children.Add(new TextBlock { Text = $"{motor.Host}\n{identity.KeyType}\n{identity.Sha256}", FontFamily = new FontFamily("Consolas"), IsTextSelectionEnabled = true, TextWrapping = TextWrapping.Wrap });
        if (await AskAsync(changed ? "A identidade da VPS mudou" : "Confiar nesta VPS?", body, "É a minha VPS") != ContentDialogResult.Primary) return false;
        motor.Trust(identity);
        return true;
    }

    // ------------------------------------------------------------ Colab

    private void BuildColab(ColabStatus colab)
    {
        var free = work is null;
        if (!colab.Installed)
        {
            form.Children.Add(Text("1. Instalar o Colab CLI", strong: true));
            form.Children.Add(Text("É o programa oficial do Google que liga e desliga as máquinas do Colab. Ele fica só na pasta do Converter."));
            form.Children.Add(Row(Action("Instalar o Colab CLI do Google", motor.InstallColabAsync, main: true, enabled: free)));
            return;
        }
        if (colab.Account != ColabAccountState.SignedIn && !colab.Lease.Open)
        {
            form.Children.Add(Text("Conta do Google", strong: true));
            form.Children.Add(Text("O login acontece na página do Google, no seu navegador. O Google mostra um código: copie e cole aqui. O acesso fica guardado pelo Colab CLI no Gerenciador de Credenciais do Windows e vale também para outros programas que usam esse CLI, como o SLT Studio."));
            var enter = Action("Entrar com o Google", async token =>
            {
                if (await motor.StartColabLoginAsync(token) is { } url)
                {
                    awaitingCode = await Windows.System.Launcher.LaunchUriAsync(new Uri(url));
                    if (!awaitingCode) throw new ConversionException("colab_login", Linguagem.T("O navegador não abriu. Tente de novo."));
                }
                else await motor.RefreshColabAsync(token);
            }, main: !awaitingCode, enabled: free);
            if (!awaitingCode) { form.Children.Add(Row(enter, Action("Conferir a conta", motor.RefreshColabAsync, enabled: free))); return; }
            var code = new PasswordBox { Header = Linguagem.T("Código mostrado pelo Google"), Width = 420, IsEnabled = free };
            form.Children.Add(code);
            form.Children.Add(Row(Action("Confirmar código", async token =>
            {
                var typed = code.Password;
                code.Password = "";
                try { await motor.FinishColabLoginAsync(typed, token); }
                finally { awaitingCode = false; }
            }, main: true, enabled: free), enter));
            return;
        }

        if (colab.Lease.Open)
        {
            if (colab.Lease.State == "desconhecida") form.Children.Add(Text("Não foi possível confirmar o estado da máquina do Colab. Para não gastar CCUs, abra colab.research.google.com › Ambiente de execução › Gerenciar sessões e encerre a máquina."));
            // Sempre disponível, mesmo com outra ação em curso: é o botão que para de gastar.
            var stop = new Button { Content = Linguagem.T("Desligar a máquina do Colab"), Style = (Style)Application.Current.Resources["BrandActionButtonStyle"] };
            stop.Click += async (_, _) =>
            {
                stop.IsEnabled = false;
                if (work is { } running) await running.CancelAsync();
                try { await motor.StopColabAsync(); }
                catch (ConversionException e) { Problem(e.Message); }
                stop.IsEnabled = true;
            };
            form.Children.Add(Row(motor.Connected || colab.Lease.State != "ativa" ? [stop] : [stop, Action("Conectar", motor.ConnectAsync, enabled: free)]));
            form.Children.Add(Text("Enquanto a máquina está ligada ela gasta CCUs, mesmo sem trabalho. O Converter a desliga ao fechar, ao chegar em um limite ou quando fica parada."));
            return;
        }

        var settings = motor.Settings;
        form.Children.Add(Text(Linguagem.T("Conta conectada: {0}", colab.Email ?? "Google") + (colab.Usage is { } u ? " · " + Linguagem.T("saldo de {0} CCUs", $"{u.Balance:0.00}") : ""), strong: true));
        var gpu = new ComboBox { Header = Linguagem.T("GPU"), Width = 330, IsEnabled = free, ItemsSource = ColabBudget.Gpus.Select(g => Linguagem.T("{0} · cerca de {1} CCU/h", g.Label, $"{g.IndicativeRate:0.00}")).ToList() };
        gpu.SelectedIndex = Math.Max(0, ColabBudget.Gpus.ToList().FindIndex(g => g.Id == settings.Gpu));
        var memory = new CheckBox { Content = Linguagem.T("Memória ampliada (gasta mais)"), IsChecked = settings.HighMemory, IsEnabled = free };
        NumberBox Limit(string label, double value, double min, double max) => new() { Header = Linguagem.T(label), Value = value, Minimum = min, Maximum = max, Width = 230, VerticalAlignment = VerticalAlignment.Bottom, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact, IsEnabled = free };
        var reserve = Limit("Reserva: nunca gastar abaixo de", settings.Limits.Reserve, 0, 100_000);
        var cap = Limit("Teto por vez (CCUs)", settings.Limits.SessionCap, 0.5, 1000);
        var minutes = Limit("Tempo máximo (min)", settings.Limits.MaxMinutes, 5, 720);
        var idle = Limit("Desligar parada após (min)", settings.Limits.IdleMinutes, 2, 60);
        form.Children.Add(Row(gpu, memory));
        form.Children.Add(Text("A T4 atende todos os modelos do Converter e é a mais barata. A taxa real aparece depois de ligar."));
        form.Children.Add(Row(reserve, cap));
        form.Children.Add(Row(minutes, idle));
        Task SaveAsync() => motor.SaveAsync(motor.Settings with
        {
            Gpu = ColabBudget.Gpus[Math.Max(0, gpu.SelectedIndex)].Id, HighMemory = memory.IsChecked == true,
            Limits = new ColabLimits { Reserve = reserve.Value, SessionCap = cap.Value, MaxMinutes = Whole(minutes.Value, 120), IdleMinutes = Whole(idle.Value, 10) },
        });
        static int Whole(double value, int otherwise) => double.IsFinite(value) ? (int)value : otherwise;
        var start = Action("Ligar a máquina", async token =>
        {
            await SaveAsync();
            await motor.RefreshColabAsync(token);
            if (motor.WhyNotStartColab() is { } reason) throw new ConversionException("colab_budget", reason);
            var chosen = ColabBudget.Gpus.First(g => g.Id == motor.Settings.Gpu);
            var limits = motor.Settings.Limits;
            var available = ColabBudget.MinutesAvailable(limits, motor.Status.Colab.Usage!.Balance, chosen.IndicativeRate);
            var question = Text(Linguagem.T("{0}, cerca de {1} CCU por hora. Saldo atual: {2} CCUs. O gasto começa quando a máquina liga e continua até ela desligar. Com os seus limites, ela fica ligada no máximo {3} e gasta até cerca de {4} CCUs.",
                chosen.Label, $"{chosen.IndicativeRate:0.00}", $"{motor.Status.Colab.Usage.Balance:0.00}", Time(available * 60), $"{Math.Min(limits.SessionCap, chosen.IndicativeRate * available / 60):0.0}"));
            if (await AskAsync("Ligar a máquina do Colab?", question, "Ligar e gastar CCUs") != ContentDialogResult.Primary) return;
            await motor.StartColabAsync(token);
            if (!motor.Settings.Enabled) await motor.SaveAsync(motor.Settings with { Enabled = true });
        }, main: true, enabled: free);
        form.Children.Add(Row(start, Action("Atualizar saldo", motor.RefreshColabAsync, enabled: free), Action("Sair da conta", async token =>
        {
            if (await AskAsync("Sair da conta do Colab?", Text("O acesso salvo é apagado deste computador, também para os outros programas que usam o Colab CLI."), "Sair") == ContentDialogResult.Primary)
            {
                await motor.LogoutColabAsync(token);
                await motor.SaveAsync(motor.Settings with { Enabled = false });
            }
        }, enabled: free)));
        form.Children.Add(Text("Requer saldo pago de unidades de computação do Colab. O Converter só liga a máquina com a sua confirmação e nunca mexe nas outras máquinas da conta."));
    }
}
