using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Infrastructure.Remote;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>"Rodar na minha VPS" (ou no Colab) junto do modelo pesado, com o estado da máquina.</summary>
public sealed class RemoteMotorToggle : UserControl
{
    private readonly RemoteMotorService motor;
    private readonly ToggleSwitch use = new();
    private readonly TextBlock text = new() { FontSize = 12, TextWrapping = TextWrapping.Wrap, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"] };
    private bool filling;

    /// <summary>Null no plugin e no Player, que não têm motor remoto.</summary>
    public static RemoteMotorToggle? Create(Action changed) => App.Services.Remote is { } motor ? new RemoteMotorToggle(motor, changed) : null;

    private RemoteMotorToggle(RemoteMotorService motor, Action changed)
    {
        this.motor = motor;
        var settings = new HyperlinkButton { Content = Linguagem.T("Configurar VPS ou Colab"), Padding = new Thickness(0) };
        settings.Click += (_, _) => (App.MainWindow as MainWindow)?.OpenSettings();
        Content = new StackPanel { Spacing = 4, Children = { use, text, settings } };
        use.Toggled += async (_, _) =>
        {
            if (filling) return;
            try
            {
                await motor.SaveAsync(motor.Settings with { Enabled = use.IsOn });
                changed();
            }
            catch (Exception e) when (e is ConversionException or IOException or UnauthorizedAccessException) { text.Text = Linguagem.T(e.Message); }
        };
        Loaded += (_, _) => { motor.Changed += OnChanged; Refresh(); };
        Unloaded += (_, _) => motor.Changed -= OnChanged;
        Refresh();
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(Refresh);

    private void Refresh()
    {
        var colab = motor.Settings.Kind == RemoteKind.Colab;
        filling = true;
        use.Header = Linguagem.T(colab ? "Rodar no meu Colab" : "Rodar na minha VPS");
        use.IsOn = motor.Settings.Enabled;
        use.IsEnabled = motor.Configured || motor.Settings.Enabled;
        filling = false;
        var status = motor.Status;
        text.Text = !use.IsEnabled ? Linguagem.T("Conecte uma VPS ou o Colab, seus, para rodar os modelos pesados mais rápido.")
            : !motor.Settings.Enabled ? Linguagem.T("Desligado: os modelos rodam neste computador.")
            : status.Phase == RemotePhase.Failed ? Linguagem.T(status.Message)
            : motor.Connected ? $"{Linguagem.T(colab ? "Colab conectado" : "VPS conectada")} · {status.Machine?.Label}. {Linguagem.T("O áudio vai só para a sua máquina e é apagado no fim.")}"
            : colab ? Linguagem.T("A máquina do Colab está desligada. Ligue nas Configurações antes de começar.")
            : Linguagem.T("A VPS conecta sozinha quando o trabalho começar.");
    }
}
