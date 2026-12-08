# Handoff (2026-11-30, written before a context compaction)

Read this first when resuming. It covers what is in flight, what the user asked
for last, and the gotchas that cost time.

## Where things stand

The app works end to end. In **Generic (classic BT)** mode it acts as a gamepad,
does keyboard mode and talks to the PC bridge. In **Xbox (BLE)** mode it is an
Xbox Series pad with rumble, and Windows binds xinputhid with nothing installed.
Typing to the PC works in both modes. Layout presets, the editor with zones,
undo and reset are built and installed on the phone.

The shareable APK is `dist/ControllerEmulator-2026-11-30.apk`. It is a debug
build. The user said "Not now" to a release build.

The PC bridge is no longer started with Windows (the user asked).

## Update: layout checks all PASSED (later on 2026-11-30)

- Save as new: a new file appears.
- Rename: the file name updates.
- Reset then Undo: preset-modern.json is identical to the backup.
- Zone drag and Undo: the zone moves, then is restored and matches the backup.
- Delete: the file is gone and Modern is active.

**Colour pickers are DONE.** They were checked on the phone (see the spec's
"What was checked" section), and the dist APK was refreshed at 23:40. Modern
is back to its original look and matches the backup.

(Older note) The colour pickers are specified in
`docs/superpowers/specs/2026-11-30-pad-colours-design.md` and were handed to
the game-builder subagent. Next:

1. Review its diff.
2. Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
3. Check on the phone: Layouts → Colours…, live preview, Apply and Undo.
4. Refresh the dist APK.

## (Old) On-phone layout checks (user said "Go ahead now")

1. Back up Modern. **Done**: the scratchpad has `modern-backup.json`, with
   schema 2 and 18 elements. The scratchpad can be wiped, so if it is gone,
   re-read `files/layouts/preset-modern.json` before the reset test.
2. Save as new and rename. **In progress**: the editor's "Save as new layout"
   dialog is open with the name "Test A" and the soft keyboard is hidden.
   Next, tap **Save**, then check that a new file appears in
   `run-as com.controleremulator ls files/layouts`. Then do Layouts → Rename….
3. Switch to Modern, then Reset to default, then Undo. Re-read
   preset-modern.json and diff it against the backup. If it differs, restore it
   from the backup with run-as.
4. Select the left stick, drag its zone on empty space, take a screenshot, then
   Undo.
5. Delete the test layout and confirm Modern is active.

## Next request from the user: colour pickers

The user said: "add background color picker for controllers", "and maybe button
color picker", "but just all together". My reading is **one background colour
and one button colour, each applied to all controls at once** (not per button).
It could also mean "do both together". If they push back, that is the other
reading.

### Planned design (my calls, not yet approved or built)

- Store the colours in the layout (`PadLayout`), so presets carry their colours
  and Reset to default restores them. Example fields: `backgroundColor: Int?`
  and `buttonColor: Int?`, where null means the current defaults.
  - Bump the JSON schema, or treat the fields as optional with defaults in
    `LayoutJson`.
  - Make the change undoable through the editor history.
- In the editor, add a "Colours…" entry to the Layouts menu (or a button). It
  opens a simple picker: a row of preset swatches plus hue and brightness
  sliders, with a live preview.
- Rendering, in `pad/PadSurfaceView.kt`:
  - `COLOR_FILL` (0xFF1B1E26) is the button fill. Replace it with the layout's
    button colour.
  - `COLOR_ACCENT` (0xFF4FC3F7) is the pressed colour. Derive it from the
    button colour (lighter), or keep it.
  - Pick label colours by contrast (light text on dark fill, dark on light).
  - The background is currently not painted. It is the window/activity
    default, so draw `canvas.drawColor(bg)` first.
  - `PadActivity.kt` builds the views; check its root background too.
- The editor (`editor/EditorSurfaceView.kt`) should preview the same colours.

## Gotchas (cost time before)

- **adb UI automation:**
  - `uiautomator dump` bounds include views under the soft keyboard. A tap
    there types a letter. That is how "Test Ak" happened. Hide the IME first:
    check `dumpsys input_method | grep mInputShown`, then KEYCODE_BACK once.
  - Use a Tap-Stable helper (dump twice and tap only when the bounds match),
    because layouts animate.
  - Always check the top activity
    (`dumpsys activity activities | grep topResumedActivity`) before tapping.
- `run-as com.controleremulator cat shared_prefs/*.xml` fails because the
  wildcard does not expand. Run `ls shared_prefs` first, then cat the exact
  file.
- The USB cable is flaky and drops when the phone is moved. Retry on "no
  devices".
- Do not use `python3`: it opens the Windows Store stub and hangs.
- Java is not on PATH. Set JAVA_HOME to Android Studio's JBR (see memory
  `android-build-toolchain-local.md`). Build with `gradlew assembleDebug`, then
  `adb install -r`.
- Never type keystrokes while the phone is connected in typing mode. They land
  in the PC's focused window.
- Xbox BLE identity (`hid/XboxBle.kt`): do not change the 283-byte descriptor or
  the PnP ID without re-verifying on hardware. The keyboard collection appended
  after it is verified.

## Key files

- Transports: `hid/BluetoothHidTransport.kt` (classic), `hid/BleXboxTransport.kt`
  (Xbox), `hid/HidService.kt` (lifecycle, switching).
- Layouts:
  - `layout/LayoutModel.kt`, `LayoutJson.kt`, `LayoutPresets.kt` (the
    built-ins), `LayoutMigration.kt`;
  - storage in `files/layouts/preset-*.json` and `user-*.json`.
- Editor: `ui/EditorActivity.kt` (Layouts menu, panel),
  `editor/EditorSurfaceView.kt` (`replaceUndoable`, zones),
  `editor/UndoStack.kt`.
- Pad: `ui/PadActivity.kt` (handles, typing bar), `pad/PadSurfaceView.kt`
  (drawing), `pad/TouchResolver.kt`.
- Specs are in `docs/superpowers/specs/`. The README has user-facing sections.
- PC tools: `tools/xinput-check.ps1`, `tools/watch-keys.ps1`,
  `tools/probe-input.ps1`.
