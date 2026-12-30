package br.com.smellsliketech.converter.loja

import android.content.Context
import br.com.smellsliketech.converter.licenca.Acesso
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

object PlanosPlay {
    const val MENSAL = "converter_mensal_31d"
    const val ANUAL = "converter_anual_366d"
    const val VITALICIO = "converter_vitalicio"
    fun ehConsumivel(id: String) = id == MENSAL || id == ANUAL
    fun reconhece(id: String) = ehConsumivel(id) || id == VITALICIO
}

/** A sessão é opcional para quem possui um recibo antigo ou está no teste local. */
class ContaUnificada(private val contexto: Context, private val mudou: () -> Unit) {
    private val prefs = contexto.getSharedPreferences("conta_converter", Context.MODE_PRIVATE)
    private val acesso = Acesso(contexto)
    private var listener: ListenerRegistration? = null
    private var app = prefs.getString("config", null)?.let { configurar(contexto, it) }
    val email: String? get() = if (uid() != null) prefs.getString("email", null) else null

    fun acompanhar() {
        listener?.remove()
        val atual = uid() ?: return
        val doc = FirebaseFirestore.getInstance(app!!).document("tenants/$atual/license/status")
        listener = doc.addSnapshotListener { dados, _ ->
            if (dados == null || atual != uid() || dados.metadata.hasPendingWrites()) return@addSnapshotListener
            if (!dados.exists()) {
                if (!dados.metadata.isFromCache) {
                    acesso.atualizarConta(null)
                    mudou()
                    doc.set(mapOf("plan" to "trial", "trialStartedAt" to FieldValue.serverTimestamp()))
                }
                return@addSnapshotListener
            }
            acesso.atualizarConta(dados.getString("plan"), dados.getTimestamp("expiresAt")?.toDate()?.time,
                dados.getTimestamp("trialStartedAt")?.toDate()?.time, dados.getLong("trialDays")?.toInt(),
                dados.getTimestamp("lastSeenAt")?.toDate()?.time, !dados.getString("motivoBloqueio").isNullOrBlank())
            mudou()
        }
    }

    suspend fun entrar(email: String, codigo: String?) {
        val res = post("conta/android", JSONObject().put("email", email.trim()).put("codigo", codigo))
        if (codigo == null) return
        val config = res.getString("apiKey")
        val firebase = configurar(contexto, config)
        FirebaseAuth.getInstance(firebase).signInWithCustomToken(res.getString("token")).await()
        prefs.edit().putString("config", config).putString("email", res.getString("email")).apply()
        app = firebase
        acompanhar()
        mudou()
    }

    fun encerrar() { listener?.remove() }
    fun sair() {
        encerrar()
        app?.let { FirebaseAuth.getInstance(it).signOut() }
        prefs.edit().remove("email").apply()
        acesso.atualizarConta(null)
        mudou()
    }

    companion object {
        private const val SITE = "https://converter.smellsliketech.com.br"
        @Synchronized private fun configurar(contexto: Context, config: String): FirebaseApp =
            runCatching { FirebaseApp.getInstance("licencas") }.getOrNull() ?:
            FirebaseApp.initializeApp(contexto, FirebaseOptions.Builder()
                .setProjectId("slt-converter-br")
                .setApplicationId("1:448645528870:android:14af218669c73c109555e7")
                .setApiKey(config).build(), "licencas")
        private fun usuario() = runCatching { FirebaseAuth.getInstance(FirebaseApp.getInstance("licencas")).currentUser }.getOrNull()
        fun uid() = usuario()?.uid
        suspend fun token() = checkNotNull(usuario()?.getIdToken(false)?.await()?.token)
        suspend fun validar(produto: String, compra: String): Boolean {
            val res = post("googleplay/validar", JSONObject().put("productId", produto)
                .put("purchaseToken", compra).put("idToken", token()))
            return res.optString("estado") == "pago" && res.getBoolean("consumivel") == PlanosPlay.ehConsumivel(produto)
        }
        private suspend fun post(rota: String, corpo: JSONObject): JSONObject = withContext(Dispatchers.IO) {
            val c = URL("$SITE/api/$rota").openConnection() as HttpsURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.requestMethod = "POST"
                c.setRequestProperty("Origin", SITE)
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("X-Converter", "android")
                c.doOutput = true
                c.outputStream.use { it.write(corpo.toString().toByteArray()) }
                check(c.responseCode == 200)
                JSONObject(c.inputStream.bufferedReader().use { it.readText() }).also { check(it.getBoolean("ok")) }
            } finally { c.disconnect() }
        }
    }
}
