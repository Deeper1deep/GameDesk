# Read-only discovery for planning a safe GameDesk Cyber kiosk rollout.
# This script does not enable features, change registry/Winlogon, create accounts,
# disable hotkeys, set a shell, or configure Assigned Access / Shell Launcher.
[CmdletBinding()]
param(
    [string]$OutputPath = (Join-Path ([Environment]::GetFolderPath("DesktopDirectory")) (
        "GameDeskCyber-KioskReadiness-" + [DateTime]::UtcNow.ToString("yyyyMMdd-HHmmss") + ".json"
    ))
)

$ErrorActionPreference = "Stop"
$checks = [System.Collections.Generic.List[object]]::new()

function Add-ReadinessCheck {
    param(
        [string]$Name,
        [ValidateSet("Pass", "Warn", "Blocked", "Unknown")][string]$Status,
        [string]$Detail,
        [bool]$Blocking = $false
    )
    $checks.Add([ordered]@{
        name = $Name
        status = $Status
        blocking = $Blocking
        detail = $Detail
    })
}

function Get-RegistryValue {
    param([string]$Path, [string]$Name)
    try {
        (Get-ItemProperty -LiteralPath $Path -Name $Name -ErrorAction Stop).$Name
    }
    catch {
        $null
    }
}

$os = Get-CimInstance -ClassName Win32_OperatingSystem
$cvPath = "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion"
$productName = [string](Get-RegistryValue $cvPath "ProductName")
$editionId = [string](Get-RegistryValue $cvPath "EditionID")
$displayVersion = [string](Get-RegistryValue $cvPath "DisplayVersion")
$editionText = ($productName + " " + $editionId).Trim()
$isClient = ([int]$os.ProductType -eq 1)
$assignedSupported = $isClient -and ($editionText -match "(?i)(\\bPro\\b|Professional|Enterprise|Education|IoT\\s*Enterprise)")
$shellSupported = $isClient -and ($editionText -match "(?i)(Enterprise|Education|IoT\\s*Enterprise)")
$anyKioskModeSupported = $assignedSupported -or $shellSupported
if ($anyKioskModeSupported) {
    Add-ReadinessCheck "At least one supported kiosk mode" "Pass" "The detected edition supports at least one documented Windows kiosk technology."
}
else {
    Add-ReadinessCheck "At least one supported kiosk mode" "Blocked" "No supported Assigned Access or Shell Launcher mode was identified for this edition." $true
}

if ($isClient) {
    Add-ReadinessCheck "Windows client operating system" "Pass" "Windows client OS detected."
}
else {
    Add-ReadinessCheck "Windows client operating system" "Blocked" "This is not a Windows client OS; this probe does not validate Windows Server kiosk behavior." $true
}

if ($assignedSupported) {
    Add-ReadinessCheck "Assigned Access edition support" "Pass" "The detected Windows client edition is in the documented Assigned Access edition family."
}
else {
    $status = if ($shellSupported) { "Warn" } else { "Blocked" }
    Add-ReadinessCheck "Assigned Access edition support" $status "The detected edition is not identified as supported for Assigned Access." ($status -eq "Blocked")
}

if ($shellSupported) {
    Add-ReadinessCheck "Shell Launcher edition support" "Pass" "The detected Windows client edition is in the documented Shell Launcher edition family."
}
if ($shellSupported) {
    Add-ReadinessCheck "Shell Launcher is not a complete security boundary" "Warn" "Shell Launcher replaces the initial shell but does not by itself prevent access to other desktop apps or system components. A kiosk design must add and test the required application and policy restrictions."
}
else {
    $status = if ($assignedSupported) { "Warn" } else { "Blocked" }
    Add-ReadinessCheck "Shell Launcher edition support" $status "Shell Launcher requires a supported Enterprise, Education, or IoT Enterprise client edition. An unsupported Shell Launcher mode does not block a different supported kiosk mode." ($status -eq "Blocked")
}

$uac = Get-RegistryValue "HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System" "EnableLUA"
if ($null -eq $uac) {
    Add-ReadinessCheck "User Account Control" "Unknown" "The UAC EnableLUA policy could not be read."
}
elseif ([int]$uac -eq 1) {
    Add-ReadinessCheck "User Account Control" "Pass" "UAC is enabled; Microsoft requires it for the single-app Assigned Access scenario."
}
else {
    if ($shellSupported) {
        Add-ReadinessCheck "User Account Control" "Warn" "UAC is disabled, which blocks the single-app Assigned Access scenario. A Shell Launcher design may remain available, but the security policy should still be reviewed."
    }
    else {
        Add-ReadinessCheck "User Account Control" "Blocked" "UAC is disabled. Review and enable the required security policy before planning single-app Assigned Access." $true
    }
}

