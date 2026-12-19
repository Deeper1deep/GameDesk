# Windows CI test for GameDesk Cyber authenticated backup encryption.
[CmdletBinding()]
param(
    [string]$InteropInputPath,
    [string]$InteropOutputPath
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "CyberBackup.Encryption.ps1")

$testRoot = Join-Path ([IO.Path]::GetTempPath()) ("GameDeskCyberEncryptionTests-" + [guid]::NewGuid().ToString("N"))
$backupRoot = Join-Path $testRoot "PlainBackup"
$privateTempRoot = Join-Path $testRoot "PrivateTemp"
$roundTripRoot = Join-Path $testRoot "RoundTrip"
$wrongPasswordRoot = Join-Path $testRoot "WrongPassword"
$encryptedPath = Join-Path $testRoot "test-backup.gdbak"
$tamperedPath = Join-Path $testRoot "tampered-backup.gdbak"
$passwordBytes = $null
$wrongPasswordBytes = $null
$payload = $null

try {
    New-Item -ItemType Directory -Force -Path $testRoot | Out-Null
    & icacls.exe $testRoot /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Could not restrict the encrypted-backup test root ACL."
    }

    New-Item -ItemType Directory -Force -Path $backupRoot, $privateTempRoot | Out-Null
    foreach ($path in @($backupRoot, $privateTempRoot)) {
        & icacls.exe $path /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" | Out-Null
        if ($LASTEXITCODE -ne 0) {
            throw "Could not restrict test staging directory ACL: $path"
        }
    }

    New-Item -ItemType Directory -Force -Path (Join-Path $backupRoot "Database"), (Join-Path $backupRoot "GameDepot") | Out-Null
    [IO.File]::WriteAllText((Join-Path $backupRoot "Database\gamedesk-cyber.db"), "SQLite test database marker")
    [IO.File]::WriteAllText((Join-Path $backupRoot "GameDepot\release.marker"), "Game Depot test marker")

    # A multi-megabyte incompressible file forces several independent GCM records.
    $payload = (New-CyberBackupRandomBytes -Count (3MB))
    [IO.File]::WriteAllBytes((Join-Path $backupRoot "GameDepot\multi-chunk.bin"), $payload)

    $secure = ConvertTo-SecureString "CI-only backup encryption password 2026" -AsPlainText -Force
    $passwordBytes = ConvertTo-CyberBackupPasswordBytes -SecurePassword $secure
    Protect-CyberBackupDirectory -BackupDirectory $backupRoot -OutputPath $encryptedPath -PasswordBytes $passwordBytes -TemporaryRoot $privateTempRoot | Out-Null
    if (-not [string]::IsNullOrWhiteSpace($InteropOutputPath)) {
        $interopDirectory = Split-Path -Parent ([IO.Path]::GetFullPath($InteropOutputPath))
        New-Item -ItemType Directory -Force -Path $interopDirectory | Out-Null
        Copy-Item -LiteralPath $encryptedPath -Destination $InteropOutputPath -Force
    }

    if (-not (Test-Path -LiteralPath $encryptedPath -PathType Leaf)) {
        throw "Encrypted backup output was not created."
    }
    if ((Get-Item -LiteralPath $encryptedPath).Length -le 3MB) {
        throw "Encrypted backup output size is unexpectedly small; multi-chunk data was not retained."
    }

    Expand-CyberBackupDirectory -EncryptedFile $encryptedPath -DestinationDirectory $roundTripRoot -TemporaryDirectory $privateTempRoot -PasswordBytes $passwordBytes | Out-Null
    if (@(Get-ChildItem -LiteralPath $privateTempRoot -Filter "gamedesk-cyber-decrypted-*.zip" -File).Count -ne 0) {
        throw "Successful decryption left its plaintext ZIP in private staging."
    }
    foreach ($relative in @(
        "Database\gamedesk-cyber.db",
        "GameDepot\release.marker",
        "GameDepot\multi-chunk.bin"
    )) {
        $original = Join-Path $backupRoot $relative
        $restored = Join-Path $roundTripRoot $relative
        if (-not (Test-Path -LiteralPath $restored -PathType Leaf)) {
            throw "Round-trip decryption omitted file: $relative"
        }
        $originalHash = (Get-FileHash -LiteralPath $original -Algorithm SHA256).Hash
        $restoredHash = (Get-FileHash -LiteralPath $restored -Algorithm SHA256).Hash
        if (-not [string]::Equals($originalHash, $restoredHash, [StringComparison]::OrdinalIgnoreCase)) {
            throw "Encrypted backup round-trip changed file content: $relative"
        }
    }

    $wrongSecure = ConvertTo-SecureString "Incorrect backup password 2026" -AsPlainText -Force
    $wrongPasswordBytes = ConvertTo-CyberBackupPasswordBytes -SecurePassword $wrongSecure
    $wrongPasswordRejected = $false
    try {
        Expand-CyberBackupDirectory -EncryptedFile $encryptedPath -DestinationDirectory $wrongPasswordRoot -TemporaryDirectory $privateTempRoot -PasswordBytes $wrongPasswordBytes | Out-Null
    }
    catch {
        $wrongPasswordRejected = $_.Exception.Message -match "authentication failed|password is incorrect"
    }
    if (-not $wrongPasswordRejected) {
        throw "Encrypted backup accepted an incorrect password."
    }
    if (Test-Path -LiteralPath $wrongPasswordRoot) {
        throw "Wrong-password decryption left a plaintext extraction directory."
    }
    if (@(Get-ChildItem -LiteralPath $privateTempRoot -Filter "gamedesk-cyber-decrypted-*.zip" -File).Count -ne 0) {
        throw "Failed decryption left its plaintext ZIP in private staging."
    }

    Copy-Item -LiteralPath $encryptedPath -Destination $tamperedPath
    $tamperStream = [IO.File]::Open($tamperedPath, [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    try {
        # Header is 41 bytes; the first record length is 4 bytes; alter authenticated ciphertext.
        $offset = 41 + 4 + 128
        [void]$tamperStream.Seek($offset, [IO.SeekOrigin]::Begin)
        $originalByte = $tamperStream.ReadByte()
        if ($originalByte -lt 0) { throw "Encrypted backup was too short for tamper testing." }
        [void]$tamperStream.Seek($offset, [IO.SeekOrigin]::Begin)
        $tamperStream.WriteByte([byte]($originalByte -bxor 0x40))
        $tamperStream.Flush($true)
    }
    finally {
        $tamperStream.Dispose()
    }

    $tamperDestination = Join-Path $testRoot "TamperedOutput"
    $tamperRejected = $false
    try {
        Expand-CyberBackupDirectory -EncryptedFile $tamperedPath -DestinationDirectory $tamperDestination -TemporaryDirectory $privateTempRoot -PasswordBytes $passwordBytes | Out-Null
    }
    catch {
        $tamperRejected = $_.Exception.Message -match "authentication failed|modified"
    }
    if (-not $tamperRejected) {
        throw "Encrypted backup accepted a modified ciphertext chunk."
    }
    if (Test-Path -LiteralPath $tamperDestination) {
        throw "Tampered backup decryption left a plaintext extraction directory."
    }
    if (@(Get-ChildItem -LiteralPath $privateTempRoot -Filter "gamedesk-cyber-decrypted-*.zip" -File).Count -ne 0) {
        throw "Failed decryption left its plaintext ZIP in private staging."
    }

    # Removing a complete final data record and appending no authentic end record
    # must be detected even when every remaining ciphertext chunk is valid.
    $truncatedPath = Join-Path $testRoot "truncated-backup.gdbak"
    Copy-Item -LiteralPath $encryptedPath -Destination $truncatedPath
    $truncatedStream = [IO.File]::Open($truncatedPath, [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    try {
        if ($truncatedStream.Length -le 20) { throw "Encrypted backup was too short for end-record truncation testing." }
        $truncatedStream.SetLength($truncatedStream.Length - 20)
        $truncatedStream.Flush($true)
    }
    finally {
        $truncatedStream.Dispose()
    }

    $truncationDestination = Join-Path $testRoot "TruncatedOutput"
    $truncationRejected = $false
    try {
        Expand-CyberBackupDirectory -EncryptedFile $truncatedPath -DestinationDirectory $truncationDestination -TemporaryDirectory $privateTempRoot -PasswordBytes $passwordBytes | Out-Null
    }
    catch {
        $truncationRejected = $_.Exception.Message -match "truncated|end marker|end record|unexpected end"
    }
    if (-not $truncationRejected) {
        throw "Encrypted backup accepted a file truncated before its authenticated end record."
    }
    if (Test-Path -LiteralPath $truncationDestination) {
        throw "Truncated backup decryption left a plaintext extraction directory."
    }
    if (@(Get-ChildItem -LiteralPath $privateTempRoot -Filter "gamedesk-cyber-decrypted-*.zip" -File).Count -ne 0) {
        throw "Failed decryption left its plaintext ZIP in private staging."
    }


    if (-not [string]::IsNullOrWhiteSpace($InteropInputPath)) {
        if (-not (Test-Path -LiteralPath $InteropInputPath -PathType Leaf)) { throw "Cross-version encrypted backup fixture is missing: $InteropInputPath" }
        $interopDestination = Join-Path $testRoot "CrossVersionRoundTrip"
        Expand-CyberBackupDirectory -EncryptedFile $InteropInputPath -DestinationDirectory $interopDestination -TemporaryDirectory $privateTempRoot -PasswordBytes $passwordBytes | Out-Null
        $interopMarker = Join-Path $interopDestination "GameDepot\\release.marker"
        if (-not (Test-Path -LiteralPath $interopMarker -PathType Leaf) -or [IO.File]::ReadAllText($interopMarker) -ne "Game Depot test marker") {
            throw "Cross-version encrypted backup did not decrypt to the expected content."
        }
    }

    # Guard against reintroducing a shared-temp plaintext archive path.
    $encryptionSource = Get-Content -LiteralPath (Join-Path $PSScriptRoot "CyberBackup.Encryption.ps1") -Raw
    $expandDirectoryBody = [regex]::Match($encryptionSource, '(?s)function Expand-CyberBackupDirectory\s*\{.*?\n\}')
    if (-not $expandDirectoryBody.Success -or $expandDirectoryBody.Value -match 'GetTempPath\(') {
        throw "Encrypted backup directory expansion must not write plaintext archives to the shared TEMP directory."
    }

    Write-Host "Encrypted backup tests passed: AES-256-GCM round-trip, multi-chunk stream, wrong-password rejection, and tamper detection." -ForegroundColor Green
}
finally {
    if ($null -ne $passwordBytes -and $passwordBytes.Length -gt 0) {
        [Array]::Clear($passwordBytes, 0, $passwordBytes.Length)
    }
    if ($null -ne $wrongPasswordBytes -and $wrongPasswordBytes.Length -gt 0) {
        [Array]::Clear($wrongPasswordBytes, 0, $wrongPasswordBytes.Length)
    }
    if ($null -ne $payload -and $payload.Length -gt 0) {
        [Array]::Clear($payload, 0, $payload.Length)
    }
    if (Test-Path -LiteralPath $testRoot) {
        Remove-Item -LiteralPath $testRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
