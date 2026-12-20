using System.Windows;
using System.Windows.Input;
using System.Windows.Media;

namespace GameDesk.Cyber.Manager.Presentation;

public partial class ConfirmDialog : Window
{
    private MessageBoxResult _primary = MessageBoxResult.OK;
    private MessageBoxResult _secondary = MessageBoxResult.Cancel;
    private MessageBoxResult _tertiary = MessageBoxResult.Cancel;
    private MessageBoxResult _dismiss = MessageBoxResult.Cancel;

    public ConfirmDialog(string message, string caption, MessageBoxButton buttons, MessageBoxImage image)
    {
        InitializeComponent();
        Title = caption;
        TitleText.Text = caption;
        MessageText.Text = message;

        switch (buttons)
        {
            case MessageBoxButton.YesNo:
                Configure("نعم، متابعة", MessageBoxResult.Yes, "إلغاء", MessageBoxResult.No, null, MessageBoxResult.No);
                break;
            case MessageBoxButton.YesNoCancel:
                Configure("نعم", MessageBoxResult.Yes, "لا", MessageBoxResult.No, "إلغاء", MessageBoxResult.Cancel);
                break;
            case MessageBoxButton.OKCancel:
                Configure("موافق", MessageBoxResult.OK, "إلغاء", MessageBoxResult.Cancel, null, MessageBoxResult.Cancel);
                break;
            default:
                Configure("موافق", MessageBoxResult.OK, null, MessageBoxResult.OK, null, MessageBoxResult.OK);
                break;
        }

        ApplyTone(image);
    }

    public MessageBoxResult Result { get; private set; } = MessageBoxResult.None;

    private void Configure(
        string primaryText, MessageBoxResult primary,
        string? secondaryText, MessageBoxResult secondary,
        string? tertiaryText, MessageBoxResult tertiary)
    {
        PrimaryButton.Content = primaryText;
        _primary = primary;

        SecondaryButton.Content = secondaryText;
        SecondaryButton.Visibility = secondaryText is null ? Visibility.Collapsed : Visibility.Visible;
        _secondary = secondary;

        TertiaryButton.Content = tertiaryText;
        TertiaryButton.Visibility = tertiaryText is null ? Visibility.Collapsed : Visibility.Visible;
        _tertiary = tertiary;

        _dismiss = secondaryText is null ? primary : secondary;
        if (tertiaryText is not null)
            _dismiss = tertiary;
    }

    private void ApplyTone(MessageBoxImage image)
    {
        var tone = image switch
        {
            MessageBoxImage.Warning => (Fill: "WarningBrush", Chip: "WarningSubtleBrush", Icon: "IconWarning"),
            MessageBoxImage.Error => (Fill: "DangerBrush", Chip: "DangerSubtleBrush", Icon: "IconError"),
            _ => (Fill: "InfoBrush", Chip: "InfoSubtleBrush", Icon: "IconInfo")
        };

        IconPath.Fill = (Brush)FindResource(tone.Fill);
        IconChip.Background = (Brush)FindResource(tone.Chip);
        IconPath.Data = (Geometry)FindResource(tone.Icon);
    }

    private void Finish(MessageBoxResult result)
    {
        Result = result;
        DialogResult = result is MessageBoxResult.Yes or MessageBoxResult.OK;
    }

    private void PrimaryButton_Click(object sender, RoutedEventArgs e) => Finish(_primary);

    private void SecondaryButton_Click(object sender, RoutedEventArgs e) => Finish(_secondary);

    private void TertiaryButton_Click(object sender, RoutedEventArgs e) => Finish(_tertiary);

    private void Window_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Escape)
            Finish(_dismiss);
    }

    private void Header_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ButtonState == MouseButtonState.Pressed && e.OriginalSource is not System.Windows.Controls.Primitives.ButtonBase)
        {
            try { DragMove(); } catch (InvalidOperationException) { /* ignored: mouse released mid-drag */ }
        }
    }
}

/// <summary>Drop-in replacement for <see cref="MessageBox"/> that uses the Manager's dark dialog.</summary>
public static class GdMessageBox
{
    public static MessageBoxResult Show(
        Window? owner,
        string message,
        string caption,
        MessageBoxButton buttons = MessageBoxButton.OK,
        MessageBoxImage image = MessageBoxImage.None)
    {
        var dialog = new ConfirmDialog(message, caption, buttons, image);
        if (owner is { IsLoaded: true })
            dialog.Owner = owner;
        else
            dialog.WindowStartupLocation = WindowStartupLocation.CenterScreen;
        dialog.ShowDialog();
        return dialog.Result == MessageBoxResult.None
            ? (buttons is MessageBoxButton.YesNo or MessageBoxButton.YesNoCancel ? MessageBoxResult.No : MessageBoxResult.Cancel)
            : dialog.Result;
    }
}
