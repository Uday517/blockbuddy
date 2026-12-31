$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Write-Host "==> Building zero-dependency BlockBuddy Windows binary..."
Push-Location "$RootDir\desktop"
cargo build --release
Pop-Location

$InstallDir = "$env:LOCALAPPDATA\BlockBuddy"
New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
Copy-Item "$RootDir\desktop\target\release\blockbuddy.exe" "$InstallDir\blockbuddy.exe" -Force

Write-Host "==> Installing Windows ONLOGON background task..."
& "$InstallDir\blockbuddy.exe" install-service

Write-Host "==> Syncing Always-On Safe Browsing to Windows hosts file..."
& "$InstallDir\blockbuddy.exe" sync-hosts

Write-Host ""
Write-Host "BlockBuddy installed on Windows!"
Write-Host "  Binary:    $InstallDir\blockbuddy.exe"
Write-Host "  Dashboard: http://127.0.0.1:48271"
Write-Host "  CLI:       $InstallDir\blockbuddy.exe status"
