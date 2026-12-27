package com.dualplane.inkglass

import android.content.Context
import org.robolectric.RuntimeEnvironment
import com.dualplane.inkglass.overlay.AirCommandSuppressor
import com.dualplane.inkglass.overlay.SpenGestureEngine
import com.dualplane.inkglass.overlay.SpenGestureEngine.Action
import com.dualplane.inkglass.overlay.SpenGestureEngine.ModeSwitchGesture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InkGlassV1472Test {

    private lateinit var ctx: Context
    private var fakeSettingValue = 1
    private var nativeWriteAllowed = true
    private var shizukuWriteAllowed = true
    private var shizukuWriteCalls = 0

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        InkSettings.setSuppressAirCommandEnabled(ctx, true)
        InkSettings.clearSavedAirCommandPrev(ctx)
        fakeSettingValue = 1
        nativeWriteAllowed = true
        shizukuWriteAllowed = true
        shizukuWriteCalls = 0
        AirCommandSuppressor.runAsync = false
        AirCommandSuppressor.backend = object : AirCommandSuppressor.Backend {
            override fun readInt(context: Context): Int = fakeSettingValue
            override fun writeNative(context: Context, value: Int): Boolean {
                if (!nativeWriteAllowed) return false
                fakeSettingValue = value
                return true
            }
            override fun writeViaShizuku(value: Int): Boolean {
                shizukuWriteCalls++
                if (!shizukuWriteAllowed) return false
                fakeSettingValue = value
                return true
            }
        }
    }

    @After
    fun tearDown() {
        AirCommandSuppressor.runAsync = true
    }

    @Test
    fun suppressAndRestore_nativeFastPath_toggles1To0AndBackTo1() {
        assertTrue(InkSettings.isSuppressAirCommandEnabled(ctx))
        assertEquals(1, fakeSettingValue)

        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(0, fakeSettingValue)
        assertTrue(AirCommandSuppressor.isCurrentlySuppressed(ctx))
        assertEquals(0, shizukuWriteCalls)

        // Idempotent second suppress does not overwrite saved previous value
        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(0, fakeSettingValue)
        assertEquals(1, InkSettings.getSavedAirCommandPrev(ctx))

        // Restore brings air_cmd_with_pen_button cleanly back to 1
        AirCommandSuppressor.restoreIfSuppressed(ctx)
        assertEquals(1, fakeSettingValue)
        assertFalse(AirCommandSuppressor.isCurrentlySuppressed(ctx))
    }

    @Test
    fun suppressFallsBackToShizukuWhenNativeSettingsSystemBlocked() {
        nativeWriteAllowed = false
        shizukuWriteAllowed = true

        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(0, fakeSettingValue)
        assertEquals(1, shizukuWriteCalls)
        assertTrue(AirCommandSuppressor.isCurrentlySuppressed(ctx))

        AirCommandSuppressor.restoreIfSuppressed(ctx)
        assertEquals(1, fakeSettingValue)
        assertEquals(2, shizukuWriteCalls)
        assertFalse(AirCommandSuppressor.isCurrentlySuppressed(ctx))
    }

    @Test
    fun skipWhenAlreadyZeroOrNonSamsungDevice() {
        fakeSettingValue = 0
        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(0, fakeSettingValue)
        assertFalse(AirCommandSuppressor.isCurrentlySuppressed(ctx))

        fakeSettingValue = -1
        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(-1, fakeSettingValue)
        assertFalse(AirCommandSuppressor.isCurrentlySuppressed(ctx))
    }

    @Test
    fun crashRecoveryRestoresOrphanedSettingWhenOverlayInactive() {
        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(0, fakeSettingValue)

        // Simulate process restart with overlay inactive -> MUST restore to 1
        AirCommandSuppressor.recoverIfOrphaned(ctx, overlayActive = false)
        assertEquals(1, fakeSettingValue)
        assertFalse(AirCommandSuppressor.isCurrentlySuppressed(ctx))
    }

    @Test
    fun toggleOffRestoresImmediately() {
        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(0, fakeSettingValue)

        InkSettings.setSuppressAirCommandEnabled(ctx, false)
        AirCommandSuppressor.suppressIfEnabled(ctx, hasHardwareStylus = true)
        assertEquals(1, fakeSettingValue)
        assertFalse(AirCommandSuppressor.isCurrentlySuppressed(ctx))
    }

    @Test
    fun hoverDoubleClickWithAirCmdSuppressedNeverYieldsOnSingleClickAndTogglesOnPress2() {
        val eng = SpenGestureEngine()
        // When Air Command is suppressed, nativeCoexistence=false
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.SMART_HYBRID, false))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1090L, ModeSwitchGesture.SMART_HYBRID, false))
        assertFalse(eng.hasPendingSingleHoverClick())
        assertEquals(Action.TOGGLE_MODE, eng.onHoverButtonState(true, 1380L, ModeSwitchGesture.SMART_HYBRID, false))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1450L, ModeSwitchGesture.SMART_HYBRID, false))
    }
}
