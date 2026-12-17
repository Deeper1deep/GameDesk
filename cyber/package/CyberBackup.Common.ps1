# Shared helpers for offline GameDesk Cyber backup/restore scripts.
Set-StrictMode -Version Latest

function Assert-CyberAdministrator {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw "Run this operation from an elevated PowerShell 7 session."
    }
}

function Test-CyberPathIsBelow {
    param(
        [Parameter(Mandatory = $true)][string]$Candidate,
        [Parameter(Mandatory = $true)][string]$Parent
    )
    $candidateFull = [System.IO.Path]::GetFullPath($Candidate)
    $parentFull = [System.IO.Path]::GetFullPath($Parent)
    $relative = [System.IO.Path]::GetRelativePath($parentFull, $candidateFull)
    return $relative -ne "." -and
        -not [System.IO.Path]::IsPathRooted($relative) -and
        $relative -ne ".." -and
        -not $relative.StartsWith(".." + [System.IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -and
        -not $relative.StartsWith(".." + [System.IO.Path]::AltDirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)
}

function Assert-CyberNoReparsePointTree {
    param([Parameter(Mandatory = $true)][string]$RootPath)

    if (-not (Test-Path -LiteralPath $RootPath -PathType Container)) {
        return
    }

    $rootItem = Get-Item -LiteralPath $RootPath
    if (($rootItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "Cyber data path cannot be a reparse point: $RootPath"
    }

    $items = Get-ChildItem -LiteralPath $RootPath -Recurse -Force
    foreach ($item in $items) {
        if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw "Cyber data contains a reparse point, which is not supported by backup/restore: $($item.FullName)"
        }
    }
}

function Get-CyberBackupInventory {
    param([Parameter(Mandatory = $true)][string]$RootPath)

    $rootFull = [System.IO.Path]::GetFullPath($RootPath)
    if (-not (Test-Path -LiteralPath $rootFull -PathType Container)) {
        throw "Backup content directory is missing: $rootFull"
    }
    $rootItem = Get-Item -LiteralPath $rootFull
    if (($rootItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "Backup content root cannot be a reparse point: $rootFull"
    }

    $inventory = [System.Collections.Generic.List[object]]::new()
    $allItems = Get-ChildItem -LiteralPath $rootFull -Recurse -Force
    foreach ($item in $allItems) {
        if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw "Backup content contains a reparse point, which is not allowed: $($item.FullName)"
        }
    }

    $files = $allItems | Where-Object { -not $_.PSIsContainer } |
        Sort-Object -Property FullName

    foreach ($file in $files) {

        $relativePath = [System.IO.Path]::GetRelativePath($rootFull, $file.FullName).Replace("\", "/")
        $hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToUpperInvariant()
        $inventory.Add([pscustomobject][ordered]@{
            path = $relativePath
            length = [long]$file.Length
            sha256 = $hash
        })
    }

    return $inventory.ToArray()
}

function Read-CyberBackupManifest {
    param(
        [Parameter(Mandatory = $true)][string]$BackupPath,
        [switch]$VerifyFiles
    )

    $backupFull = [System.IO.Path]::GetFullPath($BackupPath)
    if (-not (Test-Path -LiteralPath $backupFull -PathType Container)) {
        throw "Backup folder not found: $backupFull"
    }
    $backupRootItem = Get-Item -LiteralPath $backupFull
    if (($backupRootItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "The selected backup root cannot be a reparse point."
    }

    $manifestPath = Join-Path $backupFull "manifest.json"
    if ((Get-Item -LiteralPath $manifestPath).Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "The backup manifest cannot be a reparse point."
    }
    if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
        throw "The selected folder is not a GameDesk Cyber backup (manifest.json is missing)."
    }

    try {
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    }
    catch {
        throw "The backup manifest is invalid JSON: $($_.Exception.Message)"
    }

    if ($manifest.schemaVersion -ne 1 -or
        [string]::IsNullOrWhiteSpace([string]$manifest.databaseFileName) -or
        $manifest.databaseFileName -match '[\\/:]' -or
        $manifest.databaseFileName -in ".", ".." -or
        $null -eq $manifest.files) {
        throw "The backup manifest is missing required version-1 fields."
    }

    $entries = @($manifest.files)
    $seenPaths = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
    if (-not ($entries | Where-Object { $_.path -eq ("Database/" + $manifest.databaseFileName) })) {
        throw "The backup manifest does not include the main SQLite database."
    }

    foreach ($entry in $entries) {
        $relative = [string]$entry.path
        if ([string]::IsNullOrWhiteSpace($relative) -or
            [System.IO.Path]::IsPathRooted($relative) -or
            $relative.Contains(":") -or
            $relative.StartsWith("/") -or
            $relative.Contains("\") -or
            ($relative -split "/") -contains ".." -or
            ($relative -split "/") -contains ".") {
            throw "The backup manifest contains an unsafe relative file path."
        }

        if (-not ($relative.StartsWith("Database/", [StringComparison]::OrdinalIgnoreCase) -or
                  $relative.StartsWith("GameDepot/", [StringComparison]::OrdinalIgnoreCase))) {
            throw "The backup manifest contains an unsupported content path: $relative"
        }

        $segments = $relative -split "/"
        $seenPathKey = $relative.ToUpperInvariant()
        if (-not $seenPaths.Add($seenPathKey)) {
            throw "The backup manifest contains a duplicate path: $relative"
        }

        foreach ($segment in $segments) {
            if ([string]::IsNullOrWhiteSpace($segment) -or
                $segment -match '[<>:"|?*\x00-\x1F]' -or
                $segment.EndsWith(".") -or
                $segment.EndsWith(" ") -or
                $segment -match '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?$') {
                throw "The backup manifest contains a Windows-invalid file name: $relative"
            }
        }

        if ($relative.StartsWith("Database/", [StringComparison]::OrdinalIgnoreCase)) {
            $databaseRelative = $relative.Substring("Database/".Length)
            if ($databaseRelative.Contains("/") -or
                $databaseRelative -notin @(
                    [string]$manifest.databaseFileName,
                    ([string]$manifest.databaseFileName + "-wal"),
                    ([string]$manifest.databaseFileName + "-shm"),
                    ([string]$manifest.databaseFileName + "-journal"))) {
                throw "The backup manifest contains an unexpected SQLite database sidecar path: $relative"
            }
        }

        $currentPath = $backupFull
        foreach ($segment in $segments) {
            $currentPath = Join-Path $currentPath $segment
            if (Test-Path -LiteralPath $currentPath) {
                $currentItem = Get-Item -LiteralPath $currentPath
                if (($currentItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                    throw "The backup path traverses a reparse point: $relative"
                }
            }
        }

        if ([long]$entry.length -lt 0 -or [string]$entry.sha256 -notmatch '^[A-Fa-f0-9]{64}$') {
            throw "The backup manifest contains invalid size/hash metadata for: $relative"
        }

        $candidate = [System.IO.Path]::GetFullPath((Join-Path $backupFull ($relative.Replace("/", [System.IO.Path]::DirectorySeparatorChar))))
        if (-not (Test-CyberPathIsBelow -Candidate $candidate -Parent $backupFull)) {
            throw "The backup manifest path escapes the selected backup folder."
        }
    }

    if ($VerifyFiles) {
        foreach ($entry in $entries) {
            $relative = [string]$entry.path
            $filePath = Join-Path $backupFull ($relative.Replace("/", [System.IO.Path]::DirectorySeparatorChar))
            if (-not (Test-Path -LiteralPath $filePath -PathType Leaf)) {
                throw "A file listed in the backup is missing: $relative"
            }

            $file = Get-Item -LiteralPath $filePath
            if (($file.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                throw "A backup content path resolves through a reparse point: $relative"
            }
            if ([long]$file.Length -ne [long]$entry.length) {
                throw "A backup file has an unexpected size: $relative"
            }

            $actualHash = (Get-FileHash -LiteralPath $filePath -Algorithm SHA256).Hash
            if (-not [string]::Equals($actualHash, [string]$entry.sha256, [StringComparison]::OrdinalIgnoreCase)) {
                throw "A backup file failed its SHA-256 check: $relative"
            }
        }

        # The manifest must account for every backup file (except manifest.json itself).
        # This prevents an unlisted Game Depot file from being silently restored by Robocopy /MIR.
        $actualPaths = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
        $actualItems = Get-ChildItem -LiteralPath $backupFull -Recurse -Force
        foreach ($actualItem in $actualItems) {
            if (($actualItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                throw "The backup contains a reparse point: $($actualItem.FullName)"
            }

            if (-not $actualItem.PSIsContainer) {
                $actualRelative = [System.IO.Path]::GetRelativePath($backupFull, $actualItem.FullName).Replace("\", "/")
                if ($actualRelative -ne "manifest.json") {
                    [void]$actualPaths.Add($actualRelative)
                }
            }
        }

        if ($actualPaths.Count -ne $entries.Count) {
            throw "The backup contains missing or unlisted files compared with manifest.json."
        }
        foreach ($entry in $entries) {
            if (-not $actualPaths.Contains([string]$entry.path)) {
                throw "The backup contains an unlisted file or a missing manifest entry: $($entry.path)"
            }
        }
    }

    return $manifest
}

function Invoke-CyberRobocopy {
    param(
        [Parameter(Mandatory = $true)][string]$Source,
        [Parameter(Mandatory = $true)][string]$Destination,
        [switch]$Mirror
    )

    New-Item -ItemType Directory -Force -Path $Destination | Out-Null
    if (Test-Path -LiteralPath $Destination -PathType Container) {
        Assert-CyberNoReparsePointTree -RootPath $Destination
    }
    if (-not (Test-Path -LiteralPath $Source -PathType Container)) {
        if ($Mirror) {
            Get-ChildItem -LiteralPath $Destination -Force -ErrorAction SilentlyContinue |
                Remove-Item -Recurse -Force
        }
        return
    }
    Assert-CyberNoReparsePointTree -RootPath $Source

    $arguments = @(
        $Source,
        $Destination,
        $(if ($Mirror) { "/MIR" } else { "/E" }),
        "/COPY:DAT",
        "/DCOPY:DAT",
        "/R:2",
        "/W:2",
        "/XJ",
        "/NP"
    )

    & "$env:SystemRoot\System32\robocopy.exe" @arguments | ForEach-Object { Write-Host $_ }
    $exitCode = $LASTEXITCODE
    # Robocopy codes 0..7 indicate success or success with differences.
    if ($exitCode -ge 8) {
        throw "Robocopy failed with exit code $exitCode while copying '$Source' to '$Destination'."
    }
}

function Stop-CyberServerService {
    param([Parameter(Mandatory = $true)][string]$ServiceName)

    $service = Get-Service -Name $ServiceName -ErrorAction Stop
    if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Stopped) {
        Stop-Service -Name $ServiceName -Force -ErrorAction Stop
        $service = Get-Service -Name $ServiceName -ErrorAction Stop
        $service.WaitForStatus(
            [System.ServiceProcess.ServiceControllerStatus]::Stopped,
            [TimeSpan]::FromSeconds(60))
    }
}

function Start-CyberServerService {
    param([Parameter(Mandatory = $true)][string]$ServiceName)

    $service = Get-Service -Name $ServiceName -ErrorAction Stop
    if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
        Start-Service -Name $ServiceName -ErrorAction Stop
        $service = Get-Service -Name $ServiceName -ErrorAction Stop
        $service.WaitForStatus(
            [System.ServiceProcess.ServiceControllerStatus]::Running,
            [TimeSpan]::FromSeconds(60))
    }
}

function Test-CyberServerHealth {
    param(
        [Parameter(Mandatory = $true)][string]$ServiceName,
        [ValidateRange(1, 180)][int]$TimeoutSeconds = 45
    )

    $registryPath = "HKLM:\SYSTEM\CurrentControlSet\Services\$ServiceName"
    $serviceEnvironment = @()
    try {
        $serviceEnvironment = @((Get-ItemProperty -Path $registryPath -Name Environment -ErrorAction Stop).Environment)
    }
    catch {
        $serviceEnvironment = @()
    }

    $mode = "Loopback"
    $port = 5180
    foreach ($entry in $serviceEnvironment) {
        if ($entry -match '^GameDesk__Cyber__Network__Mode=(.+)$') { $mode = $Matches[1] }
        if ($entry -match '^GameDesk__Cyber__Network__Port=(\d+)$') { $port = [int]$Matches[1] }
    }

    if ([string]::Equals($mode, "Lan", [StringComparison]::OrdinalIgnoreCase)) {
        $url = "https://localhost:$port/health/ready"
    }
    else {
        $url = "http://127.0.0.1:5180/health/ready"
    }

    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        try {
            if ($url.StartsWith("https://", [StringComparison]::OrdinalIgnoreCase)) {
                $response = Invoke-RestMethod -Uri $url -TimeoutSec 4 -SkipCertificateCheck
            }
            else {
                $response = Invoke-RestMethod -Uri $url -TimeoutSec 4
            }

            if ($response.status -eq "ready") {
                return $true
            }
        }
        catch {
            Start-Sleep -Seconds 1
        }
    } while ([DateTime]::UtcNow -lt $deadline)

    return $false
}
) {
                throw "The backup manifest contains a Windows-invalid file name: $relative"
            }
        }

        if ($relative.StartsWith("Database/", [StringComparison]::OrdinalIgnoreCase)) {
            $databaseRelative = $relative.Substring("Database/".Length)
            if ($databaseRelative.Contains("/") -or
                $databaseRelative -notin @(
                    [string]$manifest.databaseFileName,
                    ([string]$manifest.databaseFileName + "-wal"),
                    ([string]$manifest.databaseFileName + "-shm"),
                    ([string]$manifest.databaseFileName + "-journal"))) {
                throw "The backup manifest contains an unexpected SQLite database sidecar path: $relative"
            }
        }

        if ([long]$entry.length -lt 0 -or [string]$entry.sha256 -notmatch '^[A-Fa-f0-9]{64}
            throw "The backup manifest contains invalid size/hash metadata for: $relative"
        }

        $candidate = [System.IO.Path]::GetFullPath((Join-Path $backupFull ($relative.Replace("/", [System.IO.Path]::DirectorySeparatorChar))))
        if (-not (Test-CyberPathIsBelow -Candidate $candidate -Parent $backupFull)) {
            throw "The backup manifest path escapes the selected backup folder."
        }
    }

    if ($VerifyFiles) {
        foreach ($entry in $entries) {
            $relative = [string]$entry.path
            $filePath = Join-Path $backupFull ($relative.Replace("/", [System.IO.Path]::DirectorySeparatorChar))
            if (-not (Test-Path -LiteralPath $filePath -PathType Leaf)) {
                throw "A file listed in the backup is missing: $relative"
            }

            $file = Get-Item -LiteralPath $filePath
            if ([long]$file.Length -ne [long]$entry.length) {
                throw "A backup file has an unexpected size: $relative"
            }

            $actualHash = (Get-FileHash -LiteralPath $filePath -Algorithm SHA256).Hash
            if (-not [string]::Equals($actualHash, [string]$entry.sha256, [StringComparison]::OrdinalIgnoreCase)) {
                throw "A backup file failed its SHA-256 check: $relative"
            }
        }
    }

    return $manifest
}

function Invoke-CyberRobocopy {
    param(
        [Parameter(Mandatory = $true)][string]$Source,
        [Parameter(Mandatory = $true)][string]$Destination,
        [switch]$Mirror
    )

    New-Item -ItemType Directory -Force -Path $Destination | Out-Null
    if (-not (Test-Path -LiteralPath $Source -PathType Container)) {
        if ($Mirror) {
            Get-ChildItem -LiteralPath $Destination -Force -ErrorAction SilentlyContinue |
                Remove-Item -Recurse -Force
        }
        return
    }

    $arguments = @(
        $Source,
        $Destination,
        $(if ($Mirror) { "/MIR" } else { "/E" }),
        "/COPY:DAT",
        "/DCOPY:DAT",
        "/R:2",
        "/W:2",
        "/XJ",
        "/NP"
    )

    & "$env:SystemRoot\System32\robocopy.exe" @arguments | ForEach-Object { Write-Host $_ }
    $exitCode = $LASTEXITCODE
    # Robocopy codes 0..7 indicate success or success with differences.
    if ($exitCode -ge 8) {
        throw "Robocopy failed with exit code $exitCode while copying '$Source' to '$Destination'."
    }
}

function Stop-CyberServerService {
    param([Parameter(Mandatory = $true)][string]$ServiceName)

    $service = Get-Service -Name $ServiceName -ErrorAction Stop
    if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Stopped) {
        Stop-Service -Name $ServiceName -Force -ErrorAction Stop
        $service = Get-Service -Name $ServiceName -ErrorAction Stop
        $service.WaitForStatus(
            [System.ServiceProcess.ServiceControllerStatus]::Stopped,
            [TimeSpan]::FromSeconds(60))
    }
}

