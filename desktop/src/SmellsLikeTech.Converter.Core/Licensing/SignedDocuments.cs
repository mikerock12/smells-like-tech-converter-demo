using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Core.Licensing;

/// <summary>
/// Documentos assinados pelo servidor alem da chave (auditoria PAY-01 e LIC-01):
/// a lista de revogacao <c>SLR1</c> e o comprovante de ativacao <c>SLA1</c>.
///
/// Mesmo par ECDSA P-256 das licencas. A assinatura cobre o texto
/// <c>PREFIXO.&lt;carga&gt;</c>: um tipo de documento nunca vale como outro, nem como chave.
/// Espelho de <c>assinarDocumento</c>/<c>verificarDocumento</c> em packages/licenca.
/// </summary>
public static class SignedDocuments
{
    public const string RevocationPrefix = "SLR1";
    public const string ActivationPrefix = "SLA1";

    public static JsonElement? Verify(string prefix, string? text, string publicKeyBase64Url = LicenseVerifier.PublicKeyBase64Url)
    {
        var parts = (text ?? string.Empty).Trim().Split('.');
        if (parts.Length != 3 || parts[0] != prefix) return null;
        try
        {
            var signature = FromBase64Url(parts[2]);
            if (signature.Length != 64) return null;
            using var ecdsa = ECDsa.Create();
            ecdsa.ImportSubjectPublicKeyInfo(FromBase64Url(publicKeyBase64Url), out _);
            if (!ecdsa.VerifyData(Encoding.ASCII.GetBytes(parts[0] + "." + parts[1]), signature, HashAlgorithmName.SHA256))
                return null;
            using var document = JsonDocument.Parse(FromBase64Url(parts[1]));
            return document.RootElement.Clone();
        }
        catch (Exception e) when (e is FormatException or CryptographicException or JsonException)
        {
            return null;
        }
    }

    /// <summary>Ids revogados de uma lista SLR1 valida, ou nulo.</summary>
    public static IReadOnlySet<string>? RevokedIds(string? text, string publicKeyBase64Url = LicenseVerifier.PublicKeyBase64Url)
    {
        if (Verify(RevocationPrefix, text, publicKeyBase64Url) is not { } carga
            || carga.ValueKind != JsonValueKind.Object
            || !carga.TryGetProperty("v", out var v) || v.ValueKind != JsonValueKind.Number || v.GetInt32() != 1
            || !carga.TryGetProperty("ids", out var ids) || ids.ValueKind != JsonValueKind.Array)
            return null;
        var conjunto = new HashSet<string>(StringComparer.Ordinal);
        foreach (var id in ids.EnumerateArray())
        {
            if (id.ValueKind == JsonValueKind.String) conjunto.Add(id.GetString()!);
        }
        return conjunto;
    }

    /// <summary>O comprovante de ativacao vale para esta licenca e este aparelho?</summary>
    public static bool ActivationMatches(string? text, string licenseId, string deviceId, string publicKeyBase64Url = LicenseVerifier.PublicKeyBase64Url) =>
        Verify(ActivationPrefix, text, publicKeyBase64Url) is { ValueKind: JsonValueKind.Object } carga
        && carga.TryGetProperty("id", out var id) && id.GetString() == licenseId
        && carga.TryGetProperty("dispositivo", out var dispositivo) && dispositivo.GetString() == deviceId;

    private static byte[] FromBase64Url(string text)
    {
        var normal = text.Replace('-', '+').Replace('_', '/');
        return Convert.FromBase64String(normal.PadRight(normal.Length + ((4 - normal.Length % 4) % 4), '='));
    }
}
