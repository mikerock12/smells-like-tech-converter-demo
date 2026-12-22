using SmellsLikeTech.Converter.Desktop.Services;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class LaunchRequestTests
{
    [Fact]
    public void Player_request_opens_the_player_alone_and_round_trips_through_the_pipe()
    {
        var request = LaunchRequest.Parse(["--player", "--open", @"C:\Mídias\show.mp4", @"D:\a.flac"]);
        Assert.NotNull(request);
        Assert.True(request!.IsPlayer);
        Assert.Equal([@"C:\Mídias\show.mp4", @"D:\a.flac"], request.Paths);
        var again = LaunchRequest.Parse(request.ToArguments());
        Assert.True(again is { IsPlayer: true });
        Assert.Equal(request.Paths, again!.Paths);

        var empty = LaunchRequest.Parse(["--player"]);
        Assert.True(empty is { IsPlayer: true, Paths.Count: 0 });
    }

    [Fact]
    public void Studio_and_convert_requests_go_to_the_launcher_with_safe_paths()
    {
        var video = LaunchRequest.Parse(["--studio", "video", "--open", @"C:\a.mp4", @"C:\b.mp4"]);
        Assert.Equal(LaunchRequest.Video, video?.Kind);
        Assert.Equal([@"C:\a.mp4"], video!.Paths);
        Assert.Equal(["--studio", "video", "--open", @"C:\a.mp4"], video.ToArguments());

        Assert.Equal(LaunchRequest.Music, LaunchRequest.Parse(["--studio", "music", "--open", @"C:\a.flac"])?.Kind);
        Assert.Equal(LaunchRequest.Image, LaunchRequest.Parse(["--studio", "image", "--open", @"C:\a.png"])?.Kind);
        Assert.Equal(2, LaunchRequest.Parse(["--convert", "--open", @"C:\a.png", @"C:\b.png"])?.Paths.Count);

        Assert.Null(LaunchRequest.Parse(["--studio", "outro", "--open", @"C:\a.png"]));
        Assert.Null(LaunchRequest.Parse(["--studio", "video", "--open", "relativo.mp4"]));
        Assert.Null(LaunchRequest.Parse(["--studio", "video", "--open", @"C:\a.mp4:fluxo"]));
        Assert.Null(LaunchRequest.Parse(["--convert"]));
        Assert.Null(LaunchRequest.Parse(["arquivo.mp4"]));
        Assert.Null(LaunchRequest.Parse([]));
    }
}
