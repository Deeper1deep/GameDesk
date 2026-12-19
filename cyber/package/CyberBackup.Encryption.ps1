# Authenticated, chunked AES-256-GCM encryption for GameDesk Cyber backup folders.
# Format: GDCYBKP1 | version | PBKDF2 iterations | chunk size | salt | nonce prefix | records | EOF marker.
Set-StrictMode -Version Latest
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.ZipFile

$script:CyberBackupMagic = [Text.Encoding]::ASCII.GetBytes("GDCYBKP1")
$script:CyberBackupFormatVersion = 1
$script:CyberBackupKdfIterations = 600000
$script:CyberBackupChunkBytes = 1MB
$script:CyberBackupTagBytes = 16
$script:CyberBackupHeaderBytes = 8 + 1 + 4 + 4 + 16 + 8

function ConvertTo-CyberBackupPasswordBytes {
    param([Parameter(Mandatory = $true)][Security.SecureString]$SecurePassword)

    $pointer = [IntPtr]::Zero
    $characters = [char[]]::new($SecurePassword.Length)
    try {
        $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecurePassword)
        for ($index = 0; $index -lt $characters.Length; $index++) {
            $characters[$index] = [char]([int][Runtime.InteropServices.Marshal]::ReadInt16($pointer, $index * 2) -band 0xFFFF)
        }
        $encoding = [Text.UTF8Encoding]::new($false, $true)
        return ,$encoding.GetBytes($characters)
    }
    finally {
        if ($characters.Length -gt 0) {
            [Array]::Clear($characters, 0, $characters.Length)
        }
        if ($pointer -ne [IntPtr]::Zero) {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
        }
        $SecurePassword.Dispose()
    }
}

function Read-CyberBackupPasswordBytes {
    [CmdletBinding()]
    param([switch]$ConfirmPassword)

    $firstSecure = Read-Host -AsSecureString -Prompt "Backup encryption password (12 characters minimum)"
    $firstBytes = ConvertTo-CyberBackupPasswordBytes -SecurePassword $firstSecure
    if ($firstBytes.Length -lt 12) {
        [Array]::Clear($firstBytes, 0, $firstBytes.Length)
        throw "The backup encryption password must be at least 12 UTF-8 bytes."
    }

    if ($ConfirmPassword) {
        $secondSecure = Read-Host -AsSecureString -Prompt "Confirm backup encryption password"
        $secondBytes = ConvertTo-CyberBackupPasswordBytes -SecurePassword $secondSecure
        try {
            if (-not [Security.Cryptography.CryptographicOperations]::FixedTimeEquals($firstBytes, $secondBytes)) {
                [Array]::Clear($firstBytes, 0, $firstBytes.Length)
                throw "The password confirmation did not match."
            }
        }
        finally {
            if ($secondBytes.Length -gt 0) {
                [Array]::Clear($secondBytes, 0, $secondBytes.Length)
            }
        }
    }

    return ,$firstBytes
}

function New-CyberBackupEncryptionHeader {
    param(
        [Parameter(Mandatory = $true)][byte[]]$Salt,
        [Parameter(Mandatory = $true)][byte[]]$NoncePrefix
    )

    $memory = [IO.MemoryStream]::new()
    $writer = [IO.BinaryWriter]::new($memory, [Text.Encoding]::UTF8, $true)
    try {
        $writer.Write([byte[]]$script:CyberBackupMagic)
        $writer.Write([byte]$script:CyberBackupFormatVersion)
        $writer.Write([int]$script:CyberBackupKdfIterations)
        $writer.Write([int]$script:CyberBackupChunkBytes)
        $writer.Write([byte[]]$Salt)
        $writer.Write([byte[]]$NoncePrefix)
        $writer.Flush()
        return ,$memory.ToArray()
    }
    finally {
        $writer.Dispose()
        $memory.Dispose()
    }
}

