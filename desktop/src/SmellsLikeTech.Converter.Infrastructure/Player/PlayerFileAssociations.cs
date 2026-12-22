using System.Runtime.InteropServices;
using Microsoft.Win32;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Infrastructure.Player;

/// <summary>
/// "Formatos do SLT Player": liga e desliga, formato a formato, o SLT Player em "Abrir com" e na página
/// do app em Aplicativos padrão, sempre na conta do usuário (HKCU). O Windows não deixa um programa
/// virar padrão sozinho (a escolha é protegida por hash): para isso o app abre o diálogo do próprio
/// Windows, em que a pessoa marca "Sempre usar este aplicativo".
/// </summary>
public sealed class PlayerFileAssociations
{
    public const string Capabilities = @"Software\SmellsLikeTechConverter\PlayerCapabilities";
    public const string RegisteredName = "SmellsLikeTechConverter";
    public const string GenericProgId = "SLTConverter.Player";

    private readonly RegistryKey root;
    private readonly string classes;
    private readonly string capabilities;
    private readonly string fileExts;
    private readonly string executable;
    private readonly string assets;

    /// <param name="root">HKCU no app; nos testes, uma chave descartável.</param>
    /// <param name="prefix">Prefixo das subchaves (vazio no app; nos testes, uma pasta própria).</param>
    public PlayerFileAssociations(string executable, string assetsDirectory, RegistryKey? root = null, string prefix = "")
    {
        this.root = root ?? Registry.CurrentUser;
        this.executable = executable;
        assets = assetsDirectory;
        var p = string.IsNullOrEmpty(prefix) ? "" : prefix.TrimEnd('\\') + "\\";
        classes = p + @"Software\Classes";
        capabilities = p + Capabilities;
        fileExts = p + @"Software\Microsoft\Windows\CurrentVersion\Explorer\FileExts";
    }

    public static string ProgId(PlayerFormatFamily family) => family switch
    {
        PlayerFormatFamily.Audio => "SLTConverter.Player.Audio",
        PlayerFormatFamily.Video => "SLTConverter.Player.Video",
        PlayerFormatFamily.Image => "SLTConverter.Player.Image",
        _ => "SLTConverter.Player.Document",
    };

    /// <summary>
    /// Imagens usam o próprio arquivo como ícone ("%1"), como os visualizadores de imagem. Com um ícone fixo,
    /// a busca do Windows passa a desenhar os logotipos .png dos apps da Store com o ícone do SLT Player.
    /// </summary>
    internal string DefaultIcon(PlayerFormatFamily family) =>
        family == PlayerFormatFamily.Image ? "%1" : Path.Combine(assets, Icon(family));

    private static string Icon(PlayerFormatFamily family) => family switch
    {
        PlayerFormatFamily.Audio => "player-audio.ico",
        PlayerFormatFamily.Video => "player-video.ico",
        PlayerFormatFamily.Image => "player-image.ico",
        _ => "player-document.ico",
    };

    private static string Label(PlayerFormatFamily family) => family switch
    {
        PlayerFormatFamily.Audio => "SLT Player · Música",
        PlayerFormatFamily.Video => "SLT Player · Vídeo",
        PlayerFormatFamily.Image => "SLT Player · Imagem",
        _ => "SLT Player · Documento",
    };

    /// <summary>O SLT Player aparece em "Abrir com" para este formato.</summary>
    public bool IsOffered(PlayerFormat format)
    {
        using var key = root.OpenSubKey($@"{classes}\{format.Extension}\OpenWithProgids");
        return key?.GetValueNames().Contains(ProgId(format.Family), StringComparer.OrdinalIgnoreCase) == true;
    }

