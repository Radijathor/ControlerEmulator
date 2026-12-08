<#
    Answers one question: does the pad reach ordinary programs, and does
    anything present it as an XInput (Xbox) device?

    joy.cpl proves the HID driver works. It proves nothing about whether a game
    can see the pad, because most games read XInput, which is a closed list a
    generic HID gamepad never joins on its own.

    Reports each device separately - with two sticks attached, aggregated
    numbers are meaningless.

    Run it, then press every button and move both sticks for the whole window.
#>

param([int] $Seconds = 20)

$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class Probe {
    [StructLayout(LayoutKind.Sequential)]
    public struct JOYINFOEX {
        public int dwSize, dwFlags;
        public int dwXpos, dwYpos, dwZpos, dwRpos, dwUpos, dwVpos;
        public int dwButtons, dwButtonNumber, dwPOV, dwReserved1, dwReserved2;
    }
    [DllImport("winmm.dll")] public static extern int joyGetPosEx(int id, ref JOYINFOEX pji);
    [DllImport("winmm.dll")] public static extern int joyGetNumDevs();

    [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Unicode)]
    public struct JOYCAPS {
        public ushort wMid, wPid;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst=32)] public string szPname;
        public uint wXmin, wXmax, wYmin, wYmax, wZmin, wZmax;
        public uint wNumButtons, wPeriodMin, wPeriodMax;
        public uint wRmin, wRmax, wUmin, wUmax, wVmin, wVmax;
        public uint wCaps, wMaxAxes, wNumAxes, wMaxButtons;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst=32)] public string szRegKey;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst=260)] public string szOEMVxD;
    }
    [DllImport("winmm.dll", CharSet=CharSet.Unicode, EntryPoint="joyGetDevCapsW")]
    public static extern int joyGetDevCaps(IntPtr id, ref JOYCAPS caps, int cbjc);

    [StructLayout(LayoutKind.Sequential)]
    public struct XINPUT_GAMEPAD {
        public ushort wButtons;
        public byte bLeftTrigger, bRightTrigger;
        public short sThumbLX, sThumbLY, sThumbRX, sThumbRY;
    }
    [StructLayout(LayoutKind.Sequential)]
    public struct XINPUT_STATE { public uint dwPacketNumber; public XINPUT_GAMEPAD Gamepad; }

    [DllImport("xinput1_4.dll", EntryPoint="XInputGetState")]
    public static extern int XGet14(int idx, ref XINPUT_STATE state);
    [DllImport("xinput9_1_0.dll", EntryPoint="XInputGetState")]
    public static extern int XGet91(int idx, ref XINPUT_STATE state);
}
"@

function Get-XState([int]$i, [ref]$state) {
    try   { return [Probe]::XGet14($i, $state) }
    catch { try { return [Probe]::XGet91($i, $state) } catch { return -1 } }
}

function New-JoyInfo {
    $ji = New-Object Probe+JOYINFOEX
    $ji.dwSize = [Runtime.InteropServices.Marshal]::SizeOf([type][Probe+JOYINFOEX])
    $ji.dwFlags = 0xFF
    return $ji
}

# --- enumerate ---------------------------------------------------------------

$slots = @{}
$maxDevs = [Probe]::joyGetNumDevs()
for ($i = 0; $i -lt [Math]::Min($maxDevs, 16); $i++) {
    $ji = New-JoyInfo
    if ([Probe]::joyGetPosEx($i, [ref]$ji) -ne 0) { continue }

    $caps = New-Object Probe+JOYCAPS
    [void][Probe]::joyGetDevCaps([IntPtr]$i, [ref]$caps, [Runtime.InteropServices.Marshal]::SizeOf([type][Probe+JOYCAPS]))

    $slots[$i] = [pscustomobject]@{
        Slot    = $i
        Name    = $caps.szPname
        Mid     = '0x{0:X4}' -f $caps.wMid
        Pid     = '0x{0:X4}' -f $caps.wPid
        Buttons = $caps.wNumButtons
        Axes    = $caps.wNumAxes
        # Samsung over Bluetooth SIG: this is the phone.
        IsOurs  = ($caps.wMid -eq 0x0075 -and $caps.wPid -eq 0x0100)
        Seen    = 0
        Min     = @{}
        Max     = @{}
        Pov     = @{}
    }
    foreach ($a in 'X','Y','Z','R','U','V') {
        $slots[$i].Min[$a] = [int]::MaxValue
        $slots[$i].Max[$a] = [int]::MinValue
    }
}

Write-Host ""
Write-Host "--- joystick devices ---" -ForegroundColor Cyan
if ($slots.Count -eq 0) { Write-Host "  none" -ForegroundColor Red }
foreach ($s in $slots.Values | Sort-Object Slot) {
    $tag = if ($s.IsOurs) { '  <-- the phone' } else { '' }
    "  slot {0}: {1,-34} mid={2} pid={3}  {4} buttons, {5} axes{6}" -f $s.Slot, $s.Name, $s.Mid, $s.Pid, $s.Buttons, $s.Axes, $tag
}