function Get-CyberBackupEncryptionKey {
    param(
        [Parameter(Mandatory = $true)][byte[]]$PasswordBytes,
        [Parameter(Mandatory = $true)][byte[]]$Salt,
        [Parameter(Mandatory = $true)][int]$Iterations
    )

    return ,([Security.Cryptography.Rfc2898DeriveBytes]::Pbkdf2(
        $PasswordBytes,
        $Salt,
        $Iterations,
        [Security.Cryptography.HashAlgorithmName]::SHA256,
        32))
}

function New-CyberBackupNonce {
    param(
        [Parameter(Mandatory = $true)][byte[]]$Prefix,
        [Parameter(Mandatory = $true)][uint32]$Counter
    )
    if ($Prefix.Length -ne 8) { throw "The encrypted backup nonce prefix is invalid." }
    $nonce = [byte[]]::new(12)
    $counterBytes = [BitConverter]::GetBytes($Counter)
    [Buffer]::BlockCopy($Prefix, 0, $nonce, 0, 8)
    [Buffer]::BlockCopy($counterBytes, 0, $nonce, 8, 4)
    return ,$nonce
}

function New-CyberBackupAssociatedData {
    param(
        [Parameter(Mandatory = $true)][byte[]]$Header,
        [Parameter(Mandatory = $true)][uint32]$Counter,
        [Parameter(Mandatory = $true)][int]$ChunkLength
    )
    $associatedData = [byte[]]::new($Header.Length + 8)
    $counterBytes = [BitConverter]::GetBytes($Counter)
    $lengthBytes = [BitConverter]::GetBytes([int]$ChunkLength)
    [Buffer]::BlockCopy($Header, 0, $associatedData, 0, $Header.Length)
    [Buffer]::BlockCopy($counterBytes, 0, $associatedData, $Header.Length, 4)
    [Buffer]::BlockCopy($lengthBytes, 0, $associatedData, $Header.Length + 4, 4)
    return ,$associatedData
}

function Assert-CyberBackupPrivateDirectory {
    param([Parameter(Mandatory = $true)][string]$Path)

    $fullPath = [IO.Path]::GetFullPath($Path)
    if (-not (Test-Path -LiteralPath $fullPath -PathType Container)) {
        throw "Private encrypted-backup staging directory does not exist: $fullPath"
    }
    $item = Get-Item -LiteralPath $fullPath -Force
    if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "Private encrypted-backup staging directory cannot be a reparse point."
    }

    $writeRights = [int](
        [System.Security.AccessControl.FileSystemRights]::WriteData -bor
        [System.Security.AccessControl.FileSystemRights]::AppendData -bor
        [System.Security.AccessControl.FileSystemRights]::CreateFiles -bor
        [System.Security.AccessControl.FileSystemRights]::CreateDirectories -bor
        [System.Security.AccessControl.FileSystemRights]::WriteAttributes -bor
        [System.Security.AccessControl.FileSystemRights]::WriteExtendedAttributes -bor
        [System.Security.AccessControl.FileSystemRights]::Delete -bor
        [System.Security.AccessControl.FileSystemRights]::DeleteSubdirectoriesAndFiles -bor
        [System.Security.AccessControl.FileSystemRights]::ChangePermissions -bor
        [System.Security.AccessControl.FileSystemRights]::TakeOwnership
    )
    $acl = Get-Acl -LiteralPath $fullPath
    foreach ($rule in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) {
        if ($rule.AccessControlType -ne [System.Security.AccessControl.AccessControlType]::Allow) { continue }
        if ($rule.IdentityReference.Value -notin @("S-1-5-11", "S-1-5-32-545", "S-1-1-0")) { continue }
        if (([int]$rule.FileSystemRights -band $writeRights) -ne 0) {
            throw "Untrusted local users can write to the plaintext encrypted-backup staging directory."
        }
    }
}

