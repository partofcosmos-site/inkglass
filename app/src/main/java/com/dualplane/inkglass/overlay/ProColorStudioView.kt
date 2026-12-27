package com.dualplane.inkglass.overlay

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.ink.ColorVariationEngine
import kotlin.math.roundToInt

/**
 * InkGlass v14.5.0 — God-Tier Color Variation & Pro Palette Engine Studio Panel.
 *
 * Embedded cleanly inside the Studio Popover with:
 * - 1-tap Live Screen Eyedropper launcher
 * - Live HEX readout (tap to copy HEX, long-press / Paste pill to apply clipboard HEX)
 * - 1-tap Pin ★ to persistent Pinned Custom Swatches + automatic Recent Swatches tray
 * - Auto-generated 1-tap Tints, Shades, Tones, Harmonies (Complementary + Analogous),
 *   and Smart Auto-Contrast (WCAG AA readable variants with live contrast ratios)
 * - Expandable HSV/HSL fine-tuner (Hue Spectrum + Saturation + Lightness gradient bars)
 * - Optional Pro Dynamic Ink Variation toggle (pressure/velocity micro-variation)
 */
class ProColorStudioView(
    private val uiContext: Context,
    private val appContext: Context,
    private val onPickScreenRequested: () -> Unit,
    private val onColorSelected: (color: Int, recordRecent: Boolean) -> Unit,
    private val onDynamicInkToggled: (enabled: Boolean) -> Unit,
    private val onToastBanner: (title: String, subtitle: String) -> Unit
) : LinearLayout(uiContext) {

    enum class VariationTab(val label: String) {
        TINTS("Tints"),
        SHADES("Shades"),
        TONES("Tones"),
        HARMONY("Harmony"),
        CONTRAST("Contrast")
    }

    private val dp = uiContext.resources.displayMetrics.density
    private var currentColor: Int = 0xFF38BDF8.toInt()
    private var sampledBgColor: Int? = null
    private var activeTab: VariationTab = VariationTab.TINTS
    private var hsvExpanded: Boolean = false
    private var dynamicInkEnabled: Boolean = InkSettings.isDynamicInkVariationEnabled(appContext)

    private var hslH: Float = 199f
    private var hslS: Float = 0.93f
    private var hslL: Float = 0.60f

    private val hexLabel: TextView
    private val hexDot: View
    private val pinBtn: TextView
    private val dynInkBtn: TextView
    private val hsvToggleBtn: TextView
    private val tabViews = LinkedHashMap<VariationTab, TextView>()
    private val variationRow: LinearLayout
    private val hsvContainer: LinearLayout
    private val hueBar: ColorGradientBarView
    private val satBar: ColorGradientBarView
    private val lightBar: ColorGradientBarView
    private val hslReadout: TextView
    private val pinnedTrayContainer: LinearLayout
    private val pinnedTrayRow: LinearLayout
    private val recentTrayContainer: LinearLayout
    private val recentTrayRow: LinearLayout

    init {
        orientation = VERTICAL
        setPadding(0, (2 * dp).toInt(), 0, (4 * dp).toInt())

        // 1. Pro Action Header: [Eyedropper] [#HEX] [★ Pin] [HSV] [Dyn Ink]
        val headerRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
        }

        val eyedropperPill = makePill("\u2316 Pick", 0xFFBAE6FD.toInt(), 0x2938BDF8.toInt(), 0x7738BDF8.toInt()) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onPickScreenRequested()
        }
        headerRow.addView(eyedropperPill)

        // Active HEX badge (tap = copy HEX, long-press = paste HEX from clipboard)
        hexDot = View(uiContext).apply {
            layoutParams = LayoutParams((10 * dp).toInt(), (10 * dp).toInt()).apply {
                marginEnd = (5 * dp).toInt()
            }
        }
        hexLabel = TextView(uiContext).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
        }
        val hexChip = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt())
            background = ObsidianGlass.surface(dp, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, radiusDp = 12f)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = (4 * dp).toInt()
                marginEnd = (4 * dp).toInt()
            }
            addView(hexDot)
            addView(hexLabel)
            setOnClickListener {
                val hex = ColorVariationEngine.toHex(currentColor)
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("InkGlass HEX", hex))
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onToastBanner("Copied $hex", "Long-press HEX badge to paste a color")
            }
            setOnLongClickListener {
                pasteHexFromClipboard()
                true
            }
        }
        headerRow.addView(hexChip)

        pinBtn = makePill("\u2606", ObsidianGlass.TEXT_SECONDARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
            val pinned = InkSettings.togglePinnedColor(appContext, currentColor)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            refreshSwatchesAndControls()
            onToastBanner(
                if (pinned) "Pinned ${ColorVariationEngine.toHex(currentColor)}" else "Unpinned swatch",
                if (pinned) "Saved to Pinned Custom Swatches" else "Removed from Pinned tray"
            )
        }
        headerRow.addView(pinBtn)

        hsvToggleBtn = makePill("HSL", ObsidianGlass.TEXT_SECONDARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
            hsvExpanded = !hsvExpanded
            hsvContainer.visibility = if (hsvExpanded) VISIBLE else GONE
            syncHsvToggleStyle()
        }
        headerRow.addView(hsvToggleBtn)

        dynInkBtn = makePill("Dyn", ObsidianGlass.TEXT_SECONDARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
            dynamicInkEnabled = !dynamicInkEnabled
            InkSettings.setDynamicInkVariationEnabled(appContext, dynamicInkEnabled)
            onDynamicInkToggled(dynamicInkEnabled)
            syncDynInkStyle()
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onToastBanner(
                if (dynamicInkEnabled) "Dynamic Ink Variation ON" else "Dynamic Ink Variation OFF",
                if (dynamicInkEnabled) "Pressure & speed subtly enrich ink tone" else "Flat uniform ink color"
            )
        }
        headerRow.addView(dynInkBtn)

        val headerScroll = HorizontalScrollView(uiContext).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(headerRow)
        }
        addView(headerScroll)

        // 2. Auto-Generated Variation Tabs: Tints | Shades | Tones | Harmony | Contrast
        val tabRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (4 * dp).toInt())
        }
        for (tab in VariationTab.values()) {
            val tv = makePill(tab.label, ObsidianGlass.TEXT_SECONDARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
                activeTab = tab
                refreshVariationRow()
                syncTabStyles()
            }
            tabViews[tab] = tv
            tabRow.addView(tv)
        }
        val tabScroll = HorizontalScrollView(uiContext).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(tabRow)
        }
        addView(tabScroll)

        // Variation Swatch Strip
        variationRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), (3 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt())
        }
        val varScroll = HorizontalScrollView(uiContext).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(variationRow)
        }
        addView(varScroll)

        // 3. Expandable HSL/HSV + Paste HEX Fine-Tuner
        hsvContainer = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            visibility = GONE
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt())
            background = ObsidianGlass.surface(dp, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, radiusDp = 12f)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (6 * dp).toInt()
            }
        }

        hslReadout = TextView(uiContext).apply {
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
        }
        val pasteHexBtn = makePill("Paste #HEX", 0xFFBAE6FD.toInt(), 0x1F38BDF8.toInt(), 0x4438BDF8.toInt()) {
            pasteHexFromClipboard()
        }
        val hslTopRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), (4 * dp).toInt())
            addView(hslReadout, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(pasteHexBtn)
        }
        hsvContainer.addView(hslTopRow)

        hueBar = ColorGradientBarView(uiContext, ColorGradientBarView.Mode.HUE) { frac ->
            hslH = (frac * 360f).coerceIn(0f, 359.9f)
            applyHslChange()
        }
        satBar = ColorGradientBarView(uiContext, ColorGradientBarView.Mode.SATURATION) { frac ->
            hslS = frac.coerceIn(0f, 1f)
            applyHslChange()
        }
        lightBar = ColorGradientBarView(uiContext, ColorGradientBarView.Mode.LIGHTNESS) { frac ->
            hslL = frac.coerceIn(0.03f, 0.97f)
            applyHslChange()
        }
        hsvContainer.addView(makeBarRow("H", hueBar))
        hsvContainer.addView(makeBarRow("S", satBar))
        hsvContainer.addView(makeBarRow("L", lightBar))
        addView(hsvContainer)

        // 4. Persistent Pinned Custom Swatches Tray
        pinnedTrayRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pinnedTrayContainer = makeTrayRow("PIN", pinnedTrayRow)
        addView(pinnedTrayContainer)

        // 5. Persistent Recent Swatches Tray
        recentTrayRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        recentTrayContainer = makeTrayRow("REC", recentTrayRow)
        addView(recentTrayContainer)

        syncDynInkStyle()
        syncHsvToggleStyle()
        syncTabStyles()
    }

    fun syncState(activeColor: Int, bgSample: Int? = sampledBgColor) {
        currentColor = ColorVariationEngine.opaque(activeColor)
        sampledBgColor = bgSample
        val hsl = ColorVariationEngine.rgbToHsl(currentColor)
        if (hsl.s > 0.02f) hslH = hsl.h
        hslS = hsl.s
        hslL = hsl.l
        dynamicInkEnabled = InkSettings.isDynamicInkVariationEnabled(appContext)
        refreshSwatchesAndControls()
    }

    private fun applyHslChange() {
        val newColor = ColorVariationEngine.hslToRgb(hslH, hslS, hslL)
        currentColor = newColor
        updateGradientBars()
        updateHexAndPin()
        refreshVariationRow()
        onColorSelected(newColor, false)
    }

    private fun pasteHexFromClipboard() {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val txt = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(appContext)?.toString().orEmpty()
        val parsed = ColorVariationEngine.parseHex(txt)
        if (parsed != null) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            syncState(parsed, sampledBgColor)
            onColorSelected(parsed, true)
            onToastBanner("Applied ${ColorVariationEngine.toHex(parsed)}", "Pasted from clipboard")
        } else {
            onToastBanner("No valid #HEX", "Copy a color like #38BDF8 first")
        }
    }

    private fun refreshSwatchesAndControls() {
        updateHexAndPin()
        updateGradientBars()
        syncDynInkStyle()
        refreshVariationRow()
        refreshPersistentTrays()
    }

    private fun updateHexAndPin() {
        hexLabel.text = ColorVariationEngine.toHex(currentColor)
        hexDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(currentColor)
            setStroke((1 * dp).toInt(), 0x66FFFFFF)
        }
        val pinned = InkSettings.isPinnedColor(appContext, currentColor)
        pinBtn.text = if (pinned) "\u2605" else "\u2606"
        pinBtn.setTextColor(if (pinned) 0xFFFACC15.toInt() else ObsidianGlass.TEXT_SECONDARY)
        (pinBtn.background as? GradientDrawable)?.apply {
            setColor(if (pinned) 0x29FACC15.toInt() else ObsidianGlass.BG_SURFACE)
            setStroke((1 * dp).toInt(), if (pinned) 0x77FACC15.toInt() else ObsidianGlass.BORDER_SUBTLE)
        }
    }

    private fun updateGradientBars() {
        hueBar.setHsl(hslH, hslS, hslL)
        satBar.setHsl(hslH, hslS, hslL)
        lightBar.setHsl(hslH, hslS, hslL)
        hslReadout.text = "H ${hslH.roundToInt()}\u00B0  S ${(hslS * 100f).roundToInt()}%  L ${(hslL * 100f).roundToInt()}%"
    }

    private fun syncDynInkStyle() {
        dynInkBtn.text = if (dynamicInkEnabled) "Dyn: ON" else "Dyn"
        dynInkBtn.setTextColor(if (dynamicInkEnabled) 0xFF6EE7B7.toInt() else ObsidianGlass.TEXT_SECONDARY)
        (dynInkBtn.background as? GradientDrawable)?.apply {
            setColor(if (dynamicInkEnabled) 0x2434D399.toInt() else ObsidianGlass.BG_SURFACE)
            setStroke((1 * dp).toInt(), if (dynamicInkEnabled) 0x7734D399.toInt() else ObsidianGlass.BORDER_SUBTLE)
        }
    }

    private fun syncHsvToggleStyle() {
        hsvToggleBtn.setTextColor(if (hsvExpanded) 0xFFBAE6FD.toInt() else ObsidianGlass.TEXT_SECONDARY)
        (hsvToggleBtn.background as? GradientDrawable)?.apply {
            setColor(if (hsvExpanded) 0x2638BDF8.toInt() else ObsidianGlass.BG_SURFACE)
            setStroke((1 * dp).toInt(), if (hsvExpanded) 0x7738BDF8.toInt() else ObsidianGlass.BORDER_SUBTLE)
        }
    }

    private fun syncTabStyles() {
        for ((tab, tv) in tabViews) {
            val active = (tab == activeTab)
            tv.setTextColor(if (active) ObsidianGlass.TEXT_PRIMARY else ObsidianGlass.TEXT_MUTED)
            (tv.background as? GradientDrawable)?.apply {
                setColor(if (active) ObsidianGlass.BG_ELEVATED else ObsidianGlass.BG_SURFACE)
                setStroke((1 * dp).toInt(), if (active) ObsidianGlass.BORDER_SPECULAR else ObsidianGlass.BORDER_SUBTLE)
            }
        }
    }

    private fun refreshVariationRow() {
        variationRow.removeAllViews()
        val vars = ColorVariationEngine.generateVariations(currentColor, sampledBgColor)
        if (activeTab == VariationTab.CONTRAST) {
            for (cv in vars.contrastVariants) {
                val pill = LinearLayout(uiContext).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt())
                    background = ObsidianGlass.surface(dp, cv.background, 0x44FFFFFF, radiusDp = 12f)
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = (5 * dp).toInt()
                    }
                    val dot = View(uiContext).apply {
                        layoutParams = LayoutParams((12 * dp).toInt(), (12 * dp).toInt()).apply {
                            marginEnd = (5 * dp).toInt()
                        }
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(cv.color)
                            setStroke((1 * dp).toInt(), 0x88FFFFFF.toInt())
                        }
                    }
                    val lbl = TextView(uiContext).apply {
                        text = "${cv.label} ${String.format("%.1f", cv.ratio)}:1"
                        textSize = 9.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(cv.color)
                    }
                    addView(dot)
                    addView(lbl)
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onColorSelected(cv.color, true)
                    }
                }
                variationRow.addView(pill)
            }
            return
        }

        val colors: List<Int> = when (activeTab) {
            VariationTab.TINTS -> vars.tints
            VariationTab.SHADES -> vars.shades
            VariationTab.TONES -> vars.tones
            VariationTab.HARMONY -> vars.complementary + vars.analogous
            VariationTab.CONTRAST -> emptyList()
        }
        for (c in colors) {
            variationRow.addView(makeSwatchCircle(c, sizeDp = 22f, isPinnedTray = false))
        }
    }

    private fun refreshPersistentTrays() {
        val pinned = InkSettings.getPinnedColors(appContext)
        pinnedTrayRow.removeAllViews()
        pinnedTrayContainer.visibility = if (pinned.isEmpty()) GONE else VISIBLE
        for (c in pinned) {
            pinnedTrayRow.addView(makeSwatchCircle(c, sizeDp = 20f, isPinnedTray = true))
        }

        val recent = InkSettings.getRecentColors(appContext)
        recentTrayRow.removeAllViews()
        recentTrayContainer.visibility = if (recent.isEmpty()) GONE else VISIBLE
        for (c in recent) {
            recentTrayRow.addView(makeSwatchCircle(c, sizeDp = 20f, isPinnedTray = false))
        }
    }

    private fun makeSwatchCircle(color: Int, sizeDp: Float, isPinnedTray: Boolean): View {
        val selected = ColorVariationEngine.opaque(color) == currentColor
        return View(uiContext).apply {
            val sz = (sizeDp * dp).toInt()
            layoutParams = LayoutParams(sz, sz).apply {
                marginEnd = (5 * dp).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(
                    ((if (selected) 2.2f else 1f) * dp).toInt().coerceAtLeast(1),
                    if (selected) Color.WHITE else 0x55FFFFFF
                )
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onColorSelected(color, true)
            }
            if (isPinnedTray) {
                setOnLongClickListener {
                    InkSettings.togglePinnedColor(appContext, color)
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    refreshSwatchesAndControls()
                    onToastBanner("Unpinned ${ColorVariationEngine.toHex(color)}", "Removed from Pinned tray")
                    true
                }
            }
        }
    }

    private fun makeTrayRow(label: String, innerRow: LinearLayout): LinearLayout {
        return LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (2 * dp).toInt(), 0, (3 * dp).toInt())
            addView(TextView(uiContext).apply {
                text = label
                textSize = 8.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(ObsidianGlass.TEXT_MUTED)
                layoutParams = LayoutParams((28 * dp).toInt(), LayoutParams.WRAP_CONTENT)
            })
            val sv = HorizontalScrollView(uiContext).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = OVER_SCROLL_NEVER
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                addView(innerRow)
            }
            addView(sv)
        }
    }

    private fun makeBarRow(label: String, bar: ColorGradientBarView): LinearLayout {
        return LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt())
            addView(TextView(uiContext).apply {
                text = label
                textSize = 9.5f
                typeface = Typeface.MONOSPACE
                setTextColor(ObsidianGlass.TEXT_SECONDARY)
                layoutParams = LayoutParams((16 * dp).toInt(), LayoutParams.WRAP_CONTENT)
            })
            addView(bar, LayoutParams(0, (22 * dp).toInt(), 1f))
        }
    }

    private fun makePill(
        label: String,
        textColor: Int,
        bgColor: Int,
        strokeColor: Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(uiContext).apply {
            text = label
            textSize = 9.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(textColor)
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            background = ObsidianGlass.surface(dp, bgColor, strokeColor, radiusDp = 12f)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (4 * dp).toInt()
            }
            setOnClickListener { onClick() }
        }
    }
}

