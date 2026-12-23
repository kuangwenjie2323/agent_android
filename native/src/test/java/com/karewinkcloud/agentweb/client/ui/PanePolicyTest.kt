package com.karewinkcloud.agentweb.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PanePolicyTest {
    @Test fun widthThresholds() {
        val compact = PanePolicy(false, false, false)
        val medium = PanePolicy(true, false, false)
        val expanded = PanePolicy(true, true, false)
        val large = PanePolicy(true, true, true)
        for ((width, expected) in listOf(320 to compact, 599 to compact, 600 to medium, 839 to medium,
            840 to expanded, 1199 to expanded, 1200 to large)) {
            assertEquals(expected, panePolicy(width, 800, 1f))
        }
    }

    @Test fun shortWindowsAndLargeText() {
        assertEquals(PanePolicy(true, false, false), panePolicy(880, 390, 1f))
        assertEquals(PanePolicy(false, false, false), panePolicy(720, 300, 1f))
        assertEquals(PanePolicy(true, false, false), panePolicy(840, 800, 1.5f))
        assertEquals(PanePolicy(true, true, false), panePolicy(1200, 800, 1.5f))
        assertEquals(PanePolicy(true, true, true), panePolicy(1440, 800, 1.5f))
    }
}
