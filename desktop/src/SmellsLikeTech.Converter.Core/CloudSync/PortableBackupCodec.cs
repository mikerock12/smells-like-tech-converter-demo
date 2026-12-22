using System.Buffers.Binary;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.CloudSync;

public sealed class PortableBackupException(string code, string message) : Exception(message)
{
    public string Code { get; } = code;
}

public sealed record BackupVerificationReport(
    string BackupId,
    string Kind,
    string CreatedAt,
    bool Encrypted,
    int ProjectsCount,
    int RevisionsCount,
    int AssetsCount,
    int SettingsCount,
    int TrashCount,
    string ManifestSha256,
    string? BaseBackupId,
    string? BaseManifestHash);

public sealed record VerifiedPortableBackup(
    JsonObject Header,
    JsonObject Manifest,
    string ManifestSha256,
    IReadOnlyDictionary<string, byte[]> Objects,
    BackupVerificationReport Report);

/// <summary>
/// Codec nativo .NET 10 para o formato `.sltbackup` / `.sltproject` v1 (docs/cloud-sync/backup-format-v1.md).
/// 100% interoperável com Web (TypeScript/WebCrypto) e Android (Kotlin/javax.crypto).
/// </summary>
public static class PortableBackupCodec
{
    public const int FormatVersion = 1;
    public const string Magic = "SLTBACKUP";
    public const int DefaultIterations = 600_000;
    public const int MinIterations = 100_000;
    public const int MaxIterations = 2_000_000;
    public const int DefaultSegmentSize = 1024 * 1024;
    private static readonly byte[] EncryptedMagic = [0x53, 0x4C, 0x54, 0x45]; // "SLTE"
    private static readonly Regex ReservedWinName = new(@"^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex ObjectPathRegex = new(@"^objects/[0-9a-f]{64}(\.enc)?$", RegexOptions.Compiled);

    public static void ValidateEntryPath(string path)
    {
        if (string.IsNullOrEmpty(path) || path.Length > 255 ||
            path.StartsWith('/') || path.StartsWith('\\') || path.Contains('\\') || path.Contains('\0') ||
            (path.Length >= 2 && char.IsAsciiLetter(path[0]) && path[1] == ':'))
            throw new PortableBackupException("BACKUP_INVALID", $"Caminho proibido no backup: {path}");

        var parts = path.Split('/');
        if (parts.Length > 2)
            throw new PortableBackupException("BACKUP_INVALID", $"Profundidade excedida: {path}");
        foreach (var part in parts)
        {
            if (string.IsNullOrEmpty(part) || part is "." or ".." || ReservedWinName.IsMatch(part))
                throw new PortableBackupException("BACKUP_INVALID", $"Segmento proibido: {path}");
        }
        var ok = path is "header.json" or "manifest.json" or "manifest.json.enc" or "checksums.json"
            || ObjectPathRegex.IsMatch(path);
        if (!ok) throw new PortableBackupException("BACKUP_INVALID", $"Entrada fora da allowlist: {path}");
    }

    private static byte[] DeriveKey(string? password, byte[] salt, int iterations)
    {
        if (string.IsNullOrEmpty(password))
            throw new PortableBackupException("BACKUP_WRONG_PASSWORD", "Senha obrigatória para backup criptografado.");
        if (iterations < MinIterations || iterations > MaxIterations)
            throw new PortableBackupException("BACKUP_INVALID", $"Iterações PBKDF2 fora do intervalo: {iterations}");
        return Rfc2898DeriveBytes.Pbkdf2(Encoding.UTF8.GetBytes(password), salt, iterations, HashAlgorithmName.SHA256, 32);
    }

    public static byte[] EncryptSegmented(ReadOnlySpan<byte> plain, byte[] key, string backupId, string logicalPath, int segmentSize = DefaultSegmentSize)
    {
        var totalSegments = Math.Max(1, (int)Math.Ceiling(plain.Length / (double)segmentSize));
        using var ms = new MemoryStream(plain.Length + totalSegments * 36 + 12);
        var hdr = new byte[12];
        EncryptedMagic.CopyTo(hdr, 0);
        hdr[4] = 1;
        BinaryPrimitives.WriteUInt32BigEndian(hdr.AsSpan(8, 4), (uint)totalSegments);
        ms.Write(hdr);

        using var aes = new AesGcm(key, 16);
        var segHdr = new byte[20];
        var tag = new byte[16];
        for (var i = 0; i < totalSegments; i++)
        {
            var start = i * segmentSize;
            var len = Math.Min(segmentSize, plain.Length - start);
            var slice = plain.Slice(start, len);
            var nonce = RandomNumberGenerator.GetBytes(12);
            var ct = new byte[len];
            var aad = Encoding.UTF8.GetBytes($"SLTBACKUP:v1:{backupId}:{logicalPath}:{i}:{totalSegments}");
            aes.Encrypt(nonce, slice, ct, tag, aad);

            BinaryPrimitives.WriteUInt32BigEndian(segHdr.AsSpan(0, 4), (uint)i);
            nonce.CopyTo(segHdr, 4);
            BinaryPrimitives.WriteUInt32BigEndian(segHdr.AsSpan(16, 4), (uint)(ct.Length + 16));
            ms.Write(segHdr);
            ms.Write(ct);
            ms.Write(tag);
        }
        return ms.ToArray();
    }

    public static byte[] DecryptSegmented(ReadOnlySpan<byte> encrypted, byte[] key, string backupId, string logicalPath)
    {
        if (encrypted.Length < 12 || !encrypted[..4].SequenceEqual(EncryptedMagic) || encrypted[4] != 1)
            throw new PortableBackupException("BACKUP_INVALID", "Cabeçalho SLTE inválido ou truncado.");
        var totalSegments = BinaryPrimitives.ReadUInt32BigEndian(encrypted.Slice(8, 4));
        if (totalSegments < 1 || totalSegments > 1_000_000)
            throw new PortableBackupException("BACKUP_INVALID", "Contagem de segmentos inválida.");

        using var aes = new AesGcm(key, 16);
        using var ms = new MemoryStream();
        var offset = 12;
        for (uint i = 0; i < totalSegments; i++)
        {
            if (offset + 20 > encrypted.Length)
                throw new PortableBackupException("BACKUP_INVALID", "Segmento truncado.");
            var segIdx = BinaryPrimitives.ReadUInt32BigEndian(encrypted.Slice(offset, 4));
            if (segIdx != i)
                throw new PortableBackupException("BACKUP_INVALID", "Ordem de segmento adulterada.");
            var nonce = encrypted.Slice(offset + 4, 12);
            var ctWithTagLen = (int)BinaryPrimitives.ReadUInt32BigEndian(encrypted.Slice(offset + 16, 4));
            offset += 20;
            if (ctWithTagLen < 16 || offset + ctWithTagLen > encrypted.Length)
                throw new PortableBackupException("BACKUP_INVALID", "Corpo de segmento truncado.");
            var ctLen = ctWithTagLen - 16;
            var ct = encrypted.Slice(offset, ctLen);
            var tag = encrypted.Slice(offset + ctLen, 16);
            offset += ctWithTagLen;

            var plain = new byte[ctLen];
            var aad = Encoding.UTF8.GetBytes($"SLTBACKUP:v1:{backupId}:{logicalPath}:{i}:{totalSegments}");
            try
            {
                aes.Decrypt(nonce, ct, tag, plain, aad);
            }
            catch (CryptographicException)
            {
                throw new PortableBackupException("BACKUP_WRONG_PASSWORD", "Senha incorreta ou dados adulterados.");
            }
            ms.Write(plain);
        }
        if (offset != encrypted.Length)
            throw new PortableBackupException("BACKUP_INVALID", "Bytes excedentes após o último segmento.");
        return ms.ToArray();
    }

    public static (byte[] ArchiveBytes, string Sha256, string BackupId, string ManifestSha256) Create(
        string kind,
        JsonArray projects,
        JsonArray revisions,
        IReadOnlyDictionary<string, byte[]> objects,
        JsonArray? settings = null,
        JsonArray? trash = null,
        JsonArray? tombstones = null,
        string? password = null,
        string? baseBackupId = null,
        string? baseManifestHash = null,
        int pbkdf2Iterations = DefaultIterations,
        int segmentSize = DefaultSegmentSize)
    {
        var backupId = Guid.NewGuid().ToString();
        var createdAt = DateTimeOffset.UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fffZ");
        var encrypted = !string.IsNullOrEmpty(password);
        byte[]? key = null;
        JsonObject? encMeta = null;

        if (encrypted)
        {
            var salt = RandomNumberGenerator.GetBytes(16);
            key = DeriveKey(password, salt, pbkdf2Iterations);
            encMeta = new JsonObject
            {
                ["cipher"] = "AES-256-GCM",
                ["iterations"] = pbkdf2Iterations,
                ["kdf"] = "PBKDF2-HMAC-SHA256",
                ["saltBase64"] = Convert.ToBase64String(salt),
                ["segmentSizeBytes"] = segmentSize,
            };
        }

        var assetsObj = new JsonObject();
        var safeObjects = new SortedDictionary<string, byte[]>(StringComparer.Ordinal);
        foreach (var (declared, data) in objects)
        {
            var actual = CanonicalJson.Sha256Hex(data);
            if (!string.Equals(declared, actual, StringComparison.Ordinal))
                throw new PortableBackupException("SYNC_INTEGRITY_MISMATCH", $"Hash divergente para {declared}.");
            safeObjects[actual] = data;
            assetsObj[actual] = new JsonObject { ["bytes"] = data.Length, ["sha256"] = actual };
        }

        // Filtra apenas configurações sincronizáveis
        var safeSettings = new JsonArray();
        if (settings is not null)
        {
            foreach (var item in settings)
            {
                var k = item?["key"]?.GetValue<string>();
                if (CloudSyncConstants.IsSettingSyncable(k)) safeSettings.Add(item!.DeepClone());
            }
        }

        var manifest = new JsonObject
        {
            ["schemaVersion"] = FormatVersion,
            ["backupId"] = backupId,
            ["createdAt"] = createdAt,
            ["kind"] = kind,
            ["baseBackupId"] = baseBackupId,
            ["baseManifestHash"] = baseManifestHash,
            ["projects"] = projects.DeepClone(),
            ["revisions"] = revisions.DeepClone(),
            ["assets"] = assetsObj,
            ["settings"] = safeSettings,
            ["trash"] = trash?.DeepClone() ?? new JsonArray(),
            ["tombstones"] = tombstones?.DeepClone() ?? new JsonArray(),
            ["removedProjectIds"] = new JsonArray(),
            ["removedSettingKeys"] = new JsonArray(),
        };

        var manifestBytes = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(manifest));
        var manifestSha = CanonicalJson.Sha256Hex(manifestBytes);

        var modulesArr = new JsonArray();
        foreach (var m in projects.Select(p => p?["moduleId"]?.GetValue<string>()).Where(s => !string.IsNullOrEmpty(s)).Distinct().OrderBy(s => s, StringComparer.Ordinal))
            modulesArr.Add(m);
        var projIdsArr = new JsonArray();
        foreach (var id in projects.Select(p => p?["projectId"]?.GetValue<string>()).Where(s => !string.IsNullOrEmpty(s)).OrderBy(s => s, StringComparer.Ordinal))
            projIdsArr.Add(id);

        var header = new JsonObject
        {
            ["magic"] = Magic,
            ["formatVersion"] = FormatVersion,
            ["backupId"] = backupId,
            ["createdAt"] = createdAt,
            ["kind"] = kind,
            ["scope"] = new JsonObject
            {
                ["includeSettings"] = safeSettings.Count > 0 || kind is "full" or "settings",
                ["includeTrash"] = (trash?.Count ?? 0) > 0,
                ["includeVersions"] = revisions.Count > projects.Count,
                ["modules"] = modulesArr,
                ["projectIds"] = projIdsArr,
            },
            ["counts"] = new JsonObject
            {
                ["projects"] = projects.Count,
                ["revisions"] = revisions.Count,
                ["assets"] = safeObjects.Count,
                ["settings"] = safeSettings.Count,
                ["trashItems"] = trash?.Count ?? 0,
            },
            ["hashAlgorithm"] = "sha256",
            ["compression"] = "store",
            ["encrypted"] = encrypted,
            ["encryption"] = encMeta,
            ["baseBackupId"] = baseBackupId,
            ["baseManifestHash"] = baseManifestHash,
        };

        var headerBytes = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(header));
        var checksumsList = new List<(string Path, string Sha, long Bytes)>();

