using Microsoft.UI;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;

namespace SmellsLikeTech.Converter.Desktop.Controls;

public sealed class PlayerAudioVisual : StackPanel
{
    public const int WaveBins = 96;
    private readonly Canvas spectrum = new() { Height = 72 };
    private readonly Canvas waveform = new() { Height = 48 };
    private readonly Rectangle[] bands = CreateBars(32, Colors.DodgerBlue);
    private readonly Rectangle[] wave = CreateBars(WaveBins, Colors.MediumSeaGreen);

    public PlayerAudioVisual()
    {
        Spacing = 4;
        Children.Add(new TextBlock { Text = Linguagem.T("Espectro de áudio") });
        Children.Add(spectrum);
        Children.Add(new TextBlock { Text = Linguagem.T("Forma de onda") });
        Children.Add(waveform);
        foreach (var bar in bands) spectrum.Children.Add(bar);
        foreach (var bar in wave) waveform.Children.Add(bar);
    }

    public void Update(float[]? current, float[] envelope)
    {
        Draw(spectrum, bands, current, centered: false);
        Draw(waveform, wave, envelope, centered: true);
    }

    private static Rectangle[] CreateBars(int count, Windows.UI.Color color)
    {
        var fill = new SolidColorBrush(color);
        return Enumerable.Range(0, count).Select(_ => new Rectangle { Fill = fill }).ToArray();
    }

    private static void Draw(Canvas canvas, Rectangle[] bars, float[]? values, bool centered)
    {
        var spacing = canvas.ActualWidth / bars.Length;
        for (var i = 0; i < bars.Length; i++)
        {
            var level = values is not null && i < values.Length ? Math.Clamp(values[i], 0f, 1f) : 0;
            bars[i].Width = Math.Max(0, spacing - 1);
            bars[i].Height = level * canvas.Height;
            Canvas.SetLeft(bars[i], i * spacing);
            Canvas.SetTop(bars[i], (canvas.Height - bars[i].Height) * (centered ? .5 : 1));
        }
    }
}
