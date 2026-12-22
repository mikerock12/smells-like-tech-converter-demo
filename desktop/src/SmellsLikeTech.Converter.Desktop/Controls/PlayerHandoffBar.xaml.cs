using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Desktop.Controls;

public sealed partial class PlayerHandoffBar : UserControl
{
    private long? pointAUs;
    private long? pointBUs;
    private bool updatingTracks;
    private readonly List<string> audioTrackIds = [];
    private readonly List<string> videoTrackIds = [];

    public Func<long>? CurrentPositionUs { get; set; }
    public event Action<PlayerSelectionRange?>? RangeChanged;
    public event Action<IReadOnlyDictionary<string, string>>? TracksChanged;
    public event Action<bool>? CloudBackupToggled;
    public event Action? RestoreFromCloudRequested;

    public PlayerHandoffBar()
    {
        InitializeComponent();
    }

    public PlayerSelectionRange? CurrentRange =>
        pointAUs is long a && pointBUs is long b && b > a ? new PlayerSelectionRange(a, b) : null;

    public IReadOnlyDictionary<string, string> SelectedTracks()
    {
        var tracks = new Dictionary<string, string>(StringComparer.Ordinal);
        if (AudioTrackBox.SelectedIndex >= 0 && AudioTrackBox.SelectedIndex < audioTrackIds.Count)
            tracks["audio"] = audioTrackIds[AudioTrackBox.SelectedIndex];
        if (VideoTrackBox.SelectedIndex >= 0 && VideoTrackBox.SelectedIndex < videoTrackIds.Count)
            tracks["video"] = videoTrackIds[VideoTrackBox.SelectedIndex];
        return tracks;
    }

    public void SetMediaMode(bool isMedia)
    {
        var visibility = isMedia ? Visibility.Visible : Visibility.Collapsed;
        MarkAButton.Visibility = MarkBButton.Visibility = visibility;
        if (!isMedia)
        {
            ClearRange();
            SetTracks([], [], null);
        }
    }

    public void SetTracks(
        IReadOnlyList<(string Id, string Label)> audioTracks,
        IReadOnlyList<(string Id, string Label)> videoTracks,
        IReadOnlyDictionary<string, string>? preferred)
    {
        updatingTracks = true;
        try
        {
            audioTrackIds.Clear();
            audioTrackIds.AddRange(audioTracks.Select(t => t.Id));
            AudioTrackBox.ItemsSource = audioTracks.Select(t => t.Label).ToList();
            AudioTrackBox.Visibility = audioTracks.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
            if (audioTracks.Count > 0)
            {
                var idx = preferred is not null && preferred.TryGetValue("audio", out var prefAudio)
                    ? audioTrackIds.IndexOf(prefAudio)
                    : 0;
                AudioTrackBox.SelectedIndex = idx >= 0 ? idx : 0;
            }

            videoTrackIds.Clear();
            videoTrackIds.AddRange(videoTracks.Select(t => t.Id));
            VideoTrackBox.ItemsSource = videoTracks.Select(t => t.Label).ToList();
            VideoTrackBox.Visibility = videoTracks.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
            if (videoTracks.Count > 0)
            {
                var idx = preferred is not null && preferred.TryGetValue("video", out var prefVideo)
                    ? videoTrackIds.IndexOf(prefVideo)
                    : 0;
                VideoTrackBox.SelectedIndex = idx >= 0 ? idx : 0;
            }
        }
        finally { updatingTracks = false; }
    }

    public void SetRange(PlayerSelectionRange? range)
    {
        pointAUs = range?.StartUs;
        pointBUs = range?.EndUs;
        UpdateRangeUi();
    }

    public void ClearRange()
    {
        pointAUs = null;
        pointBUs = null;
        UpdateRangeUi();
        RangeChanged?.Invoke(null);
    }

    public void SetCloudBackupEnabled(bool enabled) => CloudBackupBox.IsChecked = enabled;

    public void ShowStatus(string message)
    {
        BackupStatus.Text = message;
        BackupStatus.Visibility = string.IsNullOrWhiteSpace(message) ? Visibility.Collapsed : Visibility.Visible;
    }

    private void OnMarkA(object sender, RoutedEventArgs e)
    {
        pointAUs = Math.Max(0, CurrentPositionUs?.Invoke() ?? 0);
        if (pointBUs is long b && b <= pointAUs) pointBUs = null;
        UpdateRangeUi();
        RangeChanged?.Invoke(CurrentRange);
    }

    private void OnMarkB(object sender, RoutedEventArgs e)
    {
        var now = Math.Max(0, CurrentPositionUs?.Invoke() ?? 0);
        if (pointAUs is null) pointAUs = 0;
        if (now <= pointAUs.Value) now = pointAUs.Value + 1_000_000;
        pointBUs = now;
        UpdateRangeUi();
        RangeChanged?.Invoke(CurrentRange);
    }

    private void OnClearRange(object sender, RoutedEventArgs e) => ClearRange();

    private void OnTrackChanged(object sender, SelectionChangedEventArgs e)
    {
        if (updatingTracks) return;
        TracksChanged?.Invoke(SelectedTracks());
    }

    private void OnCloudBackupToggle(object sender, RoutedEventArgs e) =>
        CloudBackupToggled?.Invoke(CloudBackupBox.IsChecked == true);

    private void OnRestoreCloud(object sender, RoutedEventArgs e) =>
        RestoreFromCloudRequested?.Invoke();

    private void UpdateRangeUi()
    {
        var hasAny = pointAUs is not null || pointBUs is not null;
        ClearRangeButton.Visibility = hasAny ? Visibility.Visible : Visibility.Collapsed;
        RangeText.Visibility = hasAny ? Visibility.Visible : Visibility.Collapsed;
        if (!hasAny)
        {
            RangeText.Text = "";
            return;
        }
        var aText = pointAUs is long a ? FormatClock(a) : "—";
        var bText = pointBUs is long b ? FormatClock(b) : "—";
        RangeText.Text = $"A {aText} – B {bText}";
    }

    private static string FormatClock(long us)
    {
        var totalSeconds = Math.Max(0, us / 1_000_000.0);
        var ts = TimeSpan.FromSeconds(totalSeconds);
        return ts.TotalHours >= 1 ? ts.ToString(@"hh\:mm\:ss\.f") : ts.ToString(@"mm\:ss\.f");
    }
}
