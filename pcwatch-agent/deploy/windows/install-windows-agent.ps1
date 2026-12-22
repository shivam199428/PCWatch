<#
.SYNOPSIS
    Installs or upgrades PCWatch Monitoring Agent via MSI with configuration validation and optional enrollment.
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$MsiPath,
    [string]$ServerUrl = "",
    [string]$TokenFile = "",
    [switch]$InteractiveEnroll,
    [string]$EnrollmentToken = "",
    [string]$CaCertPath = "",
    [string]$LogPath = "C:\ProgramData\PCWatch\logs\msi-install.log"
)

$ErrorActionPreference = "Stop"
if (-not (Test-Path $MsiPath)) {
    throw "MSI file not found: $MsiPath"
}

$DataRoot = "C:\ProgramData\PCWatch"
New-Item -ItemType Directory -Force -Path "$DataRoot\config", "$DataRoot\state", "$DataRoot\logs" | Out-Null

# Pre-configure if ServerUrl is provided (without overwriting existing credentials/state)
if ($ServerUrl -ne "") {
    if (-not $ServerUrl.StartsWith("https://")) {
        throw "ServerUrl must use https:// (insecure HTTP is prohibited)"
    }
    $cfgPath = "$DataRoot\config\agent-config.json"
    $cfg = if (Test-Path $cfgPath) { Get-Content $cfgPath -Raw | ConvertFrom-Json } else {
        [PSCustomObject]@{
            agentVersion         = "0.5.0-phase5"
            stateDir             = "$DataRoot\state"
            logDir               = "$DataRoot\logs"
            collectionIntervalNs = 60000000000
            collectionTimeoutNs  = 10000000000
            metricsEnabled       = $true
            maxLogSizeMb         = 10
            maxLogBackups        = 5
        }
    }
    $cfg | Add-Member -NotePropertyName serverUrl -NotePropertyValue $ServerUrl -Force
    if ($CaCertPath -ne "") {
        $cfg | Add-Member -NotePropertyName caCertPath -NotePropertyValue $CaCertPath -Force
    }
    $cfg | ConvertTo-Json -Depth 5 | Set-Content -Path $cfgPath -Encoding UTF8
}

Write-Host "Running silent MSI install/upgrade..."
$proc = Start-Process -FilePath "msiexec.exe" -ArgumentList @("/i", "`"$MsiPath`"", "/qn", "/norestart", "/l*v", "`"$LogPath`"") -Wait -PassThru
if ($proc.ExitCode -ne 0 -and $proc.ExitCode -ne 3010) {
    throw "msiexec failed with exit code $($proc.ExitCode). Inspect $LogPath"
}

$AgentExe = "${env:ProgramFiles}\PCWatch\pcwatch-agent.exe"
& $AgentExe validate-config
if ($LASTEXITCODE -ne 0) {
    throw "Configuration validation failed after MSI installation"
}

if (($InteractiveEnroll -or $TokenFile -ne "" -or $EnrollmentToken -ne "") -and $ServerUrl -ne "") {
    Write-Host "Enrolling agent with PCWatch server..."
    $tempTokenFile = $null
    try {
        $effectiveTokenFile = $TokenFile
        if ($effectiveTokenFile -eq "") {
            $plainToken = $EnrollmentToken
            if ($InteractiveEnroll -or $plainToken -eq "") {
                $sec = Read-Host -Prompt "Enter PCWatch enrollment token (pcw_enr_...)" -AsSecureString
                $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
                try { $plainToken = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
            } else {
                Write-Warning "Passing -EnrollmentToken on the command line exposes it in PowerShell history and process logs. Prefer -InteractiveEnroll or -TokenFile."
            }
            $tempTokenFile = Join-Path $env:TEMP ("pcw-tok-" + [guid]::NewGuid().ToString("N") + ".tmp")
            [System.IO.File]::WriteAllText($tempTokenFile, $plainToken)
            & icacls $tempTokenFile /inheritance:r /grant:r "SYSTEM:(R)" "Administrators:(F)" | Out-Null
            $effectiveTokenFile = $tempTokenFile
        }
        & $AgentExe -server $ServerUrl -token-file $effectiveTokenFile enroll
        if ($LASTEXITCODE -ne 0) {
            throw "Agent enrollment failed"
        }
        Restart-Service -Name "PCWatchAgent" -Force
    } finally {
        if ($tempTokenFile -and (Test-Path $tempTokenFile)) {
            Remove-Item -Force $tempTokenFile -ErrorAction SilentlyContinue
        }
    }
}

Get-Service -Name "PCWatchAgent" | Format-Table Name, Status, StartType -AutoSize
