# Verify a password-protected GameDesk Cyber backup without touching live shop data.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$EncryptedBackupPath
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Common.ps1")
. (Join-Path $PSScriptRoot "CyberBackup.Encryption.ps1")
Assert-CyberAdministrator

$encryptedFull = [IO.Path]::GetFullPath($EncryptedBackupPath)
if (-not (Test-Path -LiteralPath $encryptedFull -PathType Leaf)) {
    throw "Encrypted backup file not found: $encryptedFull"
}
if ([IO.Path]::GetExtension($encryptedFull) -ine ".gdbak") {
    throw "Select a GameDesk encrypted backup file with the .gdbak extension."
}
if ((Get-Item -LiteralPath $encryptedFull -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw "Encrypted backup source cannot be a reparse point."
}

$stageParent = Join-Path $env:ProgramData "GameDeskCyberEncryptedBackupStaging"
New-Item -ItemType Directory -Force -Path $stageParent | Out-Null
& icacls.exe $stageParent /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "Could not restrict access to encrypted-backup verification staging."
}

$stageRoot = Join-Path $stageParent ([guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $stageRoot | Out-Null
& icacls.exe $stageRoot /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) {
    Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
    throw "Could not restrict access to encrypted-backup verification staging."
}

$passwordBytes = $null
$decryptedRoot = Join-Path $stageRoot "VerifiedBackup"
try {
    $passwordBytes = Read-CyberBackupPasswordBytes
    Expand-CyberBackupDirectory -EncryptedFile $encryptedFull -DestinationDirectory $decryptedRoot -TemporaryDirectory $stageRoot -PasswordBytes $passwordBytes | Out-Null
    $manifest = Read-CyberBackupManifest -BackupPath $decryptedRoot -VerifyFiles

    $totalBytes = [long](($manifest.files | Measure-Object -Property length -Sum).Sum)
    Write-Host "Encrypted GameDesk Cyber backup authentication and SHA-256 verification passed." -ForegroundColor Green
    Write-Host "Files verified: $(@($manifest.files).Count)"
    Write-Host ("Total verified bytes: {0:N0}" -f $totalBytes)
    Write-Host "Created UTC: $($manifest.createdAtUtc)"
    Write-Output ([pscustomobject]@{
        EncryptedBackupPath = $encryptedFull
        FileCount = @($manifest.files).Count
        TotalBytes = $totalBytes
        CreatedAtUtc = $manifest.createdAtUtc
        Authenticated = $true
        Verified = $true
    })
}
finally {
    if ($null -ne $passwordBytes -and $passwordBytes.Length -gt 0) {
        [Array]::Clear($passwordBytes, 0, $passwordBytes.Length)
    }
    if (Test-Path -LiteralPath $stageRoot) {
        Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
