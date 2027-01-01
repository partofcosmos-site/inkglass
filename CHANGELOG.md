# Changelog

All notable changes to **InkGlass** live here.

## [14.12.0] - 2027-01-01
- Added **10-Min Replay** card (`RecallClient.kt`) in `MainActivity` that automatically detects an active on-device rolling video recall daemon (`127.0.0.1:18781`), shows live buffered coverage, and exports `30s` / `2m` / `5m` / `10m` `.mp4` clips directly into `Movies/DualPlane` (Gallery-indexed) and opens them in the native Video Player. Stays completely hidden on devices without a local recall daemon.
- Added Robolectric unit test `InkGlassV1412RecallTest` verifying status and export JSON parsing.

## [14.11.0] - 2026-12-31
### Added
- Zero-RAM persistent Lecture PDF (`LecturePdfStore.kt`, versionCode 67): Tap `+ PDF` on the capture bar after saving a Screen + Ink shot to append it as a compressed JPEG to disk (`filesDir/lecture_pdf_pages/`) with 0 MB retained in RAM across slides. Long-press Save to stream pages 1-by-1 into a single PDF in `Documents/InkGlass`.
- 1-tap Samsung Notes "Add to existing note" (`InkExporter.sendToSamsungNotes`): Added `+ NOTES` on the capture bar targeting `com.samsung.android.app.notes/.memolist.MemoPickerActivity` for both images and PDFs, with automatic fallback to Android's share sheet on non-Samsung devices.
- Robolectric unit test (`InkGlassV1411LectureExportTest.kt`): Verifies disk append, streaming PDF build, and cleanup.

## [14.10.0] - 2026-12-31
### Added
- Zero-dependency self-hosted InkBeam v3 relay (`worker/inkbeam_relay.py`, versionCode 66): Pure Python 3 stdlib relay (`python worker/inkbeam_relay.py`) implementing `/inkglass/beam/meta`, `/inkglass/beam/push`, `/inkglass/beam/latest`, and `/inkglass/beam/clear` in memory with a 12 MB safety cap and automatic LAN IP printout so public users can run cross-device InkBeam on their own Wi-Fi without cloud accounts or extra packages.
- Public transport unit tests (`InkGlassV1410PublicTest.kt`): Added JUnit coverage for InkBeam URL normalization, transport classification, and self-hosted relay JSON parsing.

## [14.9.0] - 2026-12-31
### Added & Fixed
- Persistent public release signing (versionCode 65): Replaced ephemeral GitHub Actions debug signing with a persistent release keystore in CI and added `apksigner verify --print-certs` verification so public APK upgrades install cleanly over older releases without "App not installed" signature conflicts.
- Universal + arm64-v8a APK builds: Enabled `isUniversalApk = true` alongside the lean `arm64-v8a` split so both modern 64-bit devices and emulators/other ABIs install cleanly.
- Public Edition onboarding and live diagnostics (`MainActivity.kt`, `InkAiClient.kt`): Added clear `Offline tools ready` status, a 1-tap `Free Key ?` shortcut to Google AI Studio, a zero-token `Test AI` live connection check, and an `InkBeam` custom relay URL field with live `Test Beam` probing.

## [14.8.1] - 2026-12-30
### Fixed
- Direct Boot safety (versionCode 64): Guarded `InkSettings` preference reads and `AirCommandSuppressor` recovery until `UserManager.isUserUnlocked` so pre-unlock boot events never crash or corrupt state.

## [14.8.0] - 2026-12-30
### Fixed
- S Pen overlay drag jitter-lock and Beam Obsidian Hardware Console polish (versionCode 63): Eliminated S Pen overlay drag jitter-lock and cleaned up the Beam console UI.

## [14.7.3] - 2026-12-27
### Added & Fixed
- **Shizuku S Pen Evdev Hover Double-Click (`ShizukuSpenEvdevMonitor`):** Added remote `getevent` monitoring over Shizuku+ (versionCode `62`) to toggle Writing ↔ Standby on hover double-click, using the 0-arg `ShizukuRemoteProcess.waitFor()` signature, trusting `Settings.System.putInt` return values without stale `NameValueCache` readback, and tracking/reaping the remote `getevent` PID cleanly when the overlay closes.

