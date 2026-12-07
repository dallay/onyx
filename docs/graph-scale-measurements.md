# Graph scale measurements

Status: measured, not yet acted on
Date: 2026-12-07
Answers condition 1 of [ADR 0001](adr/0001-graph-rendering.md): benchmark `graphCanvas` at 1,000,
5,000 and 15,000 nodes on a release build, recording frame time and memory. CPU is not among the
numbers — see the limits for why.

The short version: **both frame-rate targets fail, by two orders of magnitude.** The drawing is not
what costs: placing the predicate chips is.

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
one layer at a time, because the node layer cannot be removed without touching `graphCanvas` (it
composes one label element per node whatever the caller passes):

- `full` — dots, labels, lines, arrowheads, chips.
- `no-chips` — edge labels removed: no chip is measured, placed or composed; the lines stay.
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

| Nodes | build | layout | frame.place (per frame) | hit test | obstacles (per frame) | chips (per frame) | chip placement, first 100 | chip placement, all |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1,000 | 0.39 | 0.22 | 0.16 | **17.1 µs** (10.1 µs) | 0.46 | 0.72 | 16.3 | **153** |
| 5,000 | 1.61 | 0.87 | 0.46 | **52.9 µs** (43.5 µs) | 1.37 | 3.21 | 22.6 | **2,524** |
| 15,000 | 2.29 | 1.86 | 1.06 | **133.4 µs** (116.3 µs) | 4.18 | 9.16 | 33.3 | **21,296** |

Reading it:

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

**No size recorded "did not complete".** The 15,000-node picture drew its first frame after 25 s and
then managed 8 frames before the 120 s budget stopped it; the budget, not a watchdog, ended both
large `full` runs. That is the bound working, not a failure of the measurement — and it is what a
user would experience as a hung window.

### Interactive, degrades, or stalls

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

## Against the ADR's targets

| Target | Result | Verdict |
| --- | --- | --- |
| 60 FPS at 5,000 nodes (16.7 ms/frame) | P50 **1,165 ms** — 70× the budget, **0.8 fps** | **FAIL** |
| 30 FPS at 15,000 nodes (33.3 ms/frame) | P50 **20,839 ms** — 626× the budget, **0.1 fps** | **FAIL** |

Even with every predicate chip removed, both targets still fail: 12.1 fps at 5,000 nodes and 2.5 fps
at 15,000. With the node layer alone, 17.6 fps and 6.8 fps. There is no setting of the current
renderer that reaches either target at these sizes. 60 FPS at 5,000 nodes would need about 70× the
current frame budget, and 30 FPS at 15,000 about 600×.

## The bottleneck, from this data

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

## Limits of these numbers

- **Density 1.0.** The window reported `density=1.0`, so the canvas was 1400 × 900 physical pixels,
  not a Retina 2× surface. A real 2× Mac window draws 4× the pixels and lays out text at 2× the
  size; the model stage's timings use density 2 and the drawing timings do not. Absolute draw cost
  at 2× would be higher; the ranking of the bottlenecks would not change (the chip search is CPU
  work per comparison, not per pixel).
- **The model stage's chip boxes are estimates**, deliberately generous (character width 6.4 px),
  and its density is 2, so its 21.3 s placement is an inflated upper bound on what the drawing pays;
  the drawing's own number (20.5 s of a frame) is the honest one. The two agree in magnitude and in
  shape.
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

## What this does and does not settle

- ADR condition 1 is answered, and answered negatively: `graphCanvas` does not meet either frame
  target at 5,000 or 15,000 nodes.
- ADR condition 2 (simulation vs drawing) cannot be answered yet — there is no whole-vault layout to
  measure. What can be said is that the drawing side fails on its own, before any simulation runs.
- ADR condition 4 (evaluate a GPU renderer) is not what this data argues for first. The dominant
  cost at every size is a CPU collision search over text boxes, and the second is one composable per
  node; moving the draw calls to a GPU leaves both untouched. Spatial indexing of the chip
  placement — or placing a subset and culling the rest — is the change the data supports, and it
  should be measured against these numbers before anything is swapped out.
