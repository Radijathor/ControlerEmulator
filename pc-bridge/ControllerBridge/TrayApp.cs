using System.Drawing.Drawing2D;
using System.Drawing.Text;
using Microsoft.Win32;

namespace ControllerBridge;

/// <summary>The tray icon, its menu, and the lifetime of the bridge worker.</summary>
internal sealed class TrayApp : ApplicationContext
{
    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValueName = "ControllerBridge";

    private readonly NotifyIcon _tray;
    private readonly ToolStripMenuItem _statusItem;
    private readonly ToolStripMenuItem _autostartItem;
    private readonly BridgeService _service = new();
    private readonly SynchronizationContext _ui;
    private readonly Dictionary<BridgeStatus, Icon> _icons = new();
    private bool _driverBalloonShown;
    private bool _disposed;

    public TrayApp()
    {
        _ui = SynchronizationContext.Current ?? new WindowsFormsSynchronizationContext();

        _icons[BridgeStatus.Waiting] = MakeIcon(Color.FromArgb(120, 120, 130));
        _icons[BridgeStatus.Connected] = MakeIcon(Color.FromArgb(34, 160, 80));
        _icons[BridgeStatus.DriverMissing] = MakeIcon(Color.FromArgb(200, 60, 50));

        _statusItem = new ToolStripMenuItem { Enabled = false };
        _autostartItem = new ToolStripMenuItem("Start with Windows") { CheckOnClick = false };
        _autostartItem.Click += (_, _) => ToggleAutostart();
        var exitItem = new ToolStripMenuItem("Exit");
        exitItem.Click += (_, _) => ExitThread();

        var menu = new ContextMenuStrip();
        menu.Items.Add(_statusItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add(_autostartItem);
        menu.Items.Add(exitItem);
        menu.Opening += (_, _) => _autostartItem.Checked = IsAutostartEnabled();

        _tray = new NotifyIcon { ContextMenuStrip = menu, Visible = true };
        ApplyStatus(BridgeStatus.Waiting);

        _service.StatusChanged += s => _ui.Post(_ => ApplyStatus(s), null);
        AppDomain.CurrentDomain.ProcessExit += (_, _) => Shutdown();
        _service.Start();
    }

    private static string StatusText(BridgeStatus s) => s switch
    {
        BridgeStatus.Connected => "Controller Bridge — phone connected, Xbox pad active",
        BridgeStatus.DriverMissing => "Controller Bridge — ViGEmBus driver not found",
        _ => "Controller Bridge — waiting for phone",
    };

    private void ApplyStatus(BridgeStatus status)
    {
        if (_disposed) return;
        string text = StatusText(status);
        _tray.Icon = _icons[status];
        _tray.Text = text.Length > 127 ? text[..127] : text; // NotifyIcon limit
        _statusItem.Text = text["Controller Bridge — ".Length..];

        if (status == BridgeStatus.DriverMissing && !_driverBalloonShown)
        {
            _driverBalloonShown = true;
            _tray.ShowBalloonTip(8000, "Controller Bridge",
                "ViGEmBus driver not found. Install it to get the virtual Xbox pad; retrying every 10 seconds.",
                ToolTipIcon.Warning);
        }
    }

    private static bool IsAutostartEnabled()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath);
            return key?.GetValue(RunValueName) is string;
        }
        catch
        {
            return false;
        }
    }

    private void ToggleAutostart()
    {
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKeyPath);
            if (IsAutostartEnabled())
            {
                key.DeleteValue(RunValueName, false);
            }
            else if (Environment.ProcessPath is { } exe)
            {
                key.SetValue(RunValueName, $"\"{exe}\"");
            }
        }
        catch (Exception e)
        {
            Logger.Log($"Autostart toggle failed: {e.Message}");
        }
        _autostartItem.Checked = IsAutostartEnabled();
    }

    private static Icon MakeIcon(Color fill)
    {
        const int size = 32;
        using var bmp = new Bitmap(size, size);
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = TextRenderingHint.AntiAliasGridFit;
            g.Clear(Color.Transparent);

            using var path = RoundedRect(new Rectangle(1, 4, size - 2, size - 8), 8);
            using var brush = new SolidBrush(fill);
            g.FillPath(brush, path);
            using var font = new Font("Segoe UI", 11f, FontStyle.Bold, GraphicsUnit.Pixel);
            using var format = new StringFormat { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center };
            g.DrawString("CE", font, Brushes.White, new RectangleF(0, 3, size, size - 6), format);
        }

        IntPtr hIcon = bmp.GetHicon();
        try
        {
            using var temp = Icon.FromHandle(hIcon);
            return (Icon)temp.Clone(); // own copy, so the native handle can be freed
        }
        finally
        {
            NativeHid.DestroyIcon(hIcon);
        }
    }

    private static GraphicsPath RoundedRect(Rectangle r, int radius)
    {
        int d = radius * 2;
        var p = new GraphicsPath();
        p.AddArc(r.Left, r.Top, d, d, 180, 90);
        p.AddArc(r.Right - d, r.Top, d, d, 270, 90);
        p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
        p.AddArc(r.Left, r.Bottom - d, d, d, 90, 90);
        p.CloseFigure();
        return p;
    }

    private void Shutdown()
    {
        if (_disposed) return;
        _disposed = true;
        _service.Stop();
        _tray.Visible = false;
        _tray.Dispose();
        foreach (var icon in _icons.Values) icon.Dispose();
    }

    protected override void ExitThreadCore()
    {
        Shutdown();
        base.ExitThreadCore();
    }
}
