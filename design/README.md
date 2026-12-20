# Onyx — design notes

Onyx draws one screen on every host it runs on: a macOS window and an Android activity compose the
same file (`sharedUI/src/OnyxScreen.kt`), and only the host-services contract below says what each
platform can do. This file records the token set the screen is built from, the measured contrast of
that set, the arrangement each width gets, and the screenshots that show it running.

## One screen, two hosts

The screen was a desktop file and an Android probe. It is now one implementation, so the two hosts
cannot drift:

```
sharedUI/src/   the whole screen: the state, the notes tree, the tabs, the note pane, the
                graph pane, the launcher, the dialogs, the theme, and the host contract
desktopApp/     the window: `main`, the macOS host services, the engine binary and `onyx serve`
                sessions, the folder chooser, the window chrome, the graph benchmark
androidApp/     the activity: the JNI session factory, the Android host services, the
                app-private vault the engine serves
```

`sharedUI` is a `kmp/lib` on `platforms: [android, jvm]`, and its `src` is compiled for both. Put
differently: every composable in `sharedUI/src` is what Android runs — there is no second copy of
the notes tree, the tabs, the note pane or the graph anywhere in the repository.

### The host-services contract

`sharedUI/src/HostServices.kt` names the six things that genuinely differ, instead of scattering
`if (isAndroid)` through composables:

| Contract member | Desktop (`DesktopHostServices`) | Android (`AndroidHostServices`) |
| --- | --- | --- |
| `chooseFolder(title, startIn)` | the platform's own chooser: `FileDialog` in directory mode on macOS, Swing's `JFileChooser` elsewhere, on the AWT thread | `null`, and `canChooseFolders = false` |
| `revealMenuLabel` + `revealInFileManager(path)` | "Reveal in Finder" / "Show in File Manager", then `open -R`, `explorer /select,` or `xdg-open` | `null`: app-private storage is not visible to a file manager, so no reveal control is drawn |
| `openUrl(url)` | `Desktop.browse`, falling back to the platform's opener | an `ACTION_VIEW` intent |
| `chrome` | macOS: content under a transparent title bar (34 dp top, 40 dp sidebar); elsewhere 12/20 dp | the status-bar inset, nothing else |
| `shortcutsUseCommand` | `true` on macOS, `false` elsewhere | `false`: Control, never Command |
| `engineNotice` + the injected `EngineSessionFactory` | locates `engine/target/release/onyx`, warns when it is older than the engine sources, spawns `onyx serve` per vault | loads `libonyx_cli.so` from the APK over JNI; nothing to be stale, so no notice |

Two rules follow from the contract rather than from a platform check in the view: a menu item for
an action a host cannot perform is never drawn (`revealActionLabel`), and the launcher shows
`folderPickingLimitation` where the folder picker would be.

### The two arrangements

`vaultLayoutFor(width)` chooses the screen arrangement; `backlinksPlacementFor(width)` keeps the
right panel from crowding the note:

* **≥ 720 dp** — a 44 dp activity rail, explorer or global-search sidebar (300 dp), and note workspace.
  Search replaces the explorer without closing the open note; `Cmd/Ctrl+O` remains the quick switcher.
  The backlinks pane starts closed; it overlays the workspace below 1008 dp and docks as a 300 dp side
  column at 1008 dp or wider. The note body is centered and capped at 680 dp; tabs span the workspace.
* **< 720 dp** — one pane at a time, chosen by a `Notes · Search · Note · Backlinks` strip under the
  vault bar. Search results show Markdown line excerpts; opening a note moves to the note pane. The
  same panes, state and actions remain available; only the arrangement differs.

Touch is not a second input path. Rows answer a tap, the tree row's menu opens on a long press as
well as on a right click, the palette is capped at 94 % of a narrow screen, and the note pane's
header actions wrap instead of overflowing. Nothing in the screen needs a hover to be usable:
tooltips repeat sentences the screen also says in full, and the graph's hover card is an extra over
labels that are drawn on the canvas anyway.

### What Android cannot do yet

* **No folder picker.** The platform hands an app a content URI, and the engine reads real files, so
  the vault lives in app-private storage (`filesDir/vault`), seeded from the APK's assets on first
  run. The launcher says exactly that in `folderPickingLimitation` instead of offering a button that
  cannot work.
* **No reveal.** App-private storage is invisible to a file manager, so the two menus that offer
  "Reveal" on the desktop draw no such item.
* **Shortcuts need a hardware keyboard.** `Ctrl+N`, `Ctrl+O`, `Ctrl+W` and the tab chords are wired
  through the same `handleAppShortcut`, but the activity installs no window-level key handler yet, so
  on a phone everything is reachable by touch instead — every action has a control of its own.
* **The engine library in the APK is older than the engine sources.** `create`, `rename` and `delete`
  answer `unknown command` and the dialog shows the engine's own sentence; `list`, `show`,
  `backlinks`, `search` and `graph` work. `bash tools/build-engine.sh` rebuilds all three hosts'
  artifacts, including `androidApp/jniLibs/arm64-v8a/libonyx_cli.so`.

