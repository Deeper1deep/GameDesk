# Install the GameDesk Cyber server as an HTTPS-only Windows Service.
# Run from an elevated Windows PowerShell 5.1 or PowerShell 7 session after extracting the Windows x64 package.
[CmdletBinding()]
param(
    [string]$InstallDirectory = (Join-Path $env:ProgramFiles "GameDesk Cyber"),
    [string]$ServerDnsName = $env:COMPUTERNAME,
    [ValidateRange(1024, 65535)]
    [int]$Port = 5180
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Compatibility.ps1")
$serviceName = "GameDeskCyberServer"
$serviceSid = "NT SERVICE\$serviceName"
$serviceAccount = "NT AUTHORITY\LocalService"
$sourceServer = Join-Path $PSScriptRoot "Server"

function Assert-Administrator {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw "Run this installer from an elevated Windows PowerShell 5.1 or PowerShell 7 session."
    }
}

function Invoke-Sc {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    & sc.exe @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Windows service configuration failed: sc.exe $($Arguments -join ' ')"
    }
}

Assert-Administrator
if (-not (Test-Path (Join-Path $sourceServer "GameDesk.Cyber.Server.exe"))) {
    throw "Server binaries were not found beside this installer: $sourceServer"
}
if ([string]::IsNullOrWhiteSpace($ServerDnsName) -or $ServerDnsName -match '[^A-Za-z0-9.-]' -or
    $ServerDnsName.StartsWith(".") -or $ServerDnsName.EndsWith(".")) {
    throw "ServerDnsName must be a DNS host name, not an IP address or URL."
}

New-Item -ItemType Directory -Force -Path $InstallDirectory | Out-Null
$serverDirectory = Join-Path $InstallDirectory "Server"
New-Item -ItemType Directory -Force -Path $serverDirectory | Out-Null
Copy-Item -Path (Join-Path $sourceServer "*") -Destination $serverDirectory -Recurse -Force
$serverExe = Join-Path $serverDirectory "GameDesk.Cyber.Server.exe"
if (-not (Test-Path $serverExe)) { throw "Server executable copy failed." }

# The private key is non-exportable. LocalService runs with the service SID enabled; only that SID receives read access.
$certificate = Get-ChildItem Cert:\LocalMachine\My |
    Where-Object {
        $_.FriendlyName -eq "GameDesk Cyber LAN TLS" -and
        $_.HasPrivateKey -and
        $_.NotAfter -gt (Get-Date) -and
        (@($_.DnsNameList | ForEach-Object { $_.Unicode }) -contains $ServerDnsName) -and
        (@($_.DnsNameList | ForEach-Object { $_.Unicode }) -contains $env:COMPUTERNAME)
    } |
    Sort-Object NotAfter -Descending |
    Select-Object -First 1

if ($null -eq $certificate) {
    $certificate = New-SelfSignedCertificate -Type SSLServerAuthentication -Subject "CN=$ServerDnsName" -DnsName @($ServerDnsName, $env:COMPUTERNAME) -FriendlyName "GameDesk Cyber LAN TLS" -CertStoreLocation Cert:\LocalMachine\My
}
if (-not $certificate.HasPrivateKey) { throw "Windows did not create a usable TLS private key." }

$serverAuthOid = "1.3.6.1.5.5.7.3.1"
$eku = $certificate.Extensions | Where-Object { $_ -is [System.Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension] } | Select-Object -First 1
if ($null -eq $eku -or -not ($eku.EnhancedKeyUsages | Where-Object { $_.Value -eq $serverAuthOid })) {
    throw "The generated certificate does not include Server Authentication EKU."
}

