package br.com.smellsliketech.converter.dublagem

import android.content.Context
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import br.com.smellsliketech.converter.conversao.Processadores
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * O llama.cpp num processo à parte, que só atende este aplicativo (127.0.0.1 e chave aleatória):
 * se faltar memória, cai o motor e não o app. O programa vem dentro do APK; só os pesos são baixados.
 */
internal class ServidorLlama private constructor(private val processo: Process, private val porta: Int, private val chave: String) : AutoCloseable {
    private val registro = StringBuilder()

    /** A resposta do motor; nula quando ele recusou só este pedido. */
    suspend fun pedir(rota: String, corpo: ByteArray, tipo: String = "application/json"): ByteArray? = withContext(Dispatchers.IO) {
        coroutineScope {
            val conexao = abrir(rota)
            // Cancelar precisa soltar a leitura, que não responde a interrupções.
            val vigia = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { conexao.disconnect() } }
            try {
                conexao.doOutput = true
                conexao.requestMethod = "POST"
                conexao.readTimeout = 20 * 60_000
                conexao.setRequestProperty("Content-Type", tipo)
                conexao.setFixedLengthStreamingMode(corpo.size)
                conexao.outputStream.use { it.write(corpo) }
                if (conexao.responseCode in 200..299) conexao.inputStream.use { it.readBytes() }
                else null.also { android.util.Log.w("Dublagem", "$rota: HTTP ${conexao.responseCode} ${conexao.errorStream?.use { e -> e.readBytes().toString(Charsets.UTF_8).take(300) }}") }
            } catch (erro: IOException) {
                ensureActive()
                android.util.Log.w("Dublagem", "O motor parou: ${synchronized(registro) { registro.takeLast(600) }}")
                throw ErroDeConversao("O motor de dublagem parou, talvez por falta de memória. Feche outros apps e tente de novo: a dublagem continua de onde parou.", erro)
            } finally { vigia.cancel() }
        }
    }

    suspend fun conversar(pedido: JSONObject): String? = pedir("/v1/chat/completions", pedido.toString().toByteArray())
        ?.let { JSONObject(it.toString(Charsets.UTF_8)).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content") }

    suspend fun transcrever(wav: ByteArray, idioma: String?): String? {
        val divisa = "slt" + chave.take(16)
        val corpo = ByteArrayOutputStream(wav.size + 600)
        fun campo(nome: String, valor: String) = corpo.write("--$divisa\r\nContent-Disposition: form-data; name=\"$nome\"\r\n\r\n$valor\r\n".toByteArray())
        campo("temperature", "0")
        campo("max_tokens", "300")
        idioma?.let { campo("language", it) }
        corpo.write("--$divisa\r\nContent-Disposition: form-data; name=\"file\"; filename=\"fala.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        corpo.write(wav)
        corpo.write("\r\n--$divisa--\r\n".toByteArray())
        val resposta = pedir("/v1/audio/transcriptions", corpo.toByteArray(), "multipart/form-data; boundary=$divisa") ?: return null
        return JSONObject(resposta.toString(Charsets.UTF_8)).optString("text").replace(PREFIXO, "").trim()
    }

    private fun abrir(rota: String) = (URL("http://127.0.0.1:$porta$rota").openConnection() as HttpURLConnection).apply {
        connectTimeout = 5_000
        useCaches = false
        setRequestProperty("Authorization", "Bearer $chave")
    }

    private suspend fun esperar() = withContext(Dispatchers.IO) {
        val limite = System.nanoTime() + 5 * 60_000_000_000L
        while (true) {
            ensureActive()
            if (!processo.isAlive || System.nanoTime() > limite) {
                android.util.Log.w("Dublagem", "O motor não abriu: ${synchronized(registro) { registro.takeLast(1500) }}")
                throw ErroDeConversao("O motor de dublagem não abriu. Feche outros apps para liberar memória e tente de novo.")
            }
            val pronto = try { abrir("/health").run { readTimeout = 5_000; try { responseCode == 200 } finally { disconnect() } } } catch (_: IOException) { false }
            if (pronto) return@withContext
            delay(250)
        }
    }

    override fun close() { processo.destroyForcibly() }

    companion object {
        private val PREFIXO = Regex("^language\\s+\\S+\\s*<asr_text>", RegexOption.IGNORE_CASE)
        private fun programa(contexto: Context) = File(contexto.applicationInfo.nativeLibraryDir, "libllama-server.so")
        fun disponivel(contexto: Context) = programa(contexto).canExecute()

        suspend fun abrir(contexto: Context, modelo: String, audio: String? = null): ServidorLlama {
            val programa = programa(contexto)
            if (!programa.canExecute()) throw ErroDeConversao("A dublagem precisa de um celular com processador ARM de 64 bits.")
            val porta = withContext(Dispatchers.IO) { ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort } }
            val chave = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val argumentos = listOf(programa.absolutePath, "-m", modelo, "--host", "127.0.0.1", "--port", "$porta", "--no-ui", "-np", "1",
                "-c", "2048", "-ngl", "0", "-t", "${Processadores.paraInferencia()}") + (audio?.let { listOf("--mmproj", it) } ?: emptyList())
            val processo = withContext(Dispatchers.IO) {
                ProcessBuilder(argumentos).directory(contexto.cacheDir).redirectErrorStream(true).apply {
                    environment().apply {
                        // A chave vai pelo ambiente, que os outros aplicativos não leem.
                        put("LLAMA_API_KEY", chave)
                        put("LD_LIBRARY_PATH", programa.parent!!)
                        put("HOME", contexto.cacheDir.path)
                        put("TMPDIR", contexto.cacheDir.path)
                    }
                }.start()
            }
            val servidor = ServidorLlama(processo, porta, chave)
            Thread({
                try {
                    processo.inputStream.bufferedReader().forEachLine { linha ->
                        synchronized(servidor.registro) {
                            servidor.registro.appendLine(linha)
                            if (servidor.registro.length > 8_000) servidor.registro.delete(0, 4_000)
                        }
                    }
                } catch (_: IOException) { /* o processo foi encerrado */ }
            }, "dublagem-registro").apply { isDaemon = true }.start()
            try { servidor.esperar() } catch (erro: Throwable) { servidor.close(); throw erro }
            return servidor
        }
    }
}
