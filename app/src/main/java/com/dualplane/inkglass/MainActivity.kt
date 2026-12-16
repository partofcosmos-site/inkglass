package com.dualplane.inkglass

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import android.widget.TextView
import com.dualplane.inkglass.ai.PersonalKeyVault
import com.dualplane.inkglass.overlay.InkAccessibilityService
import com.dualplane.inkglass.overlay.InkOverlayService

/**
 * InkGlass v5.0.0 — Obsidian Liquid-Glass Control Center.
 * Features live tri-state Accessibility binding detection (BOUND / REBINDING / DISABLED),
 * AccessibilityStateChangeListener + service bind listeners, and instant 1-tap launch.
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

        // Instant zero-UI launch for ADB / Bixby Routines / S Pen Air Command shortcuts
        val canLaunch = Settings.canDrawOverlays(this) || InkAccessibilityService.instance != null
        if (intent?.getBooleanExtra("auto_launch", false) == true && canLaunch) {
            val glassPad = intent.getBooleanExtra("glass_pad", false)
            launchOverlay(glassPad)
            finish()
            return
        }

        window.statusBarColor = 0xFF060B14.toInt()
        window.navigationBarColor = 0xFF060B14.toInt()

        accessibilityManager = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager

        val dp = resources.displayMetrics.density
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF060B14.toInt())
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (36 * dp).toInt(), (22 * dp).toInt(), (32 * dp).toInt())
        }

        // Header Pill
        val deviceHasStylus = hasHardwareStylus()
        val deviceTag = "${Build.MODEL} · ${if (deviceHasStylus) "EMR S Pen Ready" else "120Hz Touch"} · v6.4"
        root.addView(TextView(this).apply {
            text = "  $deviceTag  "
            textSize = 11.5f
            setTextColor(0xFF38BDF8.toInt())
            background = GradientDrawable().apply {
                setColor(0x1F38BDF8)
                cornerRadius = 14 * dp
                setStroke((1 * dp).toInt(), 0x5538BDF8)
            }
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * dp).toInt() }
        })

        root.addView(TextView(this).apply {
            text = "InkGlass"
            textSize = 34f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })

        root.addView(TextView(this).apply {
            text = "Multi-page vector sheets · STEM Zoom-Box · Zero-clutter hardware wake · Ink-Native AI Studio (7 Modes + Multi-Turn)"
            textSize = 13.5f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, (4 * dp).toInt(), 0, (22 * dp).toInt())
        })

        // Live Status Card
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (16 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0xFF0F172A.toInt())
                cornerRadius = 20 * dp
                setStroke((1 * dp).toInt(), 0xFF1E293B.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (18 * dp).toInt() }
        }

        statusBadge = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFE2E8F0.toInt())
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

        // Primary Launch Buttons
        root.addView(makeActionButton(
            title = "Launch Full-Screen Ink",
            subtitle = "Liquid Pen · Fountain · Laser-Straight Highlighter · Arrow · 1-Tap Scroll",
            bgHex = 0xFF0EA5E9.toInt(),
            strokeHex = 0xFF38BDF8.toInt(),
            titleColor = 0xFF020617.toInt(),
            subColor = 0xCC020617.toInt(),
            dp = dp
        ) { launchOverlay(glassPad = false) })

        root.addView(makeActionButton(
            title = "Launch Floating Glass Pad",
            subtitle = "Draggable frosted scratchpad with resize handle & magnetic edge orb",
            bgHex = 0xFF111827.toInt(),
            strokeHex = 0xFF334155.toInt(),
            titleColor = 0xFFF8FAFC.toInt(),
            subColor = 0xFF94A3B8.toInt(),
            dp = dp
        ) { launchOverlay(glassPad = true) })

        // Feature Highlights Footer
        root.addView(TextView(this).apply {
            text = "PRO GESTURES\n• Tap DRAW / SCROLL pill -> Instant passthrough (S Pen writes while finger scrolls!)\n• Tap Color Dot -> Continuous Size & Opacity sliders (auto-hides when drawing)\n• Hold stroke end 0.4s -> Auto-snap Arrow, Axis-Locked Line, Circle, or Rect\n• Long-press Edge Orb -> Toggle Draw/Scroll without expanding dock"
            textSize = 12.5f
            setLineSpacing(6f, 1.0f)
            setTextColor(0xFF64748B.toInt())
            setPadding((4 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt(), 0)
        })


        // v6.4 Zero-Clutter Hardware Triggers Card
        val trigCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (16 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0xFF0F172A.toInt())
                cornerRadius = 20 * dp
                setStroke((1 * dp).toInt(), 0xFF1E293B.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * dp).toInt(); bottomMargin = (14 * dp).toInt() }
        }
        trigCard.addView(TextView(this).apply {
            text = "Zero-Clutter Triggers (0 Floating Buttons)"
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFF38BDF8.toInt())
            setPadding(0, 0, 0, (6 * dp).toInt())
        })
        trigCard.addView(TextView(this).apply {
            text = "Tip: Map Samsung Side Key double-press, Good Lock One Hand Operation+, RegiStar Back-Tap, or Pentastic to 'Toggle InkGlass' for instant flicker-free wake."
            textSize = 12f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, 0, 0, (8 * dp).toInt())
        })
        trigCard.addView(CheckBox(this).apply {
            text = "Vol Up + Vol Down Quick Chord (<140ms)"
            textSize = 13f
            setTextColor(0xFFE2E8F0.toInt())
            isChecked = InkSettings.isVolChordEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> InkSettings.setVolChordEnabled(this@MainActivity, checked) }
        })
        trigCard.addView(CheckBox(this).apply {
            text = "S-Pen Detach Auto-Open / Insert Auto-Hide"
            textSize = 13f
            setTextColor(0xFFE2E8F0.toInt())
            isChecked = InkSettings.isSpenDetachEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> InkSettings.setSpenDetachEnabled(this@MainActivity, checked) }
        })
        if (deviceHasStylus) {
            trigCard.addView(CheckBox(this).apply {
                text = "Invisible Top-Right Corner Stylus Hover-Wake"
                textSize = 13f
                setTextColor(0xFFE2E8F0.toInt())
                isChecked = InkSettings.isStylusHoverWakeEnabled(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    InkSettings.setStylusHoverWakeEnabled(this@MainActivity, checked)
                    InkAccessibilityService.instance?.syncStylusHoverCorner()
                }
            })
        }
        root.addView(trigCard)

        // v6.4 Ink-Native AI Studio Card
        val aiCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (16 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0xFF0F172A.toInt())
                cornerRadius = 20 * dp
                setStroke((1 * dp).toInt(), 0x55A78BFA.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (18 * dp).toInt() }
        }
        aiCard.addView(TextView(this).apply {
            text = if (PersonalKeyVault.activeKeyCount() > 0) "✦ Ink-Native AI Studio · Vault Active (${PersonalKeyVault.activeKeyCount()} keys)" else "✦ Ink-Native AI Studio"
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFC4B5FD.toInt())
            setPadding(0, 0, 0, (6 * dp).toInt())
        })
        val etGeminiKey = EditText(this).apply {
            hint = "Gemini AI Studio Key (optional, stored locally)"
            setText(InkSettings.getAiGeminiKey(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF64748B.toInt())
            textSize = 12.5f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etWorkerUrl = EditText(this).apply {
            hint = "Cloudflare Worker URL (optional free failover proxy)"
            setText(InkSettings.getAiWorkerUrl(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF64748B.toInt())
            textSize = 12.5f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val btnSaveAi = TextView(this).apply {
            text = "Save AI Settings"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(0xFF060B14.toInt())
            background = GradientDrawable().apply {
                setColor(0xFFA78BFA.toInt())
                cornerRadius = 12 * dp
            }
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
            setOnClickListener {
                InkSettings.setAiGeminiKey(this@MainActivity, etGeminiKey.text?.toString().orEmpty())
                InkSettings.setAiWorkerUrl(this@MainActivity, etWorkerUrl.text?.toString().orEmpty())
                Toast.makeText(this@MainActivity, "InkGlass AI settings saved locally", Toast.LENGTH_SHORT).show()
            }
        }
        aiCard.addView(etGeminiKey)
        aiCard.addView(etWorkerUrl)
        aiCard.addView(btnSaveAi)
        root.addView(aiCard)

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
            a11yBound && saw -> "●  All Pro Systems Active (Simultaneous S Pen + Finger Scroll + Composite Shot)"
            a11yBound -> "●  Accessibility Pro Active (Trusted Overlay + Composite Shot Ready)"
            bindState == InkAccessibilityService.BindState.ENABLED_NOT_BOUND ->
                "●  Accessibility Enabled — Waiting for Android to bind (toggle off/on in Installed Apps if stuck)"
            saw -> "●  Overlay Ready · Enable Accessibility (Installed Apps → InkGlass) for S Pen Split"
            else -> "●  Tap Overlay Permission or Enable A11y Pro below to unlock screen writing"
        }

        stylePill(overlayPill, if (saw) "✓ Overlay Ready" else "Grant Overlay", saw)
        val a11yLabel = when (bindState) {
            InkAccessibilityService.BindState.BOUND -> "✓ A11y Pro Active"
            InkAccessibilityService.BindState.ENABLED_NOT_BOUND -> "⟳ A11y Rebinding…"
            InkAccessibilityService.BindState.DISABLED -> "Enable A11y Pro"
        }
        stylePill(a11yPill, a11yLabel, a11yBound)
    }

    private fun makeStatusPill(dp: Float, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
    }

    private fun stylePill(tv: TextView, label: String, active: Boolean) {
        val dp = resources.displayMetrics.density
        tv.text = label
        tv.setTextColor(if (active) 0xFF34D399.toInt() else 0xFFFACC15.toInt())
        tv.background = GradientDrawable().apply {
            setColor(if (active) 0x1A34D399 else 0x1AFACC15)
            cornerRadius = 12 * dp
            setStroke((1 * dp).toInt(), if (active) 0x5534D399 else 0x55FACC15)
        }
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
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bgHex)
                cornerRadius = 18 * dp
                setStroke((1.2f * dp).toInt(), strokeHex)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * dp).toInt() }
            addView(TextView(context).apply {
                text = title
                textSize = 16.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(titleColor)
            })
            addView(TextView(context).apply {
                text = subtitle
                textSize = 12f
                setTextColor(subColor)
                setPadding(0, (3 * dp).toInt(), 0, 0)
            })
            setOnClickListener { onClick() }
        }
    }
}
