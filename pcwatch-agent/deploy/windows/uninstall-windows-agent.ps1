<#
.SYNOPSIS
    Uninstalls PCWatch Monitoring Agent via MSI, preserving state/credentials by default unless -PurgeData is specified.
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$MsiPath,
    [switch]$PurgeData,
    [string]$LogPath = "$env:TEMP\pcwatch-msi-uninstall.log"
)

$ErrorActionPreference = "Stop"
$proc = Start-Process -FilePath "msiexec.exe" -ArgumentList @("/x", "`"$MsiPath`"", "/qn", "/norestart", "/l*v", "`"$LogPath`"") -Wait -PassThru
if ($proc.ExitCode -ne 0 -and $proc.ExitCode -ne 3010) {
    throw "msiexec uninstall failed with exit code $($proc.ExitCode). Inspect $LogPath"
}

if ($PurgeData) {
    $confirm = Read-Host "WARNING: This permanently deletes C:\ProgramData\PCWatch (identity, credentials, queued heartbeats, logs). Type PURGE to confirm"
    if ($confirm -eq "PURGE") {
        Remove-Item -Recurse -Force "C:\ProgramData\PCWatch" -ErrorAction SilentlyContinue
        Write-Host "Operational data purged."
    } else {
        Write-Host "Purge aborted; C:\ProgramData\PCWatch preserved."
    }
} else {
    Write-Host "PCWatchAgent uninstalled. Operational state in C:\ProgramData\PCWatch preserved."
}
