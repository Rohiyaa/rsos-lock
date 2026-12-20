package com.rsos.lock.fingerprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FingerprintEventParserTest {

    @Test
    fun `validates strict dev input eventX paths and rejects shell injection`() {
        assertTrue(FingerprintEventParser.isValidInputNodePath("/dev/input/event0"))
        assertTrue(FingerprintEventParser.isValidInputNodePath("/dev/input/event14"))
        assertTrue(FingerprintEventParser.isValidInputNodePath("  /dev/input/event4  "))

        assertFalse(FingerprintEventParser.isValidInputNodePath(""))
        assertFalse(FingerprintEventParser.isValidInputNodePath("/dev/input/event"))
        assertFalse(FingerprintEventParser.isValidInputNodePath("/dev/input/*"))
        assertFalse(FingerprintEventParser.isValidInputNodePath("/dev/input/event4; reboot"))
        assertFalse(FingerprintEventParser.isValidInputNodePath("/dev/input/event4 && id"))
        assertFalse(FingerprintEventParser.isValidInputNodePath("/dev/input/mice"))
    }

    @Test
    fun `parses getevent label EV_KEY lines and ignores sync or repeat`() {
        assertEquals(
            RawTouchEvent.DOWN,
            FingerprintEventParser.parseEventLine("[   123.456789] EV_KEY       KEY_FINGERPRINT      DOWN")
        )
        assertEquals(
            RawTouchEvent.UP,
            FingerprintEventParser.parseEventLine("[   123.512345] EV_KEY       KEY_FINGERPRINT      UP")
        )
        assertEquals(
            RawTouchEvent.DOWN,
            FingerprintEventParser.parseEventLine("[     9.100000] EV_KEY       014a                 DOWN")
        )
        assertEquals(
            RawTouchEvent.UP,
            FingerprintEventParser.parseEventLine("[     9.200000] 0001         014a                 00000000")
        )
        assertEquals(
            RawTouchEvent.DOWN,
            FingerprintEventParser.parseEventLine("0001 0066 00000001")
        )
        assertNull(
            FingerprintEventParser.parseEventLine("[   123.900000] EV_KEY       KEY_FINGERPRINT      REPEAT")
        )
        assertNull(
            FingerprintEventParser.parseEventLine("[   123.900000] EV_SYN       SYN_REPORT           00000000")
        )
        assertNull(
            FingerprintEventParser.parseEventLine("[   123.900000] EV_MSC       MSC_SCAN             00000042")
        )
    }

    @Test
    fun `parses EV_ABS ABS_MT_TRACKING_ID capacitive touch events`() {
        assertEquals(
            RawTouchEvent.DOWN,
            FingerprintEventParser.parseEventLine("[   12.000001] EV_ABS       ABS_MT_TRACKING_ID   00000007")
        )
        assertEquals(
            RawTouchEvent.UP,
            FingerprintEventParser.parseEventLine("[   12.100001] EV_ABS       ABS_MT_TRACKING_ID   ffffffff")
        )
    }

    @Test
    fun `detects and ranks fingerprint input nodes first from getevent lp output`() {
        val sample = """
            add device 1: /dev/input/event0
              name:     "qpnp_pon"
              events:
                KEY (0001): 0074
            add device 2: /dev/input/event2
              name:     "goodix_ts"
              events:
                ABS (0003): 0035
            add device 3: /dev/input/event4
              name:     "uinput-fpc"
              events:
                KEY (0001): 0066 0067
            add device 4: /dev/input/event5
              name:     "gpio-keys"
              events:
                KEY (0001): 0073
        """.trimIndent()

        val candidates = FingerprintEventParser.parseDeviceCandidates(sample)
        assertEquals(4, candidates.size)
        assertEquals("/dev/input/event4", candidates[0].path)
        assertTrue(candidates[0].isLikelyFingerprint)
        assertTrue(candidates[0].hasKeyEvents)
    }
}
