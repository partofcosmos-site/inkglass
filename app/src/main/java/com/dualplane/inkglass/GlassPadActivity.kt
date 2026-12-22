package com.dualplane.inkglass

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView

/**
 * Fullscreen standalone Glass Pad powered by the real InkCanvasView + SmartCompactEngine.
 * Runs cleanly on both Display 0 (for users) and silent virtual displays (for live QA).
 */
class GlassPadActivity : Activity() {

    private lateinit var canvasView: InkCanvasView
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = 0xFF0B0E14.toInt()
        window.navigationBarColor = 0xFF0B0E14.toInt()

        val dp = resources.displayMetrics.density
        fun px(v: Int): Int = (v * dp).toInt()

        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF0E121A.toInt())
        }

        // Real InkCanvasView with Smart Compact ("Write Big -> Auto-Compact") enabled by default
        canvasView = InkCanvasView(this).apply {
            activeBrush = BrushType.PEN
            activeColor = 0xFF38BDF8.toInt()
            baseStrokeWidth = 9.0f * dp / 2f
            holdToSnapEnabled = true
            autoCompactEnabled = InkSettings.isAutoCompactEnabled(this@GlassPadActivity)
            setBackgroundColor(Color.TRANSPARENT)
        }
        root.addView(
            canvasView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Minimal top status pill
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(10), px(16), px(10))
            background = GradientDrawable().apply {
                setColor(0xE0161B26.toInt())
                cornerRadius = px(18).toFloat()
                setStroke(px(1), 0x4094A3B8.toInt())
            }
        }
        val titleText = TextView(this).apply {
            text = "DualPlane InkGlass  ·  Glass Pad"
            setTextColor(0xFFF1F5F9.toInt())
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val initFitOn = canvasView.autoCompactEnabled
        statusText = TextView(this).apply {
            text = if (initFitOn) "   ·   Auto-Fit ON" else "   ·   Auto-Fit OFF"
            setTextColor(if (initFitOn) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        topBar.addView(titleText)
        topBar.addView(statusText)
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = px(18)
            }
        )

        // Real interactive floating dock at bottom
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(8), px(12), px(8))
            background = GradientDrawable().apply {
                setColor(0xEE161B26.toInt())
                cornerRadius = px(28).toFloat()
                setStroke(px(1), 0x5594A3B8.toInt())
            }
        }

        fun makeSwatch(hex: Long, label: String): View {
            val dot = TextView(this).apply {
                text = label
                setTextColor(0xFF0B0E14.toInt())
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(px(14), px(8), px(14), px(8))
                background = GradientDrawable().apply {
                    setColor(hex.toInt())
                    cornerRadius = px(18).toFloat()
                }
                setOnClickListener {
                    canvasView.activeBrush = BrushType.PEN
                    canvasView.activeColor = hex.toInt()
                }
            }
            return dot
        }

        fun makeBtn(label: String, textColor: Int, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(textColor)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(px(14), px(8), px(14), px(8))
                background = GradientDrawable().apply {
                    setColor(0xFF222938.toInt())
                    cornerRadius = px(18).toFloat()
                }
                setOnClickListener { onClick() }
            }
        }

        fun addGap(wDp: Int = 8) {
            dock.addView(View(this), LinearLayout.LayoutParams(px(wDp), 1))
        }

        dock.addView(makeSwatch(0xFF38BDF8, "Cyan"))
        addGap()
        dock.addView(makeSwatch(0xFFFBBF24, "Amber"))
        addGap()
        dock.addView(makeSwatch(0xFF34D399, "Green"))
        addGap(14)

        lateinit var fitBtn: TextView
        fitBtn = makeBtn(
            if (initFitOn) "Fit ON" else "Fit OFF",
            if (initFitOn) 0xFF34D399.toInt() else 0xFF94A3B8.toInt()
        ) {
            val next = !canvasView.autoCompactEnabled
            canvasView.autoCompactEnabled = next
            InkSettings.setAutoCompactEnabled(this, next)
            fitBtn.text = if (next) "Fit ON" else "Fit OFF"
            fitBtn.setTextColor(if (next) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
            statusText.text = if (next) "   ·   Auto-Fit ON" else "   ·   Auto-Fit OFF"
            statusText.setTextColor(if (next) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
        }
        dock.addView(fitBtn)
        addGap()
        dock.addView(makeBtn("Undo", 0xFFF1F5F9.toInt()) { canvasView.undo() })
        addGap()
        dock.addView(makeBtn("Redo", 0xFFF1F5F9.toInt()) { canvasView.redo() })
        addGap()
        dock.addView(makeBtn("Clear", 0xFFF87171.toInt()) { canvasView.clearAll() })

        root.addView(
            dock,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = px(24)
            }
        )

        setContentView(root)
    }
}