## [14.7.2] - 2026-12-27
### Fixed
- **OS-Level Samsung Air Command Suppression:** Suppresses `air_cmd_with_pen_button` via Shizuku (trusting `exit_code=0` without stale `NameValueCache` readback) and fixes hover double-click toggle state handling.

## [14.7.1] - 2026-12-27
### Fixed
- **Beam Auto-Receive Anti-Hijack & Air Command Grace Window:** Prevented stale Beam photos from hijacking Volume-key opens and added a 600ms Air Command grace window with auto-dismiss during S Pen double-click.

## [14.7.0] - 2026-12-27
### Added
- **Beam Parallel Failover & Specialized AI Pipelines:** Added parallel InkBeam relay failover (handling nullable `lastBeamConnected`), strict public/private relay separation, specialized AI mode pipelines, and freeform floating AI handoff clamped inside symmetric screen margins.

## [14.6.0 - 14.6.1] - 2026-12-27
### Added & Fixed
- **S Pen Edition:** Native S Pen coexistence, zero-conflict mode-switch gestures (`SMART_HYBRID` default), and instant Press-2 double-click handling to avoid Air Command hijacks.

## [14.5.0 - 14.5.2] - 2026-12-26
### Added & Fixed
- **Live Screen Eyedropper & Palette Engine (`EyedropperLoupeView`):** Sample colors straight from screen content with color variation/palette controls.
- **S Pen Popup Routing & AI Model Cascade:** Added universal S Pen click/drag/hover routing across all secondary popups, S Pen-draggable AI popup, InkBeam Studio UI polish, and replaced retired `gemini-2.5` models with the live-verified Gemini 3.5/3.8/4 cascade.

## [14.2.0 - 14.4.0] - 2026-12-25
### Changed
- Iterated on tablet accidental-erasure guards and segment-crossing Scribble-to-Erase (`v14.2.0`–`v14.3.0`), then disabled Scribble-to-Erase in `v14.4.0` while keeping the S Pen barrel-button and manual eraser.

## [12.3.0] - 2026-12-21
### Added ? InkBeam Instant Cross-Device Photo & Screenshot Sharing
- **Zero-Flicker Android Share Target (`InkGlassBeamActivity.kt`, `AndroidManifest.xml`):** Share any screenshot, Photo Editor crop, or gallery image -> tap **"Beam to InkGlass"** to compress (`<=1920px` JPEG) and push in `<250ms` without leaving your video or switching apps.
- **Zero-Dependency DualPlane Relay Cascade (`InkBeamClient.kt`):** Automatically routes via ADB reverse (`127.0.0.1:18802`), local Wi-Fi LAN (`<LAN_IP>:18802`), or Tailscale (`<TAILSCALE_IP>:18802`) with custom relay URL support.
- **On-Canvas Photo Backdrop Layer (`InkCanvasView.kt`, `DualWindowOverlayHost.kt`):** Beamed photos render cleanly beneath your ink strokes with studio dark matte framing and are automatically included in **Circle-to-Solve AI** and **PNG Exports**.
- **1-Tap Dock `? Beam` + Zero-Idle Auto-Receive (`DualWindowOverlayHost.kt`):** Tap `? Beam` to pull/clear the latest beamed photo, long-press `? Beam` to beam your current screen+ink to your other device, and auto-receive peer beams while the overlay is visible (0% idle background polling).

