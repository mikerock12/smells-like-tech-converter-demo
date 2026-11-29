using System.Globalization;
using Microsoft.Win32;

namespace SmellsLikeTech.Converter.Infrastructure.Configuration;

/// <summary>
/// A primeira abertura guardada fora do banco de configuracoes (auditoria DESK-01): no
/// registro do usuario e em ProgramData. Vale a data mais antiga das tres, entao apagar o
/// banco ou a pasta de dados nao reinicia os sete dias de teste. Quem apaga as tres fontes
/// consegue; e o risco aceito, porque o teste e offline.
/// </summary>
public static class TrialAnchor
{
    private const string RegistryPath = @"Software\SmellsLikeTech\Converter";
    private const string RegistryValue = "PrimeiraAbertura";

    private static string ArquivoComum => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "SmellsLikeTech", "primeira-abertura.txt");

    /// <summary>A data mais antiga entre o banco e as duas copias; grava a escolhida nas tres.</summary>
    public static DateTimeOffset Reconcile(string? fromSettings, DateTimeOffset now)
    {
        var candidatas = new List<DateTimeOffset> { now };
        foreach (var texto in new[] { fromSettings, LerRegistro(), LerArquivo() })
        {
            if (DateTimeOffset.TryParse(texto, CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var data) && data <= now.AddDays(1))
                candidatas.Add(data);
        }
        var escolhida = candidatas.Min();
        var iso = escolhida.ToUniversalTime().ToString("O", CultureInfo.InvariantCulture);
        GravarRegistro(iso);
        GravarArquivo(iso);
        return escolhida;
    }

    private static string? LerRegistro()
    {
        try
        {
            using var chave = Registry.CurrentUser.OpenSubKey(RegistryPath);
            return chave?.GetValue(RegistryValue) as string;
        }
        catch (Exception e) when (e is System.Security.SecurityException or UnauthorizedAccessException or IOException)
        {
            return null;
        }
    }

    private static void GravarRegistro(string iso)
    {
        try
        {
            using var chave = Registry.CurrentUser.CreateSubKey(RegistryPath);
            chave.SetValue(RegistryValue, iso);
        }
        catch (Exception e) when (e is System.Security.SecurityException or UnauthorizedAccessException or IOException)
        {
        }
    }

    private static string? LerArquivo()
    {
        try { return File.Exists(ArquivoComum) ? File.ReadAllText(ArquivoComum).Trim() : null; }
        catch (Exception e) when (e is UnauthorizedAccessException or IOException) { return null; }
    }

    private static void GravarArquivo(string iso)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(ArquivoComum)!);
            File.WriteAllText(ArquivoComum, iso);
        }
        catch (Exception e) when (e is UnauthorizedAccessException or IOException)
        {
        }
    }
}
