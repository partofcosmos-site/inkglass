package com.dualplane.inkglass

import com.dualplane.inkglass.beam.InkBeamClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InkBeamClientTest {

    @Test
    fun transportNameClassifiesAdbLanTailscaleAndCustom() {
        assertEquals("ADB Tunnel", InkBeamClient.transportNameFor("http://127.0.0.1:18802"))
        assertEquals("ADB Tunnel", InkBeamClient.transportNameFor("http://localhost:18802"))
        assertEquals("LAN Wi-Fi", InkBeamClient.transportNameFor("http://192.168.0.7:18802"))
        assertEquals("Tailscale", InkBeamClient.transportNameFor("http://100.83.134.51:18802"))
        assertEquals("Custom Relay", InkBeamClient.transportNameFor("https://relay.example.com"))
    }

    @Test
    fun normalizeBaseUrlAddsSchemeAndStripsTrailingSlash() {
        assertEquals("http://192.168.0.7:18802", InkBeamClient.normalizeBaseUrl("192.168.0.7:18802/"))
        assertEquals("https://beam.example.com", InkBeamClient.normalizeBaseUrl("  https://beam.example.com/  "))
        assertEquals("", InkBeamClient.normalizeBaseUrl("   "))
    }

    @Test
    fun classifyErrorProducesPlainEnglishDiagnostics() {
        assertTrue(InkBeamClient.classifyError(SocketTimeoutException("timeout")).contains("timed out", ignoreCase = true))
        assertTrue(InkBeamClient.classifyError(ConnectException("ECONNREFUSED")).contains("refused", ignoreCase = true))
        assertTrue(InkBeamClient.classifyError(UnknownHostException("badhost")).contains("Host not found", ignoreCase = true))
        assertTrue(InkBeamClient.classifyError(RuntimeException("CLEARTEXT communication not permitted")).contains("security", ignoreCase = true))
    }

    @Test
    fun parseMetaJsonHandlesValidAndEmptyPayloads() {
        val valid = InkBeamClient.parseMetaJson(
            """{"ok":true,"has_image":true,"id":"beam-42","ts":1735300000,"device":"SM-X610","mime":"image/jpeg","size":145200}"""
        )
        assertNotNull(valid)
        assertEquals("beam-42", valid!!.id)
        assertEquals("SM-X610", valid.device)
        assertEquals(145200, valid.size)

        assertNull(InkBeamClient.parseMetaJson("""{"ok":true,"has_image":false,"id":""}"""))
        assertNull(InkBeamClient.parseMetaJson("""{"ok":false,"id":"x"}"""))
    }
}
