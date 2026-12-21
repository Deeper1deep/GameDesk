using System.Diagnostics;

namespace GameDesk.Cyber.Setup;

/// <summary>
/// The install window. It opens before the first file is touched and stays open afterwards, so
/// the user always sees which step is running and, on failure, the step that broke and where the
/// log file is. The install itself runs on a worker thread so the window never freezes.
/// </summary>
internal sealed class InstallProgressForm : Form
{
    private InstallRequest request;
    private readonly SetupLog log;
    private readonly TextBox output = new()
    {
        Multiline = true,
        ReadOnly = true,
        ScrollBars = ScrollBars.Both,
        Dock = DockStyle.Fill,
        BackColor = Color.FromArgb(24, 24, 28),
        ForeColor = Color.Gainsboro,
        Font = new Font("Consolas", 9F),
        WordWrap = false
    };

    private readonly Label headline = new()
    {
        Dock = DockStyle.Top,
        Height = 44,
        TextAlign = ContentAlignment.MiddleRight,
        Font = new Font("Segoe UI", 12F, FontStyle.Bold)
    };

    private readonly Label detail = new()
    {
        Dock = DockStyle.Top,
        Height = 64,
        TextAlign = ContentAlignment.MiddleRight
    };

    private readonly ProgressBar bar = new()
    {
        Dock = DockStyle.Top,
        Height = 10,
        Style = ProgressBarStyle.Marquee,
        MarqueeAnimationSpeed = 30
    };

    private readonly Button closeButton = new() { Text = "إغلاق", AutoSize = true, Enabled = false };
    private readonly Button openManagerButton = new() { Text = "افتح المدير", AutoSize = true, Visible = false };
    private readonly Button copyButton = new() { Text = "انسخ التفاصيل", AutoSize = true, Visible = false };
    private readonly Button openLogButton = new() { Text = "افتح مجلد السجل", AutoSize = true, Visible = false };
    private readonly Button startCleanButton = new()
    {
        Text = "امسح البيانات القديمة و ابدأ من جديد",
        AutoSize = true,
        Visible = false
    };
    private bool running = true;

    public InstallProgressForm(InstallRequest request, SetupLog log)
    {
        this.request = request;
        this.log = log;
        Text = "تثبيت GameDesk Cyber";
        RightToLeft = RightToLeft.Yes;
        RightToLeftLayout = true;
        Width = 780;
        Height = 580;
        MinimumSize = new Size(620, 460);
        StartPosition = FormStartPosition.CenterScreen;

        headline.Text = "جاري التثبيت…";
        detail.Text = "سيب النافذة دي مفتوحة لحد ما التثبيت يخلص. كل خطوة بتتسجل تحت، والسجل بيتحفظ على الجهاز.";

        var buttons = new FlowLayoutPanel
        {
            FlowDirection = FlowDirection.RightToLeft,
            Dock = DockStyle.Bottom,
            Height = 54,
            Padding = new Padding(8)
        };
        buttons.Controls.Add(closeButton);
        buttons.Controls.Add(startCleanButton);
        buttons.Controls.Add(openManagerButton);
        buttons.Controls.Add(copyButton);
        buttons.Controls.Add(openLogButton);

        Controls.Add(output);
        Controls.Add(bar);
        Controls.Add(detail);
        Controls.Add(headline);
        Controls.Add(buttons);

        closeButton.Click += (_, _) => Close();
        startCleanButton.Click += (_, _) => StartCleanRetry();
        openManagerButton.Click += (_, _) => OpenManager();
        copyButton.Click += (_, _) => CopyDetails();
        openLogButton.Click += (_, _) => OpenLogFolder();
        FormClosing += OnFormClosing;
        log.Line += AppendLine;
    }

    public int ExitCode { get; private set; } = 1;

    protected override void OnShown(EventArgs e)
    {
        base.OnShown(e);
        var worker = new Thread(Work)
        {
            IsBackground = true,
            Name = "GameDeskCyberInstall"
        };
        worker.Start();
    }

    private void Work()
    {
        try
        {
            var result = new Installer(log).Install(request);
            Post(() => Complete(result));
        }
        catch (Exception ex)
        {
            Post(() => Fail(ex));
        }
    }

