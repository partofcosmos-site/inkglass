<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-dark.svg?v=2">
  <source media="(prefers-color-scheme: light)" srcset="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-light.svg?v=2">
  <img alt="inkglass: Native Kotlin screen drawing overlay with S Pen support and 0% idle CPU." src="https://raw.githubusercontent.com/partofcosmos-site/inkglass/main/.github/banner-light.svg?v=2" width="100%">
</picture>

# InkGlass

A small screen drawing overlay for Android 12-17 written in Kotlin and native Android Views with hardware-accelerated Canvas. No Compose, no Flutter, no floating button sitting on screen when closed, and 0% idle CPU.

It draws over other apps without taking over `MediaProjection`, so Samsung Screen Recorder still works normally while you write.

## Features (v12.0.0)

### Opening it without a floating orb
- **Vol Up + Vol Down chord (<140ms)**: Press both volume keys together to toggle InkGlass anywhere. Normal single presses pass through.
- **Headless `Toggle InkGlass` activity (`Theme.NoDisplay`)**: Map it to Samsung Side Key double-press, Good Lock One Hand Operation+, RegiStar Back-Tap, or Pentastic.
- **Quick Settings tile**: Toggles the overlay and collapses the shade.
- **S Pen**: Can auto-open when you pull out the S Pen (`com.samsung.pen.INSERT`) or hover in a corner on EMR tablets.

### Zoom-Box for writing math on a phone
Writing small equations with a finger on a phone is annoying. Tap `ZOOM` on row 2 to open a 3x magnified strip at the bottom. Write there and InkGlass scales your strokes into the box above, auto-advancing right past 72% width with a 1-tap line return. Uses Android 13+ `MotionEvent.FLAG_CANCELED` for palm rejection.

### Optional Circle-to-Solve AI
Circle a problem and tap `AI` on row 2 to capture the screen + ink and stream a step-by-step response (`Solve`, `Explain`, `Check`, `OCR`) with optional Android `TextToSpeech` readout.
- Bring your own free Gemini AI Studio key in setup, or
- Deploy `worker/inkglass-ai-worker.js` to Cloudflare Workers (`@cf/google/gemma-4-26b-a4b-it`). Keys stay on the device.

### Multi-page sheets & Hide Ink
- Keep multiple vector pages in the background (`< P1/N >` + `+ PAGE`) and export non-blank pages to a single PDF.
- Tap the eye button on row 1 to hide ink and pass touches through so you can scroll underneath.
- Drag the dock anywhere or collapse it to a screen edge while active.

## License
MIT ([LICENSE](LICENSE))
