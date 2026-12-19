# Configure GameDesk Launcher as a per-user Windows Shell Launcher shell.
# This does NOT configure AppLocker/WDAC and is NOT a complete kiosk security boundary.
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = "High")]
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$KioskUserName,
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$RecoveryAdminUserName,
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$LauncherPath,
    [string]$StateRoot = (Join-Path $env:ProgramData "GameDesk\Cyber\Kiosk")
)

$ErrorActionPreference = "Stop"
$namespace = "root\standardcimv2\embedded"
$adminGroupSid = "S-1-5-32-544"
$usersGroupSid = "S-1-5-32-545"
$authenticatedUsersSid = "S-1-5-11"
$everyoneSid = "S-1-1-0"
$writeMask = [int](
    [System.Security.AccessControl.FileSystemRights]::WriteData -bor
    [System.Security.AccessControl.FileSystemRights]::AppendData -bor
    [System.Security.AccessControl.FileSystemRights]::CreateFiles -bor
    [System.Security.AccessControl.FileSystemRights]::CreateDirectories -bor
    [System.Security.AccessControl.FileSystemRights]::WriteAttributes -bor
    [System.Security.AccessControl.FileSystemRights]::WriteExtendedAttributes -bor
    [System.Security.AccessControl.FileSystemRights]::Delete -bor
    [System.Security.AccessControl.FileSystemRights]::DeleteSubdirectoriesAndFiles -bor
    [System.Security.AccessControl.FileSystemRights]::ChangePermissions -bor
    [System.Security.AccessControl.FileSystemRights]::TakeOwnership
)

function Assert-Administrator {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw "Run this command from elevated PowerShell 7."
    }
}

function Get-LocalUserSid {
    param([string]$Name)
    $localUser = Get-LocalUser -Name $Name -ErrorAction Stop
    if (-not $localUser.Enabled) {
        throw "Local account '$Name' is disabled."
    }
    return $localUser.SID.Value
}

function Assert-NoUntrustedWriteAccess {
    param([string]$Path)
    $acl = Get-Acl -LiteralPath $Path
    foreach ($rule in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) {
        if ($rule.AccessControlType -ne [System.Security.AccessControl.AccessControlType]::Allow) { continue }
        $sid = $rule.IdentityReference.Value
        if ($sid -notin @($authenticatedUsersSid, $usersGroupSid, $everyoneSid)) { continue }
        if (([int]$rule.FileSystemRights -band $writeMask) -ne 0) {
            throw "Untrusted local users have write-capable access to '$Path'. Move the Launcher to a protected Program Files directory before configuring the shell."
        }
    }
}

