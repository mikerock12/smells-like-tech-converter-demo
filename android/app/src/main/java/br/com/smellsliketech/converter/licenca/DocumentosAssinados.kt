package br.com.smellsliketech.converter.licenca

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Documentos assinados pelo servidor além da chave (auditoria PAY-01 e LIC-01): a lista de
 * revogação `SLR1` e o comprovante de ativação deste celular `SLA1`. O mesmo par ECDSA
 * P-256 das licenças; a assinatura cobre o texto `PREFIXO.<carga>`, então um tipo nunca
 * vale como outro. Espelho de packages/licenca (assinarDocumento) e de SignedDocuments.cs.
 *
 * Kotlin puro, sem nada do Android: os testes rodam no computador.
 */
object DocumentosAssinados {
    const val REVOGACAO = "SLR1"
    const val ATIVACAO = "SLA1"

    fun verificar(prefixo: String, texto: String?, chavePublica: String = Licenca.CHAVE_PUBLICA): Map<String, Any?>? {
        val partes = texto?.trim()?.split(".") ?: return null
        if (partes.size != 3 || partes[0] != prefixo) return null
        return try {
            val assinatura = Licenca.deBase64Url(partes[2])
            if (assinatura.size != 64) return null
            val chave = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Licenca.deBase64Url(chavePublica)))
            val confere = Signature.getInstance("SHA256withECDSA").run {
                initVerify(chave)
                update("${partes[0]}.${partes[1]}".toByteArray(Charsets.US_ASCII))
                verify(Licenca.derDeRaw(assinatura))
            }
            if (!confere) null else JsonPlano.ler(String(Licenca.deBase64Url(partes[1]), Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /** Os ids revogados de uma lista SLR1 válida, ou nulo. */
    fun idsRevogados(texto: String?, chavePublica: String = Licenca.CHAVE_PUBLICA): Set<String>? {
        val carga = verificar(REVOGACAO, texto, chavePublica) ?: return null
        if (carga["v"] != 1L) return null
        val ids = carga["ids"] as? List<*> ?: return null
        return ids.filterIsInstance<String>().toSet()
    }

    /** O comprovante vale para esta licença e este celular? */
    fun ativacaoConfere(texto: String?, licenca: String, dispositivo: String, chavePublica: String = Licenca.CHAVE_PUBLICA): Boolean {
        val carga = verificar(ATIVACAO, texto, chavePublica) ?: return false
        return carga["id"] == licenca && carga["dispositivo"] == dispositivo
    }
}
