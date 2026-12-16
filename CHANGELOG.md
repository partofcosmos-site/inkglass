# Changelog

All notable changes to **InkGlass** live here.

## [5.0.0] - 2026-12-16
### Added
- **Multi-page background sheets:** Added a compact page bar (`< P1/N >` and `+ PAGE`) right on the dock. When a page fills up, tap `+ PAGE` to keep it saved in the background and start a clean page. Flip back anytime to review or keep editing, or export all non-empty pages to a single multi-page PDF (`PDF ALL` or long-press Save).
- **Row-1 Hide Ink (Eye) with auto-passthrough:** Moved the Eye toggle directly onto Row 1 of the dock. Hiding your writing automatically enables touch passthrough so you can read and scroll underneath, then restores your previous mode when you unhide.
- **Drag-anywhere dock (`DraggableDockLayout`):** Dragging >10dp anywhere on the dock (outside the width/opacity sliders) moves the whole toolbar smoothly instead of forcing you to hit a tiny grip icon.

### Fixed
- **Blank save guard:** Blocked Transparent PNG, Cutout, SVG, and PDF exports from saving empty canvases and wired clean Unicode symbols (`\u2713`, `\u2715`, `\u2022`) in the Capture HUD.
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