$sessionId = [Diagnostics.Process]::GetCurrentProcess().SessionId
$sessionName = [string]$env:SESSIONNAME
if ($sessionId -eq 0 -or $sessionName -match "(?i)^RDP-") {
    Add-ReadinessCheck "Local console session" "Warn" "The probe is running in Session $sessionId ($sessionName). Kiosk acceptance must include a physical-console sign-in; RDP alone is insufficient."
}
else {
    Add-ReadinessCheck "Local console session" "Pass" "The current process is not in Session 0 or a detected RDP session. Physical-console acceptance is still required."
}

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
$elevated = $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if ($elevated) {
    Add-ReadinessCheck "Administrative elevation" "Pass" "The current PowerShell process is elevated."
}
else {
    Add-ReadinessCheck "Administrative elevation" "Warn" "This read-only probe does not require elevation. Future kiosk configuration and recovery must be performed by an authorized administrator."
}

$adminMemberCount = $null
try {
    $adminGroup = Get-LocalGroup -SID "S-1-5-32-544" -ErrorAction Stop
    $adminMemberCount = @(Get-LocalGroupMember -Group $adminGroup -ErrorAction Stop).Count
    if ($adminMemberCount -gt 0) {
        Add-ReadinessCheck "Administrator recovery path" "Pass" "$adminMemberCount Administrators group member(s) detected; account names are not exported. This is only a membership check; verify that an authorized administrator can actually sign in before kiosk configuration."
    }
    else {
        Add-ReadinessCheck "Administrator recovery path" "Blocked" "The local Administrators group appears empty. Do not configure kiosk restrictions without a verified recovery administrator." $true
    }
}
catch {
    Add-ReadinessCheck "Administrator recovery path" "Unknown" "Local Administrators membership could not be enumerated; account names are never exported."
}

$shellValue = [string](Get-RegistryValue "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon" "Shell")
if ([string]::IsNullOrWhiteSpace($shellValue)) {
    Add-ReadinessCheck "Current Windows shell" "Unknown" "The Winlogon Shell value could not be read."
}
elseif ($shellValue.Trim() -match "(?i)^explorer\.exe$") {
    Add-ReadinessCheck "Current Windows shell" "Pass" "The current Winlogon shell is Explorer.exe. This probe did not change it."
}
else {
    Add-ReadinessCheck "Current Windows shell" "Warn" "A non-default Winlogon shell is configured. Understand its recovery behavior before kiosk changes."
}

$assignedCommands = @(
    Get-Command -Name "Get-AssignedAccess" -ErrorAction SilentlyContinue
    Get-Command -Name "Set-AssignedAccess" -ErrorAction SilentlyContinue
) | Where-Object { $null -ne $_ }
if ($assignedCommands.Count -gt 0) {
    Add-ReadinessCheck "Assigned Access management tools" "Pass" "Assigned Access command(s) are available: $($assignedCommands.Name -join ', '). No configuration was read or changed."
}
elseif ($assignedSupported) {
    Add-ReadinessCheck "Assigned Access management tools" "Warn" "The edition family supports Assigned Access, but the expected PowerShell command(s) were not found in this session."
}
else {
    Add-ReadinessCheck "Assigned Access management tools" "Unknown" "Assigned Access management commands were not found."
}

$featureState = "Unknown"
try {
    $feature = Get-WindowsOptionalFeature -Online -FeatureName "Client-EmbeddedShellLauncher" -ErrorAction Stop
    $featureState = [string]$feature.State
    if ($featureState -eq "Enabled") {
        Add-ReadinessCheck "Shell Launcher optional feature" "Pass" "Client-EmbeddedShellLauncher is enabled; this probe did not modify it."
    }
    elseif ($shellSupported) {
        Add-ReadinessCheck "Shell Launcher optional feature" "Warn" "Feature state is '$featureState'. The read-only probe does not enable or disable Windows features."
    }
    else {
        Add-ReadinessCheck "Shell Launcher optional feature" "Unknown" "Feature state is '$featureState', but the current edition is not identified as supported."
    }
}
catch {
    Add-ReadinessCheck "Shell Launcher optional feature" "Unknown" "The optional feature state could not be queried on this machine."
}

