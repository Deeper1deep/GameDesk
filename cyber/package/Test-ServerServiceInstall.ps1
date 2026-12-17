# Integration test for the real Windows Server Service installer.
# Runs only on an ephemeral Windows CI runner.
$ErrorActionPreference = "Stop"
$root = Join-Path $env:RUNNER_TEMP "GameDeskCyberServerServiceTest"
$packageRoot = Join-Path $root "Package"
$installRoot = Join-Path $root "Installed"
$serverSource = Join-Path $packageRoot "Server"
$serverProject = Join-Path $PSScriptRoot "..\src\GameDesk.Cyber.Server\GameDesk.Cyber.Server.csproj"
$installerSource = Join-Path $PSScriptRoot "Install-Server-Service.ps1"
$trustInstallerSource = Join-Path $PSScriptRoot "Install-Server-Trust.ps1"
$serverName = "GameDesk Cyber Server"
$port = 55439
$firewallRule = "GameDesk Cyber HTTPS $port"
$serviceRegistryPath = "HKLM:\SYSTEM\CurrentControlSet\Services\$serverName"
$certificate = $null
$importedCertificate = $null
$serviceCreated = $false
$firewallCreated = $false
$dataRoot = Join-Path $env:ProgramData "GameDesk\Cyber"
$dataRootExisted = Test-Path $dataRoot

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "The Windows CI service integration test requires an elevated runner."
}

try {
    New-Item -ItemType Directory -Force -Path $serverSource | Out-Null
    $publishArgs = @(
        "publish", $serverProject,
        "--configuration", "Release",
        "--runtime", "win-x64",
        "--self-contained", "true",
        "-p:PublishSingleFile=false",
        "-p:PublishTrimmed=false",
        "-o", $serverSource
    )
    & dotnet @publishArgs
    if ($LASTEXITCODE -ne 0) { throw "Self-contained Server publish failed with exit code $LASTEXITCODE." }

    Copy-Item -LiteralPath $installerSource -Destination (Join-Path $packageRoot "Install-Server-Service.ps1")
    Copy-Item -LiteralPath $trustInstallerSource -Destination (Join-Path $packageRoot "Install-Server-Trust.ps1")
    $serverExe = Join-Path $serverSource "GameDesk.Cyber.Server.exe"
    if (-not (Test-Path $serverExe)) { throw "Self-contained Server executable was not produced." }

    & (Join-Path $packageRoot "Install-Server-Service.ps1") -InstallDirectory $installRoot -ServerDnsName "localhost" -Port $port
    $serviceCreated = $true
    $firewallCreated = $true

    $service = Get-CimInstance Win32_Service -Filter "Name='GameDesk Cyber Server'"
    if ($null -eq $service) { throw "The installer did not create the GameDesk Cyber Server service." }
    if ($service.State -ne "Running") { throw "The server service is not running after installation." }
    if ($service.StartMode -ne "Auto") { throw "The server service is not configured for automatic startup." }
    if ($service.StartName -ne "NT SERVICE\GameDesk Cyber Server") {
        throw "The server service is not running under its dedicated virtual service identity: $($service.StartName)"
    }

    $serviceEnvironment = (Get-ItemProperty -Path $serviceRegistryPath -Name Environment).Environment
    if ($serviceEnvironment -notcontains "GameDesk__Cyber__Network__Mode=Lan") {
        throw "The installed service does not have LAN mode configured."
    }
    if ($serviceEnvironment -notcontains "GameDesk__Cyber__Network__Port=$port") {
        throw "The installed service does not have the configured LAN port."
    }

    $certificatePath = Join-Path $installRoot "GameDeskCyberServer.cer"
    if (-not (Test-Path $certificatePath)) { throw "The installer did not export its public TLS certificate." }
    $certificate = [System.Security.Cryptography.X509Certificates.X509Certificate2]::new($certificatePath)
    if ($certificate.HasPrivateKey) { throw "The exported client certificate unexpectedly contains a private key." }
    if ($certificate.Subject -ne $certificate.Issuer) { throw "The server certificate is not self-signed." }

    & (Join-Path $packageRoot "Install-Server-Trust.ps1") -CertificatePath $certificatePath -ExpectedThumbprint $certificate.Thumbprint
    $importedCertificate = Get-ChildItem Cert:\LocalMachine\Root |
        Where-Object { $_.Thumbprint -eq $certificate.Thumbprint } |
        Select-Object -First 1
    if ($null -eq $importedCertificate) { throw "The trust installer did not import the public server certificate." }

    $httpsUrl = "https://localhost:$port/health/ready"
    $ready = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        try {
            $health = Invoke-RestMethod -Uri $httpsUrl -TimeoutSec 3
            if ($health.status -eq "ready") { $ready = $true; break }
        }
        catch { Start-Sleep -Seconds 1 }
    }
    if (-not $ready) { throw "The installed Windows Service did not become healthy over HTTPS." }

    $firewall = Get-NetFirewallRule -DisplayName $firewallRule -ErrorAction Stop
    if ($firewall.Direction -ne "Inbound" -or $firewall.Action -ne "Allow") {
        throw "The installer firewall rule has an unexpected direction or action."
    }
    $addressFilter = $firewall | Get-NetFirewallAddressFilter
    if ($addressFilter.RemoteAddress -notcontains "LocalSubnet") {
        throw "The installer firewall rule is not restricted to the local subnet."
    }

    Write-Host "Windows Server Service integration test passed." -ForegroundColor Green
}
finally {
    if ($serviceCreated -or (Get-Service -Name $serverName -ErrorAction SilentlyContinue)) {
        Stop-Service -Name $serverName -Force -ErrorAction SilentlyContinue
        $stoppedService = Get-Service -Name $serverName -ErrorAction SilentlyContinue
        if ($null -ne $stoppedService) {
            try { $stoppedService.WaitForStatus("Stopped", [TimeSpan]::FromSeconds(15)) } catch { }
        }
        & sc.exe delete ('"' + $serverName + '"') | Out-Null
    }

    if ($firewallCreated -or (Get-NetFirewallRule -DisplayName $firewallRule -ErrorAction SilentlyContinue)) {
        Get-NetFirewallRule -DisplayName $firewallRule -ErrorAction SilentlyContinue | Remove-NetFirewallRule -ErrorAction SilentlyContinue
    }

    if ($null -ne $certificate) {
        $thumbprint = $certificate.Thumbprint
        $certificate.Dispose()
        Remove-Item ("Cert:\LocalMachine\My\" + $thumbprint) -Force -ErrorAction SilentlyContinue
        Remove-Item ("Cert:\LocalMachine\Root\" + $thumbprint) -Force -ErrorAction SilentlyContinue
    }
    if (-not $dataRootExisted) {
        Remove-Item $dataRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
    Remove-Item $root -Recurse -Force -ErrorAction SilentlyContinue
}
