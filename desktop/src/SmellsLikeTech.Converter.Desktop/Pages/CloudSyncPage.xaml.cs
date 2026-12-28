using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.CloudSync;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Desktop.Services;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Central SLT Cloud no aplicativo Windows: conexão opcional com Google Drive (OAuth loopback + DPAPI),
/// catálogo multi-módulo, lixeira universal de 90 dias e exportação/verificação/importação de backups `.sltbackup`.
/// </summary>
public sealed partial class CloudSyncPage : Page
{
    private readonly InfoBar statusBar = new() { IsClosable = true, IsOpen = false };
    private readonly Border progressCard;
    private readonly TextBlock progressPhaseText = new() { FontSize = 15, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold };
    private readonly TextBlock progressDetailText = new() { TextWrapping = TextWrapping.Wrap };
    private readonly ProgressBar progressBar = new() { Minimum = 0, Maximum = 100, Value = 0, IsIndeterminate = true };
    private readonly TextBlock progressStatsText = new() { TextWrapping = TextWrapping.Wrap };
    private readonly Button cancelSyncBtn = new() { Content = Linguagem.T("Cancelar"), Visibility = Visibility.Collapsed };
    private long lastHandledEventId;
    private string moduleFilter = "todos";
    private string projectSearch = "";
    private SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsCloudQuota? cachedQuota;

    private static string FormatEta(double? seconds)
    {
        if (seconds is null || double.IsNaN(seconds.Value) || double.IsInfinity(seconds.Value) || seconds.Value <= 0)
            return Linguagem.T("Calculando tempo restante…");
        var ts = TimeSpan.FromSeconds(Math.Ceiling(seconds.Value));
        if (ts.TotalHours >= 1) return Linguagem.T("~{0}h {1} min restantes", (int)ts.TotalHours, ts.Minutes);
        if (ts.TotalMinutes >= 1) return Linguagem.T("~{0} min {1} s restantes", (int)ts.TotalMinutes, ts.Seconds);
        return Linguagem.T("~{0} s restantes", Math.Max(1, ts.Seconds));
    }

    private static readonly (string Id, string Label)[] BackupSchedules =
    [
        ("manual", "Manual (somente quando eu clicar)"),
        ("on_open", "Ao abrir o app"),
        ("daily", "1 vez por dia"),
        ("weekly", "1 vez por semana"),
        ("on_change", "A cada alteração (automático)"),
    ];

    private static string FormatTimestamp(long ms) =>
        ms <= 0 ? Linguagem.T("Nunca") : DateTimeOffset.FromUnixTimeMilliseconds(ms).ToLocalTime().ToString("dd/MM/yyyy HH:mm");

    private static string FormatDatePtBr(long? ms) =>
        ms is long v && v > 0
            ? DateTimeOffset.FromUnixTimeMilliseconds(v).ToLocalTime().ToString("dd/MM/yyyy")
            : "—";

