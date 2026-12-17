# Restore a verified GameDesk Cyber backup.
# A fresh pre-restore rollback backup is created before live files are replaced.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$BackupPath,
    [string]$ServiceName = "GameDeskCyberServer",
    [string]$DatabasePath = (Join-Path $env:ProgramData "GameDesk\Cyber\gamedesk-cyber.db"),
    [string]$GameDepotPath = (Join-Path $env:ProgramData "GameDesk\Cyber\GameDepot"),
    [string]$RollbackRoot = (Join-Path $env:ProgramData "GameDesk\CyberBackups\RestoreRollback")
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Common.ps1")
Assert-CyberAdministrator

$backupFull = [System.IO.Path]::GetFullPath($BackupPath)
$databaseFull = [System.IO.Path]::GetFullPath($DatabasePath)
$databaseDirectory = Split-Path -Parent $databaseFull
$gameDepotFull = [System.IO.Path]::GetFullPath($GameDepotPath)
$rollbackFull = [System.IO.Path]::GetFullPath($RollbackRoot)
$dataRoot = Join-Path $env:ProgramData "GameDesk\Cyber"

if ($backupFull.Equals([System.IO.Path]::GetFullPath($dataRoot), [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $backupFull -Parent $dataRoot)) {
    throw "The restore source must be a backup folder outside the live Cyber data directory."
}
if ($rollbackFull.Equals([System.IO.Path]::GetFullPath($dataRoot), [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $rollbackFull -Parent $dataRoot)) {
    throw "RollbackRoot must be outside the live Cyber data directory."
}
if ($rollbackFull.Equals($gameDepotFull, [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $rollbackFull -Parent $gameDepotFull)) {
    throw "RollbackRoot cannot be the Game Depot or a folder inside it."
}
if ($rollbackFull.Equals($databaseDirectory, [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $rollbackFull -Parent $databaseDirectory)) {
    throw "RollbackRoot must be separate from the live database directory."
}
if ($rollbackFull.Equals($backupFull, [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $rollbackFull -Parent $backupFull)) {
    throw "RollbackRoot cannot be the selected backup folder or a subfolder inside it."
}
if (Test-Path -LiteralPath $rollbackFull -PathType Container) {
    Assert-CyberNoReparsePointTree -RootPath $rollbackFull
}

# Verify the restore source before stopping the service or changing any live files.
$manifest = Read-CyberBackupManifest -BackupPath $backupFull -VerifyFiles
$backupDatabase = Join-Path (Join-Path $backupFull "Database") ([string]$manifest.databaseFileName)
if (-not (Test-Path -LiteralPath $backupDatabase -PathType Leaf)) {
    throw "The selected backup does not contain its main SQLite database."
}

function Restore-CyberBackupContent {
    param(
        [Parameter(Mandatory = $true)][string]$SourceBackup,
        [Parameter(Mandatory = $true)]$SourceManifest,
        [Parameter(Mandatory = $true)][string]$TargetDatabase,
        [Parameter(Mandatory = $true)][string]$TargetGameDepot
    )

    $targetDatabaseDirectory = Split-Path -Parent $TargetDatabase
    New-Item -ItemType Directory -Force -Path $targetDatabaseDirectory | Out-Null

    $sourceDatabase = Join-Path (Join-Path $SourceBackup "Database") ([string]$SourceManifest.databaseFileName)
    $temporaryDatabase = "$TargetDatabase.restore-$([Guid]::NewGuid().ToString('N')).tmp"
    Copy-Item -LiteralPath $sourceDatabase -Destination $temporaryDatabase -Force

    foreach ($suffix in @("-wal", "-shm", "-journal")) {
        Remove-Item -LiteralPath ($TargetDatabase + $suffix) -Force -ErrorAction SilentlyContinue
    }

    if (Test-Path -LiteralPath $TargetDatabase -PathType Leaf) {
        # The staging and backup files live beside the database, so File.Replace
        # performs an atomic same-volume replacement and keeps a short-lived previous copy.
        $replaceBackup = "$TargetDatabase.replace-backup-$([Guid]::NewGuid().ToString('N')).tmp"
        try {
            [System.IO.File]::Replace($temporaryDatabase, $TargetDatabase, $replaceBackup)
        }
        finally {
            Remove-Item -LiteralPath $replaceBackup -Force -ErrorAction SilentlyContinue
        }
    }
    else {
        [System.IO.File]::Move($temporaryDatabase, $TargetDatabase)
    }

    foreach ($suffix in @("-wal", "-shm", "-journal")) {
        $sourceSidecar = Join-Path (Join-Path $SourceBackup "Database") ([string]$SourceManifest.databaseFileName + $suffix)
        if (Test-Path -LiteralPath $sourceSidecar -PathType Leaf) {
            Copy-Item -LiteralPath $sourceSidecar -Destination ($TargetDatabase + $suffix) -Force
        }
    }

    Invoke-CyberRobocopy -Source (Join-Path $SourceBackup "GameDepot") -Destination $TargetGameDepot -Mirror

    foreach ($entry in @($SourceManifest.files)) {
        $relative = [string]$entry.path
        if ($relative.StartsWith("Database/", [StringComparison]::OrdinalIgnoreCase)) {
            $databaseRelative = $relative.Substring("Database/".Length)
            if ($databaseRelative -eq [string]$SourceManifest.databaseFileName) {
                $targetFile = $TargetDatabase
            }
            else {
                $suffix = $databaseRelative.Substring([string]$SourceManifest.databaseFileName.Length)
                $targetFile = $TargetDatabase + $suffix
            }
        }
        elseif ($relative.StartsWith("GameDepot/", [StringComparison]::OrdinalIgnoreCase)) {
            $depotRelative = $relative.Substring("GameDepot/".Length).Replace("/", [System.IO.Path]::DirectorySeparatorChar)
            $targetFile = Join-Path $TargetGameDepot $depotRelative
        }
        else {
            throw "Unsupported backup content path during restore: $relative"
        }

        if (-not (Test-Path -LiteralPath $targetFile -PathType Leaf)) {
            throw "A restored file is missing: $relative"
        }

        $targetItem = Get-Item -LiteralPath $targetFile
        if ([long]$targetItem.Length -ne [long]$entry.length) {
            throw "A restored file has an unexpected size: $relative"
        }

        $targetHash = (Get-FileHash -LiteralPath $targetFile -Algorithm SHA256).Hash
        if (-not [string]::Equals($targetHash, [string]$entry.sha256, [StringComparison]::OrdinalIgnoreCase)) {
            throw "A restored file failed its SHA-256 check: $relative"
        }
    }
}

$service = Get-Service -Name $ServiceName -ErrorAction Stop
$wasRunning = $service.Status -eq [System.ServiceProcess.ServiceControllerStatus]::Running
$rollbackPath = $null

try {
    $backupScript = Join-Path $PSScriptRoot "Backup-Cyber.ps1"
    $rollbackOutput = @(& $backupScript -DestinationRoot $rollbackFull -ServiceName $ServiceName -DatabasePath $databaseFull -GameDepotPath $gameDepotFull)

    if ($rollbackOutput.Count -eq 0) {
        throw "Could not create the automatic pre-restore rollback backup."
    }
    $rollbackPath = [string]$rollbackOutput[-1]
    if (-not (Test-Path -LiteralPath $rollbackPath -PathType Container)) {
        throw "The automatic rollback backup could not be located."
    }

    Stop-CyberServerService -ServiceName $ServiceName
    $restoreArguments = @{
        SourceBackup = $backupFull
        SourceManifest = $manifest
        TargetDatabase = $databaseFull
        TargetGameDepot = $gameDepotFull
    }
    Restore-CyberBackupContent @restoreArguments

    Start-CyberServerService -ServiceName $ServiceName
    if (-not (Test-CyberServerHealth -ServiceName $ServiceName -TimeoutSeconds 60)) {
        throw "The restored server did not pass its HTTPS readiness check."
    }

    if (-not $wasRunning) {
        Stop-CyberServerService -ServiceName $ServiceName
    }

    Write-Host "GameDesk Cyber restore completed and SHA-256 verification passed." -ForegroundColor Green
    Write-Host "Restored from: $backupFull"
    Write-Host "Pre-restore rollback retained at: $rollbackPath"
    Write-Output $rollbackPath
}
catch {
    $restoreError = $_.Exception.Message
    if ($null -ne $rollbackPath -and (Test-Path -LiteralPath $rollbackPath -PathType Container)) {
        try {
            Stop-CyberServerService -ServiceName $ServiceName
            $rollbackManifest = Read-CyberBackupManifest -BackupPath $rollbackPath -VerifyFiles
            $rollbackArguments = @{
                SourceBackup = $rollbackPath
                SourceManifest = $rollbackManifest
                TargetDatabase = $databaseFull
                TargetGameDepot = $gameDepotFull
            }
            Restore-CyberBackupContent @rollbackArguments

            Start-CyberServerService -ServiceName $ServiceName
            if (-not (Test-CyberServerHealth -ServiceName $ServiceName -TimeoutSeconds 60)) {
                throw "The pre-restore database and Game Depot were copied back, but the server did not become healthy."
            }

            if (-not $wasRunning) {
                Stop-CyberServerService -ServiceName $ServiceName
            }

            throw "Restore failed. The pre-restore snapshot was automatically restored. Original error: $restoreError"
        }
        catch {
            if ($_.Exception.Message.StartsWith("Restore failed. The pre-restore snapshot was automatically restored.")) {
                throw
            }
            throw "Restore failed: $restoreError. Automatic rollback also failed: $($_.Exception.Message). Keep the service stopped and preserve both backup folders."
        }
    }

    if ($wasRunning) {
        try { Start-CyberServerService -ServiceName $ServiceName } catch { }
    }
    throw "Restore failed before live data was fully replaced: $restoreError"
}
finally {
    Get-ChildItem -LiteralPath $databaseDirectory -Filter "*.restore-*.tmp" -File -ErrorAction SilentlyContinue |
        Remove-Item -Force -ErrorAction SilentlyContinue
}
