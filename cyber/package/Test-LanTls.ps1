# CI integration smoke test for explicit, fail-closed LAN HTTPS hosting.
. (Join-Path $PSScriptRoot "CyberBackup.Compatibility.ps1")
$ErrorActionPreference = "Stop"
$serverDirectory = Join-Path (Split-Path $PSScriptRoot -Parent) "src\GameDesk.Cyber.Server"
$serverDll = Join-Path $serverDirectory "bin\Release\net10.0-windows\GameDesk.Cyber.Server.dll"
if (-not (Test-Path $serverDll)) { throw "Built Cyber Server DLL not found: $serverDll" }

$port = 55438
$certificate = $null
$process = $null
$stdout = Join-Path $env:RUNNER_TEMP "gamedesk-cyber-tls.out.log"
$stderr = Join-Path $env:RUNNER_TEMP "gamedesk-cyber-tls.err.log"
$missingCertOut = Join-Path $env:RUNNER_TEMP "gamedesk-cyber-tls-missing.out.log"
$missingCertErr = Join-Path $env:RUNNER_TEMP "gamedesk-cyber-tls-missing.err.log"
$previousSecurityProtocol = [Net.ServicePointManager]::SecurityProtocol
$lastTlsError = $null

$oldValues = @{
    Mode = $env:GameDesk__Cyber__Network__Mode
    Port = $env:GameDesk__Cyber__Network__Port
    Thumbprint = $env:GameDesk__Cyber__Tls__CertificateThumbprint
    AllowedHosts = $env:AllowedHosts
}
try {
    $env:GameDesk__Cyber__Network__Mode = "Lan"
    $env:GameDesk__Cyber__Network__Port = "$port"
    $env:AllowedHosts = "localhost;127.0.0.1"

    # LAN mode must refuse to start without an enrolled TLS certificate.
    $env:GameDesk__Cyber__Tls__CertificateThumbprint = "0000000000000000000000000000000000000000"
    $missing = Start-Process -FilePath "dotnet" -ArgumentList @($serverDll) -WorkingDirectory $serverDirectory -PassThru -WindowStyle Hidden -RedirectStandardOutput $missingCertOut -RedirectStandardError $missingCertErr
    # A cold .NET process on a hosted Windows runner can take longer than 10 seconds
    # to initialize. Give fail-closed startup enough time to terminate before deciding
    # that the server accepted an invalid certificate configuration.
    if (-not $missing.WaitForExit(30000)) {
        $missingOutText = if (Test-Path $missingCertOut) { Get-Content $missingCertOut -Raw } else { "" }
        $missingErrText = if (Test-Path $missingCertErr) { Get-Content $missingCertErr -Raw } else { "" }
        Stop-Process -Id $missing.Id -Force -ErrorAction SilentlyContinue
        $missing.WaitForExit(10000) | Out-Null
        throw ("LAN mode did not fail closed within 30 seconds when its TLS certificate was unavailable.{0}STDOUT:{0}{1}{0}STDERR:{0}{2}" -f [Environment]::NewLine, $missingOutText, $missingErrText)
    }
    if ($missing.ExitCode -eq 0) {
        $missingOutText = if (Test-Path $missingCertOut) { Get-Content $missingCertOut -Raw } else { "" }
        $missingErrText = if (Test-Path $missingCertErr) { Get-Content $missingCertErr -Raw } else { "" }
        throw ("LAN mode unexpectedly started without a TLS certificate.{0}STDOUT:{0}{1}{0}STDERR:{0}{2}" -f [Environment]::NewLine, $missingOutText, $missingErrText)
    }

    $certificate = New-SelfSignedCertificate -Type SSLServerAuthentication -Subject "CN=localhost" -DnsName "localhost" -CertStoreLocation "Cert:\LocalMachine\My"
    $env:GameDesk__Cyber__Tls__CertificateThumbprint = $certificate.Thumbprint
    $process = Start-Process -FilePath "dotnet" -ArgumentList @($serverDll) -WorkingDirectory $serverDirectory -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr

    $ready = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if ($process.HasExited) {
            $outText = if (Test-Path $stdout) { Get-Content $stdout -Raw } else { "" }
            $errText = if (Test-Path $stderr) { Get-Content $stderr -Raw } else { "" }
            throw ("LAN HTTPS server exited early (code {0}).{1}STDOUT:{1}{2}{1}STDERR:{1}{3}" -f $process.ExitCode, [Environment]::NewLine, $outText, $errText)
        }
        try {
            if ($PSVersionTable.PSVersion.Major -ge 7) {
                $health = Invoke-RestMethod -Uri "https://localhost:$port/health/ready" -SkipCertificateCheck -TimeoutSec 3
            }
            else {
                # .NET Framework may retain legacy TLS defaults on Windows PowerShell 5.1.
                [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
                $previousValidationCallback = [Net.ServicePointManager]::ServerCertificateValidationCallback
                try {
                    [GameDeskCyberCryptoCompat]::ExpectedCertificateThumbprint = $certificate.Thumbprint
                    $validationMethod = [GameDeskCyberCryptoCompat].GetMethod("ValidateServerCertificate")
                    $validationCallback = [Delegate]::CreateDelegate([Net.Security.RemoteCertificateValidationCallback], $validationMethod)
                    [Net.ServicePointManager]::ServerCertificateValidationCallback = $validationCallback
                    $health = Invoke-RestMethod -Uri "https://localhost:$port/health/ready" -TimeoutSec 3
                }
                finally {
                    [Net.ServicePointManager]::ServerCertificateValidationCallback = $previousValidationCallback
                }
            }
            if ($health.status -eq "ready") { $ready = $true; break }
        }
        catch {
            $lastTlsError = $_.Exception.ToString()
            Start-Sleep -Seconds 1
        }
    }

    if (-not $ready) {
        $outText = if (Test-Path $stdout) { Get-Content $stdout -Raw } else { "" }
        $errText = if (Test-Path $stderr) { Get-Content $stderr -Raw } else { "" }
        throw ("LAN HTTPS health endpoint did not become ready.{0}Last request error:{0}{1}{0}STDOUT:{0}{2}{0}STDERR:{0}{3}" -f [Environment]::NewLine, $lastTlsError, $outText, $errText)
    }

    Write-Host "LAN TLS smoke test passed: certificate-required startup and HTTPS readiness."
}
finally {
    [Net.ServicePointManager]::SecurityProtocol = $previousSecurityProtocol
    if ($null -ne $process -and -not $process.HasExited) {
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        $process.WaitForExit(10000) | Out-Null
    }
    if ($null -ne $certificate) {
        Remove-Item ("Cert:\LocalMachine\My\" + $certificate.Thumbprint) -Force -ErrorAction SilentlyContinue
    }

    if ($null -eq $oldValues.Mode) { Remove-Item Env:GameDesk__Cyber__Network__Mode -ErrorAction SilentlyContinue }
    else { $env:GameDesk__Cyber__Network__Mode = $oldValues.Mode }
    if ($null -eq $oldValues.Port) { Remove-Item Env:GameDesk__Cyber__Network__Port -ErrorAction SilentlyContinue }
    else { $env:GameDesk__Cyber__Network__Port = $oldValues.Port }
    if ($null -eq $oldValues.Thumbprint) { Remove-Item Env:GameDesk__Cyber__Tls__CertificateThumbprint -ErrorAction SilentlyContinue }
    else { $env:GameDesk__Cyber__Tls__CertificateThumbprint = $oldValues.Thumbprint }
    if ($null -eq $oldValues.AllowedHosts) { Remove-Item Env:AllowedHosts -ErrorAction SilentlyContinue }
    else { $env:AllowedHosts = $oldValues.AllowedHosts }
}