function Start-CyberServerService {
    param([Parameter(Mandatory = $true)][string]$ServiceName)

    $service = Get-Service -Name $ServiceName -ErrorAction Stop
    if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
        Start-Service -Name $ServiceName -ErrorAction Stop
        $service = Get-Service -Name $ServiceName -ErrorAction Stop
        $service.WaitForStatus(
            [System.ServiceProcess.ServiceControllerStatus]::Running,
            [TimeSpan]::FromSeconds(60))
    }
}

function Test-CyberServerHealth {
    param(
        [Parameter(Mandatory = $true)][string]$ServiceName,
        [ValidateRange(1, 180)][int]$TimeoutSeconds = 45
    )

    $registryPath = "HKLM:\SYSTEM\CurrentControlSet\Services\$ServiceName"
    $serviceEnvironment = @()
    try {
        $serviceEnvironment = @((Get-ItemProperty -Path $registryPath -Name Environment -ErrorAction Stop).Environment)
    }
    catch {
        $serviceEnvironment = @()
    }

    $mode = "Loopback"
    $port = 5180
    foreach ($entry in $serviceEnvironment) {
        if ($entry -match '^GameDesk__Cyber__Network__Mode=(.+)$') { $mode = $Matches[1] }
        if ($entry -match '^GameDesk__Cyber__Network__Port=(\d+)$') { $port = [int]$Matches[1] }
    }

    if ([string]::Equals($mode, "Lan", [StringComparison]::OrdinalIgnoreCase)) {
        $url = "https://localhost:$port/health/ready"
    }
    else {
        $url = "http://127.0.0.1:5180/health/ready"
    }

    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        try {
            if ($url.StartsWith("https://", [StringComparison]::OrdinalIgnoreCase)) {
                $response = Invoke-RestMethod -Uri $url -TimeoutSec 4 -SkipCertificateCheck
            }
            else {
                $response = Invoke-RestMethod -Uri $url -TimeoutSec 4
            }

            if ($response.status -eq "ready") {
                return $true
            }
        }
        catch {
            Start-Sleep -Seconds 1
        }
    } while ([DateTime]::UtcNow -lt $deadline)

    return $false
}
) {
            throw "The backup manifest contains invalid size/hash metadata for: $relative"
        }

        $candidate = [System.IO.Path]::GetFullPath((Join-Path $backupFull ($relative.Replace("/", [System.IO.Path]::DirectorySeparatorChar))))
        if (-not (Test-CyberPathIsBelow -Candidate $candidate -Parent $backupFull)) {
            throw "The backup manifest path escapes the selected backup folder."
        }
    }

    if ($VerifyFiles) {
        foreach ($entry in $entries) {
            $relative = [string]$entry.path
            $filePath = Join-Path $backupFull ($relative.Replace("/", [System.IO.Path]::DirectorySeparatorChar))
            if (-not (Test-Path -LiteralPath $filePath -PathType Leaf)) {
                throw "A file listed in the backup is missing: $relative"
            }

            $file = Get-Item -LiteralPath $filePath
            if ([long]$file.Length -ne [long]$entry.length) {
                throw "A backup file has an unexpected size: $relative"
            }

            $actualHash = (Get-FileHash -LiteralPath $filePath -Algorithm SHA256).Hash
            if (-not [string]::Equals($actualHash, [string]$entry.sha256, [StringComparison]::OrdinalIgnoreCase)) {
                throw "A backup file failed its SHA-256 check: $relative"
            }
        }
    }

    return $manifest
}