## [12.0.0] - 2026-12-20
### Added — Phone-First Zero-Toggle Gestures & Instant Eraser Overhaul
- **Zero-Toggle 2-Finger Scroll Passthrough + Multi-Finger Undo/Redo (`InkCanvasView.kt`, `InkAccessibilityService.kt`, `accessibility_service_config.xml`):** Stay in Draw mode continuously — drag with **2 fingers** to natively scroll any underlying app (`dispatchGesture` + brief passthrough window, cancelling tiny `<260ms` accidental ink starts), **2-finger tap** for instant Undo, and **3-finger tap** for instant Redo.
- **Scribble-to-Erase / Scratch-Out (`ScribbleEraserDetector.kt`, `InkCanvasView.kt`):** Pure-Kotlin zero-ML detector recognizes fast back-and-forth zig-zags (`>= 3` sharp reversals) over existing strokes and erases every intersected stroke in one coalesced undo step with haptic confirmation — zero tool switching required on finger-only phones.
- **Hardware Volume-Down Barrel-Button Eraser (`InkAccessibilityService.kt`, `InkCanvasView.kt`):** While the overlay is visible, hold **Volume Down** (mid-stroke or `>= 155ms`) to instantly switch to Eraser with glowing ring and zero volume HUD; release to snap right back to Pen. Quick-tap still lowers volume; Vol Up + Vol Down chord still toggles overlay.
- **1-Motion Directional Edge Flicks (Removed Split-Bezel Toggle Sheet) (`DualWindowOverlayHost.kt`):** Eliminated the clunky split-bezel bottom toggle zone. **Tap** the sleek edge handle to restore the dock; **Flick Inward** to toggle Instant Eraser ↔ Pen; **Flick Up** to Undo; **Flick Down** to toggle Draw ↔ Scroll; **Slow Drag** to reposition along bezel.

## [11.2.0] - 2026-12-20
### Added & Fixed
- **Persistent Bezel Side & Thumb-Height Memory (`InkSettings.kt`, `DualWindowOverlayHost.kt`):** Remembers your chosen left/right bezel side and proportional vertical thumb height (`Y` fraction) across Hide/Show cycles and overlay restarts, with natural right-thumb default on centered docks.
- **Unblocked Cross-Screen Edge Drag vs Quick Inward Flick (`DualWindowOverlayHost.kt`):** Fixed a drag conflict where dragging the hidden handle horizontally across the screen to the opposite bezel was intercepted mid-drag by the inward-flick expand gesture. Quick short inward flicks (`36dp..42%` width, `<=340ms`) still expand the full dock, while dragging past the screen midpoint cleanly docks and saves on the opposite bezel.

## [11.1.1] - 2026-12-20
### Added & Hardened
- **Orientation & Split-Screen Bezel Re-Snap (`DualWindowOverlayHost.kt`, `InkAccessibilityService.kt`, `InkOverlayService.kt`):** Added `reclampForDisplayChange()` wired into `onConfigurationChanged()` so the hidden Split-Bezel Edge Handle stays flush to its left/right bezel and vertically inside safe bounds across portrait/landscape rotations and multi-window resizes.
- **Adversarial Skia QA Coverage (`InkGlassLiveSkiaQaTest.kt`):** Added `v11RotationReclampAndInwardFlickWork()` verifying portrait-to-landscape-to-portrait bezel re-snap, horizontal inward-flick dock restore, and diagonal vertical-slide false-expand rejection.

## [11.1.0] - 2026-12-19
### Added
- **Zero-Footprint Split-Bezel Edge Handle (`GlassControls.kt`, `DualWindowOverlayHost.kt`):** Replaced the plain hidden edge tab with a flush `22dp x 84dp` Obsidian capsule divided into two zones:
  - **Bottom Zone (58%):** Glowing semantic rail + vector mode icon (`DRAW` pen nib + active ink color dot, `SCROLL` vertical arrows, `S PEN` split nib). **1-tap** toggles `DRAW <-> SCROLL` (and auto-unhides Eye-hidden ink) **without expanding the full dock**.
  - **Top Zone (42%):** Inward chevron (`<` / `>`) ? **1-tap** or horizontal inward flick restores the full dock.
  - **Android Edge-Back Shield:** Registers `systemGestureExclusionRects` on API 29+ and uses `10dp` drag slop with magnetic left/right edge snap.
