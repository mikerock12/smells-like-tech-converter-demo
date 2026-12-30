package br.com.smellsliketech.converter.loja

import org.junit.Assert.*
import org.junit.Test

class PlanosPlayTest {
    @Test fun somenteTemporariosSaoConsumiveis() {
        assertTrue(PlanosPlay.ehConsumivel("converter_mensal_31d"))
        assertTrue(PlanosPlay.ehConsumivel("converter_anual_366d"))
        assertTrue(PlanosPlay.reconhece("converter_vitalicio"))
        assertFalse(PlanosPlay.ehConsumivel("converter_vitalicio"))
        for (anterior in listOf("android_mensal", "android_vitalicio", "desconhecido")) {
            assertFalse(PlanosPlay.reconhece(anterior))
            assertFalse(PlanosPlay.ehConsumivel(anterior))
        }
    }
}
