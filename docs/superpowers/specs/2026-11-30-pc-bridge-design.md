# PC bridge: the phone as a virtual Xbox pad without Steam

**Date:** 2026-11-30
**Status:** built and verified on hardware (Galaxy S23 → Windows 11). The
bridge found the vendor collection (COL03) and connected the virtual pad
within 0.1 s of starting. During 40 s of play, the phone's own gamepad
registered nothing while the virtual Xbox 360 pad moved every axis through
its full range and pressed buttons and every d-pad direction, and XInput
reported it.

## Why

Most PC games read only Xbox-style (XInput) controllers. The phone is a generic
HID gamepad, and on the user's PC the only thing translating it was Steam Input,
which only applies to games launched from Steam. The user plays GOG games and
launches them from their .exe, so in controller mode those games see nothing.

The phone cannot present itself as an Xbox pad: Windows binds its Xbox driver
by vendor/product ID, and those come from the phone's Bluetooth stack, out of
an app's reach. So a small program on the PC does the translation, using the
ViGEmBus driver (already installed with DS4Windows) to create a virtual Xbox
360 controller.

## Approach

Considered:

1. **Bridge reads the phone's existing gamepad collection.** No phone change,
   but the real gamepad and the virtual one both move, so games that read both
   kinds see two controllers moving at once.
2. **That, plus HidHide to hide the phone's gamepad.** Truly hidden, but
   HidHide's cloak is global, and the user's DualSense is already on its list,
   so it would hide that too. It also needs admin rights, and the config breaks
   when the phone re-pairs.
3. **A private vendor channel plus a heartbeat (chosen).** The phone gets a
   third, vendor-defined HID collection that nothing treats as a controller.
   The bridge sends heartbeats on it. While heartbeats arrive, the phone sends
   its input only on the vendor channel and holds the real gamepad at rest.
   Costs one re-pair (descriptor version 3). The idle phone gamepad is still
   enumerated, so games that read every controller type see a second, idle pad.
   XInput-only games, the target, see only the virtual Xbox pad.

## Protocol (report ID 3, vendor page 0xFF43, usage 0x01)

Defined in `HidDescriptor.kt` (`BRIDGE_*` constants).

- **Input report 3 (phone → PC):** 9 data bytes, byte-identical to the gamepad
  payload. On Windows a read returns 10 bytes: `[0x03, b0..b8]`.

  | byte | meaning |
  |---|---|
  | b0 | left X, 0..255, centre 128, larger = right |
  | b1 | left Y, 0..255, centre 128, **larger = down** |
  | b2 | right X (HID Z) |
  | b3 | right Y (HID Rz), larger = down |
  | b4 | L2 analog (Brake) 0..255 |
  | b5 | R2 analog (Accelerator) 0..255 |
  | b6 | low nibble hat: 0 N, 1 NE, 2 E, 3 SE, 4 S, 5 SW, 6 W, 7 NW, 0xF centred |
  | b7 | bit 0 A, 1 B, 2 unused, 3 X, 4 Y, 5 unused, 6 L1, 7 R1 |
  | b8 | bit 0 L2, 1 R2, 2 Select, 3 Start, 4 Home, 5 L3, 6 R3, 7 padding |

- **Output report 3 (PC → phone):** 1 data byte. On Windows the write is 2
  bytes: `[0x03, 0x01]`. `0x01` = heartbeat. The bridge sends one every
  **500 ms** with `WriteFile` (interrupt channel), falling back to
  `HidD_SetOutputReport`. Android receives it in `onInterruptData`, or in
  `onSetReport` for the fallback, which must then be answered with success.

- **Phone behaviour:** the effective output is KEYBOARD if the user chose
  keyboard; otherwise BRIDGE if a heartbeat arrived within the last
  **1500 ms**; otherwise GAMEPAD. Switching follows the existing rule: put the
  outgoing channel at rest first. On a fresh connection in BRIDGE or KEYBOARD,
  send one rest gamepad report first. Keep-alive and dedup apply per channel.

## Xbox 360 mapping (bridge)

- Thumbs: `v` → `(v − 128) × 32767 / 127`, clamped to −32768..32767. **Y is
  inverted** (HID down-positive, XInput up-positive).
- Triggers: analog byte. If the digital bit is set, use 255 at least.
- D-pad: from the hat; diagonals set two directions; 0xF sets none.
- Buttons: A, B, X, Y, L1 → LeftShoulder, R1 → RightShoulder, Select → Back,
  Start → Start, Home → Guide, L3 → LeftThumb, R3 → RightThumb.

## Bridge app

- `pc-bridge/` in this repo: a .NET 10 WinForms tray app. Single instance,
  no main window.
- **The virtual pad exists only while the phone's vendor collection is open.**
  When reads fail (the phone disconnected), it is removed at once. The bridge
  must never become a phantom pad like DS4Windows' leftover one.
- Tray menu: a status line, **Start with Windows** (off by default; HKCU Run
  key), Exit. The tooltip shows waiting / connected / driver missing.
- HID via P/Invoke (setupapi, hid, kernel32); no HID library dependency. Uses
  ViGEm through the `Nefarius.ViGEm.Client` NuGet package.

## Phone UI

The Connect screen's mode button reads **Sending as: Gamepad (PC bridge)**
while the bridge is active. The re-pair notice fires for version 3 and its
wording becomes version-neutral.

## Known costs

- A host paired before version 3 must be re-paired once.
- Games that read every controller type see the idle phone gamepad as a second
  controller.
- ViGEmBus is archived upstream (it still works, and DS4Windows depends on it).
