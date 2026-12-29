<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-dark.svg?v=2">
  <source media="(prefers-color-scheme: light)" srcset="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-light.svg?v=2">
  <img alt="inkglass: Native Kotlin screen drawing overlay with S Pen support and 0% idle CPU." src="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-light.svg?v=2" width="100%">
</picture>

# InkGlass

A small screen drawing overlay for Android 12-17 written in Kotlin and native Android Views with hardware-accelerated Canvas. No Compose, no Flutter, no floating button sitting on screen when closed, and 0% idle CPU.

It draws over other apps without taking over `MediaProjection`, so Samsung Screen Recorder still works normally while you write.

## Features (v14.7.3)

### Opening it without a floating orb
- **Vol Up + Vol Down chord (<140ms)**: Press both volume keys together to toggle InkGlass anywhere. Normal single presses pass through.
- **Headless `Toggle InkGlass` activity (`Theme.NoDisplay`)**: Map it to Samsung Side Key double-press, Good Lock One Hand Operation+, RegiStar Back-Tap, or Pentastic.
- **Quick Settings tile**: Toggles the overlay and collapses the shade.
- **S Pen coexistence & hover double-click toggle (`ShizukuSpenEvdevMonitor`)**: Auto-opens on S Pen removal (`com.samsung.pen.INSERT`) or corner hover on EMR tablets, suppresses Samsung Air Command hijacks via `air_cmd_with_pen_button` plus a 600ms grace window, and monitors remote `getevent` over Shizuku+ to toggle Writing ↔ Standby on hover double-click (reaping the remote PID cleanly on overlay close).

### Zoom-Box, Color Studio & Precision Tools
- **Zoom-Box for phone math**: Tap `ZOOM` on row 2 for a 3x magnified strip that scales strokes into the box above and auto-advances past 72% width, with Android 13+ `MotionEvent.FLAG_CANCELED` palm rejection.
- **Live Screen Eyedropper & Palette Engine (v14.5.0)**: Sample colors straight from screen content through a floating loupe with color variations and palette controls.
- **Multi-page sheets & Hide Ink**: Keep multiple vector pages (`< P1/N >` + `+ PAGE`), export non-blank pages to PDF, hide ink with touch passthrough, and drag or tuck the dock to a screen edge.

### InkBeam Cross-Device Sharing & Circle-to-Solve AI
- **InkBeam (v12.3–v14.7.1)**: Share screenshots straight into InkGlass as an on-canvas backdrop using parallel relay failover, with strict public/private relay separation, persisted `lastLoadedBeamId`, and freshness/size gates so stale beams never hijack Volume-key opens.
- **Optional Circle-to-Solve AI**: Circle a problem and tap `AI` on row 2 to stream step-by-step responses (`Solve`, `Explain`, `Check`, `OCR`) with specialized mode pipelines, S Pen-draggable floating popups, freeform handoff clamped to symmetric screen margins, and optional Android `TextToSpeech`.
- Bring your own free Gemini AI Studio key in setup (live-verified Gemini 3.5/3.8/4 cascade), or deploy `worker/inkglass-ai-worker.js` to Cloudflare Workers (`@cf/google/gemma-4-26b-a4b-it`). Keys stay on the device.

## License
MIT ([LICENSE](LICENSE))
