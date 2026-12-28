using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Desktop.Pages;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Infrastructure.Recovery;
using Windows.UI;

namespace SmellsLikeTech.Converter.Desktop;

public sealed partial class MainWindow : Window
{
    private DispatcherTimer? statusTimer;
    private CloudSyncTrayIcon? cloudTray;
    private BackgroundWork.Token? cloudWorkToken;
    private long lastTrayUpdateMs;
    private bool cloudStartBalloonShown;
    private bool leavingStudio;
    private bool closeConfirmed;
    private bool closingDialogOpen;
    private bool recoveryChecked;

    public MainWindow()
    {
        InitializeComponent();
        if (Content is FrameworkElement raiz && Linguagem.Pacotes.DaDireitaParaEsquerda)
            raiz.FlowDirection = FlowDirection.RightToLeft;

        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        StyleCaptionButtons();

        var icon = BrandInfo.AssetPath("icon.ico");
        if (File.Exists(icon))
        {
            AppWindow.SetIcon(icon);
        }

        TitleIcon.Source = new BitmapImage(BrandInfo.AssetUri("icon-128.png"));
        if (App.IsRockPrecisionStudio)
        {
            Title = Linguagem.T("SLT Rock Precision · Estúdio Musical");
            TitleWordmark.Visibility = DesktopBadge.Visibility = Visibility.Collapsed;
            StudioWordmark.Visibility = Visibility.Visible;
            Navigation.IsPaneVisible = false;
            Navigation.MenuItems.Clear();
        }
        else TitleWordmark.Source = new BitmapImage(BrandInfo.AssetUri("title.png"));

        // Maximizada na primeira abertura; depois, como o usuário deixou. O tamanho de
        // restauração sai da área útil do monitor, não de uma medida fixa.
        WindowPlacement.Apply(AppWindow, App.Services.Settings);

        // Trabalho longo: o PC não dorme e o ícone na barra de tarefas mostra o andamento.
        var originalTitle = AppWindow.Title;
        BackgroundWork.Attach(WinRT.Interop.WindowNative.GetWindowHandle(this), text => AppWindow.Title = text is null ? originalTitle : $"{Linguagem.Andamento(text)} — {originalTitle}");
        if (!App.IsRockPrecisionStudio)
        {
            BackgroundWork.Follow(App.Services.Queue);
            AttachCloudSyncBackgroundPresence();
            if (App.Services.Remote is { } remote) { remote.Changed += OnRemoteChanged; OnRemoteChanged(); }
            // Sincronização/backup "Ao abrir o app" (ou diário/semanal): começa alguns segundos depois da janela,
            // fora da thread da interface, e segue em segundo plano. Os detalhes ficam na página SLT Cloud.
            _ = Task.Run(async () =>
            {
                try
                {
                    await Task.Delay(TimeSpan.FromSeconds(4)).ConfigureAwait(false);
                    await Services.CloudSyncTurn.RunIfFreeAsync(() => App.Services.CloudSync.RunAutoBackupIfDueAsync()).ConfigureAwait(false);
                }
                catch { /* sem rede ou sem conta: tenta na próxima abertura */ }
            });
        }

        RootGrid.Loaded += OnLoaded;
        AppWindow.Closing += OnClosing;
        Closed += OnClosed;
    }

    /// <summary>
    /// Com a barra de título própria, os botões minimizar/maximizar/fechar continuam
    /// sendo desenhados pelo sistema: sem estas cores eles ficam invisíveis no fundo escuro.
    /// </summary>
    private void StyleCaptionButtons()
    {
        var titleBar = AppWindow.TitleBar;
        titleBar.ButtonBackgroundColor = Colors.Transparent;
        titleBar.ButtonInactiveBackgroundColor = Colors.Transparent;
        titleBar.ButtonForegroundColor = ColorHelper.FromArgb(0xFF, 0xF3, 0xF3, 0xF5);
        titleBar.ButtonInactiveForegroundColor = ColorHelper.FromArgb(0xFF, 0x8A, 0x8A, 0x95);
        titleBar.ButtonHoverBackgroundColor = ColorHelper.FromArgb(0xFF, 0x24, 0x24, 0x2E);
        titleBar.ButtonHoverForegroundColor = ColorHelper.FromArgb(0xFF, 0xFF, 0xC1, 0x07);
        titleBar.ButtonPressedBackgroundColor = ColorHelper.FromArgb(0xFF, 0x33, 0x33, 0x3F);
        titleBar.ButtonPressedForegroundColor = ColorHelper.FromArgb(0xFF, 0xFF, 0x7A, 0x18);
    }

