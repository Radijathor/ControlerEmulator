# Controller Emulator

Turns an Android phone into a Bluetooth gamepad. Pair it with another phone, an
Android TV box, or a PC and it shows up as an ordinary controller — nothing is
installed on the receiving side, and no root or ADB is needed there.

Design and rationale: [`docs/superpowers/specs/2026-11-30-bluetooth-hid-gamepad-design.md`](docs/superpowers/specs/2026-11-30-bluetooth-hid-gamepad-design.md)

## Requirements

- **Controller phone: Android 9 (API 28) or newer.** `BluetoothHidDevice`
  arrived in API 28 and the feature does not exist below it.
- The controller phone must actually ship the Bluetooth HID Device profile. Most
  do; some do not, even on supported Android versions. The app checks at startup
  and tells you plainly if yours cannot.

## Building

Java is not on PATH on this machine, so point `JAVA_HOME` at the JDK bundled
with Android Studio:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat assembleDebug
```

Install onto a connected phone:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat installDebug
```

Run the unit tests (the stick maths, the report encoder and the aspect fitter are
all pure and need no device):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat testDebugUnitTest
```

Toolchain in use: Gradle 8.13, AGP 8.10.1, Kotlin 2.1.21, compileSdk 36,
minSdk 28. Views and XML, not Compose — see the design doc for why.

## Verifying the button and axis mapping

Because `BluetoothHidDeviceAppSdpSettings` has no vendor/product ID field, the
controller's identity cannot be spoofed, so the host applies its own generic HID
gamepad mapping to our report descriptor. What that mapping produces has to be
observed per host, not assumed.

**Windows 11, Galaxy S23, 2026-11-30: fully verified.** Every button arrives as
its own number — A=1, B=2, X=4, Y=5, L1=7, R1=8, L2=9, R2=10, Select=11,
Start=12, Home=13, L3=14, R3=15 — with 3 and 6 dark as intended. Both sticks,
both analog triggers and the hat all register too, so every choice in the
descriptor held. On Windows the check is `joy.cpl` → *HID-compliant game
controller* → Properties → Test.

That is one host. Android receivers, Linux and TV boxes each apply their own
generic mapping; the procedure below does the same job on an Android receiver.

It needs no code. Pair the phone, then on the **receiving** Android device with
USB debugging on:

```powershell
adb shell dumpsys input
```

Find the entry for "Controller Emulator" and note the key layout file it picked
and the axes it lists.

Then watch raw events while pressing each on-screen control in turn:

```powershell
adb shell getevent -lt
```

Press A, then B, then X, then Y, and so on, and write down which `BTN_*` name
appears for each. Compare against the table in the design doc under "Button
numbering". If they disagree, the fix is confined to the constants in
[`PadState.kt`](app/src/main/java/com/controleremulator/hid/PadState.kt) and the
descriptor in `HidDescriptor.kt`.

Do the same for the sticks and triggers, watching for `ABS_X`, `ABS_Y`, `ABS_Z`,
`ABS_RZ`, `ABS_BRAKE` and `ABS_GAS`. The triggers are the least certain part:
they are sent on the Simulation Controls page as Brake and Accelerator, and the
alternative is Rx/Ry.

To check whether a given phone can be a controller at all, run this on the
**controller** phone:

```powershell
adb shell dumpsys package com.android.bluetooth | Select-String -Pattern HidDevice
```

No output means the HID Device profile is absent and that phone cannot do this.

## Using it

**The order matters.** The HID service only exists on the phone while the app is
registered, and the receiving device reads the list of services once, when it
pairs. Pair first and the receiver records a phone, not a gamepad — and it will
go on treating it as a phone no matter what the app does afterwards.

1. Open the app on the controller phone and grant the Bluetooth permissions.
   Wait until it says **Ready to pair**. The HID service is live from this
   moment, and not before.
2. If the receiving device already has this phone paired, **remove that pairing
   on the receiving device now.** This is the step people skip.
3. Tap **Make this phone discoverable**.
4. On the receiving device, add a new Bluetooth device and pick this phone. It
   should now be offered as a gamepad rather than as a phone.
5. Back in the app, tap the receiving device in the **Paired devices** list.
   That is what opens the gamepad link; the phone has to start it, because most
   hosts will not.
6. Tap **Open controller**.

**Turning it off.** Tap **Stop** on the app's notification, or swipe the app
away in Recents; either releases Bluetooth and removes the notification.
Leaving the app while nothing is connected turns it off by itself. Leaving it
while connected keeps the link up on purpose (you may be switching apps
mid-game), so use Stop when you're done.

### On a PC

A generic Bluetooth HID gamepad arrives on Windows as a **DirectInput** device,
not XInput. Emulators (RetroArch, Dolphin, PCSX2) and anything SDL- or
Steam-based are fine. Games that read only XInput need a bridge — see below.

**Ignore the icon in Bluetooth settings.** The phone appears under *Other
devices* with a phone icon, not under *Input*, and always will: Windows labels
the device *container* by the radio's Bluetooth class, which is permanently
"phone". The gamepad exists as a child of that container. Checking the icon
tells you nothing. Check for the HID child instead:

```powershell
Get-PnpDevice -Class HIDClass | Where-Object { $_.InstanceId -match '00001124' }
```

A `HID-compliant game controller` with status OK is the pad. `joy.cpl` shows it
and numbers its buttons, which is the fastest mapping check.

#### Three things that stop it working in games

Found the hard way, in descending order of how much time they cost:

1. **A phantom virtual Xbox pad.** DS4Windows, x360ce and anything else built on
   ViGEm leave a virtual Xbox 360 controller plugged in whenever they are
   running, even with no real controller attached. It occupies XInput slot 0,
   games bind to it as player one, and it never produces input — so the game
   looks broken while every test outside it passes. Closing the tool (fully;
   closing its window only minimises it to tray) removes the phantom.
   `tools/probe-input.ps1` lists every joystick with its vendor ID, which is how
   to spot one: a `045E:028E` pad you do not physically own is virtual.
2. **DS4Windows cannot bridge this pad.** It binds Sony controllers by vendor
   ID and ignores everything else. For XInput-only games the bridge is Steam
   Input or x360ce.
3. **Steam needs telling, then restarting.** Settings → Controller → enable
   generic gamepad support, then restart Steam: the setting does not apply to a
   running client. Before the restart Steam logs `Local Device Found` for the
   pad every two seconds and never opens it. Afterwards it adopts it as
   Controller 0.
4. **Steam only bridges games it launches.** Starting a game from its `.exe`,
   GOG Galaxy or the Epic launcher bypasses Steam Input, so an XInput-only game
   sees no controller at all — while keyboard mode still works, which is the
   tell. Add such games once via *Games → Add a Non-Steam Game to My Library*
   and launch them from Steam. Verified with Steam games and with GOG games
   added this way.

**A store page saying "no controller support" is not evidence.** Moonring
declares none and plays fine with this pad — plenty of developers implement
gamepad input and never tick the Steam category. Test before believing it.

### If the receiving device still will not see a gamepad

In rough order of likelihood:

- **The pairing is stale.** Remove it on the receiving device, confirm the app
  says *Ready to pair*, then pair again. Windows caches the service list from
  the moment of pairing and does not re-read it.
- **The link was never started.** Tap the device in the app's **Paired
  devices** list. The app's state line should go to *Connected to …*.
- **The app never registered.** If it says anything other than *Ready to pair*
  before you pair, read the state line — the app distinguishes a missing
  permission, Bluetooth being off, and the phone having no HID Device profile
  at all, and only the last of those is unfixable.
- **Windows is holding the phone in another role.** Turn off Bluetooth file
  transfer or phone-link features for this phone, or remove the device and pair
  it only as a controller.

### Capturing a log when it fails

Guessing at Bluetooth problems from the outside is slow. `tools/capture-log.ps1`
pulls the phone's own account of what happened.

Needs USB debugging: Settings → About phone → Software information → tap
**Build number** seven times, then Settings → Developer options → **USB
debugging**. Plug the phone in with a cable that carries data, not a
charge-only one, and accept the prompt on the phone.

After a failed attempt, with the phone still plugged in:

    powershell -ExecutionPolicy Bypass -File tools\capture-log.ps1 -Now

Android keeps a ring buffer, so this usually still has everything. To record
a fresh attempt from the start instead, drop the `-Now` and run it before you
begin; press Ctrl+C when you are finished.

Either way it writes a timestamped `.log` next to the script, with a header
covering the phone's model, whether the HID Device profile exists at all, and
the Bluetooth stack's view of its bonded devices. The first interesting line
is `onAppStatusChanged registered=` — if that never says `true`, the problem is
on the phone, not on the PC.

## Sticks, zones and the layout editor

- **Stick zones.** With a stick set to Floating or Following (Settings), touch
  anywhere in its zone — by default its half of the screen — and the stick
  appears under your thumb. Buttons inside a zone still work as buttons. A
  stick's click (L3/R3) only fires from tapping the stick itself, never from
  empty zone space. Fixed sticks ignore zones.
- **Every control is separate.** The d-pad is four arrows that act as one:
  a thumb between two arrows presses both (a diagonal), and sliding rolls from
  arrow to arrow. You can slide between face buttons too.
- **Editing.** Edit layout → tap a control. A panel (docked away from it)
  offers Size with − / +, Opacity, Touch area, Hide, Diagonals for the d-pad,
  and **Whole group** to move and scale the d-pad or face buttons as a unit.
  Selecting a stick shows its zone with corner handles to drag, and
  **Reset zone** to go back to its half. Everything is undoable.
- **Colours.** In the editor, go to Layouts → Colours….
  - Pick a **Background** colour and a **Buttons** colour. The Buttons colour
    applies to every control at once. Use the swatches, or the hue and
    brightness sliders.
  - The pad on the left shows the colours as you change them.
  - **Default** resets the colour you are editing. **Reset colours** puts both
    back to the built-in look in one tap.
  - Each layout keeps its own colours. Every change can be undone.
- Layouts saved before this version convert automatically and keep their
  positions.

## Xbox mode: a real Xbox controller, nothing installed

**The best choice for Windows PCs.** In Xbox mode the phone presents itself
over Bluetooth LE as an Xbox Wireless Controller. Windows loads its own
built-in Xbox driver, so every game sees an Xbox pad: no bridge, no Steam, no
drivers.

1. On the phone's Connect screen, tap **Controller: …** and switch to
   **Xbox (Bluetooth LE)** (also in Settings).
2. On the PC: Settings → Bluetooth & devices → Add device → Bluetooth → pick the
   phone. **If that PC already has this phone paired the classic way, remove
   that pairing first**, or Windows won't list it.
3. Open the controller. The PC reconnects by itself from then on: the phone
   advertises, and the PC connects.

- **Game rumble vibrates the phone.** Settings → *Vibrate when a game rumbles*.
- **Typing works** (see *Typing to the PC* below). Not available in Xbox mode:
  sticks-as-keys keyboard mode and the PC bridge (neither is needed).
- The Home button is the Xbox button: on Windows it opens the Xbox Game Bar.
- Verified on Windows 11: every button, both sticks, both triggers, the d-pad
  and rumble. Android hosts and iPhone/iPad are untested; both support real
  Xbox Series controllers, so it may work there too.
- It borrows Microsoft's controller identity. Fine for personal use; it's why
  this mode can't be published in an app store as is.

Design and verification: `docs/superpowers/specs/2026-11-30-xbox-mode-design.md`.

## Typing to the PC

On the controller screen, **long-press the ⌨ tab** at the top (a plain tap does
nothing, so play can't trigger it). A typing bar opens with the phone's keyboard;
every character goes to the PC as you type, Backspace deletes there, Enter sends
Enter. **Done** or Back closes it. Works in both Xbox and Generic mode.

- Keys are sent as positions on a **US keyboard**; the PC's own keyboard layout
  decides the character. With a US layout everything matches; with another, a
  few keys (Y/Z, some symbols) can differ. Characters a US keyboard can't type
  (č, é, emoji) are refused with a message rather than sent wrong.
- Autocorrect and suggestions are off in the typing bar on purpose: they rewrite
  text after it's been sent.
- Verified 2026-11-30 in Xbox mode: "Hello Xbox" + Enter arrived on Windows from
  the phone's keyboard device, capitals with Shift, double letters as two presses,
  while the Xbox controller kept working.

## PC bridge: an Xbox pad without Steam

*Superseded by Xbox mode for most uses; still useful in Generic mode.*

Most PC games only read Xbox-style (XInput) controllers. Without help, only
games launched from Steam see the phone. `pc-bridge\publish\ControllerBridge.exe`
fixes that for every game: run it (it lives in the tray) and, while the phone is
connected, Windows gets a virtual Xbox 360 controller driven by the phone.

- Needs the ViGEmBus driver (installed with DS4Windows; or from its releases).
- Nothing to switch on the phone: it notices the bridge within a second and
  sends its input through a private channel, leaving its own gamepad idle. The
  Connect screen shows **Sending as: Gamepad (PC bridge)**. Close the bridge or
  connect elsewhere and it is a normal gamepad again.
- The virtual pad exists only while the phone is connected.
- Tray menu: **Start with Windows**, Exit. Log: `%LOCALAPPDATA%\ControllerBridge\bridge.log`.
- With the bridge running, turn **off** Steam's generic gamepad support: Steam
  then sees just the Xbox pad instead of the Xbox pad plus the idle phone pad.
- Hosts paired before this version must be re-paired once (the app says so).

Verified 2026-11-30: while playing, the phone's own gamepad stayed completely
still and the virtual Xbox pad followed every stick, button and d-pad press;
XInput reported it.

Source and build instructions: `pc-bridge/README.md`. Design:
`docs/superpowers/specs/2026-11-30-pc-bridge-design.md`.

## Keyboard mode

For games that read only the keyboard. The phone always presents both a
gamepad and a keyboard to the host; **Sending as: Gamepad / Keyboard** on the
Connect screen (or Settings → Output) picks which one your input goes to, and
switching is instant.

- **Bindings:** Settings → Key bindings. Defaults: left stick WASD, d-pad
  arrows, A Space, B Esc, X E, Y R, L1 Q, R1 F, L2 Left Ctrl, R2 Left Shift,
  Start Enter, Select Tab, L3 C, R3 V. Holding a direction holds the key, so
  the host's own key repeat handles movement.
- **Hosts paired before keyboard mode existed must be paired again once.**
  Hosts cache the device description at pairing time and will not see the
  keyboard until they re-read it. The app says so once, after the update.
- **The keys go wherever the cursor is** on the receiving device, like any
  keyboard. To try it, open Notepad and press buttons.
- In Windows' Bluetooth settings the phone still shows a phone icon; the
  keyboard is a child of it, listed in Device Manager as *HID Keyboard Device*.

To see which device each keystroke came from, run
`tools\watch-keys.ps1`: it separates the phone's keys from the keyboard on the
desk.

## Known limitations

- **The controller identity cannot be spoofed.** It will never claim to be a real
  Xbox pad, so games with per-controller button glyphs may show generic labels.
  Emulators let you rebind anything, so this rarely matters in practice.
- **iOS and iPadOS cannot be the receiving device.** They only accept controllers
  from a supported-hardware list and reject generic HID gamepads. This is not
  fixable from our side.
- No rumble yet. The host can send output reports and `onSetReport` could drive
  the phone's vibrator; this is the most promising next feature.
- No gyro, no Wi-Fi transport, one controller per phone. See the design doc's
  non-goals for the reasoning.

## Layout

```
app/src/main/java/com/controleremulator/
  hid/     report descriptor, report encoder, Bluetooth transport, foreground service
  layout/  layout model, JSON persistence, the two presets, aspect fitting
  pad/     the touch surface and the stick maths
  editor/  the layout editor surface and undo
  ui/      activities and settings
```

`PadState` and `HidTransport` are deliberate seams: the touch layer produces a
`PadState` and knows nothing about Bluetooth. That is what keeps the rejected
Wi-Fi transport a bounded addition rather than a rewrite.
