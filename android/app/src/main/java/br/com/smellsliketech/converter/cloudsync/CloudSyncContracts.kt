package br.com.smellsliketech.converter.cloudsync

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

object CloudSyncConstants {
    const val PROTOCOL_VERSION = 1
    const val MIN_SUPPORTED_PROTOCOL = 1
    const val DRIVE_NAMESPACE_PROD = "slt-converter-v1"
    const val DRIVE_NAMESPACE_STAGING = "slt-converter-staging-v1"
    const val DRIVE_OBJECT_PREFIX = "SLTC1"
    const val TRASH_RETENTION_DAYS = 90
    const val TRASH_RETENTION_MS = 90L * 24L * 60L * 60L * 1000L
    const val DEFAULT_VERSION_HISTORY_DAYS = 30

    val LOCAL_ONLY_PREFIXES = listOf(
        "local.", "device.", "license.", "entitlement.", "store.",
        "auth.", "token.", "secret.", "cache.", "model.path.",
        "model.installed.", "hardware.", "audio.device.", "window.bounds.", "path.",
    )

    val REGISTERED_MODULES: Map<String, List<String>> = mapOf(
        "music-studio" to listOf("audio.multitrack.v1", "audio.stems.6track.v1", "audio.stems.8track.v1", "audio.stems.rock-precision.v1", "audio.timeline.region-edit.v1", "audio.creation.v1"),
        "image-editor" to listOf("image.layers.v1", "image.masks.v1", "image.curves.v1", "image.collage.v1", "image.jxl.v1", "image.ai-upscale.v1"),
        "video-studio" to listOf("video.timeline.v1", "video.layers.v1", "video.subtitles.v1", "video.keyframes.v1", "video.openverse.v1"),
        "stickers" to listOf("stickers.pack.v1", "stickers.animated.v1", "stickers.audio.v1", "stickers.whatsapp.android.v1"),
        "audio-restorer" to listOf("audio.restore.v1", "audio.denoise.v1", "audio.dereverb.v1"),
        "transcription" to listOf("speech.transcribe.v1", "subtitles.timed.v1"),
        "narration-tts" to listOf("speech.tts.kokoro.v1", "speech.tts.script.v1"),
        "subtitles" to listOf("subtitles.srt-vtt.v1", "subtitles.sync.v1"),
        "pdf-ocr" to listOf("pdf.recipe.v1", "ocr.document.v1"),
        "converter-recipes" to listOf("converter.preset.v1", "converter.batch-recipe.v1"),
    )

    private val VALID_KEY = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$")
    private val SENSITIVE_KEY = Regex("(password|secret|token|apikey|api_key|privatekey|licensekey|cookie|credential)", RegexOption.IGNORE_CASE)

    fun isSettingSyncable(key: String?): Boolean {
        if (key.isNullOrBlank() || key.length > 128) return false
        val lower = key.lowercase()
        if (LOCAL_ONLY_PREFIXES.any { lower.startsWith(it) }) return false
        if (SENSITIVE_KEY.containsMatchIn(lower)) return false
        return VALID_KEY.matches(key)
    }

    fun computeTrashPurgeAfter(deletedAtServerMs: Long): Long = deletedAtServerMs + TRASH_RETENTION_MS
    fun isTrashExpired(purgeAfterMs: Long, serverNowMs: Long): Boolean = serverNowMs >= purgeAfterMs
}

data class HlcTimestamp(val wallMs: Long, val counter: Int, val deviceId: String) : Comparable<HlcTimestamp> {
    override fun compareTo(other: HlcTimestamp): Int {
        if (wallMs != other.wallMs) return wallMs.compareTo(other.wallMs)
        if (counter != other.counter) return counter.compareTo(other.counter)
        return deviceId.compareTo(other.deviceId)
    }
}

/**
 * Canonicalização JSON RFC 8785 (JCS) + SHA-256 hex minúsculo, bit-a-bit compatível com TypeScript e C#.
 */