    private void Complete(InstallResult result)
    {
        running = false;
        ExitCode = 0;
        headline.Text = "تم تثبيت GameDesk Cyber";
        detail.Text =
            $"السيرفر شغال على {result.ServerBaseUrl}. كود ربط الجهاز: {result.InvitationCode}. " +
            "افتح المدير واعمل حساب المحل.";
        bar.Style = ProgressBarStyle.Blocks;
        bar.Value = 100;
        closeButton.Enabled = true;
        openManagerButton.Visible = true;
        copyButton.Visible = true;
        openLogButton.Visible = true;
    }

    private void Fail(Exception exception)
    {
        running = false;
        ExitCode = 1;
        var step = exception is SetupStepException stepFailure ? stepFailure.Step : "التثبيت";
        headline.Text = "التثبيت وقف";
        detail.Text = $"وقف عند خطوة: {step}. {exception.Message}";
        startCleanButton.Visible = IsOwnerPasswordMismatch(exception);
        bar.Style = ProgressBarStyle.Blocks;
        bar.Value = 0;
        output.AppendText(Environment.NewLine + "---- فشل ----" + Environment.NewLine + exception);
        output.AppendText(Environment.NewLine + "السجل: " + (log.FilePath ?? "مش متاح"));
        closeButton.Enabled = true;
        copyButton.Visible = true;
        openLogButton.Visible = true;
    }

    /// <summary>
    /// The one failure the wizard can undo by itself: this machine already has an owner row and the
    /// password typed here does not belong to it. Starting clean keeps the old database as a backup.
    /// </summary>
    private static bool IsOwnerPasswordMismatch(Exception exception) =>
        exception is OwnerPasswordMismatchException ||
        exception is SetupStepException { InnerException: OwnerPasswordMismatchException };

    private void StartCleanRetry()
    {
        startCleanButton.Visible = false;
        closeButton.Enabled = false;
        copyButton.Visible = false;
        openLogButton.Visible = false;
        output.AppendText(Environment.NewLine + "---- إعادة المحاولة ببداية جديدة ----" + Environment.NewLine);
        headline.Text = "جاري إعادة التثبيت…";
        detail.Text = "هننقل قاعدة البيانات القديمة لنسخة احتياطية، وبعدها ننشئ حساب مالك جديد.";
        bar.Style = ProgressBarStyle.Marquee;
        bar.Value = 0;
        ExitCode = 1;
        request = request with { ResetExistingData = true };
        running = true;
        var worker = new Thread(Work)
        {
            IsBackground = true,
            Name = "GameDeskCyberInstallRetry"
        };
        worker.Start();
    }

    private void Post(Action action)
    {
        if (IsDisposed || !IsHandleCreated)
        {
            return;
        }

        try
        {
            BeginInvoke(action);
        }
        catch (ObjectDisposedException)
        {
            // The window closed while the worker was still finishing.
        }
        catch (InvalidOperationException)
        {
            // The handle was already gone.
        }
    }

    private void AppendLine(string line) => Post(() =>
    {
        if (!output.IsDisposed)
        {
            output.AppendText(line + Environment.NewLine);
        }
    });

    private void OpenManager()
    {
        try
        {
            Process.Start(new ProcessStartInfo(Installer.InstalledManagerPath) { UseShellExecute = true });
        }
        catch (Exception ex)
        {
            MessageBox.Show("تعذر فتح المدير: " + ex.Message, "GameDesk Cyber", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }

    private void CopyDetails()
    {
        try
        {
            Clipboard.SetText(output.Text + Environment.NewLine + Environment.NewLine + "Log: " + log.FilePath);
        }
        catch (Exception ex)
        {
            MessageBox.Show("تعذر النسخ: " + ex.Message, "GameDesk Cyber", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }

    private void OpenLogFolder()
    {
        if (string.IsNullOrWhiteSpace(log.FilePath))
        {
            return;
        }

        try
        {
            Process.Start("explorer.exe", $"/select,\"{log.FilePath}\"");
        }
        catch (Exception ex)
        {
            MessageBox.Show("تعذر فتح مجلد السجل: " + ex.Message, "GameDesk Cyber", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }

    private void OnFormClosing(object? sender, FormClosingEventArgs e)
    {
        if (!running)
        {
            return;
        }

        e.Cancel = true;
        MessageBox.Show(
            "التثبيت لسه شغال. استنى لحد ما يخلص، وبعدها اقفل النافذة.",
            "GameDesk Cyber",
            MessageBoxButtons.OK,
            MessageBoxIcon.Information);
    }
}
