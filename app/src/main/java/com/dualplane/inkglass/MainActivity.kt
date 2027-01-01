package com.dualplane.inkglass

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.dualplane.inkglass.ai.InkAiClient
import com.dualplane.inkglass.ai.PersonalKeyVault
import com.dualplane.inkglass.beam.InkBeamClient
import com.dualplane.inkglass.export.RecallClient
import com.dualplane.inkglass.overlay.InkAccessibilityService
import com.dualplane.inkglass.overlay.InkOverlayService
import com.dualplane.inkglass.overlay.ObsidianGlass

/**
 * InkGlass v9.0.0 - Flagship Obsidian Glass Control Center.
 * Apple-Design-Award / Linear / GoodNotes caliber home surface:
 * custom vector emblem, 2-column bento launch tiles, native Switch rows,
 * live readiness bar, and progressive-disclosure Advanced AI drawer.
 */
class MainActivity : Activity() {

    private lateinit var heroStatusDot: TextView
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
            setPadding((20 * dp).toInt(), (42 * dp).toInt(), (20 * dp).toInt(), (36 * dp).toInt())
        }

        val deviceHasStylus = hasHardwareStylus()

        // === HERO HEADER: Custom Vector Emblem + Wordmark + Live Status Pill ===
        val heroRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (20 * dp).toInt() }
        }

        heroRow.addView(InkEmblemView(this).apply {
            layoutParams = LinearLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt()).apply {
                marginEnd = (14 * dp).toInt()
            }
        })

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameLine.addView(TextView(this).apply {
            text = "InkGlass"
            textSize = 26f
            letterSpacing = -0.03f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
        })
        nameLine.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME}"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.TEXT_MUTED)
            background = ObsidianGlass.surface(dp, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, 999f, 1f)
            setPadding((7 * dp).toInt(), (2 * dp).toInt(), (7 * dp).toInt(), (2 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8 * dp).toInt() }
        })
        titleCol.addView(nameLine)
        titleCol.addView(TextView(this).apply {
            text = "${Build.MODEL} \u00B7 ${if (deviceHasStylus) "S Pen EMR" else "120Hz Touch"}"
            textSize = 12f
            setTextColor(ObsidianGlass.TEXT_MUTED)
        })
        heroRow.addView(titleCol)

        heroStatusDot = TextView(this).apply {
            text = "\u25CF Ready"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
        }
        heroRow.addView(heroStatusDot)
        root.addView(heroRow)

        // === 2-COLUMN BENTO LAUNCH TILES ===
        val bentoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        }

        val fullScreenTile = makeBentoTile(
            glyph = "\u270E",
            title = "Full-Screen",
            subtitle = "Write over any app",
            isPrimary = true,
            dp = dp
        ) { launchOverlay(glassPad = false) }
        val glassPadTile = makeBentoTile(
            glyph = "\u25A3",
            title = "Glass Pad",
            subtitle = "Floating scratchpad",
            isPrimary = false,
            dp = dp
        ) { launchOverlay(glassPad = true) }

        bentoRow.addView(fullScreenTile)
        bentoRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams((12 * dp).toInt(), 1) })
        bentoRow.addView(glassPadTile)
        root.addView(bentoRow)

        // === 10-MIN PHONE REPLAY CARD (auto-shows only when local recall daemon is live) ===
        val recallCard = makeSectionCard(dp, bottomMarginDp = 14f).apply {
            visibility = View.GONE
        }
        val recallHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
        }
        recallHeader.addView(TextView(this).apply {
            text = "10-MIN REPLAY"
            textSize = 10.5f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val recallMeta = TextView(this).apply {
            text = "Checking..."
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.SEMANTIC_EMERALD)
            background = ObsidianGlass.surface(dp, 0x1A34D399, 0x4434D399, 999f, 1f)
            setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
        }
        recallHeader.addView(recallMeta)
        recallCard.addView(recallHeader)

        val recallSub = TextView(this).apply {
            text = "Tap a window to save to Gallery (Movies/DualPlane) and open in Video Player."
            textSize = 12f
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        recallCard.addView(recallSub)

        val recallBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val windows = listOf(30 to "30s", 120 to "2m", 300 to "5m", 600 to "10m")
        windows.forEachIndexed { idx, (sec, label) ->
            val btn = TextView(this).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(ObsidianGlass.TEXT_PRIMARY)
                background = ObsidianGlass.surface(dp, 0x261F6FEB, 0x80388BFD.toInt(), 10f, 1f)
                setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = (8 * dp).toInt()
                }
                setOnClickListener {
                    recallSub.text = "Exporting last $label clip..."
                    RecallClient.exportAndOpenAsync(this@MainActivity, sec) { res ->
                        if (res.ok) {
                            val mb = String.format(java.util.Locale.US, "%.1f MB", res.sizeBytes / (1024.0 * 1024.0))
                            recallSub.text = "Saved $label clip ($mb) to Movies/DualPlane"
                        } else {
                            recallSub.text = "Replay failed: ${res.error ?: "daemon busy"}"
                            Toast.makeText(this@MainActivity, res.error ?: "Replay failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            recallBtnRow.addView(btn)
        }
        recallCard.addView(recallBtnRow)
        root.addView(recallCard)

        RecallClient.checkStatusAsync { st ->
            if (st.online) {
                recallCard.visibility = View.VISIBLE
                val mins = st.coverageSec / 60
                val secs = st.coverageSec % 60
                recallMeta.text = String.format(java.util.Locale.US, "%dm %02ds ready", mins, secs)
            }
        }

        // === SYSTEM READINESS CARD ===
        val statusCard = makeSectionCard(dp, bottomMarginDp = 14f)
        val permHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
        }
        permHeader.addView(TextView(this).apply {
            text = "PERMISSIONS & OVERLAY"
            textSize = 10.5f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        permHeader.addView(TextView(this).apply {
            text = "100% Standalone · No Shizuku"
            textSize = 10f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.SEMANTIC_EMERALD)
            background = ObsidianGlass.surface(dp, 0x1A34D399, 0x4434D399, 999f, 1f)
            setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
        })
        statusCard.addView(permHeader)

        statusBadge = TextView(this).apply {
            textSize = 12.8f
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

        // === HARDWARE WAKE TRIGGERS (NATIVE SWITCHES + HAIRLINE DIVIDERS) ===
        val trigCard = makeSectionCard(dp, bottomMarginDp = 14f)
        trigCard.addView(makeSectionLabel("INSTANT WAKE", dp))

        trigCard.addView(makeSwitchRow(
            title = "Volume Chord",
            subtitle = "Quick press Vol Up + Down toggles InkGlass",
            checked = InkSettings.isVolChordEnabled(this),
            dp = dp
        ) { InkSettings.setVolChordEnabled(this, it) })

        trigCard.addView(makeDivider(dp))

        trigCard.addView(makeSwitchRow(
            title = "Chord Hold \u2192 Circle to Search",
            subtitle = "Hold Vol Up + Down (0.5s) for CTS; off = instant InkGlass on press",
            checked = InkSettings.isVolChordCtsHoldEnabled(this),
            dp = dp
        ) { InkSettings.setVolChordCtsHoldEnabled(this, it) })

        trigCard.addView(makeDivider(dp))

        trigCard.addView(makeSwitchRow(
            title = "S Pen Detach",
            subtitle = "Auto-open on detach, hide on insert",
            checked = InkSettings.isSpenDetachEnabled(this),
            dp = dp
        ) { InkSettings.setSpenDetachEnabled(this, it) })

        if (deviceHasStylus) {
            trigCard.addView(makeDivider(dp))
            trigCard.addView(makeSwitchRow(
                title = "Corner Hover-Wake",
                subtitle = "Hover stylus at top-right corner",
                checked = InkSettings.isStylusHoverWakeEnabled(this),
                dp = dp
            ) {
                InkSettings.setStylusHoverWakeEnabled(this, it)
                InkAccessibilityService.instance?.syncStylusHoverCorner()
            })
            trigCard.addView(makeDivider(dp))
            trigCard.addView(makeSwitchRow(
                title = "S Pen Side-Button Eraser",
                subtitle = "Hold barrel button to erase (220ms grip-slip guard; turn off if grip hits button)",
                checked = InkSettings.isSpenButtonEraserEnabled(this),
                dp = dp
            ) { InkSettings.setSpenButtonEraserEnabled(this, it) })
            trigCard.addView(makeDivider(dp))
            trigCard.addView(makeSwitchRow(
                title = "Suppress Samsung Air Command while InkGlass is active",
                subtitle = "Temporarily sets air_cmd_with_pen_button=0 while InkGlass is open so hover double-click toggles mode cleanly; restores on close",
                checked = InkSettings.isSuppressAirCommandEnabled(this),
                dp = dp
            ) {
                InkSettings.setSuppressAirCommandEnabled(this, it)
                InkAccessibilityService.instance?.syncAirCommandSuppression()
            })
            trigCard.addView(makeDivider(dp))
            trigCard.addView(makeSwitchRow(
                title = "Native S Pen Coexistence",
                subtitle = "Auto-yield for Air Command, Quick Note & Air View when suppression is off",
                checked = InkSettings.isNativeSpenCoexistenceEnabled(this),
                dp = dp
            ) { InkSettings.setNativeSpenCoexistenceEnabled(this, it) })
            trigCard.addView(makeDivider(dp))

            var currentGesture = InkSettings.getSpenSwitchGesture(this)
            lateinit var gestureSubTv: TextView
            lateinit var gesturePillTv: TextView
            val gestureRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    currentGesture = currentGesture.next()
                    InkSettings.setSpenSwitchGesture(this@MainActivity, currentGesture)
                    gesturePillTv.text = currentGesture.label
                    gestureSubTv.text = currentGesture.summary
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            val gTextCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (10 * dp).toInt()
                }
            }
            gTextCol.addView(TextView(this).apply {
                text = "S Pen Mode-Switch Gesture"
                setTextColor(0xFFF1F5F9.toInt())
                textSize = 14.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            gestureSubTv = TextView(this).apply {
                text = currentGesture.summary
                setTextColor(0xFF94A3B8.toInt())
                textSize = 12f
                setPadding(0, (2 * dp).toInt(), 0, 0)
            }
            gTextCol.addView(gestureSubTv)
            gestureRow.addView(gTextCol)
            gesturePillTv = TextView(this).apply {
                text = currentGesture.label
                setTextColor(0xFFBAE6FD.toInt())
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(0x2838BDF8)
                    setStroke((1 * dp).toInt(), 0x6638BDF8)
                }
            }
            gestureRow.addView(gesturePillTv)
            trigCard.addView(gestureRow)
        }
        root.addView(trigCard)

        // === CAPACITIVE PEN CALIBRATION (PASSIVE STYLUS PARALLAX + PALM GUARD) ===
        val capCard = makeSectionCard(dp, bottomMarginDp = 14f)
        capCard.addView(makeSectionLabel("CAPACITIVE PEN CALIBRATION", dp))

        val capControlsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (InkSettings.isCapacitivePenModeEnabled(this@MainActivity)) View.VISIBLE else View.GONE
            setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
        }

        capCard.addView(makeSwitchRow(
            title = "Passive Capacitive Pen Mode",
            subtitle = "Parallax offset, micro-jitter smoothing & palm rejection for non-EMR styluses",
            checked = InkSettings.isCapacitivePenModeEnabled(this),
            dp = dp
        ) { enabled ->
            InkSettings.setCapacitivePenModeEnabled(this, enabled)
            capControlsBox.visibility = if (enabled) View.VISIBLE else View.GONE
        })

        fun addCalibrationSlider(
            label: String,
            minVal: Int,
            maxVal: Int,
            initialVal: Int,
            unit: String,
            onChange: (Int) -> Unit
        ): Pair<SeekBar, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (8 * dp).toInt(), 0, (2 * dp).toInt())
            }
            val titleTv = TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(ObsidianGlass.TEXT_PRIMARY)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val valueTv = TextView(this).apply {
                text = "${if (initialVal > 0 && minVal < 0) "+" else ""}$initialVal $unit"
                textSize = 12.5f
                typeface = Typeface.MONOSPACE
                setTextColor(ObsidianGlass.TEXT_MUTED)
            }
            row.addView(titleTv)
            row.addView(valueTv)
            capControlsBox.addView(row)

            val bar = SeekBar(this).apply {
                max = maxVal - minVal
                progress = (initialVal - minVal).coerceIn(0, maxVal - minVal)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = minVal + p
                        valueTv.text = "${if (v > 0 && minVal < 0) "+" else ""}$v $unit"
                        if (fromUser) onChange(v)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            }
            capControlsBox.addView(bar)
            return Pair(bar, valueTv)
        }

        val (capYBar, capYVal) = addCalibrationSlider(
            "Y Tip Parallax", -20, 12, InkSettings.getCapacitiveOffsetYdp(this).toInt(), "dp"
        ) { InkSettings.setCapacitiveOffsetYdp(this, it.toFloat()) }

        val (capXBar, capXVal) = addCalibrationSlider(
            "X Tip Parallax", -12, 12, InkSettings.getCapacitiveOffsetXdp(this).toInt(), "dp"
        ) { InkSettings.setCapacitiveOffsetXdp(this, it.toFloat()) }

        val (capPalmBar, capPalmVal) = addCalibrationSlider(
            "Palm Guard (max touchMajor)", 28, 96, InkSettings.getCapacitivePalmMaxMajorPx(this).toInt(), "px"
        ) { InkSettings.setCapacitivePalmMaxMajorPx(this, it.toFloat()) }

        capControlsBox.addView(TextView(this).apply {
            text = "Reset calibration defaults"
            textSize = 12.5f
            setTextColor(ObsidianGlass.TEXT_MUTED)
            setPadding(0, (10 * dp).toInt(), 0, (2 * dp).toInt())
            setOnClickListener {
                InkSettings.resetCapacitivePenCalibration(this@MainActivity)
                capYBar.progress = -6 - (-20); capYVal.text = "-6 dp"
                capXBar.progress = 0 - (-12); capXVal.text = "0 dp"
                capPalmBar.progress = 52 - 28; capPalmVal.text = "52 px"
                Toast.makeText(this@MainActivity, "Capacitive pen defaults restored", Toast.LENGTH_SHORT).show()
            }
        })

        capCard.addView(capControlsBox)
        root.addView(capCard)

        // === INKGLASS AI CARD (CLEAN STATUS + PROGRESSIVE-DISCLOSURE ADVANCED DRAWER) ===
        val aiCard = makeSectionCard(dp, bottomMarginDp = 14f)
        val vaultKeys = PersonalKeyVault.activeKeyCount()

        val aiHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val aiTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        aiTextCol.addView(TextView(this).apply {
            text = "InkGlass AI"
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
        })
        val hasUserKey = InkSettings.getAiGeminiKey(this).isNotBlank() || InkSettings.getAiWorkerUrl(this).isNotBlank()
        val aiStatusSubTv = TextView(this).apply {
            text = when {
                PersonalKeyVault.hasGatewayConfigured() -> "\u25CF OmniRoute Gemini 4 live \u00B7 Gemini App + Live"
                vaultKeys > 0 -> "\u25CF Personal Vault active ($vaultKeys keys) \u00B7 Fast KaTeX"
                hasUserKey -> "\u25CF Custom AI key/relay saved \u00B7 Tap Config to test"
                else -> "\u25CF Offline tools ready \u00B7 Add free Gemini key for AI"
            }
            textSize = 12f
            setTextColor(if (PersonalKeyVault.hasGatewayConfigured() || vaultKeys > 0 || hasUserKey) ObsidianGlass.SEMANTIC_EMERALD else ObsidianGlass.ACCENT_ICE)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        }
        aiTextCol.addView(aiStatusSubTv)
        aiHeaderRow.addView(aiTextCol)

        val advancedDrawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, (12 * dp).toInt(), 0, 0)
        }

        val toggleAdvBtn = TextView(this).apply {
            text = "Config \u25BE"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
            background = ObsidianGlass.surface(dp, ObsidianGlass.BG_ELEVATED, ObsidianGlass.BORDER_SUBTLE, 10f, 1f)
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            ObsidianGlass.attachTactilePress(this, radiusDp = 10f)
            setOnClickListener {
                val show = advancedDrawer.visibility != View.VISIBLE
                advancedDrawer.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "Hide \u25B4" else "Config \u25BE"
            }
        }
        aiHeaderRow.addView(toggleAdvBtn)
        aiCard.addView(aiHeaderRow)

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
            text = "Save Settings"
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(ObsidianGlass.BG_DEEP)
            background = GradientDrawable().apply {
                setColor(ObsidianGlass.ACCENT_ICE)
                cornerRadius = 11 * dp
            }
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt() }
            ObsidianGlass.attachTactilePress(this, radiusDp = 11f)
            setOnClickListener {
                InkSettings.setAiGeminiKey(this@MainActivity, etGeminiKey.text?.toString().orEmpty())
                InkSettings.setAiWorkerUrl(this@MainActivity, etWorkerUrl.text?.toString().orEmpty())
                Toast.makeText(this@MainActivity, "AI settings saved locally", Toast.LENGTH_SHORT).show()
            }
        }
        val etBeamRelay = makeStyledInput(
            hintText = "InkBeam relay URL (e.g. http://192.168.1.5:18802)",
            initial = InkSettings.getBeamRelayUrl(this),
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            dp = dp
        )
        val diagStatusTv = TextView(this).apply {
            text = ""
            textSize = 11.5f
            setTextColor(ObsidianGlass.TEXT_MUTED)
            visibility = View.GONE
            setPadding(0, (6 * dp).toInt(), 0, (2 * dp).toInt())
        }
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        }
        fun makeDrawerBtn(label: String, accent: Int, onTap: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(accent)
                background = ObsidianGlass.surface(dp, ObsidianGlass.BG_ELEVATED, ObsidianGlass.BORDER_SUBTLE, 10f, 1f)
                setPadding((8 * dp).toInt(), (9 * dp).toInt(), (8 * dp).toInt(), (9 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                ObsidianGlass.attachTactilePress(this, radiusDp = 10f)
                setOnClickListener { onTap() }
            }
        }
        val btnGetKey = makeDrawerBtn("Free Key \u2197", ObsidianGlass.ACCENT_ICE) {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
            }
        }
        val btnTestAi = makeDrawerBtn("Test AI", ObsidianGlass.SEMANTIC_EMERALD) {
            val k = etGeminiKey.text?.toString().orEmpty().trim()
            val w = etWorkerUrl.text?.toString().orEmpty().trim()
            InkSettings.setAiGeminiKey(this@MainActivity, k)
            InkSettings.setAiWorkerUrl(this@MainActivity, w)
            diagStatusTv.visibility = View.VISIBLE
            diagStatusTv.setTextColor(ObsidianGlass.TEXT_MUTED)
            diagStatusTv.text = "Testing AI connection..."
            InkAiClient.testConnectionAsync(this@MainActivity, k, w) { ok, _, detail ->
                diagStatusTv.setTextColor(if (ok) ObsidianGlass.SEMANTIC_EMERALD else 0xFFF87171.toInt())
                diagStatusTv.text = (if (ok) "\u25CF " else "\u2715 ") + detail
                if (ok) {
                    aiStatusSubTv.text = "\u25CF " + detail
                    aiStatusSubTv.setTextColor(ObsidianGlass.SEMANTIC_EMERALD)
                }
            }
        }
        val btnTestBeam = makeDrawerBtn("Test Beam", 0xFFFDE68A.toInt()) {
            val r = etBeamRelay.text?.toString().orEmpty().trim()
            InkSettings.setBeamRelayUrl(this@MainActivity, r)
            InkBeamClient.resetCachedTransport()
            diagStatusTv.visibility = View.VISIBLE
            diagStatusTv.setTextColor(ObsidianGlass.TEXT_MUTED)
            diagStatusTv.text = "Probing InkBeam relay..."
            Thread {
                val res = InkBeamClient.probeStatus(this@MainActivity)
                runOnUiThread {
                    val ok = res.state == InkBeamClient.ConnState.CONNECTED
                    diagStatusTv.setTextColor(if (ok) ObsidianGlass.SEMANTIC_EMERALD else 0xFFF87171.toInt())
                    diagStatusTv.text = if (ok) {
                        "\u25CF Beam ${res.transportLabel} connected (${res.latencyMs}ms)"
                    } else {
                        "\u2715 ${res.errorReason}"
                    }
                }
            }.start()
        }
        actionRow.addView(btnGetKey)
        actionRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams((6 * dp).toInt(), 1) })
        actionRow.addView(btnTestAi)
        actionRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams((6 * dp).toInt(), 1) })
        actionRow.addView(btnTestBeam)

        btnSaveAi.setOnClickListener {
            InkSettings.setAiGeminiKey(this@MainActivity, etGeminiKey.text?.toString().orEmpty())
            InkSettings.setAiWorkerUrl(this@MainActivity, etWorkerUrl.text?.toString().orEmpty())
            InkSettings.setBeamRelayUrl(this@MainActivity, etBeamRelay.text?.toString().orEmpty())
            InkBeamClient.resetCachedTransport()
            val savedNow = InkSettings.getAiGeminiKey(this@MainActivity).isNotBlank() || InkSettings.getAiWorkerUrl(this@MainActivity).isNotBlank()
            if (savedNow && vaultKeys == 0 && !PersonalKeyVault.hasGatewayConfigured()) {
                aiStatusSubTv.text = "\u25CF Custom AI key/relay saved \u00B7 Tap Test AI"
                aiStatusSubTv.setTextColor(ObsidianGlass.SEMANTIC_EMERALD)
            }
            Toast.makeText(this@MainActivity, "AI & InkBeam settings saved locally", Toast.LENGTH_SHORT).show()
        }

        advancedDrawer.addView(etGeminiKey)
        advancedDrawer.addView(etWorkerUrl)
        advancedDrawer.addView(etBeamRelay)
        advancedDrawer.addView(btnSaveAi)
        advancedDrawer.addView(actionRow)
        advancedDrawer.addView(diagStatusTv)
        aiCard.addView(advancedDrawer)
        root.addView(aiCard)

        // === GOD-TIER GESTURES & CONTROLS CARD ===
        val gestureCard = makeSectionCard(dp, bottomMarginDp = 6f)
        gestureCard.addView(makeSectionLabel("GESTURES & PRO CONTROLS", dp))
        fun addGestureRow(badge: String, accent: Int, fill: Int, desc: String) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (5 * dp).toInt(), 0, (5 * dp).toInt())
            }
            r.addView(TextView(this).apply {
                text = badge
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(accent)
                background = ObsidianGlass.surface(dp, fill, (accent and 0x00FFFFFF) or 0x55000000, 8f, 1f)
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (10 * dp).toInt() }
            })
            r.addView(TextView(this).apply {
                text = desc
                textSize = 12f
                setTextColor(ObsidianGlass.TEXT_SECONDARY)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            gestureCard.addView(r)
        }
        addGestureRow("S Pen Btn", 0xFFBAE6FD.toInt(), 0x2438BDF8, "Hold S Pen barrel button while touching to erase cleanly")
        addGestureRow("S Pen 2\u00D7", 0xFFA7F3D0.toInt(), 0x2410B981, "Double-click S Pen while hovering to toggle S Pen Draw \u2194 Standby (single click yields to Air Command)")
        addGestureRow("— Min", 0xFFBAE6FD.toInt(), 0x2438BDF8, "Tap = Edge Sidebar · Long-press = Floating Orb")
        addGestureRow("2F / 3F Tap", 0xFF34D399.toInt(), 0x1E34D399, "2-finger tap Undo · 3-finger tap Redo")
        addGestureRow("Hold 0.4s", 0xFFFDE68A.toInt(), 0x22F59E0B, "Auto-snap straight lines, arrows, rectangles & circles")
        root.addView(gestureCard)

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
        val dp = resources.displayMetrics.density
        val saw = Settings.canDrawOverlays(this)
        val bindState = InkAccessibilityService.queryBindState(this)
        val a11yBound = bindState == InkAccessibilityService.BindState.BOUND
        val allGood = a11yBound && saw

        heroStatusDot.text = if (allGood) "\u25CF Active" else if (saw || a11yBound) "\u25CF Ready" else "\u25CF Setup"
        val dotCol = if (allGood) ObsidianGlass.SEMANTIC_EMERALD else ObsidianGlass.SEMANTIC_AMBER
        heroStatusDot.setTextColor(dotCol)
        heroStatusDot.background = ObsidianGlass.surface(
            dp = dp,
            fill = if (allGood) 0x1A34D399 else 0x1AF59E0B,
            border = if (allGood) 0x4434D399 else 0x44F59E0B,
            radiusDp = 999f
        )

        statusBadge.text = when {
            allGood -> "S Pen split, trusted overlay & composite capture are live."
            a11yBound -> "Accessibility active \u2014 trusted overlay & composite capture ready."
            bindState == InkAccessibilityService.BindState.ENABLED_NOT_BOUND ->
                "Accessibility enabled \u2014 waiting for Android to bind."
            saw -> "Overlay ready \u2014 enable Accessibility for S Pen split & composite shot."
            else -> "Grant Overlay or Accessibility below to start writing."
        }

        stylePill(overlayPill, if (saw) "\u25CF Overlay" else "Grant Overlay", saw)
        val a11yLabel = when (bindState) {
            InkAccessibilityService.BindState.BOUND -> "\u25CF Accessibility"
            InkAccessibilityService.BindState.ENABLED_NOT_BOUND -> "\u25D0 Rebinding"
            InkAccessibilityService.BindState.DISABLED -> "Enable A11y"
        }
        stylePill(a11yPill, a11yLabel, a11yBound)
    }

    private fun makeBentoTile(
        glyph: String,
        title: String,
        subtitle: String,
        isPrimary: Boolean,
        dp: Float,
        onClick: () -> Unit
    ): LinearLayout {
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (isPrimary) intArrayOf(0xFF38BDF8.toInt(), 0xFF0284C7.toInt())
            else intArrayOf(0xFF1A202E.toInt(), 0xFF11151E.toInt())
        ).apply {
            cornerRadius = 20 * dp
            setStroke((1 * dp).toInt(), if (isPrimary) 0x55FFFFFF else ObsidianGlass.BORDER_SUBTLE)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            elevation = if (isPrimary) 10 * dp else 4 * dp
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            ObsidianGlass.attachTactilePress(this, radiusDp = 20f)
            addView(TextView(context).apply {
                text = glyph
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(if (isPrimary) ObsidianGlass.BG_DEEP else ObsidianGlass.ACCENT_ICE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isPrimary) 0x260B0D12 else 0x1A38BDF8)
                }
                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply {
                    bottomMargin = (14 * dp).toInt()
                }
            })
            addView(TextView(context).apply {
                text = title
                textSize = 15.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (isPrimary) ObsidianGlass.BG_DEEP else ObsidianGlass.TEXT_PRIMARY)
            })
            addView(TextView(context).apply {
                text = subtitle
                textSize = 11.8f
                setTextColor(if (isPrimary) 0xCC0B0D12.toInt() else ObsidianGlass.TEXT_MUTED)
                setPadding(0, (2 * dp).toInt(), 0, 0)
            })
            setOnClickListener { onClick() }
        }
    }

    private fun makeSectionCard(dp: Float, bottomMarginDp: Float): LinearLayout {
        val grad = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF151923.toInt(), 0xFF11141C.toInt())
        ).apply {
            cornerRadius = 18 * dp
            setStroke((1 * dp).toInt(), ObsidianGlass.BORDER_SUBTLE)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            background = grad
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (bottomMarginDp * dp).toInt() }
        }
    }

    private fun makeSectionLabel(text: String, dp: Float): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 10.5f
            letterSpacing = 0.09f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFF64748B.toInt())
            setPadding(0, 0, 0, (8 * dp).toInt())
        }
    }

    private fun makeSwitchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        dp: Float,
        onChanged: (Boolean) -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (10 * dp).toInt()
                }
            }
            col.addView(TextView(context).apply {
                text = title
                textSize = 13.8f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(ObsidianGlass.TEXT_PRIMARY)
            })
            col.addView(TextView(context).apply {
                text = subtitle
                textSize = 11.5f
                setTextColor(ObsidianGlass.TEXT_MUTED)
            })
            addView(col)
            addView(Switch(context).apply {
                isChecked = checked
                thumbTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(ObsidianGlass.TEXT_PRIMARY, 0xFF94A3B8.toInt())
                )
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(0xAA38BDF8.toInt(), 0x33FFFFFF)
                )
                setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
            })
        }
    }

    private fun makeDivider(dp: Float): View {
        return View(this).apply {
            setBackgroundColor(0x14FFFFFF)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt().coerceAtLeast(1)
            ).apply {
                topMargin = (4 * dp).toInt()
                bottomMargin = (4 * dp).toInt()
            }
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
            background = ObsidianGlass.surface(dp, ObsidianGlass.BG_DEEP, ObsidianGlass.BORDER_SUBTLE, 11f)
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
            fill = if (active) 0x1634D399 else 0x16F59E0B,
            border = if (active) 0x4434D399 else 0x44F59E0B,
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

    /** Custom-drawn flagship InkGlass calligraphy emblem. */
    private class InkEmblemView(context: Context) : View(context) {
        private val dp = context.resources.displayMetrics.density
        private val rect = RectF()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * dp
            color = 0x38FFFFFF
        }
        private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 3.2f * dp
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF38BDF8.toInt()
        }
        private val swoosh = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            bgPaint.shader = LinearGradient(0f, 0f, w, h, 0xFF1C2436.toInt(), 0xFF0E121B.toInt(), Shader.TileMode.CLAMP)
            val inset = 0.5f * dp
            rect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(rect, 13f * dp, 13f * dp, bgPaint)
            canvas.drawRoundRect(rect, 13f * dp, 13f * dp, rimPaint)

            inkPaint.shader = LinearGradient(w * 0.2f, h * 0.75f, w * 0.82f, h * 0.25f, 0xFF38BDF8.toInt(), 0xFF818CF8.toInt(), Shader.TileMode.CLAMP)
            swoosh.reset()
            swoosh.moveTo(w * 0.22f, h * 0.70f)
            swoosh.cubicTo(w * 0.36f, h * 0.30f, w * 0.52f, h * 0.72f, w * 0.76f, h * 0.30f)
            canvas.drawPath(swoosh, inkPaint)
            canvas.drawCircle(w * 0.78f, h * 0.27f, 2.4f * dp, dotPaint)
        }
    }
}
