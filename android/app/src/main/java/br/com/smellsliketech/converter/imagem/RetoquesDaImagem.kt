package br.com.smellsliketech.converter.imagem

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Retoques de retrato e maquiagem sem IA generativa: espelho de imagem-retoques.mjs. O catálogo
 * (assets/imagem-retoques.json, cópia do gerado em packages/converter-core) vira camadas novas
 * sobre a foto, com máscara de pincel que começa escondida. Conferido por imagem-retoques-casos.json.
 */
internal class RetoquesDaImagem(catalogo: JSONObject) {
    class Retoque(val id: String, val rotulo: String, val grupo: String, val origem: String, val mistura: String, val opacidade: Double,
                  val ajustes: JSONObject?, val cor: String?, val dica: String)
    class Item(val id: String, val cor: String?, val opacidade: Double?)
    class Maquiagem(val id: String, val rotulo: String, val itens: List<Item>)

    val retoques: List<Retoque> = catalogo.getJSONArray("retoques").let { a ->
        (0 until a.length()).map { i ->
            val r = a.getJSONObject(i)
            Retoque(r.getString("id"), r.getString("rotulo"), r.getString("grupo"), r.getString("origem"), r.getString("mistura"),
                r.getDouble("opacidade"), r.optJSONObject("ajustes"), r.optString("cor").ifEmpty { null }, r.getString("dica"))
        }
    }
    val maquiagens: List<Maquiagem> = catalogo.getJSONArray("maquiagens").let { a ->
        (0 until a.length()).map { i ->
            val m = a.getJSONObject(i)
            val itens = m.getJSONArray("itens")
            Maquiagem(m.getString("id"), m.getString("rotulo"), (0 until itens.length()).map { j ->
                val it = itens.getJSONObject(j)
                Item(it.getString("id"), it.optString("cor").ifEmpty { null }, if (it.has("opacidade")) it.getDouble("opacidade") else null)
            })
        }
    }

    /** A camada nova do retoque sobre a foto [base], escondida até a pessoa pintar. */
    fun camada(id: String, base: JSONObject, canvas: JSONObject, novoId: String, cor: String? = null, opacidade: Double? = null): JSONObject {
        val r = retoques.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Retoque desconhecido: $id.")
        require(base.optString("tipo") == "foto") { "Os retoques partem de uma camada de foto." }
        val mascara = JSONObject().put("tipo", "pincel").put("invertida", true).put("tracos", JSONArray())
        if (r.origem == "copia") {
            return JSONObject(base.toString()).put("id", novoId).put("nome", r.rotulo).put("visivel", true).put("bloqueada", false)
                .put("opacidade", opacidade ?: r.opacidade).put("mistura", r.mistura).put("recorte", false)
                .put("ajustes", somarAjustes(base.getJSONObject("ajustes"), r.ajustes)).put("mascara", mascara)
        }
        val c = DocumentoDeImagem.camadaNova("forma", r.rotulo, novoId)
        c.getJSONObject("forma").put("largura", canvas.getInt("width").toDouble()).put("altura", canvas.getInt("height").toDouble())
            .put("preenchimento", cor ?: r.cor)
        return c.put("opacidade", opacidade ?: r.opacidade).put("mistura", r.mistura).put("mascara", mascara)
    }

    /** As camadas de um conjunto de maquiagem, de baixo para cima. */
    fun maquiagem(idDoConjunto: String, base: JSONObject, canvas: JSONObject, novosIds: List<String>): List<JSONObject> {
        val m = maquiagens.firstOrNull { it.id == idDoConjunto } ?: throw IllegalArgumentException("Maquiagem desconhecida: $idDoConjunto.")
        return m.itens.mapIndexed { i, item ->
            val c = camada(item.id, base, canvas, novosIds[i], item.cor, item.opacidade)
            c.put("nome", "${m.rotulo}: ${c.getString("nome")}")
        }
    }

    companion object {
        private val MULTIPLICAM = setOf("contraste", "saturacao", "gama")

        fun carregar(context: Context) = RetoquesDaImagem(JSONObject(context.assets.open("imagem-retoques.json").use { it.readBytes().toString(Charsets.UTF_8) }))

        /** Os ajustes da foto com os do retoque: contraste, saturação e gama se multiplicam, o resto soma. */
        fun somarAjustes(daFoto: JSONObject, doRetoque: JSONObject?): JSONObject {
            val saida = JSONObject(Ajustes.NEUTROS.toString())
            for (k in daFoto.keys()) saida.put(k, daFoto.get(k))
            if (doRetoque == null) return saida
            for (k in doRetoque.keys()) {
                if (k == "hsl" || k == "curvas") { saida.put(k, JSONArray(doRetoque.get(k).toString()).takeIf { k == "hsl" } ?: JSONObject(doRetoque.get(k).toString())); continue }
                val faixa = Ajustes.LIMITES.getValue(k)
                val atual = saida.getDouble(k)
                val v = doRetoque.getDouble(k)
                val r = if (k in MULTIPLICAM) atual * v else atual + v
                saida.put(k, Math.round(min(faixa.endInclusive, max(faixa.start, r)) * 1e6) / 1e6)
            }
            return saida
        }

        /** O pincel numa máscara invertida pinta ao contrário: a pincelada que esconde ou revela o efeito. */
        fun apagarNaMascara(esconder: Boolean, invertida: Boolean) = esconder != invertida
    }
}
