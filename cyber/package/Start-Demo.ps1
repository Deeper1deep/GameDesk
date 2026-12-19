# GameDesk Cyber local demo starter
[CmdletBinding()]
param(
    [ValidateRange(1024, 65535)]
    [int]$Port = 5180
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Compatibility.ps1")
$serverExe = Join-Path $PSScriptRoot "Server\GameDesk.Cyber.Server.exe"
$managerExe = Join-Path $PSScriptRoot "Manager\GameDesk.Cyber.Manager.exe"
if (-not (Test-Path $serverExe)) { throw "Server executable is missing: $serverExe" }
if (-not (Test-Path $managerExe)) { throw "Manager executable is missing: $managerExe" }
$bootstrapSecret = [Convert]::ToBase64String((New-CyberPackageRandomBytes -Count 48))
$ownerPassword = "Gd!" + [Convert]::ToBase64String((New-CyberBackupRandomBytes -Count 18)) + "a9"
$env:GameDesk__Cyber__Network__Port = "$Port"
$env:GameDesk__Cyber__BootstrapSecret = $bootstrapSecret
Write-Host "Starting the local GameDesk Cyber server..." -ForegroundColor Cyan
$server = Start-Process -FilePath $serverExe -WorkingDirectory (Join-Path $PSScriptRoot "Server") -PassThru
try {
  $ready = $false
  for ($i = 0; $i -lt 45; $i++) {
    if ($server.HasExited) { throw "Cyber Server stopped during startup. Check the Server folder." }
    try {
      $health = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/health/ready" -TimeoutSec 2
      if ($health.status -eq "ready") { $ready = $true; break }
    } catch { Start-Sleep -Seconds 1 }
  }
  if (-not $ready) { throw "Server did not become ready at http://127.0.0.1:$Port." }
  $body = @{ bootstrapSecret = $bootstrapSecret; userName = "owner"; displayName = "Shop Owner"; password = $ownerPassword } | ConvertTo-Json -Compress
  try {
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$Port/api/v1/auth/bootstrap" -ContentType "application/json" -Body $body | Out-Null
    Write-Host "First-run owner account created." -ForegroundColor Green
  } catch {
    if ($_.Exception.Response.StatusCode.value__ -eq 409) {
      Write-Host "An owner account already exists; use your existing credentials." -ForegroundColor Yellow
      $ownerPassword = $null
    } else { throw }
  }
  Remove-Item Env:GameDesk__Cyber__BootstrapSecret -ErrorAction SilentlyContinue
  Write-Host "Server is running locally at http://127.0.0.1:$Port" -ForegroundColor Green
  if ($ownerPassword) {
    Write-Host "Demo login username: owner" -ForegroundColor Yellow
    Write-Host "Demo login password: $ownerPassword" -ForegroundColor Yellow
    Write-Host "Save this password now; it is generated for this first run." -ForegroundColor Yellow
  }
  Write-Host "Opening the Manager..." -ForegroundColor Cyan
  Start-Process -FilePath $managerExe -WorkingDirectory (Join-Path $PSScriptRoot "Manager")
  Write-Host "Keep this PowerShell window open while testing. Press Ctrl+C to stop the demo server."
  while (-not $server.HasExited) { Start-Sleep -Seconds 2 }
} finally {
  Remove-Item Env:GameDesk__Cyber__BootstrapSecret -ErrorAction SilentlyContinue
}
