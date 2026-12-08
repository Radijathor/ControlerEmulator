# Stick zones, separate controls, and an editor that shows its controls

**Date:** 2026-11-30
**Status:** built; verified on a Galaxy S23 (touch rules end to end via keyboard mode, editor by screenshot)

## Why

Feedback after first real use, checked against the code:

1. **"Floating" wasn't a zone.** A floating stick could only be summoned inside
   its own circle stretched 1.3–1.5×. Mobile games summon the movement stick
   anywhere in a region, typically a half of the screen.
2. **Controls were welded together.** The four face buttons were one element,
   and so was the d-pad. You could not move one button on its own.
3. **Resizing was hidden.** Two-finger pinch only, and per-element options
   behind a long-press nobody finds.

What the big mobile editors share (CoD Mobile, PUBG Mobile, Fortnite, Rainbow
Six Mobile): every control is its own element on a mock-up of the screen;
selecting one shows visible **size** and **transparency** controls; layouts
are saved and switchable.

## Decisions

### Model (schema 2)

- **Every control is its own element.** The d-pad becomes four `DPAD_BUTTON`
  arms, and the face buttons four `BUTTON`s. `BUTTON_CLUSTER` and `DPAD_AREA`
  stay readable as legacy schema-1 types, are migrated on load, and are never
  created again.
- **Groups.** The arms share group `dpad` and the face buttons `face`. A group
  is a unit for the editor's "whole group" mode and, for d-pad arms, one d-pad
  at runtime.
- **Zones.** Each stick has a rectangle where it can be summoned, normalised
  to the safe area and *not* aspect-fitted. The default is the stick's half of
  the screen.
- **Migration keeps your layout where it is.** A schema-1 cluster becomes four
  buttons exactly where they were drawn, and the d-pad four arms exactly where
  its cross was drawn.

### Touch rules (runtime)

On a new touch, in this order:

1. **Buttons first.** Any unowned `BUTTON` or `DPAD_BUTTON` whose touch area
   contains the point. Among face buttons the nearest wins.
2. **Then a stick's own circle** (× reach), as now.
3. **Then zones,** for FLOATING and FOLLOWING sticks only. The stick appears
   under the thumb. If two zones contain the point, the stick whose home is
   nearer wins. FIXED sticks ignore zones.

While a finger stays down:

- **D-pad as a unit.** A finger on any arm owns that whole d-pad. Each move
  recomputes which arms are pressed: the arm nearest the finger, plus an
  adjacent (perpendicular) arm whose touch area also contains it, which gives
  the diagonal. Never opposite arms, never more than two, and nothing in a
  small dead spot at the d-pad's centre. The existing `diagonals` flag turns
  the second arm off.
- **Sliding between buttons.** A finger holding a face (or other) button that
  moves out of that button's touch area and into another unowned button's
  area moves its press there, so you can slide from A to B.
- Sticks behave as today once summoned.

### Editor

- Tap selects. A **panel at the bottom** replaces the hint line and the
  long-press menu:
  - **Size:** − / slider / + with a percentage. The − and + buttons step by 10%.
  - **Opacity** and **Touch area** sliders.
  - **Hide / Show.**
  - **Diagonals**, for d-pad arms only (applies to the whole d-pad).
  - **Whole group**, for grouped elements: the selection becomes the group.
    Drag moves all members, and − / + scale the group about its centre,
    positions and sizes together. The slider is hidden in this mode.
- **Zones are drawn faintly for every stick.** The selected stick's zone gets
  corner handles to drag.
- **Mirror** flips zones too, and swaps d-pad east/west so the left arm still
  presses left.
- Pinch stays as a shortcut. Every panel change is one undo step; a slider
  drag counts as one.

### Fitting

`AspectFitter` remaps each element's x by band. A group must move as a unit:
remap the group's centre and apply the same shift to every member, so a d-pad
can't get pulled apart by straddling a band boundary.

## Built in two phases

1. Model, migration, presets, fitting, touch rules (as a pure, tested class)
   and drawing the new elements. Playable on its own.
2. The editor panel, zone handles, and whole-group mode.

## Changes after building

- **The centre of a split d-pad claims it** (pressing nothing until the thumb
  moves). The arms' touch areas don't reach the middle of the cross, so without
  this a thumb landing dead centre would fall through to the left stick's zone.
- **Fitting scales group spacing**, not just the group's position, so on a
  wider screen a d-pad's arms don't drift apart.
- **The panel docks in the corner diagonally opposite the selection, at half
  width.** Full-width docking, as first designed, covered the selected
  control's neighbours, which are what you need to see while sizing it.
- **Zone labels sit at the bottom of the zone;** the toolbar hid the top.

## Verified on hardware

Driven over adb in keyboard mode with `tools/watch-keys.ps1` recording what
reached the PC: d-pad arm alone → one arrow; thumb at the up-right corner →
Up + Right together; slide up → right → Up, then both, then Right; touch in
the empty bottom-left corner and drag → the left stick appears there (W);
press A and slide to B → Space releases the same millisecond Esc presses; tap
empty right-hand space → nothing (no stray stick click); tap the right stick
itself → its click (V).

In the editor: selecting, − / +, whole-group scaling (the group grows as one
shape), undo, and dragging a zone handle all behave as designed.

## Known rough edges

- A zone that reaches the top of the screen has its top corner handles under
  the toolbar; the other corners still resize it.
- The toolbar overlaps the Select / Home / Start row in the editor.

## Left to the builder

Exact drawing of a d-pad arm (a rounded square with an arrow pointing its
way), touch-area tuning for the arms so that diagonals exist at the cross's
corners (a test pins this), and panel layout details within the existing
style.
