param(
    [string]$RepoName = "inkglass",
    [string]$Visibility = "public",
    [string]$ApkPath = ""
)
$ErrorActionPreference = "Stop"

if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw "git is not installed or not in PATH." }
if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { throw "GitHub CLI (gh) is not installed. Run: winget install GitHub.cli" }

if (-not (Test-Path ".git")) {
    git init -b main
}
git add .
git commit -m "feat: InkGlass v3.0.0 — Liquid-Ink overlay, single-bar glass dock, Android 14-17 Accessibility"

Write-Host "Creating GitHub repository '$RepoName' ($Visibility) and pushing main..." -ForegroundColor Cyan
gh repo create $RepoName --$Visibility --source=. --remote=origin --push --description "Ultra-lightweight native Kotlin liquid-glass screen ink overlay for Android 14-17 (S Pen & 120Hz touch, 447 KB APK, 0% idle CPU)"

git tag -f v3.0.0
git push -f origin v3.0.0

if ($ApkPath -ne "" -and (Test-Path $ApkPath)) {
    Write-Host "Publishing v3.0.0 release with local APK..." -ForegroundColor Green
    gh release create v3.0.0 $ApkPath --title "InkGlass v3.0.0 — Liquid-Ink & Single-Bar Dock" --generate-notes
} else {
    Write-Host "Pushed tag v3.0.0 — GitHub Actions CI will automatically build, test, and attach the arm64-v8a APK to the v3.0.0 Release!" -ForegroundColor Green
}
