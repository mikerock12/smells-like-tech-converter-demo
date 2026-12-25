using SmellsLikeTech.Converter.Core.Media;

namespace SmellsLikeTech.Converter.Core.Batch;

/// <summary>Os arquivos de uma pasta, com as subpastas, e o lugar de cada um na saída.</summary>
public static class BatchFolder
{
    public const int MaximumFiles = 5_000;
    public const string SameVolumeSuffix = " - mesmo volume";

    private static readonly EnumerationOptions Search = new()
    {
        RecurseSubdirectories = true, IgnoreInaccessible = true, AttributesToSkip = FileAttributes.Hidden | FileAttributes.System | FileAttributes.ReparsePoint,
    };

    /// <summary>Arquivos aceitos, na ordem dos nomes. O resultado de uma rodada anterior do volume fica de fora.</summary>
    public static IReadOnlyList<string> Files(string folder, bool onlyAudio) =>
        [.. Directory.EnumerateFiles(folder, "*", Search)
            .Where(path => FormatCatalog.KindOfPath(path) is var kind && (onlyAudio ? kind == MediaKind.Audio : kind != MediaKind.Unknown))
            .Where(path => !Path.GetRelativePath(folder, Path.GetDirectoryName(path)!).Split(Path.DirectorySeparatorChar).Any(part => part.EndsWith(SameVolumeSuffix, StringComparison.OrdinalIgnoreCase)))
            .Order(StringComparer.CurrentCultureIgnoreCase)
            .Take(MaximumFiles)];

    /// <summary>A pasta do arquivo dentro da saída: o nome da pasta escolhida e as subpastas dela.</summary>
    public static string RelativeOutput(string folder, string file, bool sameVolume)
    {
        var name = Path.GetFileName(Path.TrimEndingDirectorySeparator(folder));
        var top = (name.Length > 0 ? name : "Músicas") + (sameVolume ? SameVolumeSuffix : "");
        var inside = Path.GetRelativePath(folder, Path.GetDirectoryName(file)!);
        return inside == "." ? top : Path.Combine(top, inside);
    }

    /// <summary>Onde a pasta "- mesmo volume" é criada: ao lado da original (ou dentro dela, na raiz de um disco).</summary>
    public static string OutputBeside(string folder) => Path.GetDirectoryName(Path.TrimEndingDirectorySeparator(folder)) ?? folder;
}
