# Stick options in the editor, movable zones, and switchable layouts

**Date:** 2026-11-30
**Status:** building

## What the user asked for

- In the layout editor, turn each analog stick on or off.
- Per stick, choose whether it uses a zone or is just the stick.
- When it uses a zone, move the zone and change its size.
- Save layouts as presets and switch between them quickly.

## Decisions

### Sticks

- **The stick's mode moves from Settings into the layout.** `PadElement.originMode`
  is already stored per element. The editor sets it, and Settings' two
  stick-origin radio groups are removed, along with `LayoutAccess.applyStickModes`.
  That leaves one place for one value, and **each preset remembers its own stick
  setup**.
- **One-time migration:** the first time this version runs, every stored layout's
  sticks take the user's current `Prefs.leftStickMode` / `rightStickMode`, so
  nothing changes under them. A pref flag records that it ran.
- **Editor panel for a selected stick:**
  - **Stick on / off**, a switch over `visible`. Off means no drawing on the pad,
    no touches and no zone; the editor still draws it faintly so it can be
    selected.
  - **Mode:** *Zone* (FLOATING) or *Stick only* (FIXED). In Zone, a **Follow thumb
    past the edge** switch turns FOLLOWING on or off.
  - **Reset zone**, as now, and only in Zone mode.
- **Zone editing appears only for a selected stick that is on and in Zone mode.**
  - Corner handles resize the zone, as now.
  - **New:** dragging inside the zone, on empty space, moves the whole zone. It
    keeps its size and stays clamped to the screen.
  - Priority under a finger: handles, then controls, then the zone body. A tap
    without a drag on empty space still deselects. Snap-to-grid applies. One
    undo step per drag.
- Zones are drawn only for sticks in Zone mode. Stick-only sticks show no zone at
  all.

### Layouts (presets)

- **Built-in layouts** (Modern, Retro) can be edited in place and reset to
  default, as now. **User layouts** can be created, renamed and deleted.
- **Editor:** the toolbar's *Reset to preset* becomes **Layouts**, a menu with:
  - **Switch to…**: loads the layout into the editor and makes it active.
  - **Save as new…**: asks for a name (default "<current name> copy"), copies the
    current edits under a new id, makes the copy active and keeps editing it.
  - **Rename…**: user layouts only.
  - **Delete…**: user layouts only, with confirmation; deleting the active one
    falls back to Modern.
  - **Reset to default**: built-ins only, as now.

  Switching or saving-as clears the undo history.
- **Fast switching:**
  - **Connect screen:** a **Layout: <name>** button opens a one-tap list.
  - **Controller screen:** a small, faint **layouts handle** at the top centre
    opens the same list on a **long-press** (~500 ms), so a stray touch mid-game
    can't trigger it. A short tap does nothing. The pad reloads at once. The
    keyboard-mode label sits just below the handle when both show.
  - Settings keeps its existing layout list.

## Left to the builder

The exact panel layout within the existing style, the handle's look, and the
name-entry dialog.