- **Compact Narrow-Phone Row 2 (`DualWindowOverlayHost.kt`):** Adaptive `<420dp` Row 2 pill sizing so the full 2-row dock fits comfortably inside `360dp` portrait screens.

## [11.0.0] - 2026-12-19
### Added
- **OmniRoute Gemini 4 Primary Gateway + Gemini App & Live Handoff (`InkAiClient.kt`, `GeminiAppHandoff.kt`):** Added Tier 1 primary multimodal SSE routing (`G4 Hydro`, `G4 Neon`, `G4 Carbon`) plus 1-tap Gemini App handoff (`FileProvider` PNG + prompt) and Live voice handoff.

## [10.0.0] - 2026-12-18
### Added
- **Visible Page Deletion + Visual Page Manager with Undo (`DualWindowOverlayHost.kt`):** Added inline `-Pg`, visual page drawer with duplicate/delete actions, and 1-tap Undo recovery banner.

## [9.0.0] - 2026-12-17
### Changed
- **Paid-App Flagship UI & UX Redesign (`MainActivity.kt`, `DualWindowOverlayHost.kt`, `AiResultSheetView.kt`):**
  - **Bento Control Center (`MainActivity.kt`):** Rebuilt home screen with a custom-drawn vector calligraphy emblem (`InkEmblemView`), 2-column Bento launch tiles (`Full-Screen` + `Glass Pad`), native smooth `Switch` hardware-wake rows separated by hairline dividers (eliminating legacy `CheckBox`es), and a collapsible `Config` drawer keeping raw API fields hidden until tapped.
  - **Apple PencilKit-Style Monochrome-at-Rest Floating Dock (`DualWindowOverlayHost.kt`):** Replaced rainbow neon resting tool tints with precision `#D1D5DB` monochrome icons that earn color only when active; upgraded the dock to a studio-lit vertical-gradient `22dp` Obsidian Glass capsule with `1dp` specular hairline, frosted edge-peek handle, and refined Row 2 obsidian pills (`?`, `1/1`, `?`, `+ Page`, `Zoom`, `? AI`, `Hide`).
  - **Cohesive AI Studio Header (`AiResultSheetView.kt`):** Refined live-recheck (`?`) to subtle translucent emerald glass and close (`?`) to monochrome Obsidian Glass while preserving 100% of `v7.1.0` stability fixes.

## [8.0.0] - 2026-12-17
### Changed
- **Obsidian Glass Flagship UI Overhaul (`GlassControls.kt`, `MainActivity.kt`, `AiResultSheetView.kt`, `AiHtmlMathRenderer.kt`, `ZoomBoxStripView.kt`, `DualWindowOverlayHost.kt`, `styles.xml`):**
  - Introduced unified `ObsidianGlass` OLED design tokens (`#0B0D12` / `#131720` / `#1B212E`, `1dp` specular hairline borders, restrained `#38BDF8` cobalt-ice active indicators, and 120Hz tactile press feedback).
  - Rebuilt `MainActivity` Control Center from the ground up — eliminated all broken encoding/mojibake glyphs and stale `v6.5` copy, replacing raw checkboxes/inputs with clean OLED cards, tactile CTAs, and live Readiness pills.
  - Refined AI Studio sheet with a centered top drag pill, executive 1-row header, unified pill-shaped follow-up bar (`Mic` + borderless input + `Send`), `52dp` frosted Obsidian Orb, and publication-grade OLED dark editorial KaTeX CSS (preserving 100% of `v7.1.0` software-composited WebView + non-blocking KaTeX loader + `BadTokenException` fixes).
  - Replaced loud neon dock/popover/Zoom-Box borders with subtle Obsidian Glass specular hairlines.