        using var ms = new MemoryStream();
        using (var zip = new ZipArchive(ms, ZipArchiveMode.Create, leaveOpen: true))
        {
            void Add(string path, byte[] data, CompressionLevel level)
            {
                ValidateEntryPath(path);
                var e = zip.CreateEntry(path, level);
                using var s = e.Open();
                s.Write(data);
                checksumsList.Add((path, CanonicalJson.Sha256Hex(data), data.Length));
            }

            Add("header.json", headerBytes, CompressionLevel.Optimal);
            if (encrypted)
            {
                Add("manifest.json.enc", EncryptSegmented(manifestBytes, key!, backupId, "manifest.json", segmentSize), CompressionLevel.NoCompression);
                foreach (var (h, data) in safeObjects)
                    Add($"objects/{h}.enc", EncryptSegmented(data, key!, backupId, $"objects/{h}", segmentSize), CompressionLevel.NoCompression);
            }
            else
            {
                Add("manifest.json", manifestBytes, CompressionLevel.Optimal);
                foreach (var (h, data) in safeObjects)
                    Add($"objects/{h}", data, CompressionLevel.NoCompression);
            }

            var entriesJson = new JsonArray();
            foreach (var c in checksumsList.OrderBy(x => x.Path, StringComparer.Ordinal))
            {
                entriesJson.Add(new JsonObject { ["bytes"] = c.Bytes, ["path"] = c.Path, ["sha256"] = c.Sha });
            }
            var checksumCore = new JsonObject
            {
                ["backupId"] = backupId,
                ["entries"] = entriesJson,
                ["manifestSha256"] = manifestSha,
                ["schemaVersion"] = FormatVersion,
            };
            if (encrypted)
            {
                var coreBytes = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(checksumCore));
                var nonce = RandomNumberGenerator.GetBytes(12);
                var ct = new byte[coreBytes.Length];
                var tag = new byte[16];
                var aad = Encoding.UTF8.GetBytes($"SLTBACKUP:v1:{backupId}:checksums.json:0:1");
                using var aes = new AesGcm(key!, 16);
                aes.Encrypt(nonce, coreBytes, ct, tag, aad);
                var ctWithTag = new byte[ct.Length + 16];
                ct.CopyTo(ctWithTag, 0);
                tag.CopyTo(ctWithTag, ct.Length);
                checksumCore["encryptedAuth"] = new JsonObject
                {
                    ["ciphertextBase64"] = Convert.ToBase64String(ctWithTag),
                    ["nonceBase64"] = Convert.ToBase64String(nonce),
                };
            }

