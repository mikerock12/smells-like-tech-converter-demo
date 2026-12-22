using Windows.Media.Core;
using Windows.Media.Playback;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>Controla a reprodução do vídeo e do áudio processado pelo mesmo relógio WinRT.</summary>
internal sealed class PlayerProcessedVideo : IPlayerProcessedAudio
{
    private readonly PlayerVideoDsp dsp;
    private readonly MediaSource mediaSource;
    private Exception? failure;
    private int ended;
    private bool playing;
    private bool disposed;

    private PlayerProcessedVideo(PlayerVideoDsp dsp, string name)
    {
        this.dsp = dsp;
        mediaSource = MediaSource.CreateFromMediaStreamSource(dsp.Source);
        Player = new MediaPlayer { AutoPlay = false };
        Player.CommandManager.IsEnabled = false;
        Item = new MediaPlaybackItem(mediaSource);

        var properties = Item.GetDisplayProperties();
        properties.Type = Windows.Media.MediaPlaybackType.Video;
        properties.VideoProperties.Title = name;
        Item.ApplyDisplayProperties(properties);
        Player.MediaEnded += (_, _) => Volatile.Write(ref ended, 1);
        Player.MediaFailed += (_, args) => Volatile.Write(ref failure, new InvalidDataException(args.ErrorMessage, dsp.Failure));
    }

    public static async Task<PlayerProcessedVideo> OpenAsync(string path, TimeSpan start, PlayerTempoSettings settings,
        PlayerSoundSettings sound, CancellationToken cancellation)
    {
        var dsp = await Task.Run(() => new PlayerVideoDsp(path, start, settings, sound), cancellation);
        PlayerProcessedVideo? video = null;
        try
        {
            cancellation.ThrowIfCancellationRequested();
            video = new PlayerProcessedVideo(dsp, Path.GetFileNameWithoutExtension(path));
            var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            void OnOpened(MediaPlayer player, object args) => opened.TrySetResult();
            void OnFailed(MediaPlayer player, MediaPlayerFailedEventArgs args) =>
                opened.TrySetException(new InvalidDataException(args.ErrorMessage, dsp.Failure));
            video.Player.MediaOpened += OnOpened;
            video.Player.MediaFailed += OnFailed;
            try
            {
                video.Player.Source = video.Item;
                await opened.Task.WaitAsync(TimeSpan.FromSeconds(12), cancellation);
            }
            finally
            {
                video.Player.MediaOpened -= OnOpened;
                video.Player.MediaFailed -= OnFailed;
            }
            return video;
        }
        catch
        {
            if (video is not null) video.Dispose();
            else dsp.Dispose();
            throw;
        }
    }

    public MediaPlayer Player { get; }
    public MediaPlaybackItem Item { get; }
    public Exception? Failure => dsp.Failure ?? Volatile.Read(ref failure);
    public bool IsEnded => Volatile.Read(ref ended) != 0;
    public bool IsPlaying => playing && !IsEnded;
    public TimeSpan Start => dsp.Start;
    public TimeSpan Duration => dsp.Duration;
    public TimeSpan Position => IsEnded ? Duration : dsp.ToSourceTime(Player.PlaybackSession.Position);
    public int ProcessRate => dsp.ProcessRate;
    public int SourceChannels => dsp.SourceChannels;
    public float Volume { get => (float)Player.Volume; set => Player.Volume = value; }
    public bool StereoEffectsAvailable => dsp.StereoEffectsAvailable;
    public float Peak => dsp.Peak;
    public float Rms => dsp.Rms;
    public bool Analyze { set => dsp.Analyze = value; }
    public float[]? Spectrum => dsp.Spectrum;
    public PlayerSoundSettings Sound { set => dsp.Sound = value; }

    public void Play()
    {
        Player.Play();
        playing = true;
    }

    public void Pause()
    {
        Player.Pause();
        playing = false;
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        Player.Dispose();
        mediaSource.Dispose();
        dsp.Dispose();
    }
}