function Protect-CyberBackupFile {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$InputFile,
        [Parameter(Mandatory = $true)][string]$OutputFile,
        [Parameter(Mandatory = $true)][byte[]]$PasswordBytes
    )

    $inputFull = [IO.Path]::GetFullPath($InputFile)
    $outputFull = [IO.Path]::GetFullPath($OutputFile)
    if (-not (Test-Path -LiteralPath $inputFull -PathType Leaf)) {
        throw "Backup archive input was not found: $inputFull"
    }
    if ([string]::Equals($inputFull, $outputFull, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Encrypted backup output cannot overwrite its input."
    }
    if ($PasswordBytes.Length -lt 12) {
        throw "Backup encryption requires at least 12 UTF-8 password bytes."
    }

    $outputDirectory = Split-Path -Parent $outputFull
    New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
    if (Test-Path -LiteralPath $outputFull) {
        throw "Encrypted backup output already exists: $outputFull"
    }

    $salt = [Security.Cryptography.RandomNumberGenerator]::GetBytes(16)
    $noncePrefix = [Security.Cryptography.RandomNumberGenerator]::GetBytes(8)
    $header = New-CyberBackupEncryptionHeader -Salt $salt -NoncePrefix $noncePrefix
    $key = Get-CyberBackupEncryptionKey -PasswordBytes $PasswordBytes -Salt $salt -Iterations $script:CyberBackupKdfIterations
    $aes = $null
    $inputStream = $null
    $outputStream = $null
    $plainBuffer = $null
    $completed = $false

    try {
        $aes = [Security.Cryptography.AesGcm]::new($key, $script:CyberBackupTagBytes)
        $inputStream = [IO.File]::OpenRead($inputFull)
        $outputStream = [IO.File]::Open($outputFull, [IO.FileMode]::CreateNew, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
        $outputStream.Write($header, 0, $header.Length)

        $plainBuffer = [byte[]]::new($script:CyberBackupChunkBytes)
        [uint32]$counter = 0
        while (($read = $inputStream.Read($plainBuffer, 0, $plainBuffer.Length)) -gt 0) {
            if ($counter -eq [uint32]::MaxValue) {
                throw "Encrypted backup chunk counter limit was reached."
            }

            $cipherBuffer = [byte[]]::new($read)
            $tag = [byte[]]::new($script:CyberBackupTagBytes)
            $nonce = New-CyberBackupNonce -Prefix $noncePrefix -Counter $counter
            $associatedData = New-CyberBackupAssociatedData -Header $header -Counter $counter -ChunkLength $read

            $plainChunk = [byte[]]::new($read)
            [Buffer]::BlockCopy($plainBuffer, 0, $plainChunk, 0, $read)
            $aes.Encrypt($nonce, $plainChunk, $cipherBuffer, $tag, $associatedData)

            $lengthBytes = [BitConverter]::GetBytes([int]$read)
            $outputStream.Write($lengthBytes, 0, $lengthBytes.Length)
            $outputStream.Write($cipherBuffer, 0, $cipherBuffer.Length)
            $outputStream.Write($tag, 0, $tag.Length)

            [Array]::Clear($plainChunk, 0, $plainChunk.Length)
            [Array]::Clear($cipherBuffer, 0, $cipherBuffer.Length)
            [Array]::Clear($tag, 0, $tag.Length)
            [Array]::Clear($nonce, 0, $nonce.Length)
            [Array]::Clear($associatedData, 0, $associatedData.Length)
            $counter++
        }

        # Authenticate the final chunk count. A plain EOF marker would let an
        # attacker truncate whole valid records and append a new unauthenticated EOF.
        if ($counter -eq [uint32]::MaxValue) {
            throw "Encrypted backup chunk counter limit was reached before the authenticated end record."
        }
        $endMarker = [BitConverter]::GetBytes([int]-1)
        $endNonce = New-CyberBackupNonce -Prefix $noncePrefix -Counter $counter
        $endAssociatedData = New-CyberBackupAssociatedData -Header $header -Counter $counter -ChunkLength 0
        $emptyPlain = [byte[]]::new(0)
        $emptyCipher = [byte[]]::new(0)
        $endTag = [byte[]]::new($script:CyberBackupTagBytes)
        $aes.Encrypt($endNonce, $emptyPlain, $emptyCipher, $endTag, $endAssociatedData)
        $outputStream.Write($endMarker, 0, $endMarker.Length)
        $outputStream.Write($endTag, 0, $endTag.Length)
        [Array]::Clear($endNonce, 0, $endNonce.Length)
        [Array]::Clear($endAssociatedData, 0, $endAssociatedData.Length)
        [Array]::Clear($endTag, 0, $endTag.Length)
        $outputStream.Flush($true)
        $completed = $true
    }
    finally {
        if ($null -ne $inputStream) { $inputStream.Dispose() }
        if ($null -ne $outputStream) { $outputStream.Dispose() }
        if ($null -ne $aes) { $aes.Dispose() }
        if ($null -ne $plainBuffer -and $plainBuffer.Length -gt 0) {
            [Array]::Clear($plainBuffer, 0, $plainBuffer.Length)
        }
        if ($null -ne $key -and $key.Length -gt 0) {
            [Array]::Clear($key, 0, $key.Length)
        }
        if (-not $completed -and (Test-Path -LiteralPath $outputFull)) {
            Remove-Item -LiteralPath $outputFull -Force -ErrorAction SilentlyContinue
        }
    }

    return $outputFull
}

function Expand-CyberBackupFile {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$InputFile,
        [Parameter(Mandatory = $true)][string]$OutputFile,
        [Parameter(Mandatory = $true)][byte[]]$PasswordBytes
    )

    $inputFull = [IO.Path]::GetFullPath($InputFile)
    $outputFull = [IO.Path]::GetFullPath($OutputFile)
    if (-not (Test-Path -LiteralPath $inputFull -PathType Leaf)) {
        throw "Encrypted backup file was not found: $inputFull"
    }
    if (Test-Path -LiteralPath $outputFull) {
        throw "Decrypted archive output already exists: $outputFull"
    }
    if ($PasswordBytes.Length -lt 12) {
        throw "Backup decryption requires at least 12 UTF-8 password bytes."
    }

    $inputStream = $null
    $outputStream = $null
    $reader = $null
    $aes = $null
    $key = $null
    $completed = $false
    try {
        $inputStream = [IO.File]::OpenRead($inputFull)
        $reader = [IO.BinaryReader]::new($inputStream, [Text.Encoding]::UTF8, $true)
        $magic = $reader.ReadBytes(8)
        if ($magic.Length -ne 8 -or
            -not [Security.Cryptography.CryptographicOperations]::FixedTimeEquals($magic, $script:CyberBackupMagic)) {
            throw "The encrypted backup header is not a GameDesk Cyber backup."
        }

        $version = $reader.ReadByte()
        $iterations = $reader.ReadInt32()
        $chunkSize = $reader.ReadInt32()
        $salt = $reader.ReadBytes(16)
        $noncePrefix = $reader.ReadBytes(8)
        if ($version -ne $script:CyberBackupFormatVersion -or
            $iterations -lt 100000 -or $iterations -gt 2000000 -or
            $chunkSize -ne $script:CyberBackupChunkBytes -or
            $salt.Length -ne 16 -or $noncePrefix.Length -ne 8) {
            throw "The encrypted backup format parameters are unsupported or invalid."
        }

        $header = [byte[]]::new($script:CyberBackupHeaderBytes)
        [void]$inputStream.Seek(0, [IO.SeekOrigin]::Begin)
        $inputStream.ReadExactly($header, 0, $header.Length)
        $key = Get-CyberBackupEncryptionKey -PasswordBytes $PasswordBytes -Salt $salt -Iterations $iterations
        $aes = [Security.Cryptography.AesGcm]::new($key, $script:CyberBackupTagBytes)
        $outputDirectory = Split-Path -Parent $outputFull
        New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
        $outputStream = [IO.File]::Open($outputFull, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)

        [void]$inputStream.Seek($header.Length, [IO.SeekOrigin]::Begin)
        [uint32]$counter = 0
        $foundEndMarker = $false
        while ($inputStream.Position -lt $inputStream.Length) {
            $lengthBytes = [byte[]]::new(4)
            $inputStream.ReadExactly($lengthBytes, 0, 4)
            $chunkLength = [BitConverter]::ToInt32($lengthBytes, 0)
            if ($chunkLength -eq -1) {
                if ($counter -eq [uint32]::MaxValue) {
                    throw "Encrypted backup chunk counter limit was reached before its authenticated end record."
                }
                $endTag = [byte[]]::new($script:CyberBackupTagBytes)
                $inputStream.ReadExactly($endTag, 0, $endTag.Length)
                $endNonce = New-CyberBackupNonce -Prefix $noncePrefix -Counter $counter
                $endAssociatedData = New-CyberBackupAssociatedData -Header $header -Counter $counter -ChunkLength 0
                $emptyCipher = [byte[]]::new(0)
                $emptyPlain = [byte[]]::new(0)
                try {
                    $aes.Decrypt($endNonce, $emptyCipher, $endTag, $emptyPlain, $endAssociatedData)
                }
                catch [Security.Cryptography.CryptographicException] {
                    throw "Encrypted backup authentication failed. The final record is missing or the backup was modified."
                }
                finally {
                    [Array]::Clear($endTag, 0, $endTag.Length)
                    [Array]::Clear($endNonce, 0, $endNonce.Length)
                    [Array]::Clear($endAssociatedData, 0, $endAssociatedData.Length)
                }

                $foundEndMarker = $true
                if ($inputStream.Position -ne $inputStream.Length) {
                    throw "Encrypted backup contains trailing data after its authenticated end record."
                }
                break
            }
            if ($chunkLength -lt 1 -or $chunkLength -gt $chunkSize) {
                throw "Encrypted backup contains an invalid chunk length."
            }
            if ($counter -eq [uint32]::MaxValue) {
                throw "Encrypted backup chunk counter limit was reached."
            }

            $cipherBuffer = [byte[]]::new($chunkLength)
            $tag = [byte[]]::new($script:CyberBackupTagBytes)
            $inputStream.ReadExactly($cipherBuffer, 0, $cipherBuffer.Length)
            $inputStream.ReadExactly($tag, 0, $tag.Length)

            $nonce = New-CyberBackupNonce -Prefix $noncePrefix -Counter $counter
            $associatedData = New-CyberBackupAssociatedData -Header $header -Counter $counter -ChunkLength $chunkLength
            $plainBuffer = [byte[]]::new($chunkLength)
            try {
                $aes.Decrypt($nonce, $cipherBuffer, $tag, $plainBuffer, $associatedData)
                $outputStream.Write($plainBuffer, 0, $plainBuffer.Length)
            }
            catch [Security.Cryptography.CryptographicException] {
                throw "Encrypted backup authentication failed. The password is incorrect or the backup was modified."
            }
            finally {
                [Array]::Clear($cipherBuffer, 0, $cipherBuffer.Length)
                [Array]::Clear($tag, 0, $tag.Length)
                [Array]::Clear($nonce, 0, $nonce.Length)
                [Array]::Clear($associatedData, 0, $associatedData.Length)
                [Array]::Clear($plainBuffer, 0, $plainBuffer.Length)
            }
            $counter++
        }

        if (-not $foundEndMarker) {
            throw "Encrypted backup is truncated or missing its end marker."
        }
        $outputStream.Flush($true)
        $completed = $true
    }
    finally {
        if ($null -ne $outputStream) { $outputStream.Dispose() }
        if ($null -ne $reader) { $reader.Dispose() }
        if ($null -ne $inputStream) { $inputStream.Dispose() }
        if ($null -ne $aes) { $aes.Dispose() }
        if ($null -ne $key -and $key.Length -gt 0) {
            [Array]::Clear($key, 0, $key.Length)
        }
        if (-not $completed -and (Test-Path -LiteralPath $outputFull)) {
            Remove-Item -LiteralPath $outputFull -Force -ErrorAction SilentlyContinue
        }
    }

    return $outputFull
}

