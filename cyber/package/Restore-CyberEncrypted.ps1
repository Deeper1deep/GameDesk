# Restore from an authenticated encrypted GameDesk Cyber backup.
# A pre-restore rollback snapshot is re-encrypted before plaintext staging is removed.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$EncryptedBackupPath,
    [string]$ServiceName = "GameDeskCyberServer",
    [string]$DatabasePath = (Join-Path $env:ProgramData "GameDesk\Cyber\gamedesk-cyber.db"),
    [string]$GameDepotPath = (Join-Path $env:ProgramData "GameDesk\Cyber\GameDepot"),
    [string]$RollbackEncryptedRoot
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

$encryptedSourceParent = Split-Path -Parent $encryptedFull
if ([string]::IsNullOrWhiteSpace($RollbackEncryptedRoot)) {
    $RollbackEncryptedRoot = Join-Path $encryptedSourceParent "GameDeskCyber-Encrypted-Restore-Rollbacks"
}
$encryptedRootFull = [IO.Path]::GetFullPath($RollbackEncryptedRoot)
$dataRoot = [IO.Path]::GetFullPath((Join-Path $env:ProgramData "GameDesk\Cyber"))
$databaseDirectory = [IO.Path]::GetFullPath((Split-Path -Parent $DatabasePath))
$gameDepotFull = [IO.Path]::GetFullPath($GameDepotPath)
if (Test-CyberPathIsBelow -Candidate $encryptedFull -Parent $dataRoot) {
    throw "Encrypted restore source must not be stored inside the live Cyber data directory."
}
if (Test-CyberPathIsBelow -Candidate $encryptedFull -Parent $gameDepotFull) {
    throw "Encrypted restore source must not be stored inside the active Game Depot."
}
foreach ($protectedPath in @($dataRoot, $databaseDirectory, $gameDepotFull)) {
    if ([string]::Equals($encryptedRootFull, $protectedPath, [StringComparison]::OrdinalIgnoreCase) -or
        (Test-CyberPathIsBelow -Candidate $encryptedRootFull -Parent $protectedPath) -or
        (Test-CyberPathIsBelow -Candidate $protectedPath -Parent $encryptedRootFull)) {
        throw "Encrypted rollback destination must be separate from live Cyber data, the SQLite directory, and Game Depot."
    }
}

New-Item -ItemType Directory -Force -Path $encryptedRootFull | Out-Null
if ((Get-Item -LiteralPath $encryptedRootFull -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw "Encrypted rollback destination cannot be a reparse point."
}
Assert-CyberNoReparsePointTree -RootPath $encryptedRootFull

$stageParent = Join-Path $env:ProgramData "GameDeskCyberEncryptedBackupStaging"
New-Item -ItemType Directory -Force -Path $stageParent | Out-Null
& icacls.exe $stageParent /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "Could not restrict access to encrypted-restore staging parent."
}

$stageRoot = Join-Path $stageParent ([guid]::NewGuid().ToString("N"))
$decryptedRoot = Join-Path $stageRoot "RestoreSource"
$rollbackPlainRoot = Join-Path $stageRoot "RollbackSnapshots"
New-Item -ItemType Directory -Force -Path $stageRoot, $rollbackPlainRoot | Out-Null
& icacls.exe $stageRoot /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" /T /C | Out-Null
if ($LASTEXITCODE -ne 0) {
    Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
    throw "Could not restrict access to encrypted-restore staging."
}

$passwordBytes = $null
$restoreError = $null
$restoreScript = Join-Path $PSScriptRoot "Restore-Cyber.ps1"
try {
    $passwordBytes = Read-CyberBackupPasswordBytes
    Expand-CyberBackupDirectory -EncryptedFile $encryptedFull -DestinationDirectory $decryptedRoot -TemporaryDirectory $stageRoot -PasswordBytes $passwordBytes | Out-Null

    # Verify every authenticated plaintext file and the manifest before touching
    # the live Server database or Game Depot.
    $null = Read-CyberBackupManifest -BackupPath $decryptedRoot -VerifyFiles

    $restoreArguments = @{
        BackupPath = $decryptedRoot
        ServiceName = $ServiceName
        DatabasePath = $DatabasePath
        GameDepotPath = $GameDepotPath
        RollbackRoot = $rollbackPlainRoot
    }

    try {
        & $restoreScript @restoreArguments | Out-Null
    }
    catch {
        $restoreError = $_
    }

    $rollbackFolders = @(Get-ChildItem -LiteralPath $rollbackPlainRoot -Directory -ErrorAction SilentlyContinue)
    if ($rollbackFolders.Count -eq 0) {
        if ($null -ne $restoreError) {
            throw "Restore did not create its mandatory pre-restore rollback snapshot. Original restore error: $($restoreError.Exception.Message)"
        }
        throw "Restore completed without producing its mandatory pre-restore rollback snapshot."
    }

    foreach ($rollbackFolder in $rollbackFolders) {
        $rollbackEncryptedPath = Join-Path $encryptedRootFull ($rollbackFolder.Name + ".gdbak")
        if (Test-Path -LiteralPath $rollbackEncryptedPath) {
            throw "Encrypted rollback file already exists: $rollbackEncryptedPath. The plaintext rollback was retained in protected staging."
        }

        $protectArguments = @{
            BackupDirectory = $rollbackFolder.FullName
            OutputPath = $rollbackEncryptedPath
            PasswordBytes = $passwordBytes
            TemporaryRoot = $stageRoot
        }
        Protect-CyberBackupDirectory @protectArguments | Out-Null
        Remove-Item -LiteralPath $rollbackFolder.FullName -Recurse -Force
        Write-Host "Encrypted pre-restore rollback: $rollbackEncryptedPath" -ForegroundColor Green
    }

    if ($null -ne $restoreError) {
        throw "Encrypted restore did not complete. The previous live database and Game Depot were rolled back by Restore-Cyber. The pre-restore snapshot was encrypted and retained. Original error: $($restoreError.Exception.Message)"
    }

    Write-Host "GameDesk Cyber restore completed from an authenticated encrypted backup." -ForegroundColor Green
    Write-Host "Source: $encryptedFull"
    Write-Host "Encrypted rollback snapshots: $encryptedRootFull"
}
catch {
    $fatalError = $_
    $remainingPlainRollbacks = @(Get-ChildItem -LiteralPath $rollbackPlainRoot -Directory -ErrorAction SilentlyContinue)
    if ($remainingPlainRollbacks.Count -gt 0) {
        Write-Warning "One or more plaintext rollback snapshots could not be encrypted. They remain in a SYSTEM/Administrators-only staging directory and must be preserved: $rollbackPlainRoot"
    }
    throw $fatalError
}
finally {
    if ($null -ne $passwordBytes -and $passwordBytes.Length -gt 0) {
        [Array]::Clear($passwordBytes, 0, $passwordBytes.Length)
    }

    if (Test-Path -LiteralPath $decryptedRoot) {
        Remove-Item -LiteralPath $decryptedRoot -Recurse -Force -ErrorAction SilentlyContinue
    }

    $remainingPlainRollbacks = @(Get-ChildItem -LiteralPath $rollbackPlainRoot -Directory -ErrorAction SilentlyContinue)
    if ($remainingPlainRollbacks.Count -eq 0 -and (Test-Path -LiteralPath $stageRoot)) {
        Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
