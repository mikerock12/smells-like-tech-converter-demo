package br.com.smellsliketech.converter

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Solta caches de imagem quando a interface some ou o sistema pede memória (`onTrimMemory`),
 * como recomenda a Google Play para os limites de memória e de bitmaps (Android vitals, 2027).
 * Os caches se refazem sozinhos quando a tela volta. O dono fica numa referência fraca: registrar
 * não segura nenhuma tela viva.
 */
internal object MemoriaDoApp : ComponentCallbacks2 {
    private class Item(val dono: WeakReference<Any>, val liberar: (Any) -> Unit)

    private val itens = CopyOnWriteArrayList<Item>()
    @Volatile private var ligado = false

    fun ligar(context: Context) {
        if (ligado) return
        synchronized(this) {
            if (ligado) return
            context.applicationContext.registerComponentCallbacks(this)
            ligado = true
        }
    }

    /** [liberar] recebe o próprio [dono]; não capture o dono no lambda, ou ele nunca será coletado. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> registrar(dono: T, liberar: (T) -> Unit) {
        itens.removeAll { it.dono.get() == null }
        itens += Item(WeakReference(dono), liberar as (Any) -> Unit)
    }

    fun liberar() {
        for (item in itens) item.dono.get()?.let { dono -> runCatching { item.liberar(dono) } }
        itens.removeAll { it.dono.get() == null }
    }

    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) liberar()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("Substituído por onTrimMemory", ReplaceWith("onTrimMemory(level)"))
    override fun onLowMemory() = liberar()
}