    /// <summary>O Windows já abre este formato com o SLT Player.</summary>
    public bool IsDefault(PlayerFormat format)
    {
        using var key = root.OpenSubKey($@"{fileExts}\{format.Extension}\UserChoice");
        var chosen = key?.GetValue("ProgId") as string;
        return string.Equals(chosen, ProgId(format.Family), StringComparison.OrdinalIgnoreCase)
            || string.Equals(chosen, GenericProgId, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>Oferece (ou deixa de oferecer) o SLT Player para o formato. Não mexe na escolha do Windows.</summary>
    public void SetOffered(PlayerFormat format, bool offered)
    {
        var progId = ProgId(format.Family);
        if (offered)
        {
            EnsureProgId(format.Family);
            using (var open = root.CreateSubKey($@"{classes}\{format.Extension}\OpenWithProgids"))
                open.SetValue(progId, Array.Empty<byte>(), RegistryValueKind.None);
            using (var caps = root.CreateSubKey($@"{capabilities}\FileAssociations"))
                caps.SetValue(format.Extension, progId);
        }
        else
        {
            using (var open = root.OpenSubKey($@"{classes}\{format.Extension}\OpenWithProgids", writable: true))
                open?.DeleteValue(progId, throwOnMissingValue: false);
            using (var caps = root.OpenSubKey($@"{capabilities}\FileAssociations", writable: true))
                caps?.DeleteValue(format.Extension, throwOnMissingValue: false);
        }
    }

    /// <summary>Registra o ProgID na conta do usuário (o instalador pode ter registrado para todos).</summary>
    private void EnsureProgId(PlayerFormatFamily family)
    {
        var progId = ProgId(family);
        using (var key = root.CreateSubKey($@"{classes}\{progId}"))
            if (key.GetValue("") is null) key.SetValue("", Label(family));
        using (var icon = root.CreateSubKey($@"{classes}\{progId}\DefaultIcon"))
            icon.SetValue("", DefaultIcon(family));
        using (var command = root.CreateSubKey($@"{classes}\{progId}\shell\open\command"))
            command.SetValue("", $"\"{executable}\" --player --open \"%1\"");
        using (var caps = root.CreateSubKey(capabilities))
        {
            caps.SetValue("ApplicationName", "SLT Player");
            if (caps.GetValue("ApplicationDescription") is null)
                caps.SetValue("ApplicationDescription", "Abra mídia local no Smells Like Tech Converter");
        }
        using var registered = root.CreateSubKey(classes.Replace(@"Software\Classes", @"Software\RegisteredApplications"));
        registered.SetValue(RegisteredName, capabilities.EndsWith(Capabilities, StringComparison.Ordinal) ? Capabilities : capabilities);
    }

    /// <summary>Avisa o Explorer de que as associações mudaram (ícones e "Abrir com").</summary>
    public static void NotifyShell() => SHChangeNotify(0x08000000 /* SHCNE_ASSOCCHANGED */, 0, IntPtr.Zero, IntPtr.Zero);

    /// <summary>
    /// Abre o diálogo "Como você deseja abrir este arquivo?" do Windows para o formato, com o SLT Player
    /// na lista. A pessoa escolhe e marca "Sempre usar"; nada é aberto depois (sem OAIF_EXEC).
    /// </summary>
    public static bool ShowMakeDefaultDialog(nint owner, PlayerFormat format)
    {
        var folder = Path.Combine(Path.GetTempPath(), "slt-player-padrao");
        Directory.CreateDirectory(folder);
        var file = Path.Combine(folder, "SLT Player" + format.Extension);
        if (!File.Exists(file)) File.WriteAllBytes(file, []);
        var info = new OpenAsInfo
        {
            File = file,
            Class = null,
            Flags = 0x1 /* ALLOW_REGISTRATION */ | 0x2 /* REGISTER_EXT */ | 0x40 /* FORCE_REGISTRATION */,
        };
        return SHOpenWithDialog(owner, ref info) == 0;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct OpenAsInfo
    {
        [MarshalAs(UnmanagedType.LPWStr)] public string File;
        [MarshalAs(UnmanagedType.LPWStr)] public string? Class;
        public int Flags;
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern int SHOpenWithDialog(nint parent, ref OpenAsInfo info);

    [DllImport("shell32.dll")]
    private static extern void SHChangeNotify(int eventId, int flags, IntPtr item1, IntPtr item2);
}
