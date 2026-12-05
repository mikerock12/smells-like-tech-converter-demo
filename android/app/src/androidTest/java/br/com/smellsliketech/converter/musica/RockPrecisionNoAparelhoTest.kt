package br.com.smellsliketech.converter.musica

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class RockPrecisionNoAparelhoTest {
    @Test
    fun separaMusicaRealComOnnxInt8EReconstroiPcm() = runBlocking {
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val ensaio = InstrumentationRegistry.getArguments().getString("rockPrecision") == "true"
        assumeTrue("Forneça rock-qa.wav no diretório externo do app de teste.", ensaio)
        val biblioteca = BibliotecaDaMusica(contexto)
        val baixar = InstrumentationRegistry.getArguments().getString("baixarRock") == "true"
        if (baixar) {
            biblioteca.excluirRock()
            assertTrue("O teste começa sem pesos", !biblioteca.rockPrecisionLocal)
            var progresso = 0.0
            biblioteca.garantirRock { progresso = it }
            assertEquals(1.0, progresso, 0.001)
        }
        assertTrue("O modelo INT8 precisa estar instalado.", biblioteca.rockPrecisionLocal)
        val baixarDryPaint = InstrumentationRegistry.getArguments().getString("baixarDryPaint") == "true"
        if (baixarDryPaint) for (chave in listOf("dueto", "guitarra")) {
            biblioteca.excluirRock(chave)
            assertTrue("O teste começa sem o Dry Paint $chave", !biblioteca.especialistaRockInstalado(chave))
            var progresso = 0.0
            biblioteca.garantirEspecialistaRock(chave) { progresso = it }
            assertEquals(1.0, progresso, 0.001)
            assertTrue("O Dry Paint $chave foi instalado", biblioteca.temEspecialistaRock(chave))
        }
        val wav = File(contexto.getExternalFilesDir(null), "rock-qa.wav")
        val saida = File(contexto.cacheDir, "rock-qa-${System.nanoTime()}")
        try {
            val dryPaint = baixarDryPaint || InstrumentationRegistry.getArguments().getString("dryPaint") == "true"
            val etapas = mutableSetOf<String>()
            if (dryPaint) assertTrue(biblioteca.temEspecialistaRock("dueto") && biblioteca.temEspecialistaRock("guitarra"))
            val faixas = biblioteca.separar(wav, saida, RoFormer.ROCK, 44100,
                dividirGuitarra = dryPaint) { etapa, _ -> etapas += etapa }
            if (dryPaint) assertTrue(etapas.count { "Dry Paint" in it } == 2)
            assertEquals(listOf("voz_principal", "backing_vocal") +
                (if (dryPaint) listOf("guitarra_base", "guitarra_solo") else listOf("guitarra")) +
                listOf("baixo", "bateria", "piano", "outros"), faixas.map { it.first.id })
            FonteWav(wav).use { ref ->
                val folhas = faixas.map { FonteWav(it.second) }
                try {
                    val n = ref.quadros.toInt()
                    assertTrue(folhas.all { it.quadros == ref.quadros && it.canais == 2 })
                    val entrada = FloatArray(n)
                    val partes = folhas.map { FloatArray(n) }
                    val rms = DoubleArray(folhas.size)
                    var erro = 0.0
                    var energia = 0.0
                    var pico = 0.0
                    for (c in 0..1) {
                        ref.copiar(c, 0L, n, entrada)
                        folhas.forEachIndexed { i, f -> f.copiar(c, 0L, n, partes[i]) }
                        for (i in 0 until n) {
                            var diferenca = entrada[i].toDouble()
                            energia += diferenca * diferenca
                            partes.forEachIndexed { f, dados ->
                                val sample = dados[i].toDouble()
                                rms[f] += sample * sample
                                diferenca -= sample
                            }
                            erro += diferenca * diferenca
                            pico = maxOf(pico, abs(diferenca))
                        }
                    }
                    val baixo = faixas.indexOfFirst { it.first.id == "baixo" }
                    val bateria = faixas.indexOfFirst { it.first.id == "bateria" }
                    assertTrue("Bateria e baixo precisam ter áudio", rms[baixo] > 0.01 && rms[bateria] > 0.01)
                    assertTrue("Erro RMS ${sqrt(erro / energia)}, pico $pico", sqrt(erro / energia) <= 1e-5 && pico <= 1e-4)
                } finally { folhas.forEach { it.close() } }
            }
        } finally {
            saida.deleteRecursively()
            if (baixarDryPaint) for (chave in listOf("dueto", "guitarra")) {
                biblioteca.excluirRock(chave)
                assertTrue("A exclusão deve remover o Dry Paint $chave", !biblioteca.especialistaRockInstalado(chave))
            }
            if (baixar) {
                biblioteca.excluirRock()
                assertTrue("A exclusão deve remover os pesos", !biblioteca.rockPrecisionLocal)
                assertTrue("A música original foi preservada", wav.isFile)
                biblioteca.garantirRock { }
                assertTrue("O modelo pode ser reinstalado", biblioteca.rockPrecisionLocal)
                biblioteca.excluirRock()
            }
        }
    }
}
