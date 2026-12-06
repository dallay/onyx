# Onyx desktop launcher — design notes

The launcher is the window Onyx shows while no vault is open: recent vaults on the left, the two
ways in on the right. This file records the token set it is built from, the measured contrast of
that set, and the screenshots that show it running.

## Tokens

One file: `desktopApp/src/OnyxTheme.kt`. Every colour, gap, radius and text style the launcher draws
comes from it — no component in `desktopApp/src` spells a colour out. `OnyxTheme(mode)` puts the
values in the composition; `main.kt` chooses the mode once, at the window, and every screen and
dialog inherits it. Material's own scheme is filled from the same tokens, so the vault screen and
Material components cannot introduce a colour of their own.

### Colour roles

| Role | Meaning |
| --- | --- |
| `window` | the window behind the main column |
| `sidebar` | the recent-vaults column, one step off `window` so the columns part without a shadow |
| `surface` | panels that lift off the window: the action surface, menus, dialogs |
| `surfaceMuted` | the second panel step: the mark's tile, the secondary button |
| `textPrimary` | the name of a vault, the title of an action, the wordmark |
| `textSecondary` | descriptions, the path of a vault, pane labels |
| `textTertiary` | section headers, version, footer note, an unavailable vault's path |
| `border` | hairlines: panel outlines, dividers, the column rule |
| `borderStrong` | the outline of a secondary button, where `border` would vanish |
| `hover` | a row under the pointer |
| `selected` | the selected row |
| `accent` / `accentPressed` | the one accent: the primary action, the selection marker |
| `onAccent` | the label on the accent |
| `focusRing` | the ring inside a keyboard-focused row or button |
| `dangerText` / `dangerSurface` | an unavailable vault, a failure message, the destructive menu item |

### Dark (the app's own look)

`window #17181B` · `sidebar #121316` · `surface #1E2024` · `surfaceMuted #23262B` ·
`textPrimary #ECEDEF` · `textSecondary #A6ABB2` · `textTertiary #8E939B` ·
`border #2C2F34` · `borderStrong #3A3E44` · `hover #202226` · `selected #272A2F` ·
`accent #A99BF7` · `accentPressed #9484E8` · `onAccent #14121F` · `focusRing #A99BF7` ·
`dangerText #F0A492` · `dangerSurface #2B2120`

### Light

`window #F7F7F8` · `sidebar #EFEFF1` · `surface #FFFFFF` · `surfaceMuted #F2F3F5` ·
`textPrimary #17181A` · `textSecondary #5B5F65` · `textTertiary #5F646C` ·
`border #DCDDE0` · `borderStrong #C3C5CA` · `hover #E8E9EB` · `selected #E2E3E7` ·
`accent #5B4BC4` · `accentPressed #4A3BAA` · `onAccent #FFFFFF` · `focusRing #5B4BC4` ·
`dangerText #A33A24` · `dangerSurface #FBEDEA`

### Spacing, radii, type

* Space: 2, 4, 6, 8, 12, 16, 20, 24, 32, 40, 56 dp (`OnyxSpace`, read as `Onyx.space.lg`).
* Radius: chip 4, control 6, icon 7, panel 10 dp (`OnyxRadius`). Nothing is pill-shaped and no panel
  exceeds 10 dp.
* Type: display 26/32 semibold, title 14/20 medium, body 12.5/18, caption 11.5/16,
  section header 10.5/14 with 0.7 sp tracking, badge 10/13, button 12.5/16 medium.
* Controls are 28 dp tall (6 dp vertical padding), rows 46 dp, the action surface 10 dp radius with
  a 1 dp border and no shadow.

## Measured contrast (WCAG 2.1, sRGB)

Ratios computed from the hex values above (`(L1+0.05)/(L2+0.05)`). 4.5:1 is the AA floor for body
text; every text token clears it on every surface it is drawn on, in both modes.

| Text token | on `window` | on `sidebar` | on `surface` | on `selected` | on `hover` |
| --- | --- | --- | --- | --- | --- |
| dark `textPrimary` | 15.15 | 15.86 | 13.93 | 12.29 | 13.60 |
| dark `textSecondary` | 7.68 | 8.04 | 7.06 | 6.23 | 6.90 |
| dark `textTertiary` | 5.75 | 6.01 | 5.28 | 4.66 | 5.16 |
| light `textPrimary` | 16.59 | 15.47 | 17.77 | 13.85 | 14.62 |
| light `textSecondary` | 6.00 | 5.59 | 6.42 | 5.01 | 5.29 |
| light `textTertiary` | 5.56 | 5.19 | 5.96 | 4.64 | 4.90 |

Other pairs that matter:

| Pair | Dark | Light |
| --- | --- | --- |
| `onAccent` on `accent` (button label) | 7.67 | 6.46 |
| `accent` on `surface` (accent used as text) | 6.77 | 6.46 |
| `dangerText` on `dangerSurface` (error note, badge) | 7.78 | 5.77 |
| `dangerText` on `sidebar` (badge on a row) | 9.23 | 5.74 |
| `textTertiary` on `surfaceMuted` | 4.91 | 5.36 |

Non-text separators are deliberately quiet: `border` on `window` is 1.32 (dark) / 1.27 (light) and
`borderStrong` on `surface` is 1.52 / 1.73. These are hairlines between panels that already differ
in luminance, not the boundary of an interactive control; the interactive boundaries (`selected`
rows, buttons) are carried by surface fill plus a 4.5:1+ label, and keyboard focus is `accent` at
7.37:1 (dark) / 6.04:1 (light) against the window.

## Screenshots

All captured from the running app (`./kotlin run -m desktopApp --compose-hot-reload`) through the
Compose Hot Reload MCP, except where a popup, a dialog or the window frame had to be included — the
MCP captures Compose content of the main window only, so those are screen captures of the window
region.

| File | What it shows |
| --- | --- |
| `launcher-before.png` | the launcher before this work, for comparison |
| `launcher-dark-default-1180x760.png` | the default window: sidebar, mark, action surface, footer |
| `launcher-dark-min-960x620.png` | the 960×620 minimum: nothing clips, the column stays centred |
| `launcher-dark-wide-1500x900.png` | widened: the sidebar keeps its width, the column keeps its measure |
| `launcher-window-chrome-macos.png` | the window frame: content under a transparent title bar, traffic lights live |
| `launcher-keyboard-focus.png` | ↓ ↓ from launch: the third row focused, ring only because a key was pressed |
| `launcher-context-menu.png` | the row's actions menu, opened from the ⋯ control |
| `launcher-context-menu-right-click.png` | the same menu from a right-click: it opens where the pointer was |
| `launcher-context-menu-keyboard-shift-f10.png` | the same menu from Shift+F10 on the focused row |
| `launcher-rename-dialog.png` | rename display name: path visible, folder untouched |
| `launcher-remove-confirmation.png` | removal confirmation that says nothing on disk is touched |
| `launcher-unavailable-error.png` | opening the missing vault: its own sentence, launcher still usable |
| `launcher-unavailable-state.png` | a vault whose folder was moved away, marked Missing |
| `launcher-after-double-click-open.png` | double-click on a recent vault: its notes are listed |
| `launcher-light-mode-1180x760.png` | the same window with the theme mode set to `Light` |

## What is deliberately not here

No settings dialog and no language switcher: there is no settings screen and nothing to switch
between, and a control that opens nothing is worse than its absence. No WebView, no Electron, no new
dependency — the mark, the folder glyph and the ⋯ are drawn with `Canvas`.