function Invoke-CyberRobocopy {
    param(
        [Parameter(Mandatory = $true)][string]$Source,
        [Parameter(Mandatory = $true)][string]$Destination,
        [switch]$Mirror
    )

    New-Item -ItemType Directory -Force -Path $Destination | Out-Null
    if (-not (Test-Path -LiteralPath $Source -PathType Container)) {
        if ($Mirror) {
            Get-ChildItem -LiteralPath $Destination -Force -ErrorAction SilentlyContinue |
                Remove-Item -Recurse -Force
        }
        return
    }

    $arguments = @(
        $Source,
        $Destination,
        $(if ($Mirror) { "/MIR" } else { "/E" }),
        "/COPY:DAT",
        "/DCOPY:DAT",
        "/R:2",
        "/W:2",
        "/XJ",
        "/NP"
    )

    & "$env:SystemRoot\System32\robocopy.exe" @arguments
    $exitCode = $LASTEXITCODE
    # Robocopy codes 0..7 indicate success or success with differences.
    if ($exitCode -ge 8) {
        throw "Robocopy failed with exit code $exitCode while copying '$Source' to '$Destination'."
    }
}

function Stop-CyberServerService {
    param([Parameter(Mandatory = $true)][string]$ServiceName)

    $service = Get-Service -Name $ServiceName -ErrorAction Stop
    if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Stopped) {
        Stop-Service -Name $ServiceName -Force -ErrorAction Stop
        $service = Get-Service -Name $ServiceName -ErrorAction Stop
        $service.WaitForStatus(
            [System.ServiceProcess.ServiceControllerStatus]::Stopped,
            [TimeSpan]::FromSeconds(60))
    }
}

