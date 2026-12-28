package com.dualplane.inkglass

import com.dualplane.inkglass.overlay.ShizukuSpenEvdevMonitor
import com.dualplane.inkglass.overlay.SpenGestureEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for InkGlass v14.7.3 ShizukuSpenEvdevMonitor:
 * - Auto-discovery of Samsung `sec_e-pen` (`/dev/input/event7`) from `getevent -pl`
 * - Hover double-click detection in BOTH Writing & Standby modes via kernel evdev stream
 * - Tip-touching (erase/draw) rejection, timeout rejection, cooldown dedup, and repeated toggles
 */
class InkGlassV1473Test {

    @Test
    fun `discoverStylusEventDevice finds Samsung sec_e-pen on event7`() {
        val sample = """
            add device 1: /dev/input/event5
              name:     "sec_touchscreen"
              events:
                KEY (0001): BTN_TOUCH             BTN_TOOL_FINGER
            add device 2: /dev/input/event7
              name:     "sec_e-pen"
              events:
                KEY (0001): KEY_HOMEPAGE          00fd                  BTN_DIGI              BTN_TOOL_RUBBER
                            BTN_TOUCH             BTN_STYLUS
                ABS (0003): ABS_X                 : value 4669, min 0, max 16622
            add device 3: /dev/input/event9
              name:     "gpio_keys"
              events:
                KEY (0001): KEY_VOLUMEUP          KEY_VOLUMEDOWN
        """.trimIndent()

        val found = ShizukuSpenEvdevMonitor.discoverStylusEventDevice(sample)
        assertNotNull(found)
        assertEquals("/dev/input/event7", found!!.path)
        assertEquals("sec_e-pen", found.name)
    }

    @Test
    fun `discoverStylusEventDevice returns null on non-stylus phone`() {
        val sample = """
            add device 1: /dev/input/event2
              name:     "sec_touchscreen"
              events:
                KEY (0001): BTN_TOUCH             BTN_TOOL_FINGER
        """.trimIndent()
        assertNull(ShizukuSpenEvdevMonitor.discoverStylusEventDevice(sample))
    }

    @Test
    fun `evdev state machine toggles repeatedly across Writing and Standby cycles`() {
        val sm = ShizukuSpenEvdevMonitor.EvdevSpenStateMachine()
        val profile = SpenGestureEngine.ModeSwitchGesture.HYBRID_HOVER_OR_CLICK_TAP

        // Enter hover
        assertFalse(sm.onLine("EV_KEY       BTN_DIGI             DOWN", 1000L, profile))
        assertTrue(sm.inHover)

        // Cycle 1: Writing -> Standby (double-click within 600ms)
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 1100L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 1150L, profile))
        assertTrue(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 1320L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 1370L, profile))

        // Immediate bounce within 650ms cooldown is ignored
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 1500L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 1540L, profile))

        // Cycle 2: Standby -> Writing (after cooldown)
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 2200L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 2250L, profile))
        assertTrue(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 2480L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 2520L, profile))

        // Cycle 3: Writing -> Standby again
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 3400L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 3440L, profile))
        assertTrue(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 3620L, profile))
    }

    @Test
    fun `evdev state machine rejects barrel clicks while tip is touching screen`() {
        val sm = ShizukuSpenEvdevMonitor.EvdevSpenStateMachine()
        val profile = SpenGestureEngine.ModeSwitchGesture.HOVER_DOUBLE_CLICK

        sm.onLine("EV_KEY       BTN_DIGI             DOWN", 1000L, profile)
        sm.onLine("EV_KEY       BTN_TOUCH            DOWN", 1050L, profile)
        assertTrue(sm.tipTouching)

        // Barrel clicks while drawing/erasing must NEVER trigger mode switch
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 1100L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 1150L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 1250L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 1300L, profile))
    }

    @Test
    fun `evdev state machine rejects clicks spaced beyond 600ms window and respects OFF`() {
        val sm = ShizukuSpenEvdevMonitor.EvdevSpenStateMachine()
        val profile = SpenGestureEngine.ModeSwitchGesture.HOVER_DOUBLE_CLICK

        sm.onLine("EV_KEY       BTN_DIGI             DOWN", 1000L, profile)
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 1100L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 1150L, profile))
        // 750ms later (> 600ms) -> treated as new click #1, not double-click
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 1850L, profile))
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           UP", 1900L, profile))

        // OFF profile never triggers
        assertFalse(sm.onLine("EV_KEY       BTN_STYLUS           DOWN", 2050L, SpenGestureEngine.ModeSwitchGesture.OFF))
    }
}
