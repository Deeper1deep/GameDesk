# GameDesk brand sources

Editable vector sources for the GameDesk identity. The Android resources
(`app/src/main/res/drawable/ic_launcher_*.xml`, `ic_notification.xml`) and the in-app
`GameDeskMark` composable use the same geometry on a 108-unit grid (mark centred at 54,54).

| File | Use |
|---|---|
| `gamedesk-symbol-dark.svg` / `-light.svg` | Standalone symbol for dark / light backgrounds |
| `gamedesk-app-icon.svg` | Full-bleed launcher icon (adaptive background + foreground) |
| `gamedesk-logo-horizontal-dark.svg` / `-light.svg` | Symbol + wordmark lockup |

Construction: a "G" ring (a timer dial, 7 unit stroke, radius 22.5) with a crossbar; a "D" inside it
(cyan); a live-status dot in the ring's opening. Keep clear space of at least one stroke width
(7 units) around the mark. Minimum size 16 dp. The wordmark is set in the system sans-serif; convert
text to outlines before sending to print.

Palette: ring `#F5F7FC` (dark) / `#121829` (light), D `#26C6DA` / `#0B6A83`, dot `#B7A6FF` / `#4A2FD6`,
icon background gradient `#1B1650` → `#4A2FD6` → `#5B3DF5`.

The shop owner's own logo (Settings → shop profile) is separate and is never replaced by this mark.
