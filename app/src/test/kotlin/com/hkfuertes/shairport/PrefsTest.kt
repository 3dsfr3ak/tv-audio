package com.hkfuertes.shairport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrefsTest {
    @Test
    fun defaultServerNameUsesModel() {
        assertEquals("MiTV-MSSP3", Prefs.defaultServerName(" MiTV-MSSP3 "))
        assertEquals(Prefs.DEFAULT_SERVER_NAME, Prefs.defaultServerName("  "))
    }

    @Test
    fun latencyOffsetParsesSeconds() {
        assertEquals(-0.03, Prefs.parseLatencyOffset(" -0.030 ")!!, 0.0)
        assertEquals(-0.03, Prefs.parseLatencyOffset("-0,030")!!, 0.0)
        assertEquals(0.1, Prefs.parseLatencyOffset("+0.1")!!, 0.0)
        assertEquals(0.0, Prefs.parseLatencyOffset("0")!!, 0.0)
        assertNull(Prefs.parseLatencyOffset("abc"))
        assertNull(Prefs.parseLatencyOffset("NaN"))
        assertNull(Prefs.parseLatencyOffset("2.0"))
        assertNull(Prefs.parseLatencyOffset(null))
    }

    @Test
    fun nqptpPortsFollowTheDeviceUnlessChosen() {
        assertEquals(319, Prefs.nqptpPortBase(Prefs.NQPTP_PORTS_AUTO) { true })
        assertEquals(1319, Prefs.nqptpPortBase(Prefs.NQPTP_PORTS_AUTO) { false })
        assertEquals(1319, Prefs.nqptpPortBase(null) { false })
        assertEquals(319, Prefs.nqptpPortBase("319") { error("no probe") })
        assertEquals(1319, Prefs.nqptpPortBase("1319") { error("no probe") })
    }
}