function Protect-CyberBackupDirectory {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$BackupDirectory,
        [Parameter(Mandatory = $true)][string]$OutputPath,
        [Parameter(Mandatory = $true)][byte[]]$PasswordBytes,
        [Parameter(Mandatory = $true)][string]$TemporaryRoot
    )

    $backupFull = [IO.Path]::GetFullPath($BackupDirectory)
    $outputFull = [IO.Path]::GetFullPath($OutputPath)
    $temporaryRootFull = [IO.Path]::GetFullPath($TemporaryRoot)
    if (-not (Test-Path -LiteralPath $temporaryRootFull -PathType Container)) {
        throw "Private encrypted-backup staging root does not exist: $temporaryRootFull"
    }
    Assert-CyberBackupPrivateDirectory -Path $temporaryRootFull
    if (-not (Test-Path -LiteralPath $backupFull -PathType Container)) {
        throw "Backup folder not found: $backupFull"
    }
    $relative = [IO.Path]::GetRelativePath($backupFull, $outputFull)
    if ($relative -eq "." -or
        (-not [IO.Path]::IsPathRooted($relative) -and
         $relative -ne ".." -and
         -not $relative.StartsWith(".." + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase))) {
        throw "Encrypted backup output cannot be stored inside the plaintext backup folder."
    }

    $temporaryZip = Join-Path $temporaryRootFull ("gamedesk-cyber-backup-" + [guid]::NewGuid().ToString("N") + ".zip")
    try {
        [IO.Compression.ZipFile]::CreateFromDirectory(
            $backupFull,
            $temporaryZip,
            [IO.Compression.CompressionLevel]::Optimal,
            $false)
        return Protect-CyberBackupFile -InputFile $temporaryZip -OutputFile $outputFull -PasswordBytes $PasswordBytes
    }
    finally {
        Remove-Item -LiteralPath $temporaryZip -Force -ErrorAction SilentlyContinue
    }
}

