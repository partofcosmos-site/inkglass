package com.dualplane.inkglass.overlay

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Zero-Misfire Landscape Pop-Up App Launcher (v12.4.0).
 * Replaces Edge Panel / One Hand Operation+ / MultiStar with an intentional, zero-accidental-swipe
 * floating app picker launched ONLY from:
 *   1. Quick Settings Tile ("Pop-Up Apps")
 *   2. InkGlass Row-2 "⧉ Pop" pill (when InkGlass is opened via Vol Up+Down)
 *
 * Launches any installed app directly in Android Freeform Pop-Up Window mode (WINDOWING_MODE_FREEFORM = 5)
 * with landscape-aware centered bounds so horizontal videos keep playing behind it.
 */
object PopUpLauncherOverlay {

    private const val WINDOWING_MODE_FREEFORM = 5
    @Volatile private var hiddenApiUnlocked = false

    private fun ensureHiddenApiUnlocked() {
        if (hiddenApiUnlocked) return
        hiddenApiUnlocked = true
        if (Build.VERSION.SDK_INT >= 28) {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions(
                    "Landroid/app/ActivityOptions;",
                    "Landroid/os/ServiceManager;",
                    "Landroid/app/contextualsearch/",
                    "Lcom/android/internal/app/IVoiceInteractionManagerService;"
                )
            }
        }
    }

    /**
     * Real Native Circle to Search Trigger (v13.0.0):
     * 1. Android 15-17 ContextualSearchManager.startContextualSearch(1)
     * 2. MiCTS-style IVoiceInteractionManagerService.showSessionFromSession(null, omniBundle, 7, attributionTag)
     * 3. Fallback to ACTION_ASSIST only if system blocks both native entrypoints.
     */
    fun triggerCircleToSearch(context: Context) {
        ensureHiddenApiUnlocked()
        dismiss()

        // Method 1: Android 15-17 native ContextualSearchManager
        val csmOk = runCatching {
            val csm = context.getSystemService("contextual_search") ?: return@runCatching false
            val method = csm.javaClass.getMethod("startContextualSearch", Int::class.javaPrimitiveType)
            method.invoke(csm, 1)
            true
        }.getOrDefault(false)
        if (csmOk) return

        // Method 2: MiCTS-style IVoiceInteractionManagerService.showSessionFromSession (omni.entry_point = 1)
        val vimsOk = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, "voiceinteraction") as? IBinder ?: return@runCatching false
            val stubClass = Class.forName("com.android.internal.app.IVoiceInteractionManagerService\$Stub")
            val vims = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: return@runCatching false

            val args = Bundle().apply {
                putInt("omni.entry_point", 1)
                putLong("invocation_time_ms", SystemClock.elapsedRealtime())
                putBoolean("omni.is_triggered_from_gesture", true)
            }
            val flags = 7 // SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT | SHOW_SOURCE_ASSIST_GESTURE
            val showMethod4 = vims.javaClass.methods.firstOrNull {
                it.name == "showSessionFromSession" && it.parameterTypes.size == 4
            }
            val res = if (showMethod4 != null) {
                showMethod4.invoke(vims, null, args, flags, if (Build.VERSION.SDK_INT >= 30) context.attributionTag else null)
            } else {
                val showMethod3 = vims.javaClass.methods.firstOrNull {
                    it.name == "showSessionFromSession" && it.parameterTypes.size == 3
                } ?: return@runCatching false
                showMethod3.invoke(vims, null, args, flags)
            }
            res as? Boolean ?: true
        }.getOrDefault(false)
        if (vimsOk) return

        // Method 3: Fallback
        val fallbackOk = runCatching {
            val intent = Intent(Intent.ACTION_ASSIST).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("omni.entry_point", 1)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!fallbackOk) {
            Toast.makeText(context, "Long-press bottom nav bar for Circle to Search", Toast.LENGTH_SHORT).show()
        }
    }

    private val PRIORITY_PACKAGES = listOf(
        "com.dualplane.gemini",
        "com.whatsapp",
        "com.google.android.apps.bard",
        "com.openai.chatgpt",
        "com.anthropic.claude",
        "ai.perplexity.app.android",
        "org.mozilla.fenix",
        "org.mozilla.firefox",
        "com.android.chrome",
        "com.sec.android.app.popupcalculator",
        "com.google.android.calculator",
        "com.samsung.android.app.notes",
        "com.google.android.keep",
        "app.morphe.android.apps.youtube.music",
        "com.antigravity.artemis",
        "com.android.settings"
    )

    private data class LaunchableApp(
        val label: String,
        val packageName: String,
        val icon: Drawable?
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var activeRoot: View? = null
    @Volatile private var activeWm: WindowManager? = null

    fun isShowing(): Boolean = activeRoot != null

    fun dismiss() {
        mainHandler.post {
            val root = activeRoot ?: return@post
            val wm = activeWm
            activeRoot = null
            activeWm = null
            runCatching { wm?.removeViewImmediate(root) }
        }
    }

    fun show(context: Context) {
        mainHandler.post {
            if (activeRoot != null) {
                dismiss()
                return@post
            }
            val appCtx = context.applicationContext
            val useA11yWindow = InkAccessibilityService.isRunning && InkAccessibilityService.instance != null
            if (!useA11yWindow && !Settings.canDrawOverlays(appCtx)) {
                Toast.makeText(appCtx, "Enable InkGlass Accessibility or Overlay permission first", Toast.LENGTH_SHORT).show()
                return@post
            }

            val winType = OverlayCoexistenceProtocol.resolveCoexistentWindowType(appCtx, a11yAvailable = useA11yWindow)
            val hostCtx = if (winType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && useA11yWindow) {
                InkAccessibilityService.instance!!
            } else {
                appCtx
            }
            val wm = hostCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dp = hostCtx.resources.displayMetrics.density
            val bounds = wm.currentWindowMetrics.bounds
            val isLandscape = bounds.width() > bounds.height()

            val allApps = queryLaunchableApps(appCtx)
            val pinnedApps = buildPinnedList(allApps)
            var showingAll = false

            val scrim = FrameLayout(hostCtx).apply {
                setBackgroundColor(0x66000000)
                setOnClickListener { dismiss() }
            }

            val cardWidthPx = if (isLandscape) {
                (bounds.width() * 0.62f).toInt().coerceIn((360 * dp).toInt(), (620 * dp).toInt())
            } else {
                (bounds.width() * 0.90f).toInt().coerceAtMost((420 * dp).toInt())
            }
            val cardMaxHeightPx = (bounds.height() * (if (isLandscape) 0.84f else 0.72f)).toInt()

            val card = LinearLayout(hostCtx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xFA121826.toInt(), 0xFA090D16.toInt())
                ).apply {
                    cornerRadius = 20 * dp
                    setStroke((1.2f * dp).toInt(), 0x5538BDF8.toInt())
                }
                elevation = 20 * dp
                isClickable = true
                layoutParams = FrameLayout.LayoutParams(
                    cardWidthPx,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            }

            // Header row
            val header = LinearLayout(hostCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(hostCtx).apply {
                text = "\u29C9 Pop-Up App Launcher"
                textSize = 14f
                setTextColor(0xFFF8FAFC.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })

            lateinit var gridContainer: LinearLayout
            lateinit var searchInput: EditText
            lateinit var toggleAllBtn: TextView

            fun renderApps(filter: String) {
                gridContainer.removeAllViews()
                val q = filter.trim().lowercase()
                val source = if (showingAll || q.isNotEmpty()) allApps else pinnedApps
                val filtered = if (q.isEmpty()) source else source.filter {
                    it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
                }
                val cols = if (isLandscape) 5 else 4
                var idx = 0
                while (idx < filtered.size) {
                    val row = LinearLayout(hostCtx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = (8 * dp).toInt() }
                    }
                    for (c in 0 until cols) {
                        val item = filtered.getOrNull(idx + c)
                        if (item == null) {
                            row.addView(View(hostCtx).apply {
                                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                            })
                        } else {
                            val tile = LinearLayout(hostCtx).apply {
                                orientation = LinearLayout.VERTICAL
                                gravity = Gravity.CENTER_HORIZONTAL
                                setPadding((4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt())
                                background = GradientDrawable().apply {
                                    setColor(0x18FFFFFF)
                                    cornerRadius = 12 * dp
                                    setStroke((1 * dp).toInt(), 0x2294A3B8)
                                }
                                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginStart = (3 * dp).toInt()
                                    marginEnd = (3 * dp).toInt()
                                }
                                setOnClickListener {
                                    dismiss()
                                    launchInPopUpWindow(appCtx, item.packageName, item.label, bounds)
                                }
                            }
                            tile.addView(ImageView(hostCtx).apply {
                                setImageDrawable(item.icon)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt())
                            })
                            tile.addView(TextView(hostCtx).apply {
                                text = item.label
                                textSize = 10f
                                setTextColor(0xFFE2E8F0.toInt())
                                gravity = Gravity.CENTER
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                setPadding(0, (4 * dp).toInt(), 0, 0)
                            })
                            row.addView(tile)
                        }
                    }
                    gridContainer.addView(row)
                    idx += cols
                }
            }

            toggleAllBtn = TextView(hostCtx).apply {
                text = "All Apps (${allApps.size})"
                textSize = 11f
                setTextColor(0xFF38BDF8.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(0x2238BDF8)
                    cornerRadius = 10 * dp
                    setStroke((1 * dp).toInt(), 0x5538BDF8)
                }
                setOnClickListener {
                    showingAll = !showingAll
                    text = if (showingAll) "Pinned" else "All Apps (${allApps.size})"
                    renderApps(searchInput.text?.toString().orEmpty())
                }
            }
            val ctsBtn = TextView(hostCtx).apply {
                text = "\u25CE Circle"
                textSize = 11f
                setTextColor(0xFFFDE047.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(0x22FDE047)
                    cornerRadius = 10 * dp
                    setStroke((1 * dp).toInt(), 0x55FDE047)
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = (6 * dp).toInt()
                }
                setOnClickListener {
                    dismiss()
                    mainHandler.postDelayed({ triggerCircleToSearch(appCtx) }, 140L)
                }
            }
            header.addView(ctsBtn)
            header.addView(toggleAllBtn)

            header.addView(TextView(hostCtx).apply {
                text = "\u2715"
                textSize = 14f
                setTextColor(0xFFFCA5A5.toInt())
                gravity = Gravity.CENTER
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
                setOnClickListener { dismiss() }
            })
            card.addView(header)

            searchInput = EditText(hostCtx).apply {
                hint = "Search any app to open in Pop-Up\u2026"
                setHintTextColor(0xFF64748B.toInt())
                setTextColor(Color.WHITE)
                textSize = 12.5f
                isSingleLine = true
                setPadding((10 * dp).toInt(), (7 * dp).toInt(), (10 * dp).toInt(), (7 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(0xFF1E293B.toInt())
                    cornerRadius = 11 * dp
                    setStroke((1 * dp).toInt(), 0x3394A3B8)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * dp).toInt()
                    bottomMargin = (8 * dp).toInt()
                }
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        renderApps(s?.toString().orEmpty())
                    }
                    override fun afterTextChanged(s: Editable?) {}
                })
            }
            card.addView(searchInput)

            gridContainer = LinearLayout(hostCtx).apply {
                orientation = LinearLayout.VERTICAL
            }
            val scroll = ScrollView(hostCtx).apply {
                isVerticalScrollBarEnabled = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (cardMaxHeightPx - (110 * dp).toInt()).coerceAtLeast((180 * dp).toInt())
                )
                addView(gridContainer)
            }
            card.addView(scroll)

            renderApps("")
            scrim.addView(card)

            // winType resolved via OverlayCoexistenceProtocol above so Burble/HUDs stay on top
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                winType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
            ).apply {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }

            runCatching {
                wm.addView(scrim, lp)
                activeRoot = scrim
                activeWm = wm
            }.onFailure {
                Toast.makeText(appCtx, "Could not show Pop-Up Launcher: ${it.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun queryLaunchableApps(context: Context): List<LaunchableApp> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }
        }.getOrDefault(emptyList())

        val seen = HashSet<String>()
        return resolved.mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName || !seen.add(pkg)) return@mapNotNull null
            val label = runCatching { ri.loadLabel(pm)?.toString()?.trim() }.getOrNull().orEmpty().ifEmpty { pkg }
            val icon = runCatching { ri.loadIcon(pm) }.getOrNull()
            LaunchableApp(label, pkg, icon)
        }.sortedBy { it.label.lowercase() }
    }

    private fun buildPinnedList(allApps: List<LaunchableApp>): List<LaunchableApp> {
        val byPkg = allApps.associateBy { it.packageName }
        val pinned = PRIORITY_PACKAGES.mapNotNull { byPkg[it] }.toMutableList()
        if (pinned.size < 10) {
            for (app in allApps) {
                if (pinned.size >= 15) break
                if (pinned.none { it.packageName == app.packageName }) pinned.add(app)
            }
        }
        return pinned
    }

    fun launchInPopUpWindow(context: Context, packageName: String, label: String, displayBounds: Rect) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            Toast.makeText(context, "Cannot launch $label", Toast.LENGTH_SHORT).show()
            return
        }
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        )

        val w = displayBounds.width().coerceAtLeast(1080)
        val h = displayBounds.height().coerceAtLeast(1080)
        val isLand = w > h
        val popW = (w * (if (isLand) 0.56f else 0.84f)).toInt()
        val popH = (h * (if (isLand) 0.82f else 0.56f)).toInt()
        val left = ((w - popW) / 2).coerceAtLeast(24)
        val top = ((h - popH) / 2).coerceAtLeast(48)
        val launchRect = Rect(left, top, left + popW, top + popH)

        ensureHiddenApiUnlocked()
        val opts = ActivityOptions.makeBasic()
        runCatching { opts.setLaunchBounds(launchRect) }
        // Request Android WINDOWING_MODE_FREEFORM (5) via HiddenApiBypass-unlocked ActivityOptions setter
        runCatching {
            val m = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
            m.invoke(opts, WINDOWING_MODE_FREEFORM)
        }.onFailure {
            runCatching {
                if (Build.VERSION.SDK_INT >= 28) {
                    HiddenApiBypass.invoke(ActivityOptions::class.java, opts, "setLaunchWindowingMode", WINDOWING_MODE_FREEFORM)
                }
            }
        }

        val ok = runCatching {
            context.startActivity(launchIntent, opts.toBundle())
            true
        }.getOrDefault(false)

        if (!ok) {
            runCatching {
                context.startActivity(Intent(launchIntent).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                })
            }
        }
    }
}
