package br.com.smellsliketech.converter.player

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class ErroDeHandoff(val codigo: String) : Exception(codigo)

internal object ContratoDeHandoff {
    const val ESQUEMA = "slt.player.handoff.v1"
    const val MAX_BYTES = 32 * 1024
    const val MAX_TTL_MS = 24L * 60 * 60 * 1000
    private val id = Regex("[A-Za-z0-9_-]{8,96}")
    private val campos = setOf("schema", "handoff_id", "asset_id", "source_kind", "media_kind", "target", "position_us", "selection", "tracks", "preview_settings", "apply_preview_settings", "subtitle_asset_ids", "return_session_id", "expires_at_ms")

    private fun exigir(condicao: Boolean, codigo: String = "InvalidHandoff") { if (!condicao) throw ErroDeHandoff(codigo) }
    private fun chaves(objeto: JSONObject, esperadas: Set<String>, selecao: Boolean = false): Boolean {
        val atuais = objeto.keys().asSequence().toSet()
        return atuais.all { it in esperadas } && esperadas.all { selecao && it == "selection" || objeto.has(it) }
    }
    private fun texto(objeto: JSONObject, campo: String) = objeto.opt(campo) as? String ?: ""
    private fun inteiro(objeto: JSONObject, campo: String): Long {
        val numero = objeto.opt(campo) as? Number ?: throw ErroDeHandoff("InvalidHandoff")
        val valor = numero.toLong()
        exigir(numero.toDouble() == valor.toDouble() && valor in 0..9007199254740991)
        return valor
    }
    private fun real(objeto: JSONObject, campo: String): Double {
        val numero = objeto.opt(campo) as? Number ?: throw ErroDeHandoff("InvalidHandoff")
        exigir(numero.toDouble().isFinite())
        return numero.toDouble()
    }

    fun validar(valor: JSONObject, agoraMs: Long): JSONObject {
        exigir(chaves(valor, campos, true))
        exigir(texto(valor, "schema") == ESQUEMA && texto(valor, "handoff_id").matches(id) && texto(valor, "asset_id").matches(id) && texto(valor, "return_session_id").matches(id))
        exigir(texto(valor, "source_kind") in setOf("local-token", "browser-file", "content-uri", "windows-file"))
        exigir(texto(valor, "media_kind") in setOf("audio", "video", "image", "document", "text"))
        exigir(texto(valor, "target") in setOf("player", "converter", "image-editor", "video-studio", "music-studio"))
        inteiro(valor, "position_us")
        exigir(valor.opt("apply_preview_settings") is Boolean)
        val trilhas = valor.optJSONObject("tracks")
        exigir(trilhas != null && trilhas.length() <= 8 && trilhas.keys().asSequence().all { it in setOf("audio", "video", "subtitle") && (trilhas.opt(it) as? String)?.matches(id) == true })
        val legendas = valor.optJSONArray("subtitle_asset_ids")
        exigir(legendas != null && legendas.length() <= 8 && (0 until legendas.length()).all { (legendas.opt(it) as? String)?.matches(id) == true })
        valor.opt("selection").let { selecao ->
            if (selecao is JSONObject) {
                exigir(chaves(selecao, setOf("start_us", "end_us")))
                exigir(inteiro(selecao, "start_us") < inteiro(selecao, "end_us"))
            } else exigir(selecao == null || selecao == JSONObject.NULL)
        }
        val ajustes = valor.optJSONObject("preview_settings") ?: throw ErroDeHandoff("InvalidHandoff")
        exigir(chaves(ajustes, setOf("tempo", "pitch_semitones", "pitch_mode")))
        exigir(real(ajustes, "tempo") in .25..4.0 && real(ajustes, "pitch_semitones") in -12.0..12.0)
        exigir(texto(ajustes, "pitch_mode") in setOf("preserve", "follow", "independent"))
        val expira = inteiro(valor, "expires_at_ms")
        exigir(agoraMs >= 0 && expira > agoraMs && expira <= agoraMs + MAX_TTL_MS, "HandoffExpired")
        return JSONObject(valor.toString())
    }

    fun ler(bytes: ByteArray, agoraMs: Long): JSONObject {
        exigir(bytes.isNotEmpty() && bytes.size <= MAX_BYTES, "ResourceLimit")
        try { return validar(JSONObject(String(bytes, Charsets.UTF_8)), agoraMs) }
        catch (erro: ErroDeHandoff) { throw erro }
        catch (_: JSONException) { throw ErroDeHandoff("InvalidHandoff") }
    }
}

internal class RegistroDeHandoff {
    private data class Lease(val handoff: JSONObject, val original: String, var estado: String = "active", var destino: String? = null)
    private val leases = linkedMapOf<String, Lease>()
    private fun erro(codigo: String) = JSONObject().put("error", JSONObject().put("code", codigo))
    private fun resposta(lease: Lease) = JSONObject().put("handoff", JSONObject(lease.handoff.toString())).put("state", lease.estado)
    private fun canonico(valor: Any?): String = when (valor) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> valor.keys().asSequence().sorted().joinToString(",", "{", "}") { chave ->
            "${JSONObject.quote(chave)}:${canonico(valor.opt(chave))}"
        }
        is JSONArray -> (0 until valor.length()).joinToString(",", "[", "]") { canonico(valor.opt(it)) }
        is String -> JSONObject.quote(valor)
        else -> valor.toString()
    }
    private fun conferir(lease: Lease, agoraMs: Long) {
        if (lease.estado == "revoked") throw ErroDeHandoff("HandoffRevoked")
        if (lease.handoff.getLong("expires_at_ms") <= agoraMs) throw ErroDeHandoff("HandoffExpired")
    }

    fun oferecer(entrada: JSONObject, agoraMs: Long): JSONObject {
        val handoff = try { ContratoDeHandoff.validar(entrada, agoraMs) } catch (erro: ErroDeHandoff) { return erro(erro.codigo) }
        val id = handoff.getString("handoff_id")
        val assinatura = canonico(handoff)
        leases[id]?.let { existente ->
            if (existente.original != assinatura) return erro("IdempotencyConflict")
            return try { conferir(existente, agoraMs); resposta(existente) } catch (erro: ErroDeHandoff) { erro(erro.codigo) }
        }
        if (leases.size >= 128) leases.entries.removeAll { it.value.estado == "revoked" || it.value.handoff.getLong("expires_at_ms") <= agoraMs }
        if (leases.size >= 128) return erro("ResourceLimit")
        val lease = Lease(handoff, assinatura)
        leases[id] = lease
        return resposta(lease)
    }

    fun consumir(id: String, destino: String, agoraMs: Long): JSONObject {
        val lease = leases[id] ?: return erro("InvalidHandoff")
        try { conferir(lease, agoraMs) } catch (erro: ErroDeHandoff) { return erro(erro.codigo) }
        if (lease.estado == "consumed" && lease.destino != destino) return erro("PermissionDenied")
        if (lease.estado == "active" && lease.handoff.getString("target") != destino) return erro("PermissionDenied")
        lease.estado = "consumed"
        lease.destino = destino
        return resposta(lease)
    }

    fun revogar(id: String, agoraMs: Long): JSONObject {
        val lease = leases[id] ?: return erro("InvalidHandoff")
        if (lease.handoff.getLong("expires_at_ms") <= agoraMs) return erro("HandoffExpired")
        lease.estado = "revoked"
        return resposta(lease)
    }
}
