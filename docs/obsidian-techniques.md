# Obsidian techniques: graph view and note rendering

Status: observed, not measured
Date: 2026-12-07
Target: Obsidian 1.15.1 (build 1.15.1), Electron 43.8.9, macOS arm64
Purpose: answer the questions that would change our own design, and record where we already do
better. Nothing here is a benchmark of Obsidian: it is a reading of the shipped renderer, and every
claim is tagged with whether it was **read out of the bundle** or **inferred** from what was read.

## Provenance and method

| | |
| --- | --- |
| App version | `CFBundleShortVersionString` = `1.15.1`, `/Applications/Obsidian.app/Contents/Info.plist` |
| App manifest | `"version": "1.15.1"` in `Resources/obsidian.asar` → `package.json` |
| Electron | `CFBundleShortVersionString` = `43.8.9`, `Frameworks/Electron Framework.framework` |
| Renderer bundle | `Resources/obsidian.asar`, 368 members, 24.6 MB; `app.js` 3,365,654 B, `sim.js` 17,868 B, `worker.js` 197,865 B, `app.css` 600,178 B |
| Third-party versions named in the bundle | PixiJS **7.2.4** (loaded as `/lib/pixi.min.js?7.2.4`) |

The bundle is **not** protected: `obsidian.asar` is a plain unpacked ASAR (an 8-byte prefix, a JSON
directory listing each member's size and offset, then the member bytes) and the code inside is
minified but not encrypted or bytecode-compiled. No decompiler was needed and none was used.

How the observation was made, with commands:

1. Version numbers: `plutil -extract CFBundleShortVersionString raw Info.plist` on the app's and
   Electron's plists; `cat` of `Resources/obsidian.asar`'s `package.json` after extraction.
2. Extraction, **outside the repository** into a fresh `mktemp -d /tmp/obsidian-re.XXXXXX`: a ~30-line
   Python script read the ASAR header (`struct.unpack('<I', …)` for the pickle sizes at bytes 8 and
   12, `json.loads` of the header, then `seek(base + offset)` per member). Nothing was copied into
   this repository, and the app was opened read-only.
3. Reading: `grep -o` for literals, then a ~20-line reformatter that inserts newlines at `;`, `{` and
   `}` outside string literals, so a 3.4 MB bundle can be read as a few thousand lines. This is a
   statement-level prettifier, not a decompiler: identifiers stay minified, so every claim below is
   anchored on a **string literal or a numeric constant** that survives minification, named in the
   text, and re-findable after an update.
4. The embedded WebAssembly module was base64-decoded from `sim.js` and its section table parsed
   (3322 bytes; exports only — the module was not decompiled).

To re-find any claim in a future version, search the extracted bundle for the quoted literal:
`new Worker("/sim.js"`, `"Graph Worker"`, `"/lib/pixi.min.js?7.2.4"`, `"parseSections"`,
`"SharedArrayBuffer"` (in `main.js`), `.graph-view.color-line` (in `app.css`).

**What was not done:** the application was not launched, no vault was created, no frame was timed,
and the WebAssembly module was not decompiled. The last section lists what that leaves open.

## The five findings that matter most

Summarised first because everything else is detail:

1. **The layout simulation runs in a Web Worker, with its hot kernels compiled to a 3.3 KB WebAssembly
   module**, and node positions come back over a `SharedArrayBuffer` with a version counter — no
   per-frame copy. (Read.)
2. **The graph renderer is one PixiJS WebGL stage with one `Graphics` per node and one `Sprite` per
   edge**, culled per frame by AABB against the viewport, with node objects created lazily a few dozen
   per frame in order of distance from the viewport centre. (Read.)
3. **Labels are decluttered by zoom alone** — `alpha = clamp(log2(scale) + 1 − threshold, 0, 1)` — with
   no collision test at all. Node radius is *not* sent to the simulation; collision uses a fixed
   radius of 60 world units. (Read.)
4. **Markdown is parsed in a second worker into a list of per-block HTML sections**, and the reading
   view re-renders by comparing section HTML strings and reusing the DOM of every section that did not
   change, mounting at most 5 ms of new DOM per frame, and detaching sections far from the viewport.
   (Read.)
5. **Everything stops when nothing changes**: the renderer halts its rAF loop after 60 idle frames, and
   the simulation halts itself when its alpha decays below 0.001 — about 4 seconds after a change.
   (Read.)

## Graph view

### The split: a worker for layout, the main thread for drawing

Observed, in `app.js` (search `"Graph Worker"`):

- Each graph view constructs `new Worker("/sim.js", { name: "Graph Worker" })` and keeps it for the
  view's lifetime; `destroy()` calls `worker.terminate()`.
- The scene is one PixiJS `Application` (`{ view, antialias: true, backgroundAlpha: 0, autoStart: false }`)
  drawn into a `<canvas>` that fills the view, with a second transparent canvas on top receiving the
  raw wheel and mouse-move events (`renderer.events.setTargetElement(interactiveEl)`).
- `autoStart: false` plus an explicit `requestAnimationFrame` wrapper (`function F6(o,t){let e=o.requestAnimationFrame(t); return ()=>o.cancelAnimationFrame(e)}`)
  means the frame clock belongs to the view, not to Pixi.
- Pixi is loaded lazily by URL (`Cd("/lib/pixi.min.js?7.2.4")`) and the view waits on that promise
  before creating the stage; the whole stage is torn down and rebuilt if a webview is re-migrated.

**Inferred:** two open graph views mean two workers, two simulations and two WebGL contexts. Nothing
in the code shares them.

**What Onyx should do.** Nothing here is exotic and we already have the equivalent seam: our
`graphModel` computes and `graphCanvas` draws. What we do *not* have is the process placement — there
is no whole-vault layout in the repository at all (`docs/graph-scale-measurements.md`: "there is no
whole-vault layout here"). When we add one, put it off the composition thread from the first commit,
not after the first measured stall: on the JVM that is a plain dedicated thread or
`Dispatchers.Default`, which is cheaper than the worker boundary Obsidian had to build lack of.

### The simulation: d3-force semantics, WebAssembly kernels

Observed, in `sim.js`:

- The file is a complete d3-force-style simulation: a quadtree with d3-quadtree's exact private
  surface (`cover`, `addAll`, `visit`, the four-way child array indexed by `(y >= mid) << 1 | (x >= mid)`),
  plus position forces, link force, many-body force and collision force, each with the d3 API shape
  (`initialize`, `strength`, `iterations`, `distance`, `distanceMin`, `distanceMax`, `theta`, `radius`).
  Whether it *is* d3-force or a reimplementation with the same shape cannot be told from minified code.
- Two engines exist behind one function. `Rt()` tries `WebAssembly.instantiate` on an embedded
  base64 module and returns a closure; on any exception it falls back to `Ut()`, which logs
  `"Using fallback d3 simulator"` to the console and runs the JavaScript forces directly.
- The WebAssembly module is **3322 bytes** and exports `memory`, `memset`, `init`, `complete`,
  `visitCharge`, `visitCollide`, `manyBody`, `simulate`. It declares no imports, so the
  `env: { abort, clog, flog }` object that `sim.js` supplies is unused.
- The module's memory is laid out as `Float32Array` records of **5 floats per node** (`x, y, vx, vy`
  and one more slot, stride 20 bytes) followed by `Int32Array` records of **3 ints per link**
  (`source.index`, `target.index`, one more). `sim.js` writes `x/y/vx/vy` in, calls
  `simulate(...)`, calls `complete(0, n, 0.6)`, then copies `x/y/vx/vy` back out.
- The numeric call, with the defaults substituted, is
  `simulate(0, nodes, links, alpha, 0.1, 1, 250, -1000, 0.9, 0.5)` followed by
  `complete(0, nodes, 0.6)`; that is: centre strength `0.1`, link strength `1`, link distance `250`,
  many-body `-1000`, an unnamed `0.9`, collide strength `0.5`, velocity decay `0.6`.
- The JavaScript fallback's defaults agree: `forceX/forceY(.1)`, `forceLink().distance(250)`,
  `forceManyBody().strength(-1000).distanceMin(30)` (d3's default `theta` of `0.81`),
  `forceCollide().radius(60).strength(0.5)`, and per tick `x += vx *= 0.6`.
- Only `x` and `y` cross into the simulation. There is no radius, mass or weight in the node record
  and no radius in the message (`{ nodes: { id: [x, y] }, links: [[sourceId, targetId]] }`). Collision
  is therefore a uniform 60-unit radius for every node, whatever the node is drawn at.

Parameters, as observed:

| Knob | Default | Where set |
| --- | --- | --- |
| Centre force (both axes) | `0.1` | `sim.js` `O`; UI slider mapped through `Gne(.1, .01)` |
| Many-body (repel) | `-1000` | `sim.js` `J`; UI slider is `repelStrength³`, default slider `10` |
| Link strength | `1` | `sim.js` `V`; UI `Gne(1, .01)` |
| Link distance | `250` | `sim.js` `$`; UI slider 30–500 |
| Collide radius | `60` (world units, fixed) | `sim.js` `X().radius(60)` |
| Collide strength | `0.5` | `sim.js` `vt` |
| Velocity decay | `0.6` | `sim.js` `Z` |
| `alpha`, `alphaMin`, `alphaTarget` | `1`, `0.001`, `0` | `sim.js` `q`, `Et`, `mt` |
| Reheat on new data or a drag | `alpha = 0.3` | every `postMessage` from the renderer |
| Tick interval | `1000/60` ms via `setTimeout` | `sim.js` `kt` |

**Inferred:** the module's export names (`visitCharge`, `visitCollide`, `manyBody`) and the fallback
it replaces mean the WebAssembly path is Barnes–Hut over a quadtree for both repulsion and collision,
i.e. `O(n log n)` per tick rather than `O(n²)`. The `0.9` argument sits in the position where the
JavaScript fallback puts nothing, so we cannot name it from the call site alone.

**What Onyx should do.** Our ADR's condition 2 asks whether simulation or drawing is the bottleneck
before we reach for `egraph-rs`. Obsidian answers the structural half of that question without a
benchmark: **the simulation never competes with a frame**, because it runs in another process on flat
`Float32Array`s. Two things are worth copying exactly:

- **Flat typed arrays and a single call boundary per tick**, not a graph of Kotlin objects the
  simulation walks per frame. Our `graphModel` already projects into a flat scene at 1.06 ms per
  15,000 nodes; a simulation should read and write that same flat shape.
- **No per-node attributes in the kernel.** Their uniform collide radius is a real simplification (it
  is why their big nodes overlap), but it is also why the kernel fits in 3 KB and can be ported. If we
  want weight-aware collision we should pass one radius per node, which is one more float — still flat.

We should not copy the WebAssembly detour: our hot loop is already native, so the lesson is
"off the UI thread, flat arrays", not "compile to wasm".

### Settling

Observed: the tick loop is self-cancelling.

- `_t()` runs only if `alpha > 0.001`; otherwise the timer is not rescheduled and the loop dies.
- Each tick: `alpha += (alphaTarget − alpha) * (1 − 0.001^(1/300))`, one simulation step, one publish.
  The decay constant gives about 300 ticks from alpha 1 to alpha 0.001, so roughly 5 seconds at 60 Hz;
  a new data set starts at 0.3 and settles in about 4 seconds.
- A node drag re-heats continuously (`{ alpha: 0.3, alphaTarget: 0.3, run: true }` per pointer move),
  and releasing sets `alphaTarget: 0`, which cools the simulation to rest without another message.
- Ticks are driven by `setTimeout(…, 16.67)`, not by `requestAnimationFrame`, and the main process
  passes `--disable-background-timer-throttling`, so the simulation keeps its rate when the window is
  not focused.

**What Onyx should do.** Adopt the contract explicitly and test it: **a settled graph performs no
work and consumes no frames.** The state machine we want is `alpha > alphaMin` → step and publish;
`alpha <= alphaMin` → publish once and stop. This is the cheapest performance feature in the whole
list and it is the one that makes an idle graph free. It also gives a clean benchmark shape: a
settled-graph frame (culling + draw only) is a different measurement from a sim-tick frame, and our
benchmark should report both.

### The thread boundary

Observed, in `sim.js`'s `onmessage`, the protocol the renderer drives:

| Message field | Effect |
| --- | --- |
| `nodes: { id: [x, y] }` | add/update nodes; missing ids are deleted; all indices renumbered; `alpha = 0.3` |
| `links: [[src, dst]]` | replace the link list (links whose endpoints are unknown are skipped) |
| `forceNode: { id, x, y }` | pin (`fx`/`fy`) a dragged node, or unpin when `null` |
| `forces: { centerStrength, linkStrength, linkDistance, repelStrength }` | live force tuning; `repelStrength` below 1 becomes `-1` |
| `alpha` / `alphaTarget` | re-heat floor / cooling target |
| `run: true` | start the tick loop |

Observed, the publish path:

```js
if (self.SharedArrayBuffer) {
  // probe by posting a 1-byte SAB once
  // then, per tick:
  H = () => { ... write x,y pairs into a SharedArrayBuffer ...
                 g[0]++            // Uint32 version counter in the last 4 bytes
                 postMessage({ id, buffer, v: g[0] }) }
}
```

- The buffer is `4 * nodes * 2 + 4` bytes: two `float32` per node, then the version counter.
- The node **id list is re-allocated every tick** (`e.push(i.id)`), and posted with the buffer.
- The renderer reads `v` and, if it differs from the counter it last saw, walks the `Float32Array`
  once and writes `node.x = data[2i]`. If the counter matches, the whole read is skipped.
- Without `SharedArrayBuffer` the code posts a fresh `ArrayBuffer` per tick as a transferable instead.

Observed, in `main.js`: the main process appends `--enable-features=SharedArrayBuffer` (merged with
any user-supplied `--enable-features`) and `--disable-background-timer-throttling`. **Inferred:** the
shared-memory path is the intended one in shipping builds, not a fallback.

**What Onyx should do.** We do not have a thread hop to optimise yet, but the *shape* is worth
copying verbatim when we do: publish a flat array of positions plus a monotonic generation counter,
and let the renderer skip the read entirely when the generation has not moved. That single integer
turns "did anything change?" into a comparison instead of a diff, and it is what keeps a settled graph
from re-projecting every frame.

### Drawing

Observed, per node (class constructed as `new tN(renderer, id, type)`):

- One `PIXI.Graphics` with a circle of radius **100** drawn once, `pivot` at its centre, and a per-frame
  `scale = size / 100 * nodeScale`. Every node therefore shares the same 100-unit geometry and differs
  only by transform — the cheap way to get "different sized dots" out of one drawn shape.
- `size = fNodeSizeMult * clamp(sqrt(weight + 1) * 3, 8, 30)`, where `weight` is the node's degree for
  the global graph (or a depth-derived value for the local graph — see below).
- One `PIXI.Text` per node: `fontSize = 14 + size / 4` (so 16–21.5 px), `wordWrap: true`,
  `wordWrapWidth: 300`, `resolution: 2`, `anchor(0.5, 0)`, positioned at `y + (size + 5) * nodeScale`
  (and 15 *screen* pixels lower while its node is highlighted, `moveText / scale` in world units).
- A hover ring is a `Graphics` created on hover and destroyed on unhover (`lineStyle` width
  `max(1, 1 / scale / fNodeSizeMult)`, so it stays a hairline at any zoom).
- On mobile the same `Graphics` also fills a circle of `5 × radius` at 0.0001 alpha, so the touch
  target is larger than the dot.

Observed, per edge (class constructed as `new iN(renderer, source, target)`):

- One `PIXI.Sprite(PIXI.Texture.WHITE)` per edge, per edge a container; per frame the sprite is
  positioned at the source, rotated to the edge angle, and given `width = max(0, length − r_src − r_dst)`,
  `height = lineSizeMult / scale`. Tint and alpha are lerped, not assigned.
- The arrowhead is a **separate `PIXI.Graphics` per edge** with the same 5-point polygon, scaled by
  `2 * sqrt(lineSizeMult) / scale`, visible only if the "show arrows" option is on (default: off).
- Reciprocal pairs are not merged: if `a → b` and `b → a` both exist, both edge objects are drawn
  (two coincident lines), and the arrow is suppressed on the lexicographically smaller source
  (`n.id.localeCompare(m.id) < 0`), so the pair still gets one visible arrowhead.

**Inferred:** sprites batch into very few WebGL draw calls in Pixi 7, but `Graphics` objects are
individually submitted geometry. So in the default configuration the per-frame submission cost is
roughly *one draw call per visible node*, plus batched sprites for the edges, plus one `Graphics` per
visible edge only when arrows are enabled. Each node label is a canvas-backed texture of its own, so
text costs texture memory per node and a texture switch per label batch.

**What Onyx should do.** We already made the opposite bet and it is the right one for our layer: one
`Canvas` pass with **one batched call per kind** (`docs/graph-scale-measurements.md`, defect 4 —
58,497 segments in one call). Obsidian's per-node `Graphics` is exactly the "one object per element"
shape our own first run was punished for, only in WebGL instead of Compose. Keep our batching; do not
read "Obsidian uses WebGL" as "WebGL is the fix". The remaining question in our data is fill rate over
overlapping antialiased hairlines, which a GPU would help — that is a different reason to evaluate a
GPU path (ADR condition 4), and Obsidian's numbers would not settle it.

Two details worth stealing regardless:

- **One geometry, many transforms.** Nodes share a single 100-unit circle and differ by scale. Our
  scene already emits per-kind batches, so this is implicit; it is worth stating as an invariant so a
  future per-node decoration does not silently re-introduce per-element geometry.
- **Hairlines stay hairlines.** Thickness is `lineSizeMult / scale` in world units and ring width is
  `1 / scale`, so zoom changes length but not stroke width. Our `GRAPH_EDGE_STROKE_DP` in
  `graphModel/src/GraphScene.kt` already does this; the hover ring is the case we may not have.

### Culling, level of detail, labels

Observed, all per frame in the render callback:

1. **Viewport in graph coordinates** is recomputed from pan and scale:
   `left = −panX/scale`, `right = left + width/scale*dpr`, and the same for `top`/`bottom`.
2. **Node circle** is drawn only if `!AABBoverlap(viewport, box(x, y, ±(size*nodeScale + 1)))` fails;
   otherwise `visible = false` and no transform is written.
3. **Node label** has its *own*, much larger box: `{ left: x − 300, right: x + 300, top: y, bottom: y + 200 }`.
   A label therefore survives a frame in which its dot is off-screen, and vice versa.
4. **Label visibility is a zoom gate, not a collision test**:
   `nodeScale = sqrt(1 / scale)` and `textAlpha = clamp(log2(scale) + 1 − textFadeMultiplier, 0, 1)`,
   with `textFadeMultiplier` a user slider defaulting to `0`. At scale 1 labels are fully opaque, they
   fade linearly in log-zoom between 1× and 0.5×, and they are gone below 0.5×. There is no label
   overlap test anywhere in the renderer.
5. **Edges** are culled by the AABB of their two endpoints expanded by the half-thickness, and their
   arrowheads fade out below scale 0.8 and vanish at 0.3 (`clamp((scale − 0.3) * 2, 0, 1)`).
6. **Node size is semantic**: the drawn radius is `size * nodeScale * scale ∝ sqrt(scale)`, so zooming
   out by 4× halves the apparent dot instead of quartering it. The scale range is clamped to
   `[1/128, 8]`.
7. **Objects are created lazily, 50 per frame, nearest first.** Every frame, nodes with graphics not
   yet built are collected with their squared distance to the viewport centre, the closest 50 are
   built, and each build creates the `Graphics`, the `Text`, the texture and the event handlers. A
   freshly opened 15,000-node graph therefore puts something on screen immediately and spends the next
   several seconds filling in, in the order the user is looking.

**Inferred:** this is *level of detail by omission*: nothing is simplified, elements are simply not
created yet. The failure mode is that panning to a distant part of a large graph stalls that region in
until 50-node batches catch up, and there is no cap on how many label textures the view accumulates.

**What Onyx should do.** Three of the seven are directly transferable and cheap:

- **Adopt `sqrt(scale)` node scaling.** It preserves the topology's readability when zoomed out, and
  we currently clamp scale to `0.5…2.5` (`graphModel/src/GraphViewport.kt`), which is a *very* small
  range for a whole-vault graph. Widening the range only works if the dots and strokes stop shrinking
  linearly, so these two changes belong together.
- **Add the zoom gate to our occupancy grid, not instead of it.** Our occupancy grid (defect 3 in the
  measurement doc) keeps 15,000 labels from becoming 15,000 overlapping strings and is strictly better
  than what Obsidian does. What it does not do is stop us *paying* for labels that are too dense to
  read: gating label candidates by `log2(scale)` first means the occupancy grid only ever sees the
  candidates that could be legible. Better than both: their rule plus ours.
- **Create in distance order, bounded per frame.** We project the whole scene every frame at 1.06 ms
  for 15,000 nodes, so we do not need this yet. If a future node layer grows per-node work (hit
  regions, decorations), budgeted creation ordered by distance from the viewport centre is the shape
  that keeps the first frame cheap.

What not to copy: there is no label decluttering to copy. Fifteen thousand nodes yield up to fifteen
thousand overlapping labels in Obsidian; our occupancy grid is the better answer and the measured
difference (800 readable names instead of 15,000 unreadable ones) is one we should keep spending.

### Idling

Observed: `renderCallback` starts with `if (this.cancelRender = null, !this.px || this.idleFrames > 60) return;`
and ends with `this.idleFrames++ , this.queueRender()`. Anything that changes the picture calls
`changed()`, which resets `idleFrames` to 0 and schedules a frame. So the loop runs for 60 frames
(≈1 s) after the last change and then stops entirely.

Observed: the same file suspends a pan's inertia — `panX += panvX * 1000/60` when not dragging, with the
velocity lerped toward zero — which is also what keeps `idleFrames` from resetting forever.

**What Onyx should do.** Measured, not assumed: we should be able to state the same sentence for our
renderer — *"a settled graph, with no pointer, does not draw"*. Our benchmark drives continuous panning,
so it cannot distinguish a settled frame from an active one, and that is the number a laptop battery
actually feels. Add a settled-graph row to `desktopApp/src/GraphBenchmark.kt` (`--variant=idle`) and
assert it is ~0 frames over the budget window.

### Interaction

Observed wiring, all in the renderer class:

| Input | Behaviour |
| --- | --- |
| Wheel | `preventDefault`, `targetScale *= 1.5^(−deltaY/120)` (line/page deltas scaled first), and the zoom centre becomes the cursor position; zooming *out* resets the centre to the pane centre. Scale animated toward the target by 15 % per frame (`lerp(t, target, 0.85)`), clamped `[1/128, 8]`. |
| Drag on empty space | Pan the stage container; velocity tracked with the same 0.9 lerp; on release, inertia continues while the interval is under 100 ms. Cursor and a body class are set while dragging. |
| Two-finger touch | Pinch: scale from the ratio of finger distances, pan from the midpoint delta, applied through the same target-scale path. One finger pans. |
| Keys | Arrow keys pan (accelerating with Shift), `+`/`−` zoom about the pane centre, gated on the view's leaf being active and focus being on the body. |
| Hover on a node | Pixi's own hit test on the node's circle (`eventMode: "static"`), sets `highlightNode`, which dims every other node and edge to alpha 0.2 and re-tints the connected ones. The label slides down 15 units to clear the ring. Hover also fires the page-preview popover (`workspace.trigger("hover-link", { source: "graph", … })`). |
| Drag a node | Sets `fx`/`fy` on the renderer's node and posts `{ alpha: .3, alphaTarget: .3, run: true, forceNode }` per pointer move. Release posts `{ alphaTarget: 0 }`. A drag of under 5 px is treated as a click. |
| Click / right click | Click opens the file (`workspace.openLinkText`); on a tag node it opens search for `tag:#x` instead. Right click builds the standard file menu with the graph source. |
| Screenshot | Command action; renders the stage into a canvas, optionally white-backed, and copies it to the clipboard. |
| Search / colour groups | A background queue matches every file against the filter, throttled so the graph re-renders at most every 333 ms; the node colour comes from the first matching colour group. |

**Inferred:** hit testing is Pixi's per-object traversal of interactive children, not a spatial index,
which is why a mobile hit circle is enlarged rather than accelerated. With 15,000 interactive circles
that traversal happens on every pointer move.

**What Onyx should do.** Two things:

- **Zoom-to-cursor with a smoothing constant and a hard clamp** is a small thing we already have
  (`GRAPH_ZOOM_STEP`, `GRAPH_MIN_SCALE`, `GRAPH_MAX_SCALE`), but the *asymmetric* centre rule is worth
  copying: zooming out centres on the pane, not the cursor, which stops the picture from sliding away
  when the user scrolls out.
- **Do not build hit testing out of per-object event handlers.** Our measurement doc already records
  hit testing at 40 µs per pointer move at 15,000 nodes with a linear distance check. Keep it linear
  and allocation-free; a spatial index is not the win, the absence of per-object dispatch is.

### Data selection: global, local, and the options that reduce n

Observed, global graph (`tEe(metadataCache, options, predicate, progression)`):

- Node ids are **paths**; edges come straight out of `metadataCache.resolvedLinks` (path → {path: count})
  and `metadataCache.unresolvedLinks`. A note's node carries `{ type, links, color }`, where `links` is a
  set of target ids.
- Node `type` is one of `""`, `"focused"` (the currently open file), `"tag"`, `"attachment"`,
  `"unresolved"` — and each type has its own CSS colour and its own fill rule, unresolved at 0.5 opacity.
- Every filter is applied **at data selection**, before anything reaches the renderer:
  attachments are skipped unless `showAttachments`; unresolved links become nodes unless
  `hideUnresolved`; tags become nodes only if `showTags`; user-ignored files are excluded; orphan
  nodes are dropped unless `showOrphans`; and a non-empty search/filter predicate (`path:`, `tag:`,
  `line:`, regex) excludes both a node and any edge that touches it.
- The "timelapse" animation re-runs the same builder with a `progression` limit: files are ordered by
  `min(ctime, mtime)`, `progression` counts how many nodes are included, and it advances at
  `clamp(0.5 * sqrt(numLinks), 5, 100)` nodes per second, re-rendering on each animation frame.

Observed, local graph (`oN(...)`, `localFile` + options):

- It is a BFS from one file, not a filtered whole vault: depth `localJumps` is 1–5 (default **1**),
  with independent toggles for forward links (default on), backlinks (default on) and links *between*
  the already-included notes (default off), and tags never expand the neighbourhood (`{ tag: true }` is
  excluded from link expansion).
- Depth also sets size: the centre gets `weight = 30`, and each hop gets `30 − (30/jumps) × hop`, so at
  the default depth of 1 every neighbour has weight 0 and therefore the minimum drawn radius of 8.
- Every local-graph view is its own view type (`"localgraph"`), with its own options; opening a linked
  local graph from a file menu splits a new pane.
- The renderer's pan is reset whenever the file changes, because the graph is a different graph.

**Inferred:** the two views differ in *selection* only. The renderer, the simulation, the worker and
the WebGL stage are identical, so nothing about local graphs is cheaper per node — the local graph is
fast because it is small.

**What Onyx should do.** This is the largest product gap, and it is cheaper than every rendering
change in this document:

- **Make the graph's node count a user-facing decision.** Type filters, orphans, unresolved links and
  a search/colour-group predicate all reduce n *before* layout and drawing. Our ADR targets 13,000
  notes and 17,000 edges; a filter that drops attachments and orphans can plausibly halve that, and a
  graph that draws 7,000 nodes well beats 15,000 at 20 fps.
- **Build the local graph as a BFS with a depth and two direction toggles**, not as "the global graph
  centred on one node". The direction toggles are what make it a thinking tool: "what links *to* this"
  is a different question from "what does this link to", and Obsidian charges one boolean for it.
- **Depth should move weight, not just inclusion.** Their `30 → 0` weight ramp is what visually
  distinguishes the centre from the ring without any layout trick. We already size nodes from degree in
  `GraphScene`; a depth weight is the same field.

### What the graph view does not do

Observed absences, all of which we might otherwise assume exist:

- No node cap, no sampling, no clustering and no aggregation. A 100,000-node vault is handed to the
  worker and to the renderer in full.
- No edge bundling, no edge simplification by length, no per-edge level of detail beyond the arrow fade.
- No label collision detection or decluttering; no label priority.
- No separate "simulation warm-up" phase before the first draw: the first frame draws whatever
  positions exist, including the seeded ones.
- No spatial index for hit testing.
- No LOD on the simulation: it simulates every node at every tick.
- Seeding new nodes is positional guesswork (`centroid of already-positioned neighbours ± 60·√batch`
  jitter, or random in a disc of `sqrt(n·3600/π)`), not a layout; the simulation is expected to fix it.

**What Onyx should do.** The absence of a node cap plus the absence of aggregation is the design decision
we should consciously reject: for a 13,000-note vault the interesting view is probably not "every note
as a dot". We already have the pieces for a better answer — a deterministic layout and an occupancy
grid — and could aggregate by folder/tag/community without touching the renderer's contract (the model
emits nodes and edges; an aggregated graph is a different model with the same shape).

## Note rendering

### Parse in a worker

Observed, in `app.js`:

```js
this.renderer = new ct(this, new Dv(this), containerEl, "worker.js", true)   // renderer owns a worker path
// and, in the render path:
this.lastText !== this.text && (!zg.asyncParse || this.text.length < 32 * 1024 ? this.parseSync() : this.parseAsync())
```

- `zg = { progressiveRender: true, asyncParse: true, listBullet: true, diagrams: {} }` are the defaults.
- A note under 32 KB is parsed **synchronously on the main thread**; a longer one is parsed in the
  worker. If the worker throws, the code logs and falls back to `parseSync()`.
- The worker is a module-level singleton for the whole app (`RE` is created once, `await RE.submit(...)`),
  and `submit` is queued (`while (RE.promise) await RE.promise.promise`) so two notes never parse
  concurrently.

Observed, in `worker.js`: two message kinds and two answers.

- `{ metadataCache: ArrayBuffer }` → parse one file's text into the metadata record the cache stores:
  `links`, `embeds`, `tags`, `headings`, `footnotes`, `footnoteRefs`, `referenceLinks`, `sections`,
  `listItems`, `blocks`, `frontmatter`, `frontmatterPosition`, `frontmatterLinks`, each with
  `position` offsets, plus a `v` version field. This is the whole-vault index, not the view.
- `{ parseSections, options, parseOptions }` → parse the document **once** into a syntax tree, then
  serialize **each top-level block separately** into HTML, returning
  `{ sections: [{ html, pos, level }], frontmatter }`, where `level` is the heading depth (7 for a
  non-heading) and `pos` is the block's source range in lines and offsets.
- The tree vocabulary is mdast/GFM-shaped with Obsidian extensions: `ilink`, `iembed`, `tag`, `comment`,
  `yaml`, `checklist`, `fnRef`, `footnoteDefinition`, `definition`, `tableCell`, `tableRow`. Library
  banners were stripped by minification, so no version can be attributed to the parser.
- Every element carries a `data-line` attribute (`hProperties["data-line"] = token.line − block.line`),
  which is how rendered DOM maps back to editor ranges.

**What Onyx should do.** Our parser is `parseMarkdown` in `sharedLogic/src/Markdown.kt`, called from
`desktopApp/src/OnyxDesktopScreen.kt` inside `remember(body) { parseMarkdown(body) }` — i.e. **on the
composition thread, on every body change.** For a long note that is a stall in the same place Obsidian
payed a worker and a 32 KB threshold to avoid. Concretely:

- Move the parse to a background dispatcher once and keep the document in state; the cost is one
  `LaunchedEffect(body)` and a loading state, and the type we already have (`MarkdownDocument`) is
  exactly the right hand-off shape.
- The 32 KB threshold is a useful heuristic for *when it matters*; our blocks are a typed model rather
  than HTML, so the equivalent decision is "parse off-thread when the body exceeds N lines", and N is
  worth measuring rather than guessing — the parser is 414 lines and probably fast enough that the
  threshold is 100 KB+, but we should know.

### Sections as the unit of work

Observed: everything downstream is per section, never per note.

- The reading view keeps `this.sections`, each a `Vg` (one HTML string, a source range, a measured
  height, a `level`, a `rendered` flag, an `el`).
- `parseFinish` walks the parsed sections, and for each one asks a map keyed by **HTML string** for an
  existing section: `let C = c.get(v); … if (!x) x = new Vg(v)`. Sections whose HTML is byte-identical
  to a previous render **keep their DOM element and their measured height**; sections that disappeared
  are pushed onto `recycledSections`.
- Consequence: typing at the top of a 10-page note re-renders one section's DOM. There is no diffing
  and no virtual DOM; equality of a string is the whole reconciliation algorithm.

**Inferred:** the HTML-string key is why this works at all: the worker's output is a pure function of a
block's text, so identical input gives identical bytes.

**What Onyx should do.** The specific trick does not transfer (we compose typed blocks, not HTML, and
Compose does its own skipping). What does transfer is the *unit*: our `MarkdownBlock`s are already that
unit and are stable data classes, so recomposition should already be skipped per block. The thing to
verify, and to put in a test, is that a one-block edit does not recompose the whole `LazyColumn`
content — that is our equivalent of "one section's DOM, not ten pages".

### Chunked mounting with a 5 ms budget

Observed, in `onRender`:

```js
for (let f of r) {                     // for each not-yet-rendered section
  if (f.rendered) continue;
  s++;
  f.el.render();                       // inject, add collapse indicators, list bullets
  this.owner.postProcess(f, g, this.frontmatter);   // start async work (embeds, queries)
  if (s % 10 === 0 && performance.now() - l > 5) { c = true; break; }   // 5 ms per frame
}
…
if (c) this.queueRender();             // continue next animation frame
```

- The budget is **5 ms of DOM work per frame**, checked every 10 sections; unfinished work is resumed
  on the next rAF. The loop also stops collecting sections after 100 (§`p > 100`).
- Sections whose post-processing is still pending are held in `asyncSections` and the final
  "render complete" callbacks wait for them; when they resolve, the section is re-measured and another
  frame is queued.

**What Onyx should do.** Our note body is a `LazyColumn` (`OnyxDesktopScreen.kt`), so mounting is
already incremental by construction — but the *first* composition of a long note still builds every
visible item's spans in one frame. If we ever see a first-paint stall on a long note, the fix Obsidian
proves out is to cap work per frame and resume on the next, not to make the parse faster. Worth
recording as the known remedy so we do not reach for a heavier one.

### Virtualised reading view

Observed, `updateVirtualDisplay(scrollTop)` — the reading-mode scroll is a manual virtual list:

- Viewport range `[a, a + clientHeight]` is expanded by `max(clientHeight × renderExtra, renderExtraMinPx)`
  with `renderExtra = 1` and `renderExtraMinPx = 500`, so one screen above and below is kept mounted, at
  least 500 px.
- Sections whose measured span intersects the expanded range are attached to the sizer; everything else
  is `detach()`ed. Sections above the window are replaced by `pusherEl.style.marginBottom = height` and
  sections below by `sizerEl.style.minHeight` — two spacer numbers, not spacer elements.
- Sections that have never been measured are assumed to be the **average measured height** (`g = sum/count`),
  and `measureSection` later fixes the estimate from `offsetTop` deltas.
- Collapsed headings are skipped (`updateShownSections` walks heading levels and hides anything deeper
  than a collapsed heading).
- **A selection forces its sections to stay mounted**: the code reads `window.getSelection()`, finds the
  sections containing the range's endpoints, and widens the mounted window to include them.
- Scrolling triggers a recompute only when it moves more than half the margin
  (`Math.abs(lastScroll − scrollTop) > max(clientHeight × renderExtra, 500) / 2`).
- Scroll position is restored after every mount/detach (`previewEl.scrollTop = a`).

**What Onyx should do.** We get this from `LazyColumn` and should not rebuild it. The one idea worth
noting for later: **the selection-pinning rule**. Any virtualised list that unmounts items will lose a
selection that spans the edge of the window; Compose's `LazyColumn` has the same hazard with
`SelectionContainer` and we have not tested it. Obsidian's answer — keep the sections the selection
touches mounted — is the cheapest correct one.

### Properties

Observed:

- A note's frontmatter becomes a `div.metadata-container` widget with `data-property-count`, a
  collapsible heading, and one row per property: `div.metadata-property` containing a key cell
  (`metadata-property-key`, with an icon from the type manager) and a value cell
  (`metadata-property-value`), plus a `metadata-add-button` at the end.
- Rows are built from a per-key `rendered` cache, so a change to one property rebuilds one row.
- The value cell is produced by `metadataTypeManager`, a registry of property types, each with a
  `render`/`validate`/`setType` contract: the type decides whether the value is a checkbox, a date, a
  number, a list of chips or a text input. Changing the type re-renders the row and, if the stored value
  no longer validates, opens a conversion dialog.
- Everything is keyboard-navigable as one grid: `↑/↓/j/k/Tab` between rows, `→` from key to value,
  `Mod+A` select-all, shift-range selection, `Delete` and `Mod+Backspace` to remove, `o` to add, with
  proper focus management back into the document before and after.
- In reading view the same widget is a section, rendered by the frontmatter post-processor, and folding
  it is part of the fold map.

**What Onyx should do.** Two takeaways. First, **properties are a typed value registry, not a text
grid** — the type owns its editor and its validator, and conversion between types is a first-class
operation. If our property support is going to exist, that registry boundary is worth having from the
start, because retrofitting types onto a text grid is a rewrite. Second, **the widget must be one
keyboard scope**: Obsidian pays real code for `↑/↓/→/Mod+A/Delete` inside properties, and that is the
difference between a table you can use and one you click through.

### Links, embeds, hover

Observed:

- Rendering emits ordinary `<a class="internal-link" href data-href>` elements. After the DOM is in
  place, `_g(app, el, sourcePath)` walks them and toggles `is-unresolved` (via
  `metadataCache.isUnresolved`); on metadata changes this runs again on a **500 ms debounce**
  (`K(() => …, 500)`) and only over sections already rendered — the ladder `for (const section of renderer.sections) if (section.rendered) this.resolveLinks(section.el)`.
- Hovering a link fires `workspace.trigger("hover-link", { source: "preview", hoverParent, linktext, sourcePath })`
  → page preview popover. The graph view registers *itself* as a hover source (`registerHoverLinkSource("graph", …)`),
  so notes preview from the graph too.
- Tags are clickable spans that open global search for `tag:#x`.
- Embeds are placeholders at render time (`.internal-embed:not(.is-loaded)`) whose `src` is resolved
  afterwards, one `MarkdownRenderChild` per embed with its own depth counter, loaded asynchronously
  and awaited in the `promises` array. Nested embeds are depth-limited, not cycle-checked per embed.
- `MarkdownRenderer.render` deliberately warns in the console when a plugin calls it without a
  `Component`, "to avoid memory leaks when embedded contents register global event handlers" — evidence
  that embed lifecycle is a known footgun they instrument for.

**What Onyx should do.** The **debounced re-resolve of link state over rendered sections only** is worth
copying for its shape: link resolution is a cheap pass over already-built DOM, run at most twice a
second, and never triggers a re-render. Our `exists` callback in `MarkdownBody` is the equivalent hook;
the question to answer in a test is whether a metadata change re-composes the whole note or only the
link spans.

### Backlinks and unlinked mentions

Observed:

- Two independent panes: *linked mentions* and *unlinked mentions*, each with a count, a collapse
  toggle, a search filter and a sort order (alphabetical or by modified time).
- Linked mentions are a **background queue over every markdown file** (plus any extension registered in
  `metadataCache.linkUpdaters`), whose predicate is two map lookups:
  `resolvedLinks[file][target.path]` with a `getFirstLinkpathDest` fallback for unresolved text. The
  queue is cancellable, reports progress, and the count comes from the result view as it fills
  (`getMatchCount()`, updated on start/stop).
- Unlinked mentions are computed separately, keyed on the target's aliases: when the alias JSON changes
  (`unlinkedAliases !== JSON.stringify(aliases)`) the whole unlinked set is recomputed; otherwise file
  changes are queued incrementally.
- Deleted files are removed from both result views directly (`removeResult`), not by re-running.

**What Onyx should do.** The lesson is that **backlinks are cheap only because the link index is
inverted**. Obsidian never scans note text to find linked mentions: it reads `resolvedLinks`, a
`path → {path: count}` map maintained by the worker parse. If our engine can answer "who links to P"
from an inverted index, backlinks are a UI problem; if it cannot, backlinks are a vault scan and will be
the slowest panel in the app. That belongs in the engine's contract, not in the UI.

## What surprised us

1. **The graph simulation is 3.3 KB of WebAssembly with a retained JavaScript fallback.** We expected a
   library; it is a hand-sized kernel with two implementations and a console log that names the fallback.
2. **Positions travel over shared memory with a version counter, and the switch that enables it is set
   by the main process** (`--enable-features=SharedArrayBuffer`). That is a deliberate platform choice,
   not an accident of the environment.
3. **Node size is not in the simulation.** Collision is a fixed 60-unit radius, so a hub with 200 links
   is drawn 30 units wide and collides as if it were 60. Obsidian's dense graphs overlap by design.
4. **Edges are sprites (batched) but nodes are `Graphics` (unbatched).** The cheap layer is the one
   people assume is expensive, and the expensive layer is the one that looks simple.
5. **There is no label decluttering at all**, while there *is* a user-facing slider for the zoom
   threshold at which labels fade. Decluttering is a product decision they made by not making it.
6. **Note rendering re-renders by comparing HTML strings.** In a codebase this size, the reconciliation
   algorithm for the reading view is `map.set(html, section)`.
7. **The reading view detaches DOM on scroll and fakes the scrollbar with two spacer numbers.**
8. **The graph has a timelapse mode** that grows the vault by `ctime` order at a speed derived from
   `sqrt(numLinks)` — a feature that only exists because layout is a settled simulation with a clock.
9. **Colours come from CSS.** A hidden `div.graph-view` is created, and eleven `color` values are read
   back through `getComputedStyle`, so themes can restyle the graph without touching the renderer. The
   renderer holds `{ alpha, rgb }` and tints every object itself.

## What we could not determine

Stated plainly, because these are the questions a benchmark would answer and this was not one:

- **Obsidian's frame rate, memory, and maximum usable node count.** No runtime observation was made.
  Everything above about cost is structural (object counts, draw-call counts, per-frame loops), not
  timed. Any comparison of *numbers* in the next section is therefore between our measurements and
  Obsidian's structure, and says so.
- **Whether the WebAssembly kernels match the JavaScript fallback numerically, and what the `0.9`
  argument is.** The module has no name or import section and was not decompiled; we know its exports
  and its memory layout, not its algorithm.
- **Which markdown parser and version is bundled.** No banner survived minification; the tree
  vocabulary is mdast/GFM-shaped with Obsidian extensions, which is all we can say.
- **Whether the shared-memory path is actually taken at runtime.** We read the probe, the version
  counter and the main-process switch; we did not observe a message.
- **How expensive 15,000 labels are.** Inference only: one canvas-backed texture per label at
  `resolution: 2`.
- **Whether a settled graph really stops all work.** The idle counter was read but not instrumented;
  a plugin or a hover could reset it.

## Against our own numbers

Our numbers, from `docs/graph-scale-measurements.md` (second run, median of three, 1400×900 at
density 1.0): **58.7 fps at 1,000 nodes, 51.7 fps at 5,000 (17.90 ms P50), 20.8 fps at 15,000
(45.99 ms P50)**; the node layer alone is at the vsync floor (57–59 fps) at *every* size, and the
edges cost 29.4 ms at 15,000. First frame: 879 ms at 5,000, 974 ms at 15,000.

Obsidian's numbers are unknown. What can be compared is where the two designs spend their budget.

| Question | Obsidian | Onyx | Who is ahead |
| --- | --- | --- | --- |
| Where does a frame go at 15,000 nodes? | Per-frame loop over every node and edge to cull and re-transform, then one `Graphics` draw submission per visible node, batched sprites for edges, one texture per visible label. (Inferred; not timed.) | Node layer fits in a frame (16.6 ms); edges are 29.4 ms of fill over 58,497 stroked segments in one batched call. (Measured.) | **Neither is proven** at 33 ms: we measure 46 ms, and their (inferred) cost is submission-bound rather than fill-bound. Different fixes: ours wants fewer/shorter segments or a GPU; theirs wants batching. |
| Simulation off the main thread | Yes: worker + 3.3 KB WASM, settled by alpha decay. | None yet; no whole-vault layout exists. | **Obsidian**, by construction. This is ADR condition 2's structural answer. |
| Does an idle graph cost frames? | No: rAF loop stops after 60 idle frames; sim stops at `alpha ≤ 0.001`. | Not established; the benchmark only measures continuous panning. | **Unproven on our side** — we should be able to state it. |
| Label decluttering | None; zoom-thresholded alpha only. | Occupancy grid at 8 dp, taken in node order; 800 readable names instead of 15,000 overlapping ones at 5,000 nodes. | **Onyx**, clearly. |
| Edge drawing | One sprite per edge, batched by Pixi. | One batched canvas call per kind, butt caps, no per-element call. | **Onyx** on structure; both are cheap per edge and expensive in aggregate. |
| Node drawing | One `Graphics` per node, shared circle geometry, per-node transform. | One batched call per dot kind. | **Onyx** on structure (this is the defect our first run found and fixed). |
| First frame at 15,000 | Progressive: ~50 nodes' graphics per frame nearest-first, so something appears immediately and the rest fills in over seconds. (Inferred cost, observed strategy.) | 974 ms to first frame, then a full picture. | **Obsidian** on perceived latency; **Onyx** on completeness of the first frame. |
| Zoom range / semantic zoom | `1/128 … 8`, radius `∝ √scale`, hairlines constant. | `0.5 … 2.5`, `GRAPH_MIN_SCALE`/`GRAPH_MAX_SCALE`. | **Obsidian**. A whole-vault graph in a 0.5–2.5 range cannot be explored; our clamp is the limiting factor, not our renderer. |
| Filtering before drawing | Type filters, orphans, unresolved, search/colour groups, local BFS with direction toggles. | No such controls in the graph yet (per the measurement doc: no vault graph exists). | **Obsidian**, and it is the cheapest gap to close. |
| Memory at 15,000 | Not measured. Inference: 15,000 `Graphics` + 15,000 label textures. | 451 MB resident at 15,000 (measured). | **Unknown.** Our number is a floor they may well exceed. |
| Note rendering: parse off-thread | Worker above 32 KB, fallback to sync. | `parseMarkdown` in `remember(body)`, on the composition thread. | **Obsidian**, until we move it. |
| Note rendering: reconcile | HTML-string equality per section; unchanged sections keep their DOM. | Compose skipping over stable `MarkdownBlock` data classes; `LazyColumn` virtualises. | **Onyx** on architecture; equal in effect if our skipping actually skips. |

Where Obsidian is genuinely stronger, in order of how much it would change us:

1. **The simulation exists and is off the frame budget.** We cannot evaluate "is simulation or drawing
   the bottleneck" (ADR condition 2) without this, and copying their placement is a day of work, not a
   dependency.
2. **Zoom range plus `√scale` sizing.** Our clamp of `0.5…2.5` is a local-neighbourhood constant. A
   whole-vault graph needs three orders of magnitude and semantic sizing to go with it; this is a
   product-level fix to `graphModel/src/GraphViewport.kt`, not a renderer rewrite.
3. **Data selection as a first-class feature.** Filters, colour groups and a BFS local graph reduce n
   before anything is drawn. Cheapest large win, and it does not touch the renderer's contract.
4. **Settle-and-idle as an explicit invariant.** Theirs is in one line of code and one alpha decay; ours
   is unstated and unmeasured.

Where we are already ahead, and should not regress:

1. **Batching.** Our node layer is at the vsync floor at 15,000 nodes because it emits a handful of
   batched calls; Obsidian's per-node `Graphics` is the shape our own first run was punished for
   (13.7 fps at 1,000 nodes with a composable per node). Reading "they use WebGL" as "we should use a
   GPU" would be the wrong lesson; the lesson is our batching is the thing that works.
2. **Label culling.** Our occupancy grid is the only decluttering either implementation has.
3. **A measured first frame.** 974 ms at 15,000 with the whole picture, against a progressive fill we
   cannot time.
4. **Memory.** 451 MB resident with a flat scene, against an unknown number of `Graphics` objects and
   label textures.

Where neither is good enough, and where the next decision actually lies:

- **60 fps at 15,000 nodes with edges.** Ours misses it on fill rate (29.4 ms of hairline fill), theirs
  (inferred) on per-object submission. A GPU path would help both, but for different reasons, and
  Obsidian's shipping renderer is evidence that "WebGL" alone does not buy the number: they chose it
  and still pay per object. Our ADR condition 4 should therefore be evaluated on *our* measured fill
  cost, not on the fact that a competitor ships WebGL.

## Recommendations, in the order we should do them

| # | Action | Where | Why now |
| --- | --- | --- | --- |
| 1 | Widening `GRAPH_MIN_SCALE`/`GRAPH_MAX_SCALE` and switching node radius to `∝ √scale`, with hairlines staying constant | `graphModel/src/GraphViewport.kt`, `graphModel/src/GraphScene.kt` | Every other graph improvement assumes a user can zoom out and still see structure; the current 0.5–2.5 clamp cannot show a vault. |
| 2 | A layout simulation on a dedicated thread, over flat arrays, with the alpha-decay-to-rest contract | new, beside `graphModel` | ADR condition 2; the only item here that needs a new component, and Obsidian shows the minimum shape (one flat buffer in, one flat buffer out, stop at rest). |
| 3 | A settled-graph benchmark row (`--variant=idle`) and an assertion that it draws no frames | `desktopApp/src/GraphBenchmark.kt` | Makes the idle claim measurable before we depend on it. |
| 4 | Zoom gate *in front of* the occupancy grid: skip label candidates where `log2(scale) + 1 − threshold ≤ 0` | `graphModel/src/GraphScene.kt` | Free win on label placement cost, and strictly better than Obsidian's rule because ours still resolves collisions. |
| 5 | Graph filters (attachments, orphans, unresolved, tags) and a local-graph BFS with depth plus direction toggles, applied before layout | graph data layer | Reduces n; the largest product gap and the cheapest. |
| 6 | Move `parseMarkdown` off the composition thread | `desktopApp/src/OnyxDesktopScreen.kt` | One `LaunchedEffect`; removes a UI stall that Obsidian paid a worker to avoid. |
| 7 | Debounced link-state re-resolution over already-rendered spans only | `MarkdownBody` in `desktopApp/src/OnyxDesktopScreen.kt` | Avoids a full note re-render on a metadata change; cheap to test. |

Not recommended, having looked at the source: compiling our simulation to WebAssembly (our JIT is
already native), a node cap with progressive creation at our current object counts (our node layer is
already under a frame at 15,000), or copying the HTML-string reconciliation (Compose's skipping is the
better mechanism, we should only verify it happens).

## Method caveats

- This is a **single-version reading** of a minified bundle. Minified identifiers (`vf`, `tN`, `iN`,
  `zg`, `C3`, …) are meaningless and will change; every finding above is anchored on a string literal
  or a numeric constant that can be re-grepped.
- No frame was timed, no vault was opened, and nothing was decompiled. Anything labelled *inferred* is
  a reading of structure, and the places where that matters (draw-call counts, memory, maximum nodes)
  are called out rather than smoothed over.
- The app bundle was read only. Nothing from `/Applications/Obsidian.app` was copied into this
  repository; the extraction lived in a `mktemp -d` directory outside it. No code, asset or font from
  Obsidian was reused — the findings are techniques, reimplemented in our own terms.

## Update: the idle claim is now proven

An earlier version of this document listed the settle-and-stop behaviour as something we had not
implemented. It is implemented and measured: a settled graph draws 0 frames and uses 0.46 % CPU over
a three-second window at 15,000 nodes, with two captures four seconds apart being pixel-identical. The
numbers are in `docs/graph-scale-measurements.md`.

The other two ranked items also landed: Markdown parsing moved off the composing thread behind a
generation guard on both desktop and iOS, and a zoom gate fades node labels below scale 1 in front of
the existing overlap grid rather than replacing it.
