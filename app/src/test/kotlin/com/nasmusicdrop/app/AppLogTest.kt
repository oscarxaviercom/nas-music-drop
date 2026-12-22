package com.nasmusicdrop.app

import com.nasmusicdrop.app.data.AppLog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogTest {

    @Test
    fun redact_masksPasswordsAndUrlTokens() {
        val raw = "https://example.com/videoplayback?sig=ABCDEF123&pot=XYZ789&password=MySecret&c=VISIONOS"
        val clean = AppLog.redact(raw)
        assertFalse(clean.contains("ABCDEF123"))
        assertFalse(clean.contains("XYZ789"))
        assertFalse(clean.contains("MySecret"))
        assertTrue(clean.contains("sig=[REDACTED]"))
        assertTrue(clean.contains("pot=[REDACTED]"))
        assertTrue(clean.contains("password=[REDACTED]"))
        assertTrue(clean.contains("c=VISIONOS"))
    }
}