function Assert-ProtectedLauncher {
    param([string]$Path)
    if (-not [IO.Path]::IsPathFullyQualified($Path) -or
        [IO.Path]::GetExtension($Path) -ine ".exe" -or
        -not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "LauncherPath must be a full path to an existing GameDesk.Cyber.Launcher.exe."
    }

    $fullPath = [IO.Path]::GetFullPath((Resolve-Path -LiteralPath $Path).Path)
    $programFiles = [IO.Path]::GetFullPath($env:ProgramFiles).TrimEnd('\')
    if (-not $fullPath.StartsWith($programFiles + "\", [StringComparison]::OrdinalIgnoreCase)) {
        throw "The kiosk Launcher must be installed below Program Files; user-writable or temporary paths are not accepted."
    }

    $current = Get-Item -LiteralPath $fullPath -Force
    if (($current.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "The Launcher executable cannot be a reparse point."
    }
    Assert-NoUntrustedWriteAccess -Path $fullPath

    $directory = Split-Path -Parent $fullPath
    while ($directory -and $directory.StartsWith($programFiles, [StringComparison]::OrdinalIgnoreCase)) {
        $directoryItem = Get-Item -LiteralPath $directory -Force
        if (($directoryItem.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw "A Launcher parent directory is a reparse point: '$directory'."
        }
        Assert-NoUntrustedWriteAccess -Path $directory
        if ([string]::Equals($directory.TrimEnd('\'), $programFiles, [StringComparison]::OrdinalIgnoreCase)) { break }
        $directory = Split-Path -Parent $directory
    }
    return $fullPath
}

function Assert-SupportedEdition {
    $os = Get-CimInstance -ClassName Win32_OperatingSystem
    if ([int]$os.ProductType -ne 1) {
        throw "Shell Launcher kiosk setup is supported here only on Windows client editions, not Windows Server."
    }
    $editionId = [string](Get-ItemPropertyValue -LiteralPath "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion" -Name "EditionID")
    $supported = @("Enterprise", "EnterpriseN", "EnterpriseS", "Education", "IoTEnterprise", "IoTEnterpriseS")
    if ($editionId -notin $supported) {
        throw "Edition '$editionId' is not in the supported Shell Launcher edition list (Enterprise, Education, IoT Enterprise)."
    }
    foreach ($featureName in @("Client-DeviceLockdown", "Client-EmbeddedShellLauncher")) {
        $feature = Get-WindowsOptionalFeature -Online -FeatureName $featureName -ErrorAction Stop
        if ([string]$feature.State -ne "Enabled") {
            throw "Windows feature '$featureName' must already be enabled. Enable it during a maintenance window, restart Windows, and rerun this command."
        }
    }
}

function Get-WeslClass {
    try {
        return [wmiclass]'\\.\root\standardcimv2\embedded:WESL_UserSetting'
    }
    catch {
        throw "Shell Launcher WMI provider is unavailable. Verify the supported Windows edition and optional feature state. $($_.Exception.Message)"
    }
}

function Get-WeslUserEntry {
    param([string]$Sid)
    $matches = @(Get-CimInstance -Namespace $namespace -ClassName WESL_UserSetting -ErrorAction Stop |
        Where-Object { $_.Sid -eq $Sid })
    if ($matches.Count -gt 1) {
        throw "More than one Shell Launcher configuration was returned for SID '$Sid'; refusing to change an ambiguous configuration."
    }
    if ($matches.Count -eq 0) { return $null }
    $entry = $matches[0]
    return [ordered]@{
        Sid = [string]$entry.Sid
        Shell = [string]$entry.Shell
        CustomReturnCodes = @($entry.CustomReturnCodes | ForEach-Object { [int]$_ })
        CustomReturnCodesAction = @($entry.CustomReturnCodesAction | ForEach-Object { [int]$_ })
        DefaultAction = [int]$entry.DefaultAction
    }
}

function Invoke-WeslResult {
    param([object]$Result, [string]$Operation)
    $returnValue = if ($null -ne $Result.PSObject.Properties["ReturnValue"]) {
        [uint32]$Result.ReturnValue
    } else {
        [uint32]$Result
    }
    if ($returnValue -ne 0) { throw "$Operation failed with Shell Launcher WMI return code $returnValue." }
}

function Save-StateFile {
    param([string]$Path, [object]$State)
    $json = $State | ConvertTo-Json -Depth 12
    $temporaryPath = $Path + ".tmp"
    [IO.File]::WriteAllText($temporaryPath, $json, [Text.UTF8Encoding]::new($false))
    $stream = [IO.File]::Open($temporaryPath, [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    try { $stream.Flush($true) } finally { $stream.Dispose() }
    if (Test-Path -LiteralPath $Path) {
        [IO.File]::Replace($temporaryPath, $Path, $null, $true)
    } else {
        [IO.File]::Move($temporaryPath, $Path)
    }
}

Assert-Administrator
Assert-SupportedEdition

$kioskSid = Get-LocalUserSid -Name $KioskUserName
$recoverySid = Get-LocalUserSid -Name $RecoveryAdminUserName
if ($kioskSid -eq $recoverySid) { throw "The kiosk account and recovery administrator must be different local accounts." }
if ($kioskSid -match "-500$" -or $recoverySid -match "-500$") {
    throw "Do not use the built-in Administrator account for either the customer kiosk or recovery account."
}

$administrators = Get-LocalGroup -SID $adminGroupSid -ErrorAction Stop
$adminMembers = @(Get-LocalGroupMember -Group $administrators -ErrorAction Stop)
$kioskIsAdmin = $false
$recoveryIsAdmin = $false
foreach ($member in $adminMembers) {
    try {
        $memberSid = $member.SID.Value
        if ($memberSid -eq $kioskSid) { $kioskIsAdmin = $true }
        if ($memberSid -eq $recoverySid) { $recoveryIsAdmin = $true }
    } catch { }
}
if ($kioskIsAdmin) { throw "The kiosk account '$KioskUserName' is a local administrator. Use a dedicated standard local account." }
if (-not $recoveryIsAdmin) { throw "The recovery account '$RecoveryAdminUserName' is not a member of local Administrators." }

$resolvedLauncherPath = Assert-ProtectedLauncher -Path $LauncherPath
$stateRootFull = [IO.Path]::GetFullPath($StateRoot)
$statePath = Join-Path $stateRootFull ("shell-launcher-" + $kioskSid.Replace("-", "_") + ".json")
if (Test-Path -LiteralPath $statePath) {
    $existingState = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json
    if ($existingState.status -in @("Prepared", "Applied", "RollbackFailed")) {
        throw "An unfinished or active GameDesk Shell Launcher backup already exists at '$statePath'. Restore it before applying another configuration."
    }
    $statePath = Join-Path $stateRootFull ("shell-launcher-" + $kioskSid.Replace("-", "_") + "-" + [guid]::NewGuid().ToString("N") + ".json")
}

$shellLauncher = Get-WeslClass
$enabledResult = $shellLauncher.IsEnabled()
Invoke-WeslResult -Result $enabledResult -Operation "Read Shell Launcher enabled state"
$shellLauncherWasEnabled = [bool]$enabledResult.Enabled

$defaultResult = $shellLauncher.GetDefaultShell()
Invoke-WeslResult -Result $defaultResult -Operation "Read default Shell Launcher configuration"
$previousDefaultShell = [string]$defaultResult.Shell
$previousDefaultAction = [int]$defaultResult.DefaultAction
if ([string]::IsNullOrWhiteSpace($previousDefaultShell)) {
    throw "The existing default Shell Launcher shell could not be read; refusing to change a device without a verified fallback."
}

$previousKioskEntry = Get-WeslUserEntry -Sid $kioskSid
$previousRecoveryEntry = Get-WeslUserEntry -Sid $recoverySid
$state = [ordered]@{
    schemaVersion = 1
    status = "Prepared"
    createdAtUtc = [DateTime]::UtcNow.ToString("o")
    kioskUserName = $KioskUserName
    kioskUserSid = $kioskSid
    recoveryAdminUserName = $RecoveryAdminUserName
    recoveryAdminSid = $recoverySid
    launcherPath = $resolvedLauncherPath
    shellLauncherWasEnabled = $shellLauncherWasEnabled
    previousDefaultShell = $previousDefaultShell
    previousDefaultAction = $previousDefaultAction
    previousKioskEntry = $previousKioskEntry
    previousRecoveryEntry = $previousRecoveryEntry
    appRestrictionConfigured = $false
    note = "Shell Launcher changes the initial shell only. AppLocker/WDAC restrictions and physical acceptance tests are separate requirements."
}

if (-not $PSCmdlet.ShouldProcess(
    "local account '$KioskUserName' ($kioskSid)",
    "Configure GameDesk Launcher as a per-user shell; keep '$RecoveryAdminUserName' on Explorer and save rollback state")) {
    return
}

New-Item -ItemType Directory -Force -Path $stateRootFull | Out-Null
& icacls.exe $stateRootFull /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Could not restrict access to the kiosk rollback-state directory." }
Save-StateFile -Path $statePath -State $state

try {
    if (-not $shellLauncherWasEnabled) {
        Invoke-WeslResult -Result $shellLauncher.SetEnabled($true) -Operation "Enable Shell Launcher"
    }
    Invoke-WeslResult -Result $shellLauncher.SetDefaultShell("explorer.exe", 0) -Operation "Set safe default shell"
    Invoke-WeslResult -Result $shellLauncher.SetCustomShell($recoverySid, "explorer.exe", $null, $null, 0) -Operation "Configure recovery administrator shell"
    # Shell Launcher owns the watchdog process, not the short-lived UI window.
    # If the watchdog itself exits, action 0 asks Windows to restart the shell.
    $quotedLauncher = '"' + $resolvedLauncherPath + '" --watchdog'
    Invoke-WeslResult -Result $shellLauncher.SetCustomShell($kioskSid, $quotedLauncher, $null, $null, 0) -Operation "Configure GameDesk kiosk watchdog shell"

    $state.status = "Applied"
    $state.appliedAtUtc = [DateTime]::UtcNow.ToString("o")
    Save-StateFile -Path $statePath -State $state
}
catch {
    $applyError = $_
    try {
        if ($null -ne $previousKioskEntry) {
            Invoke-WeslResult -Result $shellLauncher.SetCustomShell(
                $kioskSid, $previousKioskEntry.Shell,
                [int[]]$previousKioskEntry.CustomReturnCodes,
                [int[]]$previousKioskEntry.CustomReturnCodesAction,
                [int]$previousKioskEntry.DefaultAction) -Operation "Rollback kiosk user shell"
        } else {
            Invoke-WeslResult -Result $shellLauncher.RemoveCustomShell($kioskSid) -Operation "Rollback kiosk user shell"
        }

        if ($null -ne $previousRecoveryEntry) {
            Invoke-WeslResult -Result $shellLauncher.SetCustomShell(
                $recoverySid, $previousRecoveryEntry.Shell,
                [int[]]$previousRecoveryEntry.CustomReturnCodes,
                [int[]]$previousRecoveryEntry.CustomReturnCodesAction,
                [int]$previousRecoveryEntry.DefaultAction) -Operation "Rollback recovery administrator shell"
        } else {
            Invoke-WeslResult -Result $shellLauncher.RemoveCustomShell($recoverySid) -Operation "Rollback recovery administrator shell"
        }
        Invoke-WeslResult -Result $shellLauncher.SetDefaultShell($previousDefaultShell, $previousDefaultAction) -Operation "Rollback default shell"
        if (-not $shellLauncherWasEnabled) {
            Invoke-WeslResult -Result $shellLauncher.SetEnabled($false) -Operation "Rollback Shell Launcher enabled state"
        }
        $state.status = "RolledBack"
        $state.rollbackAtUtc = [DateTime]::UtcNow.ToString("o")
        Save-StateFile -Path $statePath -State $state
    }
    catch {
        $state.status = "RollbackFailed"
        $state.rollbackError = $_.Exception.Message
        Save-StateFile -Path $statePath -State $state
        throw "Kiosk shell setup failed and automatic rollback also failed. Keep the recovery administrator signed in, inspect '$statePath', and restore Shell Launcher manually. Original error: $($applyError.Exception.Message). Rollback error: $($_.Exception.Message)"
    }
    throw $applyError
}

Write-Host "GameDesk Launcher is configured as the Shell Launcher shell for '$KioskUserName'." -ForegroundColor Green
Write-Host "Recovery administrator '$RecoveryAdminUserName' retains Explorer."
Write-Host "Rollback state: $statePath"
Write-Warning "Shell Launcher is NOT a complete kiosk security boundary. It does not block other desktop apps or system components. AppLocker/WDAC restrictions and physical sign-in/recovery tests are still required."
Write-Host "The new shell configuration takes effect at the kiosk user's next sign-in. Sign out only after verifying recovery access."