function Expand-CyberBackupDirectory {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$EncryptedFile,
        [Parameter(Mandatory = $true)][string]$DestinationDirectory,
        [Parameter(Mandatory = $true)][string]$TemporaryDirectory,
        [Parameter(Mandatory = $true)][byte[]]$PasswordBytes
    )

    $destinationFull = [IO.Path]::GetFullPath($DestinationDirectory)
    if (Test-Path -LiteralPath $destinationFull) {
        throw "Decryption destination already exists: $destinationFull"
    }

    # The decrypted ZIP is plaintext too. Keep it inside the caller's already
    # ACL-restricted staging directory; never use the shared %TEMP% location.
    $temporaryDirectoryFull = [IO.Path]::GetFullPath($TemporaryDirectory)
    Assert-CyberBackupPrivateDirectory -Path $temporaryDirectoryFull
    $temporaryZip = Join-Path $temporaryDirectoryFull ("gamedesk-cyber-decrypted-" + [guid]::NewGuid().ToString("N") + ".zip")
    try {
        Expand-CyberBackupFile -InputFile $EncryptedFile -OutputFile $temporaryZip -PasswordBytes $PasswordBytes | Out-Null
        [IO.Compression.ZipFile]::ExtractToDirectory($temporaryZip, $destinationFull)
        return $destinationFull
    }
    catch {
        if (Test-Path -LiteralPath $destinationFull) {
            Remove-Item -LiteralPath $destinationFull -Recurse -Force -ErrorAction SilentlyContinue
        }
        throw
    }
    finally {
        Remove-Item -LiteralPath $temporaryZip -Force -ErrorAction SilentlyContinue
    }
}
