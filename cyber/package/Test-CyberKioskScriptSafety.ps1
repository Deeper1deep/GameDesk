# Static safety-contract tests for the reversible kiosk scripts.
# These tests parse the PowerShell AST; they never invoke Shell Launcher or change Windows policy.
[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$packageRoot = $PSScriptRoot
$setPath = Join-Path $packageRoot "Set-CyberKioskShell.ps1"
$restorePath = Join-Path $packageRoot "Restore-CyberKioskShell.ps1"
$readinessPath = Join-Path $packageRoot "Test-CyberKioskReadiness.ps1"

function Get-ScriptAst {
    param([Parameter(Mandatory)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Required kiosk script is missing: $Path"
    }
    $tokens = $null
    $errors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile(
        $Path, [ref]$tokens, [ref]$errors)
    if ($errors.Count -gt 0) {
        throw "PowerShell parse errors in '$Path': $($errors -join '; ')"
    }
    return $ast
}

function Assert-Contains {
    param([string]$Text, [string]$Pattern, [string]$Contract)
    if ($Text -notmatch $Pattern) { throw "Kiosk safety contract missing: $Contract" }
}

function Assert-CommandAbsent {
    param([System.Management.Automation.Language.Ast]$Ast, [string[]]$Names, [string]$Contract)
    $found = @($Ast.FindAll({
        param($node)
        $node -is [System.Management.Automation.Language.CommandAst] -and
        $node.GetCommandName() -in $Names
    }, $true))
    if ($found.Count -gt 0) {
        $commands = ($found | ForEach-Object { $_.GetCommandName() }) -join ", "
        throw "Read-only kiosk probe contains forbidden command(s) for '$Contract': $commands"
    }
}

$setAst = Get-ScriptAst -Path $setPath
$restoreAst = Get-ScriptAst -Path $restorePath
$readinessAst = Get-ScriptAst -Path $readinessPath
$setText = Get-Content -LiteralPath $setPath -Raw
$restoreText = Get-Content -LiteralPath $restorePath -Raw

# Configuration must be explicitly confirmed and must not run on an unsupported edition.
Assert-Contains $setText 'SupportsShouldProcess\s*=\s*\$true' "setup requires ShouldProcess"
Assert-Contains $setText 'ConfirmImpact\s*=\s*"High"' "setup requires high-impact confirmation"
Assert-Contains $setText 'Assert-SupportedEdition' "setup validates supported Windows editions"
Assert-Contains $setText 'Assert-ProtectedLauncher' "setup validates a protected Program Files launcher"
Assert-Contains $setText 'recoveryAdminSid' "setup records a distinct recovery administrator"
Assert-Contains $setText 'appRestrictionConfigured\s*=\s*\$false' "setup does not claim allowlisting is configured"
Assert-Contains $setText 'RollbackFailed' "setup preserves failed rollback state"
Assert-Contains $setText 'SetDefaultShell\("explorer\.exe",\s*0\)' "setup retains a safe Explorer default"

# Recovery must be elevated, reject reparse points and untrusted write access, and avoid
# disabling Shell Launcher while unrelated shell entries still exist.
Assert-Contains $restoreText 'WindowsBuiltInRole\]::Administrator' "restore requires elevation"
Assert-Contains $restoreText 'FileAttributes\]::ReparsePoint' "restore rejects reparse points"
Assert-Contains $restoreText '(?s)S-1-5-11.*S-1-5-32-545.*S-1-1-0' "restore checks untrusted local groups"
Assert-Contains $restoreText 'remainingEntries\.Count\s*-eq\s*0' "restore checks for remaining shell entries"
Assert-Contains $restoreText 'Shell Launcher was left enabled' "restore preserves other shell configurations"
Assert-Contains $restoreText 'RollbackFailed' "restore records failed recovery"

# The readiness probe is read-only: forbid known policy, service, feature, account,
# shell, and registry mutation commands in its executable AST.
Assert-CommandAbsent -Ast $readinessAst -Names @(
    "Set-Item", "New-ItemProperty", "Set-ItemProperty", "Remove-ItemProperty",
    "Enable-WindowsOptionalFeature", "Disable-WindowsOptionalFeature",
    "Set-AssignedAccess", "Clear-AssignedAccess", "Set-CimInstance",
    "Invoke-CimMethod", "New-LocalUser", "Remove-LocalUser",
    "Set-Service", "Start-Service", "Stop-Service", "sc.exe", "reg.exe"
) -Contract "read-only readiness probe"

Write-Host "Kiosk script safety contracts passed. No kiosk configuration or Windows policy was changed." -ForegroundColor Green