## Tokens

One file: `sharedUI/src/OnyxTheme.kt`, shared by both hosts. Every colour, gap, radius and text
style the screen draws comes from it — no component in `sharedUI/src` spells a colour out.
`OnyxTheme(mode)` puts the values in the composition; each host chooses the mode once, at its root
(`desktopApp/src/main.kt`, `androidApp/src/MainActivity.kt`), and every screen and dialog inherits
it. Material's own scheme is filled from the same tokens, so the vault screen and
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

The `shared-screen-*` images are rendered offscreen by `desktopApp/test/SharedScreenRenderTest.kt`,
which composes the same `OnyxScreen` at the window and phone sizes and writes the images to
`$TMPDIR/onyx-screenshots/` — the arrangement proof, not a capture of the host's display. The
`android-*` images are `adb exec-out screencap` of the APK running on the emulator (Pixel 10 Pro XL,
API 37).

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
| `vault-properties-open.png` | the note pane: one tab, Properties expanded, every value shape |
| `vault-properties-collapsed.png` | the same note with Properties folded to one header row |
| `vault-note-tabs.png` | three notes open, the third tab active |
| `vault-bar-switcher-closed.png` | the vault bar: renamed vault, note count, one glyph switcher; no path on the bar |
| `vault-bar-switcher-open.png` | the switcher menu: All vaults, Reveal in Finder, Reopen, and the path as quiet text |
| `launcher-engine-stale-notice.png` | the bottom strip that names an engine binary older than its sources |
| `vault-graph-capped.png` | the graph view on a hub note: 10 neighbours drawn, the rest counted in the sentence above it |
| `vault-graph-neighbourhood.png` | a note with eight neighbours at every angle: every predicate reads horizontally, arrowheads on the target end |
| `vault-graph-neighbourhood-after-move.png` | the same eight-neighbour ring after the layout moved into `graphModel` — same positions, label sides, chips and legend, because the desktop pane and the iOS canvas now call one function (captured on a scratch vault with the same shape, since the original design vault is not on this machine) |
| `vault-graph-crowded.png` | the crowded case: ten neighbours, eleven edges, predicates slid along or beside their own line, the long one ellipsised |
| `vault-graph-canvas-paint.png` | the same picture after the drawing became one canvas pass: dots, rims, arrowheads, names and chips painted rather than composed — for comparison against the row above |
| `vault-graph-node-opened.png` | the same graph after a click on a node: that note's tab is open and the ring re-centred on it |
| `vault-graph-zoomed.png` | one zoom step in, from the toolbar's `+` |
| `vault-graph-panned.png` | the view panned: the note titles crowd the pane's own edge |
| `vault-graph-reset.png` | Reset view: the framing the layout chose, and the control disabled again |
| `vault-graph-isolated.png` | a note with no relationships: one sentence, and no controls for a picture that is not there |
| `vault-graph-self-link.png` | a note that only links to itself: one sentence, no second node |
| `vault-graph-back-to-note.png` | back on the document from the same toggle: tabs, Properties and Links untouched |
| `desktop-whole-vault-5000.png` | the whole vault, 5,000 notes and 7,249 relationships: the pane's `Vault` mode, its legend, the caption with the vault's own counts, and the engine's layout drawn by the same canvas — smaller dots and a coarser name grid, because a neighbourhood's dot size hides everything at this density |
| `desktop-whole-vault-15000.png` | the same view at 15,000 notes and 21,749 relationships, the largest size measured: still one canvas pass, and the caption says both counts |
| `vault-create-before.png` | the launcher at the start of the live session, still running a release engine older than the sources that added `create` — the strip that asked for the rebuild |
| `vault-create-dialog.png` | the create form: title focused, Type pre-filled with the vault's commonest kind (`Project`), one optional tags field |
| `vault-create-filled.png` | the same form filled in: a title, the suggested type, two comma-separated tags |
| `vault-create-opened.png` | after Create: the new note is listed at the root of the tree, its tab is active, and the pane shows its tags, Properties and empty body |
| `vault-quick-switcher-open.png` | the palette from `Cmd+O`: the search field focused and the one sentence that says what to do |
| `vault-quick-switcher-results.png` | four matches for `pro`, each with its title and `kind · path` |
| `vault-quick-switcher-no-match.png` | a query that matches nothing: the palette says so and stays open for the next keystroke |
| `vault-quick-switcher-opened.png` | a note opened from the palette in a tab, with its backlinks |
| `vault-quick-switcher-focus-restored.png` | after Escape: the palette is gone and the keyboard ring is back on the note row it came from |
| `vault-note-rename-delete-actions.png` | the note pane's `Rename` and `Delete` beside `Edit body`; no dialog stands between the user and either |
| `vault-rename-dialog.png` | **out of date** — captured while a rename changed only the `title`. The dialog now says the file takes the new name and the notes that link here are rewritten; re-capture before using this row. |
| `vault-rename-broken-links-notice.png` | **out of date** — captured while a rename left the notes that linked here untouched. The window now moves the file, follows it with the tab, and shows `Renamed …; N notes updated.`; re-capture before using this row. |
| `shared-screen-desktop-launcher.png` | the launcher, rendered from the shared screen at 1180×760 |
| `shared-screen-desktop-window.png` | the desktop's three panes: tree, note (tab, Properties, rendered body, Links) and backlinks |
| `shared-screen-android-phone-layout.png` | the same screen at 412×915: one pane at a time, the `Notes · Note · Backlinks` strip, wrapping actions |
| `shared-screen-phone-quick-switcher.png` | the palette on a phone: capped at 94 % of the width instead of a fixed 560 dp |
| `android-vault-notes-tree.png` | **the real screen on Android** (Pixel 10 Pro XL, API 37): the seeded vault open, the note tree |
| `android-vault-note.png` | the same app: a note rendered, its tab, the `Note · Graph` switch, Properties, body and Links |
| `android-vault-graph.png` | the graph on a touch screen: neighbourhood drawn, legend, zoom and reset controls |
| `android-note-row-actions.png` | a long press on a tree row: `Rename…` and `Move to trash` |
| `android-create-note-engine-rejects-create.png` | the create form with the shipped engine's own sentence: it predates the command |
| `vault-note-deleted-to-trash.png` | after `Delete` on the open note: its tab closed and the tree is one row shorter; the file itself is under `<vault>/.trash/<timestamp>-k1.md`, bytes intact |