function Start-CyberServerService {
    param([Parameter(Mandatory = $true)][string]$ServiceName)

    $service = Get-Service -Name $ServiceName -ErrorAction Stop
    if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
        Start-Service -Name $ServiceName -ErrorAction Stop
        $service = Get-Service -Name $ServiceName -ErrorAction Stop
        $service.WaitForStatus(
            [System.ServiceProcess.ServiceControllerStatus]::Running,
            [TimeSpan]::FromSeconds(60))
    }
}

function Test-CyberServerHealth {
    param(
        [Parameter(Mandatory = $true)][string]$ServiceName,
        [ValidateRange(1, 180)][int]$TimeoutSeconds = 45
    )

    $registryPath = "HKLM:\SYSTEM\CurrentControlSet\Services\$ServiceName"
    $serviceEnvironment = @()
    try {
        $serviceEnvironment = @((Get-ItemProperty -Path $registryPath -Name Environment -ErrorAction Stop).Environment)
    }
    catch {
        $serviceEnvironment = @()
    }

    $mode = "Loopback"
    $port = 5180
    foreach ($entry in $serviceEnvironment) {
        if ($entry -match '^GameDesk__Cyber__Network__Mode=(.+)$') { $mode = $Matches[1] }
        if ($entry -match '^GameDesk__Cyber__Network__Port=(\d+)$') { $port = [int]$Matches[1] }
    }

    if ([string]::Equals($mode, "Lan", [StringComparison]::OrdinalIgnoreCase)) {
        $url = "https://localhost:$port/health/ready"
    }
    else {
        $url = "http://127.0.0.1:5180/health/ready"
    }

    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        try {
            if ($url.StartsWith("https://", [StringComparison]::OrdinalIgnoreCase)) {
                $response = Invoke-RestMethod -Uri $url -TimeoutSec 4 -SkipCertificateCheck
            }
            else {
                $response = Invoke-RestMethod -Uri $url -TimeoutSec 4
            }

            if ($response.status -eq "ready") {
                return $true
            }
        }
        catch {
            Start-Sleep -Seconds 1
        }
    } while ([DateTime]::UtcNow -lt $deadline)

    return $false
}
