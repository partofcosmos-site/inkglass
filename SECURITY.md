# Security Policy

InkGlass operates 100% locally on-device with zero network permissions, zero telemetry, and zero cloud sync.

- **Accessibility Service Scope:** `InkAccessibilityService` is used strictly for `TYPE_ACCESSIBILITY_OVERLAY`, Android 14–17 `SOURCE_STYLUS` input splitting, and user-initiated `takeScreenshot()` composite exports. It does not read screen text, inspect passwords, or log user input.
- **Reporting Issues:** Please open a GitHub Security Advisory or issue without sharing personal screenshots or device identifiers.
