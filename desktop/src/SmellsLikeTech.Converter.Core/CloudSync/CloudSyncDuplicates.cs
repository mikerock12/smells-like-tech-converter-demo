using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.CloudSync;

/// <summary>
/// Cópia única por plataforma (<c>nome-android</c>, <c>nome-desktop</c>, <c>nome-web</c>), limpeza de cópias
/// repetidas e pesquisa de projetos. Espelha <c>packages/cloud-sync-contracts/merge.mjs</c> e o
/// <c>CloudSyncDuplicates</c> do Android; os três conferem <c>fixtures/duplicates-v1.json</c>.
/// </summary>
public static partial class CloudSyncDuplicates
{
    public sealed record TitleParts(string Base, string? Platform, int Index);

    public sealed record CleanupItem(string ProjectId, string ModuleId, string Title, string ContentKey);

    public sealed record CleanupPlan(IReadOnlyList<string> Keep, IReadOnlyList<string> Trash);

    [GeneratedRegex(@"^(.*?)-(android|desktop|web|copia)(?:-(\d+))?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex SuffixRegex();

    [GeneratedRegex(@"\s+")]
    private static partial Regex SpacesRegex();

    public static string NormalizePlatformSuffix(string? platform) => (platform ?? "").Trim().ToLowerInvariant() switch
    {
        "android" => "android",
        "windows" or "desktop" or "pc" => "desktop",
        "web" or "pwa" or "browser" => "web",
        _ => "copia",
    };

    public static TitleParts SplitPlatformSuffixTitle(string? title)
    {
        var t = (title ?? "").Trim();
        var m = SuffixRegex().Match(t);
        if (!m.Success || m.Groups[1].Value.Trim().Length == 0) return new TitleParts(t, null, 0);
        var index = m.Groups[3].Success ? int.Parse(m.Groups[3].Value, CultureInfo.InvariantCulture) : 1;
        return new TitleParts(m.Groups[1].Value.Trim(), m.Groups[2].Value.ToLowerInvariant(), index);
    }

    public static string ForkProjectSeed(string projectId, string? platform) =>
        $"slt-fork:v1:{projectId}:{NormalizePlatformSuffix(platform)}";

    public static string ForkProjectIdFromSeedHash(string moduleId, string hex)
    {
        var h = hex.ToLowerInvariant();
        return moduleId == "stickers" ? $"sticker-fork_{h[..16]}" : $"fork-{h[..24]}";
    }

    public static string ForkProjectId(string projectId, string moduleId, string? platform) =>
        ForkProjectIdFromSeedHash(moduleId, CanonicalJson.Sha256Hex(ForkProjectSeed(projectId, platform)));

    public static CleanupPlan PlanDuplicateCleanup(IEnumerable<CleanupItem> items)
    {
        var keep = new List<string>();
        var trash = new List<string>();
        var groups = items
            .Select(it => (Item: it, Parts: SplitPlatformSuffixTitle(it.Title)))
            .GroupBy(x => x.Item.ModuleId + "\0" + x.Parts.Base.ToLowerInvariant(), StringComparer.Ordinal);
        foreach (var g in groups)
        {
            var ordered = g
                .OrderBy(x => x.Parts.Platform is null ? 0 : 1)
                .ThenBy(x => x.Parts.Index)
                .ThenBy(x => x.Item.Title.ToLowerInvariant(), StringComparer.Ordinal)
                .ThenBy(x => x.Item.ProjectId, StringComparer.Ordinal);
            var seen = new HashSet<string>(StringComparer.Ordinal);
            foreach (var x in ordered)
            {
                if (x.Parts.Platform is not null && seen.Contains(x.Item.ContentKey)) trash.Add(x.Item.ProjectId);
                else keep.Add(x.Item.ProjectId);
                seen.Add(x.Item.ContentKey);
            }
        }
        keep.Sort(StringComparer.Ordinal);
        trash.Sort(StringComparer.Ordinal);
        return new CleanupPlan(keep, trash);
    }

    public sealed record ForkMergeItem(string ProjectId, string ModuleId, string Title, long EditedAtMs, string? ContentKey);

    public sealed record ForkPromotion(string FromProjectId, string IntoProjectId, string Title);

    public sealed record ForkMergePlan(IReadOnlyList<ForkPromotion> Promote, IReadOnlyList<string> Trash);

    /// <summary>"A última alteração vale": <c>incoming</c> quando a edição que chega é igual ou mais nova.</summary>
    public static string DecideLastWriterWins(long? incomingEditedAtMs, long? currentEditedAtMs) =>
        (incomingEditedAtMs ?? 0) >= (currentEditedAtMs ?? 0) ? "incoming" : "current";

    /// <summary>
    /// Junta as cópias por plataforma (<c>Wolf-android</c>, <c>Wolf-desktop</c>...) ao projeto <c>Wolf</c>: a edição
    /// mais recente do grupo vira a versão do original (ou da cópia mais nova, renomeada, se não houver original) e as
    /// demais vão para a Lixeira. Grupo com mais de um original sem sufixo fica como está.
    /// </summary>
    public static ForkMergePlan PlanForkMerge(IEnumerable<ForkMergeItem> items)
    {
        var groups = new Dictionary<string, List<(ForkMergeItem Item, TitleParts Parts)>>(StringComparer.Ordinal);
        foreach (var it in items)
        {
            if (it is null || string.IsNullOrEmpty(it.ProjectId)) continue;
            var parts = SplitPlatformSuffixTitle(it.Title);
            var key = it.ModuleId + "\0" + parts.Base.ToLowerInvariant();
            if (!groups.TryGetValue(key, out var list)) groups[key] = list = [];
            list.Add((it, parts));
        }
        var promote = new List<ForkPromotion>();
        var trash = new List<string>();
        foreach (var key in groups.Keys.OrderBy(k => k, StringComparer.Ordinal))
        {
            var list = groups[key];
            var copies = list.Count(x => x.Parts.Platform is not null);
            var originals = list.Where(x => x.Parts.Platform is null).ToList();
            if (copies == 0 || originals.Count > 1) continue;
            var byRecency = list
                .OrderByDescending(x => x.Item.EditedAtMs)
                .ThenBy(x => x.Parts.Platform is null ? 0 : 1)
                .ThenBy(x => x.Item.ProjectId, StringComparer.Ordinal)
                .ToList();
            var canonical = originals.Count > 0 ? originals[0] : byRecency[0];
            var newest = byRecency[0];
            var retitle = canonical.Parts.Platform is not null;
            var baseTitle = retitle ? canonical.Parts.Base : (canonical.Item.Title ?? "").Trim();
            var contentDiffers = newest.Item.ProjectId != canonical.Item.ProjectId &&
                (string.IsNullOrEmpty(newest.Item.ContentKey) || string.IsNullOrEmpty(canonical.Item.ContentKey) ||
                 newest.Item.ContentKey != canonical.Item.ContentKey);
            if (contentDiffers || retitle)
            {
                promote.Add(new ForkPromotion(
                    contentDiffers ? newest.Item.ProjectId : canonical.Item.ProjectId, canonical.Item.ProjectId, baseTitle));
            }
            foreach (var x in list)
            {
                if (x.Item.ProjectId != canonical.Item.ProjectId) trash.Add(x.Item.ProjectId);
            }
        }
        trash.Sort(StringComparer.Ordinal);
        return new ForkMergePlan(promote, trash);
    }

    /// <summary>Texto de busca sem acentos, minúsculo e com espaços únicos.</summary>
    public static string NormalizeSearchText(string? text)
    {
        var decomposed = (text ?? "").Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder(decomposed.Length);
        foreach (var ch in decomposed)
        {
            var cat = CharUnicodeInfo.GetUnicodeCategory(ch);
            if (cat is UnicodeCategory.NonSpacingMark or UnicodeCategory.SpacingCombiningMark or UnicodeCategory.EnclosingMark) continue;
            sb.Append(ch);
        }
        return SpacesRegex().Replace(sb.ToString().ToLowerInvariant(), " ").Trim();
    }

    /// <summary>Cada palavra digitada precisa aparecer no título; pesquisa vazia mostra todos.</summary>
    public static bool MatchesProjectSearch(string? title, string? query)
    {
        var terms = NormalizeSearchText(query).Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (terms.Length == 0) return true;
        var hay = NormalizeSearchText(title);
        return terms.All(t => hay.Contains(t, StringComparison.Ordinal));
    }
}
