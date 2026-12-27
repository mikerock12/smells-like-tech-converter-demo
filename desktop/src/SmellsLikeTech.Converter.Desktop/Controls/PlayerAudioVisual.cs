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
    private const int Bars = 48;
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
    private double phase;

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
        var light = (Windows.UI.Color)Application.Current.Resources["SystemAccentColorLight3"];
        bands = CreateBars(spectrum, Bars, new LinearGradientBrush
        {
            StartPoint = new(0, 0), EndPoint = new(0, 1),
            GradientStops = { new GradientStop { Color = light, Offset = 0 }, new GradientStop { Color = accent, Offset = 1 } },
        });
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
        phase += .087;
        var moving = false;
        for (var i = 0; i < Bars; i++)
        {
            var target = !frame.Playing ? Rest : frame.Bands is { Length: > 0 } real ? Band(real, i)
                : .12 + .3 * Math.Abs(Math.Sin(phase * 1.7 + i * .45)) * Math.Abs(Math.Sin(phase * .6 + i * .13));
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
        for (var i = 0; i < Bars; i++) Place(bands[i], i, width, Math.Max(3, levels[i] * height), spectrum.ActualHeight);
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