object CanonicalJson {
    private const val HEX = "0123456789abcdef"

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(out)
    }

    fun sha256Hex(utf8: String): String = sha256Hex(utf8.toByteArray(Charsets.UTF_8))

    fun serialize(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int -> sb.append(value)
            is Long -> sb.append(value)
            is Double -> {
                require(value.isFinite()) { "Número não finito não permitido em JSON canônico." }
                if (value == 0.0) sb.append('0')
                else if (value == value.toLong().toDouble() && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) sb.append(value.toLong())
                else sb.append(value.toString())
            }
            is Float -> writeValue(sb, value.toDouble())
            is Number -> writeValue(sb, value.toDouble())
            is String -> writeString(sb, value)
            is JSONObject -> {
                sb.append('{')
                val keys = mutableListOf<String>()
                val it = value.keys()
                while (it.hasNext()) keys.add(it.next())
                keys.sort()
                for (i in keys.indices) {
                    if (i > 0) sb.append(',')
                    writeString(sb, keys[i])
                    sb.append(':')
                    writeValue(sb, value.get(keys[i]))
                }
                sb.append('}')
            }
            is JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    writeValue(sb, value.get(i))
                }
                sb.append(']')
            }
            is Map<*, *> -> {
                sb.append('{')
                val keys = value.keys.map { it.toString() }.sorted()
                for (i in keys.indices) {
                    if (i > 0) sb.append(',')
                    writeString(sb, keys[i])
                    sb.append(':')
                    writeValue(sb, value[keys[i]])
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                for (i in value.indices) {
                    if (i > 0) sb.append(',')
                    writeValue(sb, value[i])
                }
                sb.append(']')
            }
            else -> throw IllegalArgumentException("Tipo não suportado em JSON canônico: ${value.javaClass.name}")
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) sb.append(String.format("\\u%04x", ch.code))
                    else sb.append(ch)
                }
            }
        }
        sb.append('"')
    }
}

/**
 * Espelho de `splitPlatformSuffixTitle`, `forkProjectSeed`, `forkProjectIdFromSeedHash` e
 * `planDuplicateCleanup` (packages/cloud-sync-contracts/merge.mjs), conferido pelos casos de
 * `fixtures/duplicates-v1.json`: uma cópia por projeto e plataforma, e limpeza das cópias
 * repetidas (`-android-2`, `-android-3`...) criadas pelas versões 1.0.45 / 0.9.38.
 */
object CloudSyncDuplicates {
    data class TitleParts(val base: String, val platform: String?, val index: Int)

    data class CleanupItem(val projectId: String, val moduleId: String, val title: String, val contentKey: String)

    data class CleanupPlan(val keep: List<String>, val trash: List<String>)

    private val suffixRegex = Regex("""^(.*?)-(android|desktop|web|copia)(?:-(\d+))?$""", RegexOption.IGNORE_CASE)

    fun normalizePlatformSuffix(platform: String?): String = when (platform?.trim()?.lowercase()) {
        "android" -> "android"
        "windows", "desktop", "pc" -> "desktop"
        "web", "pwa", "browser" -> "web"
        else -> "copia"
    }

    fun splitPlatformSuffixTitle(title: String?): TitleParts {
        val raw = title?.trim().orEmpty()
        val m = suffixRegex.matchEntire(raw)
        if (m == null || m.groupValues[1].trim().isEmpty()) return TitleParts(raw, null, 0)
        val idx = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt() ?: 1
        return TitleParts(m.groupValues[1].trim(), m.groupValues[2].lowercase(), idx)
    }

    fun forkProjectSeed(projectId: String, platform: String?): String =
        "slt-fork:v1:$projectId:${normalizePlatformSuffix(platform)}"

    fun forkProjectIdFromSeedHash(moduleId: String, seedSha256Hex: String): String {
        val h = seedSha256Hex.lowercase()
        return if (moduleId == "stickers") "sticker-fork_${h.take(16)}" else "fork-${h.take(24)}"
    }

    fun forkProjectId(projectId: String, moduleId: String, platform: String?): String =
        forkProjectIdFromSeedHash(moduleId, CanonicalJson.sha256Hex(forkProjectSeed(projectId, platform)))

    private val marksRegex = Regex("""\p{M}+""")
    private val spacesRegex = Regex("""\s+""")

    /** Texto de busca sem acentos, minúsculo e com espaços únicos (igual ao `normalizeSearchText` do Node). */
    fun normalizeSearchText(text: String?): String =
        java.text.Normalizer.normalize(text.orEmpty(), java.text.Normalizer.Form.NFD)
            .replace(marksRegex, "")
            .lowercase(java.util.Locale.ROOT)
            .replace(spacesRegex, " ")
            .trim()

    /** Cada palavra digitada precisa aparecer no título; pesquisa vazia mostra todos. */
    fun matchesProjectSearch(title: String?, query: String?): Boolean {
        val terms = normalizeSearchText(query).split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return true
        val hay = normalizeSearchText(title)
        return terms.all { hay.contains(it) }
    }

