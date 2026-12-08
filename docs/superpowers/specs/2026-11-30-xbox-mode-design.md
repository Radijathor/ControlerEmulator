# Xbox mode: the phone as a Bluetooth LE Xbox Wireless Controller

**Date:** 2026-11-30
**Status:** built and verified on hardware (Galaxy S23, Android 17 → Windows 11)

## Verified 2026-11-30

The pad was driven over adb, and the PC was read through XInput
(`tools/xinput-check.ps1`):

- **Reconnect:** switching the phone to Xbox mode, Windows reconnected to the
  bond the spike created, with no re-pairing (same GATT layout).
- **Buttons:** A, B, X, Y, LB, RB, View, Menu, LS and RS (from tapping each
  stick) all arrived. Home/Xbox was not driven: Windows opens Game Bar on it,
  and `XInputGetState` does not report it.
- **Triggers:** LT and RT both reached 255.
- **D-pad:** up, down, left, right and the up+right diagonal.
- **Sticks:** left up → LY +32766; left right → LX +32767; right up → RY
  +32766; right right → RX +32767. No crosstalk to other axes. Up is positive,
  so xinputhid flips HID's down-positive Y as assumed.
- **Rumble:** `XInputSetState` at 0.9 reached the phone as output report
  `0f 00 00 5a 5a ff 00 eb` (bytes 3–4 are the two main motors, 90%). The
  phone vibrated for 1012 ms and stopped on the zero report.

## Typing in Xbox mode (added the same day)

The Report Map became the untouched 283-byte Xbox descriptor plus a 47-byte
keyboard top-level collection (input report 2, the same layout as the classic
keyboard), and the HID service gained a second input Report characteristic,
Report Reference [2,1]. Windows picked it up **without re-pairing** and kept
`xinputhid`, then added a `HID Keyboard Device` (keyboard.inf) beside the XInput
controller. Typing "Hello Xbox" + Enter on the phone arrived on Windows from
`...VID_045e&PID_0b13...&Col02`, and XInput slot 0 stayed live. Typed reports share
the one-notification-in-flight pacing with gamepad reports, so a typed key
delays the gamepad by at most one acknowledgement and never drops it.

Phone setting noticed: Android "touch vibration" was off on the test phone,
which mutes the pad's on-press haptics (shown as `ignored_for_settings`). Game
rumble is unaffected.

Turns the proven spike (`2026-11-30-ble-xbox-spike-results.md`) into a real
controller type, so Windows PCs use their built-in Xbox driver with nothing
installed: no bridge, no ViGEm, no Steam.

## Decisions

- **Controller type is a choice: Xbox (Bluetooth LE) or Generic (classic).**
  Exactly one transport runs at a time, behind the existing `HidTransport`
  seam. Generic is everything built so far: gamepad, keyboard mode and the PC
  bridge channel. The default stays **Generic** for existing installs, and the
  user switches to Xbox once.
- **Xbox mode has no keyboard output and no bridge.** A keyboard collection
  added to the Xbox identity risks xinputhid rejecting the device, and in Xbox
  mode the bridge has nothing to do.
- **The host connects, the phone advertises.** In Bluetooth LE the phone is
  the peripheral, so it cannot dial a host. The Connect screen's "tap your PC"
  list does not apply. Instead the phone advertises while no host is
  connected, and a bonded PC reconnects by itself.
- **Pairing:** pair from the PC (*Add device → Bluetooth*). If the PC already
  has the phone paired classically, remove that pairing first, or Windows will
  not list the LE side. The Connect screen says so.
- **Identity:** `XboxBle` holds the spike's exact values: PnP ID 045E/0B13,
  the 283-byte Xbox Series report map, report 1 input (16 bytes) and report 3
  output (8 bytes). The bit layout of report 1 matches `PadButton`.
- **Rumble:** output report 3 vibrates the phone with the largest of the four
  magnitudes. Zero cancels. A setting turns it off.
- **Battery:** the Battery Service reports the phone's battery, so Windows can
  show it.
- **Sending:** the same sender model as classic. A one-slot mailbox and send on
  change, plus the keep-alive while the pad screen is visible. LE adds one
  rule: **one notification in flight at a time**. Wait for `onNotificationSent`,
  then send the newest state. Sending faster makes the stack report busy and
  drops reports.
- **The spike is deleted** once this lands.

## Connection states (Xbox mode)

`REGISTERING` while the GATT services are being added, then `WAITING_FOR_HOST`
while advertising. It becomes `CONNECTED` once the host has enabled input
notifications, which is the moment reports can flow. When the host
disconnects, the phone goes back to advertising (`WAITING_FOR_HOST`).
`UNSUPPORTED` means the phone has no LE advertiser or peripheral support.

## Verification plan (hardware)

Drive the pad over adb and read the PC through XInput:

- the left and right sticks in four directions, including the sign of up;
- both triggers;
- every button: A, B, X, Y, LB, RB, View, Menu, Xbox, LS, RS;
- all eight d-pad directions.

Then rumble: call `XInputSetState` from the PC and check that the phone's
vibrator fires.