## Notes pane: properties and tabs

Two additions to the pane that reads a note, both inside the token set above: no new colour, gap,
radius or type style.

### Properties

The frontmatter the engine publishes with `show` is drawn as a collapsible **Properties** section
between the note's header and its body — above the prose, where a desktop notes app puts metadata.

* One row per key, in the order the engine published (it sorts by key), the key in `textSecondary`
  on the left and the value on the right.
* Values are drawn by the shape YAML gave them: a string as prose, a number and a boolean as written,
  a list as `surfaceMuted` chips that wrap, a nested mapping as one compact `{key: value}` line, and
  YAML `null` as quiet `null`. The decode step keeps the shapes (`NotePropertyValue` in
  `sharedLogic`), so nothing is flattened to text and re-parsed.
* An `http`/`https` string is an underlined accent and opens in the system browser; the same is true
  of a URL inside a list chip.
* Rows are weighted, so a long value wraps inside the pane and never widens it.
* A note without frontmatter draws no Properties section at all.
* **Expanded by default for a short block, collapsed for a long one.** Up to
  `PROPERTIES_EXPANDED_MAX_KEYS` (8) keys the section opens, because the data is the point of the
  section; past that it starts folded, because a wall of metadata would push the note itself off the
  first screen. Either way the header says how many keys are inside, so nothing is hidden without
  saying so.
* The user's own toggle wins and is remembered **per note for the session** (`OnyxDesktopState`),
  across tab switches and reopening the vault.

### Tabs

The pane holds several notes at once. The strip sits under the pane header: the title, a close
control built from the existing glyph button, and a 2 dp `accent` underline on the active tab over
`selected`. It scrolls sideways instead of squeezing titles.

* Opening a note from the tree, a wikilink or a backlink opens a tab, or focuses the tab that already
  holds it.
* Closing the active tab activates the tab on its right, or the one on its left when it was last;
  closing the last tab returns the pane to `Select a note to read it.`
* Shortcuts, read at the window so no control can swallow them: `Cmd+W` / `Cmd+Shift+[` /
  `Cmd+Shift+]` on macOS, `Ctrl+W` / `Ctrl+Shift+Tab` / `Ctrl+Tab` elsewhere.
* The unsaved-draft rule is the one the state already had: closing the tab of the edited note is
  refused with an inline message and nothing moves. A tab that is not the edited note carries no
  draft, so closing it takes nothing away.

## Note pane: the local graph

A second view of the same pane, switched by a two-label control in the pane header beside the
editor's own controls. It is the **neighbourhood of the selected note** — what it links to and what
links to it — never the vault: an unfiltered `graph` payload is tens of megabytes on a real vault,
while one note's answer is tens of edges. The query is always `graph <note> --direction both`.

### The model

`graphModel/src/LocalNoteGraph.kt` holds the whole picture as data: `LocalNoteGraph` with
`LocalGraphNode`s (note, position, label side, focused, unknown) and `LocalGraphEdge`s (source,
predicate, target). `localNoteGraph(focus, edges, knownNotes, cap)` assembles it and `OnyxDesktopState`
owns the query, its own generation and the `NotePaneMode` switch. Nothing in the drawing layer
decides what is in the graph.

