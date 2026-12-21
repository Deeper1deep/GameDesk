namespace GameDesk.Cyber.Setup;

/// <summary>
/// The wizard. It never closes on its own: the install button only closes it after the values
/// pass validation, and the install itself then runs in <see cref="InstallProgressForm"/>.
/// </summary>
internal sealed class SetupForm : Form
{
    private readonly TextBox host = new() { Text = Environment.MachineName, Width = 260 };
    private readonly TextBox code = new() { MaxLength = 6, Width = 100 };
    private readonly TextBox device = new() { Text = Environment.MachineName, Width = 260 };
    private readonly TextBox ownerUser = new() { Text = "owner", Width = 260 };
    private readonly TextBox ownerDisplay = new() { Text = "Shop Owner", Width = 260 };
    private readonly TextBox ownerPassword = new() { Width = 260, UseSystemPasswordChar = true };
    private readonly NumericUpDown port = new() { Minimum = 1024, Maximum = 65535, Value = 5180, Width = 100 };
    private readonly CheckBox startClean = new()
    {
        Text = "ابدأ من جديد (امسح بيانات المحل القديمة بعد أخذ نسخة احتياطية)",
        AutoSize = true,
        MaximumSize = new Size(440, 60)
    };
    private readonly Label error = new()
    {
        AutoSize = false,
        Height = 44,
        Width = 420,
        ForeColor = Color.Firebrick,
        TextAlign = ContentAlignment.MiddleRight
    };

    public SetupForm()
    {
        Text = "تثبيت GameDesk Cyber";
        RightToLeft = RightToLeft.Yes;
        RightToLeftLayout = true;
        Width = 540;
        Height = 600;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        MinimizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;

        var layout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            Padding = new Padding(18),
            ColumnCount = 2,
            RowCount = 11
        };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 155));
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        AddRow(layout, 0, "اسم سيرفر المحل:", host);
        AddRow(layout, 1, "منفذ HTTPS:", port);
        AddRow(layout, 2, "كود ربط الجهاز:", code);
        AddRow(layout, 3, "اسم الجهاز:", device);
        AddRow(layout, 4, "اسم دخول المالك:", ownerUser);
        AddRow(layout, 5, "اسم المالك:", ownerDisplay);
        AddRow(layout, 6, "كلمة مرور المالك:", ownerPassword);

        var note = new Label
        {
            Text = $"اترك كود الربط فاضي للتثبيت الأول. كلمة المرور لازم {InstallRequest.MinimumPasswordLength} حرف على الأقل.",
            AutoSize = true,
            MaximumSize = new Size(440, 60)
        };
        layout.Controls.Add(note, 0, 7);
        layout.SetColumnSpan(note, 2);

        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 52));
        layout.Controls.Add(startClean, 0, 8);
        layout.SetColumnSpan(startClean, 2);

        layout.Controls.Add(error, 0, 9);
        layout.SetColumnSpan(error, 2);

        var buttons = new FlowLayoutPanel { FlowDirection = FlowDirection.RightToLeft, Dock = DockStyle.Fill };
        var install = new Button { Text = "تثبيت", AutoSize = true };
        var cancel = new Button { Text = "إلغاء", AutoSize = true, DialogResult = DialogResult.Cancel };
        install.Click += InstallClicked;
        buttons.Controls.Add(install);
        buttons.Controls.Add(cancel);
        layout.Controls.Add(buttons, 0, 10);
        layout.SetColumnSpan(buttons, 2);

        Controls.Add(layout);
        AcceptButton = install;
        CancelButton = cancel;
    }

    public InstallRequest Request => new(
        host.Text.Trim(),
        (int)port.Value,
        code.Text.Trim(),
        device.Text.Trim(),
        ownerUser.Text.Trim(),
        ownerDisplay.Text.Trim(),
        ownerPassword.Text,
        startClean.Checked);

    private void InstallClicked(object? sender, EventArgs e)
    {
        try
        {
            Request.Validate();
        }
        catch (InvalidOperationException ex)
        {
            error.Text = ex.Message;
            return;
        }

        error.Text = string.Empty;
        DialogResult = DialogResult.OK;
        Close();
    }

    private static void AddRow(TableLayoutPanel panel, int row, string label, Control control)
    {
        panel.RowStyles.Add(new RowStyle(SizeType.Absolute, 38));
        panel.Controls.Add(
            new Label { Text = label, AutoSize = true, Anchor = AnchorStyles.Right },
            0,
            row);
        control.Anchor = AnchorStyles.Right;
        panel.Controls.Add(control, 1, row);
    }
}
