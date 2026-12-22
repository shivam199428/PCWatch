param(
    [string]$Version = "0.5.0"
)

$ErrorActionPreference = "Stop"
$RootDir = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$BuildDir = Join-Path $RootDir "build\windows"
$DeployDir = $PSScriptRoot
$OutMsi = Join-Path $BuildDir "PCWatch-Agent-Setup-$Version.msi"
$WixExe = "C:\Program Files\WiX Toolset v7.0\bin\wix.exe"

if (-not (Test-Path $WixExe)) {
    throw "WiX Toolset CLI not found at $WixExe"
}

Write-Host "Building Windows binaries (amd64)..."
Push-Location $RootDir
try {
    $env:GOOS = "windows"
    $env:GOARCH = "amd64"
    & "D:\Program Files\Go\bin\go.exe" build -trimpath -ldflags="-s -w" -o (Join-Path $BuildDir "pcwatch-agent.exe") .\cmd\pcwatch-agent
    if ($LASTEXITCODE -ne 0) { throw "go build pcwatch-agent.exe failed" }
    & "D:\Program Files\Go\bin\go.exe" build -trimpath -ldflags="-s -w" -o (Join-Path $BuildDir "pcwatch-notifier.exe") .\cmd\pcwatch-notifier
    if ($LASTEXITCODE -ne 0) { throw "go build pcwatch-notifier.exe failed" }
} finally {
    Remove-Item Env:GOOS, Env:GOARCH -ErrorAction SilentlyContinue
    Pop-Location
}

Write-Host "Building MSI with WiX Toolset..."
& $WixExe build `
    -arch x64 `
    -ext WixToolset.Util.wixext `
    -d "BuildDir=$BuildDir" `
    -d "DeployDir=$DeployDir" `
    -o $OutMsi `
    (Join-Path $DeployDir "PCWatchAgent.wxs")
if ($LASTEXITCODE -ne 0) { throw "wix build failed" }

$hash = (Get-FileHash -Path $OutMsi -Algorithm SHA256).Hash
Write-Host "MSI built: $OutMsi (SHA256: $hash)"
