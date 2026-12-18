package dev.kidguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CmdGateTest {
    @Test fun dangerousNeedPin() {
        for (t in listOf("release", "unpairAll", "unpair", "pinSet", "pinResetCancel"))
            assertTrue(t, CmdGate.needs(t))
    }

    @Test fun everydayCommandsDoNot() {
        for (t in listOf("lock", "ring", "message", "locate", "answer", "wake", "pinReset", "update", "setting", "sosAck",
            "clearData", "reboot", "relay", "tailscaleOff", "openPairing", "totpSet", "tgSet", "tgCode", "tgOff",
            "adbShell", "appRemove", "apkInstall", "adbTcp", "aiToken", "selfOpen"))
            assertFalse(t, CmdGate.needs(t))
        assertFalse(CmdGate.needs("relay", "https://other.example.dev", "https://r.example.dev", renew = true))
        assertFalse(CmdGate.needs("selfOpen", on = true))
        assertFalse(CmdGate.needs("adbTcp", on = true))
    }

    @Test fun selfOpenLasts5Min() {
        val now = 1_000_000_000L
        assertTrue(CmdGate.selfOpen(now + CmdGate.SELF_OPEN_MS, now))
        assertFalse(CmdGate.selfOpen(now, now))                                   // ended
        assertFalse(CmdGate.selfOpen(0L, now))                                    // never opened
        assertFalse(CmdGate.selfOpen(now + CmdGate.SELF_OPEN_MS + 1, now))        // clock moved back: never longer than 5 min
    }

    @Test fun newPinShape() {
        assertEquals("1234", CmdGate.newPin("1234"))
        assertEquals("12345678", CmdGate.newPin("12345678"))
        assertNull(CmdGate.newPin("123"))
        assertNull(CmdGate.newPin("123456789"))
        assertNull(CmdGate.newPin("12a4"))
        assertNull(CmdGate.newPin(null))
    }

    @Test fun resetDue() {
        assertFalse(CmdGate.resetDue(0, 5))
        assertFalse(CmdGate.resetDue(10, 9))
        assertTrue(CmdGate.resetDue(10, 10))
    }
}
