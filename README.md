<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-dark.svg?v=2">
  <source media="(prefers-color-scheme: light)" srcset="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-light.svg?v=2">
  <img alt="inkglass: Native Kotlin screen drawing overlay with S Pen support and 0% idle CPU." src="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-light.svg?v=2" width="100%">
</picture>

# InkGlass

A small screen drawing overlay for Android 12-17 written in Kotlin and native Android Views with hardware-accelerated Canvas. No Compose, no Flutter, no floating button sitting on screen when closed, and 0% idle CPU.

It draws over other apps without taking over `MediaProjection`, so Samsung Screen Recorder still works normally while you write.

## Installing the Public APK (v14.11.0)

Every public release is now signed with a persistent release keystore and verified with `apksigner` in GitHub Actions, so future updates install cleanly over older versions without "App not installed" signature conflicts.

Download `InkGlass-arm64-v8a-release.apk` for modern 64-bit phones and tablets (Galaxy S/M/Tab, Pixel, OnePlus), or `InkGlass-universal-release.apk` if you are on an emulator or another CPU architecture. If you previously installed an older pre-v14.9.0 debug-signed public APK, uninstall that old debug build once before installing v14.11.0.

All drawing tools, Zoom-Box, Eyedropper, PDF export, S Pen hover toggle, and InkBeam work 100% offline with zero API keys required.

## Features (v14.11.0)

### Opening it without a floating orb
- Vol Up + Vol Down chord (<140ms): Press both volume keys together to toggle InkGlass anywhere. Normal single presses pass through.
- Headless `Toggle InkGlass` activity (`Theme.NoDisplay`): Map it to Samsung Side Key double-press, Good Lock One Hand Operation+, RegiStar Back-Tap, or Pentastic.
- Quick Settings tile: Toggles the overlay and collapses the shade.
- S Pen coexistence and hover double-click toggle (`ShizukuSpenEvdevMonitor`): Auto-opens on S Pen removal (`com.samsung.pen.INSERT`) or corner hover on EMR tablets, suppresses Samsung Air Command hijacks via `air_cmd_with_pen_button` plus a 600ms grace window, and monitors remote `getevent` over Shizuku+ to toggle Writing vs Standby on hover double-click. Also guards Direct Boot prefs (`UserManager.isUserUnlocked`) and fixes S Pen overlay drag jitter-lock.

### Zoom-Box, Color Studio and Precision Tools
- Zoom-Box for phone math: Tap `ZOOM` on row 2 for a 3x magnified strip that scales strokes into the box above and auto-advances past 72% width, with Android 13+ `MotionEvent.FLAG_CANCELED` palm rejection.
- Live Screen Eyedropper and Palette Engine: Sample colors straight from screen content through a floating loupe with color variations and palette controls.
- 1-tap Screen + Ink save, Lecture PDF and Samsung Notes: Tap Save on row 1 to capture the live screen plus your ink, then tap `+ PDF` to append pages to a disk-backed Lecture PDF (0 MB kept in RAM between slides; long-press Save to export) or `+ NOTES` to add straight into an existing Samsung Notes notebook.
- Multi-page sheets and Hide Ink: Keep multiple vector pages (`< P1/N >` + `+ PAGE`), export non-blank pages to PDF, hide ink with touch passthrough, and drag or tuck the dock to a screen edge.

### InkBeam Cross-Device Sharing and Optional Circle-to-Solve AI
- InkBeam: Share screenshots straight into InkGlass as an on-canvas backdrop using parallel relay failover, with strict public/private relay separation, persisted `lastLoadedBeamId`, and freshness/size gates so stale beams never hijack Volume-key opens. Public Edition includes a custom InkBeam relay URL field, a live `Test Beam` button in Config, and a zero-dependency self-hosted relay (`python worker/inkbeam_relay.py`) you can run on any laptop or Termux device on your Wi-Fi.
- Optional Circle-to-Solve AI: Circle a problem and tap `AI` on row 2 to stream step-by-step responses (`Solve`, `Explain`, `Check`, `OCR`) with specialized mode pipelines, S Pen-draggable floating popups, freeform handoff clamped to symmetric screen margins, and optional Android `TextToSpeech`.
- Public Edition onboarding: Open `Config` to tap `Free Key ↗` (opens Google AI Studio) and run `Test AI` (a zero-token live check) before closing setup, or deploy `worker/inkglass-ai-worker.js` to Cloudflare Workers (`@cf/google/gemma-4-26b-a4b-it`). Keys stay on the device.

## License
MIT ([LICENSE](LICENSE))