    private void OnLoaded(object sender, RoutedEventArgs e)
    {
        if (App.IsRockPrecisionStudio)
        {
            ContentFrame.Navigate(typeof(MusicPage));
            DispatcherQueue.TryEnqueue(() => _ = CheckPendingRecoveryAsync());
            return;
        }

        App.CreateQueueViewModel(DispatcherQueue);
        ContentFrame.Navigate(typeof(StartPage));

        App.QueueViewModel.PropertyChanged += (_, _) => UpdateStatus();
        statusTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
        statusTimer.Tick += (_, _) => UpdateStatus();
        statusTimer.Start();
        UpdateStatus();
        DispatcherQueue.TryEnqueue(() => _ = CheckPendingRecoveryAsync());
    }

    private async Task CheckPendingRecoveryAsync()
    {
        if (recoveryChecked || !App.IsReady || Content?.XamlRoot is null) return;
        recoveryChecked = true;

        var activeIds = new HashSet<string>(StringComparer.Ordinal);
        foreach (var job in App.Services.Queue.Snapshot())
        {
            if (job.Status is JobStatus.Queued or JobStatus.Preparing or JobStatus.Processing or JobStatus.Finalizing)
            {
                activeIds.Add(job.Id.ToString("N"));
            }
        }
        if (App.Services.CloudSync.IsSyncRunning)
        {
            activeIds.Add("cloud-sync");
            activeIds.Add("cloud-backup");
        }

        var all = App.Services.Recovery.GetPendingEntries(activeIds);
        // Sincronização e backup do SLT Cloud retomam sozinhos, sem perguntar: são idempotentes.
        // Antes, fechar o app no meio de uma sincronização fazia a próxima abertura falar em
        // "fechado inesperadamente".
        var cloud = all.Where(e => e.Kind is WorkRecoveryStore.KindCloudSync or WorkRecoveryStore.KindCloudBackup).ToList();
        foreach (var entry in cloud) App.Services.Recovery.Complete(entry.Id);
        if (cloud.Any(e => e.Kind == WorkRecoveryStore.KindCloudBackup)) App.Services.CloudSync.StartBackgroundBackup();
        else if (cloud.Count > 0) App.Services.CloudSync.StartBackgroundSync();
        var pending = all.Except(cloud).ToList();
        if (pending.Count == 0) return;

        var wasCrash = pending.Any(e => string.Equals(e.Status, WorkRecoveryStore.StatusRunning, StringComparison.Ordinal));
        var description = WorkRecoveryStore.DescribeEntries(pending);

        var title = wasCrash
            ? Linguagem.T("O aplicativo foi fechado inesperadamente")
            : Linguagem.T("Trabalho pausado para continuar depois");
        var message = wasCrash
            ? $"{Linguagem.T("O software foi fechado inesperadamente enquanto executava:")}\n\n• {description}\n\n{Linguagem.T("Deseja continuar de onde parou?")}"
            : $"{Linguagem.T("Há um processo pausado para continuar depois:")}\n\n• {description}\n\n{Linguagem.T("Deseja retomar agora?")}";

        var dlg = new ContentDialog
        {
            Title = Linguagem.T(title),
            Content = Linguagem.Andamento(message),
            PrimaryButtonText = Linguagem.T("Continuar agora"),
            CloseButtonText = Linguagem.T("Descartar"),
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = Content.XamlRoot,
        };

        var result = await dlg.ShowAsync();
        if (result != ContentDialogResult.Primary)
        {
            App.Services.Recovery.ClearAll();
            return;
        }

        await ResumePendingEntriesAsync(pending);
    }

    private async Task ResumePendingEntriesAsync(IReadOnlyList<RecoverableWorkEntry> pending)
    {
        App.Services.Recovery.ClearAll();

        var resumedConversions = 0;
        var resumedCloud = false;
        var warnings = new List<string>();

        foreach (var entry in pending)
        {
            if (string.Equals(entry.Kind, WorkRecoveryStore.KindConversion, StringComparison.Ordinal))
            {
                var job = WorkRecoveryStore.TryRebuildConversionJob(entry, out var reason);
                if (job is null)
                {
                    warnings.Add($"{entry.Title}: {reason ?? Linguagem.T("não foi possível retomar.")}");
                    continue;
                }

                try
                {
                    App.Services.Queue.Enqueue(job);
                    resumedConversions++;
                }
                catch (Exception ex)
                {
                    warnings.Add($"{entry.Title}: {ex.Message}");
                }
            }
            else if (string.Equals(entry.Kind, WorkRecoveryStore.KindCloudBackup, StringComparison.Ordinal))
            {
                if (App.Services.CloudSync.StartBackgroundBackup())
                {
                    resumedCloud = true;
                }
            }
            else if (string.Equals(entry.Kind, WorkRecoveryStore.KindCloudSync, StringComparison.Ordinal))
            {
                if (App.Services.CloudSync.StartBackgroundSync())
                {
                    resumedCloud = true;
                }
            }
        }

        if (!App.IsRockPrecisionStudio)
        {
            if (resumedConversions > 0) Select("queue");
            else if (resumedCloud) Select("cloud");
        }

        if (warnings.Count > 0 && Content?.XamlRoot is not null)
        {
            var warnDlg = new ContentDialog
            {
                Title = Linguagem.T("Alguns itens não puderam ser retomados"),
                Content = string.Join("\n", warnings),
                CloseButtonText = Linguagem.T("Entendi"),
                XamlRoot = Content.XamlRoot,
            };
            await warnDlg.ShowAsync();
        }
    }

