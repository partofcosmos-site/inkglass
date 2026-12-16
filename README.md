# InkGlass — Liquid-Glass Screen Ink Overlay for Android 14–17

[![Android](https://img.shields.io/badge/Android-12%E2%80%9317%20(API%2031%E2%80%9336)-34D399?style=flat-square&logo=android)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25%20Native%20Views-38BDF8?style=flat-square&logo=kotlin)](https://kotlinlang.org)
[![APK Size](https://img.shields.io/badge/Release%20APK-%3C500%20KB%20(arm64--v8a)-A78BFA?style=flat-square)](#)
[![Idle CPU](https://img.shields.io/badge/Idle%20CPU-0%25-FACC15?style=flat-square)](#)
[![License: MIT](https://img.shields.io/badge/License-MIT-60A5FA?style=flat-square)](LICENSE)

**InkGlass** (`com.dualplane.inkglass`) is an ultra-lightweight, zero-bloat transparent screen-writing and annotation studio engineered natively in pure Kotlin + Android Views + hardware-accelerated `Canvas` (zero Jetpack Compose or Flutter runtime overhead).

Designed for **Wacom EMR S Pen tablets** and **120 Hz touch phones** on Android 14–17 / One UI, InkGlass stays 100% compatible with **Samsung Screen Recorder** (zero `MediaProjection` hijacking) and consumes **0% idle CPU** when dismissed.

---

## Architecture

```mermaid
flowchart LR
    A["Quick Settings Tile / App / Routine"] --> B["InkAccessibilityService (TYPE_ACCESSIBILITY_OVERLAY)"]
    A -. "Fallback when A11y disabled" .-> C["InkOverlayService (TYPE_APPLICATION_OVERLAY)"]
    B --> D["DualWindowOverlayHost"]
    C --> D
    D --> E["Canvas Window (InkCanvasView + LiquidInkBuilder + ShapeSnapper + InkSheetStore)"]
    D --> F["Single-Bar Glass Dock + Studio Popover + Native Capture HUD"]
    E --> G["InkExporter (1-Tap Composite Shot / Tight Cutout PNG / Transparent PNG / Vector SVG)"]
```

---

## Key Features (v4.0.0)

### 1. Instant 1-Tap Save + Native In-Overlay Capture HUD (`InkExporter.kt`)
- **Row-1 Emerald Save Button:** Always accessible on the primary dock — tap for a zero-dialog **Composite Screenshot** (or Transparent PNG in fallback mode), or **long-press** for a **Tight Ink Cutout PNG** cropped strictly to your annotations (+32px padding).
- **Native In-Overlay Capture HUD:** Replaces Android 17 / One UI suppressed toasts with a crisp 140ms shutter flash + floating bottom-center HUD card displaying the live thumbnail, exact dimensions (or explicit error), and 1-tap **SHARE**, **OPEN**, and **CROP** buttons.

### 2. 5 Studio-Grade "Edge" Annotation Tools (`InkCanvasView.kt`, `InkSheetStore.kt`)
- **Cinema Spotlight Dimmer (`SPOTLIGHT`):** Drag a focus window that smoothly dims the rest of the screen (`DST_OUT` compositing) with a luminous rim.
- **Privacy Redact Bar (`REDACT`):** Instant opaque obsidian security-hatched blackout bar that bakes directly into saved screenshots to mask secrets, tokens, or PII.
- **Auto-Incrementing Numbered Step Callouts (`CALLOUT`):** Tap to drop numbered badges (`1`, `2`, `3`…) or drag to attach a vector leader arrow for instant bug reports and walkthroughs.
- **App-Pinned Per-App Persistent Vector Sheets (`InkSheetStore.kt`):** Automatically saves editable vector strokes across sessions (`ink_sheets_v4.json`, up to 20 sheets) and can bind separate ink layers to each foreground app.
- **Presenter 2.6s Vanishing Ink:** Toggle fade mode so strokes dissolve smoothly after 2.6 seconds during screen recordings and live demos.

### 3. True Liquid-Ink Physics & Smart Vector Geometry
- **Single-Pass Filled Ribbons (`LiquidInkBuilder.kt`):** Centripetal Catmull-Rom spline subdivision (`~3.5px` spacing) with smoothstep tapers, 45° Fountain nib projection, and cached `Paint.Style.FILL` `Path` per stroke.
- **Smart Geometry (`ShapeSnapper.kt`):** Live Vector Arrow, single-stroke arrowhead hook snap, laser-straight horizontal Highlighter auto-straightener, and hold-to-snap axis-locked Lines, Circles, and Rectangles.
- **Simultaneous S Pen + Finger Scroll (Android 14–17):** Uses `AccessibilityServiceInfo.setMotionEventSources(SOURCE_STYLUS)` so your finger scrolls underlying apps while your S Pen writes on top, plus a 1-tap `DRAW` / `SCROLL` / `S PEN` pill and long-press Edge-Snap Orb passthrough toggle.

---

## Project Structure

```text
app/src/main/java/com/dualplane/inkglass/
├── MainActivity.kt                  # Obsidian Control Center + live tri-state Accessibility status
├── ink/
│   ├── StrokeModels.kt              # BrushType, StrokePoint, SnappedGeometry, InkStroke, UndoCommand
│   ├── InkSheetStore.kt             # Zero-dependency JSON persistent per-app vector sheet store
│   ├── OneEuroFilter.kt             # Speed-adaptive 1-Euro filter (EMR stylus & finger presets)
│   ├── LiquidInkBuilder.kt          # Filled Catmull-Rom variable-width ribbon tessellator
│   ├── ShapeSnapper.kt              # Arrow hook, Line axis-lock, Circle, Rectangle, Highlighter straightener
│   └── InkCanvasView.kt             # Hardware-accelerated vector canvas + Spotlight/Redact/Callout/Fade/Flash
├── overlay/
│   ├── GlassControls.kt             # ScrollDrawPillView, InkSliderView, LiveStrokePreviewView
│   ├── IconChipView.kt              # DPI-sharp custom Canvas vector icons + spring active lift
│   ├── DualWindowOverlayHost.kt     # Dual-window split host + Primary Save + Native Capture HUD + Edge Tools
│   ├── InkAccessibilityService.kt   # TYPE_ACCESSIBILITY_OVERLAY + SOURCE_STYLUS + Foreground App Pinning
│   ├── InkOverlayService.kt         # TYPE_APPLICATION_OVERLAY foreground fallback
│   └── OverlayTileService.kt        # Quick Settings tile launcher
└── export/
    └── InkExporter.kt               # Async Composite / Tight Cutout / Transparent PNG / Vector SVG + Share/Open
```

---

## Build, Test & Deploy

Requires **JDK 17** and **Android SDK (API 36, Build Tools 35.0.0)**.

```bash
# Run JVM unit tests + Robolectric Native Skia QA suite
gradle testDebugUnitTest

# Build minified & resource-shrunk arm64-v8a release APK (<500 KB)
gradle assembleRelease lintVitalRelease
```

### One-Shot ADB Deploy (Android 14–17)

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