            var csEntry = zip.CreateEntry("checksums.json", CompressionLevel.Optimal);
            using var csStream = csEntry.Open();
            csStream.Write(Encoding.UTF8.GetBytes(CanonicalJson.Serialize(checksumCore)));
        }

        var archive = ms.ToArray();
        return (archive, CanonicalJson.Sha256Hex(archive), backupId, manifestSha);
    }

    public static VerifiedPortableBackup ReadAndVerify(byte[] archiveBytes, string? password = null, int maxEntries = 50_000)
    {
        using var ms = new MemoryStream(archiveBytes, writable: false);
        using var zip = new ZipArchive(ms, ZipArchiveMode.Read);
        if (zip.Entries.Count > maxEntries)
            throw new PortableBackupException("BACKUP_INVALID", "Número de entradas excede limite.");

        var entriesByPath = new Dictionary<string, byte[]>(StringComparer.Ordinal);
        foreach (var entry in zip.Entries)
        {
            ValidateEntryPath(entry.FullName);
            if (entriesByPath.ContainsKey(entry.FullName))
                throw new PortableBackupException("BACKUP_INVALID", $"Entrada duplicada: {entry.FullName}");
            if (entry.CompressedLength > 0 && entry.Length / (double)entry.CompressedLength > 100 && entry.Length > 64 * 1024)
                throw new PortableBackupException("BACKUP_INVALID", $"Taxa de expansão suspeita em {entry.FullName}.");
            using var es = entry.Open();
            using var buf = new MemoryStream();
            es.CopyTo(buf);
            entriesByPath[entry.FullName] = buf.ToArray();
        }

        if (!entriesByPath.TryGetValue("header.json", out var headerRaw) || !entriesByPath.TryGetValue("checksums.json", out var csRaw))
            throw new PortableBackupException("BACKUP_INVALID", "header.json ou checksums.json ausente.");

        var header = JsonNode.Parse(headerRaw)?.AsObject() ?? throw new PortableBackupException("BACKUP_INVALID", "header.json inválido.");
        var checksums = JsonNode.Parse(csRaw)?.AsObject() ?? throw new PortableBackupException("BACKUP_INVALID", "checksums.json inválido.");
        if (header["magic"]?.GetValue<string>() != Magic || header["formatVersion"]?.GetValue<int>() != FormatVersion)
            throw new PortableBackupException("BACKUP_INVALID", "Formato ou versão não suportados.");

        var backupId = header["backupId"]?.GetValue<string>() ?? "";
        if (checksums["backupId"]?.GetValue<string>() != backupId)
            throw new PortableBackupException("BACKUP_INVALID", "backupId divergente.");

        var encrypted = header["encrypted"]?.GetValue<bool>() == true;
        byte[]? key = null;
        if (encrypted)
        {
            var enc = header["encryption"]?.AsObject() ?? throw new PortableBackupException("BACKUP_INVALID", "Metadados de criptografia ausentes.");
            var salt = Convert.FromBase64String(enc["saltBase64"]!.GetValue<string>());
            var iterations = enc["iterations"]!.GetValue<int>();
            key = DeriveKey(password, salt, iterations);

            var auth = checksums["encryptedAuth"]?.AsObject() ?? throw new PortableBackupException("BACKUP_INVALID", "Tag de autenticação ausente.");
            var nonce = Convert.FromBase64String(auth["nonceBase64"]!.GetValue<string>());
            var ctWithTag = Convert.FromBase64String(auth["ciphertextBase64"]!.GetValue<string>());
            if (ctWithTag.Length < 16) throw new PortableBackupException("BACKUP_INVALID", "Tag AEAD inválida.");
            var plain = new byte[ctWithTag.Length - 16];
            var aad = Encoding.UTF8.GetBytes($"SLTBACKUP:v1:{backupId}:checksums.json:0:1");
            try
            {
                using var aes = new AesGcm(key, 16);
                aes.Decrypt(nonce, ctWithTag.AsSpan(0, plain.Length), ctWithTag.AsSpan(plain.Length, 16), plain, aad);
            }
            catch (CryptographicException)
            {
                throw new PortableBackupException("BACKUP_WRONG_PASSWORD", "Senha incorreta ou checksums.json adulterado.");
            }
            var expectedCore = new JsonObject
            {
                ["backupId"] = backupId,
                ["entries"] = checksums["entries"]!.DeepClone(),
                ["manifestSha256"] = checksums["manifestSha256"]!.DeepClone(),
                ["schemaVersion"] = checksums["schemaVersion"]!.DeepClone(),
            };
            if (Encoding.UTF8.GetString(plain) != CanonicalJson.Serialize(expectedCore))
                throw new PortableBackupException("SYNC_INTEGRITY_MISMATCH", "checksums.json adulterado.");
        }

        // Verifica SHA-256 de cada entrada do ZIP
        var csEntries = checksums["entries"]!.AsArray();
        var dataCount = entriesByPath.Count - 1;
        if (csEntries.Count != dataCount)
            throw new PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Contagem de entradas diverge de checksums.json.");
        foreach (var node in csEntries)
        {
            var p = node!["path"]!.GetValue<string>();
            var expectedSha = node["sha256"]!.GetValue<string>();
            var expectedBytes = node["bytes"]!.GetValue<long>();
            if (!entriesByPath.TryGetValue(p, out var content) || content.Length != expectedBytes || CanonicalJson.Sha256Hex(content) != expectedSha)
                throw new PortableBackupException("SYNC_INTEGRITY_MISMATCH", $"Corrupção em {p}.");
        }

        var manifestPath = encrypted ? "manifest.json.enc" : "manifest.json";
        if (!entriesByPath.TryGetValue(manifestPath, out var rawManifest))
            throw new PortableBackupException("BACKUP_INVALID", $"{manifestPath} ausente.");
        var plainManifest = encrypted ? DecryptSegmented(rawManifest, key!, backupId, "manifest.json") : rawManifest;
        var actualManifestSha = CanonicalJson.Sha256Hex(plainManifest);
        if (actualManifestSha != checksums["manifestSha256"]!.GetValue<string>())
            throw new PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Hash do manifesto divergente.");

        var manifest = JsonNode.Parse(plainManifest)?.AsObject() ?? throw new PortableBackupException("BACKUP_INVALID", "manifest.json inválido.");
        var objects = new Dictionary<string, byte[]>(StringComparer.Ordinal);
        if (manifest["assets"] is JsonObject assetsObj)
        {
            foreach (var (hash, meta) in assetsObj)
            {
                var objPath = encrypted ? $"objects/{hash}.enc" : $"objects/{hash}";
                if (!entriesByPath.TryGetValue(objPath, out var rawObj))
                    throw new PortableBackupException("SYNC_BLOB_MISSING", $"Objeto ausente: {hash}");
                var plainObj = encrypted ? DecryptSegmented(rawObj, key!, backupId, $"objects/{hash}") : rawObj;
                if (plainObj.Length != meta!["bytes"]!.GetValue<long>() || CanonicalJson.Sha256Hex(plainObj) != hash)
                    throw new PortableBackupException("SYNC_INTEGRITY_MISMATCH", $"SHA-256 inválido para objeto {hash}.");
                objects[hash] = plainObj;
            }
        }

        var report = new BackupVerificationReport(
            backupId,
            header["kind"]!.GetValue<string>(),
            header["createdAt"]!.GetValue<string>(),
            encrypted,
            manifest["projects"]?.AsArray().Count ?? 0,
            manifest["revisions"]?.AsArray().Count ?? 0,
            objects.Count,
            manifest["settings"]?.AsArray().Count ?? 0,
            manifest["trash"]?.AsArray().Count ?? 0,
            actualManifestSha,
            header["baseBackupId"]?.GetValue<string>(),
            header["baseManifestHash"]?.GetValue<string>());

        return new VerifiedPortableBackup(header, manifest, actualManifestSha, objects, report);
    }
}
