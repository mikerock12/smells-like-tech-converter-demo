using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>As bandas do instante e a forma de onda já ouvida; sem bandas, a música toca e o som ainda não foi lido.</summary>
internal readonly record struct PlayerVisualFrame(bool Playing, float[]? Bands, float[]? Envelope);

/// <summary>
/// O palco da música: o nome da faixa e o espectro animado, como no Android. As barras seguem as
/// bandas reais do som; pausada, a música deixa as barras descansarem e o relógio para.
/// </summary>
public sealed partial class PlayerAudioVisual : Grid
{
    public const int WaveBins = 96;
    private const int Bars = 112;
    private const double Rest = .015;
    private readonly TextBlock title = new()
    {
        FontSize = 20, TextAlignment = TextAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis,
        HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 0, 0, 8),
    };
    private readonly Canvas spectrum = new();
    private readonly Canvas waveform = new() { Height = 36, Margin = new Thickness(0, 12, 0, 0) };
    private readonly Rectangle[] bands;
    private readonly Rectangle[] wave;
    private readonly double[] levels = new double[Bars];
    private readonly DispatcherQueueTimer timer;
    private int phase;
    private readonly Rectangle[] upper, lower;
    private readonly bool effects = App.Services.Settings.PlayerArgb && new Windows.UI.ViewManagement.UISettings().AnimationsEnabled;

    public PlayerAudioVisual()
    {
        Padding = new Thickness(24, 20, 24, 16);
        // Fundo transparente, e não nulo, para o clique no palco chegar aqui.
        Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        SetRow(spectrum, 1);
        SetRow(waveform, 2);
        Children.Add(title);
        Children.Add(spectrum);
        Children.Add(waveform);
        AutomationProperties.SetName(spectrum, Linguagem.T("Espectro de áudio"));
        AutomationProperties.SetName(waveform, Linguagem.T("Forma de onda"));
        var accent = (Windows.UI.Color)Application.Current.Resources["SystemAccentColor"];
        bands = CreateBars(spectrum, Bars, new SolidColorBrush(accent));
        upper = CreateBars(spectrum, Bars, null!);
        lower = CreateBars(spectrum, Bars, null!);
        if (effects)
        {
            for (var i = 0; i < Bars; i++)
            {
                bands[i].Fill = new LinearGradientBrush
                {
                    StartPoint = new(0, 0), EndPoint = new(0, 1),
                    GradientStops = { new GradientStop { Offset = 0 }, new GradientStop { Offset = .5 }, new GradientStop { Offset = 1 } },
                };
                upper[i].Fill = lower[i].Fill = new SolidColorBrush();
            }
            Paint();
        }
        wave = CreateBars(waveform, WaveBins, new SolidColorBrush(accent) { Opacity = .6 });
        timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMilliseconds(33);
        timer.Tick += (_, _) => Tick();
        spectrum.SizeChanged += (_, _) => DrawSpectrum();
        Unloaded += (_, _) => timer.Stop();
    }

    /// <summary>De onde vem o som a cada quadro da animação.</summary>
    internal Func<PlayerVisualFrame>? Source { get; set; }

    /// <summary>Altura média das barras, de 0 a 1: mostra que o espectro se mexe.</summary>
    internal double Level => levels.Average();

    public string Title { set => title.Text = value; }

    public void Start() => timer.Start();

    public void Stop()
    {
        timer.Stop();
        Array.Clear(levels);
    }

    private void Tick()
    {
        PlayerVisualFrame frame;
        try { frame = Source?.Invoke() ?? default; }
        catch (Exception error) when (error is not OutOfMemoryException) { frame = default; }
        if (effects && frame.Playing && ++phase % 3 == 0) Paint();
        var moving = false;
        for (var i = 0; i < Bars; i++)
        {
            var target = !frame.Playing ? Rest : frame.Bands is { Length: > 0 } real ? Band(real, i)
                : Rest;
            // Sobe rápido e desce devagar, como nos medidores de áudio.
            levels[i] += (target - levels[i]) * (target > levels[i] ? .6 : .18);
            moving |= Math.Abs(levels[i] - Rest) > .004;
        }
        if (frame.Playing || moving) DrawSpectrum();
        if (frame.Envelope is { } envelope) DrawWave(envelope);
    }

    /// <summary>As 32 bandas do núcleo, com valores intermediários entre elas.</summary>
    private static double Band(float[] real, int bar)
    {
        var at = bar * (real.Length - 1) / (double)(Bars - 1);
        var low = (int)at;
        var high = Math.Min(low + 1, real.Length - 1);
        return Math.Clamp(real[low] + (real[high] - real[low]) * (at - low), Rest, 1);
    }

    private static Rectangle[] CreateBars(Canvas canvas, int count, Brush fill)
    {
        var bars = new Rectangle[count];
        for (var i = 0; i < count; i++) canvas.Children.Add(bars[i] = new Rectangle { Fill = fill });
        return bars;
    }

    private void DrawSpectrum()
    {
        var (width, height) = (spectrum.ActualWidth / Bars, Math.Min(spectrum.ActualHeight, 360));
        if (width <= 0 || height <= 0) return;
        for (var i = 0; i < Bars; i++)
        {
            var h = Math.Max(2, levels[i] * height * .9);
            Place(bands[i], i, width, h, spectrum.ActualHeight);
            if (!effects) continue;
            var dot = h > 4 ? Math.Min(width * .62, 5) : 0;
            Place(upper[i], i, width, dot, spectrum.ActualHeight - h * 1.06);
            Place(lower[i], i, width, dot, spectrum.ActualHeight + h * 1.06);
        }
    }

    private void Paint()
    {
        for (var i = 0; i < Bars; i++)
        {
            var hue = (545 - 275.0 * i / Bars + phase * (2.0 / 3)) % 360 / 60;
            byte Channel(double offset) => (byte)(245 - 212 * Math.Clamp(Math.Min((hue + offset) % 6, 4 - (hue + offset) % 6), 0, 1));
            var color = Windows.UI.Color.FromArgb(255, Channel(5), Channel(3), Channel(1));
            var stops = ((LinearGradientBrush)bands[i].Fill).GradientStops;
            stops[1].Color = color;
            ((SolidColorBrush)upper[i].Fill).Color = color;
            color.A = 40;
            stops[0].Color = stops[2].Color = color;
        }
    }

    private void DrawWave(float[] envelope)
    {
        var width = waveform.ActualWidth / WaveBins;
        if (width <= 0) return;
        for (var i = 0; i < WaveBins; i++)
            Place(wave[i], i, width, Math.Max(1, Math.Clamp(i < envelope.Length ? envelope[i] : 0, 0, 1) * waveform.Height), waveform.Height);
    }

    private static void Place(Rectangle bar, int index, double slot, double height, double area)
    {
        bar.Width = slot * .72;
        bar.Height = height;
        bar.RadiusX = bar.RadiusY = Math.Min(slot * .3, height / 2);
        Canvas.SetLeft(bar, index * slot + slot * .14);
        Canvas.SetTop(bar, (area - height) / 2);
    }
}
