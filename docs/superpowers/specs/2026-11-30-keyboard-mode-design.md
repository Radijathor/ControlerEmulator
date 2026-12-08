# Keyboard mode

**Date:** 2026-11-30
**Status:** built and verified on hardware (Galaxy S23 → Windows 11)

## Why

Some PC games read only the keyboard, and the route around that — Steam Input
synthesising keystrokes from a gamepad — is four layers deep and broke in
several places during the first real test. Every Bluetooth host accepts a
keyboard, and no game can decline keyboard input the way games decline
controllers. So the phone should be able to *be* a keyboard.

## Goals

- Any pad input can send a key, with a per-input binding the user edits on the phone.
- Switching between gamepad and keyboard output is instant: no re-pairing.
- Holding a direction holds the key, so the host's own key repeat handles movement.

## Non-goals

- Mouse output from the right stick. Plausible later; a separate collection.
- Per-game or per-layout key maps. One global map for now.
- Text entry. This is for games, not typing.

## Approach

Considered:

1. **Composite descriptor (chosen).** The device always presents a gamepad
   (report ID 1, unchanged) and a keyboard (report ID 2). The mode only picks
   which one carries input; the other is held at rest.
2. **Swap the descriptor per mode.** Simpler reports, but hosts cache the
   descriptor at pairing time, so every mode switch would need a re-pair.
3. **Steam Input keyboard templates.** No code, but PC-only, Steam-launched
   only, and fragile in practice.

Composite costs exactly one re-pair per host, once, when this version first
installs. The app tracks a descriptor version and tells the user when a host
paired against an older one.

## Decisions [my call]

- **Report 2 is the standard 8-byte keyboard layout:** modifier bits, a
  reserved byte, six key slots. Usage range 0x00–0x65, which covers letters,
  digits, punctuation, F1–F12, navigation, arrows and the keypad. No LED output
  report, so the host never sends Caps/Num Lock state to answer.
- **SDP subclass becomes keyboard + gamepad** (0x40 | 0x08), which is what the
  device now is. Unverified whether any host cares.
- **Thresholds with hysteresis:** a stick direction or trigger presses its key
  at 0.5 and releases below 0.35. Axes are independent, so diagonals hold two
  keys.
- **More than six keys:** the first six in `PadInput` declaration order win,
  movement first. Modifiers are bits, not slots, and are never dropped.
- **Defaults:** left stick WASD, d-pad arrows, A Space, B Esc, X E, Y R, L1 Q,
  R1 F, L2 Left Ctrl, R2 Left Shift, Start Enter, Select Tab, L3 C, R3 V.
  Right stick and Home unbound.
- **Mode switch puts the outgoing device at rest first.** And on connecting in
  keyboard mode, one centred gamepad report goes out before anything else: a
  host that has never received a gamepad report assumes all zeros, which in
  this descriptor means both sticks pinned up-left and the hat held north.
- **Mode lives on the Connect screen and in Settings;** bindings get their own
  screen. Settings owns the stored value, as with stick modes.

## Verified

- After re-pairing, Windows enumerates two children of the phone's HID
  service: `…&COL01` HID-compliant game controller and `…&COL02` HID Keyboard
  Device. Before re-pairing it still showed only the gamepad, confirming the
  cached-descriptor cost.
- `tools/watch-keys.ps1` (Raw Input, attributes each keystroke to its source
  device) recorded A → Space, B → Esc, X → E, Y → R, d-pad up → Up, and the left
  stick held up → W with Windows' own key repeat (24 repeats over 1.3 s), all
  from the `COL02` device.

## Found while verifying: idle links drop into sniff

The sender originally went silent whenever input did not change. The phone's
Bluetooth stack then parks the link in sniff mode, and the first report after
a pause waits for the link to wake: measured **691 ms** late after 6 s idle,
with its release in the same burst, so a held press arrived as a 1 ms tap.
The phone's own log shows the sniff → active switch taking 626 ms.

Fix: a keep-alive that re-sends the current report while the pad is on
screen. Every 200 ms was not enough (186 ms late; the stack re-enters sniff
between reports). Every 20 ms brought the first press to 20 ms, the same as
any other press. This affects gamepad mode equally, so it lives in the shared
sender.

## Known costs

- Hosts paired before this version must be re-paired once to see the keyboard.
- An Android receiver that sees a hardware keyboard may hide its on-screen
  keyboard by default. Android has a setting to keep it shown. Not addressed.
