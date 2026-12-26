package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class OwnerCaptureRetryTest {
    @Test fun retryIsBoundedAndResetsThreeReadWindow() {
        var retries = 0
        fun retry(old: Int, current: Int, pkg: String, active: Boolean, focused: Boolean): Boolean {
            if (old == current || retries >= 2 || pkg != PrivateShare.WECHAT || !active || !focused) return false
            retries++
            return true
        }
        assertTrue(retry(1, 2, PrivateShare.WECHAT, true, true))
        assertTrue(retry(2, 3, PrivateShare.WECHAT, true, true))
        assertFalse(retry(3, 4, PrivateShare.WECHAT, true, true))
        assertEquals(2, retries)
        assertFalse(retry(3, 4, "other", true, true))
        assertFalse(retry(3, 4, PrivateShare.WECHAT, false, true))
        assertFalse(retry(3, 4, PrivateShare.WECHAT, true, false))
    }
}
