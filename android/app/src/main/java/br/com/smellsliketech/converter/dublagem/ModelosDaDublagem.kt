package br.com.smellsliketech.converter.dublagem

import android.content.Context
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Os modelos da dublagem no aparelho: baixa sob demanda, retoma de onde parou e confere o SHA-256. */
class ModelosDaDublagem(contexto: Context, private val catalogo: CatalogoDaDublagem = CatalogoDaDublagem.obter(contexto)) {
    private val pasta = File(contexto.applicationContext.filesDir, "modelos/dublagem")

    fun arquivo(chave: String) = local(catalogo.arquivos.getValue(chave))
    fun caminho(chave: String): String = arquivo(chave).absolutePath

    private fun local(a: ArquivoDaDublagem) = File(pasta, a.nome)
    private fun parcial(a: ArquivoDaDublagem) = File(pasta, a.nome + ".parcial")
    private fun marca(a: ArquivoDaDublagem) = File(pasta, a.nome + ".ok")
    private fun assinatura(a: ArquivoDaDublagem) = "${a.sha256} ${local(a).lastModified()}"

    /** Presente e já conferido: a anotação evita reler gigabytes a cada dublagem. */
    fun pronto(a: ArquivoDaDublagem): Boolean =
        local(a).length() == a.bytes && marca(a).let { it.isFile && it.readText() == assinatura(a) }

    fun falta(chaves: List<String>): Long = chaves.map(catalogo.arquivos::getValue).filterNot { pronto(it) || local(it).length() == it.bytes }.sumOf { it.bytes - parcial(it).length() }

    suspend fun garantir(chaves: List<String>, avisar: (Long, Long) -> Unit) = trava.withLock { withContext(Dispatchers.IO) {
        val faltam = chaves.map(catalogo.arquivos::getValue).filterNot(::pronto)
        if (faltam.isEmpty()) return@withContext
        pasta.mkdirs()
        val total = faltam.sumOf { it.bytes }
        if (falta(chaves) > 0 && pasta.usableSpace < falta(chaves) + (300L shl 20))
            throw ErroDeConversao("Os modelos da dublagem precisam de ${"%.1f".format(falta(chaves) / 1e9 + 0.3)} GB livres no aparelho. Libere espaço e tente de novo.")
        var antes = 0L
        for (a in faltam) {
            if (local(a).length() == a.bytes) local(a).renameTo(parcial(a)) else baixar(a, antes, total, avisar)
            if (resumo(parcial(a)) != a.sha256) {
                parcial(a).delete()
                throw ErroDeConversao("Um modelo da dublagem não confere e foi descartado. Tente de novo.")
            }
            check(parcial(a).renameTo(local(a))) { "Não foi possível guardar um modelo da dublagem." }
            marca(a).writeText(assinatura(a))
            antes += a.bytes
            avisar(antes, total)
        }
    } }

    private suspend fun baixar(a: ArquivoDaDublagem, antes: Long, total: Long, avisar: (Long, Long) -> Unit) {
        val destino = parcial(a)
        var tentativa = 0
        while (true) {
            try {
                var tenho = destino.length()
                if (tenho > a.bytes) { destino.delete(); tenho = 0 }
                if (tenho == a.bytes) return
                val conexao = URL(a.url).openConnection() as HttpURLConnection
                try {
                    conexao.connectTimeout = 20_000
                    conexao.readTimeout = 60_000
                    if (tenho > 0) conexao.setRequestProperty("Range", "bytes=$tenho-")
                    val resposta = conexao.responseCode
                    if (resposta !in 200..299) throw IOException("HTTP $resposta")
                    if (resposta != 206) tenho = 0
                    conexao.inputStream.use { entrada ->
                        FileOutputStream(destino, tenho > 0).use { saida ->
                            val b = ByteArray(1 shl 17)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = entrada.read(b)
                                if (n < 0) break
                                tenho += n
                                if (tenho > a.bytes) throw ErroDeConversao("O modelo baixado é maior que o esperado.")
                                saida.write(b, 0, n)
                                avisar(antes + tenho, total)
                            }
                        }
                    }
                } finally { conexao.disconnect() }
                if (tenho == a.bytes) return
                throw IOException("Download interrompido.")
            } catch (erro: IOException) {
                currentCoroutineContext().ensureActive()
                if (++tentativa > 5) throw ErroDeConversao("Não foi possível baixar os modelos da dublagem. Confira a internet e tente de novo: o que já baixou fica guardado.", erro)
                delay(2_000L * tentativa)
            }
        }
    }

    private suspend fun resumo(arquivo: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        arquivo.inputStream().use { entrada ->
            val b = ByteArray(1 shl 18)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = entrada.read(b)
                if (n < 0) break
                sha.update(b, 0, n)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    /** Todos os modelos da dublagem saem do aparelho; nada além deles fica nesta pasta. */
    suspend fun apagar(): Boolean = if (!trava.tryLock()) false else try {
        withContext(Dispatchers.IO) { pasta.deleteRecursively() }
    } catch (erro: CancellationException) { throw erro } finally { trava.unlock() }

    private companion object { val trava = Mutex() }
}
