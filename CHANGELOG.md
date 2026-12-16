# Changelog

All notable changes to **InkGlass** are documented in this file.

## [4.0.0] — 2026-12-16
### Added
- **1-Tap Primary-Dock Save + Native In-Overlay Capture HUD (`DualWindowOverlayHost.kt`, `InkExporter.kt`):**
  - Promoted a glowing Emerald **Save (`SHOT`)** button directly onto Row 1 of the Primary Dock (tap for Composite Screenshot / Transparent PNG; long-press for Tight Ink Cutout PNG).
  - Replaced silently-suppressed Android 17 / One UI background `Toast` notifications with a **Native In-Overlay Capture HUD Card** rendered inside InkGlass's own overlay window, featuring a 140ms shutter flash, live thumbnail preview, saved dimensions (or explicit error message), and 1-tap **SHARE**, **OPEN**, and **CROP** actions.
  - Added **Tight Ink Cutout Export (`exportTightCutoutPngAsync`)** that automatically computes exact stroke bounding boxes (+32px padding) to export cropped ink stickers or cropped screen+ink regions without dead space.
- **5 "Unfair Edge" Annotation Superpowers (`InkCanvasView.kt`, `StrokeModels.kt`, `InkSheetStore.kt`):**
  - **Cinema Spotlight Dimmer (`BrushType.SPOTLIGHT`):** Drag to highlight any region of the screen while smoothly dimming everything outside (`PorterDuff.Mode.DST_OUT`) with a luminous rim.
  - **Privacy Redact Bar (`BrushType.REDACT`):** Instant opaque obsidian blackout bar with subtle diagonal security hatching — permanently masks secrets, tokens, names, or numbers directly in exported screenshots.
  - **Auto-Incrementing Numbered Step Callouts (`BrushType.CALLOUT`):** Tap to drop crisp numbered badges (`1`, `2`, `3`…) or drag to attach a vector leader arrow for instant bug reports and visual tutorials.
  - **App-Pinned Per-App Persistent Vector Sheets (`InkSheetStore.kt` + `InkAccessibilityService.kt`):** Automatically persists editable vector strokes (`ink_sheets_v4.json`, up to 20 sheets) across sessions, and optionally pins separate annotation layers to each foreground app package (`Global` vs `Pinned to: <App>`).
  - **Presenter 2.6s Vanishing Ink (`ephemeralFadeMs`):** Toggle fade mode so strokes automatically dissolve after 2.6 seconds during screen recordings, demos, and live walkthroughs.

### Fixed
- Fixed Save appearing unresponsive on Android 17 / One UI where background `Toast` confirmations were silently dropped and `MediaStore` insert failures returned silently without surfacing errors.
- Updated SVG export to serialize Spotlight masks, Redact bars, and Numbered Step Callouts with leader arrows.

## [3.0.0] — 2026-12-16
### Added
- **Liquid-Ink Filled Ribbons (`LiquidInkBuilder.kt`):** Centripetal Catmull-Rom subdivision with smoothstep tapers, 45° Fountain nib projection, and cached single-pass `Paint.Style.FILL` geometry.
- **Smart Geometry (`ShapeSnapper.kt`):** Dedicated Live Vector Arrow brush (`BrushType.ARROW`), single-stroke arrowhead hook snap, laser-straight horizontal Highlighter auto-straightener, and ±4.5° H/V axis-lock magnets.
- **Single-Bar Liquid-Glass Dock & On-Demand Studio Popover (`GlassControls.kt`):** Prominent Row-1 `DRAW` / `SCROLL` / `S PEN` pill, live S-curve stroke preview, continuous Size (`1.5–32px`) & Opacity (`15–100%`) sliders, auto-dismiss on draw, and long-press Edge-Snap Orb passthrough toggle.
- **Tri-State Accessibility Binding (`InkAccessibilityService.kt` + `MainActivity.kt`):** Live `BOUND` / `ENABLED_NOT_BOUND` / `DISABLED` status across `AccessibilityManager`, `Settings.Secure`, and service bind listeners.

### Fixed
- Fixed Glass Pad dead-window bug on S Pen devices by forcing touchable mode when entering Glass Pad.
- Aligned toolbar hit-testing with `FLAG_LAYOUT_IN_SCREEN` and routed hover events via `dispatchGenericMotionEvent`.
- Normalized `motionEventSources = 0` on connect and stopped fallback `InkOverlayService` cleanly before showing `TYPE_ACCESSIBILITY_OVERLAY`.

## [2.0.1] — 2026-12-16
### Added
- Custom vector `IconChipView` dock, Edge-Snap Mini-Orb collapse mode, 45° Fountain Pen, 3-layer Neon Laser bloom, live Eraser cursor ring, Hide/Show Ink Eye, and Obsidian Control Center UI.
### Fixed
- Guarded `MainActivity.refreshStatus()` during headless `auto_launch` intents (`UninitializedPropertyAccessException`).
- Fixed divider width stretching the dock past portrait bounds.

## [1.0.2] — 2026-12-16
### Fixed
- Fixed Android 15–17 `MotionEventPredictor` service context crash via `createWindowContext()`.
- Switched 1-Euro filter to hardware `MotionEvent.eventTime` timestamps and added `onDetachedFromWindow()` Choreographer cleanup.
- Clamped toolbar drag coordinates to `currentWindowMetrics.bounds`.

## [1.0.1] — 2026-12-15
### Fixed
- Replaced broken transparent-layer `BlendMode.MULTIPLY` highlighter with single-pass `BlendMode.SRC_OVER`.
- Upgraded eraser to segment-distance hit-testing (`distPointToSegmentSq`) with coalesced Undo commands.
- Eliminated double-drawn strokes in `AccessibilityService.takeScreenshot()` composite exports and moved PNG/SVG/PDF encoding off the main thread.
