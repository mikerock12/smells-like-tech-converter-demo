using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Infrastructure.Player;
using Windows.System;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// "Formatos do SLT Player": cada formato com uma chave (aparece ou não em "Abrir com") e um botão
/// "Tornar padrão", que abre o diálogo do próprio Windows para aquele formato.
/// </summary>
public sealed partial class PlayerPage
{
    private static PlayerFileAssociations CreateAssociations() => new(
        Environment.ProcessPath ?? Path.Combine(AppContext.BaseDirectory, "SmellsLikeTechConverter.exe"),
        Path.Combine(AppContext.BaseDirectory, "Assets"));

    private static string FamilyLabel(PlayerFormatFamily family) => family switch
    {
        PlayerFormatFamily.Audio => Linguagem.T("Música"),
        PlayerFormatFamily.Video => Linguagem.T("Vídeo"),
        PlayerFormatFamily.Image => Linguagem.T("Imagem"),
        _ => Linguagem.T("Documento"),
    };

    private async void OnDefaultApps(object sender, RoutedEventArgs args)
    {
        var associations = CreateAssociations();
        nint owner = App.MainWindow is { } window ? WinRT.Interop.WindowNative.GetWindowHandle(window) : 0;
        var list = new StackPanel { Spacing = 4 };
        var statuses = new List<(PlayerFormat Format, ToggleSwitch Toggle, TextBlock State)>();

        void Refresh()
        {
            foreach (var (format, toggle, state) in statuses)
            {
                toggle.IsOn = associations.IsOffered(format);
                state.Text = associations.IsDefault(format) ? Linguagem.T("Padrão") : "";
            }
        }

        list.Children.Add(new TextBlock
        {
            Text = Linguagem.T("Ligue os formatos que o SLT Player deve oferecer em \"Abrir com\". Para abrir sempre com ele, use \"Tornar padrão\": o Windows pergunta e você marca \"Sempre usar este aplicativo\"."),
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, 0, 0, 8),
        });
        var all = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Margin = new Thickness(0, 0, 0, 8) };
        var allOn = new Button { Content = Linguagem.T("Oferecer todos") };
        var allOff = new Button { Content = Linguagem.T("Nenhum") };
        all.Children.Add(allOn);
        all.Children.Add(allOff);
        list.Children.Add(all);

        foreach (var group in PlayerFormats.All.GroupBy(f => f.Family))
        {
            list.Children.Add(new TextBlock
            {
                Text = FamilyLabel(group.Key),
                Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"],
                Margin = new Thickness(0, 10, 0, 2),
            });
            foreach (var format in group)
            {
                var row = new Grid { ColumnSpacing = 8 };
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                var toggle = new ToggleSwitch
                {
                    Header = null,
                    OnContent = format.Extension,
                    OffContent = format.Extension,
                    MinWidth = 0,
                };
                AutomationProperties.SetName(toggle, $"{Linguagem.T("Abrir com o SLT Player")}: {format.Extension}");
                var state = new TextBlock { VerticalAlignment = VerticalAlignment.Center, Opacity = 0.75 };
                var makeDefault = new Button { Content = Linguagem.T("Tornar padrão") };
                AutomationProperties.SetName(makeDefault, $"{Linguagem.T("Tornar padrão")}: {format.Extension}");
                Grid.SetColumn(state, 1);
                Grid.SetColumn(makeDefault, 2);
                row.Children.Add(toggle);
                row.Children.Add(state);
                row.Children.Add(makeDefault);
                toggle.Toggled += (_, _) =>
                {
                    if (toggle.IsOn == associations.IsOffered(format)) return;
                    try
                    {
                        associations.SetOffered(format, toggle.IsOn);
                        PlayerFileAssociations.NotifyShell();
                    }
                    catch
                    {
                        toggle.IsOn = associations.IsOffered(format);
                    }
                };
                makeDefault.Click += (_, _) =>
                {
                    if (!associations.IsOffered(format))
                    {
                        associations.SetOffered(format, true);
                        PlayerFileAssociations.NotifyShell();
                    }
                    PlayerFileAssociations.ShowMakeDefaultDialog(owner, format);
                    Refresh();
                };
                statuses.Add((format, toggle, state));
                list.Children.Add(row);
            }
        }

        void SetAll(bool on)
        {
            foreach (var (format, _, _) in statuses)
            {
                try { associations.SetOffered(format, on); } catch { /* chave protegida: segue para a próxima */ }
            }
            PlayerFileAssociations.NotifyShell();
            Refresh();
        }
        allOn.Click += (_, _) => SetAll(true);
        allOff.Click += (_, _) => SetAll(false);
        Refresh();

        var dialog = new ContentDialog
        {
            Title = Linguagem.T("Formatos do SLT Player"),
            Content = new ScrollViewer { Content = list, MaxHeight = 520 },
            PrimaryButtonText = Linguagem.T("Aplicativos padrão do Windows"),
            CloseButtonText = Linguagem.T("Fechar"),
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = XamlRoot,
        };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary)
        {
            await Launcher.LaunchUriAsync(new Uri($"ms-settings:defaultapps?registeredAppUser={PlayerFileAssociations.RegisteredName}"));
        }
    }
}
