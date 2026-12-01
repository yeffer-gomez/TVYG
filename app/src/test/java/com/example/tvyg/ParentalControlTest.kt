package com.example.tvyg

import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.parental.ParentalControl
import com.example.tvyg.parental.PinDigest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regresión del control parental de la categoría +18 de Xuper. */
class ParentalControlTest {

    @Test
    fun `reconoce la categoria 18 mas de xuper y alias habituales`() {
        for (name in listOf("18+", "+18", "Adultos", "XXX", "Erótico", "Cine para adultos")) {
            assertTrue(name, ParentalControl.isAdultCategory(name))
        }
        for (name in listOf("Deportes", "Más popular", "Cine y Series", "Infantil", "")) {
            assertFalse(name, ParentalControl.isAdultCategory(name))
        }
    }

    @Test
    fun `un canal queda marcado si alguna de sus categorias es adulta`() {
        val adult = M3uChannel(
            name = "Canal adulto",
            url = "adulto",
            group = "18+",
            groups = listOf("Vivo gratis", "18+")
        )
        val normal = M3uChannel(
            name = "Canal normal",
            url = "normal",
            group = "Deportes",
            groups = listOf("Más popular", "España")
        )

        assertTrue(ParentalControl.isAdultChannel(adult))
        assertFalse(ParentalControl.isAdultChannel(normal))
    }

    @Test
    fun `solo acepta pins de cuatro digitos`() {
        assertTrue(ParentalControl.isValidPin("1234"))
        assertTrue(ParentalControl.isValidPin("0000"))
        assertFalse(ParentalControl.isValidPin("123"))
        assertFalse(ParentalControl.isValidPin("12345"))
        assertFalse(ParentalControl.isValidPin("12a4"))
    }

    @Test
    fun `el pin se guarda derivado y solo valida el correcto`() {
        val stored = PinDigest.create("4821")

        assertFalse(stored.contains("4821"))
        assertTrue(PinDigest.verify("4821", stored))
        assertFalse(PinDigest.verify("4822", stored))
        assertFalse(PinDigest.verify("4821", "no-es-un-hash"))
    }
}