    private void UpdateStatus()
    {
        if (!App.IsReady)
        {
            return;
        }

        QueueSummaryText.Text = App.Services.CloudSync.CurrentProgress is { IsActive: true } cp
            ? FormatCloudSidebarStatus(cp)
            : Linguagem.Andamento(App.QueueViewModel.SummaryText);
        var free = App.Services.Paths.FreeDiskBytes();
        DiskSummaryText.Text = free > 0
            ? Linguagem.T("{0} livres em {1}", MediaInfo.FormatBytes(free), Path.GetPathRoot(App.Services.Paths.Root))
            : App.Services.Paths.Root;
    }

    /// <summary>O editor de documentos abre em janela própria, sem trocar a página atual.</summary>
    private void OnNavigationItemInvoked(NavigationView sender, NavigationViewItemInvokedEventArgs args)
    {
        if (args.InvokedItemContainer?.Tag as string == "document") new DocumentEditorWindow(null).Activate();
    }

    private void OnNavigationSelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (App.IsRockPrecisionStudio || !App.IsReady || args.SelectedItem is not NavigationViewItem item)
        {
            return;
        }

        var page = (item.Tag as string) switch
        {
            "start" => typeof(StartPage),
            "player" => typeof(PlayerPage),
            "studio" => typeof(StudioPage),
            "image" => typeof(ImagePage),
            "music" => typeof(MusicPage),
            "batch" => typeof(BatchPage),
            "queue" => typeof(QueuePage),
            "speech" => typeof(SpeechPage),
            "history" => typeof(HistoryPage),
            "cloud" => typeof(CloudSyncPage),
            "settings" => typeof(SettingsPage),
            "about" => typeof(AboutPage),
            _ => typeof(HomePage)
        };

        if (ContentFrame.CurrentSourcePageType == page || leavingStudio)
        {
            return;
        }

        if (ContentFrame.Content is StudioPage studio && studio.HasProjectContent)
        {
            _ = LeaveStudioAsync(studio, page);
            return;
        }
        if (ContentFrame.Content is MusicPage music && music.HasUnsavedChanges)
        {
            _ = LeaveMusicAsync(music, page);
            return;
        }
        if (ContentFrame.Content is PlayerPage { NeedsTextDecision: true } player)
        {
            _ = LeavePlayerAsync(player, page);
            return;
        }