The file lives in `graphModel` rather than in `sharedUI` for one reason: `sharedUI` is Compose-only
(`platforms: [android, jvm]`), and the iOS app draws this picture in SwiftUI over Kotlin/Native. With
the layout in the shared model, the desktop pane and the iOS canvas call the same function — there is
no transcription to keep in step, and the layout's tests run against the code both hosts link.
* **One node per note, one edge per triple.** Identity is the note's path (its title only when the
  payload names it without one), so two spellings of the same note are one node. An edge is
  `source → predicate → target` compared without case, so a frontmatter relation and the same `[[…]]`
  in the body are one edge and never two.
* **A self-link is a loop**, drawn above the focused node: it never becomes a second node and never
  counts as a neighbour.
* **An unknown neighbour** — a payload without a path, or a note the current listing does not hold —
  is still drawn, hollow, and is not clickable.
* **The cap is 10 neighbours**, chosen in the pane's own order (title without case, then path), so the
  same vault always yields the same picture. What was left out is counted in `neighbourCount` and
  said in a sentence above the canvas; a silently truncated graph would be a lie about the note.
* **The layout is deterministic**: the focus at `(0.5, 0.5)` of a unit square, the neighbours on an
  ellipse of `0.36 × 0.30` around it, starting at the top and going clockwise, each label on the side
  that faces away from the centre. No simulation, no jitter, and resizing the pane only rescales.
  At 10 neighbours and 13 edges the whole function measures **15–23 µs** per call (JVM, warm); a
  four-neighbour graph is **6–8 µs**.

### The renderer

The drawing is its own module, `graphCanvas`, and knows nothing about notes, vaults, kinds or this
app. Its public surface is a generic picture: `GraphNode` (an `id`, a `label`, a `styleKey`, a
`GraphPoint` position, the side its label is drawn on, whether it is focused, whether it is a
placeholder and one line of `detail` for the hover card) and `GraphEdge` (`sourceId`, `targetId`, an
optional `label`). `GraphStyle` supplies every colour — the node colour arrives through the caller's
own `colorOf(styleKey)` — plus the four type styles, so the module owns the drawing and the app owns
the look. Positions are inputs; the module never computes a layout.

One composable draws it: `GraphCanvas(nodes, edges, style, state, onNodeActivate, onNodeHover, …)`.
It owns the pan and zoom (`GraphCanvasState`, `GraphViewport`), reset, hit testing, the canvas focus
ring and its keyboard handling, the edges and arrowheads, the node dots, the labels, the predicate
chips and the hover card. The maths is plain functions with tests in the module's own source set:
`graphFrame`/`GraphFrame.place`, `GraphViewport.zoomed`, `.zoomedAbout`, `.pannedBy`, `hitTest`,
`labelHitTest`, `titleRect`, `predicateChipCandidates`, `placePredicateChips`,
`visiblePredicateChips` and the scene.

**Everything on the pane is paint, and the maths is shared.** `graphModel` plots a `GraphScene` for
one viewport — every node, edge and label the pane shows, already projected into pixels, arrowheads
included, culled to the pane and written into flat arrays it fills again instead of reallocating — and
`graphCanvas` draws that scene in a single canvas pass: one batched call per kind of dot, one per kind
of edge, a `drawText` per name that survives culling. There is no composable and no text element per
node, which is what the first scale measurement found to be the renderer's floor: ten microseconds a
node, whatever the viewport showed. A canvas on Android, a Skia canvas on the JVM and a SwiftUI canvas
on iOS draw exactly the same arrays and the same arrowhead geometry, so the drawing layer is the only
part a platform has to write. The measured result of that change is in
[`docs/graph-scale-measurements.md`](../docs/graph-scale-measurements.md): 13.7 → 58.7 fps at 1,000
nodes, 0.8 → 51.7 at 5,000, 0.1 → 20.8 at 15,000.

Why the boundary exists: the graph is going to change — forces, semantic zoom, larger data — and none
of that should reach into the window. The renderer can be replaced behind `GraphCanvas`, and the
layout can change behind `localNoteGraph` in `graphModel`, without either knowing about the other.

`sharedUI/src/NoteGraphPane.kt` is what is left on this side: a **thin adapter**. It keeps the
pane's sentences (no note selected, a failed query, an empty neighbourhood), the legend and the zoom
controls, and it translates in both directions — `LocalGraphNode.toGraphNode()` strips the note down
to the renderer's generic shape, `graphStyle()` takes the colours, type and radii from the window's
own tokens (including the palette behind `colorOf`), and `onNodeActivate` maps an activated node back
to the note it came from. No drawing and no hit testing is left in it.

### The pane

* The canvas draws the edges and an arrowhead at the target end, so direction is visible without a
  legend. Predicates are **flat horizontal chips**, never rotated with their edge, each on a chip of
  the window colour that masks the line beneath its words. Nodes are dots coloured by `kind`; the
  focused note is larger, filled with the accent and ringed; the node under the pointer gets a ring
  and raises its edges.
