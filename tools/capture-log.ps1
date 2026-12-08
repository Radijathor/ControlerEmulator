<#
    Captures what the phone's Bluetooth stack does during a pairing attempt.

    Run this BEFORE you start pairing, leave it running while you do it, then
    press Ctrl+C. It writes the full log to a file and shows only the lines
    that matter on screen, so you can watch it as it happens.

    Needs: phone on USB, Developer options on, USB debugging on, and "Allow
    USB debugging?" accepted on the phone.
#>

[CmdletBinding()]
param(
    # Where to put the capture. Defaults to a timestamped file next to this script.
    [string] $OutFile,

    # Grab what is already in the phone's log buffer and exit, instead of
    # recording live. Use this when the attempt has already failed: Android
    # keeps a ring buffer, so the evidence is usually still there.
    [switch] $Now
)

$ErrorActionPreference = 'Stop'

# --- find adb ---------------------------------------------------------------

function Find-Adb {
    $onPath = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }

    $candidates = @(
        (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
        (Join-Path $env:ProgramFiles 'Android\Android Studio\platform-tools\adb.exe'),
        'C:\Android\Sdk\platform-tools\adb.exe'
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return $c }
    }
    return $null
}

$adb = Find-Adb
if (-not $adb) {
    Write-Host "Could not find adb.exe." -ForegroundColor Red
    Write-Host "Install it with Android Studio's SDK Platform-Tools, or put adb.exe on PATH."
    exit 1
}
Write-Host "adb: $adb" -ForegroundColor DarkGray

# --- make sure exactly one phone is attached --------------------------------

$devices = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\S' }
$ready = @($devices | Where-Object { $_ -match '\sdevice$' })

if ($ready.Count -eq 0) {
    Write-Host ""
    Write-Host "No phone is reachable over adb." -ForegroundColor Red
    Write-Host ""
    if ($devices | Where-Object { $_ -match 'unauthorized' }) {
        Write-Host "The phone is plugged in but has not been authorised."
        Write-Host "Unlock it and tap Allow on the 'Allow USB debugging?' prompt, then run this again."
    } else {
        Write-Host "On the phone:"
        Write-Host "  1. Settings - About phone - Software information - tap 'Build number' seven times."
        Write-Host "  2. Settings - Developer options - turn on 'USB debugging'."
        Write-Host "  3. Plug it in with a cable that carries data, and accept the prompt."
    }
    exit 1
}
if ($ready.Count -gt 1) {
    Write-Host "More than one device is attached. Unplug the others, or set ANDROID_SERIAL." -ForegroundColor Red
    $ready | ForEach-Object { Write-Host "  $_" }
    exit 1
}

# --- where the capture goes -------------------------------------------------

if (-not $OutFile) {
    $stamp = Get-Date -Format 'yyyy-MM-dd-HHmmss'
    $OutFile = Join-Path $PSScriptRoot "bt-capture-$stamp.log"
}
$dir = Split-Path -Parent $OutFile
if ($dir -and -not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir | Out-Null }

# --- header: the state of things before anything happens --------------------

Write-Host "Collecting a before-picture..." -ForegroundColor DarkGray

$header = New-Object System.Text.StringBuilder
[void]$header.AppendLine("=== capture started $(Get-Date -Format 'u') ===")
[void]$header.AppendLine("")
[void]$header.AppendLine("--- device ---")
[void]$header.AppendLine((& $adb shell getprop ro.product.manufacturer) + " " + (& $adb shell getprop ro.product.model))
[void]$header.AppendLine("Android " + (& $adb shell getprop ro.build.version.release) + "  API " + (& $adb shell getprop ro.build.version.sdk))
[void]$header.AppendLine("")
[void]$header.AppendLine("--- is the HID Device profile present at all? ---")
$hidProfile = & $adb shell "dumpsys package com.android.bluetooth 2>/dev/null | grep -i hiddevice"
if ($hidProfile) {
    [void]$header.AppendLine($hidProfile -join "`n")
} else {
    [void]$header.AppendLine("(nothing matched 'hiddevice' - this is the single most important line in the file)")
}
[void]$header.AppendLine("")
[void]$header.AppendLine("--- bonded devices and profile state ---")
$btState = & $adb shell "dumpsys bluetooth_manager 2>/dev/null"
[void]$header.AppendLine(($btState -join "`n"))
[void]$header.AppendLine("")
[void]$header.AppendLine("=== live log follows ===")

[System.IO.File]::WriteAllText($OutFile, $header.ToString(), [System.Text.Encoding]::UTF8)

if ($hidProfile) {
    Write-Host "HID Device profile: found" -ForegroundColor Green
} else {
    Write-Host "HID Device profile: NOT found - the phone may not support this at all" -ForegroundColor Yellow
}

# --- either dump what already happened, or record what is about to ----------

# Tag-ish matches only. Matching on "hid" alone drowns the useful lines in
# Samsung's UI logging (hiddenApi, HIDE_OVERLAY, StatusBarIconView and friends),
# which is how the first version of this script was useless in practice.
$interesting = 'BluetoothHidTransport|HidService|BTIF_HD|btif_hd|btif_hh|HidDeviceService|' +
               'hidd_conn|hidh_conn|bta_hd|BTA_Hd|BondStateMachine|BluetoothAdapter|' +
               'AndroidRuntime|FATAL'

$noise = 'AppIconSolution|StatusBarIconView|ExpandableNotifRow|SurfaceControlRegistry|' +
         'hiddenApi|HIDE_OVERLAY|MdnieScenario|SGM:GameManager'

if ($Now) {
    Write-Host "Dumping the phone's existing log buffer..." -ForegroundColor DarkGray
    $dump = & $adb logcat -d -v threadtime
    [System.IO.File]::AppendAllLines($OutFile, [string[]]$dump, [System.Text.Encoding]::UTF8)

    $hits = @($dump | Where-Object { $_ -match $interesting -and $_ -notmatch $noise })
    foreach ($line in $hits) { Write-Host $line }

    Write-Host ""
    Write-Host "$($dump.Count) lines captured, $($hits.Count) of them relevant." -ForegroundColor DarkGray
    Write-Host "Saved to $OutFile" -ForegroundColor Green
    exit 0
}

& $adb logcat -c 2>$null

Write-Host ""
Write-Host "Recording to:" -ForegroundColor Cyan
Write-Host "  $OutFile"
Write-Host ""
Write-Host "Now, in this order:" -ForegroundColor Cyan
Write-Host "  1. On the PC, remove the phone from Bluetooth settings."
Write-Host "  2. On the phone, open the app and wait for 'Ready to pair'."
Write-Host "  3. Tap 'Make this phone discoverable'."
Write-Host "  4. On the PC, Add device - Bluetooth - pick the phone."
Write-Host "  5. Back in the app, tap the PC in the 'Paired devices' list."
Write-Host ""
Write-Host "Press Ctrl+C when you are done." -ForegroundColor Cyan
Write-Host ""

$writer = New-Object System.IO.StreamWriter($OutFile, $true, [System.Text.Encoding]::UTF8)
$writer.AutoFlush = $true
try {
    & $adb logcat -v threadtime | ForEach-Object {
        $writer.WriteLine($_)
        if ($_ -match $interesting -and $_ -notmatch $noise) { Write-Host $_ }
    }
} finally {
    $writer.Close()
    Write-Host ""
    Write-Host "Saved to $OutFile" -ForegroundColor Green
}
