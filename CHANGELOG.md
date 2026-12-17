# Changelog

All notable changes to **InkGlass** live here.

## [6.7.0] - 2026-12-17
### Fixed
- **Zero-Malformed AI Output (`MathMarkdownFormatter.kt`):** Built a recursive, brace-aware LaTeX-to-Unicode parser and native Android `SpannableStringBuilder` Markdown renderer for AI Studio. Raw LaTeX commands (`\frac`, `\dfrac`, `\sqrt`, `\left`/`\right`, `\mathbf`, `\text`, `\,`, `^{...}`, `_{...}`, `\vec`, `\hat`, `\bar`, `\boxed`, environments, and full Greek/calculus/logic symbol sets) now render cleanly into readable Unicode math (e.g. `∫₀³ x² dx = [x³/3]₀³ = 27/3 = 9`), and Markdown headings, **bold**, *italic*, `inline code`, fenced code blocks, bullets, numbered steps, and tables render with crisp styled spans instead of raw punctuation.
- **Mode-Aware LaTeX Preservation:** `∑ Clean LaTeX` mode and the `To LaTeX` follow-up now preserve copy-ready raw LaTeX verbatim instead of stripping `$` delimiters or mangling commands.
- **Removed Deprecated Model (HTTP 404):** Removed `gemini-2.5-flash` from `InkAiClient`'s failover cascade and tightened `SYSTEM_PROMPT` to keep Gemini 3 responses clean and compact by default.
- **Natural Voice TTS Readout:** Added `MathMarkdownFormatter.toSpeakableText()` so Android `TextToSpeech` reads math symbols cleanly ("square root of", "pi", "integral of", "degrees") instead of stumbling over raw Markdown or LaTeX tokens.

## [6.6.0] - 2026-12-17
### Added
- **Hideable Top Floating Bar (Edge-Peek Handle):** Added a 1-tap `HIDE` pill on Row 2 (and upgraded the Row-1 collapse button) to tuck the entire top floating bar cleanly off-screen into a whisper-thin `18dp x 74dp` translucent edge handle. Tap the edge handle to restore the bar, drag it vertically along either edge, or long-press it to toggle `DRAW <-> SCROLL` without even opening the bar.
- **Native 1-Tap Voice Talk in AI Studio (`SpeechRecognizer`):** Added a glowing microphone button right in the AI Studio input bar. Tap to speak your question live with real-time partial transcription; when you stop speaking, InkGlass auto-submits your question with the screen+ink image and auto-reads the answer back via Android `TextToSpeech`.

### Fixed
- **Circle-to-Solve AI speed & default mode:** Switched the default AI Studio mode from `Red-Pen Grade` to `Circle & Solve`, raised capture resolution to `1600px` JPEG for sharp small math text, and added `thinkingConfig.thinkingBudget = 512` with `maxOutputTokens = 4096` so `gemini-3-flash-preview` streams its first visible token fast instead of burning tokens on hidden thinking.

## [6.0.0] - 2026-12-16
### Added
- **Zero-Clutter Invisible Hardware Triggers (0 floating buttons when closed):**
  - Headless `InkGlassToggleActivity` (`Theme.NoDisplay`) + `Toggle InkGlass` launcher/shortcut alias for instant zero-flicker wake from Samsung Side Key double-press, Good Lock One Hand Operation+, RegiStar Back-Tap, or Pentastic (`Hold S-Pen Button + Double-Tap`).
  - Simultaneous `Vol Up + Vol Down` quick chord (`<140ms`) via Accessibility key filtering with transparent single-tap volume replay so regular volume buttons keep working normally.
  - Dynamic Samsung `com.samsung.pen.INSERT` receiver (`RECEIVER_EXPORTED`) for S-Pen detach auto-open / insert auto-hide, plus optional invisible 18dp corner stylus hover-wake on EMR tablets.
  - Upgraded `OverlayTileService` (`ACTIVE_TILE` + `TOGGLEABLE_TILE`) that automatically collapses the One UI Quick Settings shade on tap.