$xLive = @()
for ($i = 0; $i -lt 4; $i++) {
    $st = New-Object Probe+XINPUT_STATE
    if ((Get-XState $i ([ref]$st)) -eq 0) { $xLive += $i }
}
Write-Host ""
Write-Host "--- XInput slots ---" -ForegroundColor Cyan
if ($xLive.Count -eq 0) { Write-Host "  none" } else { Write-Host ("  occupied: " + ($xLive -join ', ')) }

# --- sample ------------------------------------------------------------------

Write-Host ""
Write-Host "SAMPLING for $Seconds seconds - press every button, move both sticks, pull both triggers." -ForegroundColor Yellow
Write-Host ""

$xBaseline = @{}
$xReacted  = @{}
foreach ($i in $xLive) {
    $st = New-Object Probe+XINPUT_STATE
    if ((Get-XState $i ([ref]$st)) -eq 0) {
        $xBaseline[$i] = "$($st.Gamepad.wButtons)|$($st.Gamepad.sThumbLX)|$($st.Gamepad.sThumbLY)|$($st.Gamepad.sThumbRX)|$($st.Gamepad.bLeftTrigger)|$($st.Gamepad.bRightTrigger)"
        $xReacted[$i] = $false
    }
}

$end = (Get-Date).AddSeconds($Seconds)
while ((Get-Date) -lt $end) {
    foreach ($s in $slots.Values) {
        $ji = New-JoyInfo
        if ([Probe]::joyGetPosEx($s.Slot, [ref]$ji) -ne 0) { continue }
        $s.Seen = $s.Seen -bor $ji.dwButtons
        $vals = @{ X=$ji.dwXpos; Y=$ji.dwYpos; Z=$ji.dwZpos; R=$ji.dwRpos; U=$ji.dwUpos; V=$ji.dwVpos }
        foreach ($a in $vals.Keys) {
            if ($vals[$a] -lt $s.Min[$a]) { $s.Min[$a] = $vals[$a] }
            if ($vals[$a] -gt $s.Max[$a]) { $s.Max[$a] = $vals[$a] }
        }
        if ($ji.dwPOV -ne 65535) { $s.Pov[$ji.dwPOV] = $true }
    }
    foreach ($i in $xLive) {
        $st = New-Object Probe+XINPUT_STATE
        if ((Get-XState $i ([ref]$st)) -ne 0) { continue }
        $sig = "$($st.Gamepad.wButtons)|$($st.Gamepad.sThumbLX)|$($st.Gamepad.sThumbLY)|$($st.Gamepad.sThumbRX)|$($st.Gamepad.bLeftTrigger)|$($st.Gamepad.bRightTrigger)"
        if ($sig -ne $xBaseline[$i]) { $xReacted[$i] = $true }
    }
    Start-Sleep -Milliseconds 20
}

# --- verdict -----------------------------------------------------------------

Write-Host ""
foreach ($s in $slots.Values | Sort-Object Slot) {
    $hdr = "--- slot $($s.Slot): $($s.Name)"
    if ($s.IsOurs) { $hdr += "  [THE PHONE]" }
    Write-Host "$hdr ---" -ForegroundColor Cyan
    if ($s.Seen -eq 0) {
        Write-Host "  no buttons pressed" -ForegroundColor DarkGray
    } else {
        $pressed = @()
        for ($b = 0; $b -lt 32; $b++) { if ($s.Seen -band (1 -shl $b)) { $pressed += ($b + 1) } }
        Write-Host ("  buttons: " + ($pressed -join ', ')) -ForegroundColor Green
    }
    foreach ($a in 'X','Y','Z','R','U','V') {
        if ($s.Max[$a] -lt $s.Min[$a]) { continue }
        $range = $s.Max[$a] - $s.Min[$a]
        if ($range -gt 1000) { "  axis {0}: {1} .. {2}  MOVED" -f $a, $s.Min[$a], $s.Max[$a] }
    }
    if ($s.Pov.Count) { Write-Host ("  hat: " + (($s.Pov.Keys | Sort-Object) -join ', ')) }
    Write-Host ""
}

Write-Host "--- XInput ---" -ForegroundColor Cyan
if ($xLive.Count -eq 0) {
    Write-Host "  Nothing on any slot. A game that reads only XInput cannot see this" -ForegroundColor Yellow
    Write-Host "  pad; it needs a bridge (Steam Input, x360ce)." -ForegroundColor Yellow
} else {
    foreach ($i in $xLive) {
        if ($xReacted[$i]) {
            Write-Host "  slot ${i}: REACTED to your input - the pad is reaching XInput." -ForegroundColor Green
        } else {
            Write-Host "  slot ${i}: present but inert. Something is occupying an Xbox slot" -ForegroundColor Yellow
            Write-Host "           without producing input - a game may bind to this and" -ForegroundColor Yellow
            Write-Host "           ignore the real pad." -ForegroundColor Yellow
        }
    }
}
Write-Host ""
