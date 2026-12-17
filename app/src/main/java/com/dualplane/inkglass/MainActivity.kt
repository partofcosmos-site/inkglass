package com.dualplane.inkglass

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.InputDevice
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualplane.inkglass.ai.PersonalKeyVault
import com.dualplane.inkglass.overlay.InkAccessibilityService
import com.dualplane.inkglass.overlay.InkOverlayService
import com.dualplane.inkglass.overlay.ObsidianGlass

/**
 * InkGlass v8.0.0 - Obsidian Glass Control Center.
 * Zero-clutter OLED control deck with live tri-state Accessibility binding,
 * 1-tap full-screen / glass-pad launch, hardware wake triggers, and private AI vault status.
 */
class MainActivity : Activity() {

    private lateinit var statusBadge: TextView
    private lateinit var overlayPill: TextView
    private lateinit var a11yPill: TextView

    private var accessibilityManager: AccessibilityManager? = null
    private val a11yStateListener = AccessibilityManager.AccessibilityStateChangeListener {
        runOnUiThread { refreshStatus() }
    }
    private val bindListener: () -> Unit = {
        runOnUiThread { refreshStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val canLaunch = Settings.canDrawOverlays(this) || InkAccessibilityService.instance != null
        if (intent?.getBooleanExtra("auto_launch", false) == true && canLaunch) {
            val glassPad = intent.getBooleanExtra("glass_pad", false)
            launchOverlay(glassPad)
            finish()
            return
        }

        window.statusBarColor = ObsidianGlass.BG_DEEP
        window.navigationBarColor = ObsidianGlass.BG_DEEP

        accessibilityManager = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager

        val dp = resources.displayMetrics.density
        val scroll = ScrollView(this).apply {
            setBackgroundColor(ObsidianGlass.BG_DEEP)
            isVerticalScrollBarEnabled = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (40 * dp).toInt(), (20 * dp).toInt(), (36 * dp).toInt())
        }

        val deviceHasStylus = hasHardwareStylus()
        val deviceTag = "${Build.MODEL} · ${if (deviceHasStylus) "S Pen Ready" else "120Hz Touch"} · v8.0"
        root.addView(TextView(this).apply {
            text = deviceTag
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ObsidianGlass.ACCENT_ICE)
            background = ObsidianGlass.surface(
                dp = dp,
                fill = 0x1A38BDF8,
                border = 0x4438BDF8,
                radiusDp = 999f,
                strokeDp = 1f
            )
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * dp).toInt() }
        })

        root.addView(TextView(this).apply {
            text = "InkGlass"
            textSize = 32f
            letterSpacing = -0.02f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
        })

        root.addView(TextView(this).apply {
            text = "Continuous screen ink, STEM Zoom-Box, lasso & instant on-screen AI."
            textSize = 13.5f
            setTextColor(ObsidianGlass.TEXT_MUTED)
            setPadding(0, (4 * dp).toInt(), 0, (20 * dp).toInt())
        })

        root.addView(makeActionButton(
            title = "Launch Full-Screen Ink",
            subtitle = "Write over any app, PDF, or video with 1-tap passthrough",
            bgHex = ObsidianGlass.ACCENT_ICE,
            strokeHex = 0x55FFFFFF,
            titleColor = ObsidianGlass.BG_DEEP,
            subColor = 0xCC0B0D12.toInt(),
            dp = dp
        ) { launchOverlay(glassPad = false) })

        root.addView(makeActionButton(
            title = "Launch Floating Glass Pad",
            subtitle = "Resizable frosted scratchpad with magnetic edge orb",
            bgHex = ObsidianGlass.BG_SURFACE,
            strokeHex = ObsidianGlass.BORDER_SUBTLE,
            titleColor = ObsidianGlass.TEXT_PRIMARY,
            subColor = ObsidianGlass.TEXT_MUTED,
            dp = dp
        ) { launchOverlay(glassPad = true) })

        val statusCard = makeSectionCard(dp, topMarginDp = 4f, bottomMarginDp = 14f)
        statusCard.addView(makeSectionLabel("SYSTEM READINESS", dp))

        statusBadge = TextView(this).apply {
            textSize = 13f
            setLineSpacing(3f, 1.0f)
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
        }
        statusCard.addView(statusBadge)

        val pillsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (12 * dp).toInt(), 0, 0)
        }
        overlayPill = makeStatusPill(dp) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        a11yPill = makeStatusPill(dp) {
            openAccessibilitySettings()
        }
        pillsRow.addView(overlayPill)
        pillsRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams((10 * dp).toInt(), 1) })
        pillsRow.addView(a11yPill)
        statusCard.addView(pillsRow)
        root.addView(statusCard)

        val trigCard = makeSectionCard(dp, topMarginDp = 0f, bottomMarginDp = 14f)
        trigCard.addView(makeSectionLabel("HARDWARE WAKE", dp))
        trigCard.addView(TextView(this).apply {
            text = "Map Side Key double-press, One Hand Operation+, or RegiStar to Toggle InkGlass for zero-clutter wake."
            textSize = 12f
            setLineSpacing(3f, 1.0f)
            setTextColor(ObsidianGlass.TEXT_MUTED)
            setPadding(0, 0, 0, (10 * dp).toInt())
        })
        trigCard.addView(makeStyledCheckBox(
            label = "Volume Up + Down quick chord (<140ms)",
            checked = InkSettings.isVolChordEnabled(this),
            dp = dp
        ) { InkSettings.setVolChordEnabled(this, it) })
        trigCard.addView(makeStyledCheckBox(
            label = "S Pen detach auto-open / insert auto-hide",
            checked = InkSettings.isSpenDetachEnabled(this),
            dp = dp
        ) { InkSettings.setSpenDetachEnabled(this, it) })
        if (deviceHasStylus) {
            trigCard.addView(makeStyledCheckBox(
                label = "Top-right corner stylus hover-wake",
                checked = InkSettings.isStylusHoverWakeEnabled(this),
                dp = dp
            ) {
                InkSettings.setStylusHoverWakeEnabled(this, it)
                InkAccessibilityService.instance?.syncStylusHoverCorner()
            })
        }
        root.addView(trigCard)

        val aiCard = makeSectionCard(dp, topMarginDp = 0f, bottomMarginDp = 16f)
        val vaultKeys = PersonalKeyVault.activeKeyCount()
        aiCard.addView(makeSectionLabel(
            if (vaultKeys > 0) "INKGLASS AI · PERSONAL VAULT ($vaultKeys KEYS)" else "INKGLASS AI",
            dp,
            color = if (vaultKeys > 0) ObsidianGlass.SEMANTIC_EMERALD else ObsidianGlass.ACCENT_ICE
        ))

        val etGeminiKey = makeStyledInput(
            hintText = "Custom Gemini API key (optional)",
            initial = InkSettings.getAiGeminiKey(this),
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            dp = dp
        )
        val etWorkerUrl = makeStyledInput(
            hintText = "Cloudflare Worker relay URL (optional)",
            initial = InkSettings.getAiWorkerUrl(this),
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            dp = dp
        )
        val btnSaveAi = TextView(this).apply {
            text = "Save AI Settings"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_ELEVATED,
                border = ObsidianGlass.BORDER_SPECULAR,
                radiusDp = 12f
            )
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * dp).toInt() }
            ObsidianGlass.attachTactilePress(this, radiusDp = 12f)
            setOnClickListener {
                InkSettings.setAiGeminiKey(this@MainActivity, etGeminiKey.text?.toString().orEmpty())
                InkSettings.setAiWorkerUrl(this@MainActivity, etWorkerUrl.text?.toString().orEmpty())
                Toast.makeText(this@MainActivity, "AI settings saved locally", Toast.LENGTH_SHORT).show()
            }
        }
        aiCard.addView(etGeminiKey)
        aiCard.addView(etWorkerUrl)
        aiCard.addView(btnSaveAi)
        root.addView(aiCard)

        val tipsCard = makeSectionCard(dp, topMarginDp = 0f, bottomMarginDp = 8f)
        tipsCard.addView(makeSectionLabel("QUICK GESTURES", dp))
        tipsCard.addView(TextView(this).apply {
            text = listOf(
                "\u2022 Tap DRAW / SCROLL pill for instant app passthrough",
                "\u2022 Tap Color Dot for live stroke width & opacity sliders",
                "\u2022 Hold stroke end 0.4s to snap straight lines, arrows, or shapes",
                "\u2022 Long-press Edge Orb to toggle Draw/Scroll silently"
            ).joinToString("\n")
            textSize = 12.2f
            setLineSpacing(6f, 1.0f)
            setTextColor(ObsidianGlass.TEXT_MUTED)
        })
        root.addView(tipsCard)

        scroll.addView(root)
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        accessibilityManager?.addAccessibilityStateChangeListener(a11yStateListener)
        InkAccessibilityService.addBindListener(bindListener)
    }

    override fun onStop() {
        accessibilityManager?.removeAccessibilityStateChangeListener(a11yStateListener)
        InkAccessibilityService.removeBindListener(bindListener)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val canLaunch = Settings.canDrawOverlays(this) || InkAccessibilityService.instance != null
        if (intent.getBooleanExtra("auto_launch", false) && canLaunch) {
            launchOverlay(intent.getBooleanExtra("glass_pad", false))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun refreshStatus() {
        if (!::statusBadge.isInitialized) return
        val saw = Settings.canDrawOverlays(this)
        val bindState = InkAccessibilityService.queryBindState(this)
        val a11yBound = bindState == InkAccessibilityService.BindState.BOUND

        statusBadge.text = when {
            a11yBound && saw -> "All pro systems active — S Pen split, trusted overlay & composite capture ready."
            a11yBound -> "Accessibility service active — trusted overlay & composite capture ready."
            bindState == InkAccessibilityService.BindState.ENABLED_NOT_BOUND ->
                "Accessibility enabled — waiting for Android to bind (toggle off/on in Installed Apps if stalled)."
            saw -> "Overlay ready — enable InkGlass in Accessibility > Installed Apps for S Pen split."
            else -> "Grant Overlay or Accessibility below to start writing over any app."
        }

        stylePill(overlayPill, if (saw) "● Overlay Ready" else "Grant Overlay", saw)
        val a11yLabel = when (bindState) {
            InkAccessibilityService.BindState.BOUND -> "● A11y Active"
            InkAccessibilityService.BindState.ENABLED_NOT_BOUND -> "◐ A11y Rebinding"
            InkAccessibilityService.BindState.DISABLED -> "Enable A11y"
        }
        stylePill(a11yPill, a11yLabel, a11yBound)
    }

    private fun makeSectionCard(dp: Float, topMarginDp: Float, bottomMarginDp: Float): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (15 * dp).toInt(), (16 * dp).toInt(), (15 * dp).toInt())
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_SURFACE,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 18f
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (topMarginDp * dp).toInt()
                bottomMargin = (bottomMarginDp * dp).toInt()
            }
        }
    }

    private fun makeSectionLabel(text: String, dp: Float, color: Int = ObsidianGlass.TEXT_MUTED): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 11f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(color)
            setPadding(0, 0, 0, (8 * dp).toInt())
        }
    }

    private fun makeStyledCheckBox(label: String, checked: Boolean, dp: Float, onChanged: (Boolean) -> Unit): CheckBox {
        return CheckBox(this).apply {
            text = label
            textSize = 13f
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            buttonTintList = ColorStateList.valueOf(ObsidianGlass.ACCENT_ICE)
            isChecked = checked
            setPadding((6 * dp).toInt(), (6 * dp).toInt(), 0, (6 * dp).toInt())
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }
    }

    private fun makeStyledInput(hintText: String, initial: String, inputTypeFlags: Int, dp: Float): EditText {
        return EditText(this).apply {
            hint = hintText
            setText(initial)
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            setHintTextColor(0xFF64748B.toInt())
            textSize = 12.5f
            isSingleLine = true
            inputType = inputTypeFlags
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_DEEP,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 11f
            )
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
        }
    }

    private fun makeStatusPill(dp: Float, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            ObsidianGlass.attachTactilePress(this, radiusDp = 12f)
            setOnClickListener { onClick() }
        }
    }

    private fun stylePill(tv: TextView, label: String, active: Boolean) {
        val dp = resources.displayMetrics.density
        tv.text = label
        val col = if (active) ObsidianGlass.SEMANTIC_EMERALD else ObsidianGlass.SEMANTIC_AMBER
        tv.setTextColor(col)
        tv.background = ObsidianGlass.surface(
            dp = dp,
            fill = if (active) 0x1A34D399 else 0x1AF59E0B,
            border = if (active) 0x4D34D399 else 0x4DF59E0B,
            radiusDp = 12f
        )
    }

    private fun launchOverlay(glassPad: Boolean) {
        val a11y = InkAccessibilityService.instance
        if (a11y != null) {
            a11y.showOverlay(glassPad)
            moveTaskToBack(true)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val intent = Intent(this, InkOverlayService::class.java).apply {
            action = InkOverlayService.ACTION_START
            putExtra(InkOverlayService.EXTRA_GLASS_PAD, glassPad)
        }
        startForegroundService(intent)
        moveTaskToBack(true)
    }

    private fun hasHardwareStylus(): Boolean {
        return InputDevice.getDeviceIds().any { id ->
            val dev = InputDevice.getDevice(id) ?: return@any false
            dev.supportsSource(InputDevice.SOURCE_STYLUS) && !dev.isVirtual
        }
    }

    private fun makeActionButton(
        title: String,
        subtitle: String,
        bgHex: Int,
        strokeHex: Int,
        titleColor: Int,
        subColor: Int,
        dp: Float,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (16 * dp).toInt())
            background = ObsidianGlass.surface(
                dp = dp,
                fill = bgHex,
                border = strokeHex,
                radiusDp = 18f,
                strokeDp = 1f
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
            ObsidianGlass.attachTactilePress(this, radiusDp = 18f)
            addView(TextView(context).apply {
                text = title
                textSize = 16f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(titleColor)
            })
            addView(TextView(context).apply {
                text = subtitle
                textSize = 12.2f
                setTextColor(subColor)
                setPadding(0, (3 * dp).toInt(), 0, 0)
            })
            setOnClickListener { onClick() }
        }
    }
}
