package br.com.smellsliketech.converter.player

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Rascunho de recuperação de um texto aberto no Player. */
internal data class RascunhoDoPlayer(val chave: String, val nome: String, val texto: String, val salvoEm: Long)

/**
 * Rascunhos de recuperação do editor de texto do Player. Ficam na pasta privada do
 * app, nunca no arquivo de origem, e só voltam ao editor quando o usuário escolhe
 * restaurá-los. Cada gravação é atômica (temporário + troca de nome).
 */
internal class RascunhosDoPlayer(private val pasta: File) {
    fun guardar(rascunho: RascunhoDoPlayer) {
        if (!pasta.isDirectory && !pasta.mkdirs()) throw IOException("Pasta de rascunhos indisponível")
        val destino = arquivo(rascunho.chave)
        val temporario = File(pasta, "${rascunho.chave}.${System.nanoTime()}.tmp")
        try {
            val dados = ByteArrayOutputStream()
            DataOutputStream(dados).use { saida ->
                saida.writeInt(VERSAO)
                saida.writeLong(rascunho.salvoEm)
                for (valor in listOf(rascunho.nome, rascunho.texto)) {
                    val bytes = valor.toByteArray(Charsets.UTF_8)
                    saida.writeInt(bytes.size)
                    saida.write(bytes)
                }
            }
            temporario.outputStream().use { it.write(dados.toByteArray()); it.fd.sync() }
            if (!temporario.renameTo(destino)) {
                destino.delete()
                if (!temporario.renameTo(destino)) throw IOException("Não foi possível trocar o rascunho")
            }
        } finally { temporario.delete() }
        todos().sortedByDescending { it.salvoEm }.forEachIndexed { indice, item ->
            if (item.chave != rascunho.chave && (indice >= LIMITE_DE_RASCUNHOS || rascunho.salvoEm - item.salvoEm > IDADE_MAXIMA)) apagar(item.chave)
        }
    }

    /** Devolve o rascunho apenas quando difere do texto aberto e ainda está no prazo. */
    fun recuperar(chave: String, aberto: String, agora: Long): RascunhoDoPlayer? {
        val rascunho = ler(arquivo(chave)) ?: return null
        if (rascunho.texto == aberto || agora - rascunho.salvoEm > IDADE_MAXIMA) {
            apagar(chave)
            return null
        }
        return rascunho
    }

    fun apagar(chave: String) {
        arquivo(chave).delete()
    }

    private fun todos() = pasta.listFiles { arquivo -> arquivo.name.endsWith(".rascunho") }.orEmpty().mapNotNull(::ler)

    private fun arquivo(chave: String): File {
        require(chave.length == 64 && chave.all { it in '0'..'9' || it in 'a'..'f' }) { "Chave de rascunho inválida" }
        return File(pasta, "$chave.rascunho")
    }

    private fun ler(arquivo: File): RascunhoDoPlayer? = try {
        if (!arquivo.isFile || arquivo.length() > LIMITE_DO_ARQUIVO) null
        else DataInputStream(arquivo.inputStream().buffered()).use { entrada ->
            require(entrada.readInt() == VERSAO)
            val salvoEm = entrada.readLong()
            val (nome, texto) = List(2) {
                val tamanho = entrada.readInt()
                require(tamanho in 0..LIMITE_DO_ARQUIVO)
                ByteArray(tamanho).also(entrada::readFully).toString(Charsets.UTF_8)
            }
            require(entrada.read() == -1)
            RascunhoDoPlayer(arquivo.name.removeSuffix(".rascunho"), nome, texto, salvoEm)
        }
    } catch (_: Exception) { null }

    companion object {
        const val LIMITE_DE_RASCUNHOS = 20
        const val IDADE_MAXIMA = 30L * 24 * 60 * 60 * 1000
        private const val VERSAO = 1
        private const val LIMITE_DO_ARQUIVO = 16 * 1024 * 1024

        /** Identifica o texto pelos bytes do arquivo, o nome e a codificação escolhida. */
        fun chave(bytes: ByteArray, nome: String, codificacao: Int = 0): String {
            val resumo = MessageDigest.getInstance("SHA-256")
            resumo.update(bytes)
            resumo.update(0.toByte())
            resumo.update(nome.toByteArray(Charsets.UTF_8))
            resumo.update(0.toByte())
            resumo.update(codificacao.toString().toByteArray(Charsets.US_ASCII))
            return resumo.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