$rsa = [System.Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($certificate)
try {
    if ($rsa -is [System.Security.Cryptography.RSACng]) {
        $privateKeyPath = Join-Path $env:ProgramData ("Microsoft\Crypto\Keys\" + $rsa.Key.UniqueName)
    }
    elseif ($rsa -is [System.Security.Cryptography.RSACryptoServiceProvider]) {
        $privateKeyPath = Join-Path $env:ProgramData ("Microsoft\Crypto\RSA\MachineKeys\" + $rsa.CspKeyContainerInfo.UniqueKeyContainerName)
    }
    else {
        throw "Unsupported Windows certificate key provider; refusing to install a service that cannot read its TLS key."
    }
}
finally {
    if ($null -ne $rsa) { $rsa.Dispose() }
}
if (-not (Test-Path $privateKeyPath)) { throw "The TLS private-key file could not be located." }

$certificatePath = Join-Path $InstallDirectory "GameDeskCyberServer.cer"
Export-Certificate -Cert $certificate -FilePath $certificatePath -Force | Out-Null
$thumbprint = ($certificate.Thumbprint -replace '\s', '').ToUpperInvariant()

# Use the built-in low-privilege LocalService account. PowerShell passes each
# argument as a distinct native argument; do not add literal quotes around values.
# A dedicated service SID provides per-service file isolation.
$existing = Get-Service -Name $serviceName -ErrorAction SilentlyContinue
if ($null -eq $existing) {
    Invoke-Sc create $serviceName 'binPath=' $serverExe 'DisplayName=' 'GameDesk Cyber Server' 'start=' 'delayed-auto' 'obj=' $serviceAccount 'password=' ''
}
else {
    Stop-Service -Name $serviceName -Force -ErrorAction SilentlyContinue
    $existing.WaitForStatus("Stopped", [TimeSpan]::FromSeconds(30))
    Invoke-Sc config $serviceName 'binPath=' $serverExe 'DisplayName=' 'GameDesk Cyber Server' 'start=' 'delayed-auto' 'obj=' $serviceAccount 'password=' ''
}

# Enable the unique service SID and use it for all Cyber data/private-key ACLs.
Invoke-Sc sidtype $serviceName unrestricted
Invoke-Sc description $serviceName "GameDesk Cyber local shop management API and session authority."
Invoke-Sc failure $serviceName 'reset=' '86400' 'actions=' 'restart/5000/restart/30000/restart/60000'
Invoke-Sc failureflag $serviceName 1

# Protect the complete ProgramData\GameDesk tree, not only Cyber.
$dataRoot = Join-Path $env:ProgramData "GameDesk\Cyber"
$programDataRoot = Join-Path $env:ProgramData "GameDesk"
New-Item -ItemType Directory -Force -Path $dataRoot | Out-Null
# Remove inherited Users access and apply explicit ACLs recursively. Existing
# database, -wal and -shm files are included by /T; future children inherit OI/CI.
& icacls.exe $programDataRoot /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-19:(OI)(CI)M" "$($serviceSid):(OI)(CI)M" /T /C | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Could not restrict the GameDesk ProgramData tree ACL." }
foreach ($databaseFile in @(
    (Join-Path $dataRoot "gamedesk-cyber.db"),
    (Join-Path $dataRoot "gamedesk-cyber.db-wal"),
    (Join-Path $dataRoot "gamedesk-cyber.db-shm")
)) {
    if (Test-Path -LiteralPath $databaseFile -PathType Leaf) {
        & icacls.exe $databaseFile /inheritance:r /grant:r "*S-1-5-18:F" "*S-1-5-32-544:F" "*S-1-5-19:M" "$($serviceSid):M" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Could not secure SQLite database file: $databaseFile" }
    }
}
& icacls.exe $privateKeyPath /grant "*S-1-5-19:R" "$($serviceSid):R" | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Could not grant the server service access to its TLS private key." }

$serviceKey = "HKLM:\SYSTEM\CurrentControlSet\Services\$serviceName"
$allowedHosts = "$ServerDnsName;$env:COMPUTERNAME;localhost;127.0.0.1"
$serviceEnvironment = @(
    "GameDesk__Cyber__Network__Mode=Lan"
    "GameDesk__Cyber__Network__Port=$Port"
    "GameDesk__Cyber__Tls__CertificateThumbprint=$thumbprint"
    "AllowedHosts=$allowedHosts"
)
New-ItemProperty -Path $serviceKey -Name Environment -PropertyType MultiString -Value $serviceEnvironment -Force | Out-Null

$firewallRule = "GameDesk Cyber HTTPS $Port"
Get-NetFirewallRule -DisplayName $firewallRule -ErrorAction SilentlyContinue | Remove-NetFirewallRule -ErrorAction SilentlyContinue
New-NetFirewallRule -DisplayName $firewallRule -Description "HTTPS access to the GameDesk Cyber server from the local shop subnet only." -Direction Inbound -Action Allow -Protocol TCP -LocalPort $Port -RemoteAddress LocalSubnet -Profile Domain,Private | Out-Null

# Verify SQLite access under the actual LocalService identity before SCM startup.
$probeRoot = Join-Path $env:TEMP ("GameDeskCyberDbProbe-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $probeRoot | Out-Null
& icacls.exe $probeRoot /grant "*S-1-5-19:(OI)(CI)M" | Out-Null
$probeScript = Join-Path $probeRoot "Probe-Database.ps1"
$probeResult = Join-Path $probeRoot "result.txt"
$probeStdout = Join-Path $probeRoot "stdout.log"
$probeStderr = Join-Path $probeRoot "stderr.log"
$probeContent = @'
$ErrorActionPreference = "Stop"
$exe = "__EXE__"
$stdout = "__OUT__"
$stderr = "__ERR__"
$result = "__RESULT__"
try {
    $port = [int]"__PORT__"
    $env:GameDesk__Cyber__Network__Mode = "Loopback"
    $env:GameDesk__Cyber__Network__Port = [string]$port
    $process = Start-Process -FilePath $exe -WorkingDirectory (Split-Path -Parent $exe) -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    $ready = $false
    for ($attempt = 0; $attempt -lt 20; $attempt++) {
        $process.Refresh()
        if ($process.HasExited) { throw "Server exited during LocalService SQLite probe; exit=$($process.ExitCode)" }
        try {
            $health = Invoke-RestMethod -Uri ("http://127.0.0.1:{0}/health/ready" -f $port) -TimeoutSec 1
            if ($health.status -eq "ready") { $ready = $true; break }
        }
        catch { Start-Sleep -Seconds 1 }
    }
    if (-not $ready) { throw "LocalService server did not report database-backed readiness." }
    $databasePath = Join-Path $env:ProgramData "GameDesk\Cyber\gamedesk-cyber.db"
    if (-not (Test-Path -LiteralPath $databasePath -PathType Leaf)) { throw "LocalService server became ready but the expected SQLite database file was not created." }
    [IO.File]::WriteAllText($result, "PASS: LocalService connected to SQLite and passed /health/ready.")
    Stop-Process -Id $process.Id -Force
}
catch {
    [IO.File]::WriteAllText($result, ($_ | Out-String))
    throw
}
'@
$probeContent = $probeContent.Replace("__EXE__", $serverExe).Replace("__PORT__", [string]$Port).Replace("__OUT__", $probeStdout).Replace("__ERR__", $probeStderr).Replace("__RESULT__", $probeResult)
Set-Content -LiteralPath $probeScript -Value $probeContent -Encoding utf8
$probeTaskName = "GameDeskCyberDatabaseProbe-" + [Guid]::NewGuid().ToString("N")
try {
    $probeAction = New-ScheduledTaskAction -Execute ((Join-Path $env:SystemRoot "System32\WindowsPowerShell\v1.0\powershell.exe")) -Argument ('-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "{0}"' -f $probeScript)
    $probePrincipal = New-ScheduledTaskPrincipal -UserId "NT AUTHORITY\LOCAL SERVICE" -LogonType ServiceAccount -RunLevel Limited
    Register-ScheduledTask -TaskName $probeTaskName -Action $probeAction -Principal $probePrincipal -Force | Out-Null
    Start-ScheduledTask -TaskName $probeTaskName
    $probeDeadline = (Get-Date).AddSeconds(45)
    do { Start-Sleep -Milliseconds 500; $probeState = (Get-ScheduledTask -TaskName $probeTaskName).State } while ($probeState -eq "Running" -and (Get-Date) -lt $probeDeadline)
    if (-not (Test-Path -LiteralPath $probeResult)) { throw "LocalService database probe produced no result. Task state: $probeState" }
    $probeText = Get-Content -LiteralPath $probeResult -Raw
    if (-not $probeText.StartsWith("PASS:")) {
        $outText = Get-Content -LiteralPath $probeStdout -Raw -ErrorAction SilentlyContinue
        $errText = Get-Content -LiteralPath $probeStderr -Raw -ErrorAction SilentlyContinue
        throw "LocalService database probe failed: $probeText STDOUT: $outText STDERR: $errText"
    }
}
finally {
    Unregister-ScheduledTask -TaskName $probeTaskName -Confirm:$false -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $probeRoot -Recurse -Force -ErrorAction SilentlyContinue
}

Start-Service -Name $serviceName
(Get-Service -Name $serviceName).WaitForStatus("Running", [TimeSpan]::FromSeconds(30))

$healthUrl = "https://localhost:{0}/health/ready" -f $Port
$ready = $false
for ($attempt = 0; $attempt -lt 30; $attempt++) {
    try {
        if ($PSVersionTable.PSVersion.Major -ge 7) {
            $health = Invoke-RestMethod -Uri $healthUrl -SkipCertificateCheck -TimeoutSec 3
        }
        else {
            # Windows PowerShell 5.1 uses .NET Framework TLS validation. Trust only
            # the exact self-signed certificate created/selected by this installer.
            $previousValidationCallback = [Net.ServicePointManager]::ServerCertificateValidationCallback
            $previousSecurityProtocol = [Net.ServicePointManager]::SecurityProtocol
            try {
                [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
                [GameDeskCyberCryptoCompat]::ExpectedCertificateThumbprint = $thumbprint
                $validationMethod = [GameDeskCyberCryptoCompat].GetMethod("ValidateServerCertificate")
                $validationCallback = [Delegate]::CreateDelegate([Net.Security.RemoteCertificateValidationCallback], $validationMethod)
                [Net.ServicePointManager]::ServerCertificateValidationCallback = $validationCallback
                $health = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 3
            }
            finally {
                [Net.ServicePointManager]::ServerCertificateValidationCallback = $previousValidationCallback
                [Net.ServicePointManager]::SecurityProtocol = $previousSecurityProtocol
            }
        }
        if ($health.status -eq "ready") { $ready = $true; break }
    }
    catch { Start-Sleep -Seconds 1 }
}
if (-not $ready) {
    throw "The Windows Service started but its HTTPS readiness endpoint did not become ready. Check Event Viewer > Windows Logs > Application."
}

Write-Host ""
Write-Host "GameDesk Cyber Server service installed and healthy." -ForegroundColor Green
Write-Host ("Server URL: https://{0}:{1}" -f $ServerDnsName, $Port)
Write-Host ("TLS certificate thumbprint: {0}" -f $thumbprint)
Write-Host ("Public certificate for client trust: {0}" -f $certificatePath)
Write-Host "Copy the .cer file to each Manager/Agent PC and run Install-Server-Trust.ps1 with the exact thumbprint above."
Write-Host "The firewall rule is limited to Domain/Private profiles and the local subnet."
Write-Host "The database and Game Depot remain under ProgramData and are not removed by an application update."
