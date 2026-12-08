# Design: Android phone as a Bluetooth gamepad

Date: 2026-11-30
Status: approved by the user, who opted out of the review round ("and build it
im going to sleep"). Every open question was therefore settled by Claude and is
marked **[my call]** so it can be checked and overridden.

## Intent and why

Turn a spare Android phone into a working game controller that pairs with
another device over Bluetooth and behaves like any other controller that was
plugged in. The user wants to play emulators and native Android games on a
second phone, and also on a PC.

The user's framing, in their words: "i want it to be a just another controler i
conected to the phone". That sentence is the whole design constraint. The
receiving device should need nothing installed: no root, no companion app, no
setup beyond the normal Bluetooth pairing screen. If the user has to explain to
the receiving device what this is, the design has failed.

They also asked for real analog sticks, an edit mode for moving and scaling the
on-screen controls, and a toggle for whether a stick sits at a fixed spot or
appears wherever the thumb lands.

## Goals

- Pair with an Android phone, an Android TV device, or a PC and be recognised as
  a standard gamepad with nothing installed on the receiving side.
- Two analog sticks, a d-pad, four face buttons, four shoulder/trigger buttons,
  Start/Select/Home, and both stick clicks.
- Stick origin behaviour is a per-stick user setting: fixed, floating, or
  following.
- An edit mode where every control can be dragged, scaled, hidden, and saved
  into a named layout.
- Latency low enough that the controller is not the reason you lost.
- When the phone cannot do this at all, say so immediately and plainly.

## Non-goals

Deliberately out of scope. Each is a reasonable later addition.

- The Wi-Fi transport and any receiver-side companion app.
- Rumble. The host can send output reports and `onSetReport` could drive the
  phone's vibrator; noted as the most promising next feature, not built.
- Gyro or motion controls.
- Driving more than one virtual controller from one phone.
- iOS or iPadOS as the receiving device. iOS only accepts controllers from its
  supported-hardware list and rejects generic HID gamepads, so this cannot be
  made to work and must not be advertised.
- Cloud sync of layouts, accounts, telemetry.

## Anti-goals

Things that would make this a failure even if it technically worked.

- Input lag you can feel.
- A layout so crowded that you press the wrong button under pressure. Honest
  layout presets beat cramming a full Xbox pad onto a 6-inch screen.
- Failing silently. A phone without the HID Device profile must produce a clear
  explanation, not a dead button.
- Needing root, Shizuku, ADB, or developer mode on either device.
- Losing a layout the user spent time arranging.

## Constraints

- `BluetoothHidDevice` arrived in API 28, so **minSdk 28** (Android 9). Hard
  floor; the feature does not exist below it.
- **The controller's identity cannot be spoofed.**
  `BluetoothHidDeviceAppSdpSettings` takes only name, description, provider,
  device subclass, and the report descriptor. There is no vendor or product ID
  field, so the app cannot claim to be a real Xbox pad, and the host will apply
  its generic HID gamepad mapping. This is the most consequential constraint and
  it drives the descriptor design below.
- **Not every phone ships the profile.** It is absent on some devices even at a
  supported API level while working on others at the same level. There is no way
  to know except to ask at runtime.
- On Windows a generic Bluetooth HID gamepad arrives as DirectInput, not XInput.
  Emulators and SDL/Steam games are fine; XInput-only Windows games need a
  wrapper such as DS4Windows. Documented, not solved.
- Android 12+ needs the `BLUETOOTH_CONNECT` and `BLUETOOTH_ADVERTISE` runtime
  permissions.
- Pairing has to be initiated from the receiving device. The app can make the
  phone discoverable and can reconnect to a known host, but it cannot push
  itself onto a stranger.

## Approaches considered

**A. Bluetooth HID only — chosen.** One app, on the controller phone. It
registers a standard gamepad report descriptor through `BluetoothHidDevice` and
the receiving device pairs with it like any Bluetooth pad. Nothing on the
receiver. Costs: generic identity, Android 9+, DirectInput on Windows.

**B. Wi-Fi with a companion receiver app.** The receiver creates a real
kernel-level virtual gamepad via `/dev/uinput`, giving full identity control,
several pads at once, and possibly lower latency. Costs: needs Shizuku or root
on the receiving phone, needs a separate driver for PC, much larger build.

**C. A now, B later** as an optional advanced transport.

**Chosen: A.** B's root requirement contradicts the one thing the user actually
asked for, and A is the only option that covers the PC case at all. C is where
this can go later, so the input layer stays transport-agnostic: the pad surface
produces a `PadState` and knows nothing about Bluetooth, and `HidTransport` is
an interface with one implementation today. That keeps B a bounded addition
rather than a rewrite.

## How it gets built

Decisions the user handed to Claude, each stated so it can be rejected.

- **Native Android, Kotlin, minSdk 28, compileSdk 36.** Forced by the API.
- **Views and XML, not Jetpack Compose. [my call, revised]** Compose was
  proposed earlier in the conversation. Revised because the pad surface and the
  editor must both be custom Views for direct `MotionEvent` handling anyway,
  which leaves only two simple screens, and Compose's compiler-plugin and BOM
  version matching is the likeliest thing to stall an unattended build. Fewer
  moving parts matters more here than modern UI.
- **`org.json` and `SharedPreferences`, not kotlinx.serialization or DataStore.
  [my call]** Both are in the platform, need no Gradle plugin, and the data
  involved is a few dozen numbers.
- **No dependency injection or architecture framework. [my call]** The app is
  three screens and one foreground service.
- Dependencies limited to `core-ktx`, `appcompat`, `material`, `activity-ktx`,
  `lifecycle-runtime-ktx`, and JUnit.
- Package `com.controleremulator`, label "Controller Emulator". Matches the
  project folder; trivially renamed.

## The HID layer

### Report descriptor

A standard Generic Desktop / Game Pad descriptor. Because the identity cannot be
spoofed, the descriptor is the only thing telling the host what this is, so it
uses the most conventional usages available in the hope of hitting the host's
well-trodden mapping path.

Report ID 1, 10 bytes:

| byte | contents |
|---|---|
| 0 | report ID, `0x01` |
| 1 | left stick X, 0-255, centre 128 |
| 2 | left stick Y, 0-255, centre 128 |
| 3 | right stick X (usage Z), 0-255, centre 128 |
| 4 | right stick Y (usage Rz), 0-255, centre 128 |
| 5 | L2 analog (usage Brake), 0-255, rest 0 |
| 6 | R2 analog (usage Accelerator), 0-255, rest 0 |
| 7 | low nibble = hat switch, high nibble = padding |
| 8 | buttons 1-8, bit 0 = button 1 |
| 9 | buttons 9-15, bit 7 = padding |

Hat switch: logical 0-7 for N, NE, E, SE, S, SW, W, NW, with a declared null
state; `0x0F` means centred.

Right stick on Z/Rz is the common Android convention and matches how Xbox pads
present there. Triggers on the Simulation Controls page as Brake and Accelerator
is the starting choice; the alternative is Rx/Ry. This is a guess that has to be
checked on real hardware, which is why it is the first task in the plan.

### Button numbering

The Linux HID generic driver, which is what Android sits on, is expected to map
gamepad button *n* to `BTN_SOUTH + n - 1`. That gives:

| button | expected | on-screen control |
|---|---|---|
| 1 | A | A (bottom of the diamond) |
| 2 | B | B (right) |
| 3 | C | unused, always 0 |
| 4 | X | X (left) |
| 5 | Y | Y (top) |
| 6 | Z | unused, always 0 |
| 7 | L1 | L1 |
| 8 | R1 | R1 |
| 9 | L2 | L2, digital |
| 10 | R2 | R2, digital |
| 11 | Select | Select |
| 12 | Start | Start |
| 13 | Mode | Home |
| 14 | ThumbL | left stick click |
| 15 | ThumbR | right stick click |

Note the Linux naming trap: `BTN_NORTH` is the legacy alias of `BTN_X` and
`BTN_WEST` of `BTN_Y`, which is the opposite of the compass names and of where X
and Y sit on an Xbox pad. The table above is arranged so the on-screen label
matches the key event the host reports. **This whole table is an assumption and
must be verified empirically before anything is built on top of it.**

Triggers are sent both as analog axes and as digital buttons 9 and 10, so a host
that ignores the analog axes still gets a working press. If a game double-counts
them, the digital pair is a setting that can be switched off. **[my call]**

### Report cadence

Touch events arrive far faster than the radio should be driven, and sending a
report per `MotionEvent` would both choke the link and queue stale data.

- The pad surface writes into a single mutable `PadState` snapshot. It never
  sends anything itself.
- A dedicated sender thread holds a one-slot mailbox containing the latest
  state, so a slow send drops intermediate frames rather than queueing them. A
  late report is worthless; only the newest matters.
- The thread ticks at 100 Hz and skips the send entirely when the state is
  byte-identical to the last one sent, keeping an idle pad off the radio.
- A change to any digital button sends immediately rather than waiting for the
  next tick, because button latency is far more noticeable than stick latency.
- `sendReport` never runs on the UI thread.

Expected budget: touch sampling 4-16 ms, up to 10 ms of tick wait for stick
movement and about 0 for buttons, 10-20 ms of Bluetooth Classic HID transport.
Roughly 15-45 ms end to end, comparable to an inexpensive real Bluetooth pad.

### Connection lifecycle

1. Request `BLUETOOTH_CONNECT` and `BLUETOOTH_ADVERTISE` on Android 12+.
2. `getProfileProxy(..., BluetoothProfile.HID_DEVICE)`.
3. **Preflight.** If the proxy never arrives or `registerApp` returns false, the
   phone cannot do this. Show a dedicated screen explaining that the phone lacks
   the Bluetooth HID Device profile, that this is a limitation of the phone
   rather than a bug in the app, and that a different phone is the only fix.
   Offer to copy the diagnostic. Never present a broken pad. **[my call]**
4. Once registered, offer `ACTION_REQUEST_DISCOVERABLE` and tell the user, in
   plain words, to go to Bluetooth settings *on the device they want to play on*
   and pair with this phone. This is the step most likely to confuse, so it gets
   explicit on-screen instructions naming the phone as it will appear.
5. `onConnectionStateChanged` drives the UI. Remember the last connected host and
   offer one-tap reconnect via `connect(device)`.
6. The whole thing runs in a foreground service so the link survives the screen
   turning off mid-game, with a notification carrying a disconnect action.

SDP settings: name "Controller Emulator", the gamepad device subclass constant,
provider set to the app name. QoS left at platform defaults; revisit only if
latency measures badly.

## The touch layer

### What the research said

Apple's Human Interface Guidelines state the floating stick as the
recommendation: for movement control, show a virtual thumbstick wherever the
player lands their thumb rather than at a static position. They also give 44x44
pt as the minimum for frequently used controls and 28x28 pt for less important
ones, say to expect movement on the left and camera on the right, and to always
include a visible press state that can be seen even when a finger covers the
control. Unity's On-Screen Stick works the same way: the stick is anchored to
the pointer-down point within a box set by a Movement Range property.

A practitioner guide contributed the arithmetic that matters most: clamp the
stick by vector magnitude, not per axis, because per-axis clamping lets a full
diagonal reach length 1.41 and so makes diagonal movement about 41% faster than
cardinal. Its other numbers, which are the author's own recommendations rather
than sourced research, are used only as starting defaults: radius 15-20% of the
short screen edge, dead zone 10-18% of travel with hysteresis so the boundary
does not chatter, and a touch region larger than the drawn control.

### Stick behaviour

Three origin modes, per stick, exactly as the user asked:

- **Fixed.** The origin is the element's centre. Predictable, and punishes a
  thumb that lands off centre.
- **Floating.** The origin is wherever the thumb touches down inside the
  element's activation zone. The base fades in at that point so the user can see
  where it landed. This is the default. **[my call, following Apple's guidance
  and the user's own description]**
- **Following.** Starts like floating, but once the thumb passes the radius the
  origin is dragged along behind it, so the stick holds full deflection instead
  of capping out when the thumb wanders. Best for long movement holds.

Mechanics, shared by all three:

- `delta = touch - origin`, then normalise by radius and clamp to the unit
  circle by magnitude.
- The inner dead zone rescales the remainder so output still reaches 0 and 1
  smoothly, rather than jumping at the dead zone edge.
- Hysteresis on the dead zone boundary: the exit threshold sits slightly below
  the entry threshold.
- An optional response curve, linear by default, with a squared option for finer
  control near centre.
- Release snaps to centre immediately.
- The knob is drawn at the clamped position, never at the raw thumb position.

Defaults: radius 17% of the short screen edge, dead zone 12%, saturation 90%,
linear curve. All exposed in settings, because hand and device size vary enough
that no single value is right.

### Multi-touch

Where naive implementations break, so the rules are explicit.

- Track pointers by `getPointerId`, never by index. Indices shift when a finger
  in the middle lifts.
- Handle `ACTION_POINTER_DOWN` and `ACTION_POINTER_UP`, not just `ACTION_DOWN`
  and `ACTION_UP`.
- Treat `ACTION_CANCEL` exactly like a release and clear everything. A missed
  cancel is the classic bug that leaves a character walking into a wall.
- Clear all pointer state on pause, on window focus loss, and on disconnect, so
  pulling down the notification shade mid-game cannot leave a button stuck on.
- Each pointer is claimed by one element on touchdown and stays with it until
  release, even if it drifts outside. A thumb that started on the stick is never
  read as a button press.
- The pad surface requests `requestUnbufferedDispatch` for lower-latency
  streaming while a pointer is down.

A test pass has to cover: two thumbs down then lift the first and confirm the
second keeps its control; drag a stick off the screen edge, release outside, and
confirm the stick zeroes; the notification shade mid-drag; ten fast taps
producing exactly ten presses.

### Layout and ergonomics

Landscape only, immersive, screen kept on. Controls live in the two arcs each
thumb sweeps from the bottom corners; the centre of the screen is the worst
place for anything. Insets respected so nothing lands under a camera cutout or
a gesture bar, and live hit regions stay off the outer edge so the back-swipe
does not fire mid-game.

Two presets ship, because a full modern pad genuinely does not fit comfortably
on a phone and pretending otherwise is the anti-goal above. **[my call]**

- **Modern.** Dual sticks, d-pad, face diamond, four shoulders. For newer
  emulators and native games.
- **Retro.** D-pad and face buttons only, much larger targets, two shoulders.
  For 2D systems where a crisp d-pad matters more than sticks.

Both report through the identical descriptor, so the host's mapping never
changes when the user switches layout. Only the drawn surface differs.

## The layout model

Borrowed from RetroArch's overlay format, which has had years of real use. Its
semantics are adopted; its storage format is not, because that format loses data
on save.

- Normalised 0-1 coordinates against the landscape viewport, so a layout moves
  between screen sizes.
- Every element is a **centre plus a half-extent** (`cx, cy, rx, ry`), matching
  RetroArch's `range_x`/`range_y`. A radial element uses `rx`/`ry` as radii.
- The **hit area is separate from the artwork**, via a `reach` multiplier. Touch
  targets should be bigger than what is drawn, especially for sticks.
- Overlap priority is first-touch-wins per pointer, with no z-order. An element
  that owns a pointer keeps it.
- Elements are **typed**, not generic buttons: `stick`, `dpadArea`,
  `buttonCluster`, `button`. A d-pad area resolves direction by angle from its
  centre with a configurable diagonal band; a stick carries its own origin mode,
  dead zone, and saturation.
- Each layout stores the **aspect ratio it was designed for**. On a different
  aspect, elements whose centre falls in the outer bands pin to their edge while
  central ones keep relative position, which is RetroArch's "snapped" rule.
  Without this, layouts drift to useless positions on a different phone.
- Stored as one JSON file per layout in app-private storage, with a schema
  version field, plus a preference naming the active layout. Presets are rebuilt
  in code and can always be restored.

## The editor

An explicit Edit / Play toggle, because editing and testing cannot share the
same touches.

In edit mode: drag to move, pinch to resize, long-press for a per-element sheet
(hide, reach, per-stick origin mode and dead zone, bindings), snap-to-grid
toggle, mirror across the vertical centre, nudge by small steps, undo and redo,
duplicate a layout, rename, and reset to preset.

Drag-to-move, pinch-to-resize, undo/redo, grid snap, and align are all things
the closest comparable tool lacks and that its users asked for, so they are in
from the start rather than deferred. **[my call]**

The editor draws the hit areas, not just the artwork, since the gap between them
is the whole reason a layout feels wrong. Changes autosave.

## Screens

1. **Connect.** Connection state, discoverable toggle, paired-host list with
   reconnect, plain-language pairing instructions, and the incompatibility screen
   when preflight fails.
2. **Pad.** Fullscreen landscape, immersive, the surface, and an edge-swipe
   handle for the overlay menu so nothing eats a game input.
3. **Editor.** The pad surface in edit mode plus a toolbar.
4. **Settings.** Layout choice, per-stick origin mode, radius, dead zone, curve,
   haptics, button opacity and size scale, the analog/digital trigger toggle, and
   a diagnostics page showing the negotiated connection and the last report.

Haptics on button press, on by default, because Apple's guidance is that a press
state should be felt as well as seen when a finger covers the control.

## Risks

1. **Axis and button mapping is a guess.** The highest risk by far. Mitigated by
   making a key-event logger the very first task, before any UI, and correcting
   the descriptor from what the receiving device actually reports.
2. **The phone may not expose the profile.** Mitigated by preflight and an honest
   error, and by testing on the user's own phone early.
3. **Dual analog on glass may simply not feel good** for some games. Partly
   mitigated by three origin modes, a tunable dead zone, and the editor. Partly
   just true, and the Retro preset is the honest answer.
4. **Latency may disappoint.** Mitigated by the cadence design and a diagnostics
   readout; there is headroom in the QoS settings if needed.
5. **Pairing confusion.** The user must initiate from the receiving device.
   Mitigated with explicit instructions naming the phone.

## Left to the builder

Visual styling, iconography, exact preset coordinates, animation, string wording,
and the specific Material components. The spec above fixes behaviour, data model,
wire format, and threading; the look is open.
