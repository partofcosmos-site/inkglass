# InkGlass — Liquid-Glass Screen Ink Overlay for Android 14–17

[![Android](https://img.shields.io/badge/Android-12%E2%80%9317%20(API%2031%E2%80%9336)-34D399?style=flat-square&logo=android)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25%20Native%20Views-38BDF8?style=flat-square&logo=kotlin)](https://kotlinlang.org)
[![APK Size](https://img.shields.io/badge/Release%20APK-447%20KB%20(arm64--v8a)-A78BFA?style=flat-square)](#)
[![Idle CPU](https://img.shields.io/badge/Idle%20CPU-0%25-FACC15?style=flat-square)](#)
[![License: MIT](https://img.shields.io/badge/License-MIT-60A5FA?style=flat-square)](LICENSE)

**InkGlass** (`com.dualplane.inkglass`) is an ultra-lightweight, zero-bloat transparent screen-writing and annotation overlay engineered natively in pure Kotlin + Android Views + hardware-accelerated `Canvas` (zero Jetpack Compose or Flutter runtime overhead).

Designed for **Wacom EMR S Pen tablets (Galaxy Tab S9 FE+)** and **120 Hz touch phones (Galaxy M56 5G)** on Android 14–17 / One UI, InkGlass stays 100% compatible with **Samsung Screen Recorder** (zero `MediaProjection` hijacking) and consumes **0% idle CPU** when dismissed.

---

## Architecture

```mermaid
flowchart LR
    A["Quick Settings Tile / App / Bixby Routine"] --> B["InkAccessibilityService (TYPE_ACCESSIBILITY_OVERLAY)"]
    A -. "Fallback when A11y disabled" .-> C["InkOverlayService (TYPE_APPLICATION_OVERLAY)"]
    B --> D["DualWindowOverlayHost"]
    C --> D
    D --> E["Canvas Window (InkCanvasView + LiquidInkBuilder + ShapeSnapper)"]
    D --> F["Floating Single-Bar Glass Dock + On-Demand Style Popover"]
    E --> G["InkExporter (Async PNG / Vector SVG / PDF / A11y Composite Screenshot)"]
```

---

## Key Features (v3.0.0)

### 1. True Liquid-Ink Physics (`LiquidInkBuilder.kt`)
- **Single-Pass Filled Ribbons:** Centripetal Catmull-Rom spline subdivision (`~3.5px` spacing) with smoothstep entry/exit tapers, semicircular caps, and cached `Paint.Style.FILL` `Path` per stroke — eliminating bead bumps and alpha-joint stacking.
- **45° Calligraphic Fountain Nib:** Angle-projected nib width modulation for thick downstrokes and crisp hairline upstrokes.
- **Unbuffered Input + 1-Euro Filter + Motion Prediction:** Hardware `MotionEvent` timestamps feed speed-adaptive 1-Euro smoothing (separate EMR stylus vs. finger presets) paired with `androidx.input.motionprediction.MotionEventPredictor`.

### 2. Smart Vector Geometry (`ShapeSnapper.kt`)
- **Live Vector Arrow (`BrushType.ARROW`)** & **Single-Stroke Arrowhead Hook Snap** (draw a shaft + backward barb to snap into a proportional vector arrow).
- **Laser-Straight Highlighter:** Automatically locks near-horizontal strokes (±7.5°) to exact mean-Y over text lines, rendered through a non-stacking `SRC_OVER` offscreen layer.
- **Hold-to-Snap (0.4s dwell):** Axis-locked Straight Lines (±4.5° H/V magnet), 64-vertex centroid Circles, and axis-aligned Rectangles with haptic confirmation.

### 3. Seamless Scroll & Simultaneous S Pen Coexistence
- **Simultaneous S Pen Writing + Finger Scrolling (Android 14–17):** Uses `AccessibilityServiceInfo.setMotionEventSources(SOURCE_STYLUS)` with strict stylus guards so your finger scrolls/taps underlying apps while your S Pen writes directly on top.
- **1-Tap `DRAW` / `SCROLL` / `S PEN` Pill:** Always visible on Row 1 of the dock for instant finger passthrough on touch-only phones, plus **long-press the Edge-Snap Orb** to toggle Draw/Scroll without expanding the dock.
- **Live Tri-State Accessibility Binding:** Real-time detection via `AccessibilityManager`, `Settings.Secure`, and live service bind listeners (`BOUND` / `ENABLED_NOT_BOUND` / `DISABLED`).

### 4. Flagship Single-Bar Liquid-Glass Dock (`DualWindowOverlayHost.kt` + `GlassControls.kt`)

| Control | Action |
| :--- | :--- |
| **`DRAW` / `SCROLL` / `S PEN` Pill** | Toggle touch passthrough vs. drawing mode in 1 tap |
| **Color Dot** | Open on-demand Style & Studio Popover (live S-curve preview, 8 swatches, Size `1.5–32px`, Opacity `15–100%`, Laser, Eye, Glass Pad, Blur, Export) — auto-dismisses when drawing starts |
| **Edge-Snap Orb (`◉`)** | Tap to collapse/expand dock into a 46dp edge-snapped bubble; **long-press** to toggle Draw/Scroll |
| **PNG / Long-Press PNG** | Tap for transparent PNG (Gallery + Clipboard); long-press for infinite Vector SVG |
| **SHOT** | Zero-dialog composite screenshot via `AccessibilityService.takeScreenshot()` (Screen Recorder safe) |
| **`✕` Close** | Tears down overlay windows & stops Choreographer callbacks cleanly (0% idle CPU, keeps A11y bound) |

---

## Project Structure

```text
app/src/main/java/com/dualplane/inkglass/
├── MainActivity.kt                  # Obsidian Control Center + live tri-state Accessibility status
├── ink/
│   ├── StrokeModels.kt              # BrushType, StrokePoint, SnappedGeometry, InkStroke, UndoCommand
│   ├── OneEuroFilter.kt             # Speed-adaptive 1-Euro filter (EMR stylus & finger presets)
│   ├── LiquidInkBuilder.kt          # Filled Catmull-Rom variable-width ribbon tessellator
│   ├── ShapeSnapper.kt              # Arrow hook, Line axis-lock, Circle, Rectangle, Highlighter straightener
│   └── InkCanvasView.kt             # Hardware-accelerated vector canvas + thread-safe export renderer
├── overlay/
│   ├── GlassControls.kt             # ScrollDrawPillView, InkSliderView, LiveStrokePreviewView
│   ├── IconChipView.kt              # DPI-sharp custom Canvas vector icons + spring active lift
│   ├── DualWindowOverlayHost.kt     # Dual-window split host (Canvas + Single-Bar Liquid-Glass Dock)
│   ├── InkAccessibilityService.kt   # TYPE_ACCESSIBILITY_OVERLAY + SOURCE_STYLUS split + takeScreenshot
│   ├── InkOverlayService.kt         # TYPE_APPLICATION_OVERLAY foreground fallback
│   └── OverlayTileService.kt        # Quick Settings tile launcher
└── export/
    └── InkExporter.kt               # Async PNG / Composite / Vector SVG / PDF exporter
```

---

## Build, Test & Deploy

Requires **JDK 17** and **Android SDK (API 36, Build Tools 35.0.0)**.

```bash
# Run JVM unit tests + Robolectric Native Skia QA suite
gradle testDebugUnitTest

# Build minified & resource-shrunk arm64-v8a release APK (~447 KB)
gradle assembleRelease lintVitalRelease
```

### One-Shot ADB Deploy (Samsung Galaxy / Android 14–17)

```powershell
.\deploy_to_phone.ps1
```

Or manually via ADB:

```bash
adb install --user 0 -r -g InkGlass-arm64-v8a-release.apk
adb shell appops set com.dualplane.inkglass SYSTEM_ALERT_WINDOW allow
adb shell appops set com.dualplane.inkglass ACCESS_RESTRICTED_SETTINGS allow
adb shell dumpsys deviceidle whitelist +com.dualplane.inkglass
```

> **Tip:** After enabling Accessibility for InkGlass, always dismiss overlays using the dock's **`✕`** button rather than `am force-stop com.dualplane.inkglass` so Android keeps `InkAccessibilityService` cleanly bound.

---

## License

MIT License — see [LICENSE](LICENSE).