        ContentFrame.Navigate(page);
    }

    /// <summary>Sair do estúdio pergunta antes: salvar, sair sem salvar ou continuar editando.</summary>
    private async Task LeaveStudioAsync(StudioPage studio, Type page)
    {
        leavingStudio = true;
        try
        {
            if (await studio.ConfirmLeaveAsync())
            {
                ContentFrame.Navigate(page);
                return;
            }

            Select("studio");
        }
        finally
        {
            leavingStudio = false;
        }
    }

    private async Task LeaveMusicAsync(MusicPage music, Type page)
    {
        leavingStudio = true;
        try
        {
            if (await music.ConfirmLeaveAsync()) ContentFrame.Navigate(page);
            else Select("music");
        }
        finally
        {
            leavingStudio = false;
        }
    }

    private async Task LeavePlayerAsync(PlayerPage player, Type page)
    {
        leavingStudio = true;
        try
        {
            if (await player.ConfirmLeaveTextAsync()) ContentFrame.Navigate(page);
            else Select("player");
        }
        finally { leavingStudio = false; }
    }

    /// <summary>
    /// Trava de segurança antes de fechar: impede perda acidental de trabalhos em execução
    /// (fila de conversões/exportações/separações ou SLT Cloud) e de projetos não salvos nos estúdios.
    /// </summary>
    private async void OnClosing(Microsoft.UI.Windowing.AppWindow sender, Microsoft.UI.Windowing.AppWindowClosingEventArgs args)
    {
        if (closeConfirmed) return;
        if (closingDialogOpen)
        {
            args.Cancel = true;
            return;
        }

        var activeQueueJobs = App.IsReady
            ? App.Services.Queue.Snapshot()
                .Where(j => j.Status is JobStatus.Queued or JobStatus.Preparing or JobStatus.Processing or JobStatus.Finalizing)
                .ToList()
            : [];
        var cloudActive = App.IsReady && App.Services.CloudSync.IsSyncRunning;

        // Só a sincronização: a janela fecha e ela termina em segundo plano, encerrando o processo depois.
        if (activeQueueJobs.Count == 0 && cloudActive && Content?.XamlRoot is not null
            && ContentFrame.Content is not StudioPage { HasProjectContent: true }
            && ContentFrame.Content is not MusicPage { HasUnsavedChanges: true }
            && ContentFrame.Content is not PlayerPage { NeedsTextDecision: true })
        {
            args.Cancel = true;
            ContinueInBackgroundThenExit();
            return;
        }

        if ((activeQueueJobs.Count > 0 || cloudActive) && Content?.XamlRoot is not null)
        {
            args.Cancel = true;
            closingDialogOpen = true;
            try
            {
                var activeDescription = DescribeActiveBackgroundWork(activeQueueJobs, cloudActive);
                var dlg = new ContentDialog
                {
                    Title = Linguagem.T("Trabalho em andamento"),
                    Content = $"{Linguagem.T("O aplicativo está trabalhando em segundo plano em")} “{activeDescription}”.\n\n{Linguagem.T("O trabalho pode continuar em segundo plano depois de fechar: ele termina e se encerra sozinho, com o andamento na notificação.")}",
                    PrimaryButtonText = Linguagem.T("Fechar e continuar em segundo plano"),
                    SecondaryButtonText = Linguagem.T("Cancelar e fechar"),
                    CloseButtonText = Linguagem.T("Continuar rodando"),
                    DefaultButton = ContentDialogButton.Close,
                    XamlRoot = Content.XamlRoot,
                };
                var res = await dlg.ShowAsync();
                if (res == ContentDialogResult.None)
                {
                    return;
                }

                if (ContentFrame.Content is StudioPage openStudio && openStudio.HasProjectContent && !await openStudio.ConfirmLeaveAsync())
                {
                    return;
                }
                if (ContentFrame.Content is MusicPage openMusic && openMusic.HasUnsavedChanges && !await openMusic.ConfirmLeaveAsync())
                {
                    return;
                }
                if (ContentFrame.Content is PlayerPage { NeedsTextDecision: true } openPlayer && !await openPlayer.ConfirmLeaveTextAsync())
                {
                    return;
                }

                if (res == ContentDialogResult.Primary)
                {
                    // A janela some e o trabalho termina; o processo se encerra sozinho depois.
                    ContinueInBackgroundThenExit();
                    return;
                }
                if (res == ContentDialogResult.Secondary)
                {
                    App.Services.Queue.CancelAll();
                    App.Services.CloudSync.CancelActiveSync();
                    App.Services.Recovery.ClearAll();
                }

                await FinishCloseAsync();
                return;
            }
            finally
            {
                closingDialogOpen = false;
            }
        }

        if (ContentFrame.Content is StudioPage studio && studio.HasProjectContent)
        {
            args.Cancel = true;
            closingDialogOpen = true;
            try
            {
                if (await studio.ConfirmLeaveAsync()) await FinishCloseAsync();
            }
            finally
            {
                closingDialogOpen = false;
            }
            return;
        }
        if (ContentFrame.Content is MusicPage music && music.HasUnsavedChanges)
        {
            args.Cancel = true;
            closingDialogOpen = true;
            try
            {
                if (await music.ConfirmLeaveAsync()) await FinishCloseAsync();
            }
            finally
            {
                closingDialogOpen = false;
            }
            return;
        }
        if (ContentFrame.Content is PlayerPage { NeedsTextDecision: true } player)
        {
            args.Cancel = true;
            closingDialogOpen = true;
            try
            {
                if (await player.ConfirmLeaveTextAsync()) await FinishCloseAsync();
            }
            finally { closingDialogOpen = false; }
            return;
        }
        if (ColabOn && Content?.XamlRoot is not null)
        {
            args.Cancel = true;
            closingDialogOpen = true;
            try { await FinishCloseAsync(); }
            finally { closingDialogOpen = false; }
        }
    }

    private static bool ColabOn => App.IsReady && App.Services.Remote?.Status.Colab.Lease.Open == true;

    /// <summary>
    /// Fecha de vez. Com o aplicativo fechado ninguém vigia os limites de CCUs: a máquina do Colab
    /// ligada pelo Converter é desligada antes, e uma falha nisso nunca passa em silêncio.
    /// </summary>
    private async Task FinishCloseAsync()
    {
        while (ColabOn && Content?.XamlRoot is { } root)
        {
            var wait = new ContentDialog
            {
                Title = Linguagem.T("Desligando a máquina do Colab"),
                Content = new StackPanel { Spacing = 12, Children = { new TextBlock { Text = Linguagem.T("O aplicativo fecha assim que o Google confirmar, para não gastar CCUs."), TextWrapping = TextWrapping.Wrap }, new ProgressBar { IsIndeterminate = true } } },
                XamlRoot = root,
            };
            var showing = wait.ShowAsync();
            string? problem = null;
            try { await App.Services.Remote!.StopColabAsync(); }
            catch (Exception e) when (e is SmellsLikeTech.Converter.Core.ConversionException or IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception) { problem = e.Message; }
            wait.Hide();
            try { await showing; } catch (OperationCanceledException) { }
            if (problem is null) break;
            AppWindow.Show();
            var answer = await new ContentDialog
            {
                Title = Linguagem.T("A máquina do Colab pode continuar ligada"), Content = new TextBlock { Text = Linguagem.T(problem), TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true },
                PrimaryButtonText = Linguagem.T("Tentar de novo"), SecondaryButtonText = Linguagem.T("Fechar mesmo assim"), CloseButtonText = Linguagem.T("Voltar ao aplicativo"),
                DefaultButton = ContentDialogButton.Primary, XamlRoot = root,
            }.ShowAsync();
            if (answer == ContentDialogResult.None) return;
            if (answer == ContentDialogResult.Secondary) break;
        }
        closeConfirmed = true;
        Close();
    }

    private BackgroundWork.Token? colabAwake;

    /// <summary>Com o Colab ligado o PC não dorme: dormindo, os limites de gasto parariam de valer.</summary>
    private void OnRemoteChanged() => DispatcherQueue.TryEnqueue(() =>
    {
        if (ColabOn) colabAwake ??= BackgroundWork.Begin(Linguagem.T("Colab ligado"));
        else if (colabAwake is { } token) { token.Dispose(); colabAwake = null; }
    });

    internal void OpenSettings()
    {
        if (Navigation.FooterMenuItems.Concat(Navigation.MenuItems).OfType<NavigationViewItem>().FirstOrDefault(i => i.Tag as string == "settings") is { } item) Navigation.SelectedItem = item;
    }

    private DispatcherTimer? backgroundExitTimer;

    /// <summary>
    /// Esconde a janela e deixa conversões e o SLT Cloud terminarem neste mesmo processo (o ícone
    /// da bandeja mostra o andamento da sincronização). Sem trabalho ativo, o aplicativo se fecha.
    /// </summary>
    private void ContinueInBackgroundThenExit()
    {
        AppWindow.Hide();
        backgroundExitTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(2) };
        backgroundExitTimer.Tick -= OnBackgroundExitTick;
        backgroundExitTimer.Tick += OnBackgroundExitTick;
        backgroundExitTimer.Start();
    }

    private void OnBackgroundExitTick(object? sender, object e)
    {
        var busy = App.Services.Queue.Snapshot()
            .Any(j => j.Status is JobStatus.Queued or JobStatus.Preparing or JobStatus.Processing or JobStatus.Finalizing)
            || App.Services.CloudSync.IsSyncRunning;
        if (busy) return;
        backgroundExitTimer?.Stop();
        _ = FinishCloseAsync();
    }

    private static string DescribeActiveBackgroundWork(IReadOnlyList<JobSnapshot> activeJobs, bool cloudActive)
    {
        var parts = new List<string>();
        if (cloudActive)
        {
            parts.Add(Linguagem.T("sincronização/backup do SLT Cloud"));
        }
        if (activeJobs.Count == 1)
        {
            parts.Add(WorkRecoveryStore.FormatConversionTitle(activeJobs[0].Operation, activeJobs[0].DisplayName));
        }
        else if (activeJobs.Count > 1)
        {
            parts.Add($"{activeJobs.Count} processos na fila (ex.: {activeJobs[0].DisplayName})");
        }
        return string.Join(" e ", parts);
    }

    private void AttachCloudSyncBackgroundPresence()
    {
        cloudTray = new CloudSyncTrayIcon(
            BrandInfo.AssetPath("icon.ico"),
            onOpenCloudSync: () => DispatcherQueue.TryEnqueue(RestoreAndOpenCloudSync),
            onCancelSync: () => App.Services.CloudSync.CancelActiveSync());

        var svc = App.Services.CloudSync;
        svc.ProgressChanged += OnCloudSyncProgress;
        svc.SyncCompleted += OnCloudSyncCompleted;
        App.Services.Queue.JobChanged += OnDubbingChanged;
    }

    // ==================== dublagem em segundo plano ====================

    private CloudSyncTrayIcon? dubbingTray;
    private Guid? dubbingJob;
    private long dubbingTipMs;

    /// <summary>Pergunta idioma e qualidade e põe a dublagem na fila; a fila mostra o andamento.</summary>
    internal async Task<Guid?> DubAsync(string path)
    {
        if (Content?.XamlRoot is not { } root) return null;
        var id = await DubbingDialog.ShowAsync(root, path);
        if (id is not null && ContentFrame.Content is not StudioPage and not PlayerPage) ShowQueue();
        return id;
    }

    private void OnDubbingChanged(object? sender, JobSnapshot job)
    {
        if (job.Operation != Core.Operations.OperationIds.VideoDub) return;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (job.Status is JobStatus.Preparing or JobStatus.Processing or JobStatus.Finalizing)
            {
                dubbingTray ??= new CloudSyncTrayIcon(BrandInfo.AssetPath("icon.ico"),
                    () => DispatcherQueue.TryEnqueue(() =>
                    {
                        if (AppWindow.Presenter is Microsoft.UI.Windowing.OverlappedPresenter presenter) presenter.Restore();
                        Activate();
                        ShowQueue();
                    }),
                    () => { if (dubbingJob is { } running) App.Services.Queue.Cancel(running); },
                    "Abrir a fila", "Cancelar a dublagem");
                var first = dubbingJob != job.Id;
                if (!first && Environment.TickCount64 - dubbingTipMs < 900) return;
                dubbingJob = job.Id;
                dubbingTipMs = Environment.TickCount64;
                var left = job.Eta is { } eta ? $" · {Linguagem.T("faltam {0}", Core.Media.MediaInfo.FormatDuration(eta))}" : "";
                var tip = $"{Linguagem.T("Dublando")} {job.Progress ?? 0:P0}{left} · {job.DisplayName}";
                if (first) dubbingTray.UpdateProgress(tip, true, Linguagem.T("Dublagem em segundo plano"), Linguagem.T("Pode minimizar ou usar outras telas: o andamento fica aqui e aviso quando terminar."));
                else dubbingTray.UpdateProgress(tip, true);
            }
            else if (dubbingJob == job.Id)
            {
                dubbingJob = null;
                if (job.Status == JobStatus.Completed) dubbingTray?.ShowBalloonAndHideLater(Linguagem.T("Dublagem pronta"), job.DisplayName);
                else if (job.Status == JobStatus.Failed) dubbingTray?.ShowBalloonAndHideLater(Linguagem.T("A dublagem parou"), Linguagem.T(job.ErrorMessage ?? "Tente de novo: ela continua de onde parou."), warning: true);
                else dubbingTray?.Hide();
            }
        });
    }

    private void OnCloudSyncProgress(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncProgress p)
    {
        if (!p.IsActive)
        {
            cloudWorkToken?.Dispose();
            cloudWorkToken = null;
            cloudStartBalloonShown = false;
            DispatcherQueue.TryEnqueue(UpdateStatus);
            return;
        }

        var etaShort = FormatCloudEtaShort(p.EtaSeconds);
        var label = etaShort is not null ? $"SLT Cloud ({etaShort})" : "SLT Cloud";
        cloudWorkToken ??= BackgroundWork.Begin(label);
        cloudWorkToken.Value.Report(p.Percent / 100.0, label);

        var nowMs = Environment.TickCount64;
        if (nowMs - lastTrayUpdateMs >= 450 || !cloudStartBalloonShown)
        {
            lastTrayUpdateMs = nowMs;
            var tip = p.TotalBytes > 0
                ? $"SLT Cloud — {p.Percent:0}% · {MediaInfo.FormatBytes(p.BytesTransferred)}/{MediaInfo.FormatBytes(p.TotalBytes)}{(etaShort is not null ? $" · {etaShort}" : "")}"
                : $"SLT Cloud — {p.Phase}";
            if (!cloudStartBalloonShown && App.Services.CloudSync.IsAutomaticRun)
            {
                // Envio automático depois de salvar: só o ícone e a dica, sem balão.
                cloudStartBalloonShown = true;
                cloudTray?.UpdateProgress(tip, active: true);
            }
            else if (!cloudStartBalloonShown)
            {
                cloudStartBalloonShown = true;
                cloudTray?.UpdateProgress(
                    tip,
                    active: true,
                    balloonTitle: "SLT Cloud em segundo plano",
                    balloonText: "A sincronização continua normalmente mesmo minimizando ou usando outras abas.");
            }
            else
            {
                cloudTray?.UpdateProgress(tip, active: true);
            }
            DispatcherQueue.TryEnqueue(UpdateStatus);
        }
    }

    private void OnCloudSyncCompleted(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncCompletedEvent ev)
    {
        cloudWorkToken?.Dispose();
        cloudWorkToken = null;
        cloudStartBalloonShown = false;
        if (ev.Automatic)
        {
            // Automática (ao abrir ou ao salvar): sem balão, nem em falha. O rodapé e a página SLT Cloud mostram o resultado.
            cloudTray?.Hide();
            DispatcherQueue.TryEnqueue(UpdateStatus);
            return;
        }
        cloudTray?.ShowBalloonAndHideLater(
            ev.Success ? "SLT Cloud concluído" : "SLT Cloud",
            ev.Message,
            warning: !ev.Success);
        DispatcherQueue.TryEnqueue(UpdateStatus);
    }

    private void RestoreAndOpenCloudSync()
    {
        if (AppWindow.Presenter is Microsoft.UI.Windowing.OverlappedPresenter presenter)
        {
            presenter.Restore();
        }
        Activate();
        Select("cloud");
    }

    private static string? FormatCloudEtaShort(double? seconds)
    {
        if (seconds is null || double.IsNaN(seconds.Value) || double.IsInfinity(seconds.Value) || seconds.Value <= 0)
            return null;
        var ts = TimeSpan.FromSeconds(Math.Ceiling(seconds.Value));
        if (ts.TotalHours >= 1) return $"~{(int)ts.TotalHours}h {ts.Minutes}m";
        if (ts.TotalMinutes >= 1) return $"~{(int)ts.TotalMinutes}m {ts.Seconds}s";
        return $"~{Math.Max(1, ts.Seconds)}s";
    }

    private static string FormatCloudSidebarStatus(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncProgress p)
    {
        var eta = FormatCloudEtaShort(p.EtaSeconds);
        return p.TotalBytes > 0
            ? $"SLT Cloud: {p.Percent:0}%{(eta is not null ? $" · {eta}" : "")}"
            : $"SLT Cloud: {p.Phase}";
    }

    /// <summary>
    /// Abre uma das portas da tela inicial. "transcribe" é a tela de conversão já pedindo o
    /// arquivo de áudio ou vídeo, com a transcrição escolhida.
    /// </summary>
    public void Open(string destino)
    {
        if (App.IsRockPrecisionStudio) return;
        if (destino == "transcribe")
        {
            ContentFrame.Navigate(typeof(HomePage), HomePage.Transcrever);
            Select("home");
            return;
        }

        if (destino == "volume") (BatchPage.AskForMusicFolder, destino) = (true, "batch");

        Select(destino);
    }

    /// <summary>Leva o usuário para a fila depois de enfileirar um job.</summary>
    public void ShowQueue() => Select("queue");

    /// <summary>Abre um projeto sincronizado pelo SLT Cloud diretamente no módulo correspondente.</summary>
    public void OpenCloudProject(string moduleId, string projectId)
    {
        if (App.IsRockPrecisionStudio) return;
        switch (moduleId)
        {
            case "music-studio":
                Select("music");
                break;
            case "video-studio":
                ContentFrame.Navigate(typeof(StudioPage), projectId);
                Select("studio");
                break;
            case "image-editor":
                ContentFrame.Navigate(typeof(ImagePage), projectId);
                Select("image");
                break;
        }
    }

    /// <summary>
    /// Abre a tela de lote já com os arquivos escolhidos. A navegação vem antes da
    /// seleção no menu: assim o item selecionado não dispara uma segunda navegação,
    /// que chegaria sem os caminhos e mostraria a tela vazia.
    /// </summary>
    public void ShowBatch(IReadOnlyList<string> paths)
    {
        if (App.IsRockPrecisionStudio) return;
        ContentFrame.Navigate(typeof(BatchPage), paths);
        Select("batch");
    }

    internal async Task OpenPlayerAsync(IReadOnlyList<string> paths)
    {
        if (App.IsRockPrecisionStudio || leavingStudio) return;
        if (ContentFrame.Content is PlayerPage player)
        {
            await player.AddPathsAsync(paths);
            return;
        }
        leavingStudio = true;
        try
        {
            if (ContentFrame.Content is StudioPage { HasProjectContent: true } studio && !await studio.ConfirmLeaveAsync()) return;
            if (ContentFrame.Content is MusicPage { HasUnsavedChanges: true } music && !await music.ConfirmLeaveAsync()) return;
            ContentFrame.Navigate(typeof(PlayerPage), paths);
            Select("player");
        }
        finally { leavingStudio = false; }
    }

    /// <summary>
    /// Pedido de outro processo, normalmente o SLT Player aberto sozinho: abre o arquivo
    /// no estúdio do seu tipo ou na conversão em lote, com a confirmação de saída do estúdio aberto.
    /// </summary>
    internal async Task HandleLaunchAsync(Services.LaunchRequest request)
    {
        if (App.IsRockPrecisionStudio || leavingStudio) return;
        if (request.IsPlayer)
        {
            if (request.Paths.Count > 0) await OpenPlayerAsync(request.Paths);
            return;
        }
        if (request.Paths.Count == 0) return;
        leavingStudio = true;
        try
        {
            if (ContentFrame.Content is StudioPage { HasProjectContent: true } studio && !await studio.ConfirmLeaveAsync()) return;
            if (ContentFrame.Content is MusicPage { HasUnsavedChanges: true } music && !await music.ConfirmLeaveAsync()) return;
        }
        finally { leavingStudio = false; }
        switch (request.Kind)
        {
            case Services.LaunchRequest.Convert:
                ShowBatch(request.Paths);
                break;
            case Services.LaunchRequest.Dub:
                await DubAsync(request.Paths[0]);
                break;
            case Services.LaunchRequest.Music:
                ContentFrame.Navigate(typeof(MusicPage));
                Select("music");
                if (ContentFrame.Content is MusicPage page) await page.ImportFilesAsync([request.Paths[0]]);
                break;
            default:
                Windows.Storage.StorageFile file;
                try { file = await Windows.Storage.StorageFile.GetFileFromPathAsync(request.Paths[0]); }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or System.Runtime.InteropServices.COMException) { return; }
                var video = request.Kind == Services.LaunchRequest.Video;
                if (ContentFrame.Navigate(video ? typeof(StudioPage) : typeof(ImagePage), file))
                    Select(video ? "studio" : "image");
                break;
        }
    }

    internal async Task EditPlayerAudioAsync(string path)
    {
        if (ContentFrame.Content is not PlayerPage) return;
        ContentFrame.Navigate(typeof(MusicPage));
        Select("music");
        if (ContentFrame.Content is MusicPage page) await page.ImportFilesAsync([path]);
    }

    internal void EditPlayerVisual(Windows.Storage.StorageFile file, bool asVideo)
    {
        if (ContentFrame.Content is not PlayerPage || string.IsNullOrEmpty(file.Path)) return;
        if (ContentFrame.Navigate(asVideo ? typeof(StudioPage) : typeof(ImagePage), file))
            Select(asVideo ? "studio" : "image");
    }

    private void Select(string tag)
    {
        foreach (var item in Navigation.MenuItems.OfType<NavigationViewItem>())
        {
            if (item.Tag as string == tag)
            {
                Navigation.SelectedItem = item;
                return;
            }
        }
    }

    private async void OnClosed(object sender, WindowEventArgs args)
    {
        statusTimer?.Stop();
        if (App.IsReady)
        {
            if (App.Services.Remote is { } remote) remote.Changed -= OnRemoteChanged;
            App.Services.CloudSync.ProgressChanged -= OnCloudSyncProgress;
            App.Services.CloudSync.SyncCompleted -= OnCloudSyncCompleted;
            App.Services.Queue.JobChanged -= OnDubbingChanged;
        }
        dubbingTray?.Dispose();
        dubbingTray = null;
        cloudWorkToken?.Dispose();
        cloudWorkToken = null;
        cloudTray?.Dispose();
        cloudTray = null;

        // Guarda como a janela estava para a próxima abertura.
        if (App.IsReady)
        {
            try
            {
                var settings = WindowPlacement.Capture(AppWindow, App.Services.Settings);
                await App.Services.SettingsStore.SaveAsync(settings, CancellationToken.None);
            }
            catch (Exception exception) when (exception is Microsoft.Data.Sqlite.SqliteException or IOException)
            {
                // Não conseguir guardar a posição da janela não pode impedir o fechamento.
            }
        }

        await App.ShutdownAsync();
    }

    /// <summary>Tela cheia do Player: a navegação e a barra de título saem da frente do vídeo.</summary>
    internal void SetPlayerFullScreen(bool value)
    {
        Navigation.IsPaneVisible = !value;
        AppTitleBar.Visibility = value ? Visibility.Collapsed : Visibility.Visible;
        RootGrid.RowDefinitions[0].Height = new GridLength(value ? 0 : 52);
    }
}
