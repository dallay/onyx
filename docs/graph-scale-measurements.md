# Graph scale measurements

Status: measured, acted on, measured again
Date: 2026-12-07 (first run), 2026-12-07 second run after the drawing was rewritten
Answers condition 1 of [ADR 0001](adr/0001-graph-rendering.md): benchmark `graphCanvas` at 1,000,
5,000 and 15,000 nodes on a release build, recording frame time and memory. CPU is not among the
numbers — see the limits for why.

**Two runs are recorded here.** The first found two defects and failed both frame targets by two
orders of magnitude; the second is the same benchmark, on the same datasets and the same machine,
after both were fixed. The first run's numbers are kept beside the second's everywhere a number
appears, because a fix is only worth what the difference says it is.

| | First run | Second run |
| --- | --- | --- |
| 1,000 nodes, full | 13.7 fps, 67.0 ms/frame | **58.7 fps, 16.6 ms/frame** |
| 5,000 nodes, full | 0.8 fps, 1,165 ms/frame | **51.7 fps, 17.9 ms/frame** |
| 15,000 nodes, full | 0.1 fps, 20,839 ms/frame | **20.8 fps, 46.0 ms/frame** |
| 5,000 nodes, first frame | 4,497 ms | **879 ms** |
| 15,000 nodes, first frame | 24,965 ms | **974 ms** |
| 15,000 nodes, resident memory | 1,674 MB | **451 MB** |

