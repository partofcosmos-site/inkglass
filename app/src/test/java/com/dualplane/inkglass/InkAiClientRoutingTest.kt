package com.dualplane.inkglass

import com.dualplane.inkglass.ai.InkAiClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v14.5.2 regression guard: ensures retired Gemini 2.5 models (HTTP 404) and quota-blocked
 * gemini-3-flash-preview can never creep back into any InkAiClient.BrainTier.
 */
class InkAiClientRoutingTest {

    @Test
    fun noRetiredGemini25OrBlockedPreviewModelsExistInAnyTier() {
        for (tier in InkAiClient.BrainTier.entries) {
            val allModels = tier.fallbackModels + tier.gatewayModels
            assertTrue("Tier ${tier.name} must have fallbackModels", tier.fallbackModels.isNotEmpty())
            assertTrue("Tier ${tier.name} must have gatewayModels", tier.gatewayModels.isNotEmpty())
            for (m in allModels) {
                assertFalse("Retired Gemini 2.5 model found in ${tier.name}: $m", m.contains("2.5"))
                assertFalse("Quota-blocked preview model found in ${tier.name}: $m", m == "gemini-3-flash-preview")
            }
        }
    }

    @Test
    fun balancedAndFastLeadWithLiveVerifiedFlashLite() {
        assertTrue(
            "FAST should start with live-verified gemini-3.5-flash-lite",
            InkAiClient.BrainTier.FAST.fallbackModels.first() == "gemini-3.5-flash-lite"
        )
        assertTrue(
            "BALANCED should start with live-verified gemini-3.5-flash-lite",
            InkAiClient.BrainTier.BALANCED.fallbackModels.first() == "gemini-3.5-flash-lite"
        )
    }

    @Test
    fun brainTierCyclesCleanlyAcrossAllFourTiers() {
        val start = InkAiClient.BrainTier.FAST
        var cur = start
        val visited = mutableSetOf<InkAiClient.BrainTier>()
        repeat(InkAiClient.BrainTier.entries.size) {
            visited.add(cur)
            cur = cur.next()
        }
        assertTrue(visited.size == InkAiClient.BrainTier.entries.size)
        assertTrue(cur == start)
    }
}
