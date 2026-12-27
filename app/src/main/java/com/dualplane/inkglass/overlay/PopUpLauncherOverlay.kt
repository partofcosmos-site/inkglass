package com.dualplane.inkglass.overlay

import android.app.ActivityOptions
import android.app.PendingIntent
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
import android.os.Handler
import android.os.Looper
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
 * Zero-Misfire Landscape Pop-Up App Launcher (v14.0.1).
 * Launches any installed app directly in Android Freeform Pop-Up Window mode
 * (WINDOWING_MODE_FREEFORM = 5) with Android 15/16 (targetSdk=36) BAL opt-in,
 * direct Bundle windowingMode injection, and ObsidianGlass matte graphite styling.
 */
object PopUpLauncherOverlay {

    private const val WINDOWING_MODE_FREEFORM = 5
    private const val KEY_LAUNCH_WINDOWING_MODE = "android.activity.windowingMode"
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

    fun triggerCircleToSearch(context: Context) {
        dismiss()
        CircleToSearchTrigger.launch(context, delayMs = 50L, withHaptic = true)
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

    /** Returns the attached scrim/card root so AccessibilityService S Pen routing can dispatch to it. */
    fun getActiveRootView(): View? = activeRoot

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
                setBackgroundColor(0x73000000)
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
                background = ObsidianGlass.surface(
                    dp,
                    fill = ObsidianGlass.BG_GLASS_PANEL,
                    border = ObsidianGlass.BORDER_SPECULAR,
                    radiusDp = 20f,
                    strokeDp = 1f
                )
                elevation = 20 * dp
                isClickable = true
                layoutParams = FrameLayout.LayoutParams(
                    cardWidthPx,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            }

            val header = LinearLayout(hostCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(hostCtx).apply {
                text = "Pop-Up Apps"
                textSize = 14f
                setTextColor(ObsidianGlass.TEXT_PRIMARY)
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
                                setPadding((4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt())
                                background = ObsidianGlass.surface(
                                    dp,
                                    fill = ObsidianGlass.BG_SURFACE,
                                    border = ObsidianGlass.BORDER_SUBTLE,
                                    radiusDp = 12f,
                                    strokeDp = 1f
                                )
                                ObsidianGlass.attachTactilePress(this, radiusDp = 12f)
                                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginStart = (3 * dp).toInt()
                                    marginEnd = (3 * dp).toInt()
                                }
                                setOnClickListener {
                                    // Launch BEFORE dismissing the visible overlay window so Android 15/16 BAL
                                    // sees our active visible window token during activity start.
                                    launchInPopUpWindow(hostCtx, item.packageName, item.label, bounds)
                                    mainHandler.postDelayed({ dismiss() }, 80L)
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
                                setTextColor(ObsidianGlass.TEXT_PRIMARY)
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
                text = "All (${allApps.size})"
                textSize = 11f
                setTextColor(ObsidianGlass.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
                background = ObsidianGlass.surface(
                    dp,
                    fill = ObsidianGlass.BG_ELEVATED,
                    border = ObsidianGlass.BORDER_SPECULAR,
                    radiusDp = 10f,
                    strokeDp = 1f
                )
                setOnClickListener {
                    showingAll = !showingAll
                    text = if (showingAll) "Pinned" else "All (${allApps.size})"
                    renderApps(searchInput.text?.toString().orEmpty())
                }
            }
            val ctsBtn = TextView(hostCtx).apply {
                text = "Circle"
                textSize = 11f
                setTextColor(ObsidianGlass.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
                background = ObsidianGlass.surface(
                    dp,
                    fill = ObsidianGlass.BG_SURFACE,
                    border = ObsidianGlass.BORDER_SUBTLE,
                    radiusDp = 10f,
                    strokeDp = 1f
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (6 * dp).toInt()
                }
                setOnClickListener {
                    dismiss()
                    mainHandler.postDelayed({ triggerCircleToSearch(appCtx) }, 220L)
                }
            }
            header.addView(ctsBtn)
            header.addView(toggleAllBtn)

            header.addView(TextView(hostCtx).apply {
                text = "\u2715"
                textSize = 14f
                setTextColor(ObsidianGlass.TEXT_SECONDARY)
                gravity = Gravity.CENTER
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
                setOnClickListener { dismiss() }
            })
            card.addView(header)

            searchInput = EditText(hostCtx).apply {
                hint = "Search app to open in Pop-Up\u2026"
                setHintTextColor(ObsidianGlass.TEXT_MUTED)
                setTextColor(ObsidianGlass.TEXT_PRIMARY)
                textSize = 12.5f
                isSingleLine = true
                setPadding((10 * dp).toInt(), (7 * dp).toInt(), (10 * dp).toInt(), (7 * dp).toInt())
                background = ObsidianGlass.surface(
                    dp,
                    fill = ObsidianGlass.BG_ELEVATED,
                    border = ObsidianGlass.BORDER_SUBTLE,
                    radiusDp = 11f,
                    strokeDp = 1f
                )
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
        // IMPORTANT: Do NOT set FLAG_ACTIVITY_LAUNCH_ADJACENT — it forces split-screen and
        // overrides WINDOWING_MODE_FREEFORM on Samsung One UI / Android 15-16.
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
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

        // Android 14-16 (targetSdk=36) explicit Background Activity Launch (BAL) opt-in
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                opts.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                )
            }
        }

        // Request Android WINDOWING_MODE_FREEFORM (5) via both reflection/HiddenApiBypass AND raw Bundle key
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

        val bundle = opts.toBundle().apply {
            putInt(KEY_LAUNCH_WINDOWING_MODE, WINDOWING_MODE_FREEFORM)
        }

        // Tier 1: Direct startActivity with Freeform Bundle + BAL opt-in
        val directOk = runCatching {
            context.startActivity(launchIntent, bundle)
            true
        }.getOrDefault(false)

        if (directOk) return

        // Tier 2: PendingIntent.send with BAL opt-in bundle (bypasses strict service BAL checks on API 35-36)
        val piOk = runCatching {
            val pi = PendingIntent.getActivity(
                context,
                packageName.hashCode() and 0x7FFF,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                bundle
            )
            if (Build.VERSION.SDK_INT >= 34) {
                pi.send(bundle)
            } else {
                pi.send()
            }
            true
        }.getOrDefault(false)

        if (piOk) return

        // Tier 3: Standard fallback launch
        runCatching {
            context.startActivity(Intent(launchIntent).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }.onFailure {
            Toast.makeText(context, "Pop-Up failed for $label: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