    data class ForkMergeItem(
        val projectId: String,
        val moduleId: String,
        val title: String,
        val editedAtMs: Long,
        val contentKey: String?,
    )

    data class ForkPromotion(val fromProjectId: String, val intoProjectId: String, val title: String)

    data class ForkMergePlan(val promote: List<ForkPromotion>, val trash: List<String>)

    /** A última alteração vale; empate favorece a edição recebida (igual ao `decideLastWriterWins` do Node). */
    fun decideLastWriterWins(incomingEditedAtMs: Long?, currentEditedAtMs: Long?): String =
        if ((incomingEditedAtMs ?: 0L) >= (currentEditedAtMs ?: 0L)) "incoming" else "current"

    /** Junta as cópias por plataforma ao projeto original (igual ao `planForkMerge` do Node). */
    fun planForkMerge(items: List<ForkMergeItem>): ForkMergePlan {
        data class Entry(val item: ForkMergeItem, val parts: TitleParts)
        val groups = linkedMapOf<String, MutableList<Entry>>()
        for (it in items) {
            if (it.projectId.isEmpty()) continue
            val parts = splitPlatformSuffixTitle(it.title)
            groups.getOrPut("${it.moduleId}\u0000${parts.base.lowercase()}") { mutableListOf() }.add(Entry(it, parts))
        }
        val promote = mutableListOf<ForkPromotion>()
        val trash = mutableListOf<String>()
        for (key in groups.keys.sorted()) {
            val list = groups.getValue(key)
            val copies = list.filter { it.parts.platform != null }
            val originals = list.filter { it.parts.platform == null }
            if (copies.isEmpty() || originals.size > 1) continue
            val byRecency = list.sortedWith { a, b ->
                when {
                    a.item.editedAtMs != b.item.editedAtMs -> b.item.editedAtMs.compareTo(a.item.editedAtMs)
                    (a.parts.platform != null) != (b.parts.platform != null) -> if (a.parts.platform == null) -1 else 1
                    else -> a.item.projectId.compareTo(b.item.projectId)
                }
            }
            val canonical = originals.firstOrNull() ?: byRecency.first()
            val newest = byRecency.first()
            val baseTitle = if (canonical.parts.platform != null) canonical.parts.base else canonical.item.title.trim()
            val retitle = canonical.parts.platform != null
            val contentDiffers = newest.item.projectId != canonical.item.projectId &&
                (newest.item.contentKey.isNullOrEmpty() || canonical.item.contentKey.isNullOrEmpty() ||
                    newest.item.contentKey != canonical.item.contentKey)
            if (contentDiffers || retitle) {
                promote.add(
                    ForkPromotion(
                        fromProjectId = if (contentDiffers) newest.item.projectId else canonical.item.projectId,
                        intoProjectId = canonical.item.projectId,
                        title = baseTitle,
                    ),
                )
            }
            for (e in list) if (e.item.projectId != canonical.item.projectId) trash.add(e.item.projectId)
        }
        return ForkMergePlan(promote, trash.sorted())
    }

    fun planDuplicateCleanup(items: List<CleanupItem>): CleanupPlan {
        val groups = linkedMapOf<String, MutableList<Pair<CleanupItem, TitleParts>>>()
        for (it in items) {
            if (it.projectId.isEmpty() || it.contentKey.isEmpty()) continue
            val parts = splitPlatformSuffixTitle(it.title)
            groups.getOrPut("${it.moduleId}\u0000${parts.base.lowercase()}") { mutableListOf() }.add(it to parts)
        }
        val keep = mutableListOf<String>()
        val trash = mutableListOf<String>()
        for (list in groups.values) {
            list.sortWith { a, b ->
                val ra = if (a.second.platform != null) 1 else 0
                val rb = if (b.second.platform != null) 1 else 0
                when {
                    ra != rb -> ra - rb
                    a.second.index != b.second.index -> a.second.index - b.second.index
                    a.first.title.lowercase() != b.first.title.lowercase() ->
                        a.first.title.lowercase().compareTo(b.first.title.lowercase())
                    else -> a.first.projectId.compareTo(b.first.projectId)
                }
            }
            val seen = mutableSetOf<String>()
            for ((item, parts) in list) {
                if (parts.platform != null && item.contentKey in seen) {
                    trash.add(item.projectId)
                } else {
                    seen.add(item.contentKey)
                    keep.add(item.projectId)
                }
            }
        }
        return CleanupPlan(keep.sorted(), trash.sorted())
    }
}
