# Read-only AppLocker discovery for GameDesk Cyber kiosk planning.
# This script never changes policy, service startup, registry, or Windows features.
[CmdletBinding()]
param(
    [string]$OutputPath = (Join-Path ([IO.Path]::GetTempPath()) ("GameDeskCyber-AppLockerReadiness-" + [DateTime]::UtcNow.ToString("yyyyMMdd-HHmmss") + ".json"))
)

$ErrorActionPreference = "Stop"
$checks = [System.Collections.Generic.List[object]]::new()

function Add-Check {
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

$os = Get-CimInstance -ClassName Win32_OperatingSystem
$isWindowsClient = [int]$os.ProductType -eq 1
if ($isWindowsClient) {
    Add-Check "Windows client OS" "Pass" "A Windows client operating system was detected."
} else {
    Add-Check "Windows client OS" "Blocked" "This discovery report is intended for Windows 10/11 client PCs." $true
}

$commands = @("Get-AppLockerPolicy", "Set-AppLockerPolicy", "Test-AppLockerPolicy", "New-AppLockerPolicy")
$available = @{}
foreach ($name in $commands) {
    $available[$name] = $null -ne (Get-Command -Name $name -ErrorAction SilentlyContinue)
}
if ($available["Get-AppLockerPolicy"] -and $available["Set-AppLockerPolicy"] -and $available["Test-AppLockerPolicy"]) {
    Add-Check "AppLocker PowerShell tooling" "Pass" "AppLocker policy inspection and validation commands are available."
} else {
    $missing = @($commands | Where-Object { -not $available[$_] })
    Add-Check "AppLocker PowerShell tooling" "Unknown" ("AppLocker tooling is incomplete or unavailable: " + ($missing -join ", ") + ". No policy changes were attempted.")
}

$appId = Get-CimInstance -ClassName Win32_Service -Filter "Name='AppIDSvc'" -ErrorAction SilentlyContinue
if ($null -eq $appId) {
    Add-Check "Application Identity service" "Unknown" "The AppIDSvc service could not be queried."
} elseif ($appId.State -eq "Running") {
    Add-Check "Application Identity service" "Pass" "Application Identity is running."
} else {
    Add-Check "Application Identity service" "Warn" ("Application Identity state is '" + [string]$appId.State + "'. AppLocker enforcement may not be active.")
}

$collections = @()
$policyRead = $false
if ($available["Get-AppLockerPolicy"]) {
    try {
        [xml]$policyXml = Get-AppLockerPolicy -Effective -Xml
        $policyRead = $true
        foreach ($node in @($policyXml.AppLockerPolicy.RuleCollection)) {
            if ($null -eq $node) { continue }
            $ruleCount = @($node.ChildNodes | Where-Object { $_.NodeType -eq [System.Xml.XmlNodeType]::Element }).Count
            $collections += [ordered]@{
                type = [string]$node.Type
                enforcementMode = [string]$node.EnforcementMode
                ruleCount = $ruleCount
            }
        }

        if ($collections.Count -eq 0) {
            Add-Check "Effective AppLocker policy" "Warn" "No AppLocker rule collections were returned. This does not prove that application execution is restricted."
        } else {
            $enforced = @($collections | Where-Object { $_.enforcementMode -eq "Enabled" }).Count
            $audit = @($collections | Where-Object { $_.enforcementMode -eq "AuditOnly" }).Count
            $notConfigured = @($collections | Where-Object { $_.enforcementMode -eq "NotConfigured" }).Count
            if ($enforced -gt 0 -and $audit -eq 0 -and $notConfigured -eq 0) {
                Add-Check "Effective AppLocker policy" "Pass" "All returned rule collections are configured for enforcement. Validate actual game and recovery workflows before relying on this policy."
            } elseif ($audit -gt 0) {
                Add-Check "Effective AppLocker policy" "Warn" "One or more rule collections are audit-only; matching events are logged but applications are not blocked."
            } else {
                Add-Check "Effective AppLocker policy" "Warn" "AppLocker collections are not all enforced. A Shell Launcher shell alone is not a complete kiosk boundary."
            }
        }
    } catch {
        Add-Check "Effective AppLocker policy" "Unknown" "The effective policy could not be read. Error type: $($_.Exception.GetType().Name)."
    }
} else {
    Add-Check "Effective AppLocker policy" "Unknown" "Get-AppLockerPolicy is unavailable; effective policy could not be inspected."
}

$blocking = @($checks | Where-Object { $_.blocking }).Count
$warnings = @($checks | Where-Object { $_.status -eq "Warn" }).Count
$unknown = @($checks | Where-Object { $_.status -eq "Unknown" }).Count
$report = [ordered]@{
    schemaVersion = 1
    generatedAtUtc = [DateTime]::UtcNow.ToString("o")
    machineName = $env:COMPUTERNAME
    operatingSystem = [ordered]@{
        caption = [string]$os.Caption
        version = [string]$os.Version
        buildNumber = [string]$os.BuildNumber
        productType = [int]$os.ProductType
        architecture = [string]$os.OSArchitecture
    }
    appLocker = [ordered]@{
        commandAvailability = $available
        effectivePolicyRead = $policyRead
        collections = @($collections)
    }
    summary = [ordered]@{
        blockingChecks = $blocking
        warnings = $warnings
        unknown = $unknown
        recommendation = if ($blocking -gt 0) {
            "Blocked: resolve operating-system prerequisites before kiosk planning."
        } elseif (-not $policyRead) {
            "Unknown: inspect AppLocker availability and effective policy on the target PC."
        } elseif (@($collections | Where-Object { $_.enforcementMode -eq "Enabled" }).Count -eq 0) {
            "Not protected: AppLocker is not enforcing any returned rule collection."
        } elseif (@($collections | Where-Object { $_.enforcementMode -ne "Enabled" }).Count -gt 0) {
            "Partially protected: at least one AppLocker collection is not enforced."
        } else {
            "AppLocker collections report enforcement; game-specific allow-list and recovery acceptance tests are still required."
        }
        changesMade = $false
    }
    checks = @($checks)
    safety = [ordered]@{
        mode = "ReadOnly"
        changedAppLockerPolicy = $false
        changedApplicationIdentityService = $false
        changedRegistry = $false
        enabledOrDisabledWindowsFeatures = $false
        exportedAccountNames = $false
        excludedSecrets = @("Passwords", "Tokens", "Private keys", "Account names", "Customer data")
    }
}

$fullPath = [IO.Path]::GetFullPath($OutputPath)
$directory = Split-Path -Parent $fullPath
if (-not [string]::IsNullOrWhiteSpace($directory)) {
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
}
$json = $report | ConvertTo-Json -Depth 10
[IO.File]::WriteAllText($fullPath, $json, [Text.UTF8Encoding]::new($false))

Write-Host "GameDesk Cyber AppLocker discovery completed (read-only)." -ForegroundColor Cyan
Write-Host "Blocking checks: $blocking | Warnings: $warnings | Unknown: $unknown"
Write-Host "No AppLocker policy or Windows service settings were changed."
Write-Host "Report: $fullPath"
Write-Output $fullPath
