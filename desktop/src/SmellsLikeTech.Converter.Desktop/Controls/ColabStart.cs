using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Infrastructure.Remote;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>Liga a máquina do Colab só depois da confirmação, com a placa, a taxa e o teto de gasto.</summary>
internal static class ColabStart
{
    /// <summary>Falso quando a pessoa desiste.</summary>
    public static async Task<bool> AskAndStartAsync(RemoteMotorService motor, XamlRoot root, CancellationToken token)
    {
        await motor.RefreshColabAsync(token);
        if (motor.WhyNotStartColab() is { } reason) throw new ConversionException("colab_budget", reason);
        var chosen = ColabBudget.Gpus.First(g => g.Id == motor.Settings.Gpu);
        var limits = motor.Settings.Limits;
        var balance = motor.Status.Colab.Usage!.Balance;
        var available = ColabBudget.MinutesAvailable(limits, balance, chosen.IndicativeRate);
        var dialog = new ContentDialog
        {
            Title = Linguagem.T("Ligar a máquina do Colab?"),
            Content = new TextBlock
            {
                TextWrapping = TextWrapping.Wrap,
                Text = Linguagem.T("{0}, cerca de {1} CCU por hora. Saldo atual: {2} CCUs. O gasto começa quando a máquina liga e continua até ela desligar. Com os seus limites, ela fica ligada no máximo {3} e gasta até cerca de {4} CCUs.",
                    chosen.Label, $"{chosen.IndicativeRate:0.00}", $"{balance:0.00}", Time(available * 60), $"{Math.Min(limits.SessionCap, chosen.IndicativeRate * available / 60):0.0}"),
            },
            PrimaryButtonText = Linguagem.T("Ligar e gastar CCUs"), CloseButtonText = Linguagem.T("Cancelar"), DefaultButton = ContentDialogButton.Close, XamlRoot = root,
        };
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return false;
        await motor.StartColabAsync(token);
        return true;
    }

    public static string Time(double seconds) => seconds >= 3600 ? $"{(int)(seconds / 3600)} h {(int)(seconds % 3600 / 60)} min" : seconds >= 90 ? $"{seconds / 60:0} min" : $"{seconds:0} s";
}
