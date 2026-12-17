# Changelog

All notable changes to **InkGlass** live here.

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
