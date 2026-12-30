package com.dualplane.inkglass

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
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
    private const val KEY_BEAM_LAST_LOADED_ID = "beam_last_loaded_id"
    private const val KEY_SELECTED_BRAIN_TIER = "selected_brain_tier"
    private const val KEY_AUTO_COMPACT = "auto_compact_enabled"
    private const val KEY_CAP_PEN_MODE = "capacitive_pen_mode_enabled"
    private const val KEY_CAP_OFFSET_X_DP = "capacitive_offset_x_dp"
    private const val KEY_CAP_OFFSET_Y_DP = "capacitive_offset_y_dp"
    private const val KEY_CAP_PALM_MAX_MAJOR_PX = "capacitive_palm_max_major_px"
    private const val KEY_DOCK_WIDTH_DP = "dock_width_dp"
    private const val KEY_DOCK_SCALE = "dock_scale"
    private const val KEY_SCRIBBLE_ERASE = "scribble_to_erase_v143"
    private const val KEY_SPEN_BTN_ERASER = "spen_button_eraser_enabled"
    private const val KEY_RECENT_COLORS = "pro_recent_colors_v145"
    private const val KEY_PINNED_COLORS = "pro_pinned_colors_v145"
    private const val KEY_DYNAMIC_INK_VARIATION = "pro_dynamic_ink_variation_v145"
    private const val KEY_AI_SHEET_X_FRAC = "ai_sheet_x_frac_v1451"
    private const val KEY_AI_SHEET_Y_FRAC = "ai_sheet_y_frac_v1451"
    private const val KEY_SPEN_SWITCH_GESTURE = "spen_switch_gesture_v146"
    private const val KEY_NATIVE_SPEN_COEXISTENCE = "native_spen_coexistence_v146"
    private const val KEY_SUPPRESS_AIR_CMD = "suppress_air_cmd_active_v1472"
    private const val KEY_AIR_CMD_SAVED_PREV = "air_cmd_saved_prev_v1472"

    fun isUserUnlocked(context: Context): Boolean {
        val um = context.applicationContext.getSystemService(Context.USER_SERVICE) as? UserManager
        return um?.isUserUnlocked ?: true
    }

    private fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext
        if (!isUserUnlocked(appCtx)) {
            return appCtx.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
        return appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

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
        prefs(context).getBoolean(KEY_BEAM_AUTO_RECEIVE, false)

    fun getLastLoadedBeamId(context: Context): String =
        prefs(context).getString(KEY_BEAM_LAST_LOADED_ID, "")?.trim().orEmpty()

    fun setLastLoadedBeamId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_BEAM_LAST_LOADED_ID, id.trim()).apply()
    }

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

    fun isCapacitivePenModeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CAP_PEN_MODE, false)

    fun setCapacitivePenModeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CAP_PEN_MODE, enabled).apply()
    }

    fun getCapacitiveOffsetXdp(context: Context): Float =
        prefs(context).getFloat(KEY_CAP_OFFSET_X_DP, 0f).coerceIn(-16f, 16f)

    fun setCapacitiveOffsetXdp(context: Context, offsetDp: Float) {
        prefs(context).edit().putFloat(KEY_CAP_OFFSET_X_DP, offsetDp.coerceIn(-16f, 16f)).apply()
    }

    fun getCapacitiveOffsetYdp(context: Context): Float =
        prefs(context).getFloat(KEY_CAP_OFFSET_Y_DP, -6f).coerceIn(-24f, 16f)

    fun setCapacitiveOffsetYdp(context: Context, offsetDp: Float) {
        prefs(context).edit().putFloat(KEY_CAP_OFFSET_Y_DP, offsetDp.coerceIn(-24f, 16f)).apply()
    }

    fun getCapacitivePalmMaxMajorPx(context: Context): Float =
        prefs(context).getFloat(KEY_CAP_PALM_MAX_MAJOR_PX, 52f).coerceIn(24f, 120f)

    fun setCapacitivePalmMaxMajorPx(context: Context, maxMajorPx: Float) {
        prefs(context).edit().putFloat(KEY_CAP_PALM_MAX_MAJOR_PX, maxMajorPx.coerceIn(24f, 120f)).apply()
    }

    fun resetCapacitivePenCalibration(context: Context) {
        prefs(context).edit()
            .putFloat(KEY_CAP_OFFSET_X_DP, 0f)
            .putFloat(KEY_CAP_OFFSET_Y_DP, -6f)
            .putFloat(KEY_CAP_PALM_MAX_MAJOR_PX, 52f)
            .apply()
    }

    fun getDockWidthDp(context: Context): Float =
        prefs(context).getFloat(KEY_DOCK_WIDTH_DP, 0f)

    fun setDockWidthDp(context: Context, widthDp: Float) {
        val v = if (widthDp <= 0f) 0f else widthDp.coerceIn(190f, 1200f)
        prefs(context).edit().putFloat(KEY_DOCK_WIDTH_DP, v).apply()
    }

    fun getDockScale(context: Context): Float =
        prefs(context).getFloat(KEY_DOCK_SCALE, 1.0f).coerceIn(0.75f, 1.40f)

    fun setDockScale(context: Context, scale: Float) {
        prefs(context).edit().putFloat(KEY_DOCK_SCALE, scale.coerceIn(0.75f, 1.40f)).apply()
    }

    fun resetDockSize(context: Context) {
        prefs(context).edit()
            .remove(KEY_DOCK_WIDTH_DP)
            .remove(KEY_DOCK_SCALE)
            .apply()
    }


    fun isScribbleToEraseEnabled(context: Context, hasHardwareStylus: Boolean): Boolean = false

    fun setScribbleToEraseEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SCRIBBLE_ERASE, false).apply()
    }

    fun isSpenButtonEraserEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SPEN_BTN_ERASER, true)

    fun setSpenButtonEraserEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SPEN_BTN_ERASER, enabled).apply()
    }

    fun getSpenSwitchGesture(context: Context): com.dualplane.inkglass.overlay.SpenGestureEngine.ModeSwitchGesture =
        com.dualplane.inkglass.overlay.SpenGestureEngine.ModeSwitchGesture.fromId(
            prefs(context).getString(KEY_SPEN_SWITCH_GESTURE, "SMART_HYBRID")
        )

    fun setSpenSwitchGesture(context: Context, gesture: com.dualplane.inkglass.overlay.SpenGestureEngine.ModeSwitchGesture) {
        prefs(context).edit().putString(KEY_SPEN_SWITCH_GESTURE, gesture.id).apply()
    }

    fun isNativeSpenCoexistenceEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NATIVE_SPEN_COEXISTENCE, true)

    fun setNativeSpenCoexistenceEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NATIVE_SPEN_COEXISTENCE, enabled).apply()
    }

    fun isSuppressAirCommandEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SUPPRESS_AIR_CMD, true)

    fun setSuppressAirCommandEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SUPPRESS_AIR_CMD, enabled).apply()
    }

    fun getSavedAirCommandPrev(context: Context): Int =
        prefs(context).getInt(KEY_AIR_CMD_SAVED_PREV, -1)

    fun setSavedAirCommandPrev(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_AIR_CMD_SAVED_PREV, value).commit()
    }

    fun clearSavedAirCommandPrev(context: Context) {
        prefs(context).edit().remove(KEY_AIR_CMD_SAVED_PREV).commit()
    }

    private fun parseColorList(raw: String?): MutableList<Int> {
        if (raw.isNullOrBlank()) return ArrayList()
        val out = ArrayList<Int>()
        for (tok in raw.split(',')) {
            val c = com.dualplane.inkglass.ink.ColorVariationEngine.parseHex(tok)
            if (c != null && c !in out) out.add(c)
        }
        return out
    }

    private fun serializeColorList(colors: List<Int>): String =
        colors.joinToString(",") { com.dualplane.inkglass.ink.ColorVariationEngine.toHex(it) }

    fun getRecentColors(context: Context): List<Int> =
        parseColorList(prefs(context).getString(KEY_RECENT_COLORS, null))

    fun pushRecentColor(context: Context, color: Int, maxItems: Int = 10) {
        val opaque = com.dualplane.inkglass.ink.ColorVariationEngine.opaque(color)
        val list = parseColorList(prefs(context).getString(KEY_RECENT_COLORS, null))
        list.remove(opaque)
        list.add(0, opaque)
        while (list.size > maxItems) list.removeAt(list.lastIndex)
        prefs(context).edit().putString(KEY_RECENT_COLORS, serializeColorList(list)).apply()
    }

    fun getPinnedColors(context: Context): List<Int> =
        parseColorList(prefs(context).getString(KEY_PINNED_COLORS, null))

    fun isPinnedColor(context: Context, color: Int): Boolean {
        val opaque = com.dualplane.inkglass.ink.ColorVariationEngine.opaque(color)
        return opaque in getPinnedColors(context)
    }

    fun togglePinnedColor(context: Context, color: Int, maxItems: Int = 12): Boolean {
        val opaque = com.dualplane.inkglass.ink.ColorVariationEngine.opaque(color)
        val list = parseColorList(prefs(context).getString(KEY_PINNED_COLORS, null))
        val added = if (opaque in list) {
            list.remove(opaque)
            false
        } else {
            list.add(0, opaque)
            while (list.size > maxItems) list.removeAt(list.lastIndex)
            true
        }
        prefs(context).edit().putString(KEY_PINNED_COLORS, serializeColorList(list)).apply()
        return added
    }

    fun isDynamicInkVariationEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DYNAMIC_INK_VARIATION, false)

    fun setDynamicInkVariationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DYNAMIC_INK_VARIATION, enabled).apply()
    }


    fun hasSavedAiSheetPosition(context: Context): Boolean =
        prefs(context).getFloat(KEY_AI_SHEET_X_FRAC, -1f) >= 0f &&
            prefs(context).getFloat(KEY_AI_SHEET_Y_FRAC, -1f) >= 0f

    fun getAiSheetXFrac(context: Context): Float =
        prefs(context).getFloat(KEY_AI_SHEET_X_FRAC, -1f)

    fun getAiSheetYFrac(context: Context): Float =
        prefs(context).getFloat(KEY_AI_SHEET_Y_FRAC, -1f)

    fun saveAiSheetPosition(context: Context, xFrac: Float, yFrac: Float) {
        prefs(context).edit()
            .putFloat(KEY_AI_SHEET_X_FRAC, xFrac.coerceIn(0f, 1f))
            .putFloat(KEY_AI_SHEET_Y_FRAC, yFrac.coerceIn(0f, 1f))
            .apply()
    }

    fun hasAiConfigured(context: Context): Boolean =
        PersonalKeyVault.hasGatewayConfigured() ||
            getAiWorkerUrl(context).isNotBlank() ||
            getAiGeminiKey(context).isNotBlank() ||
            PersonalKeyVault.activeKeyCount() > 0 ||
            PersonalKeyVault.getPersonalWorkerUrl().isNotBlank()
}
