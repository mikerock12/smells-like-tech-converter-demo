using System.Diagnostics;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// Pedido de abertura vindo da linha de comando ou de outro processo do Converter.
/// <c>--player [--open arquivos]</c> abre só o SLT Player, em processo próprio e sem a abertura.
/// <c>--studio video|image|music --open arquivo</c>, <c>--convert --open arquivos</c> e <c>--dub --open arquivo</c> vão ao Launcher,
/// o aplicativo completo, que mantém o SLT Cloud e a fila em segundo plano.
/// </summary>
internal sealed record LaunchRequest(string Kind, IReadOnlyList<string> Paths)
{
    public const string Player = "player";
    public const string Video = "video";
    public const string Image = "image";
    public const string Music = "music";
    public const string Convert = "convert";
    public const string Dub = "dub";

    public bool IsPlayer => Kind == Player;

    public static LaunchRequest? Parse(IEnumerable<string> arguments)
    {
        var args = arguments.Take(40).ToList();
        if (args.Count == 0) return null;
        string kind;
        int open;
        switch (args[0])
        {
            case "--player":
                kind = Player;
                open = 1;
                break;
            case "--convert":
                kind = Convert;
                open = 1;
                break;
            case "--dub":
                kind = Dub;
                open = 1;
                break;
            case "--studio" when args.Count > 1 && args[1] is Video or Image or Music:
                kind = args[1];
                open = 2;
                break;
            default:
                return null;
        }
        if (args.Count <= open) return kind == Player ? new LaunchRequest(Player, []) : null;
        if (args[open] != "--open") return null;
        var paths = PlayerLaunch.Parse(new[] { "--player", "--open" }.Concat(args.Skip(open + 1)));
        if (paths.Count == 0 && kind != Player) return null;
        if (kind is Video or Image or Music or Dub && paths.Count > 1) paths = [paths[0]];
        return new LaunchRequest(kind, paths);
    }

    public string[] ToArguments() => Kind switch
    {
        Player => ["--player", "--open", .. Paths],
        Convert => ["--convert", "--open", .. Paths],
        Dub => ["--dub", "--open", .. Paths],
        _ => ["--studio", Kind, "--open", .. Paths],
    };

    /// <summary>
    /// Leva o pedido ao Launcher: o processo novo encaminha pelo pipe se o aplicativo completo
    /// já estiver aberto e, se não estiver, abre o aplicativo completo com o arquivo.
    /// </summary>
    public bool StartProcess()
    {
        var exe = Environment.ProcessPath;
        if (string.IsNullOrEmpty(exe)) return false;
        try
        {
            var start = new ProcessStartInfo(exe) { UseShellExecute = false };
            foreach (var argument in ToArguments()) start.ArgumentList.Add(argument);
            using var process = Process.Start(start);
            return process is not null;
        }
        catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException or IOException)
        {
            return false;
        }
    }
}
