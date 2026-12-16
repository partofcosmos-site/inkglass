# InkGlass

A fast, zero-bloat screen ink overlay for Android 12-17. Built natively in Kotlin and Android Views with hardware-accelerated Canvas. No Compose bloat, no Flutter runtime, zero floating buttons when closed, and 0% idle CPU.

It runs over any app without hijacking `MediaProjection`, so Samsung Screen Recorder keeps working fine alongside it.

[![Android](https://img.shields.io/badge/Android-12--17-34D399?style=flat-square&logo=android)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Native%20Views-38BDF8?style=flat-square&logo=kotlin)](https://kotlinlang.org)
[![APK](https://img.shields.io/badge/Release%20APK-%3C600%20KB-A78BFA?style=flat-square)](#)
[![License: MIT](https://img.shields.io/badge/License-MIT-60A5FA?style=flat-square)](LICENSE)

## What makes it actually useful (v6.0.0)

### Zero-clutter hardware wake (0 floating buttons when closed)
No annoying floating orb sitting on your screen when you are not writing:
- **Vol Up + Vol Down quick chord (<140ms):** Press both volume buttons together to open or hide InkGlass anywhere. Regular single volume taps replay cleanly.
- **Headless `Toggle InkGlass` shortcut (`Theme.NoDisplay`):** Map Samsung Side Key double-press, Good Lock One Hand Operation+, RegiStar Back-Tap, or Pentastic (`Hold S-Pen Button + Double-Tap`) to `Toggle InkGlass` for instant zero-flicker wake.
- **Quick Settings Tile:** Active toggleable tile that collapses the One UI shade automatically on tap.
- **S-Pen Native Pack:** Auto-opens on S-Pen detach (`com.samsung.pen.INSERT`) and supports an optional invisible corner stylus hover-wake zone on EMR tablets.

### Mobile STEM auto-advancing Zoom-Box
Writing dense math or physics derivations with a finger on a phone screen usually looks huge and messy. Tap `ZOOM` on Row 2 to dock a 3x magnifier writing strip at the bottom. Write comfortably inside it and InkGlass projects crisp, scaled vectors onto the target box above—auto-advancing right when you pass 72% width (keeping a 25% left anchor) with a 1-tap `↵ Line` carriage return. Android 13+ `MotionEvent.FLAG_CANCELED` hardware palm rejection drops accidental palm smudges automatically.

### Free-tier Circle-to-Solve AI (stateless HTTP/2 SSE, zero WebSockets)
Circle an equation, diagram, or handwritten step and tap `✦ AI` on Row 2. InkGlass captures the screen plus your ink and streams a step-by-step answer (`Solve`, `Explain`, `Check`, `OCR`) with readable Unicode math and optional sentence-chunked Android `TextToSpeech` voice readout.
- Paste a free Gemini AI Studio key in InkGlass Setup (auto-cascades `gemini-3.8-flash` -> `gemini-3.5-flash-lite` -> `gemini-2.5-flash`), **or**
- Deploy the included `worker/inkglass-ai-worker.js` to Cloudflare Workers for a free-tier failover proxy (`@cf/google/gemma-4-26b-a4b-it`). All keys stay strictly on-device.

### Multi-page background sheets & 1-tap Hide Ink
- **Multi-page notebook (`< P1/N >` + `+ PAGE`):** Keep filled pages saved in the background as editable vectors, flip back anytime, and long-press Save (or tap `PDF ALL`) to export every non-blank page into one multi-page PDF.
- **Row-1 Eye toggle:** Hide all writing instantly with automatic touch passthrough so you can scroll or read underneath, then tap Eye again to bring your writing right back.
- **Drag-anywhere dock:** Drag >10dp anywhere on the dock (outside sliders) to move it smoothly, or collapse to an edge-snapped orb while active.
- **Save that never saves blanks:** 1-tap composite screenshot via `AccessibilityService.takeScreenshot()` + native Capture HUD (`SHARE`, `OPEN`, `CROP`), plus strict blank-canvas guards on PNG/Cutout/SVG/PDF exports.

### Extra tools in the Color Dot popover
- **Liquid-Ink Pen & 45-deg Fountain Nib:** Catmull-Rom filled ribbons with 1-Euro smoothing and motion prediction.
- **Auto-Straight Highlighter & Live Vector Arrow:** Horizontal highlights snap straight automatically; hold-to-snap locks lines, circles, and rectangles.
- **Spotlight Dimmer, Privacy Redact Bar, Numbered Step Callouts, 2.6s Vanishing Ink, and App-Pin** per-app notebooks.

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
