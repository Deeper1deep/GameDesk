#Requires -RunAsAdministrator
[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

if ($env:OS -ne "Windows_NT") {
    throw "The disposable-profile integration test requires Windows."
}

Import-Module Microsoft.PowerShell.LocalAccounts -ErrorAction Stop

$nativeSource = @"
using System;
using System.Runtime.InteropServices;

public static class GameDeskProfileCleanupNative
{
    [DllImport("userenv.dll", EntryPoint = "DeleteProfileW", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool DeleteProfile(
        [MarshalAs(UnmanagedType.LPWStr)] string sid,
        [MarshalAs(UnmanagedType.LPWStr)] string profilePath,
        [MarshalAs(UnmanagedType.LPWStr)] string computerName);
}
"@
if (-not ("GameDeskProfileCleanupNative" -as [type])) {
    Add-Type -TypeDefinition $nativeSource
}

$testId = [guid]::NewGuid().ToString("N")
$userName = "GDCIT" + $testId.Substring(0, 10)
$passwordBytes = New-Object byte[] 36
$rng = New-Object Security.Cryptography.RNGCryptoServiceProvider
$rng.GetBytes($passwordBytes)
$rng.Dispose()
$passwordText = "Aa1!" + [Convert]::ToBase64String($passwordBytes).TrimEnd("=") + "z9!"
[Array]::Clear($passwordBytes, 0, $passwordBytes.Length)
$password = ConvertTo-SecureString -String $passwordText -AsPlainText -Force
$passwordText = $null
$credential = [System.Management.Automation.PSCredential]::new("$env:COMPUTERNAME\$userName", $password)
$profileSid = $null
$profileDeleted = $false
$accountCreated = $false

$testRoot = Join-Path $env:ProgramData "GameDeskCyberProfileProbe"
$testDirectory = Join-Path $testRoot $testId
$probePath = Join-Path $testDirectory "Write-ProfileData.ps1"
$outputDirectory = Join-Path $testDirectory "ProcessOutput"
$stdoutPath = Join-Path $outputDirectory "stdout.log"
$stderrPath = Join-Path $outputDirectory "stderr.log"
$profilePath = $null

try {
    $currentIdentity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $currentPrincipal = [Security.Principal.WindowsPrincipal]::new($currentIdentity)
    if (-not $currentPrincipal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw "Run this test from an elevated PowerShell process."
    }

    New-Item -ItemType Directory -Path $testDirectory -Force | Out-Null
    if ((Get-Item -LiteralPath $testDirectory -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw "The unique profile-test directory cannot be a reparse point."
    }

    $icacls = Join-Path $env:SystemRoot "System32\icacls.exe"
    & $icacls $testDirectory "/inheritance:r" "/grant:r" "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Could not apply the restricted read-only test-script ACL."
    }

    $probeScript = @'
$ErrorActionPreference = "Stop"
$currentSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$profileKeyPath = "SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList\$currentSid"
$profileKey = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($profileKeyPath, $false)
if ($null -eq $profileKey) {
    throw "Windows has no profile registration for the current process SID $currentSid."
}
try {
    $profileValue = [string]$profileKey.GetValue("ProfileImagePath", "")
}
finally {
    $profileKey.Dispose()
}
if ([string]::IsNullOrWhiteSpace($profileValue)) {
    throw "Windows profile registry entry has no ProfileImagePath for SID $currentSid."
}
$profileRoot = [IO.Path]::GetFullPath([Environment]::ExpandEnvironmentVariables($profileValue))
$roamingRoot = Join-Path $profileRoot "AppData\Roaming"
$localRoot = Join-Path $profileRoot "AppData\Local"
$tempRoot = Join-Path $localRoot "Temp"
$env:APPDATA = $roamingRoot
$env:LOCALAPPDATA = $localRoot
$env:USERPROFILE = $profileRoot
$env:TEMP = $tempRoot
$env:TMP = $tempRoot
$roaming = Join-Path $roamingRoot "GameDeskPrivacyProbe"
$local = Join-Path $localRoot "GameDeskPrivacyProbe"
$temp = Join-Path $tempRoot "GameDeskPrivacyProbe"
foreach ($directory in @($roaming, $local, $temp)) {
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
    [IO.File]::WriteAllText((Join-Path $directory "customer-data.marker"), [guid]::NewGuid().ToString())
}
[IO.File]::WriteAllText((Join-Path $local "current-user.sid"), $currentSid)
New-Item -Path "HKCU:\Software\GameDeskPrivacyProbe" -Force | Out-Null
New-ItemProperty -Path "HKCU:\Software\GameDeskPrivacyProbe" -Name "CustomerMarker" -Value ([guid]::NewGuid().ToString()) -PropertyType String -Force | Out-Null
'@
    [IO.File]::WriteAllText($probePath, $probeScript, [Text.UTF8Encoding]::new($false))
    New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
    & $icacls $outputDirectory "/inheritance:r" "/grant:r" "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)M" | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Could not apply the isolated process-output ACL."
    }

    $createdUser = New-LocalUser -Name $userName -Password $password -AccountNeverExpires -PasswordNeverExpires -Description "Temporary GameDesk CI profile lifecycle test" -ErrorAction Stop
    $accountCreated = $true
    $profileSid = $createdUser.SID.Value

    $administratorGroup = Get-LocalGroupMember -SID "S-1-5-32-544" -ErrorAction Stop
    if ($administratorGroup | Where-Object { $_.SID.Value -eq $profileSid }) {
        throw "The temporary customer account unexpectedly belongs to the local Administrators group."
    }

    $pwsh = Join-Path $env:SystemRoot "System32\WindowsPowerShell\v1.0\powershell.exe"
    $argumentLine = '-NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $probePath + '"'
    $process = Start-Process -FilePath $pwsh -ArgumentList $argumentLine -Credential $credential -LoadUserProfile -WindowStyle Hidden -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath -Wait -PassThru
    if ($process.ExitCode -ne 0) {
        $stdout = if (Test-Path -LiteralPath $stdoutPath) { Get-Content -LiteralPath $stdoutPath -Raw -ErrorAction SilentlyContinue } else { "" }
        $stderr = if (Test-Path -LiteralPath $stderrPath) { Get-Content -LiteralPath $stderrPath -Raw -ErrorAction SilentlyContinue } else { "" }
        $details = [Environment]::NewLine + "STDOUT:" + [Environment]::NewLine + $stdout + [Environment]::NewLine + "STDERR:" + [Environment]::NewLine + $stderr
        throw ("The temporary standard-user process failed with exit code $($process.ExitCode)." + $details)
    }

    $profile = $null
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        $profile = Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$profileSid'" -ErrorAction Stop
        if ($null -ne $profile -and -not $profile.Loaded) {
            break
        }
        Start-Sleep -Milliseconds 500
    }

    if ($null -eq $profile) {
        throw "Windows did not register a profile for the temporary standard user."
    }
    if ($profile.Loaded -or [int]$profile.RefCount -gt 0) {
        throw "The temporary profile is still loaded or referenced; deletion is deliberately refused."
    }
    if ($profile.Special -or [string]::IsNullOrWhiteSpace($profile.LocalPath)) {
        throw "Windows returned an invalid or special profile for the temporary account."
    }

    $profilePath = [IO.Path]::GetFullPath($profile.LocalPath)
    $expectedMarkers = @(
        (Join-Path $profilePath "AppData\Roaming\GameDeskPrivacyProbe\customer-data.marker"),
        (Join-Path $profilePath "AppData\Local\GameDeskPrivacyProbe\customer-data.marker"),
        (Join-Path $profilePath "AppData\Local\Temp\GameDeskPrivacyProbe\customer-data.marker"),
        (Join-Path $profilePath "AppData\Local\GameDeskPrivacyProbe\current-user.sid")
    )
    foreach ($marker in $expectedMarkers) {
        if (-not (Test-Path -LiteralPath $marker -PathType Leaf)) {
            throw "The temporary user did not create expected per-user data at '$marker'."
        }
    }
    $actualSid = [IO.File]::ReadAllText((Join-Path $profilePath "AppData\Local\GameDeskPrivacyProbe\current-user.sid"))
    if ($actualSid -ne $profileSid) {
        throw "The process did not run under the disposable account SID."
    }
    if (-not (Test-Path -LiteralPath (Join-Path $profilePath "NTUSER.DAT") -PathType Leaf)) {
        throw "The temporary user profile registry hive was not created."
    }

    $nativeDeleteSucceeded = [GameDeskProfileCleanupNative]::DeleteProfile($profileSid, $null, $null)
    $nativeErrorCode = if ($nativeDeleteSucceeded) { 0 } else { [Runtime.InteropServices.Marshal]::GetLastWin32Error() }

    if (-not $nativeDeleteSucceeded) {
        $profileForFallback = Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$profileSid'" -ErrorAction Stop
        if ($null -eq $profileForFallback -or
            $profileForFallback.SID -ne $profileSid -or
            $profileForFallback.Special -or
            $profileForFallback.Loaded -or
            [int]$profileForFallback.RefCount -gt 0 -or
            [IO.Path]::GetFullPath([string]$profileForFallback.LocalPath) -ne $profilePath) {
            throw "DeleteProfileW failed with Win32 $nativeErrorCode and the exact profile failed the safe CIM fallback checks."
        }

        try {
            Remove-CimInstance -InputObject $profileForFallback -ErrorAction Stop
        }
        catch {
            throw "DeleteProfileW failed with Win32 $nativeErrorCode and Windows CIM profile removal also failed: $($_.Exception.Message)"
        }
    }
    $profileDeleted = $true

    $profileRemoved = $false
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        $remainingProfile = Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$profileSid'" -ErrorAction Stop
        if ($null -eq $remainingProfile -and -not (Test-Path -LiteralPath $profilePath)) {
            $profileRemoved = $true
            break
        }
        Start-Sleep -Milliseconds 250
    }
    if (-not $profileRemoved) {
        throw "Windows still reports the disposable profile or its directory after DeleteProfileW succeeded."
    }

    Remove-LocalUser -Name $userName -ErrorAction Stop
    if (Get-LocalUser -Name $userName -ErrorAction SilentlyContinue) {
        throw "The temporary local account still exists after cleanup."
    }
    $accountCreated = $false

    Write-Host "PASS: a non-administrator local account created per-user data, unloaded its profile, and had that exact SID's profile and account removed."
    Write-Host "Scope: validates the Windows profile deletion primitive only; it does not validate interactive game launch, Job Object ownership, or full Agent integration."
}
finally {
    if ($profileSid) {
        try {
            $leftoverProfile = Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$profileSid'" -ErrorAction SilentlyContinue
            if ($null -ne $leftoverProfile -and -not $leftoverProfile.Loaded -and [int]$leftoverProfile.RefCount -le 0) {
                $cleanupProfilePath = if (-not [string]::IsNullOrWhiteSpace($profilePath)) { $profilePath } else { [string]$leftoverProfile.LocalPath }
                $cleanupSucceeded = [GameDeskProfileCleanupNative]::DeleteProfile($profileSid, $cleanupProfilePath, $null)
                if (-not $cleanupSucceeded) {
                    try {
                        $freshProfile = Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$profileSid'" -ErrorAction Stop
                        if ($null -ne $freshProfile -and
                            $freshProfile.SID -eq $profileSid -and
                            -not $freshProfile.Special -and
                            -not $freshProfile.Loaded -and
                            [int]$freshProfile.RefCount -le 0) {
                            Remove-CimInstance -InputObject $freshProfile -ErrorAction Stop
                            $cleanupSucceeded = $true
                        }
                    }
                    catch {
                        Write-Warning "CIM profile cleanup failed for exact test SID ${profileSid}: $($_.Exception.Message)"
                    }
                }
                if (-not $cleanupSucceeded -and -not $profileDeleted) {
                    $cleanupError = [Runtime.InteropServices.Marshal]::GetLastWin32Error()
                    Write-Warning "Test cleanup could not delete profile SID $profileSid (Win32 $cleanupError)."
                }
            }
            elseif ($null -ne $leftoverProfile -and $leftoverProfile.Loaded) {
                Write-Warning "Profile SID $profileSid remains loaded; account deletion was refused to avoid unsafe cleanup."
            }
        }
        catch {
            Write-Warning "Best-effort test profile cleanup failed: $($_.Exception.Message)"
        }
    }

    if ($accountCreated) {
        try {
            $remainingProfile = if ($profileSid) {
                Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$profileSid'" -ErrorAction SilentlyContinue
            } else { $null }

            if ($null -eq $remainingProfile) {
                Remove-LocalUser -Name $userName -ErrorAction SilentlyContinue
            }
            else {
                Write-Warning "Temporary account $userName was retained because its Windows profile still exists."
            }
        }
        catch {
            Write-Warning "Best-effort test account cleanup failed: $($_.Exception.Message)"
        }
    }

    if ($password) { $password.Dispose() }

    if (Test-Path -LiteralPath $testDirectory) {
        $resolvedTestDirectory = [IO.Path]::GetFullPath((Resolve-Path -LiteralPath $testDirectory).Path)
        $resolvedExpectedRoot = [IO.Path]::GetFullPath($testRoot).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
        if (-not $resolvedTestDirectory.StartsWith($resolvedExpectedRoot, [StringComparison]::OrdinalIgnoreCase)) {
            throw "Refusing to remove a test directory outside the GameDesk-specific test root."
        }
        Remove-Item -LiteralPath $resolvedTestDirectory -Recurse -Force -ErrorAction SilentlyContinue
    }
}
