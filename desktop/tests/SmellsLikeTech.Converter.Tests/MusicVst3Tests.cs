using System.Text.Json;
using SmellsLikeTech.Converter.Core.Music;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class MusicVst3Tests
{
    private static MusicEffect Effect() => new()
    {
        Id = "fx",
        Kind = "vst3",
        Enabled = true,
        Extra = new Dictionary<string, JsonElement>
        {
            ["caminho"] = JsonSerializer.SerializeToElement("C:\\VST3\\Teste.vst3"),
            ["classe"] = JsonSerializer.SerializeToElement("0123456789ABCDEF0123456789ABCDEF"),
        },
    };

    [Fact]
    public void ParametrosEEstadoSobrevivemAoJsonDoProjeto()
    {
        var effect = Effect();
        MusicVst3.SetParameter(effect, 100, 0.25);
        MusicVst3.SetParameter(effect, 200, 1);
        effect.Extra!["estado"] = JsonSerializer.SerializeToElement(Convert.ToBase64String(
            Enumerable.Range(0, 32).Select(i => (byte)i).ToArray()));

        var restored = MusicRules.NewProject("p", "Teste");
        restored.Tracks.Add(new MusicTrack { Id = "f" });
        restored.Tracks[0].Effects.Add(effect);
        var read = MusicProject.Parse(restored.ToJson()).Tracks[0].Effects[0];

        Assert.Equal("C:\\VST3\\Teste.vst3", MusicVst3.PathOf(read));
        Assert.Equal("0123456789ABCDEF0123456789ABCDEF", MusicVst3.ClassIdOf(read));
        Assert.Equal([(100u, 0.25), (200u, 1.0)], MusicVst3.Parameters(read).Select(p => (p.Id, p.Value)));
        Assert.Equal(Enumerable.Range(0, 32).Select(i => (byte)i).ToArray(), MusicVst3.State(read));
    }

    [Fact]
    public void ParametroInvalidoERecebidoComoErroDeProjeto()
    {
        var effect = Effect();
        effect.Extra!["parametros"] = JsonSerializer.SerializeToElement(new[] { new { id = 100, valor = 2.0 } });
        Assert.Throws<InvalidDataException>(() => MusicVst3.Parameters(effect));
        Assert.Throws<ArgumentOutOfRangeException>(() => MusicVst3.SetParameter(effect, 100, -0.1));
    }

    [Fact]
    public void ConfiguracaoRealDoSdkLeGravaERestauraEstado()
    {
        if (Environment.GetEnvironmentVariable("SLT_MUSIC_TEST_VST3") != "1") return;
        var info = Assert.Single(MusicNative.ScanPlugins(), item =>
            item.Path.Contains("adelay.vst3", StringComparison.OrdinalIgnoreCase));
        var effect = Effect();
        effect.Extra!["caminho"] = JsonSerializer.SerializeToElement(info.Path);
        effect.Extra["classe"] = JsonSerializer.SerializeToElement(info.ClassId);
        using (var plugin = MusicVst3.Open(effect))
        {
            var delay = plugin.Parameters().First(p => p.Id == 100);
            Assert.False(delay.IsReadOnly);
            plugin.SetParameter(100, 0);
            Assert.NotEmpty(plugin.FormatParameter(100, 0));
            MusicVst3.Capture(plugin, effect);
            Assert.Equal(0, MusicVst3.Parameters(effect).Single(p => p.Id == 100).Value);
            Assert.NotNull(MusicVst3.State(effect));
        }
        using (var restored = MusicVst3.Open(effect))
        {
            Assert.Equal(0, restored.Parameters().Single(p => p.Id == 100).Value);
            MusicVst3.ResetAll(restored, effect);
            Assert.Equal(restored.Parameters().Single(p => p.Id == 100).DefaultValue,
                MusicVst3.Parameters(effect).Single(p => p.Id == 100).Value);
        }
    }

    [Fact]
    public void EditorRealAbreSemExibirJanelaNoTeste()
    {
        if (Environment.GetEnvironmentVariable("SLT_MUSIC_TEST_VST3_EDITOR") is not { Length: > 0 } path) return;
        var info = MusicNative.ScanPlugins(path).First();
        Environment.SetEnvironmentVariable("SLT_VST3_EDITOR_OCULTO", "1");
        try
        {
            using var plugin = new MusicNative.Plugin(info.Path, info.ClassId);
            Assert.True(plugin.HasEditor);
            plugin.OpenEditor(0, "Teste VST3 oculto");
            Assert.True(plugin.IsEditorOpen);
            plugin.CloseEditor();
            Assert.False(plugin.IsEditorOpen);
        }
        finally { Environment.SetEnvironmentVariable("SLT_VST3_EDITOR_OCULTO", null); }
    }
}
