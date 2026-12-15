package com.hkfuertes.shairport

import org.junit.Assert.assertEquals
import org.junit.Test

class PrefsTest {
    @Test
    fun defaultServerNameUsesModel() {
        assertEquals("MiTV-MSSP3", Prefs.defaultServerName(" MiTV-MSSP3 "))
        assertEquals(Prefs.DEFAULT_SERVER_NAME, Prefs.defaultServerName("  "))
    }
}
