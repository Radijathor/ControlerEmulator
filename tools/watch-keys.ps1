<#
    Watches keystrokes system-wide for a few seconds and reports which device
    each one came from, so keyboard mode can be verified without guessing.

    GetAsyncKeyState cannot tell the phone from the real keyboard on the desk.
    Raw Input can: every event carries a handle to its source device, whose
    name includes the vendor/product. The phone's is VID&00010075 (Samsung over
    the Bluetooth SIG vendor space) with PID&0100.

    Listens in the background (RIDEV_INPUTSINK), so it does not need focus and
    does not swallow the keys: whatever window has focus still receives them.
#>

param([int] $Seconds = 15)

$ErrorActionPreference = 'Stop'

Add-Type -ReferencedAssemblies System.Windows.Forms -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Forms;

public class RawKeyWatcher : NativeWindow, IDisposable {
    [StructLayout(LayoutKind.Sequential)]
    struct RAWINPUTDEVICE { public ushort usUsagePage, usUsage; public uint dwFlags; public IntPtr hwndTarget; }
    [StructLayout(LayoutKind.Sequential)]
    struct RAWINPUTHEADER { public uint dwType, dwSize; public IntPtr hDevice, wParam; }
    [StructLayout(LayoutKind.Sequential)]
    struct RAWKEYBOARD { public ushort MakeCode, Flags, Reserved, VKey; public uint Message, ExtraInformation; }

    [DllImport("user32.dll", SetLastError=true)]
    static extern bool RegisterRawInputDevices(RAWINPUTDEVICE[] devices, uint count, uint size);
    [DllImport("user32.dll")]
    static extern uint GetRawInputData(IntPtr hRawInput, uint command, IntPtr data, ref uint size, uint headerSize);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)]
    static extern uint GetRawInputDeviceInfo(IntPtr device, uint command, StringBuilder data, ref uint size);

    const int WM_INPUT = 0x00FF;
    const uint RID_INPUT = 0x10000003;
    const uint RIDI_DEVICENAME = 0x20000007;
    const uint RIDEV_INPUTSINK = 0x00000100;
    const uint RIDEV_REMOVE = 0x00000001;
    const uint RIM_TYPEKEYBOARD = 1;

    public readonly List<string> Events = new List<string>();
    readonly Dictionary<IntPtr, string> names = new Dictionary<IntPtr, string>();
    readonly DateTime start = DateTime.Now;

    public RawKeyWatcher() {
        CreateHandle(new CreateParams());
        Register(RIDEV_INPUTSINK, Handle);
    }

    void Register(uint flags, IntPtr target) {
        var d = new RAWINPUTDEVICE[1];
        d[0].usUsagePage = 0x01; // Generic Desktop
        d[0].usUsage = 0x06;     // Keyboard
        d[0].dwFlags = flags;
        d[0].hwndTarget = target;
        if (!RegisterRawInputDevices(d, 1, (uint)Marshal.SizeOf(typeof(RAWINPUTDEVICE))))
            throw new Exception("RegisterRawInputDevices failed: " + Marshal.GetLastWin32Error());
    }

    string NameOf(IntPtr device) {
        string n;
        if (names.TryGetValue(device, out n)) return n;
        uint size = 0;
        GetRawInputDeviceInfo(device, RIDI_DEVICENAME, null, ref size);
        var sb = new StringBuilder((int)size + 1);
        GetRawInputDeviceInfo(device, RIDI_DEVICENAME, sb, ref size);
        n = device == IntPtr.Zero ? "(synthesised)" : sb.ToString();
        names[device] = n;
        return n;
    }

    protected override void WndProc(ref Message m) {
        if (m.Msg == WM_INPUT) {
            uint headerSize = (uint)Marshal.SizeOf(typeof(RAWINPUTHEADER));
            uint size = 0;
            GetRawInputData(m.LParam, RID_INPUT, IntPtr.Zero, ref size, headerSize);
            IntPtr buf = Marshal.AllocHGlobal((int)size);
            try {
                if (GetRawInputData(m.LParam, RID_INPUT, buf, ref size, headerSize) == size) {
                    var hdr = (RAWINPUTHEADER)Marshal.PtrToStructure(buf, typeof(RAWINPUTHEADER));
                    if (hdr.dwType == RIM_TYPEKEYBOARD) {
                        var kb = (RAWKEYBOARD)Marshal.PtrToStructure(IntPtr.Add(buf, (int)headerSize), typeof(RAWKEYBOARD));
                        bool up = (kb.Flags & 1) != 0;
                        Events.Add(String.Format("{0:0}\t{1}\t{2}\t{3}",
                            (DateTime.Now - start).TotalMilliseconds, up ? "up" : "down", kb.VKey, NameOf(hdr.hDevice)));
                    }
                }
            } finally {
                Marshal.FreeHGlobal(buf);
            }
        }
        base.WndProc(ref m);
    }

    public void Dispose() {
        try { Register(RIDEV_REMOVE, IntPtr.Zero); } catch { }
        DestroyHandle();
    }
}
"@

