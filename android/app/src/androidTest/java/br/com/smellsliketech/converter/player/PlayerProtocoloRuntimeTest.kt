package br.com.smellsliketech.converter.player

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerProtocoloRuntimeTest {
    private fun subconjunto(atual: Any?, esperado: Any?, caminho: String = "resposta") {
        if (esperado is JSONObject) {
            val objeto = atual as JSONObject
            for (chave in esperado.keys()) {
                assertTrue("$caminho.$chave ausente", objeto.has(chave))
                subconjunto(objeto.get(chave), esperado.get(chave), "$caminho.$chave")
            }
        } else if (esperado is JSONArray) {
            assertEquals(esperado.toString(), atual.toString())
        } else {
            assertEquals(caminho, esperado, atual)
        }
    }

    @Test fun nucleoRealExecutaOContratoCompartilhado() {
        val contexto = InstrumentationRegistry.getInstrumentation().context
        val fixture = contexto.assets.open("slt-player-v1.json").bufferedReader().use { it.readText() }
        val steps = JSONObject(fixture).getJSONArray("steps")
        ProtocoloDoPlayer().use { protocolo ->
            for (indice in 0 until steps.length()) {
                val step = steps.getJSONObject(indice)
                val pedido = step.getJSONObject("request")
                val resposta = JSONObject(protocolo.executar(pedido.toString()))
                assertEquals("slt.player.v1", resposta.getString("schema"))
                assertEquals(pedido.getString("request_id"), resposta.getString("request_id"))
                subconjunto(resposta, step.getJSONObject("expect"))
            }
        }
        val capacidades = JSONObject(ProtocoloDoPlayer.capacidades(2, 3))
        assertEquals("android", capacidades.getString("platform"))
        assertEquals("available", capacidades.getJSONObject("images").getJSONObject("jxl").getString("state"))
    }
}
