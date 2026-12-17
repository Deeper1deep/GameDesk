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

if (Test-CyberPathIsBelow -Candidate $destinationFull -Parent $dataRoot) {
    throw "Choose an external backup location outside '$dataRoot'. Backups should not be stored inside the live Cyber data directory."
}
if (Test-CyberPathIsBelow -Candidate $destinationFull -Parent $gameDepotFull) {
    throw "The backup destination cannot be inside the Game Depot."
}
if ($destinationFull -eq $gameDepotFull -or $destinationFull -eq $databaseDirectory) {
    throw "The backup destination must be separate from the live database and Game Depot."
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
            Copy-Item -LiteralPath $sourceFile -Destination (Join-Path $stagingPath "Database" ($databaseName + $suffix))
        }
    }

    Invoke-CyberRobocopy -Source $gameDepotFull -Destination (Join-Path $stagingPath "GameDepot")

    $inventory = @(
        (Get-CyberBackupInventory -RootPath (Join-Path $stagingPath "Database"))
        (Get-CyberBackupInventory -RootPath (Join-Path $stagingPath "GameDepot"))
    )

    if (-not ($inventory | Where-Object { $_.path -eq $databaseName })) {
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
                $prefix = if ($entry.path -in @($databaseName, ($databaseName + "-wal"), ($databaseName + "-shm"), ($databaseName + "-journal"))) {
                    "Database/"
                }
                else {
                    "GameDepot/"
                }

                [pscustomobject][ordered]@{
                    path = $prefix + $entry.path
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

    Move-Item -LiteralPath $stagingPath -Destination $finalPath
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
