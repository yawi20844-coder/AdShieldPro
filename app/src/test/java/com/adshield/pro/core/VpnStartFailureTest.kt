package com.adshield.pro.core

import com.adshield.pro.core.service.VpnStartFailure
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class VpnStartFailureTest {
    @Test
    fun backgroundStartFailureExplainsForegroundRetry() {
        val text = VpnStartFailure.describe(
            IllegalStateException("Not allowed to start service Intent { flg=0x10000000 cmp=app/.service }: app is in background")
        )
        assertTrue(text.contains("background VPN start"))
        assertTrue(text.contains("while it is visible"))
    }

    @Test
    fun revokedPermissionFailurePointsToVpnSettings() {
        val text = VpnStartFailure.describe(SecurityException("permission denied"))
        assertTrue(text.contains("VPN settings"))
        assertTrue(text.contains("Always-on"))
        assertFalse(text.contains("permission denied"))
    }

    @Test
    fun wrappedSecurityFailureAndUnknownFailuresAreSafe() {
        assertTrue(VpnStartFailure.describe(IllegalStateException("wrapper").apply {
            initCause(SecurityException("sensitive detail"))
        }).contains("Android denied VPN access"))
        val unknown = VpnStartFailure.describe(IOException("sensitive detail"))
        assertTrue(unknown.contains("Could not start VPN protection"))
        assertFalse(unknown.contains("sensitive detail"))
    }
}
