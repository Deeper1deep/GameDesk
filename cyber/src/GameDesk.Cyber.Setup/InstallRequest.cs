namespace GameDesk.Cyber.Setup;

internal sealed record InstallRequest(
    string Host,
    int Port,
    string PairingCode,
    string DeviceName,
    string OwnerUserName,
    string OwnerDisplayName,
    string OwnerPassword,
    bool ResetExistingData = false)
{
    public const int MinimumPasswordLength = 12;

    public static InstallRequest FromOptions(SetupOptions options) => new(
        string.IsNullOrWhiteSpace(options.Host) ? Environment.MachineName : options.Host.Trim(),
        options.Port ?? 5180,
        options.PairingCode?.Trim() ?? string.Empty,
        string.IsNullOrWhiteSpace(options.DeviceName) ? Environment.MachineName : options.DeviceName.Trim(),
        string.IsNullOrWhiteSpace(options.OwnerUserName) ? "owner" : options.OwnerUserName.Trim(),
        string.IsNullOrWhiteSpace(options.OwnerDisplayName) ? "Shop Owner" : options.OwnerDisplayName.Trim(),
        options.OwnerPassword ?? string.Empty,
        options.ResetOwnerData);

    /// <summary>
    /// Shared by the wizard (inline, before the window closes) and by the installer (as its first step).
    /// </summary>
    public void Validate()
    {
        if (string.IsNullOrWhiteSpace(Host) || Host.Length > 253 ||
            Host.Any(c => !(char.IsAsciiLetterOrDigit(c) || c is '.' or '-')) ||
            Host.StartsWith('.') || Host.EndsWith('.'))
        {
            throw new InvalidOperationException("اكتب اسم DNS صالح للسيرفر، من غير مسافات أو رموز.");
        }

        if (PairingCode.Length != 0 &&
            (PairingCode.Length != 6 || PairingCode.Any(c => !char.IsAsciiDigit(c))))
        {
            throw new InvalidOperationException("كود الربط لازم يكون فاضي أو 6 أرقام.");
        }

        if (string.IsNullOrWhiteSpace(DeviceName) || DeviceName.Length > 80)
        {
            throw new InvalidOperationException("اسم الجهاز غير صالح.");
        }

        if (string.IsNullOrWhiteSpace(OwnerUserName) || OwnerUserName.Length > 80 ||
            string.IsNullOrWhiteSpace(OwnerDisplayName) || OwnerDisplayName.Length > 100)
        {
            throw new InvalidOperationException("اسم دخول المالك أو اسم المالك غير صالح.");
        }

        if (OwnerPassword.Length < MinimumPasswordLength)
        {
            throw new InvalidOperationException(
                $"كلمة مرور المالك لازم {MinimumPasswordLength} حرف على الأقل، واللي اتكتب {OwnerPassword.Length} حرف.");
        }
    }
}

internal sealed record InstallResult(string ManagerPath, string ServerBaseUrl, string InvitationCode);
