[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string] $ServerUrl,

    [Parameter(Mandatory = $true)]
    [string] $AccessToken,

    [Parameter(Mandatory = $true)]
    [Guid] $GameId,

    [Parameter(Mandatory = $true)]
    [string] $Version,

    [Parameter(Mandatory = $true)]
    [string] $PackagePath,

    [ValidateSet("stable", "beta", "test")]
    [string] $Channel = "stable",

    [Guid[]] $DeviceId = @()
)

$ErrorActionPreference = "Stop"
$ServerUrl = $ServerUrl.TrimEnd("/")
$Package = Get-Item -LiteralPath $PackagePath
if (-not $Package.Exists -or $Package.Length -eq 0) {
    throw "The game package does not exist or is empty."
}

if ($Package.Extension -ne ".zip") {
    throw "Game Depot packages must be .zip files."
}

$Headers = @{ Authorization = "Bearer $AccessToken" }
$ReleaseUri = "$ServerUrl/api/v1/games/$GameId/releases"

Write-Host "Uploading game version $Version to the central Game Depot..."
$Release = Invoke-RestMethod -Method Post -Uri $ReleaseUri -Headers $Headers -Form @{
    version = $Version
    channel = $Channel
    package = $Package
}

if (-not $Release.releaseId) {
    throw "The server did not return a valid release ID."
}

Write-Host "Release created: $($Release.releaseId)"
Write-Host "Package SHA-256: $($Release.packageSha256)"
Write-Host "Files in release: $($Release.fileCount)"

$DeploymentUri = "$ServerUrl/api/v1/games/$GameId/releases/$($Release.releaseId)/deploy"
$Body = @{ deviceIds = @($DeviceId | ForEach-Object { $_.ToString() }) } | ConvertTo-Json -Depth 4

Write-Host "Queueing the release for configured PCs..."
$Deployments = Invoke-RestMethod -Method Post -Uri $DeploymentUri -Headers $Headers -ContentType "application/json" -Body $Body

$Deployments | Sort-Object deviceName | Format-Table deviceName, version, status, attemptCount -AutoSize
Write-Host "Done. PCs download the package from the central server over the shop LAN."
Write-Host "If -DeviceId is omitted, every enabled PC with this game configured is targeted."
