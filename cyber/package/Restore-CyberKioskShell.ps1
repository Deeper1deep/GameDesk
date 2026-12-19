# Restore a previously saved GameDesk Shell Launcher configuration for one kiosk user.
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = "High")]
param(
    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Leaf })]
    [string]$StatePath
)

$ErrorActionPreference = "Stop"
$namespace = "root\standardcimv2\embedded"

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "Run this command from elevated PowerShell 7."
}

$resolvedStatePath = [IO.Path]::GetFullPath((Resolve-Path -LiteralPath $StatePath).Path)
$stateItem = Get-Item -LiteralPath $resolvedStatePath -Force
if (($stateItem.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
    throw "The kiosk rollback state file cannot be a reparse point."
}
$stateDirectory = Split-Path -Parent $resolvedStatePath
$directoryItem = Get-Item -LiteralPath $stateDirectory -Force
if (($directoryItem.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
    throw "The kiosk rollback state directory cannot be a reparse point."
}
$writeRights = [int](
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
foreach ($aclPath in @($resolvedStatePath, $stateDirectory)) {
    $acl = Get-Acl -LiteralPath $aclPath
    foreach ($rule in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) {
        if ($rule.AccessControlType -ne [System.Security.AccessControl.AccessControlType]::Allow) { continue }
        if ($rule.IdentityReference.Value -notin @("S-1-5-11", "S-1-5-32-545", "S-1-1-0")) { continue }
        if (([int]$rule.FileSystemRights -band $writeRights) -ne 0) {
            throw "The kiosk rollback state file or directory is writable by an untrusted local group."
        }
    }
}
$state = Get-Content -LiteralPath $resolvedStatePath -Raw | ConvertFrom-Json
if ($state.schemaVersion -ne 1 -or
    [string]::IsNullOrWhiteSpace([string]$state.kioskUserSid) -or
    [string]::IsNullOrWhiteSpace([string]$state.recoveryAdminSid) -or
    [string]::IsNullOrWhiteSpace([string]$state.previousDefaultShell)) {
    throw "The kiosk rollback state file is invalid or incomplete."
}
if ($state.status -notin @("Prepared", "Applied", "RollbackFailed")) {
    throw "State status '$($state.status)' is not active; refusing to replay this rollback."
}
if (-not $PSCmdlet.ShouldProcess(
    "Shell Launcher configuration for '$($state.kioskUserName)'",
    "Restore the saved kiosk, recovery-administrator, and default shell configuration")) {
    return
}

$shellLauncher = [wmiclass]'\\.\root\standardcimv2\embedded:WESL_UserSetting'
function Invoke-WeslResult {
    param([object]$Result, [string]$Operation)
    $returnValue = if ($null -ne $Result.PSObject.Properties["ReturnValue"]) {
        [uint32]$Result.ReturnValue
    } else {
        [uint32]$Result
    }
    if ($returnValue -ne 0) {
        throw "$Operation failed with Shell Launcher WMI return code $returnValue."
    }
}

function Restore-UserEntry {
    param([string]$Sid, [object]$Entry, [string]$Description)
    if ($null -ne $Entry) {
        $codes = $null
        $actions = $null
        if ($null -ne $Entry.CustomReturnCodes -and $Entry.CustomReturnCodes.Count -gt 0) {
            $codes = [int[]]$Entry.CustomReturnCodes
        }
        if ($null -ne $Entry.CustomReturnCodesAction -and $Entry.CustomReturnCodesAction.Count -gt 0) {
            $actions = [int[]]$Entry.CustomReturnCodesAction
        }
        Invoke-WeslResult -Result $shellLauncher.SetCustomShell(
            $Sid, [string]$Entry.Shell, $codes, $actions, [int]$Entry.DefaultAction) -Operation $Description
    } else {
        Invoke-WeslResult -Result $shellLauncher.RemoveCustomShell($Sid) -Operation $Description
    }
}

try {
    Restore-UserEntry -Sid ([string]$state.kioskUserSid) -Entry $state.previousKioskEntry -Description "Restore previous kiosk-user shell"
    Restore-UserEntry -Sid ([string]$state.recoveryAdminSid) -Entry $state.previousRecoveryEntry -Description "Restore previous recovery-administrator shell"
    Invoke-WeslResult -Result $shellLauncher.SetDefaultShell(
        [string]$state.previousDefaultShell, [int]$state.previousDefaultAction) -Operation "Restore previous default shell"

    if (-not [bool]$state.shellLauncherWasEnabled) {
        $remainingEntries = @(Get-CimInstance -Namespace $namespace -ClassName WESL_UserSetting -ErrorAction Stop)
        if ($remainingEntries.Count -eq 0) {
            Invoke-WeslResult -Result $shellLauncher.SetEnabled($false) -Operation "Restore Shell Launcher disabled state"
        } else {
            Write-Warning "Other per-user/group shell entries remain. Shell Launcher was left enabled to avoid breaking them."
        }
    }

    $state.status = "Restored"
    $state.restoredAtUtc = [DateTime]::UtcNow.ToString("o")
    $state | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $resolvedStatePath -Encoding utf8
}
catch {
    $state.status = "RollbackFailed"
    $state.rollbackError = $_.Exception.Message
    $state | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $resolvedStatePath -Encoding utf8
    throw
}

Write-Host "GameDesk Shell Launcher configuration has been restored." -ForegroundColor Green
Write-Host "Rollback state retained at: $StatePath"
Write-Warning "Shell Launcher optional features are intentionally left installed."
