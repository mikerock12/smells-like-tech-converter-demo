package br.com.smellsliketech.converter.conversao

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Os perfis de JPEG XL do celular batem com os do site e do Windows (jxl-casos.json, calculado em JS). */
class PerfisJxlTest {
    @Test
    fun perfisBatemComOJs() {
        val casos = JSONObject(File("../../packages/converter-core/jxl-casos.json").readText())
        val parametros = casos.getJSONArray("parametros")
        for (i in 0 until parametros.length()) {
            val caso = parametros.getJSONObject(i)
            val pedido = caso.getJSONObject("pedido")
            val p = PerfisJxl.parametros(pedido.optString("perfil").ifEmpty { null }, if (pedido.has("qualidade")) pedido.getDouble("qualidade") else 90.0,
                if (pedido.has("esforco")) pedido.getInt("esforco") else null, if (pedido.has("bits")) pedido.getInt("bits") else 8)
            val e = caso.getJSONObject("esperado")
            val nome = pedido.toString()
            assertEquals(nome, e.getString("perfil"), p.perfil)
            assertEquals(nome, e.getDouble("distancia"), p.distancia, 1e-4)
            assertEquals(nome, e.getDouble("qualidade"), p.qualidade, 1e-4)
            assertEquals(nome, e.getInt("esforco"), p.esforco)
            assertEquals(nome, e.getBoolean("semPerdas"), p.semPerdas)
            assertEquals(nome, e.getInt("bits"), p.bits)
        }
        val distancias = casos.getJSONArray("distancias")
        for (i in 0 until distancias.length()) distancias.getJSONObject(i).let { assertEquals(it.getDouble("distancia"), PerfisJxl.distanciaDaQualidade(it.getDouble("qualidade")), 1e-4) }
        val qualidades = casos.getJSONArray("qualidades")
        for (i in 0 until qualidades.length()) qualidades.getJSONObject(i).let { assertEquals(it.getDouble("qualidade"), PerfisJxl.qualidadeDaDistancia(it.getDouble("distancia")), 1e-4) }
    }
}
