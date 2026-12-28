param(
    [string]$Ip = '192.168.2.102',
    [int]$Port = 5555
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Apk = Join-Path $Root 'dist\CM311TvManager.apk'
$Target = "${Ip}:${Port}"

if (-not (Test-Path $Apk)) {
    throw "APK not found at $Apk. Run .\build.ps1 first."
}

Write-Host "Connecting to $Target..."
& adb connect $Target
if ($LASTEXITCODE -ne 0) { throw "adb connect failed" }

Write-Host "Installing $Apk..."
& adb -s $Target install -r -g $Apk
if ($LASTEXITCODE -ne 0) { throw "adb install failed" }

Write-Host "Launching CM311 TV Manager..."
& adb -s $Target shell "am start -n eu.chainfire.supersu/.MainActivity"
Write-Host "Done! Web UI: http://${Ip}:8899  |  DLNA Renderer: CM311 TV 投屏"
