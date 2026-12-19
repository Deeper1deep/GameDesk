# Verify every file in a GameDesk Cyber offline backup against its SHA-256 manifest.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$BackupPath
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Common.ps1")

$manifest = Read-CyberBackupManifest -BackupPath $BackupPath -VerifyFiles
$totalBytes = [long](($manifest.files | Measure-Object -Property length -Sum).Sum)
$fileCount = @($manifest.files).Count

Write-Host "Backup verification passed." -ForegroundColor Green
Write-Host "Files verified: $fileCount"
Write-Host ("Total verified bytes: {0:N0}" -f $totalBytes)
Write-Host "Created UTC: $($manifest.createdAtUtc)"
Write-Output ([pscustomobject]@{
    BackupPath = [System.IO.Path]::GetFullPath($BackupPath)
    FileCount = $fileCount
    TotalBytes = $totalBytes
    CreatedAtUtc = $manifest.createdAtUtc
    Verified = $true
})
