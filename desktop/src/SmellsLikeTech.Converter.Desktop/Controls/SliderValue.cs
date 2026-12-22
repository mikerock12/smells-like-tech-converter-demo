using System.Globalization;
using System.Runtime.CompilerServices;
using Microsoft.UI.Xaml.Controls;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>
/// Mostra o valor atual no rótulo de um controle deslizante ("Ganho (dB): 4,5"), atualizado a cada mudança:
/// sem isso o usuário não sabe quanto de ganho ou efeito está aplicando.
/// </summary>
internal static class SliderValue
{
    private static readonly CultureInfo PtBr = CultureInfo.GetCultureInfo("pt-BR");
    private static readonly ConditionalWeakTable<Slider, object> Attached = new();

    /// <summary>Casas decimais pela extensão do controle: 0–1 mostra centésimos, até 10 décimos, acima disso inteiros.</summary>
    public static string Format(double value, double minimum, double maximum)
    {
        var range = Math.Abs(maximum - minimum);
        var format = range > 100 ? "0" : range > 10 ? "0.#" : "0.##";
        return value.ToString(format, PtBr);
    }

    public static string Percent(double fraction) => (fraction * 100).ToString("0", PtBr) + "%";

    /// <summary>Acrescenta ": valor" ao rótulo (texto) do controle. Chamar de novo no mesmo controle não duplica.</summary>
    public static void InHeader(Slider slider, Func<double, string>? format = null)
    {
        if (slider.Header is not string baseText || baseText.Length == 0) return;
        if (Attached.TryGetValue(slider, out _)) return;
        Attached.Add(slider, baseText);
        var f = format ?? (v => Format(v, slider.Minimum, slider.Maximum));
        void Update() => slider.Header = $"{baseText}: {f(slider.Value)}";
        Update();
        slider.ValueChanged += (_, _) => Update();
    }
}
