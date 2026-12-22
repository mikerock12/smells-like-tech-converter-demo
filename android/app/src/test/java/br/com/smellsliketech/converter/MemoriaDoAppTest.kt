package br.com.smellsliketech.converter

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
import org.junit.Test

class MemoriaDoAppTest {
    private class Cache { var limpezas = 0 }

    @Test fun soltaOsCachesQuandoAInterfaceSome() {
        val cache = Cache()
        MemoriaDoApp.registrar(cache) { it.limpezas++ }
        @Suppress("DEPRECATION")
        MemoriaDoApp.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals("Com a interface à vista, os caches ficam", 0, cache.limpezas)
        MemoriaDoApp.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(1, cache.limpezas)
        MemoriaDoApp.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(2, cache.limpezas)
    }

    @Test fun falhaDeUmCacheNaoImpedeOsOutros() {
        val bom = Cache()
        MemoriaDoApp.registrar(Any()) { error("cache quebrado") }
        MemoriaDoApp.registrar(bom) { it.limpezas++ }
        MemoriaDoApp.liberar()
        assertEquals(1, bom.limpezas)
    }
}