* A predicate chip starts at 60% along its edge: it slides **along its own line** first, then beside
  it, in half-chip steps, and never lands on a node, a drawn title or another chip. Two edges that
  leave the centre close in angle therefore get two readable labels instead of one over the other. A
  chip near the pane's edge is nudged inside rather than clipped, and one whose line has been panned
  clear out of the pane is not drawn at all.
* Chips are placed when the view **comes to rest**, not on every frame: at most `GRAPH_CHIP_LIMIT`
  (36) of them, for the edges the pane shows, with the obstacles binned in a grid so a candidate
  corner asks only about the cells it lands on. While the view pans, the placement made at rest slides
  with the picture (a pan moves everything, chips included); while it zooms, the chips wait — a box
  measured at one scale is not the box at another — and reappear when it settles.
* A predicate wider than 84 dp of text is ellipsised; the whole of it is on a tooltip, so shortening
  costs a hover and not the text. Ten neighbours and eleven edges still read at the default window
  size: each chip takes its own line where it can and its own lane where it cannot, and stays inside
  the pane.
* The palette is derived from the tokens, never invented: the accent, then the accent taken towards
  `textPrimary`, `textSecondary`, `dangerText` and `borderStrong`, sampled across the kinds on screen
  so a graph with more kinds than usual still tells them apart. The legend names every kind drawn.
* A title is paint, laid out once by the text measurer and drawn where the geometry puts it, but it
  is still a target: a click on a name opens its node and hovering a name raises its edges, because
  the canvas asks the model which label box the pointer is in. The full title of the node under the
  pointer is a card in the pane's corner, because a label is ellipsised to 96 dp.
* A name is drawn only where it does not land on one already drawn: at a whole vault, fifteen thousand
  fixed-size names are a smear, and eight hundred readable ones are the picture. The test is an
  occupancy grid at 8 dp taken in node order, so the focused note keeps its name first; at a
  neighbourhood of a dozen notes nothing is culled and the pane looks exactly as it did.
* Keyboard and screen reader reach every node without an element per node: `Tab` and `Shift`+`Tab`
  walk the nodes (a ring marks the one the cursor is on), `Enter` or `Space` opens it, `Escape` drops
  the cursor, and each node is a named accessibility action on the canvas itself. The tooltip for a
  shortened predicate follows the pointer on the canvas rather than belonging to a chip element.
* Pan and zoom: drag to pan, wheel or pinch to zoom around the pointer, `← ↑ → ↓` to pan and `=`/`-`
  to zoom from the keyboard, `0` to reset; a **Reset view** button, a `−` and a `+` are real focus
  targets, and the canvas publishes a scroll action so the view can be moved without a pointer at all.
  The canvas takes the keyboard when the pane opens and draws the focus ring while it has it, which is
  why the graph area carries an accent frame in the screenshots.
* A re-centre is a new note in the middle, so the pan and zoom are dropped with it; the same view
  state is shared with the toolbar, so the two cannot disagree about whether the view has moved.

## iOS: the same graph, drawn by SwiftUI

The note screen has the same two views as the pane: **Note** and **Graph**, switched by a segmented
control in the pane header, above the content. It is the model's state (`OnyxModel.notePaneMode`),
not a view's, exactly as it is the window's state on the desktop — so opening a note from a node keeps
the graph on screen, centred on the note that was opened, instead of dropping back to the document.
The query is the same one: `graph <note> --direction both`.

**What draws it.** `iosApp/module.yaml` links `//graphModel` over Kotlin/Native, and the SwiftUI canvas
(`iosApp/src/GraphView.swift`) draws what that module computes. Nothing about the picture is decided
in Swift: `localNoteGraph` for which notes are in it and where each sits, `graphMetrics(densityScale:)`
(at density 1, because SwiftUI's points are already device independent), `graphFrame(size:metrics:)`,
`GraphScene.plot` for the culled, projected scene — dot positions and radii, edge ends, the three
corners of every arrowhead, label boxes and their visibility — `hitTest` and `labelHitTest` for a tap,
`GraphViewport.pannedBy` / `zoomedAbout` / `zoomed` / `isMoved` for the view, and `planPredicateChips`
for the predicates' boxes and corners. The node colours, the legend order and the six-colour palette
are the app's own, derived from the system's semantic colours the way the desktop derives them from
`OnyxColors`.

**The frame path.** One `Canvas`, as on the desktop: dots batched into one path per kind, the quiet
edges and the raised ones into one path each, names drawn as text in the same pass — no view and no
text element per node. A frame reads the model's flat arrays directly (Kotlin/Native exposes them as
primitive-typed arrays, not boxed numbers), and everything expensive is hoisted off it: the Kotlin
`GraphNode`/`GraphEdge_` lists and the node lookup are built once per picture, each name is fitted to
its 96 × 16 pt box once per picture, and the predicate chips are placed only when the view comes to
rest — a pan slides the plan it already has, a zoom shows none until it settles.

