using System.Text.Json;
using Microsoft.Win32;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Infrastructure.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>"Formatos do SLT Player": registro por formato numa chave descartável (nunca nas associações reais).</summary>
public sealed class PlayerFileAssociationsTests : IDisposable
{
    private readonly string prefix = $@"Software\SLTQA-associacoes-{Guid.NewGuid():N}";

    public void Dispose() => Registry.CurrentUser.DeleteSubKeyTree(prefix, throwOnMissingSubKey: false);

    private PlayerFileAssociations Create() =>
        new(@"C:\Programas\SLT\SmellsLikeTechConverter.exe", @"C:\Programas\SLT\Assets", Registry.CurrentUser, prefix);

    [Fact]
    public void Catalog_Matches_Shared_Json()
    {
        var root = AppContext.BaseDirectory;
        while (!File.Exists(Path.Combine(root, "packages", "converter-core", "player-formatos.json")))
            root = Path.GetDirectoryName(root) ?? throw new InvalidOperationException("Catálogo não encontrado.");
        using var json = JsonDocument.Parse(File.ReadAllText(Path.Combine(root, "packages", "converter-core", "player-formatos.json")));
        var esperados = json.RootElement.GetProperty("familias").EnumerateArray()
            .SelectMany(f => f.GetProperty("formatos").EnumerateArray().Select(x => x.GetProperty("extensao").GetString() ?? ""))
            .ToList();
        Assert.Equal(esperados, PlayerFormats.All.Select(f => f.Extension).ToList());
        Assert.Contains(PlayerFormats.All, f => f.Extension == ".mkv" && f.Family == PlayerFormatFamily.Video);
        Assert.Contains(PlayerFormats.All, f => f.Extension == ".pdf" && f.Family == PlayerFormatFamily.Document);
    }

    [Fact]
    public void Offer_And_Withdraw_One_Format()
    {
        var associations = Create();
        var mkv = PlayerFormats.All.Single(f => f.Extension == ".mkv");
        var mp3 = PlayerFormats.All.Single(f => f.Extension == ".mp3");
        Assert.False(associations.IsOffered(mkv));

        associations.SetOffered(mkv, true);
        Assert.True(associations.IsOffered(mkv));
        Assert.False(associations.IsOffered(mp3));
        using (var command = Registry.CurrentUser.OpenSubKey($@"{prefix}\Software\Classes\SLTConverter.Player.Video\shell\open\command"))
            Assert.Equal("\"C:\\Programas\\SLT\\SmellsLikeTechConverter.exe\" --player --open \"%1\"", command?.GetValue(""));
        using (var caps = Registry.CurrentUser.OpenSubKey($@"{prefix}\{PlayerFileAssociations.Capabilities}\FileAssociations"))
            Assert.Equal("SLTConverter.Player.Video", caps?.GetValue(".mkv"));

        associations.SetOffered(mkv, false);
        Assert.False(associations.IsOffered(mkv));
        using (var caps = Registry.CurrentUser.OpenSubKey($@"{prefix}\{PlayerFileAssociations.Capabilities}\FileAssociations"))
            Assert.Null(caps?.GetValue(".mkv"));
    }

    [Fact]
    public void Images_Use_The_File_Itself_As_Icon()
    {
        // Com um ícone fixo, a busca do Windows desenhava os logotipos .png dos apps da Store com o guaxinim.
        var associations = Create();
        associations.SetOffered(PlayerFormats.All.Single(f => f.Extension == ".png"), true);
        associations.SetOffered(PlayerFormats.All.Single(f => f.Extension == ".mkv"), true);
        using (var icon = Registry.CurrentUser.OpenSubKey($@"{prefix}\Software\Classes\SLTConverter.Player.Image\DefaultIcon"))
            Assert.Equal("%1", icon?.GetValue(""));
        using (var icon = Registry.CurrentUser.OpenSubKey($@"{prefix}\Software\Classes\SLTConverter.Player.Video\DefaultIcon"))
            Assert.Equal(@"C:\Programas\SLT\Assets\player-video.ico", icon?.GetValue(""));
    }

    [Fact]
    public void Default_Comes_From_The_Windows_Choice()
    {
        var associations = Create();
        var webm = PlayerFormats.All.Single(f => f.Extension == ".webm");
        Assert.False(associations.IsDefault(webm));
        using (var choice = Registry.CurrentUser.CreateSubKey($@"{prefix}\Software\Microsoft\Windows\CurrentVersion\Explorer\FileExts\.webm\UserChoice"))
            choice.SetValue("ProgId", "SLTConverter.Player.Video");
        Assert.True(associations.IsDefault(webm));
    }
}
