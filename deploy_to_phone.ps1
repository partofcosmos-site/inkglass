param(
    [string]$Device = ""
)
$ErrorActionPreference = "Stop"
Write-Host "=== Building InkGlass arm64-v8a Release APK ===" -ForegroundColor Cyan
if (Test-Path ".\gradlew.bat") {
    .\gradlew.bat assembleRelease
} else {
    gradle assembleRelease
}

$apk = Get-ChildItem "app\build\outputs\apk\release\*arm64-v8a*.apk" | Select-Object -First 1
if (-not $apk) { $apk = Get-ChildItem "app\build\outputs\apk\release\*.apk" | Select-Object -First 1 }
if (-not $apk) { throw "Release APK not found!" }

Write-Host "Built APK: $($apk.FullName) ($([math]::Round($apk.Length / 1MB, 2)) MB)" -ForegroundColor Green

$adbArgs = @()
if ($Device -ne "") { $adbArgs += @("-s", $Device) }

Write-Host "=== Installing onto Galaxy device (--user 0) ===" -ForegroundColor Cyan
& adb @adbArgs install --user 0 -r -g $apk.FullName
& adb @adbArgs shell appops set com.dualplane.inkglass SYSTEM_ALERT_WINDOW allow
& adb @adbArgs shell appops set com.dualplane.inkglass ACCESS_RESTRICTED_SETTINGS allow
& adb @adbArgs shell dumpsys deviceidle whitelist +com.dualplane.inkglass
& adb @adbArgs shell monkey -p com.dualplane.inkglass -c android.intent.category.LAUNCHER 1
Write-Host "=== InkGlass deployed and launched! Zero background daemon when closed. ===" -ForegroundColor Green
