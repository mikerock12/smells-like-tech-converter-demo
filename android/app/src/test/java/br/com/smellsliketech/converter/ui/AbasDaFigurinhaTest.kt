package br.com.smellsliketech.converter.ui

import org.junit.Assert.assertTrue
import org.junit.Test

/** O editor de figurinha desenha cada aba com AcaoEditor.valueOf(aba.name): faltar um ícone fecha o app. */
class AbasDaFigurinhaTest {
    @Test fun todaAbaTemIcone() {
        val icones = AcaoEditor.entries.map { it.name }.toSet()
        for (aba in Aba.entries) assertTrue("falta AcaoEditor.${aba.name}", aba.name in icones)
    }
}