**What the phone does not have.** A pointer, so nothing is raised until something is hovered: the
edges of the node under a pointer (on an iPad with one) and its name and chips are drawn raised, and
with no pointer the picture is the quiet one. A tip for a shortened chip is not offered — a touch has
nothing to rest on it. The keyboard is the platform's own: `← ↑ → ↓` pan, `=`/`-` zoom, `0` resets
while the canvas has focus, and every note on the pane is a named VoiceOver action on the canvas
rather than an element per node, which replaces the desktop's `Tab` cursor.

**The one standing cost, removed.** Both adapters that used to be written twice are the model's now.
The neighbourhood — which notes are drawn, the ring they sit on, their label sides, the 10-neighbour
cap — is `localNoteGraph` in `graphModel/src/LocalNoteGraph.kt`, called here and by the desktop pane.
The chip half that needs text measurement is split where the platform really is: `planPredicateChips`
in `graphModel/src/PredicateChips.kt` chooses the candidates, anchors them at 60% along their lines,
collects the obstacles and places the chips, and the host supplies one thing — a way to measure a
predicate into a box (`UIFont` here, a Compose `TextMeasurer` on the desktop). What is left in Swift
is the measurement and the paint, and both hosts draw exactly the chips the one plan placed.

| File | What it shows |
| --- | --- |
| `ios-launcher.png` | the launcher on a fresh install: the mark, the name, the one panel that opens the vault the app ships, and the sentence where a folder picker would be |
| `ios-launcher-recent-vault.png` | the launcher after that vault was opened: the same panel, and the recent vault below it with its label and its path |
| `ios-vault-notes.png` | the note list: the vault's own name as the title, the search field over the engine's `search`, the create action, the vault bar with the path and the note count, and the vault's three notes |
| `ios-note-pane.png` | the note screen's document view with the Note/Graph switch above it: its title, body, links and backlinks, untouched by the graph |
| `ios-graph-light.png` | the graph of *Bienvenido*: two `LINKS` edges with arrowheads at the target end, a chip masking its own line, the legend, the `−`/`+`/Reset view controls |
| `ios-graph-dark.png` | the same picture in dark mode: every colour is a semantic one, resolved per appearance |

These were captured from the running app on an iPhone 18 Pro simulator. This environment has no way
to inject touches (no Simulator window to click in, no touch automation installed), so the screens
were reached through a developer entry point rather than by hand: launching with `--graph-screen`
opens the first note's graph, and `--note-screen` opens the note. It is `GraphScreenshotRoute`, no
menu item, no button, no flag in the model, and it takes the same path a person does (select the
note, then switch the pane). The whole route is inside `#if DEBUG`, so a release build compiles none
of it and a launch argument cannot open a screen there. Drag, pinch, tap on a node and the keyboard
were therefore **not** verified by hand.

### The launcher, and creating, renaming and deleting a note

With no vault open the app shows the launcher the desktop shows, in one column because a phone has
one: the mark and the name, the panel that opens a vault, and the recent vaults under it. Tapping a
recent row opens it; a row whose folder is gone says **Missing** and can be swiped away; opening a
vault that fails puts the engine's own text in the banner rather than leaving an empty note screen.

It offers one way in, because that is the one this platform has: a vault lives in the app's
Documents folder. Picking a folder from Files or iCloud Drive needs a security-scoped bookmark and a
place for the engine to keep it, so it is a feature of its own — the panel says so where a person
would look for a picker, which is the rule `HostServices.folderPickingLimitation` already states for
Android.

**Where the rules live.** The launcher's recents used to be `sharedUI`'s, a JVM-only Compose module
iOS cannot link. The Compose-free part is now `sharedLogic/src/RecentVaults.kt`: the ordering, the
deduplication by normalised path, the 8-entry cap, the display-name override and its fallback to
the folder name, the availability states and the `recent-vaults.properties` codec. **All three hosts
call it**: the iOS launcher directly, and the desktop and Android through the one thing they have
that a string path does not — `sharedUI`'s `RecentVault(path: Path, displayName)`, a facade whose
labels are the shared rules and whose store is the shared codec. There is one implementation of each
rule; the desktop keeps only the `Path` its rows open and reveal. The iOS app keeps its list in
`Documents/recent-vaults.properties`, in the format the desktop and Android already write, so it can
be read — or cleared — by hand.

