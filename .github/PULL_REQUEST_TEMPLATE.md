## Summary

## Verification Checklist
- [ ] `gradle testDebugUnitTest` passes
- [ ] `gradle assembleRelease lintVitalRelease` passes cleanly
- [ ] Release `arm64-v8a` APK remains lightweight (< 500 KB)
- [ ] Verified 0% idle CPU / Choreographer cleanup on `✕` close