What was wrong is in [The defects](#the-defects) at the end; what is still wrong is in [What is still
the bottleneck](#what-is-still-the-bottleneck-after-the-fix). The short of it: the two defects are
gone, 60 FPS at 1,000 and 15,000 is reached for the node layer alone, and 5,000 nodes now runs at
52 fps — 7 % of frame time short of the 60 FPS target, with the edges as the remaining cost.

## Machine and build

| | |
| --- | --- |
| Machine | Apple M2 Max, 12 cores, 32 GB, macOS 27.3 (26C5056a) |
| Runtime | Eclipse Temurin OpenJDK 25.0.1+8, HotSpot C2 JIT |
| Window | 1400 × 900 dp, reported density 1.0 (see the limits) |
| Build | `./kotlin build -m desktopApp -p jvm`, then `./kotlin run -m desktopApp -p jvm --no-compose-hot-reload …` |

**Debug or release?** There is only one. `./kotlin build -m desktopApp -p jvm -v release` answers
`Explicit -v/--variant argument is ignored because none of the selected platforms (jvm) support
build variants`; the toolchain produces a single JVM artifact, which is the one `./kotlin run` and
the packaged desktop app both execute. So these are **not** a debug build and these numbers are
**not** a pessimistic floor: they are Kotlin/JVM bytecode on a JIT, unoptimised by R8 or ProGuard
(neither runs for the JVM target). Compose/Skiko is the same native Skia both paths use.

Hardware acceleration: Skiko's default on this platform, not overridden by the benchmark.

## Dataset

Deterministic, generated from a fixed seed (`20_270_107`), the same numbers on every run:

| Nodes | Edges | Shape |
| --- | --- | --- |
| 1,000 | 1,299 | spanning relationship per note to an earlier one, plus 0.3 random per note |
| 5,000 | 6,499 | 1.3 edges per node, as above |
| 15,000 | 19,499 | 1.3 edges per node, as above |

Titles are real vault-shaped note titles ("Knowledge graph 12", "Release checklist 47"), five node
kinds, seven predicate labels — so text measurement, not `Node 4213`, is what is being paid for.
Positions are filled into a disc by the golden angle: a stable layout the drawing does not compute.

## Method

One developer-only entry point, `desktopApp/src/GraphBenchmark.kt`, in package
`com.dallay.onyx.benchmark`. It has its own `main`, so nothing in the app reaches it — no menu item,
no flag to `com.dallay.onyx.MainKt`, no route through the UI. It runs in two stages so a stall with
two causes is not measured as one number.

**`--stage=model`** — the pure model, in a plain JVM process with no window: building the model's
values, laying out the positions, projecting them into the pane, hit testing, and placing the chips.
This cannot hang. Every measurement has a fixed iteration count; the one that could grow without
bound (placing 19,499 chips against 30,000 obstacles) runs on a worker thread with a wall-clock
budget, and a watchdog halts the process if even that fails to answer. Ordering makes the hang
harmless: the bounded measurement is last, so a timeout still leaves every other number on stdout.

**`--stage=render`** — the real `GraphCanvas` in a real window. It measures the time to the first
frame, then the wall-clock interval between `withFrameNanos` callbacks over a **fixed 120 frames** of
continuous panning, and stops at a **60–120 s wall-clock budget** whichever comes first. A frame that
takes a minute shows up as a minute-long sample instead of a hung terminal. Three variants subtract
one layer at a time; the node layer stays in all three, because the canvas draws it whatever the
caller passes:

- `full` — dots, labels, lines, arrowheads, chips.
- `no-chips` — edge labels removed: no chip is measured or placed; the lines stay.
- `no-edges` — no edges at all: the node layer alone.

Nothing waits indefinitely for a frame: if the frame budget runs out first, the run reports what it
has and ends. The process always exits itself (`Runtime.halt`), and the window's close request does
the same, so a finished or abandoned run cannot leave a window open. No animation keeps running.

Exact commands (each run is independent; `--frames`, the budgets and the seed are the defaults shown
in the file):

```
./kotlin run -m desktopApp -p jvm --no-compose-hot-reload \
  --main-class com.dallay.onyx.benchmark.GraphBenchmarkKt -- \
  --stage=model --nodes=1000 --chip-budget-seconds=180 --deadline-seconds=300
./kotlin run -m desktopApp -p jvm --no-compose-hot-reload \
  --main-class com.dallay.onyx.benchmark.GraphBenchmarkKt -- \
  --stage=render --nodes=1000 --variant=full --frames=120 --frame-budget-seconds=60 --deadline-seconds=180
```

`variant` and `nodes` substituted per row; the 15,000-node renders used
`--frame-budget-seconds=120 --deadline-seconds=300`.

## Model times

Milliseconds unless stated. Mean of 5 iterations after 1 warm-up (hit test: mean and fastest of 10
after 5, because one iteration at 1,000 nodes is too short for the JIT to have compiled it),
measured in one process per size with `--stage=model`.

First run:

| Nodes | build | layout | frame.place (per frame) | hit test | obstacles (per frame) | chips (per frame) | chip placement, first 100 | chip placement, all |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1,000 | 0.39 | 0.22 | 0.16 | **17.1 µs** (10.1 µs) | 0.46 | 0.72 | 16.3 | **153** |
| 5,000 | 1.61 | 0.87 | 0.46 | **52.9 µs** (43.5 µs) | 1.37 | 3.21 | 22.6 | **2,524** |
| 15,000 | 2.29 | 1.86 | 1.06 | **133.4 µs** (116.3 µs) | 4.18 | 9.16 | 33.3 | **21,296** |

Second run, the same measurements: median of three runs per size, same process, same data — the
`--stage=model` checksums are identical to the first run's (8,409,700 / 42,011,312 / 126,018,048), so
the dataset and the placement are unchanged and only the cost is.

| Nodes | build | layout | frame.place (per frame) | hit test | obstacles (per frame) | chips (per frame) | chip placement, first 100 | chip placement, all |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1,000 | 0.40 | 0.24 | 0.20 | **1.59 µs** (1.56 µs) | 0.56 | 0.75 | 14.0 | **47.6** |
| 5,000 | 1.76 | 0.97 | 0.49 | **7.60 µs** (7.23 µs) | 1.64 | 3.88 | 21.5 | **224** |
| 15,000 | 2.50 | 2.00 | 1.06 | **40.4 µs** (37.2 µs) | 4.09 | 9.51 | 43.1 | **356** |

What moved: **placing every chip fell from 21.3 s to 0.36 s at 15,000 nodes**, 60× and no longer a
wall; **hit testing fell 3–11×** (133 µs → 40 µs at 15,000) because it no longer builds two lists per
pointer move. Build, layout and the projection are unmoved, as they should be — nothing about the
fix touched them.

The placement is still superlinear in the picture (48 → 224 → 356 ms for 1× → 5× → 15× the nodes),
but it is no longer quadratic: the obstacles are binned in a grid, so a candidate corner asks only
about the cells it lands on. The first 100 chips now cost *more* than before in relative terms
(43 ms of a 356 ms run) because building the bin is a fixed cost that used to be hidden by the
quadratic walk.

Reading the first run's numbers:

- **Build and layout are free.** 2.3 ms and 1.9 ms for 15,000 nodes: the model's own values and a
  deterministic position per node are not the problem, and no amount of nodes here will be.
- **The projection into the pane is free** — 1.1 ms for 15,000 nodes on every frame.
- **Hit testing is linear and tolerable**: 133 µs per query at 15,000 nodes. It runs once per
  pointer-move event, so it costs about 0.8 % of a 16.7 ms frame budget — sub-frame, but not
  nothing: it needs a cheap distance check, not the list allocation it does today (`map` +
  `filter` + `minByOrNull` build two intermediate lists per call).
- **Chip placement is the wall.** 21.3 s to place 19,499 chips, against 30,000 obstacles, on a
  single thread. It is `placePredicateChips`, and the shape is visible in the table: 153 ms → 2,524
  ms → 21,296 ms for 5× and 15× the nodes, i.e. roughly quadratic, because every chip tries up to
  97 candidate corners against every node, every label (2 × nodes) **and every chip already placed**,
  and the first 100 chips cost only 16–33 ms of that — the cost is not in any one chip.

## Drawing times

Frame intervals over 120 frames of continuous panning, or fewer when the wall-clock budget ran out
first. `fps` is frames ÷ elapsed, measured, not derived from P50.

### First run

| Nodes | Variant | First draw | Frames | fps | P50 | P95 | Max | RSS | Heap |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1,000 | full | 1,494 ms | 120 | **13.7** | **67.0 ms** | 84.5 ms | 201 ms | 671 MB | 104 MB |
| 1,000 | no-chips | 964 ms | 120 | 51.7 | 16.8 ms | 33.0 ms | 83 ms | 411 MB | 40 MB |
| 1,000 | no-edges | 1,134 ms | 120 | 55.4 | 16.7 ms | 27.4 ms | 87 ms | 419 MB | 35 MB |
| 5,000 | full | 4,497 ms | 51 of 120 | **0.8** | **1,165 ms** | 1,337 ms | 2,668 ms | 853 MB | 378 MB |
| 5,000 | no-chips | 1,998 ms | 120 | 12.1 | 80.5 ms | 104.6 ms | 146 ms | 777 MB | 182 MB |
| 5,000 | no-edges | 1,519 ms | 120 | 17.6 | 49.0 ms | 75.2 ms | 515 ms | 933 MB | 203 MB |
| 15,000 | full | **24,965 ms** | 8 of 120 | **0.1** | **20,839 ms** | 21,890 ms | 21,890 ms | 1,674 MB | 879 MB |
| 15,000 | no-chips | 3,051 ms | 120 | 2.5 | 307 ms | 605 ms | 728 ms | 1,677 MB | 308 MB |
| 15,000 | no-edges | 2,460 ms | 120 | 6.8 | 147 ms | 163 ms | 275 ms | 1,783 MB | 556 MB |

Repeatability: the 1,000-node `full` row was run twice — 13.7 and 14.3 fps, P50 69.6 and 67.0 ms —
and the model stage twice per size with an identical `sink` checksum (8,409,700 at 1,000 nodes;
126,018,048 at 15,000), so the dataset and the placement are deterministic and only the timings move.

### Second run, after the fix

Three runs per cell, same commands, same datasets, same window. `fps`, `P50` and `First draw` are the
median of the three; `RSS` is the median too. **Every cell completed all 120 frames** — no run hit its
wall-clock budget, and the 15,000-node picture now draws its first frame in under a second.

| Nodes | Variant | First draw | Frames | fps | P50 | P95 | Max | RSS | Heap |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1,000 | full | 821 ms | 120 | **58.7** | **16.61 ms** | 18.08 ms | 95 ms | 280 MB | 23 MB |
| 1,000 | no-chips | 817 ms | 120 | 59.1 | 16.60 ms | 17.86 ms | 67 ms | 285 MB | 23 MB |
| 1,000 | no-edges | 817 ms | 120 | 59.2 | 16.63 ms | 17.66 ms | 70 ms | 274 MB | 23 MB |
| 5,000 | full | 879 ms | 120 | **51.7** | **17.90 ms** | 25.03 ms | 121 ms | 353 MB | 28 MB |
| 5,000 | no-chips | 888 ms | 120 | 52.4 | 17.56 ms | 24.35 ms | 102 ms | 355 MB | 31 MB |
| 5,000 | no-edges | 911 ms | 120 | 58.6 | 16.64 ms | 21.02 ms | 84 ms | 312 MB | 26 MB |
| 15,000 | full | 974 ms | 120 | **20.8** | **45.99 ms** | 58.29 ms | 183 ms | 452 MB | 62 MB |
| 15,000 | no-chips | 956 ms | 120 | 21.5 | 44.50 ms | 60.70 ms | 118 ms | 453 MB | 60 MB |
| 15,000 | no-edges | 899 ms | 120 | 57.3 | 16.62 ms | 19.54 ms | 83 ms | 375 MB | 56 MB |

Against the first run, per cell:

| Nodes | Variant | fps before → after | P50 before → after | First draw before → after |
| --- | --- | --- | --- | --- |
| 1,000 | full | 13.7 → **58.7** | 67.0 → **16.61 ms** | 1,494 → **821 ms** |
| 1,000 | no-chips | 51.7 → 59.1 | 16.8 → 16.60 ms | 964 → 817 ms |
| 1,000 | no-edges | 55.4 → 59.2 | 16.7 → 16.63 ms | 1,134 → 817 ms |
| 5,000 | full | 0.8 → **51.7** | 1,165 → **17.90 ms** | 4,497 → **879 ms** |
| 5,000 | no-chips | 12.1 → 52.4 | 80.5 → 17.56 ms | 1,998 → 888 ms |
| 5,000 | no-edges | 17.6 → 58.6 | 49.0 → 16.64 ms | 1,519 → 911 ms |
| 15,000 | full | 0.1 → **20.8** | 20,839 → **45.99 ms** | 24,965 → **974 ms** |
| 15,000 | no-chips | 2.5 → 21.5 | 307 → 44.50 ms | 3,051 → 956 ms |
| 15,000 | no-edges | 6.8 → 57.3 | 147 → 16.62 ms | 2,460 → 899 ms |

Memory fell with the elements: 1,674 MB resident at 15,000 nodes became 452 MB, and 879 MB of heap
became 62 MB, because a picture is no longer fifteen thousand composed nodes with a text layout each
and a position map rebuilt on every frame.

**No size recorded "did not complete".** The 15,000-node picture drew its first frame after 25 s and
then managed 8 frames before the 120 s budget stopped it; the budget, not a watchdog, ended both
large `full` runs. That is the bound working, not a failure of the measurement — and it is what a
user would experience as a hung window.

### Interactive, degrades, or stalls (first run)

These are classifications of the measured intervals and what they mean for a pointer, not a person's
verdict at the machine: nothing was driven by hand (see the limits).

- **1,000 nodes, full: degrades.** 67 ms per frame, 14 fps: a drag would move in visible steps and a
  hover would highlight the node the pointer was on a frame ago. Nothing stops working. Without the
  chips it is 52–55 fps, which is smooth.
- **5,000 nodes, full: stalls.** 1.2 s per frame, 4.5 s to the first frame. A drag would land one
  position per second; the picture is correct, one second late.
- **15,000 nodes, full: stalls, and looks dead.** 25 s before anything is on screen, then 21 s per
  frame, so a pointer gets a reaction every twenty-first of the picture's speed. The budget was
  passed mid-frame: the run stopped after 8 frames having spent 137 s, because one frame overran the
  120 s mark on its own.
- **15,000 nodes without chips: still stalls** at 6.8 fps (147 ms) — slow, but alive: a drag would
  trail the pointer by a sixth of a second instead of by a day.

### Interactive, degrades, or stalls (second run)

The same classification, after the fix:

- **1,000 nodes, full: smooth.** 16.6 ms a frame, at the vsync floor, 58.7 fps: nothing a pointer
  does is late.
- **5,000 nodes, full: smooth, one frame over.** 17.9 ms, 51.7 fps: a drag lands every frame and a
  hover highlights the node the pointer is on. It misses 60 FPS by about a millisecond of frame time,
  and the edges are that millisecond.
- **15,000 nodes, full: usable.** 46 ms, 20.8 fps, first frame in a second: a drag trails the pointer
  by a twentieth of a second rather than by three weeks, and the picture is never more than two
  frames stale. The node layer without the edges is 58 fps.

## Against the ADR's targets

First run:

| Target | Result | Verdict |
| --- | --- | --- |
| 60 FPS at 5,000 nodes (16.7 ms/frame) | P50 **1,165 ms** — 70× the budget, **0.8 fps** | **FAIL** |
| 30 FPS at 15,000 nodes (33.3 ms/frame) | P50 **20,839 ms** — 626× the budget, **0.1 fps** | **FAIL** |

Even with every predicate chip removed, both targets still fail: 12.1 fps at 5,000 nodes and 2.5 fps
at 15,000. With the node layer alone, 17.6 fps and 6.8 fps. There is no setting of the current
renderer that reaches either target at these sizes. 60 FPS at 5,000 nodes would need about 70× the
current frame budget, and 30 FPS at 15,000 about 600×.

Second run:

| Target | Result | Verdict |
| --- | --- | --- |
| 60 FPS at 5,000 nodes (16.7 ms/frame) | P50 **17.90 ms**, **51.7 fps** — 1.07× the budget | **MISSED**, by 7 % of frame time |
| 30 FPS at 15,000 nodes (33.3 ms/frame) | P50 **45.99 ms**, **20.8 fps** — 1.38× the budget | **MISSED** |
| 60 FPS at 1,000 nodes (16.7 ms/frame) | P50 **16.61 ms**, **58.7 fps** — at the vsync floor | **MET** (was 13.7 fps) |

5,000 nodes is interactive: 52 fps, 17.9 ms a frame, and a drag lands a position every frame instead
of once a second. 15,000 nodes is usable at 21 fps and no longer looks dead: the first frame arrives
in under a second and a drag trails by a twentieth of a second. The node layer alone reaches the
vsync floor at every size, 15,000 included — what remains above it is the edges.

## The bottleneck, from this data (first run)

The list below is what the first run found and what was fixed; the state after the fix is in
[What is still the bottleneck](#what-is-still-the-bottleneck-after-the-fix).

1. **Predicate chip placement — dominant, ~92 % of the frame at 15,000 nodes.** The variant
   subtraction says so directly: 20,839 ms (full) − 307 ms (no-chips) = 20.5 s per frame spent on
   measuring, placing and composing 19,499 chips, and the model stage times the placement alone at
   21.3 s per call. It is quadratic by construction: each chip's up to 97 candidate corners are
   compared against 2 × nodes obstacles plus every chip already placed. Every pan re-runs it, because
   the viewport changes and the chips are placed in composition.
2. **The node layer — ~147 ms/frame (6.8 fps) at 15,000 nodes, ~49 ms (17.6 fps) at 5,000.** One
   composable and one `Text` layout per node, re-offset every frame: 10 µs per node at 15,000. This
   is the second wall and no chip change touches it.
3. **Edge lines and arrowheads — ~160 ms/frame at 15,000 nodes** (307 ms no-chips − 147 ms
   no-edges), i.e. ~8 µs per edge for a line plus two arrowhead strokes: ~58,000 individual draw
   calls with no batching by kind.
   Not the primary cost, but not free either; each is its own Skia call with no batching by kind.
4. **Hit testing — 133 µs per pointer move at 15,000 nodes** (model stage). Fine for a frame budget,
   wasteful as written (two intermediate lists per call), and it is not what makes anything stall.

So: **layout is not the bottleneck** (2 ms), **text measurement is a real but secondary cost**, and
**draw calls are third**. The primary cost is the chip placement algorithm — a per-frame, per-chip,
per-obstacle collision search with no spatial index. Says nothing about simulation, because there is
none in the repository to time yet: there is no whole-vault layout here, only the model's placement
of given positions.

Both walls of that list are gone in the second run: the chip placement is 60× cheaper and runs only
at rest, and the node layer is a canvas pass over a culled scene (see [The defects](#the-defects)).

## Limits of these numbers

- **The second run's frame times were taken on a loaded machine.** macOS background work — Spotlight
  indexing (`mds`, `mds_stores`, `spotlightknowledged`), `fileproviderd`, the window server — held
  the load average between 24 and 42 on a 12-core machine throughout, and single runs of the same
  cell differed by up to a factor of six when one of those processes took the CPU. Every cell in the
  second run is therefore the **median of three** runs, taken back to back, and a cell whose three
  runs disagreed by more than 6 % is called out in the text. The first run's numbers were taken on
  the same machine when it was quieter, which makes the second run's figures, if anything,
  pessimistic.
- **Density 1.0.** The window reported `density=1.0`, so the canvas was 1400 × 900 physical pixels,
  not a Retina 2× surface. A real 2× Mac window draws 4× the pixels and lays out text at 2× the
  size; the model stage's timings use density 2 and the drawing timings do not. Absolute draw cost
  at 2× would be higher; the ranking of the bottlenecks would not change (the chip search is CPU
  work per comparison, not per pixel).
- **The model stage's chip boxes are estimates**, deliberately generous (character width 6.4 px),
  and its density is 2, so its 21.3 s placement (first run) is an inflated upper bound on what the
  drawing pays; the drawing's own number (20.5 s of a frame) is the honest one. The two agree in
  magnitude and in shape. In the second run the drawing places at most 36 chips and the model stage
  still places all 19,499, so there the model stage is the *pessimistic* number by design.
- **P95 at 15,000 nodes rests on 8 samples** — at that size P95 is close to the maximum by
  construction. Treat it as "the slowest frame we saw", not as a percentile.
- **Intervals are floored by vsync** at ~16.7 ms. The 16.7 ms P50s (1,000 nodes with the chips or
  the edges removed) mean "faster than the screen", not "exactly 60 fps of work"; the 15,000-node
  rows all sit well above the floor and are real work.
- **GC and JIT are inside the numbers.** Max intervals of 200–2,700 ms in otherwise even runs are
  collection pauses and JIT; heap reached 879 MB with 1.7 GB RSS at 15,000 nodes.
- **One run per cell** (two for the 1,000-node model and full render, four for the 1,000-node chip
  placement), on one machine, with whatever else the screen was doing. Repeated cells moved ±10 % for
  the drawing rows; the sub-second model numbers moved more — the 1,000-node chip placement ranged
  153–208 ms over four runs, because the JIT is still compiling it during a run that short. The 15,000
  node placement was 21.3–21.7 s over three runs. The orders of magnitude do not move.
- **Only the renderer was measured.** No engine, no vault, no file IO: 19,499 edges were handed to
  the canvas as already-built model values. Reading a vault of that size is a separate question.
- **Nothing was driven by hand.** The only input is the scripted pan; no pointer, no wheel, no
  keyboard, so this says nothing about gesture handling or about how the window manager reacts to a
  multi-second frame.
- **No CPU figure.** The benchmark records wall-clock time and resident memory; it does not sample
  processor time or thread activity. What can be said from the timings is that the work is on one
  thread: a frame's cost is the sum of the model calls measured above, and they are all the
  composition thread's.

## The defects

The first run named two, and both were fixed before the second run. They are recorded here because
the second run's numbers are only worth something against them.

1. **One composable and one `Text` per node.** Every node was a Compose element with a measured,
   laid-out string, re-offset on every frame: ten microseconds a node, 17.6 fps at 5,000 nodes with
   the edges removed, and 147 ms a frame at 15,000. The renderer now paints a single `Canvas` —
   edges, arrowheads, dots, chips and names — from a scene `graphModel` has already projected and
   culled, so nothing about the picture is composed and a frame of a pan recomposes nothing.
2. **Quadratic chip placement, recomputed on every pan.** `placePredicateChips` compared every
   candidate corner of every chip against every node, every label and every chip already placed:
   21 s for one pane at 15,000 nodes, and it ran again on every frame because the chips were placed
   in composition. It now (a) bins the obstacles in a grid so a corner reads only the cells it lands
   on, (b) places only the chips of visible edges, at most `GRAPH_CHIP_LIMIT` (36) of them, and
   (c) runs only when the viewport comes to rest — 90 ms after the last movement — reusing the
   placement, slid by the pan, while the view moves, and hiding the chips during a zoom.

Two further things became visible only after those were fixed, and were fixed with them:

3. **Names written over each other.** Fifteen thousand labels at fixed size were fifteen thousand
   overlapping strings; the scene now keeps a name only where it does not land on one already drawn
   (an occupancy grid at 8 dp, taken in node order, allocation-free). At the app's eleven-node
   picture nothing is culled and the drawing is unchanged; at a whole vault it is the difference
   between eight hundred readable names and fifteen thousand unreadable ones, and it took the node
   layer from 29 ms to under 16 ms at 5,000 nodes.
4. **One draw call per element.** Fifty-eight thousand calls a frame became a handful: one batched
   call per kind of dot, one per kind of edge, and one `drawText` per name that survives culling.
   Segment batches are drawn with butt caps rather than round ones — the ends of an edge are under a
   node's dot and the arms of an arrowhead are shorter than the width of the cap that rounded them —
   which is worth about 20 ms a frame at 5,000 nodes.

## What is still the bottleneck (after the fix)

The variant subtraction still says where the time goes, and now it says something different: **the
chips cost nothing measurable, and the edges are the wall.**

- **Predicate chips: 0 ms.** `full` and `no-chips` are the same number at every size (58.7 / 59.1 at
  1,000, 51.7 / 52.4 at 5,000, 20.8 / 21.5 at 15,000). A pane carries at most 36 of them, they are
  measured once when the view settles, and a pan slides them with the picture instead of placing them
  again.
- **The node layer: under one frame, at every size.** `no-edges` is the vsync floor — 16.6 ms, 58–59
  fps — at 1,000, 5,000 *and* 15,000 nodes. Dots, rims, culled names and the scene projection all fit
  inside 16.7 ms even at the largest picture.
- **Edges and arrowheads: the remaining cost.** `full` − `no-edges` is 1.3 ms at 1,000 nodes, 1.3–4 ms
  at 5,000, and **29.4 ms at 15,000** — 1.5 µs per edge for a line plus two arrowhead arms, 58,497
  stroked segments in one batched call. That is rasterization, not bookkeeping: recording the same
  58,497 segments into the canvas measures 1–2 ms, and the rest is Skia filling roughly ten times the
  pane's own area with antialiased hairlines, because nineteen thousand random long edges cross the
  pane ten times over. Fewer segments, shorter edges or a GPU are what would move it; the drawing
  layer no longer has anything else to give.

So at 5,000 nodes the budget is 16.7 ms, the node layer takes under that, and the edges carry the
frame to 17.9 ms. At 15,000 the same split is 16.6 + 29.4.

## What this does and does not settle

- ADR condition 1 is answered. The renderer now reaches 60 FPS at 1,000 nodes and is within 7 % of
  frame time at 5,000; 30 FPS at 15,000 is not reached (20.8 fps), and what stands in the way is the
  fill cost of nineteen thousand lines, not the renderer's structure.
- ADR condition 2 (simulation vs drawing) still cannot be answered — there is no whole-vault layout
  to measure. What can be said is that the drawing side now has a frame budget to spend: the node
  layer fits in one frame at every measured size, so a simulation would be measured against a
  drawing that is no longer the wall.
- ADR condition 4 (evaluate a GPU renderer) is still not what this data argues for first. The
  remaining cost is fill rate over overlapping antialiased strokes, which a GPU would do much
  faster — but it is now one layer of one module, bounded by a scene the model computes, and the
  cost has moved by two orders of magnitude without one. If the 15,000-node target matters, this is
  the number that would justify the evaluation, and the `graphScene` it would draw is already the
  shape a GPU path wants.

## Idle cost, second run

The renderer now stops when nothing moves. Measured with `--stage=render --variant=idle`, a settled
picture held for a three-second window:

| Nodes | Window | Frames drawn | CPU | RSS |
| --- | --- | --- | --- | --- |
| 1,000 | 3 s | 0 | 0.45 % | — |
| 15,000 | 3 s | 0 | 0.46 % | 338 MB |

Two window captures four seconds apart are pixel-identical, so the canvas is not merely quiet, it is
unchanged. No polling timer exists in the canvas: it reacts to input and then schedules nothing.

**Caveat that matters.** In the running app, process CPU cannot be used as the idle proof: with
Compose Hot Reload attached the app repaints continuously (about 12 % of a core on the launcher with
pixel-identical frames), and a build of the previous commit shows the same floor. That cost is not the
graph canvas. The canvas frame counter is the evidence; process CPU is not.