# Names for the virtual-key codes keyboard mode's defaults produce, so the
# report reads as keys rather than numbers.
$vkNames = @{
    0x08='Backspace'; 0x09='Tab'; 0x0D='Enter'; 0x10='Shift'; 0x11='Ctrl'; 0x12='Alt'
    0x1B='Esc'; 0x20='Space'; 0x25='Left'; 0x26='Up'; 0x27='Right'; 0x28='Down'
    0xA0='LShift'; 0xA1='RShift'; 0xA2='LCtrl'; 0xA3='RCtrl'; 0xA4='LAlt'; 0xA5='RAlt'
}
function Get-VkName([int]$vk) {
    if ($vkNames.ContainsKey($vk)) { return $vkNames[$vk] }
    if (($vk -ge 0x30 -and $vk -le 0x39) -or ($vk -ge 0x41 -and $vk -le 0x5A)) { return [string][char]$vk }
    if ($vk -ge 0x70 -and $vk -le 0x7B) { return "F$($vk - 0x6F)" }
    return ('0x{0:X2}' -f $vk)
}

$w = New-Object RawKeyWatcher
Write-Host ("t0 " + (Get-Date).ToString("HH:mm:ss.fff"))
Write-Host "Listening for $Seconds s..." -ForegroundColor Cyan
$end = (Get-Date).AddSeconds($Seconds)
try {
    while ((Get-Date) -lt $end) {
        [System.Windows.Forms.Application]::DoEvents()
        Start-Sleep -Milliseconds 5
    }
} finally {
    $w.Dispose()
}

$rows = foreach ($e in $w.Events) {
    $f = $e -split "`t"
    [pscustomobject]@{
        Ms     = [int]$f[0]
        Dir    = $f[1]
        Key    = Get-VkName ([int]$f[2])
        Source = if ($f[3] -match 'VID&00010075.*PID&0100|VID&00010075_PID&0100') { 'PHONE' } else { 'other' }
        Device = $f[3]
    }
}

if (-not $rows) {
    Write-Host "No keystrokes at all." -ForegroundColor Yellow
    exit 0
}

# Collapse key repeat: report each press with how long it was held.
Write-Host ""
Write-Host "--- presses ---" -ForegroundColor Cyan
$down = @{}
foreach ($r in $rows) {
    $id = "$($r.Source)|$($r.Key)"
    if ($r.Dir -eq 'down') {
        if (-not $down.ContainsKey($id)) { $down[$id] = @{ At = $r.Ms; Repeats = 0 } } else { $down[$id].Repeats++ }
    } elseif ($down.ContainsKey($id)) {
        $d = $down[$id]
        "{0,-6} {1,-8} down at {4,5} ms, held {2,5} ms ({3} repeats)" -f $r.Source, $r.Key, ($r.Ms - $d.At), $d.Repeats, $d.At
        $down.Remove($id)
    }
}
foreach ($id in $down.Keys) { "{0}  still held at the end" -f $id }

Write-Host ""
Write-Host "--- devices seen ---" -ForegroundColor Cyan
$rows | Group-Object Source, Device | ForEach-Object { "{0,4} events  {1}" -f $_.Count, $_.Name }