/**
 * Interactive 60-120Hz Gradient Slider for Hue (0..360°), Saturation (0..1), and Lightness (0..1).
 */
class ColorGradientBarView(
    context: Context,
    private val mode: Mode,
    private val onFractionChanged: (Float) -> Unit
) : View(context) {

    enum class Mode { HUE, SATURATION, LIGHTNESS }

    private val dp = resources.displayMetrics.density
    private var h = 199f
    private var s = 0.9f
    private var l = 0.6f
    private val trackRect = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
        color = 0x33FFFFFF
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
        color = Color.WHITE
    }

    fun setHsl(hue: Float, sat: Float, light: Float) {
        h = hue
        s = sat
        l = light
        invalidate()
    }

    private fun currentFraction(): Float = when (mode) {
        Mode.HUE -> (h / 360f).coerceIn(0f, 1f)
        Mode.SATURATION -> s.coerceIn(0f, 1f)
        Mode.LIGHTNESS -> l.coerceIn(0f, 1f)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pad = 8f * dp
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val frac = ((event.x - pad) / usable).coerceIn(0f, 1f)
                onFractionChanged(frac)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 8f * dp
        val trackH = 8f * dp
        val cy = height * 0.5f
        val left = pad
        val right = (width - pad).coerceAtLeast(left + 1f)
        trackRect.set(left, cy - trackH * 0.5f, right, cy + trackH * 0.5f)

        val colors = when (mode) {
            Mode.HUE -> intArrayOf(
                0xFFFF0000.toInt(),
                0xFFFFFF00.toInt(),
                0xFF00FF00.toInt(),
                0xFF00FFFF.toInt(),
                0xFF0000FF.toInt(),
                0xFFFF00FF.toInt(),
                0xFFFF0000.toInt()
            )
            Mode.SATURATION -> intArrayOf(
                ColorVariationEngine.hslToRgb(h, 0f, l),
                ColorVariationEngine.hslToRgb(h, 1f, l)
            )
            Mode.LIGHTNESS -> intArrayOf(
                0xFF000000.toInt(),
                ColorVariationEngine.hslToRgb(h, s, 0.5f),
                0xFFFFFFFF.toInt()
            )
        }
        trackPaint.shader = LinearGradient(left, cy, right, cy, colors, null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(trackRect, trackH * 0.5f, trackH * 0.5f, trackPaint)
        canvas.drawRoundRect(trackRect, trackH * 0.5f, trackH * 0.5f, borderPaint)

        val tx = left + (right - left) * currentFraction()
        thumbFillPaint.color = ColorVariationEngine.hslToRgb(h, s, l)
        canvas.drawCircle(tx, cy, 7.2f * dp, thumbFillPaint)
        canvas.drawCircle(tx, cy, 7.2f * dp, thumbRingPaint)
    }
}
