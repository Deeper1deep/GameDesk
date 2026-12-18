# Create an authenticated, encrypted GameDesk Cyber backup.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$DestinationRoot,
    [string]$ServiceName = "GameDeskCyberServer",
    [string]$DatabasePath = (Join-Path $env:ProgramData "GameDesk\Cyber\gamedesk-cyber.db"),
    [string]$GameDepotPath = (Join-Path $env:ProgramData "GameDesk\Cyber\GameDepot")
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Common.ps1")
. (Join-Path $PSScriptRoot "CyberBackup.Encryption.ps1")
Assert-CyberAdministrator

$destinationFull = [IO.Path]::GetFullPath($DestinationRoot)
$dataRoot = [IO.Path]::GetFullPath((Join-Path $env:ProgramData "GameDesk\Cyber"))
$databaseDirectory = [IO.Path]::GetFullPath((Split-Path -Parent $DatabasePath))
$gameDepotFull = [IO.Path]::GetFullPath($GameDepotPath)

foreach ($protectedPath in @($dataRoot, $databaseDirectory, $gameDepotFull)) {
    if ([string]::Equals($destinationFull, $protectedPath, [StringComparison]::OrdinalIgnoreCase) -or
        (Test-CyberPathIsBelow -Candidate $destinationFull -Parent $protectedPath) -or
        (Test-CyberPathIsBelow -Candidate $protectedPath -Parent $destinationFull)) {
        throw "Encrypted backup destination must be separate from live Cyber data, the SQLite directory, and Game Depot."
    }
}

New-Item -ItemType Directory -Force -Path $destinationFull | Out-Null
if ((Get-Item -LiteralPath $destinationFull -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw "Encrypted backup destination cannot be a reparse point."
}
Assert-CyberNoReparsePointTree -RootPath $destinationFull

$stageParent = Join-Path $env:ProgramData "GameDeskCyberEncryptedBackupStaging"
New-Item -ItemType Directory -Force -Path $stageParent | Out-Null
& icacls.exe $stageParent /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "Could not restrict access to the encrypted-backup staging parent."
}

$stageRoot = Join-Path $stageParent ([guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $stageRoot | Out-Null
& icacls.exe $stageRoot /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) {
    Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
    throw "Could not restrict access to the encrypted-backup staging directory."
}

$passwordBytes = $null
$backupPath = $null
$encryptedOutput = $null
$encryptedSuccessfully = $false
$plaintextRemoved = $false
try {
    $backupScript = Join-Path $PSScriptRoot "Backup-Cyber.ps1"
    $backupArguments = @{
        DestinationRoot = $stageRoot
        ServiceName = $ServiceName
        DatabasePath = $DatabasePath
        GameDepotPath = $GameDepotPath
    }
    $backupOutput = @(& $backupScript @backupArguments)

    $backupPath = @($backupOutput | Where-Object {
        $_ -is [string] -and (Test-Path -LiteralPath $_ -PathType Container)
    } | Select-Object -Last 1)[0]

    if ([string]::IsNullOrWhiteSpace([string]$backupPath)) {
        throw "Backup-Cyber did not return a verified plaintext backup folder."
    }

    $manifest = Read-CyberBackupManifest -BackupPath $backupPath -VerifyFiles
    $backupName = Split-Path -Leaf $backupPath
    $encryptedOutput = Join-Path $destinationFull ($backupName + ".gdbak")
    if (Test-Path -LiteralPath $encryptedOutput) {
        throw "Encrypted backup already exists: $encryptedOutput"
    }

    $passwordBytes = Read-CyberBackupPasswordBytes -ConfirmPassword
    Protect-CyberBackupDirectory -BackupDirectory $backupPath -OutputPath $encryptedOutput -PasswordBytes $passwordBytes -TemporaryRoot $stageRoot | Out-Null

    $encryptedSuccessfully = $true
    Remove-Item -LiteralPath $backupPath -Recurse -Force
    if (Test-Path -LiteralPath $backupPath) {
        throw "Encrypted backup was created, but the plaintext staging folder could not be removed."
    }
    $plaintextRemoved = $true
    Write-Host "Encrypted GameDesk Cyber backup created." -ForegroundColor Green
    Write-Host "Encrypted file: $encryptedOutput"
    Write-Host "Files protected: $(@($manifest.files).Count)"
    Write-Host "Keep the password separately. It cannot be recovered if lost."
    Write-Output $encryptedOutput
}
catch {
    if ($null -ne $backupPath -and (Test-Path -LiteralPath $backupPath -PathType Container)) {
        if ($encryptedSuccessfully) {
            Write-Warning "The encrypted backup exists at '$encryptedOutput', but plaintext cleanup did not complete. The plaintext copy remains in a SYSTEM/Administrators-only staging folder: $backupPath"
        } else {
            Write-Warning "Encryption failed. The verified plaintext backup was retained in a SYSTEM/Administrators-only staging folder: $backupPath"
        }
    }
    throw
}
finally {
    if ($null -ne $passwordBytes -and $passwordBytes.Length -gt 0) {
        [Array]::Clear($passwordBytes, 0, $passwordBytes.Length)
    }
    if (($null -eq $backupPath -or $plaintextRemoved) -and (Test-Path -LiteralPath $stageRoot)) {
        Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