**The note's own lifecycle** is on the note and on its row: create from the list's `+` (a title, a
type pre-filled with the vault's commonest kind, optional tags; the created note opens), rename from
a row's swipe or the note's menu (seeded with the current title, and the count of rewritten links is
left as a quiet line), and delete from either place — to `<vault>/.trash`, with nothing asking
first, because the engine moves the file instead of destroying it. A delete closes the note if it
was open; a rename moves the pushed screen and the row to the new path. The search field is the
platform's natural one (`.searchable`) over the engine's own `search`, with a 140 ms pause so a word
is one request.

| File | What it shows |
| --- | --- |
| `ios-launcher.png` | a first launch: the mark, the name, the panel that opens the vault the app ships, and "No vault has been opened yet" |
| `ios-launcher-recent-vault.png` | the same launcher after the vault was opened, with the remembered row |
| `ios-launcher-missing-vault.png` | a list whose newest entry points at a folder that is gone: the row says **Missing**, and the vault that is still there is drawn without a mark |
| `ios-vault-notes.png` | the note list with its search field, its create action and the vault bar |

The launcher pictures are also reached through `GraphScreenshotRoute`, by `--vault-screen`, which
opens the first recent vault the way a tap does and stops there. The create, rename and delete
flows themselves were **not** touched by hand: this environment has no way to inject touches, so
their gestures (swipe, sheet, keyboard in a field) and the pictures they would produce are unverified
here — what is verified is everything under them: the engine calls, the shared rules, and the states
the screen draws from.

## The vault bar

The bar above the three panes names the open vault; it does not hold a path. A vault path is
reference data, not an input: editing text to change vault is a poor affordance, and a field that
wide dominates chrome that exists only to say where you are.

* The primary label is the vault's **display name** — the recent-list name when the vault has one,
  else the folder's own name — in `textPrimary` over `surfaceMuted`, with the **note count** beside
  it in `textTertiary`. Nothing else is on the bar: no wordmark, no second row.
* The **full path is not a field**. It is on the label's tooltip and in the switcher menu, where it
  is a non-interactive line of `textTertiary` under a hairline.
* The switcher is one compact glyph button (`DisclosureGlyph` in `OnyxGlyphButton`, the family the
  tab's cross and the sidebar's ⋯ already use) at the trailing edge. It opens a menu with
  **All vaults** (back to the launcher), **Reveal in Finder** / **Show in File Manager**, **Reopen**
  (re-read the vault from disk) and the path.
* It is keyboard reachable: the button is focusable and carries the `focusRing`, Enter or Space
  opens the menu, Escape closes it.
* Height is one line of 22 dp control plus `space.sm` above and below; the bar is `surfaceMuted`
  closed by the same hairline divider the panes use, so the note keeps the highest contrast on
  screen. Reopen is disabled while a query runs or a draft is open — the two cases where the old
  button was disabled and the state would refuse the move with a sentence.
* Everything behind it is untouched: the tree, the tabs, the Properties section and the draft rule
  behave exactly as before.

## The engine binary must not go stale silently

The desktop app runs `engine/target/release/onyx` as a child process, and `locateOnyxBinary` prefers
that binary over the debug one. Only `cargo build --release` rewrites it, so editing the engine and
starting the app used to run a binary from an older commit: a protocol field added since then simply
did not arrive, and the window looked broken — a missing Properties section — while the code was
right.

Two changes close that hole.

1. **The build script builds it.** `tools/build-engine.sh` (renamed from `build-mobile-libs.sh`, which
   no longer described it) builds the Android library, both iOS archives **and** the host release
   binary the desktop app runs. It then applies the same freshness rule the app applies, so a build
   that leaves the binary older than its sources fails instead of shipping.
2. **The window says so once.** At launch the app resolves the binary exactly as the session factory
   does, then compares **modification times**: the binary's mtime against `engine/Cargo.toml`,
   `engine/Cargo.lock`, `build.rs` when present, and every `*.rs` under `engine/src` (a depth-bounded
   walk of `src/` only, so `target/` is never touched). No hashing, no process, one pass on the UI
   thread at startup.

When the binary is older than the newest of those files, a dismissible strip appears along the
**bottom** of the window — the one edge neither screen competes for — in `surfaceMuted` with
`textSecondary` caption text, naming the binary, the newer source and both ways to rebuild
(`cargo build --release --manifest-path engine/Cargo.toml`, or `bash tools/build-engine.sh` for every
host at once). It is not a dialog and not a crash: the app keeps running the binary it found, so the
cost is the missing feature and the notice. Dismissing it, or rebuilding and relaunching, is the end
of it — the binary is resolved once per launch, so the notice cannot repeat.

A binary outside an `engine/` checkout — an installed one, or one named by `ONYX_BIN` from somewhere
else — has no sources here to be wrong about, and is never reported as stale.

## Creating a note and the quick switcher

Two ways into the vault that were missing: writing a new note, and jumping to one that exists.
Neither adds a colour, a gap, a radius or a type style — both are built from the tokens above.

### Creating a note

The Notes header gained **New note** beside **Refresh** (`Cmd+N` / `Ctrl+N` do the same), which
opens a small dialog: a title, a type, and one tags field. The form holds only the text; the state
owned by `OnyxDesktopState` does everything else, so the window cannot create a note in a way the
JVM state tests do not cover.

* **Type starts on the vault's own habit.** It is pre-filled with the kind this vault uses most
  (`Project` in the screenshot), and `Note` when the vault is empty or has no usable kind. The field
  stays editable, because kinds are open in this engine.
* **The engine writes the file.** The dialog sends `create`; the engine calls the same
  `create_note_at` the CLI's `new` uses — id-named file, atomic write, `id`/`title`/`type`/`tags` in
  the frontmatter — and answers with the note in the `show` shape. Nothing is written by the client
  and nothing is parsed back from disk to guess the result.
* **A blank title is refused before any request.** The form shows `A note needs a title.` under the
  fields and the title keeps the focus. A duplicate title is deliberately *not* checked: the file is
  named by its id, so two notes may share a title and both keep their own path.
* **Success opens the note.** The listing is re-read first, then the new note opens in a tab, so the
tree gains it in the folder its path names — the notes root for a created note — and the note pane,
  Properties included, comes from the engine's own answer rather than a second `show`.
* **Failure is text, never a dialog stack.** The form stays open with the engine's message in
  `dangerText` under the fields (for example `The engine rejected create: A note needs a type`), the
  title is not lost, and no tab is opened.

The form belongs to the same unsaved-draft rule as the rest of the window: while a body is being
edited, opening it is refused with a sentence instead of dropping the draft.

### The quick switcher

`Cmd+O` on macOS, `Ctrl+O` elsewhere — and the same state is reachable from the palette's own API —
opens a 560 dp palette under the vault bar, over a 60% scrim, with the search field already focused.

* **Typing asks the engine after a pause.** `QUICK_SWITCHER_DEBOUNCE_MS` (140 ms) turns a word into
  one `search` request; an empty field is answered locally with a sentence rather than a query.
* **Only the newest query may publish.** Every keystroke and every close moves a generation on, so a
  slow answer for `alp` cannot land in a list now showing `bor`. The search runs on `Dispatchers.IO`,
  so a large vault never holds a frame, and the palette has its own `quickSwitcherBusy`, independent
  of the note query's `busy`.
* **Rows read like the tree.** Title first, then `kind · path`, in the shared vault order.
* **Keyboard.** Down and Up wrap through the results, Enter opens the highlighted note in a tab (or
  focuses its tab) and closes the palette, Escape closes it and the note tree takes the keyboard
  back, with the ring on the row that was selected. Clicking a row is the same outcome as Enter.
* **Nothing to show is still an answer.** `Type to search the notes of this vault.`, `Searching…`,
  `No notes match "…"` and the engine's own failure text are the four states; none of them leaves a
  stale list on screen.

Verified live, from the running app, with real keyboard events: `Cmd+O` opened the palette, `pro`
typed as keystrokes produced four results, Down then Enter opened `Perfil` in a second tab and
expanded its folder, and Escape closed the palette with the ring back on a note row (after which
Down and Enter from the tree opened `Kotlin`).

## Renaming and trashing a note

Two actions on the note, both inside the token set above and neither behind a confirmation.

* **Rename** is in the pane header and in the note tree's right-click menu, seeded with the title the
  note has now; `F2` opens the same dialog. It changes the `title` of the frontmatter and nothing
  else — same file name, same id, every other key byte for byte — and it does **not** rewrite the
  `[[links]]` of other notes. The dialog says so, and the state's re-listed tree and edited tab come
  from the engine's own answer, so the window never shows a title the file does not have.
* **Delete** is in the pane header and in the row menu, and `Cmd+Backspace` / `Ctrl+Backspace` runs
  it wherever the keyboard is. It moves the file to `<vault>/.trash/<timestamp>-<relative path>` and
  keeps the bytes: nothing is destroyed, which is why nothing asks. The tab strip drops every tab
  that showed the note, the listing is re-read, and the trash is a dot-directory the indexer skips,
  so the row leaves the tree, the graph and the search in the same answer.
* **The broken count is a notice, not a dialog.** When a rename leaves notes with a link that no
  longer resolves, the count is a `surfaceMuted` strip under the error banner with its own dismiss
  control. Two failed writes are the only ways either action speaks above the panes, and both leave
  the note exactly as it was.
* **The editor keeps its keys.** While a body is being edited, `Backspace` and `F2` belong to the
  text field; the pane's controls explain the refusal instead of eating a keystroke meant for prose.

Verified live, from the running app, on a scratch vault of three notes: `Rename` on `Kotlin`
(`k1.md`, id `kotlin`, `status: active`, `tags: [language]`) to `Kotlin JVM` changed one frontmatter
line, kept the id, the path and the body, left the two notes that link to it untouched, and showed
`2 notes now have a link that no longer resolves.`; `Delete` on the same note closed its tab, took
the row out of the tree, and left `<vault>/.trash/<timestamp>-k1.md` with the renamed bytes, while
the engine's own `search` on that vault returned nothing for its body.

## What is deliberately not here

No settings dialog and no language switcher: there is no settings screen and nothing to switch
between, and a control that opens nothing is worse than its absence. No WebView, no Electron, no new
dependency — the mark, the folder glyph and the ⋯ are drawn with `Canvas`.
