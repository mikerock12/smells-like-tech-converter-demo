namespace SmellsLikeTech.Converter.Desktop.Services;

internal static class PlayerLaunch
{
    public static IReadOnlyList<string> Parse(IEnumerable<string> arguments)
    {
        using var args = arguments.GetEnumerator();
        if (!args.MoveNext() || args.Current != "--player" || !args.MoveNext() || args.Current != "--open") return [];
        var paths = new List<string>();
        while (paths.Count < 32 && args.MoveNext())
        {
            var path = args.Current;
            if (path.Length > 32767 || path.StartsWith(@"\\.\", StringComparison.Ordinal) || !Path.IsPathFullyQualified(path)) continue;
            // Reject device paths and alternate data streams. Drive and UNC files remain valid.
            if (path.StartsWith(@"\\?\", StringComparison.Ordinal) && !path.StartsWith(@"\\?\UNC\", StringComparison.OrdinalIgnoreCase)
                && (path.Length < 7 || path[5] != ':' || path[6] != '\\')) continue;
            var drive = path.StartsWith(@"\\?\", StringComparison.Ordinal) ? 5 : 1;
            var colon = path.IndexOf(':');
            if (colon >= 0 && (colon != drive || path.IndexOf(':', colon + 1) >= 0)) continue;
            paths.Add(path);
        }
        return paths;
    }
}