    public CloudSyncPage()
    {
        InitializeComponent();
        progressDetailText.Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"];
        progressStatsText.Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"];
        cancelSyncBtn.Click += (_, _) => App.Services.CloudSync.CancelActiveSync();
        var footerRow = new Grid { ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } } };
        footerRow.Children.Add(progressStatsText);
        Grid.SetColumn(cancelSyncBtn, 1);
        footerRow.Children.Add(cancelSyncBtn);
        var pBox = new StackPanel { Spacing = 6 };
        pBox.Children.Add(progressPhaseText);
        pBox.Children.Add(progressDetailText);
        pBox.Children.Add(progressBar);
        pBox.Children.Add(footerRow);
        progressCard = Card();
        progressCard.Child = pBox;
        progressCard.Visibility = Visibility.Collapsed;

        Loaded += async (_, _) =>
        {
            var svc = App.Services.CloudSync;
            svc.ProgressChanged += OnSyncProgress;
            svc.SyncCompleted += OnSyncCompleted;
            ApplyProgress(svc.CurrentProgress);
            if (svc.LastCompletionEvent is { } lastEv && lastEv.EventId != lastHandledEventId)
            {
                lastHandledEventId = lastEv.EventId;
                if (lastEv.Quota is not null) cachedQuota = lastEv.Quota;
                Notify(lastEv.Message, lastEv.Success ? InfoBarSeverity.Success : InfoBarSeverity.Error);
            }
            // Renderiza a página instantaneamente sem bloquear a thread da UI
            Rebuild();
            if (!svc.IsSyncRunning)
            {
                try
                {
                    var ingested = await svc.IngestAllLocalProjectsAsync();
                    if (ingested > 0 && IsLoaded) Rebuild();
                }
                catch { /* ignora erro transitório */ }
            }
            if (svc.CurrentSession is not null)
            {
                try
                {
                    await svc.RefreshSessionAsync();
                    if (svc.CurrentSession is { DeletionPending: false })
                    {
                        if (!svc.IsSyncRunning) await svc.RunAutoBackupIfDueAsync();
                        cachedQuota = await Task.Run(() => svc.FetchDriveQuotaAsync());
                    }
                    if (IsLoaded) Rebuild();
                }
                catch { /* mantém UI local */ }
            }
        };
        Unloaded += (_, _) =>
        {
            var svc = App.Services.CloudSync;
            svc.ProgressChanged -= OnSyncProgress;
            svc.SyncCompleted -= OnSyncCompleted;
        };
    }

    private void OnSyncCompleted(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncCompletedEvent ev)
    {
        DispatcherQueue?.TryEnqueue(() =>
        {
            if (!IsLoaded) return;
            lastHandledEventId = ev.EventId;
            if (ev.Quota is not null) cachedQuota = ev.Quota;
            ApplyProgress(null);
            Notify(ev.Message, ev.Success ? InfoBarSeverity.Success : InfoBarSeverity.Error);
            Rebuild();
        });
    }

    private void OnSyncProgress(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncProgress progress)
    {
        DispatcherQueue?.TryEnqueue(() =>
        {
            if (IsLoaded) ApplyProgress(progress);
        });
    }

    private void ApplyProgress(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncProgress? p)
    {
        if (p is null || !p.IsActive)
        {
            progressCard.Visibility = Visibility.Collapsed;
            return;
        }
        progressCard.Visibility = Visibility.Visible;
        var hasBytes = p.TotalBytes > 0;
        progressBar.IsIndeterminate = !hasBytes && p.Percent <= 0;
        progressBar.Value = Math.Clamp(p.Percent, 0, 100);
        progressPhaseText.Text = hasBytes || p.Percent > 0
            ? $"{Linguagem.Andamento(p.Phase)} — {p.Percent:0}%"
            : Linguagem.Andamento(p.Phase);
        progressDetailText.Text = Linguagem.Andamento(p.Detail);
        if (hasBytes)
        {
            var speed = p.BytesPerSecond is double bps && bps > 0 ? $" · {MediaInfo.FormatBytes((long)bps)}/s" : "";
            progressStatsText.Text = $"{MediaInfo.FormatBytes(p.BytesTransferred)} / {MediaInfo.FormatBytes(p.TotalBytes)}{speed} · {FormatEta(p.EtaSeconds)}";
        }
        else
        {
            progressStatsText.Text = Linguagem.T("Continua em segundo plano na bandeja do sistema mesmo minimizando ou trocando de aba.");
        }
        cancelSyncBtn.Visibility = App.Services.CloudSync.IsSyncRunning ? Visibility.Visible : Visibility.Collapsed;
    }

    private void Notify(string message, InfoBarSeverity severity)
    {
        statusBar.Message = Linguagem.Andamento(message);
        statusBar.Severity = severity;
        statusBar.IsOpen = true;
    }

    private static string SyncStateLabel(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsCloudProject p)
    {
        if (!p.LocalAvailable) return "só na nuvem";
        return p.SyncState switch
        {
            "synced" => "na nuvem",
            "queued" or "conflict" => "aguardando envio",
            "localOnly" => "só neste PC",
            "restorePending" => "restaurando",
            "failedRetryable" => "nova tentativa na próxima sincronização",
            _ => p.SyncState,
        };
    }

    /// <summary>
    /// Pergunta onde excluir: só deste PC (a nuvem e os outros aparelhos continuam com o projeto) ou do
    /// SLT Cloud também (Lixeira de 90 dias, some de todos os aparelhos).
    /// </summary>
    private async Task ConfirmDeleteAsync(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsCloudProject p)
    {
        var svc = App.Services.CloudSync;
        var deviceOption = p.LocalAvailable && p.InCloud;
        var body = new StackPanel { Spacing = 8, MaxWidth = 460 };
        body.Children.Add(new TextBlock
        {
            TextWrapping = TextWrapping.Wrap,
            Text = !p.LocalAvailable
                ? Linguagem.T("Este projeto já não está neste PC; só existe no SLT Cloud.")
                : p.InCloud
                    ? Linguagem.T("Só deste PC: apaga a cópia daqui e mantém o projeto no SLT Cloud e nos outros aparelhos. Você pode baixar de novo depois.")
                    : Linguagem.T("Este projeto ainda não foi enviado ao SLT Cloud (ou tem alterações sem enviar): ele existe só neste PC."),
        });
        body.Children.Add(new TextBlock
        {
            TextWrapping = TextWrapping.Wrap,
            Text = Linguagem.T("Do SLT Cloud também: vai para a Lixeira por 90 dias e sai de todos os aparelhos. Dá para restaurar nesse prazo."),
        });
        var dlg = new ContentDialog
        {
            Title = Linguagem.T("Excluir \"{0}\"?", p.Title),
            Content = body,
            PrimaryButtonText = Linguagem.T(p.LocalAvailable && !p.InCloud ? "Mover para a Lixeira" : "Do SLT Cloud também"),
            SecondaryButtonText = deviceOption ? Linguagem.T("Só deste PC") : "",
            CloseButtonText = Linguagem.T("Cancelar"),
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = XamlRoot,
        };
        var result = await dlg.ShowAsync();
        if (result == ContentDialogResult.Secondary && deviceOption)
        {
            if (svc.RemoveFromDevice(p.ProjectId))
                Notify(Linguagem.T("\"{0}\" saiu deste PC e continua guardado no SLT Cloud.", p.Title), InfoBarSeverity.Success);
            else
                Notify(Linguagem.T("\"{0}\" ainda tem alterações sem enviar. Sincronize antes de tirar só deste PC.", p.Title), InfoBarSeverity.Warning);
            Rebuild();
        }
        else if (result == ContentDialogResult.Primary)
        {
            svc.MoveToTrash(p.ProjectId);
            Notify(Linguagem.T("\"{0}\" foi para a Lixeira do SLT Cloud (90 dias) e sai de todos os aparelhos na próxima sincronização.", p.Title), InfoBarSeverity.Informational);
            if (svc.CurrentSession is not null) svc.StartBackgroundSync();
            Rebuild();
        }
    }

    private async Task StartAccountDeletionFlowAsync()
    {
        var svc = App.Services.CloudSync;
        var cur = svc.CurrentSession;
        if (cur is null || XamlRoot is null) return;

        var warnDlg = new ContentDialog
        {
            Title = Linguagem.T("Tem certeza?"),
            Content = new TextBlock
            {
                Text = Linguagem.T("Sua conta do SLT Cloud Sync e todos os dados sincronizados serão apagados. Você tem 30 dias para desfazer a exclusão. Depois desse prazo, tudo será apagado definitivamente e não poderá ser recuperado."),
                TextWrapping = TextWrapping.Wrap,
                MaxWidth = 440,
            },
            PrimaryButtonText = Linguagem.T("Continuar"),
            CloseButtonText = Linguagem.T("Cancelar"),
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = XamlRoot,
        };
        if (await warnDlg.ShowAsync() != ContentDialogResult.Primary) return;

        string emailMasked;
        try
        {
            Notify("Enviando código de 8 caracteres para o e-mail da sua conta Google…", InfoBarSeverity.Informational);
            var req = await svc.RequestAccountDeletionAsync();
            emailMasked = req.EmailMasked;
        }
        catch (Exception ex)
        {
            Notify(ex.Message, InfoBarSeverity.Error);
            return;
        }

        string? errorMsg = null;
        while (IsLoaded && XamlRoot is not null)
        {
            var box = new StackPanel { Spacing = 10, MaxWidth = 440 };
            box.Children.Add(new TextBlock
            {
                Text = Linguagem.T("Enviamos um código de 8 caracteres para o e-mail da sua conta Google ({0}). Ele vale por 15 minutos.", emailMasked),
                TextWrapping = TextWrapping.Wrap,
            });
            var codeBox = new TextBox
            {
                Header = Linguagem.T("Código de 8 caracteres"),
                PlaceholderText = "Ex.: A7K9M2P4",
                MaxLength = 12,
            };
            box.Children.Add(codeBox);
            if (!string.IsNullOrWhiteSpace(errorMsg))
            {
                box.Children.Add(new TextBlock
                {
                    Text = Linguagem.T(errorMsg),
                    Foreground = new SolidColorBrush(Microsoft.UI.Colors.IndianRed),
                    TextWrapping = TextWrapping.Wrap,
                });
            }

            var codeDlg = new ContentDialog
            {
                Title = Linguagem.T("Digite o código de confirmação"),
                Content = box,
                PrimaryButtonText = Linguagem.T("Confirmar exclusão"),
                SecondaryButtonText = Linguagem.T("Pedir novo código"),
                CloseButtonText = Linguagem.T("Cancelar"),
                DefaultButton = ContentDialogButton.Primary,
                XamlRoot = XamlRoot,
            };
            var res = await codeDlg.ShowAsync();
            if (res == ContentDialogResult.None) return;

            if (res == ContentDialogResult.Secondary)
            {
                try
                {
                    var req = await svc.RequestAccountDeletionAsync();
                    emailMasked = req.EmailMasked;
                    errorMsg = "Um novo código de 8 caracteres foi enviado para o seu e-mail.";
                }
                catch (Exception ex)
                {
                    errorMsg = ex.Message;
                }
                continue;
            }

            try
            {
                var confirmed = await svc.ConfirmAccountDeletionAsync(codeBox.Text);
                var dataFinal = string.IsNullOrWhiteSpace(confirmed.ScheduledDateLabel)
                    ? FormatDatePtBr(confirmed.DeletionScheduledFor)
                    : confirmed.ScheduledDateLabel;
                cachedQuota = null;
                Notify(
                    Linguagem.T("Sua conta do SLT Cloud Sync será apagada definitivamente em {0}. Até lá, você pode desfazer a exclusão em /cloud-sync ou no app.", dataFinal),
                    InfoBarSeverity.Warning);
                if (IsLoaded) Rebuild();
                return;
            }
            catch (Exception ex)
            {
                errorMsg = ex.Message;
            }
        }
    }

    private void Rebuild()
    {
        RootPanel.Children.Clear();
        var svc = App.Services.CloudSync;
        var session = svc.CurrentSession;

        RootPanel.Children.Add(new TextBlock
        {
            Text = Linguagem.T("SLT Cloud — Sincronização, Backup e Lixeira"),
            FontSize = 24,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
        });
        RootPanel.Children.Add(new TextBlock
        {
            Text = Linguagem.T("Sincronização opcional usando a pasta privada appDataFolder do seu próprio Google Drive, ou backups portáveis .sltbackup sem conta."),
            Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"],
            TextWrapping = TextWrapping.Wrap,
        });
        RootPanel.Children.Add(statusBar);
        RootPanel.Children.Add(progressCard);

        // 1. Cartão de conta Google
        var accountCard = Card();
        var accStack = new StackPanel { Spacing = 8 };
        accStack.Children.Add(new TextBlock { Text = Linguagem.T("Conta Google Drive"), FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        if (session is not null)
        {
            var autoCfg = svc.LoadAutoBackupConfig();
            accStack.Children.Add(new TextBlock
            {
                Text = session.DeletionPending
                    ? Linguagem.T("Exclusão pendente ({0}) · Sincronização pausada", session.EmailMasked)
                    : Linguagem.T("Conectado ({0}) · Manutenção de lixeira 90 dias: {1}", session.EmailMasked, Linguagem.T(session.MaintenanceEnabled ? "Ativa" : "Pendente")),
                TextWrapping = TextWrapping.Wrap,
            });
            if (session.DeletionPending)
            {
                var pendingBanner = new Border
                {
                    BorderBrush = new SolidColorBrush(Microsoft.UI.Colors.IndianRed),
                    BorderThickness = new Thickness(1),
                    CornerRadius = new CornerRadius(8),
                    Padding = new Thickness(12),
                };
                var pendingStack = new StackPanel { Spacing = 8 };
                pendingStack.Children.Add(new TextBlock
                {
                    Text = Linguagem.T("Sua conta do SLT Cloud Sync será apagada definitivamente em {0}. Até lá, você pode desfazer a exclusão em /cloud-sync ou no app.", FormatDatePtBr(session.DeletionScheduledFor)),
                    TextWrapping = TextWrapping.Wrap,
                });
                var undoBtn = new Button
                {
                    Content = Linguagem.T("Desfazer exclusão"),
                    Style = (Style)Application.Current.Resources["BrandActionButtonStyle"],
                };
                undoBtn.Click += async (_, _) =>
                {
                    undoBtn.IsEnabled = false;
                    try
                    {
                        await svc.CancelAccountDeletionAsync();
                        await svc.RefreshSessionAsync();
                        try { cachedQuota = await svc.FetchDriveQuotaAsync(); } catch { }
                        Notify("Exclusão desfeita. Sua conta do SLT Cloud Sync voltou ao normal e a sincronização foi reativada.", InfoBarSeverity.Success);
                        if (IsLoaded) Rebuild();
                    }
                    catch (Exception ex)
                    {
                        Notify(ex.Message, InfoBarSeverity.Error);
                        undoBtn.IsEnabled = true;
                    }
                };
                pendingStack.Children.Add(undoBtn);
                pendingBanner.Child = pendingStack;
                accStack.Children.Add(pendingBanner);
            }
            if (!session.DeletionPending && cachedQuota is { Available: true } q)
            {
                var used = q.UsageBytes is long u ? MediaInfo.FormatBytes(u) : "—";
                var limit = q.LimitBytes is long l ? MediaInfo.FormatBytes(l) : "Ilimitado";
                var free = q.LimitBytes is long l2 && q.UsageBytes is long u2 ? MediaInfo.FormatBytes(Math.Max(0, l2 - u2)) : "—";
                accStack.Children.Add(new TextBlock
                {
                    Text = Linguagem.T("Google Drive: {0} usados / {1} total ({2} livres)", used, limit, free),
                    Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"],
                });
            }
            accStack.Children.Add(new TextBlock
            {
                Text = Linguagem.T("Última sincronização: {0} · Último backup na nuvem: {1}", FormatTimestamp(autoCfg.LastSyncAtMs), FormatTimestamp(autoCfg.LastBackupAtMs)),
                Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"],
            });
            var btns = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            var syncRunning = svc.IsSyncRunning;
            var syncBtn = new Button { Content = Linguagem.T("Sincronizar agora"), Style = (Style)Application.Current.Resources["BrandActionButtonStyle"], IsEnabled = !syncRunning && !session.DeletionPending };
            syncBtn.Click += (_, _) =>
            {
                if (svc.StartBackgroundSync())
                {
                    Notify("Sincronização iniciada em segundo plano (acompanhe aqui, na barra de tarefas ou na bandeja do sistema).", InfoBarSeverity.Informational);
                    Rebuild();
                }
            };
            var cloudBackupBtn = new Button { Content = Linguagem.T("Fazer backup agora"), IsEnabled = !syncRunning && !session.DeletionPending };
            cloudBackupBtn.Click += (_, _) =>
            {
                if (svc.StartBackgroundBackup())
                {
                    Notify("Backup na nuvem iniciado em segundo plano (acompanhe aqui, na barra de tarefas ou na bandeja do sistema).", InfoBarSeverity.Informational);
                    Rebuild();
                }
            };
            var refreshBtn = new Button { Content = Linguagem.T("Atualizar sessão") };
            refreshBtn.Click += async (_, _) =>
            {
                try
                {
                    await svc.RefreshSessionAsync();
                    if (svc.CurrentSession is { DeletionPending: false })
                        cachedQuota = await svc.FetchDriveQuotaAsync();
                    Notify("Sessão SLT Cloud atualizada.", InfoBarSeverity.Success);
                    Rebuild();
                }
                catch (Exception ex) { Notify(ex.Message, InfoBarSeverity.Error); }
            };
            var logoutBtn = new Button { Content = Linguagem.T("Sair deste PC") };
            logoutBtn.Click += async (_, _) =>
            {
                await svc.LogoutThisDeviceAsync();
                cachedQuota = null;
                Notify("Sessão encerrada neste computador. Projetos locais e do Drive preservados.", InfoBarSeverity.Informational);
                Rebuild();
            };
            btns.Children.Add(syncBtn);
            btns.Children.Add(cloudBackupBtn);
            btns.Children.Add(refreshBtn);
            btns.Children.Add(logoutBtn);
            accStack.Children.Add(btns);
            if (!session.DeletionPending)
            {
                var deleteAccountBtn = new Button
                {
                    Content = Linguagem.T("Apagar minha conta do Cloud Sync"),
                    HorizontalAlignment = HorizontalAlignment.Left,
                };
                deleteAccountBtn.Click += async (_, _) => await StartAccountDeletionFlowAsync();
                accStack.Children.Add(deleteAccountBtn);
            }
        }
        else
        {
            accStack.Children.Add(new TextBlock
            {
                Text = Linguagem.T("Modo local ativo. Ao conectar, o navegador padrão abrirá o consentimento Google limitado a drive.appdata. Sessão protegida por DPAPI do Windows."),
                TextWrapping = TextWrapping.Wrap,
            });
            var connectBtn = new Button { Content = Linguagem.T("Conectar Google Drive"), Style = (Style)Application.Current.Resources["BrandActionButtonStyle"] };
            connectBtn.Click += async (_, _) =>
            {
                connectBtn.IsEnabled = false;
                try
                {
                    await svc.SignInWithBrowserAsync();
                    try { cachedQuota = await svc.FetchDriveQuotaAsync(); } catch { }
                    Notify("Google Drive conectado com sucesso.", InfoBarSeverity.Success);
                    if (IsLoaded) Rebuild();
                }
                catch (Exception ex) { Notify(ex.Message, InfoBarSeverity.Error); }
                finally { connectBtn.IsEnabled = true; }
            };
            accStack.Children.Add(connectBtn);
        }
        accountCard.Child = accStack;
        RootPanel.Children.Add(accountCard);

        // 1b. Cartão de Backup e sincronização automática
        var autoCard = Card();
        var autoStack = new StackPanel { Spacing = 8 };
        autoStack.Children.Add(new TextBlock { Text = Linguagem.T("Backup e sincronização automática"), FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        autoStack.Children.Add(new TextBlock
        {
            Text = Linguagem.T("Defina com que frequência o Converter sincroniza e envia backups automáticos para o seu Google Drive."),
            Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"],
            TextWrapping = TextWrapping.Wrap,
        });
        var currentAuto = svc.LoadAutoBackupConfig();
        var scheduleCombo = new ComboBox { Header = Linguagem.T("Frequência automática"), Width = 340, HorizontalAlignment = HorizontalAlignment.Left };
        scheduleCombo.ItemsSource = BackupSchedules.Select(x => Linguagem.T(x.Label)).ToList();
        scheduleCombo.SelectedIndex = Math.Max(0, Array.FindIndex(BackupSchedules, x => x.Id == currentAuto.Schedule));
        scheduleCombo.SelectionChanged += (_, _) =>
        {
            if (scheduleCombo.SelectedIndex < 0 || scheduleCombo.SelectedIndex >= BackupSchedules.Length) return;
            var chosen = BackupSchedules[scheduleCombo.SelectedIndex];
            var updated = svc.LoadAutoBackupConfig() with { Schedule = chosen.Id };
            svc.SaveAutoBackupConfig(updated);
            Notify(Linguagem.T("Backup automático configurado para: {0}.", Linguagem.T(chosen.Label)), InfoBarSeverity.Success);
        };
        autoStack.Children.Add(scheduleCombo);
        autoCard.Child = autoStack;
        RootPanel.Children.Add(autoCard);

        // 2. Cartão de Backup portátil (.sltbackup) — funciona sem conta Google
        var backupCard = Card();
        var bkStack = new StackPanel { Spacing = 8 };
        bkStack.Children.Add(new TextBlock { Text = Linguagem.T("Backup portátil independente (.sltbackup)"), FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        bkStack.Children.Add(new TextBlock { Text = Linguagem.T("Exporte, verifique e importe projetos e configurações entre Windows, Web e Android mesmo offline e sem conta Google."), TextWrapping = TextWrapping.Wrap });
        var pwdBox = new PasswordBox { Header = Linguagem.T("Senha opcional (AES-256-GCM; se perdida, não há recuperação)"), Width = 360, HorizontalAlignment = HorizontalAlignment.Left };
        bkStack.Children.Add(pwdBox);
        var bkRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var exportBtn = new Button { Content = Linguagem.T("Exportar backup completo (.sltbackup)") };
        exportBtn.Click += async (_, _) =>
        {
            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow);
            var folder = NativeFileDialog.PickFolder(hwnd, "Escolher pasta para salvar backup SLT");
            if (string.IsNullOrEmpty(folder)) return;
            var target = Path.Combine(folder, $"slt-converter-backup-{DateTime.Now:yyyyMMdd-HHmmss}.sltbackup");
            var pwd = string.IsNullOrEmpty(pwdBox.Password) ? null : pwdBox.Password;
            exportBtn.IsEnabled = false;
            Notify("Gerando backup portátil .sltbackup em segundo plano…", InfoBarSeverity.Informational);
            try
            {
                var (_, sha, count) = await Task.Run(() => svc.ExportPortableBackupToFile(target, "full", pwd));
                Notify(Linguagem.T("Backup exportado ({0} projeto(s), SHA-256 {1}…).", count, sha[..16]), InfoBarSeverity.Success);
            }
            catch (Exception ex) { Notify(ex.Message, InfoBarSeverity.Error); }
            finally { exportBtn.IsEnabled = true; }
        };
        var verifyBtn = new Button { Content = Linguagem.T("Verificar backup") };
        verifyBtn.Click += async (_, _) =>
        {
            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow);
            var file = NativeFileDialog.PickFile(hwnd, "Verificar backup SLT", [new("Backup SLT", ["sltbackup", "sltproject"])]);
            if (string.IsNullOrEmpty(file)) return;
            var pwd = string.IsNullOrEmpty(pwdBox.Password) ? null : pwdBox.Password;
            verifyBtn.IsEnabled = false;
            try
            {
                var rep = await Task.Run(() => svc.VerifyBackupFile(file, pwd));
                Notify(Linguagem.T("Backup íntegro · Modo: {0} · Projetos: {1} · Ativos: {2} · Criptografado: {3}", rep.Kind, rep.ProjectsCount, rep.AssetsCount, Linguagem.T(rep.Encrypted ? "Sim" : "Não")), InfoBarSeverity.Success);
            }
            catch (Exception ex) { Notify(ex.Message, InfoBarSeverity.Error); }
            finally { verifyBtn.IsEnabled = true; }
        };
        var importBtn = new Button { Content = Linguagem.T("Importar backup") };
        importBtn.Click += async (_, _) =>
        {
            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow);
            var file = NativeFileDialog.PickFile(hwnd, "Importar backup SLT", [new("Backup SLT", ["sltbackup", "sltproject"])]);
            if (string.IsNullOrEmpty(file)) return;
            var pwd = string.IsNullOrEmpty(pwdBox.Password) ? null : pwdBox.Password;
            importBtn.IsEnabled = false;
            Notify("Importando backup portátil em segundo plano…", InfoBarSeverity.Informational);
            try
            {
                var imported = await Task.Run(() => svc.ImportPortableBackupFile(file, pwd, copyOnConflict: true));
                Notify(Linguagem.T("Importação concluída: {0} projeto(s) adicionado(s) sem sobrescrever existentes.", imported), InfoBarSeverity.Success);
                if (IsLoaded) Rebuild();
            }
            catch (Exception ex) { Notify(ex.Message, InfoBarSeverity.Error); }
            finally { importBtn.IsEnabled = true; }
        };
        bkRow.Children.Add(exportBtn);
        bkRow.Children.Add(verifyBtn);
        bkRow.Children.Add(importBtn);
        bkStack.Children.Add(bkRow);
        backupCard.Child = bkStack;
        RootPanel.Children.Add(backupCard);

        // 3. Projetos sincronizáveis (todos os 10 módulos)
        var projectsCard = Card();
        var pStack = new StackPanel { Spacing = 8 };
        var filterCombo = new ComboBox { Header = Linguagem.T("Filtrar por módulo"), Width = 260 };
        var filterItems = new List<string> { "todos" };
        // Figurinhas são exclusivas do Android (WhatsApp no Android) e não aparecem no Windows.
        filterItems.AddRange(CloudSyncConstants.RegisteredModules.Keys.Where(k => k != "stickers"));
        filterCombo.ItemsSource = filterItems.Select(id => Linguagem.T(id)).ToList();
        filterCombo.SelectedIndex = filterItems.IndexOf(moduleFilter);
        filterCombo.SelectionChanged += (_, _) =>
        {
            var index = filterCombo.SelectedIndex;
            if (index >= 0 && filterItems[index] != moduleFilter) { moduleFilter = filterItems[index]; Rebuild(); }
        };
        pStack.Children.Add(new TextBlock { Text = Linguagem.T("Meus projetos (SLT Cloud)"), FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        var searchBox = new TextBox
        {
            Header = Linguagem.T("Pesquisar projetos"),
            PlaceholderText = Linguagem.T("Digite parte do nome"),
            Text = projectSearch,
            Width = 360,
            HorizontalAlignment = HorizontalAlignment.Left,
        };
        var filterRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12 };
        filterRow.Children.Add(searchBox);
        filterRow.Children.Add(filterCombo);
        pStack.Children.Add(filterRow);
        var listPanel = new StackPanel { Spacing = 8 };
        pStack.Children.Add(listPanel);
        var activeProjects = svc.ListProjects(moduleFilter == "todos" ? null : moduleFilter)
            .Where(p => p.Lifecycle == "ACTIVE" && p.ModuleId != "stickers")
            .OrderBy(p => p.Title, StringComparer.CurrentCultureIgnoreCase)
            .ThenBy(p => p.ProjectId, StringComparer.Ordinal)
            .ToList();

        // Só a lista é refeita a cada tecla: o campo de pesquisa mantém o foco e o cursor.
        void FillProjects()
        {
            listPanel.Children.Clear();
            var shown = activeProjects.Where(p => CloudSyncDuplicates.MatchesProjectSearch(p.Title, projectSearch)).ToList();
            if (shown.Count == 0)
            {
                listPanel.Children.Add(new TextBlock
                {
                    Text = activeProjects.Count > 0 && !string.IsNullOrWhiteSpace(projectSearch)
                        ? Linguagem.T("Nenhum projeto encontrado para \"{0}\".", projectSearch.Trim())
                        : Linguagem.T("Nenhum projeto registrado ainda neste filtro."),
                    Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"],
                });
                return;
            }
            foreach (var p in shown)
            {
                var row = new Grid { ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } } };
                var modLabel = p.ModuleId switch
                {
                    "music-studio" => "Estúdio Musical",
                    "video-studio" => "Estúdio de Vídeo",
                    "image-editor" => "Estúdio de Imagem",
                    "stickers" => "Figurinhas (Android)",
                    _ => p.ModuleId,
                };
                row.Children.Add(new TextBlock
                {
                    Text = $"{p.Title} · {Linguagem.T(modLabel)} · {Linguagem.T(SyncStateLabel(p))} · {MediaInfo.FormatBytes(p.EstimatedBytes)}",
                    VerticalAlignment = VerticalAlignment.Center,
                    TextWrapping = TextWrapping.Wrap,
                });
                var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
                if (!p.LocalAvailable)
                {
                    var downloadBtn = new Button { Content = Linguagem.T("Baixar aqui") };
                    downloadBtn.Click += (_, _) =>
                    {
                        svc.DownloadToDevice(p.ProjectId);
                        if (svc.StartBackgroundSync()) Notify(Linguagem.T("\"{0}\" será baixado neste PC agora.", p.Title), InfoBarSeverity.Informational);
                        Rebuild();
                    };
                    actions.Children.Add(downloadBtn);
                }
                else if (p.ModuleId is "music-studio" or "video-studio" or "image-editor")
                {
                    var openBtn = new Button { Content = Linguagem.T("Abrir no estúdio") };
                    openBtn.Click += (_, _) => (App.MainWindow as MainWindow)?.OpenCloudProject(p.ModuleId, p.ProjectId);
                    actions.Children.Add(openBtn);
                }
                var deleteBtn = new Button { Content = Linguagem.T("Excluir"), IsEnabled = !svc.IsSyncRunning };
                deleteBtn.Click += async (_, _) => await ConfirmDeleteAsync(p);
                actions.Children.Add(deleteBtn);
                Grid.SetColumn(actions, 1);
                row.Children.Add(actions);
                listPanel.Children.Add(row);
            }
        }
        searchBox.TextChanged += (_, _) =>
        {
            projectSearch = searchBox.Text;
            FillProjects();
        };
        FillProjects();
        projectsCard.Child = pStack;
        RootPanel.Children.Add(projectsCard);

        // 4. Lixeira universal (90 dias)
        var trashCard = Card();
        var tStack = new StackPanel { Spacing = 8 };
        tStack.Children.Add(new TextBlock { Text = Linguagem.T("Lixeira (retenção de 90 dias)"), FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        var trashItems = svc.ListTrash(moduleFilter == "todos" ? null : moduleFilter)
            .Where(t => t.ModuleId != "stickers")
            .ToList();
        if (trashItems.Count == 0)
        {
            tStack.Children.Add(new TextBlock { Text = Linguagem.T("A lixeira está vazia."), Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"] });
        }
        else
        {
            var emptyBtn = new Button { Content = Linguagem.T("Esvaziar lixeira ({0})", trashItems.Count.ToString()) };
            emptyBtn.Click += async (_, _) =>
            {
                var dlg = new ContentDialog
                {
                    Title = Linguagem.T("Esvaziar lixeira"),
                    Content = Linguagem.T("Excluir definitivamente {0} item(ns)? Esta ação é irreversível.", trashItems.Count.ToString()),
                    PrimaryButtonText = Linguagem.T("Excluir definitivamente"),
                    CloseButtonText = Linguagem.T("Cancelar"),
                    XamlRoot = XamlRoot,
                };
                if (await dlg.ShowAsync() == ContentDialogResult.Primary)
                {
                    svc.PurgeFromTrash(trashItems.Select(x => x.ProjectId));
                    Notify("Lixeira esvaziada.", InfoBarSeverity.Informational);
                    Rebuild();
                }
            };
            tStack.Children.Add(emptyBtn);

            foreach (var item in trashItems)
            {
                var row = new Grid { ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } } };
                var remaining = TimeSpan.FromMilliseconds(Math.Max(0, item.PurgeAfterMs - DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));
                row.Children.Add(new TextBlock { Text = Linguagem.T("{0} · {1} · {2}d restantes · {3}", item.Title, item.ModuleId, (int)remaining.TotalDays, MediaInfo.FormatBytes(item.EstimatedBytes)), VerticalAlignment = VerticalAlignment.Center });
                var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
                var restoreBtn = new Button { Content = Linguagem.T("Restaurar") };
                restoreBtn.Click += (_, _) => { svc.RestoreFromTrash([item.ProjectId]); Rebuild(); };
                var purgeBtn = new Button { Content = Linguagem.T("Excluir") };
                purgeBtn.Click += (_, _) => { svc.PurgeFromTrash([item.ProjectId]); Rebuild(); };
                actions.Children.Add(restoreBtn);
                actions.Children.Add(purgeBtn);
                Grid.SetColumn(actions, 1);
                row.Children.Add(actions);
                tStack.Children.Add(row);
            }
        }
        trashCard.Child = tStack;
        RootPanel.Children.Add(trashCard);
    }

    private static Border Card() => new()
    {
        Background = (Brush)Application.Current.Resources["BrandSurfaceBrush"],
        BorderBrush = (Brush)Application.Current.Resources["BrandStrokeBrush"],
        BorderThickness = new Thickness(1),
        CornerRadius = new CornerRadius(10),
        Padding = new Thickness(16),
    };
}
