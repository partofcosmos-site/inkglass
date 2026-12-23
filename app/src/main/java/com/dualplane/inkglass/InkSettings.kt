package com.dualplane.inkglass

import android.content.Context
import com.dualplane.inkglass.ai.PersonalKeyVault

/**
 * Lightweight SharedPreferences store for InkGlass triggers, AI & InkBeam configuration.
 * All credentials remain strictly local on-device.
 */
object InkSettings {
    private const val PREFS = "inkglass_v6_prefs"

    private const val KEY_VOL_CHORD = "vol_chord_enabled"
    private const val KEY_VOL_CHORD_CTS_HOLD = "vol_chord_cts_hold_enabled"
    private const val KEY_SPEN_DETACH = "spen_detach_enabled"
    private const val KEY_STYLUS_HOVER_WAKE = "stylus_hover_wake_enabled"
    private const val KEY_AI_WORKER_URL = "ai_worker_url"
    private const val KEY_AI_GEMINI_KEY = "ai_gemini_key"
    private const val KEY_AI_TTS_AUTO = "ai_tts_auto"
    private const val KEY_EDGE_SNAPPED_RIGHT = "edge_peek_snapped_right"
    private const val KEY_EDGE_Y_FRAC = "edge_peek_y_frac"
    private const val KEY_BEAM_RELAY_URL = "beam_relay_url"
    private const val KEY_BEAM_AUTO_RECEIVE = "beam_auto_receive"
    private const val KEY_SELECTED_BRAIN_TIER = "selected_brain_tier"
    private const val KEY_AUTO_COMPACT = "auto_compact_enabled"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isVolChordEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VOL_CHORD, true)

    fun setVolChordEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VOL_CHORD, enabled).apply()
    }

    fun isVolChordCtsHoldEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VOL_CHORD_CTS_HOLD, true)

    fun setVolChordCtsHoldEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VOL_CHORD_CTS_HOLD, enabled).apply()
    }

    fun isSpenDetachEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SPEN_DETACH, true)

    fun setSpenDetachEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SPEN_DETACH, enabled).apply()
    }

    fun isStylusHoverWakeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_STYLUS_HOVER_WAKE, false)

    fun setStylusHoverWakeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_STYLUS_HOVER_WAKE, enabled).apply()
    }

    fun getAiWorkerUrl(context: Context): String =
        prefs(context).getString(KEY_AI_WORKER_URL, "")?.trim().orEmpty()

    fun setAiWorkerUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_AI_WORKER_URL, url.trim()).apply()
    }

    fun getAiGeminiKey(context: Context): String =
        prefs(context).getString(KEY_AI_GEMINI_KEY, "")?.trim().orEmpty()

    fun setAiGeminiKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_AI_GEMINI_KEY, key.trim()).apply()
    }

    fun isAiTtsAutoEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AI_TTS_AUTO, true)

    fun setAiTtsAutoEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AI_TTS_AUTO, enabled).apply()
    }

    fun getBeamRelayUrl(context: Context): String =
        prefs(context).getString(KEY_BEAM_RELAY_URL, "")?.trim().orEmpty()

    fun setBeamRelayUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_BEAM_RELAY_URL, url.trim()).apply()
    }

    fun isBeamAutoReceiveEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BEAM_AUTO_RECEIVE, true)

    fun setBeamAutoReceiveEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BEAM_AUTO_RECEIVE, enabled).apply()
    }

    fun getSelectedBrainTier(context: Context): String =
        prefs(context).getString(KEY_SELECTED_BRAIN_TIER, "NEON")?.trim().orEmpty().ifEmpty { "NEON" }

    fun setSelectedBrainTier(context: Context, tierName: String) {
        prefs(context).edit().putString(KEY_SELECTED_BRAIN_TIER, tierName.trim()).apply()
    }

    fun isAutoCompactEnabled(context: Context): Boolean {
        // Opt-in via the 1-tap Fit pill so sketching/diagrams are never unexpectedly resized
        return prefs(context).getBoolean(KEY_AUTO_COMPACT, false)
    }

    fun setAutoCompactEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_COMPACT, enabled).apply()
    }

    fun hasSavedEdgePeek(context: Context): Boolean =
        prefs(context).getFloat(KEY_EDGE_Y_FRAC, -1f) >= 0f

    fun isEdgePeekSnappedRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EDGE_SNAPPED_RIGHT, true)

    fun getEdgePeekYFrac(context: Context): Float =
        prefs(context).getFloat(KEY_EDGE_Y_FRAC, -1f)

    fun saveEdgePeekAnchor(context: Context, snappedRight: Boolean, yFrac: Float) {
        prefs(context).edit()
            .putBoolean(KEY_EDGE_SNAPPED_RIGHT, snappedRight)
            .putFloat(KEY_EDGE_Y_FRAC, yFrac.coerceIn(0.06f, 0.88f))
            .apply()
    }

    fun clearSavedEdgePeek(context: Context) {
        prefs(context).edit()
            .remove(KEY_EDGE_SNAPPED_RIGHT)
            .remove(KEY_EDGE_Y_FRAC)
            .apply()
    }

    fun hasAiConfigured(context: Context): Boolean =
        PersonalKeyVault.hasGatewayConfigured() ||
            getAiWorkerUrl(context).isNotBlank() ||
            getAiGeminiKey(context).isNotBlank() ||
            PersonalKeyVault.activeKeyCount() > 0 ||
            PersonalKeyVault.getPersonalWorkerUrl().isNotBlank()
}
