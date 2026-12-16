# Contributing to InkGlass

InkGlass is built around three non-negotiable engineering constraints:
1. **Zero bloat:** Pure Kotlin + Android Views + hardware-accelerated `Canvas` (no Jetpack Compose, no Flutter, no heavy third-party UI kits). Target release APK size: **< 500 KB** (`arm64-v8a`).
2. **0% idle CPU:** Never leave Choreographer callbacks, wake locks, or background daemons running after the overlay is closed with `✕`.
3. **Zero `MediaProjection` hijacking:** Keep full compatibility with Samsung Screen Recorder and Android 14–17 `TYPE_ACCESSIBILITY_OVERLAY`.

## Local Checks Before Opening a PR
```bash
gradle testDebugUnitTest
gradle assembleRelease lintVitalRelease
```