## [7.1.0] - 2026-12-17
### Fixed
- **Eliminated AI Studio Freeze / Deadlock (`DualWindowOverlayHost.kt`):** Restored matching `windowType` on `AiResultSheetView` so `wm.addView()` never throws `BadTokenException` or opens behind the Accessibility drawing canvas on Android 12-17.
- **Zero-Blocking Instant Math Rendering (`AiHtmlMathRenderer.kt`):** Removed render-blocking external CDN `<link>`/`<script>` tags from `<head>`. Local HTML + CSS flexbox math now paints in `<3ms` and upgrades asynchronously to KaTeX 0.16.11 in the background without ever stalling `onPageFinished` or dropping streamed tokens.
- **Zero-ANR Software-Composited WebView + Crisp `Shot` Capture (`AiResultSheetView.kt`):** Enabled `LAYER_TYPE_SOFTWARE` on the lightweight AI card `WebView` (preventing Viz GPU surface deadlocks inside overlay windows and ensuring the 1-tap `Shot` PNG captures rendered math pixels cleanly) plus a 220ms stream watchdog.

## [6.8.0] - 2026-12-17
### Added
- **Textbook KaTeX WebView Math & Markdown Renderer (`AiHtmlMathRenderer.kt`):** Upgraded AI Studio's answer body to a hardware-accelerated Obsidian `WebView` with KaTeX `0.16.11` (auto-cached) plus a 100% offline CSS flexbox math fallback. Stacked fractions, tall auto-sizing brackets, integral bounds, matrices, roots, code blocks, and Markdown tables now render with publication-grade typography and zero floating brackets.
- **3-Tier Brain Selector (`✦ Neon` / `🧠 Deep` / `⚡ Fast`):** Added a 1-tap brain pill right in the AI Studio header. `✦ Neon` (default on personal builds) routes through `gemini-4-hydrogen` with high-IQ `thinkingBudget = 2048` failover; `🧠 Deep` runs `thinkingBudget = 4096` with step-by-step verification; `⚡ Fast` streams instant answers.
- **Native Screenshot Support + 1-Tap `Shot` Button:** Switched `AiResultSheetView`'s overlay window to `TYPE_APPLICATION_OVERLAY` (when overlay permission is granted) so Android / Samsung One UI system screenshots capture the floating AI card natively, and added a 1-tap `Shot` button in the footer to save a crisp PNG of the AI card directly to `Pictures/InkGlass` + clipboard.

### Fixed
- **Zero Floating Brackets Anywhere:** Removed `(` and `)` from Unicode superscript/subscript maps in `MathMarkdownFormatter.kt` so even plain-text Copy never floats parentheses upward.

## [6.7.0] - 2026-12-17
### Fixed
- **Zero-Malformed AI Output (`MathMarkdownFormatter.kt`):** Built a recursive, brace-aware LaTeX-to-Unicode parser and native Android `SpannableStringBuilder` Markdown renderer for AI Studio.
- **Mode-Aware LaTeX Preservation:** `∑ Clean LaTeX` mode and the `To LaTeX` follow-up now preserve copy-ready raw LaTeX verbatim.
- **Removed Deprecated Model (HTTP 404):** Removed `gemini-2.5-flash` from `InkAiClient`'s failover cascade.
- **Natural Voice TTS Readout:** Added `MathMarkdownFormatter.toSpeakableText()` for clean spoken math.

## [6.6.0] - 2026-12-17
### Added
- **Hideable Top Floating Bar (Edge-Peek Handle):** Added a 1-tap `HIDE` pill on Row 2 (and upgraded the Row-1 collapse button) to tuck the entire top floating bar cleanly off-screen into a whisper-thin `18dp x 74dp` translucent edge handle.
- **Native 1-Tap Voice Talk in AI Studio (`SpeechRecognizer`):** Added a glowing microphone button right in the AI Studio input bar with real-time transcription and auto-TTS reply.

## [6.0.0] - 2026-12-16
### Added
- **Zero-Clutter Invisible Hardware Triggers**, **Mobile STEM Auto-Advancing Zoom-Box**, **Android 13+ Hardware Palm Rejection**, and **Free-Tier Circle-to-Solve AI**.

## [5.0.0] - 2026-12-16
### Added
- **Multi-page background sheets**, **Row-1 Hide Ink (Eye) with auto-passthrough**, **Drag-anywhere dock**, and **Blank save guard**.