try {
    $provider = Get-CimClass -Namespace "root/standardcimv2/embedded" -ClassName "WESL_UserSetting" -ErrorAction Stop
    if ($null -ne $provider) {
        Add-ReadinessCheck "Shell Launcher management provider" "Pass" "The Shell Launcher WMI provider class is present. Its configured shell values were not queried."
    }
}
catch {
    Add-ReadinessCheck "Shell Launcher management provider" "Unknown" "The Shell Launcher WMI provider class is not available or could not be queried."
}

$agent = Get-CimInstance -ClassName Win32_Service -Filter "Name='GameDeskCyberAgent'" -ErrorAction SilentlyContinue
if ($null -eq $agent) {
    Add-ReadinessCheck "GameDesk Cyber Agent service" "Warn" "The Agent service is not installed; this is informational and does not determine Windows kiosk edition support."
}
else {
    Add-ReadinessCheck "GameDesk Cyber Agent service" "Pass" "Agent service is installed; state '$($agent.State)', start mode '$($agent.StartMode)'."
}

$blockingCount = @($checks | Where-Object { $_.blocking }).Count
$warningCount = @($checks | Where-Object { $_.status -eq "Warn" }).Count
$unknownCount = @($checks | Where-Object { $_.status -eq "Unknown" }).Count
$modes = [System.Collections.Generic.List[string]]::new()
if ($assignedSupported) { $modes.Add("AssignedAccess") }
if ($shellSupported) { $modes.Add("ShellLauncher") }

$report = [ordered]@{
    schemaVersion = 1
    generatedAtUtc = [DateTime]::UtcNow.ToString("o")
    machineName = $env:COMPUTERNAME
    operatingSystem = [ordered]@{
        caption = [string]$os.Caption
        productName = $productName
        editionId = $editionId
        displayVersion = $displayVersion
        version = [string]$os.Version
        buildNumber = [string]$os.BuildNumber
        architecture = [string]$os.OSArchitecture
        productType = [int]$os.ProductType
        lastBootUtc = $os.LastBootUpTime.ToUniversalTime().ToString("o")
    }
    executionContext = [ordered]@{
        processSessionId = $sessionId
        sessionName = $sessionName
        elevated = [bool]$elevated
        uacEnableLUA = if ($null -eq $uac) { $null } else { [int]$uac }
    }
    kioskDiscovery = [ordered]@{
        supportedModesByDetectedEdition = @($modes)
        shellLauncherOptionalFeatureState = $featureState
        winlogonShell = $shellValue
        administratorGroupMemberCount = $adminMemberCount
    }
    summary = [ordered]@{
        blockingChecks = $blockingCount
        warnings = $warningCount
        unknown = $unknownCount
        recommendation = if ($blockingCount -gt 0) {
            "Blocked: resolve blocking checks and verify administrator recovery before planning kiosk configuration."
        }
        elseif ($modes.Count -eq 0) {
            "No supported kiosk mode was identified for this edition."
        }
        else {
            "Discovery only: validate the kiosk design, owner recovery route, and real game workflow before configuration."
        }
        changesMade = $false
    }
    checks = @($checks)
    safety = [ordered]@{
        mode = "ReadOnly"
        changedWindowsSettings = $false
        changedRegistry = $false
        changedWinlogonShell = $false
        enabledOrDisabledFeatures = $false
        changedAssignedAccess = $false
        changedShellLauncher = $false
        exportedAccountNames = $false
        excludedSecrets = @("Passwords", "Tokens", "Private keys", "Account names", "Customer data")
    }
}

$fullPath = [System.IO.Path]::GetFullPath($OutputPath)
$outputDirectory = Split-Path -Parent $fullPath
if (-not [string]::IsNullOrWhiteSpace($outputDirectory)) {
    New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
}
$json = $report | ConvertTo-Json -Depth 10
[System.IO.File]::WriteAllText($fullPath, $json, [System.Text.UTF8Encoding]::new($false))

Write-Host "GameDesk Cyber kiosk readiness discovery completed (read-only)." -ForegroundColor Cyan
Write-Host "Detected edition modes: $($modes -join ', ')"
Write-Host "Blocking checks: $blockingCount | Warnings: $warningCount | Unknown: $unknownCount"
Write-Host "No Windows settings were changed."
Write-Host "Report: $fullPath"
Write-Output $fullPath
