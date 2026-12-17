# Creates a consistent offline backup of the Cyber SQLite database and Game Depot.
# The service is stopped before any files are copied and returned to its prior state.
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
Assert-CyberAdministrator

$databaseFull = [System.IO.Path]::GetFullPath($DatabasePath)
$databaseDirectory = Split-Path -Parent $databaseFull
$gameDepotFull = [System.IO.Path]::GetFullPath($GameDepotPath)
$destinationFull = [System.IO.Path]::GetFullPath($DestinationRoot)
$dataRoot = Join-Path $env:ProgramData "GameDesk\Cyber"

if ($destinationFull.Equals([System.IO.Path]::GetFullPath($dataRoot), [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $destinationFull -Parent $dataRoot)) {
    throw "Choose an external backup location outside '$dataRoot'. Backups should not be stored inside the live Cyber data directory."
}
if ($destinationFull.Equals($gameDepotFull, [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $destinationFull -Parent $gameDepotFull)) {
    throw "The backup destination cannot be the Game Depot or a folder inside it."
}
if ($destinationFull.Equals($databaseDirectory, [StringComparison]::OrdinalIgnoreCase) -or
    (Test-CyberPathIsBelow -Candidate $destinationFull -Parent $databaseDirectory)) {
    throw "The backup destination must be separate from the live database directory."
}
if (Test-Path -LiteralPath $destinationFull -PathType Container) {
    Assert-CyberNoReparsePointTree -RootPath $destinationFull
}
if (-not (Test-Path -LiteralPath $databaseFull -PathType Leaf)) {
    throw "Cyber database was not found: $databaseFull"
}

$service = Get-Service -Name $ServiceName -ErrorAction Stop
$wasRunning = $service.Status -eq [System.ServiceProcess.ServiceControllerStatus]::Running
$stamp = [DateTime]::UtcNow.ToString("yyyyMMdd-HHmmss")
$backupName = "GameDeskCyber-$stamp-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
New-Item -ItemType Directory -Force -Path $destinationFull | Out-Null

$finalPath = Join-Path $destinationFull $backupName
$stagingPath = "$finalPath.incomplete"

try {
    if ($wasRunning) {
        Stop-CyberServerService -ServiceName $ServiceName
    }

    New-Item -ItemType Directory -Force -Path (Join-Path $stagingPath "Database") | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $stagingPath "GameDepot") | Out-Null

    $databaseName = Split-Path -Leaf $databaseFull
    foreach ($suffix in @("", "-wal", "-shm", "-journal")) {
        $sourceFile = $databaseFull + $suffix
        if (Test-Path -LiteralPath $sourceFile -PathType Leaf) {
            $sourceItem = Get-Item -LiteralPath $sourceFile
            if (($sourceItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                throw "The SQLite database or one of its sidecar files is a reparse point: $sourceFile"
            }
            Copy-Item -LiteralPath $sourceFile -Destination (Join-Path $stagingPath "Database" ($databaseName + $suffix))
        }
    }

    Invoke-CyberRobocopy -Source $gameDepotFull -Destination (Join-Path $stagingPath "GameDepot")

    $inventory = @(Get-CyberBackupInventory -RootPath $stagingPath)

    if (-not ($inventory | Where-Object { $_.path -eq ("Database/" + $databaseName) })) {
        throw "The SQLite database was not copied into the backup."
    }

    $manifest = [pscustomobject][ordered]@{
        schemaVersion = 1
        createdAtUtc = [DateTime]::UtcNow.ToString("o")
        serviceName = $ServiceName
        databaseFileName = $databaseName
        sourceDatabasePath = $databaseFull
        sourceGameDepotPath = $gameDepotFull
        files = @(
            foreach ($entry in $inventory) {
                [pscustomobject][ordered]@{
                    path = [string]$entry.path
                    length = [long]$entry.length
                    sha256 = [string]$entry.sha256
                }
            }
        )
    }

    $manifestJson = $manifest | ConvertTo-Json -Depth 8
    [System.IO.File]::WriteAllText(
        (Join-Path $stagingPath "manifest.json"),
        $manifestJson,
        [System.Text.UTF8Encoding]::new($false))

    Move-Item -LiteralPath $stagingPath -Destination $finalPath | Out-Null
    Write-Host "GameDesk Cyber backup created and SHA-256 inventory recorded." -ForegroundColor Green
    Write-Host "Backup folder: $finalPath"
    Write-Output $finalPath
}
catch {
    Remove-Item -LiteralPath $stagingPath -Recurse -Force -ErrorAction SilentlyContinue
    throw
}
finally {
    if ($wasRunning) {
        Start-CyberServerService -ServiceName $ServiceName
    }
}
