# Collect a redacted GameDesk Cyber support report.
# Never export process environment, secrets, tokens, DB contents, event messages, or private keys.
[CmdletBinding()]
param(
    [string]$ServiceName = "GameDeskCyberServer",
    [string]$AgentServiceName = "GameDeskCyberAgent",
    [string]$DatabasePath = (Join-Path $env:ProgramData "GameDesk\Cyber\gamedesk-cyber.db"),
    [string]$GameDepotPath = (Join-Path $env:ProgramData "GameDesk\Cyber\GameDepot"),
    [string]$OutputPath = (Join-Path ([Environment]::GetFolderPath("DesktopDirectory")) ("GameDeskCyber-Diagnostics-" + [DateTime]::UtcNow.ToString("yyyyMMdd-HHmmss") + ".json"))
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Common.ps1")
Assert-CyberAdministrator

$warnings = [System.Collections.Generic.List[string]]::new()
$service = Get-CimInstance Win32_Service -Filter ("Name='{0}'" -f $ServiceName)
if ($null -eq $service) {
    throw "GameDesk Cyber Server service '$ServiceName' was not found."
}

$serviceRegistryPath = "HKLM:\SYSTEM\CurrentControlSet\Services\$ServiceName"
$serviceEnvironment = @()
try {
    $serviceEnvironment = @((Get-ItemProperty -Path $serviceRegistryPath -Name Environment -ErrorAction Stop).Environment)
}
catch {
    $warnings.Add("The service Environment registry value could not be read.")
}

# Only these four non-secret configuration values are allowed into the report.
$allowedEnvironmentNames = @(
    "GameDesk__Cyber__Network__Mode",
    "GameDesk__Cyber__Network__Port",
    "GameDesk__Cyber__Tls__CertificateThumbprint",
    "AllowedHosts"
)
$approvedEnvironment = [ordered]@{}
foreach ($name in $allowedEnvironmentNames) {
    $match = $serviceEnvironment | Where-Object { $_ -like ($name + "=*") } | Select-Object -First 1
    if ($null -ne $match) {
        $approvedEnvironment[$name] = $match.Substring($name.Length + 1)
    }
}

$networkMode = if ($approvedEnvironment.Contains("GameDesk__Cyber__Network__Mode")) {
    [string]$approvedEnvironment["GameDesk__Cyber__Network__Mode"]
}
else {
    "Loopback"
}
$port = 5180
if ($approvedEnvironment.Contains("GameDesk__Cyber__Network__Port")) {
    $parsedPort = 0
    if ([int]::TryParse([string]$approvedEnvironment["GameDesk__Cyber__Network__Port"], [ref]$parsedPort)) {
        $port = $parsedPort
    }
}

$healthCheck = Test-CyberServerHealth -ServiceName $ServiceName -TimeoutSeconds 20
if (-not $healthCheck) {
    $warnings.Add("The Server readiness endpoint did not respond successfully.")
}

$certificateInfo = $null
$thumbprint = [string]$approvedEnvironment["GameDesk__Cyber__Tls__CertificateThumbprint"]
if ($networkMode -eq "Lan" -and -not [string]::IsNullOrWhiteSpace($thumbprint)) {
    $certificate = Get-ChildItem Cert:\LocalMachine\My |
        Where-Object { (($_.Thumbprint -replace '\s', '').ToUpperInvariant()) -eq ($thumbprint -replace '\s', '').ToUpperInvariant() } |
        Select-Object -First 1

    if ($null -eq $certificate) {
        $warnings.Add("The configured public TLS certificate thumbprint was not found in LocalMachine\My.")
    }
    else {
        $eku = $certificate.Extensions |
            Where-Object { $_ -is [System.Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension] } |
            Select-Object -First 1
        $dnsNames = @()
        try { $dnsNames = @($certificate.DnsNameList | ForEach-Object { $_.Unicode }) } catch { }

        $certificateInfo = [ordered]@{
            thumbprint = $certificate.Thumbprint
            subject = $certificate.Subject
            issuer = $certificate.Issuer
            notBeforeUtc = $certificate.NotBefore.ToUniversalTime().ToString("o")
            notAfterUtc = $certificate.NotAfter.ToUniversalTime().ToString("o")
            isCurrentlyValid = ($certificate.NotBefore -le (Get-Date) -and $certificate.NotAfter -gt (Get-Date))
            hasPrivateKey = [bool]$certificate.HasPrivateKey
            dnsNames = $dnsNames
            enhancedKeyUsageOids = @(
                if ($null -ne $eku) {
                    $eku.EnhancedKeyUsages | ForEach-Object { $_.Value }
                }
            )
        }
        if (-not $certificateInfo.isCurrentlyValid) {
            $warnings.Add("The configured TLS certificate is outside its validity period.")
        }
    }
}

$firewallInfo = $null
if ($networkMode -eq "Lan") {
    $firewallName = "GameDesk Cyber HTTPS $port"
    $rules = @(Get-NetFirewallRule -DisplayName $firewallName -ErrorAction SilentlyContinue)
    if ($rules.Count -eq 0) {
        $warnings.Add("The expected LAN HTTPS firewall rule '$firewallName' was not found.")
    }
    else {
        $firewallInfo = @(
            foreach ($rule in $rules) {
                $portFilter = $rule | Get-NetFirewallPortFilter
                $addressFilter = $rule | Get-NetFirewallAddressFilter
                [ordered]@{
                    displayName = $rule.DisplayName
                    enabled = [string]$rule.Enabled
                    direction = [string]$rule.Direction
                    action = [string]$rule.Action
                    profile = [string]$rule.Profile
                    protocol = [string]$portFilter.Protocol
                    localPort = [string]$portFilter.LocalPort
                    remoteAddress = @($addressFilter.RemoteAddress)
                }
            }
        )
    }
}

$agentService = Get-CimInstance Win32_Service -Filter ("Name='{0}'" -f $AgentServiceName) -ErrorAction SilentlyContinue
$os = Get-CimInstance Win32_OperatingSystem
$driveRoot = [System.IO.Path]::GetPathRoot([System.IO.Path]::GetFullPath($DatabasePath))
$driveId = $driveRoot.TrimEnd('\')
$disk = Get-CimInstance Win32_LogicalDisk -Filter ("DeviceID='{0}'" -f $driveId) -ErrorAction SilentlyContinue
$databaseInfo = [ordered]@{
    configuredPath = [System.IO.Path]::GetFullPath($DatabasePath)
    exists = Test-Path -LiteralPath $DatabasePath -PathType Leaf
    lengthBytes = $null
    lastWriteUtc = $null
}
if ($databaseInfo.exists) {
    $databaseFile = Get-Item -LiteralPath $DatabasePath
    $databaseInfo.lengthBytes = [long]$databaseFile.Length
    $databaseInfo.lastWriteUtc = $databaseFile.LastWriteTimeUtc.ToString("o")
}

$depotInfo = [ordered]@{
    configuredPath = [System.IO.Path]::GetFullPath($GameDepotPath)
    exists = Test-Path -LiteralPath $GameDepotPath -PathType Container
    topLevelEntryCount = 0
}
if ($depotInfo.exists) {
    $depotInfo.topLevelEntryCount = @(Get-ChildItem -LiteralPath $GameDepotPath -Force -ErrorAction SilentlyContinue).Count
}

$processInfo = $null
if ([uint32]$service.ProcessId -gt 0) {
    $serverProcess = Get-Process -Id ([int]$service.ProcessId) -ErrorAction SilentlyContinue
    if ($null -ne $serverProcess) {
        $processInfo = [ordered]@{
            processId = [int]$serverProcess.Id
            workingSetBytes = [long]$serverProcess.WorkingSet64
            privateMemoryBytes = [long]$serverProcess.PrivateMemorySize64
            startTimeUtc = $serverProcess.StartTime.ToUniversalTime().ToString("o")
        }
    }
}

# Event metadata only. Event Message is deliberately excluded to prevent tokens or user data leaking.
$recentEvents = [System.Collections.Generic.List[object]]::new()
foreach ($logName in @("Application", "System")) {
    try {
        $events = Get-WinEvent -FilterHashtable @{
            LogName = $logName
            StartTime = (Get-Date).AddDays(-7)
        } -MaxEvents 300 -ErrorAction Stop |
            Where-Object {
                $_.ProviderName -in @("Service Control Manager", ".NET Runtime", "Application Error") -and
                $_.Level -in @(1, 2, 3)
            } |
            Select-Object -First 20

        foreach ($event in $events) {
            $recentEvents.Add([ordered]@{
                logName = $logName
                provider = $event.ProviderName
                eventId = [int]$event.Id
                level = [int]$event.Level
                timeCreatedUtc = $event.TimeCreated.ToUniversalTime().ToString("o")
            })
        }
    }
    catch {
        $warnings.Add("Recent event metadata could not be read from the $logName log.")
    }
}

$report = [ordered]@{
    schemaVersion = 1
    generatedAtUtc = [DateTime]::UtcNow.ToString("o")
    machineName = $env:COMPUTERNAME
    operatingSystem = [ordered]@{
        caption = $os.Caption
        version = $os.Version
        buildNumber = $os.BuildNumber
        architecture = $os.OSArchitecture
        lastBootUtc = $os.LastBootUpTime.ToUniversalTime().ToString("o")
    }
    powershellVersion = $PSVersionTable.PSVersion.ToString()
    server = [ordered]@{
        serviceName = $service.Name
        displayName = $service.DisplayName
        state = $service.State
        startMode = $service.StartMode
        startName = $service.StartName
        processId = [int]$service.ProcessId
        healthReady = [bool]$healthCheck
        process = $processInfo
        approvedConfiguration = $approvedEnvironment
        tlsCertificate = $certificateInfo
        firewallRules = $firewallInfo
    }
    agent = if ($null -ne $agentService) {
        [ordered]@{
            installed = $true
            serviceName = $agentService.Name
            displayName = $agentService.DisplayName
            state = $agentService.State
            startMode = $agentService.StartMode
            startName = $agentService.StartName
        }
    }
    else {
        [ordered]@{ installed = $false }
    }
    storage = [ordered]@{
        database = $databaseInfo
        gameDepot = $depotInfo
        dataDrive = if ($null -ne $disk) {
            [ordered]@{
                deviceId = $disk.DeviceID
                sizeBytes = [long]$disk.Size
                freeBytes = [long]$disk.FreeSpace
            }
        }
        else { $null }
    }
    recentEventMetadata = @($recentEvents)
    warnings = @($warnings)
    redaction = [ordered]@{
        exported = "Service state, allowlisted non-secret configuration, public certificate metadata, firewall scope, disk/database metadata, and event IDs/timestamps only."
        excluded = @("Passwords", "Tokens", "Bootstrap secrets", "Connection strings", "Process environment", "Private keys", "Event messages", "Database contents", "Customer names and session contents")
    }
}

$outputFull = [System.IO.Path]::GetFullPath($OutputPath)
$outputDirectory = Split-Path -Parent $outputFull
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$json = $report | ConvertTo-Json -Depth 12
[System.IO.File]::WriteAllText($outputFull, $json, [System.Text.UTF8Encoding]::new($false))

Write-Host "Redacted GameDesk Cyber diagnostics report created." -ForegroundColor Green
Write-Host "Report: $outputFull"
Write-Host "The report excludes passwords, tokens, connection strings, private keys, event messages, and customer data."
Write-Output $outputFull
