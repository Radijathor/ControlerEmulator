# Pad colours: background and button colour pickers

**Date:** 2026-11-30
**Status:** built and checked on the phone (2026-11-30).

## What was checked on the phone

- **Live preview:** the background and buttons change while the dialog is
  open.
- **Apply:** writes `#RRGGBB` keys into the layout file.
- **Undo** returns the file to exactly its earlier contents. **Redo** brings
  the colours back.
- **Restart:** the colours survive an app restart.
- **Reset colours:** added at the user's request. It is the dialog's neutral
  button, and in one tap it sets both colours to null as one undoable step.
  Undo restores them.

Changes after the first build:

- The per-target Default button moved up beside the hex readout, because it
  was scrolled out of view.
- The dialog is half the screen wide and sits on the right, so the left half of
  the pad shows the preview.

Not checked on hardware: the pad screen handles on a light background.

## Intent

The user asked for "a background color picker for controllers" and "maybe a
button color picker, but just all together". The colours are a matter of
personal look. Two colours make up the whole look:

- **Background**: the screen behind the controls.
- **Buttons**: every control at once (buttons, d-pad arms, stick bases and
  knobs). Controls are not coloured one by one, because "all together" means
  one colour.

## Decisions

- **The colours belong to the layout.** `PadLayout` gains
  `backgroundColor: Int?` and `buttonColor: Int?`, where `null` means today's
  look.
  - Presets carry their colours, so switching layouts switches the look.
  - Reset to default restores the built-in look, which is `null`.
  - `deepCopy()` copies both fields.
  - `AspectFitter.fit` must keep them, because it copies the layout.
- **JSON:** optional keys `"backgroundColor"` and `"buttonColor"`. Each is a
  string `"#RRGGBB"` and is left out when null. The schema stays at 2:
  - old files simply lack the keys;
  - an older app ignores unknown keys;
  - a malformed value reads as null.
- **Undo:** applying colours is one undoable step, like Reset (history push of
  the previous layout).
- **Where:** a "Colours…" item in the editor's Layouts menu, available for
  every layout, built-in or saved.
- **Picker dialog:**
  - a Background / Buttons toggle at the top;
  - a row or grid of about 12 preset swatches;
  - a hue slider and a brightness slider;
  - a "Default" button that sets the selected target back to null.
  - The pad behind the dialog previews the colours live; the dialog does not
    dim the screen.
  - **Apply** commits both colours as one undo step. **Cancel** restores what
    was there.
- **Palette derived from the one button colour** (when it is non-null; null
  keeps the existing constants exactly):
  - fill = the button colour;
  - knob = the fill lightened 15% toward white, or darkened 15% toward black
    when the fill is light;
  - stroke and label = near-white `0xFFF2F4F8` on a dark fill, near-black
    `0xFF101318` on a light fill (light means relative luminance > 0.5);
  - pressed accent = the fill blended 55% toward white; light accent = 80%
    toward white;
  - pressed label = `0xFF08111A`.
- **Background drawing:** a non-null background is painted first, under
  everything, editor zones included. A null background draws nothing, as
  today.
- **Readability:** the pad screen's top-centre handles (Layouts, ⌨) and the
  keyboard-mode label must stay readable on any background, so they get a
  translucent dark pill behind them.

## Approaches considered

- Colours in the layout (chosen): they go with presets and reset, which the
  user already relies on.
- A global setting: simpler, but switching presets would not change the look,
  and Reset could not restore it.
- Per-control colours: the user said "all together".
