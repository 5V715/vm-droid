package dev.silas.vmdroid

import dev.silas.vmdroid.input.KeyCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyCodesTest {
    @Test
    fun `shortcuts follow the layout`() {
        assertEquals(21, KeyCodes.forShortcut('z', "de"))
        assertEquals(44, KeyCodes.forShortcut('Z', "us"))
        assertNull(KeyCodes.forShortcut('ß', "de"))
    }

    @Test
    fun `an unknown country gets the US layout`() {
        assertEquals("de", KeyCodes.defaultLayout("DE"))
        assertEquals("us", KeyCodes.defaultLayout("FR"))
    }
}
