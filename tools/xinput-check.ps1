<#
    Reads an XInput (Xbox) controller slot for a few seconds and reports, per
    control, what moved: stick directions with their extremes, trigger peaks,
    every named button that went down, and each d-pad direction seen.

    -Rumble sends a 1 s rumble to the slot first (both motors at the given
    strength), then stops it - for checking that rumble reaches the phone.

    Usage:
      powershell -ExecutionPolicy Bypass -File tools\xinput-check.ps1 -Seconds 20
      powershell -ExecutionPolicy Bypass -File tools\xinput-check.ps1 -Rumble 0.8
#>

param(
    [int] $Seconds = 15,
    [int] $Slot = -1,          # -1 = first connected slot
    [double] $Rumble = 0       # 0..1; > 0 sends a rumble burst instead of sampling
)

$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @"
using System; using System.Runtime.InteropServices;
public static class XIC {
  [StructLayout(LayoutKind.Sequential)] public struct GP { public ushort wButtons; public byte LT, RT; public short LX, LY, RX, RY; }
  [StructLayout(LayoutKind.Sequential)] public struct ST { public uint Packet; public GP Gamepad; }
  [StructLayout(LayoutKind.Sequential)] public struct VIB { public ushort Left, Right; }
  [DllImport("xinput1_4.dll")] public static extern int XInputGetState(int i, ref ST s);
  [DllImport("xinput1_4.dll")] public static extern int XInputSetState(int i, ref VIB v);
}
"@

if ($Slot -lt 0) {
    for ($i = 0; $i -lt 4; $i++) { $s = New-Object XIC+ST; if ([XIC]::XInputGetState($i, [ref]$s) -eq 0) { $Slot = $i; break } }
}
if ($Slot -lt 0) { Write-Host "No XInput controller connected." -ForegroundColor Red; exit 1 }
Write-Host "XInput slot $Slot" -ForegroundColor Cyan

if ($Rumble -gt 0) {
    $v = New-Object XIC+VIB
    $v.Left = [uint16]([math]::Min(1.0, $Rumble) * 65535); $v.Right = $v.Left
    $r = [XIC]::XInputSetState($Slot, [ref]$v)
    Write-Host "rumble on (result $r)"
    Start-Sleep -Milliseconds 1000
    $v.Left = 0; $v.Right = 0
    $r = [XIC]::XInputSetState($Slot, [ref]$v)
    Write-Host "rumble off (result $r)"
    exit 0
}

$names = [ordered]@{
    0x0001 = 'DpadUp'; 0x0002 = 'DpadDown'; 0x0004 = 'DpadLeft'; 0x0008 = 'DpadRight'
    0x0010 = 'Menu(Start)'; 0x0020 = 'View(Back)'; 0x0040 = 'LS'; 0x0080 = 'RS'
    0x0100 = 'LB'; 0x0200 = 'RB'; 0x0400 = 'Xbox(Guide)'
    0x1000 = 'A'; 0x2000 = 'B'; 0x4000 = 'X'; 0x8000 = 'Y'
}
$seenButtons = @{}
$dpadCombos = @{}
$ext = @{ LXmin = 0; LXmax = 0; LYmin = 0; LYmax = 0; RXmin = 0; RXmax = 0; RYmin = 0; RYmax = 0; LT = 0; RT = 0 }
$samples = 0

Write-Host "Sampling for $Seconds s..." -ForegroundColor Cyan
$end = (Get-Date).AddSeconds($Seconds)
while ((Get-Date) -lt $end) {
    $s = New-Object XIC+ST
    if ([XIC]::XInputGetState($Slot, [ref]$s) -eq 0) {
        $samples++
        $g = $s.Gamepad
        # GetEnumerator, not $names[$k]: an [ordered] dictionary treats an integer
        # subscript as a position, so button codes like 0x1000 would index past the end.
        foreach ($e in $names.GetEnumerator()) { if ($g.wButtons -band $e.Key) { $seenButtons[$e.Value] = $true } }
        $d = @(); if ($g.wButtons -band 1) { $d += 'Up' }; if ($g.wButtons -band 2) { $d += 'Down' }; if ($g.wButtons -band 4) { $d += 'Left' }; if ($g.wButtons -band 8) { $d += 'Right' }
        if ($d.Count) { $dpadCombos[($d -join '+')] = $true }
        foreach ($p in @(@('LX', $g.LX), @('LY', $g.LY), @('RX', $g.RX), @('RY', $g.RY))) {
            if ($p[1] -lt $ext["$($p[0])min"]) { $ext["$($p[0])min"] = $p[1] }
            if ($p[1] -gt $ext["$($p[0])max"]) { $ext["$($p[0])max"] = $p[1] }
        }
        if ($g.LT -gt $ext.LT) { $ext.LT = $g.LT }
        if ($g.RT -gt $ext.RT) { $ext.RT = $g.RT }
    }
    Start-Sleep -Milliseconds 8
}

Write-Host ""
"samples: $samples"
"left stick   X {0,6} .. {1,-6}   Y {2,6} .. {3,-6}   (XInput: +Y is UP)" -f $ext.LXmin, $ext.LXmax, $ext.LYmin, $ext.LYmax
"right stick  X {0,6} .. {1,-6}   Y {2,6} .. {3,-6}" -f $ext.RXmin, $ext.RXmax, $ext.RYmin, $ext.RYmax
"triggers     LT peak {0}   RT peak {1}   (0..255)" -f $ext.LT, $ext.RT
"buttons      " + $(if ($seenButtons.Count) { ($names.Values | Where-Object { $seenButtons[$_] -and $_ -notlike 'Dpad*' }) -join ', ' } else { 'none' })
"d-pad        " + $(if ($dpadCombos.Count) { ($dpadCombos.Keys | Sort-Object) -join ', ' } else { 'none' })