- **Mobile STEM Auto-Advancing Zoom-Box (`ZOOM` on Row 2):**
  - Docked 3x magnifier writing strip mapped to a live dashed cyan target box on the main canvas so finger-writing dense equations on 6.7" phones stays clean and readable.
  - Auto-advances smoothly when a stroke passes 72% width (preserving a 25% left anchor) plus `←`, `→`, `↑`, `↓`, and `↵ Line` carriage-return controls.
- **Android 13+ Hardware Palm Rejection:** Checks `MotionEvent.FLAG_CANCELED` on pointer lift so palm touches are cleanly dropped instead of leaving smudges.
- **Free-Tier Circle-to-Solve AI (`✦ AI` on Row 2, Zero WebSockets):**
  - Captures screen + handwritten ink (1280px JPEG) and streams step-by-step answers over stateless HTTP/2 SSE with automatic model failover (`gemini-3.8-flash` -> `gemini-3.5-flash-lite` -> `gemini-2.5-flash` or optional self-hosted Cloudflare Worker with `@cf/google/gemma-4-26b-a4b-it`).
  - Includes quick `Solve`, `Explain`, `Check`, and `OCR` chips, readable Unicode math formatting, and sentence-chunked Android `TextToSpeech` voice readout.
  - Ships a deployable free-tier Cloudflare Worker template in `worker/inkglass-ai-worker.js`.

## [5.0.0] - 2026-12-16
### Added
- **Multi-page background sheets:** Added a compact page bar (`< P1/N >` and `+ PAGE`) right on the dock. When a page fills up, tap `+ PAGE` to keep it saved in the background and start a clean page. Flip back anytime to review or keep editing, or export all non-empty pages to a single multi-page PDF (`PDF ALL` or long-press Save).
- **Row-1 Hide Ink (Eye) with auto-passthrough:** Moved the Eye toggle directly onto Row 1 of the dock. Hiding your writing automatically enables touch passthrough so you can read and scroll underneath, then restores your previous mode when you unhide.
- **Drag-anywhere dock (`DraggableDockLayout`):** Dragging >10dp anywhere on the dock (outside the width/opacity sliders) moves the whole toolbar smoothly instead of forcing you to hit a tiny grip icon.

### Fixed
- **Blank save guard:** Blocked Transparent PNG, Cutout, SVG, and PDF exports from saving empty canvases and wired clean Unicode symbols (`✓`, `✕`, `•`) in the Capture HUD.
- **Wired all Edge Tools in the Studio Popover:** Fixed the missing Edge Tools row so Fountain, Laser, Spotlight, Redact, Step Callouts, 2.6s Vanishing Ink, App-Pin, and Tight Cutout are all visible and active.
- **Removed the raw bottom-right resize triangle:** Hid the Glass Pad resize handle cleanly in full-screen mode (`View.GONE`) and replaced it with a proper rounded resize pill only when Glass Pad mode is active.

## [4.0.0] - 2026-12-16
### Added
- Promoted 1-tap Save onto Row 1 of the dock and replaced Android 17 / One UI suppressed Toasts with a native in-overlay Capture HUD (140ms shutter flash, thumbnail, Share/Open/Crop).
- Added Spotlight Dimmer, Privacy Redact Bar, Numbered Step Callouts, App-Pinned persistent vector sheets (`InkSheetStore.kt`), Tight Ink Cutout export, and 2.6s Vanishing Ink.

## [3.0.0] - 2026-12-16
### Added
- Liquid-ink filled Catmull-Rom ribbons (`LiquidInkBuilder.kt`), live vector arrows, auto-straight horizontal highlighter, on-demand style popover, and live tri-state Accessibility binding.

## [2.0.1] - 2026-12-16
### Added
- Custom vector `IconChipView` dock, Edge-Snap Mini-Orb, 45-deg Fountain nib, Neon Laser bloom, and live Eraser cursor ring.

## [1.0.2] - 2026-12-16
### Fixed
- Fixed Android 15-17 `MotionEventPredictor` service context crash via `createWindowContext()` and clamped toolbar drag bounds.
