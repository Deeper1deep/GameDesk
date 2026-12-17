# Trust the shop's self-signed GameDesk Cyber TLS certificate on this Windows PC.
# Run elevated and verify the thumbprint against the value printed by the server installer.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$CertificatePath,
    [Parameter(Mandatory = $true)]
    [string]$ExpectedThumbprint
)

$ErrorActionPreference = "Stop"
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "Run this script from an elevated PowerShell session."
}
if (-not (Test-Path -LiteralPath $CertificatePath -PathType Leaf)) {
    throw "Certificate file not found: $CertificatePath"
}

$expected = ($ExpectedThumbprint -replace '[^0-9A-Fa-f]', '').ToUpperInvariant()
if ($expected.Length -notin 40, 64) {
    throw "ExpectedThumbprint must be a 40-character SHA-1 or 64-character SHA-256 thumbprint."
}

$certificate = [System.Security.Cryptography.X509Certificates.X509Certificate2]::new($CertificatePath)
try {
    if ($certificate.HasPrivateKey) {
        throw "The supplied certificate contains a private key. Only the public .cer file may be distributed."
    }
    $actual = ($certificate.Thumbprint -replace '\s', '').ToUpperInvariant()
    if ($actual -ne $expected) {
        throw "Certificate thumbprint mismatch. Expected $expected but received $actual. Nothing was trusted."
    }
    if ($certificate.Subject -ne $certificate.Issuer) {
        throw "The supplied certificate is not self-signed; this script only trusts the self-signed certificate created by the server installer."
    }
    if ($certificate.NotAfter.ToUniversalTime() -le [DateTime]::UtcNow) {
        throw "The supplied server certificate is expired."
    }
    $serverAuthOid = "1.3.6.1.5.5.7.3.1"
    $eku = $certificate.Extensions | Where-Object { $_ -is [System.Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension] } | Select-Object -First 1
    if ($null -eq $eku -or -not ($eku.EnhancedKeyUsages | Where-Object { $_.Value -eq $serverAuthOid })) {
        throw "The supplied certificate does not include Server Authentication EKU."
    }

    $storePath = "Cert:\LocalMachine\Root"
    $existing = Get-ChildItem $storePath | Where-Object { (($_.Thumbprint -replace '\s', '').ToUpperInvariant()) -eq $actual } | Select-Object -First 1
    if ($null -eq $existing) {
        Import-Certificate -FilePath $CertificatePath -CertStoreLocation $storePath | Out-Null
    }

    Write-Host "GameDesk Cyber server certificate trusted on this PC." -ForegroundColor Green
    Write-Host "Thumbprint: $actual"
    Write-Host "Server URL host name must match a DNS name in the certificate."
}
finally {
    $certificate.Dispose()
}
