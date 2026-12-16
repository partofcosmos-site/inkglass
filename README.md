# InkGlass

A fast, zero-bloat screen ink overlay for Android 12-17. Built natively in Kotlin and Android Views with hardware-accelerated Canvas. No Compose bloat, no Flutter runtime, and 0% idle CPU when closed.

It runs over any app without hijacking `MediaProjection`, so Samsung Screen Recorder keeps working fine alongside it.

[![Android](https://img.shields.io/badge/Android-12--17-34D399?style=flat-square&logo=android)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Native%20Views-38BDF8?style=flat-square&logo=kotlin)](https://kotlinlang.org)
[![APK](https://img.shields.io/badge/Release%20APK-%3C500%20KB-A78BFA?style=flat-square)](#)
[![License: MIT](https://img.shields.io/badge/License-MIT-60A5FA?style=flat-square)](LICENSE)

## What makes it actually useful (v5.0.0)

### Multi-page background sheets
When a page fills up while you are writing over a PDF, browser, or problem set, hit `+ PAGE` on the dock. Your current page stays saved in the background as editable vectors and you get a fresh page right away. Flip back with `<` and `>` anytime to review or keep writing on earlier pages. Long-press Save (or hit `PDF ALL` in the popover) to export every non-blank page into one multi-page PDF.

### 1-tap Hide Ink + Scroll passthrough
Tap the Eye icon right on the top row of the dock to hide all writing immediately. While hidden, touch automatically passes through to the app underneath so you can scroll or read cleanly. Tap Eye again and your page comes right back in your previous mode.

Need to scroll while keeping your writing visible? Tap the `DRAW` / `SCROLL` / `S PEN` pill on Row 1. On S Pen tablets (Android 14-17), finger scrolling and S Pen writing work at the same time via `AccessibilityServiceInfo.setMotionEventSources(SOURCE_STYLUS)`.

### Drag-anywhere dock
Grab anywhere on the floating dock and drag it out of the way (>10dp threshold, never fights with size/opacity sliders). Tap the Orb button to collapse the dock into a small edge-snapped bubble, and long-press the orb to toggle Draw/Scroll without even expanding it.

### Save that actually works (and never saves blanks)
- **Tap Save (green icon on Row 1):** Takes a composite screenshot of the screen plus your ink via `AccessibilityService.takeScreenshot()` and pops up a native in-overlay HUD with a thumbnail plus 1-tap `SHARE`, `OPEN`, and `CROP` buttons.
- **Long-press Save:** Exports all non-empty notebook pages into a single multi-page PDF in `Documents/InkGlass`.
- **Blank guard:** Transparent PNG, Tight Cutout, SVG, and PDF exports refuse to save empty canvases and tell you straight up if the page is blank.

### Extra tools in the Color Dot popover
- **Liquid-Ink Pen & 45-deg Fountain Nib:** Catmull-Rom filled ribbons with 1-Euro smoothing and motion prediction.
- **Auto-Straight Highlighter & Live Vector Arrow:** Horizontal highlights snap straight automatically. Hold-to-snap also locks lines, circles, and rectangles.
- **Spotlight Dimmer:** Drag a box to dim everything outside it.
- **Privacy Redact Bar:** Solid dark hatched bar that bakes into exported screenshots to hide secrets or personal info.
- **Numbered Step Callouts:** Tap to drop `1`, `2`, `3` badges, or drag to pull out a leader arrow.
- **Vanishing Ink (2.6s):** Strokes fade out automatically for demos and screen recordings.
- **App-Pin:** Keep separate multi-page notebooks per foreground app instead of one global notebook.

## Build and install

Requires JDK 17 and Android SDK (API 36, Build Tools 35.0.0).

```bash
gradle testDebugUnitTest
gradle assembleRelease lintVitalRelease
```

Install via ADB:

```bash
adb install --user 0 -r -g app/build/outputs/apk/release/app-arm64-v8a-release.apk
adb shell appops set com.dualplane.inkglass SYSTEM_ALERT_WINDOW allow
adb shell appops set com.dualplane.inkglass ACCESS_RESTRICTED_SETTINGS allow
adb shell dumpsys deviceidle whitelist +com.dualplane.inkglass
```

Dismiss overlays using the dock `X` button rather than `am force-stop` so Android keeps the Accessibility service bound.

## License

MIT. See [LICENSE](LICENSE).
