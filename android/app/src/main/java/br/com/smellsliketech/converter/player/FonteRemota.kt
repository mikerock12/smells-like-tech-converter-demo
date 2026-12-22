package br.com.smellsliketech.converter.player

import java.io.File
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.CacheControl
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

internal class ErroRemoto(val codigo: String, mensagem: String) : Exception(mensagem)

internal object PoliticaRemota {
    const val LIMITE = 64L * 1024 * 1024
    const val REDIRECIONAMENTOS = 5

    fun ipPublico(endereco: InetAddress): Boolean {
        var bytes = endereco.address
        if (bytes.size == 16 && bytes.take(10).all { it == 0.toByte() } && bytes[10] == (-1).toByte() && bytes[11] == (-1).toByte()) {
            bytes = bytes.copyOfRange(12, 16)
        }
        if (bytes.size == 16) {
            if (endereco.isAnyLocalAddress || endereco.isLoopbackAddress || endereco.isLinkLocalAddress ||
                endereco.isSiteLocalAddress || endereco.isMulticastAddress) return false
            return bytes[0].toInt() and 0xfe != 0xfc
        }
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        val c = bytes[2].toInt() and 255
        return !(a == 0 || a == 10 || a == 127 || a >= 224 || (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 192 && b == 0 && (c == 0 || c == 2)) || (a == 198 && (b == 18 || b == 19)) ||
            (a == 198 && b == 51 && c == 100) || (a == 203 && b == 0 && c == 113))
    }

    private fun dominioValido(host: String): Boolean {
        val normal = host.removeSuffix(".").lowercase()
        if (normal == "localhost" || normal == "metadata.google.internal" ||
            normal.endsWith(".localhost") || normal.endsWith(".local") || normal.endsWith(".internal")) return false
        return normal.length <= 253 && normal.split('.').all {
            it.length in 1..63 && !it.startsWith('-') && !it.endsWith('-') && it.all { c -> c.isLetterOrDigit() && c.code < 128 || c == '-' }
        }
    }

    fun validar(input: String): URI {
        if (input.isBlank() || input.length > 2048 || input.any { it.code <= 0x20 || it.code == 0x7f }) {
            throw ErroRemoto("InvalidMedia", "URL inválida.")
        }
        val url = try { URI(input) } catch (_: Exception) { throw ErroRemoto("InvalidMedia", "URL inválida.") }
        if (url.scheme !in setOf("http", "https") || !url.userInfo.isNullOrEmpty() || url.host.isNullOrBlank() || url.port == 0) {
            throw ErroRemoto("PermissionDenied", "Use uma URL HTTP(S) pública, sem credenciais.")
        }
        val host = url.host.removePrefix("[").removeSuffix("]")
        val literal = Regex("\\d{1,3}(?:\\.\\d{1,3}){3}")
        if (host.contains(':') || literal.matches(host)) {
            val ip = try { InetAddress.getByName(host) } catch (_: Exception) { throw ErroRemoto("InvalidMedia", "Endereço inválido.") }
            if (!ipPublico(ip)) throw ErroRemoto("PermissionDenied", "Endereços locais e privados são bloqueados.")
        } else if (!dominioValido(host)) throw ErroRemoto("PermissionDenied", "Este nome de host não é público.")
        return url
    }
}

/** Fonte remota explícita. Cada conexão e redirect passa pela política de IP público. */
internal class FonteRemota {
    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = InetAddress.getAllByName(hostname).toList()
            if (addresses.isEmpty() || addresses.any { !PoliticaRemota.ipPublico(it) }) {
                throw ErroRemoto("PermissionDenied", "O DNS apontou para uma rede local ou privada.")
            }
            return addresses
        }
    }
    private val cliente = OkHttpClient.Builder()
        .dns(dns)
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    fun baixar(input: String, destino: File) {
        var url = PoliticaRemota.validar(input)
        repeat(PoliticaRemota.REDIRECIONAMENTOS + 1) { tentativa ->
            val request = Request.Builder().url(url.toString())
                .cacheControl(CacheControl.Builder().noStore().build())
                .header("Accept", "*/*")
                .header("User-Agent", "SLT-Player/1")
                .build()
            cliente.newCall(request).execute().use { response ->
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    if (tentativa == PoliticaRemota.REDIRECIONAMENTOS) throw ErroRemoto("ResourceLimit", "Redirecionamentos demais.")
                    val location = response.header("Location") ?: throw ErroRemoto("NetworkFailure", "Redirecionamento sem destino.")
                    url = PoliticaRemota.validar(response.request.url.resolve(location)?.toString()
                        ?: throw ErroRemoto("InvalidMedia", "Destino inválido."))
                    return@use
                }
                if (!response.isSuccessful) throw ErroRemoto("NetworkFailure", "A origem respondeu HTTP ${response.code}.")
                val body = response.body ?: throw ErroRemoto("NetworkFailure", "Resposta sem conteúdo.")
                if (body.contentLength() > PoliticaRemota.LIMITE) throw ErroRemoto("ResourceLimit", "O arquivo remoto excede 64 MiB.")
                val temporario = File(destino.parentFile, "${destino.name}.${java.util.UUID.randomUUID()}.tmp")
                try {
                    body.byteStream().use { entrada ->
                        temporario.outputStream().use { saida ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val lidos = entrada.read(buffer)
                                if (lidos < 0) break
                                total += lidos
                                if (total > PoliticaRemota.LIMITE) throw ErroRemoto("ResourceLimit", "O arquivo remoto excede 64 MiB.")
                                saida.write(buffer, 0, lidos)
                            }
                        }
                    }
                    if (!temporario.renameTo(destino)) {
                        temporario.copyTo(destino, overwrite = true)
                        temporario.delete()
                    }
                    return
                } finally { temporario.delete() }
            }
        }
        throw ErroRemoto("NetworkFailure", "A origem não respondeu.")
    }
}
