package com.dualplane.inkglass

import com.dualplane.inkglass.ai.AiModePipeline
import com.dualplane.inkglass.ai.GeminiAppHandoff
import com.dualplane.inkglass.ai.InkAiClient
import com.dualplane.inkglass.ai.PersonalKeyVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InkGlassV1470Test {

    @Test
    fun aiModesHaveDistinctDirectivesAndSpecializations() {
        val directives = AiModePipeline.entries.map { it.systemDirective }.toSet()
        assertEquals(AiModePipeline.entries.size, directives.size)
        assertTrue(AiModePipeline.DEEP_WORK.systemDirective.contains("First-Principles Derivation"))
        assertTrue(AiModePipeline.RESEARCH.systemDirective.contains("Google Search"))
        assertTrue(AiModePipeline.CHECK_INK.systemDirective.contains("Line-by-Line Audit"))
        assertEquals(InkAiClient.BrainTier.RESEARCH, AiModePipeline.RESEARCH.preferredTier)
        assertEquals(InkAiClient.BrainTier.DEEP, AiModePipeline.DEEP_WORK.preferredTier)
        assertEquals(InkAiClient.BrainTier.DEEP, AiModePipeline.CHECK_INK.preferredTier)
        assertNotEquals(
            InkAiClient.buildSystemPrompt(InkAiClient.BrainTier.DEEP, AiModePipeline.DEEP_WORK),
            InkAiClient.buildSystemPrompt(InkAiClient.BrainTier.DEEP, AiModePipeline.CHECK_INK)
        )
    }

    @Test
    fun freeformPopupBoundsClampCleanlyOnTabletAndPhone() {
        val tab = GeminiAppHandoff.computeClampedPopupBounds(
            anchorLeft = 2300,
            anchorTop = 1400,
            anchorW = 700,
            anchorH = 800,
            screenW = 2560,
            screenH = 1600,
            density = 2.0f
        )
        assertTrue(tab.right <= 2560 - 48)
        assertTrue(tab.bottom <= 1600 - 48)
        assertTrue(tab.width in 680..1040)
        assertTrue(tab.height in 960..1312)

        val phone = GeminiAppHandoff.computeClampedPopupBounds(
            anchorLeft = null,
            anchorTop = null,
            anchorW = null,
            anchorH = null,
            screenW = 1080,
            screenH = 2340,
            density = 3.0f
        )
        assertTrue(phone.left >= 72)
        assertTrue(phone.right <= 1080 - 72)
        assertTrue(phone.height <= (2340 * 0.82f).toInt() + 2)
    }

    @Test
    fun publicEditionContainsZeroPersonalBeamRelays() {
        if (!BuildConfig.IS_PERSONAL_BUILD) {
            assertTrue(PersonalKeyVault.getPersonalBeamRelays().isEmpty())
            assertFalse(PersonalKeyVault.isDeviceAuthorized())
        }
    }
}
