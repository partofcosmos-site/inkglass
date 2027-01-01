package com.dualplane.inkglass

import com.dualplane.inkglass.export.RecallClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InkGlassV1412RecallTest {

    @Test
    fun parsesRecallStatusAndExportJsonCleanly() {
        val st = RecallClient.parseStatusJson(
            """{"ok":true,"running":true,"finalized_count":18,"total_ring_bytes":26214400}"""
        )
        assertTrue(st.online)
        assertTrue(st.running)
        assertEquals(18, st.finalizedSegments)
        assertEquals(540, st.coverageSec)
        assertEquals(25.0, st.diskMb, 0.05)

        val exp = RecallClient.parseExportJson(
            """{"ok":true,"path":"/sdcard/Movies/DualPlane/phone_recall_123.mp4","duration_sec":120.5,"size_bytes":5242880}"""
        )
        assertTrue(exp.ok)
        assertEquals("/sdcard/Movies/DualPlane/phone_recall_123.mp4", exp.path)
        assertEquals(120.5, exp.durationSec, 0.01)
        assertEquals(5242880L, exp.sizeBytes)

        val err = RecallClient.parseExportJson("""{"ok":false,"error":"no finalized segments available yet"}""")
        assertFalse(err.ok)
        assertEquals("no finalized segments available yet", err.error)
    }
}
