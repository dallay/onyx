package com.dallay.onyx.benchmark

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.delay
import com.dallay.onyx.engine.GraphResult
import com.dallay.onyx.engine.NotesResult
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.ProcessEngineTransport
import com.dallay.onyx.engine.locateOnyxBinary
import com.dallay.onyx.graphcanvas.GraphCanvas
import com.dallay.onyx.graphcanvas.GraphCanvasState
import com.dallay.onyx.graphcanvas.GraphStyle
import com.dallay.onyx.graphmodel.GRAPH_CHIP_POSITION
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphFrame
import com.dallay.onyx.graphmodel.GraphLabelSide
import com.dallay.onyx.graphmodel.GraphMetrics
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphPoint
import com.dallay.onyx.graphmodel.GraphPredicateChip
import com.dallay.onyx.graphmodel.GraphRect
import com.dallay.onyx.graphmodel.GraphSize
import com.dallay.onyx.graphmodel.GraphViewport
import com.dallay.onyx.graphmodel.graphFrame
import com.dallay.onyx.graphmodel.graphMetrics
import com.dallay.onyx.graphmodel.hitTest
import com.dallay.onyx.graphmodel.placePredicateChips
import com.dallay.onyx.graphmodel.titleRect
import java.nio.file.Path
import java.util.Locale
import java.lang.management.ManagementFactory
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The developer-only scale benchmark for the graph renderer.
 *
 * It is not reachable from the app: nothing in the window's flow calls this file, no menu opens it,
 * and no argument to `com.dallay.onyx.MainKt` starts it. It is a second entry point, run
 * deliberately from a shell:
 *
 * ```
 * ./kotlin run -m desktopApp -p jvm --no-compose-hot-reload \
 *     --main-class com.dallay.onyx.benchmark.GraphBenchmarkKt -- --stage=model --nodes=1000
 * ./kotlin run -m desktopApp -p jvm --no-compose-hot-reload \
 *     --main-class com.dallay.onyx.benchmark.GraphBenchmarkKt -- --stage=render --nodes=1000
 * ```
 *
 * Two stages, because a picture can stall before it is ever drawn and a stall with two causes
 * measured as one number explains nothing:
 *
 * - `model` (the default) measures the pure model on the same data — building the model's values,
 *   laying the positions out, projecting them into the pane, hit testing and placing the predicate
 *   chips — in a plain JVM process with no window at all. It cannot hang: every measurement has a
 *   fixed iteration count, the one unbounded-looking one (chip placement) runs on a worker with a
 *   wall-clock deadline, and a watchdog halts the process if even that fails to answer.
 * - `render` draws the real [GraphCanvas] in a window, reports the time to the first frame and then
 *   the intervals of a **fixed number of frames** of continuous panning, within a wall-clock budget.
 *   When the budget runs out first, that is the result: the run says how many frames it managed and
 *   stops. Nothing here waits indefinitely for a frame that may never arrive, and the process always
 *   exits on its own — the window cannot be left open.
 *
 * Everything is printed as `RESULT key=value …` lines, flushed as they are printed, so a watchdog
 * halt still leaves the numbers already measured on stdout.
 */
fun main(args: Array<String>) {
    val options = BenchmarkOptions.parse(args)
    when (options.stage) {
        Stage.Model -> runModel(options)
        Stage.Render -> runRender(options)
    }
}

/** What the model can be asked, and what the renderer can be asked, kept apart on purpose. */
private enum class Stage(val label: String) {
    Model("model"),
    Render("render"),
}

/**
 * What the renderer is asked to draw, and — in [Idle] — how it is asked to behave once the picture
 * has stopped changing. The node layer is always drawn, so the three drawing variants subtract the
 * layers below it to show which one the cost comes from:
 *
 * - [Full] draws the whole picture: dots, labels, lines, arrowheads and predicate chips.
 * - [NoChips] drops every edge *label*, so no chip is measured or placed; the lines are still drawn.
 * - [NoEdges] drops the edges, leaving the node layer on its own.
 * - [Idle] draws the whole picture and then *stops*: no pan, no input, one quiet window, and the
 *   frames the canvas draws during it. Obsidian halts its render loop after 60 idle frames and its
 *   simulation at `alpha <= 0.001`; this row is the equivalent sentence for our renderer — a settled
 *   graph, with no pointer, does not draw — stated as a measurement instead of a claim. It is not a
 *   drawing variant: it is the one row that says idleness costs nothing.
 */
private enum class Variant(val label: String) {
    Full("full"),
    NoChips("no-chips"),
    NoEdges("no-edges"),
    Idle("idle"),
}

/** The benchmark's settings, with the defaults the recorded table was produced with. */
private data class BenchmarkOptions(
    val nodes: Int,
    val stage: Stage,
    /** How many frames the render stage samples before it stops, whatever they cost. */
    val frames: Int,
    /** The wall-clock budget for those frames; past it the stage reports what it has and stops. */
    val frameBudgetSeconds: Int,
    val variant: Variant,
    /** The wall-clock budget for placing every predicate chip, the one quadratic measurement. */
    val chipBudgetSeconds: Int,
    /**
     * How long the idle variant watches a settled picture before it reports, in milliseconds.
     *
     * Long enough to be honest about a loop that waits for input rather than for a tick: the chip
     * placement happens 90 ms after the last movement, so a window of a couple of seconds would catch
     * a hidden timer waking up at any plausible interval.
     */
    val idleWindowMillis: Int,
    /** The halt that guarantees this process ends, whatever a stage is doing. */
    val deadlineSeconds: Int,
    /**
     * A vault to draw instead of a generated one, or `null` for the generated datasets.
     *
     * The render stage measures the drawing, so a vault-shaped picture of the same size is normally
     * enough; this is for the times it is not — when the question is what *this* vault's picture
     * costs, with its own titles, kinds and degree. The notes and relationships come from the
     * engine and the positions from the same deterministic disc, because the drawing is what is
     * being measured and not the layout.
     */
    val vault: Path? = null,
    /**
     * How big the dots are drawn, as the whole-vault pane draws them.
     *
     * The one drawing option the picture's *density* asks for: a whole vault's dots are smaller than
     * a neighbourhood's so the lines stay visible, and a measurement of that picture has to draw what
     * the app draws. One is the neighbourhood's own size.
     */
    val dotScale: Float = 1f,
    /** How much coarser the name grid is drawn, as the whole-vault pane draws it. */
    val labelCellScale: Float = 1f,
) {
    companion object {
        fun parse(args: Array<String>): BenchmarkOptions {
            val values = args.mapNotNull { argument ->
                val parts = argument.split('=', limit = 2)
                if (parts.size == 2) parts[0].removePrefix("--") to parts[1] else null
            }.toMap()
            return BenchmarkOptions(
                nodes = values["nodes"]?.toIntOrNull() ?: 1_000,
                stage = if (values["stage"] == "render") Stage.Render else Stage.Model,
                frames = values["frames"]?.toIntOrNull() ?: 120,
                frameBudgetSeconds = values["frame-budget-seconds"]?.toIntOrNull() ?: 60,
                variant = when (values["variant"]) {
                    "no-chips" -> Variant.NoChips
                    "no-edges" -> Variant.NoEdges
                    "idle" -> Variant.Idle
                    else -> Variant.Full
                },
                idleWindowMillis = values["idle-window-ms"]?.toIntOrNull() ?: 2_000,
                chipBudgetSeconds = values["chip-budget-seconds"]?.toIntOrNull() ?: 60,
                deadlineSeconds = values["deadline-seconds"]?.toIntOrNull() ?: 180,
                vault = values["vault"]?.let(Path::of),
                dotScale = values["dot-scale"]?.toFloatOrNull() ?: 1f,
                labelCellScale = values["label-cell-scale"]?.toFloatOrNull() ?: 1f,
            )
        }
    }
}

/** The screen density the model stage assumes: the one this benchmark's window gets on a Mac. */
private const val DENSITY = 2f

/** The window the render stage draws into, in dp, so a model stage and a frame frame the same picture. */
private const val WINDOW_WIDTH_DP = 1400f
private const val WINDOW_HEIGHT_DP = 900f

/** How long a settled picture waits before the idle row starts counting: past the chip placement. */
private const val IDLE_SETTLE_MILLIS = 500L

/** The seed every dataset is generated from, so two runs measure the same graph. */
private const val SEED = 20_270_107L

/** A line on stdout, flushed at once: a watchdog halt must not swallow the numbers already printed. */
private fun report(line: String) {
    println(line)
    System.out.flush()
}

/**
 * Halts the process if the stage is still running after [seconds] and says so, so a stall is
 * attributed instead of looking like a hung command. This is the only guard that can interrupt work
 * the stage itself cannot see the end of — a frame that never arrives, or a placement still running.
 */
private fun startWatchdog(seconds: Int, stage: String, nodes: Int, variant: Variant) {
    Thread({
        try {
            Thread.sleep(seconds * 1_000L)
        } catch (_: InterruptedException) {
            return@Thread
        }
        report(
            "RESULT stage=$stage nodes=$nodes variant=${variant.label} measured=false " +
                "did_not_complete=watchdog timeout_s=$seconds",
        )
        Runtime.getRuntime().halt(70)
    }, "graph-benchmark-watchdog").apply { isDaemon = true }.start()
}

// ---------------------------------------------------------------------------------------------
// Model stage: no window, no Compose, fixed iteration counts.
// ---------------------------------------------------------------------------------------------

/**
 * Every model-side cost of one size, measured separately because they are paid at different times:
 * the build and the layout once when the picture is made; the projection, the obstacles and the
 * chip boxes on every frame; the hit test on every pointer move; and the chip placement on every
 * frame that has to place them again.
 */
private fun runModel(options: BenchmarkOptions) {
    startWatchdog(options.deadlineSeconds, Stage.Model.label, options.nodes, options.variant)

    val generated = measure(iterations = 1) { SyntheticGraph.source(options.nodes) }
    report(
        "RESULT stage=model nodes=${options.nodes} generate_ms=${generated.milliseconds.round()} " +
            "vault_notes=${generated.value.notes.size} vault_relations=${generated.value.relations.size}",
    )

    val built = measure(iterations = 5, warmup = 1) {
        SyntheticGraph.build(generated.value)
    }
    val graph = built.value
    report(
        "RESULT stage=model nodes=${graph.nodes.size} edges=${graph.edges.size} " +
            "index=${graph.byId.size} build_ms=${built.milliseconds.round(2)}",
    )

    val layout = measure(iterations = 5, warmup = 1) { SyntheticGraph.layout(graph.nodes) }
    val nodes = layout.value
    report("RESULT stage=model nodes=${nodes.size} layout_ms=${layout.milliseconds.round(2)}")

    val metrics = graphMetrics(DENSITY)
    val pane = GraphSize(WINDOW_WIDTH_DP * DENSITY, WINDOW_HEIGHT_DP * DENSITY)
    val frame = graphFrame(pane, metrics)
    val viewport = GraphViewport()

    // The same walk the drawing does on every frame: place every node from the frame's own box.
    var sink = 0f
    val placed = measure(iterations = 5, warmup = 1) {
        for (node in nodes) sink += frame.place(node.position, viewport).x
    }
    report(
        "RESULT stage=model nodes=${nodes.size} frame_place_ms=${placed.milliseconds.round(3)}",
    )

    // A pointer moving over the picture asks this on every move event.
    val queries = 100
    // Warmed up longer than the rest: the loop is a hundred walks over the whole picture, so one
    // iteration of it at a thousand nodes is too short for the JIT to have compiled it, and an
    // interpreted first answer would be a wrong one.
    val hits = measure(iterations = 10, warmup = 5) {
        repeat(queries) { index ->
            val point = GraphOffset(
                pane.width * (index % 10) / 10f + 0.5f,
                pane.height * (index / 10) / (queries / 10) + 0.5f,
            )
            hitTest(nodes, point, frame, viewport, metrics)?.let { sink += it.label.length }
        }
    }
    report(
        "RESULT stage=model nodes=${nodes.size} hit_test_us=" +
            (hits.milliseconds * 1_000.0 / queries).round(2) +
            " hit_test_min_us=" + (hits.minMilliseconds * 1_000.0 / queries).round(2),
    )

    // What the drawing needs before it can place a chip: a box per node and per label, and one chip
    // per labelled edge with the text already measured.
    val obstacles = measure(iterations = 5, warmup = 1) { obstaclesOf(nodes, frame, viewport, pane, metrics) }
    report(
        "RESULT stage=model nodes=${nodes.size} obstacles=${obstacles.value.size} " +
            "obstacles_ms=${obstacles.milliseconds.round(3)}",
    )

    // The drawing resolves an edge's ends through the picture it was handed, which is the laid-out
    // one: the position it places is the one on screen, not the raw layout input.
    val placedById = nodes.associateBy { it.id }
    val chips = measure(iterations = 5, warmup = 1) {
        chipsOf(graph.edges, placedById, frame, viewport, metrics)
    }
    report(
        "RESULT stage=model nodes=${nodes.size} chips=${chips.value.size} " +
            "chips_ms=${chips.milliseconds.round(3)}",
    )

    val bounds = GraphRect(GraphOffset.Zero, pane).deflate(metrics.hairline)
    val step = ((chips.value.maxOfOrNull { it.size.height } ?: 0f) + metrics.chipGap) / 2f
    val chipList = chips.value

    // The first hundred chips trip over every obstacle there is, so this is the affordable sample
    // that lets a stalled size still say how its cost grows with the picture.
    val sample = measure(iterations = 1) {
        placePredicateChips(chipList.take(100), obstacles.value, bounds, step, metrics.chipGap)
    }
    report(
        "RESULT stage=model nodes=${nodes.size} chip_placement_first_100_ms=" +
            sample.milliseconds.round(),
    )

    // The whole set is the one measurement that can run for minutes — it compares every chip's
    // candidate corners against every node, label and already-placed chip — so it runs on a worker
    // with a deadline. A size that cannot finish is a result: it says so and the run ends here,
    // because nothing else is left to measure.
    val full = measureBounded(options.chipBudgetSeconds.toLong()) {
        placePredicateChips(chipList, obstacles.value, bounds, step, metrics.chipGap)
    }
    if (full == null) {
        report(
            "RESULT stage=model nodes=${options.nodes} chip_placement_full_ms=not_measured " +
                "did_not_complete_s=${options.chipBudgetSeconds} " +
                "sink=${sink.toLong()}",
        )
    } else {
        report(
            "RESULT stage=model nodes=${options.nodes} " +
                "chip_placement_full_ms=${full.milliseconds.round()} " +
                "placed=${full.value.size} sink=${sink.toLong()}",
        )
    }
    // The worker of a bounded measurement cannot be interrupted; leaving now is what stops it.
    Runtime.getRuntime().halt(0)
}

/**
 * A real vault's picture for the render stage: the notes and relationships from the engine, placed
 * on the same deterministic disc.
 *
 * The engine is asked through the shared client the app uses — `list` for every note, `graph` for
 * every relationship — so the picture has the vault's own titles, kinds and degree, which is what
 * the drawing pays for. The positions are the disc: this stage is not measuring the simulation, and
 * paying for it here would be measuring something else.
 */
private object VaultSource {
    fun drawable(vault: Path, variant: Variant): DrawableGraph {
        val binary = locateOnyxBinary()
        val client = OnyxClient(ProcessEngineTransport.launch(binary, vault))
        val listed: NotesResult
        val edges: GraphResult
        try {
            listed = client.list()
            edges = client.graph()
        } finally {
            client.close()
        }
        val drawn = SyntheticGraph.layout(
            listed.notes.map { note ->
                GraphNode(
                    id = "path:${note.path}",
                    label = note.title,
                    styleKey = note.kind,
                    position = GraphPoint.Centre,
                    detail = "${note.kind} · ${note.path}",
                )
            },
        )
        val kept = drawn.associateBy { it.id }
        val relations = edges.edges.mapNotNull { edge ->
            val source = kept["path:${edge.source.path}"] ?: return@mapNotNull null
            val target = kept["path:${edge.target.path}"] ?: return@mapNotNull null
            GraphEdge(source.id, target.id, edge.predicate)
        }
        val left = when (variant) {
            Variant.Full, Variant.Idle -> relations
            Variant.NoChips -> relations.map { edge -> edge.copy(label = null) }
            Variant.NoEdges -> emptyList()
        }
        return DrawableGraph(drawn, left, kept)
    }
}

/** The box every chip has to stay out of: each node's dot and each node's label. */
private fun obstaclesOf(
    nodes: List<GraphNode>,
    frame: GraphFrame,
    viewport: GraphViewport,
    pane: GraphSize,
    metrics: GraphMetrics,
): List<GraphRect> = nodes.flatMap { node ->
    val at = frame.place(node.position, viewport)
    val radius = if (node.focused) metrics.focusRadius else metrics.nodeRadius
    listOf(
        GraphRect(center = at, radius = radius + metrics.chipGap),
        titleRect(node, at, pane, metrics),
    )
}

/**
 * One predicate chip per labelled edge, with the box its text needs.
 *
 * The drawing measures the text with the platform's measurer; here its width is estimated from the
 * characters, which keeps the text measurer out of the model's way — it is the drawing's cost, and
 * the render stage measures it. The estimate is deliberately generous, so the boxes reserved are at
 * least as large as the drawn ones.
 */
private fun chipsOf(
    edges: List<GraphEdge>,
    byId: Map<String, GraphNode>,
    frame: GraphFrame,
    viewport: GraphViewport,
    metrics: GraphMetrics,
): List<GraphPredicateChip> = edges.mapNotNull { edge ->
    if (edge.sourceId == edge.targetId) return@mapNotNull null
    val text = edge.label?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val from = byId[edge.sourceId] ?: return@mapNotNull null
    val to = byId[edge.targetId] ?: return@mapNotNull null
    val fromAt = frame.place(from.position, viewport)
    val span = frame.place(to.position, viewport) - fromAt
    val length = span.getDistance()
    if (length <= 0f) return@mapNotNull null
    GraphPredicateChip(
        sourceId = edge.sourceId,
        targetId = edge.targetId,
        text = text,
        anchor = fromAt + span * GRAPH_CHIP_POSITION,
        direction = span / length,
        size = GraphSize(
            width = minOf(metrics.chipMaxWidth.toFloat(), text.length * 6.4f) + metrics.chipPadX * 2f,
            height = 15f * DENSITY + metrics.chipPadY * 2f,
        ),
    )
}

// ---------------------------------------------------------------------------------------------
// Render stage: the real canvas, a fixed number of frames, and a deadline.
// ---------------------------------------------------------------------------------------------

/**
 * The render side: the real canvas in a real window, sampled over a fixed number of frames.
 *
 * The pan is applied to the same [GraphCanvasState] the app's toolbar drives, so every frame does
 * the work a user's drag does: place every node, build every obstacle, measure and place every chip,
 * compose every label and draw. A frame interval is the wall clock between two `withFrameNanos`
 * callbacks, so a frame that takes a second shows up as one sample of a second rather than as a
 * dropped frame nobody notices.
 *
 * Two bounds, both wall-clock or counted, never open-ended: [BenchmarkOptions.frames] frames at
 * most, and [BenchmarkOptions.frameBudgetSeconds] seconds at most. The first frame is bounded by the
 * process watchdog alone — a frame that never arrives cannot be waited out politely.
 */
private fun runRender(options: BenchmarkOptions) {
    val processStart = System.nanoTime()
    val graph = options.vault?.let { vault -> VaultSource.drawable(vault, options.variant) }
        ?: SyntheticGraph.drawable(options.nodes, options.variant)
    report(
        "RESULT stage=render nodes=${graph.nodes.size} edges=${graph.edges.size} " +
            "variant=${options.variant.label} " +
            "generate_ms=${((System.nanoTime() - processStart) / 1_000_000.0).round()}",
    )
    startWatchdog(options.deadlineSeconds, Stage.Render.label, options.nodes, options.variant)

    val state = GraphCanvasState()
    try {
        application {
            Window(
                onCloseRequest = { Runtime.getRuntime().halt(0) },
                state = rememberWindowState(size = DpSize(WINDOW_WIDTH_DP.dp, WINDOW_HEIGHT_DP.dp)),
                title = "Onyx graph benchmark — ${graph.nodes.size} nodes",
            ) {
                val composedAt = remember { System.nanoTime() }
                val density = LocalDensity.current.density
                LaunchedEffect(Unit) {
                    report("RESULT stage=render nodes=${graph.nodes.size} density=$density")

                    var firstFrame = 0L
                    withFrameNanos { frameTime -> firstFrame = frameTime }
                    val firstDrawnAt = System.nanoTime()
                    report(
                        "RESULT stage=render nodes=${graph.nodes.size} variant=${options.variant.label} " +
                            "first_draw=true " +
                            "first_draw_ms=${((firstDrawnAt - processStart) / 1_000_000.0).round()} " +
                            "compose_to_first_draw_ms=" +
                            "${((firstDrawnAt - composedAt) / 1_000_000.0).round()}",
                    )

                    // The idle row is the one that does not drive anything: it lets the picture
                    // settle and then watches whether the canvas draws a frame at all.
                    if (options.variant == Variant.Idle) {
                        measureIdle(state, options, graph.nodes.size)
                        Runtime.getRuntime().halt(0)
                    }

                    val intervals = ArrayList<Long>(options.frames)
                    var previous = firstDrawnAt
                    val animationStart = previous
                    val budgetNanos = options.frameBudgetSeconds * 1_000_000_000L
                    var step = 0
                    // Bounded twice: by the frame count and by the clock. A `while (true)` here is
                    // what hung the previous attempt — a frame that takes a minute never lets the
                    // break condition be reached by counting alone.
                    while (intervals.size < options.frames) {
                        if (System.nanoTime() - animationStart >= budgetNanos) break
                        withFrameNanos { }
                        val now = System.nanoTime()
                        intervals += now - previous
                        previous = now
                        step++
                        // A drag, as the pointer delivers one: the whole picture moves every frame.
                        state.viewport = GraphViewport(offset = GraphOffset(sin(step * 0.05f) * 24f, 0f))
                    }

                    val elapsedMs = (System.nanoTime() - animationStart) / 1_000_000.0
                    if (intervals.isEmpty()) {
                        report(
                            "RESULT stage=render nodes=${graph.nodes.size} " +
                                "variant=${options.variant.label} measured=false " +
                                "did_not_complete=no_frame_after_first " +
                                "budget_s=${options.frameBudgetSeconds}",
                        )
                        Runtime.getRuntime().halt(0)
                    }
                    val sorted = intervals.sorted()
                    val p50 = sorted[(sorted.size * 0.50).toInt().coerceAtMost(sorted.lastIndex)]
                    val p95 = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)]
                    report(
                        "RESULT stage=render nodes=${graph.nodes.size} variant=${options.variant.label} " +
                            "measured=true frames=${intervals.size} " +
                            "target_frames=${options.frames} " +
                            "budget_hit=${intervals.size < options.frames} " +
                            "elapsed_ms=${elapsedMs.round()} fps=${(intervals.size * 1_000.0 / elapsedMs).round(1)} " +
                            "p50_ms=${(p50 / 1_000_000.0).round(2)} " +
                            "p95_ms=${(p95 / 1_000_000.0).round(2)} " +
                            "max_ms=${(sorted.last() / 1_000_000.0).round(2)} " +
                            // The counter the idle row reads, shown here too so the two rows are
                            // comparable: a pan draws, and this is the number that says so.
                            "drawn=${state.framesDrawn} " +
                            "rss_mb=${residentMegabytes().let { if (it.isNaN()) "n/a" else it.round() }} " +
                            "heap_mb=${heapMegabytes().round()}",
                    )
                    // The window is closed by ending the application, and the process with it, so a
                    // finished run can never leave one open.
                    Runtime.getRuntime().halt(0)
                }
                Box(Modifier.fillMaxSize().background(BACKDROP)) {
                    GraphCanvas(
                        nodes = graph.nodes,
                        edges = graph.edges,
                        style = BENCHMARK_STYLE,
                        modifier = Modifier.fillMaxSize(),
                        state = state,
                        dotScale = options.dotScale,
                        labelCellScale = options.labelCellScale,
                    )
                }
            }
        }
    } catch (failure: Throwable) {
        report(
            "RESULT stage=render nodes=${options.nodes} variant=${options.variant.label} " +
                "measured=false failed=${failure::class.simpleName} message=${failure.message}",
        )
        Runtime.getRuntime().halt(71)
    }
}

/**
 * Watches a picture that nobody is touching and reports what it cost.
 *
 * The contract the renderer promises is the one Obsidian states in its own source — *a settled graph
 * with no pointer does not draw* — and this is the row that makes it measurable instead of assumed:
 *
 * 1. Wait [IDLE_SETTLE_MILLIS] past the first frame. The last thing that changes on its own is the
 *    predicate-chip placement, 90 ms after the view last moved, and that placement is one more
 *    composition and one more draw; waiting well past it means the picture really is at rest before
 *    the counting starts.
 * 2. Remember the canvas's own frame counter ([GraphCanvasState.framesDrawn]) and the process's CPU
 *    time.
 * 3. Sleep for [BenchmarkOptions.idleWindowMillis] with nothing but `delay`, which uses the
 *    dispatcher's timer and not the frame clock, so the measurement cannot keep the frame loop
 *    alive by watching it.
 * 4. Report the frames drawn and the CPU time spent in that window.
 *
 * Zero frames is the result the renderer is expected to give: there is no `withFrameNanos` loop, no
 * repeating animation and no polling timer anywhere in [GraphCanvas] — the canvas is invalidated by
 * a change of viewport, pointer, cursor or picture, and by nothing else — so an idle picture is
 * event-driven and the next frame is the next input. A non-zero count here is a real finding: some
 * part of the pane is scheduling work while nothing moves, and the number says how much.
 */
private suspend fun measureIdle(state: GraphCanvasState, options: BenchmarkOptions, nodes: Int) {
    delay(IDLE_SETTLE_MILLIS)
    val drawnBefore = state.framesDrawn
    val cpuBefore = processCpuNanos()
    val startedAt = System.nanoTime()
    delay(options.idleWindowMillis.toLong())
    val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000.0
    val frames = state.framesDrawn - drawnBefore
    val cpuNanos = processCpuNanos()?.let { current -> cpuBefore?.let { current - it } }
    report(
        "RESULT stage=render nodes=$nodes variant=${options.variant.label} measured=true " +
            "idle_window_ms=${elapsedMillis.round()} idle_frames=$frames " +
            "idle_ok=${frames == 0L} drawn_total=${state.framesDrawn} " +
            "idle_cpu_ms=${cpuNanos?.let { (it / 1_000_000.0).round(2) } ?: "n/a"} " +
            "idle_cpu_pct=" +
            (cpuNanos?.let { (it / (elapsedMillis * 1_000_000.0) * 100.0).round(2) } ?: "n/a") +
            " rss_mb=${residentMegabytes().let { if (it.isNaN()) "n/a" else it.round() }} " +
            "heap_mb=${heapMegabytes().round()}",
    )
}

/**
 * This process's own CPU time in nanoseconds, if the host can report it.
 *
 * Resident memory alone cannot say "idle costs nothing": a process can hold 400 MB and burn no
 * cycles, or hold the same 400 MB and re-draw sixty times a second. CPU time over the idle window is
 * the honest second number, and the frame counter is the first.
 */
private fun processCpuNanos(): Long? = try {
    (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)
        ?.processCpuTime
} catch (_: Throwable) {
    null
}

/** This process's resident set in megabytes, if the host can report it. */
private fun residentMegabytes(): Double {
    val pid = ProcessHandle.current().pid()
    return try {
        val process = ProcessBuilder("ps", "-o", "rss=", "-p", pid.toString()).start()
        val kibibytes = process.inputStream.bufferedReader().readText().trim().toLongOrNull()
        process.waitFor()
        (kibibytes ?: return Double.NaN) / 1024.0
    } catch (_: Exception) {
        Double.NaN
    }
}

/** The heap this process is holding, in megabytes. */
private fun heapMegabytes(): Double {
    val runtime = Runtime.getRuntime()
    return (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
}

private fun Double.round(decimals: Int = 1): String =
    String.format(Locale.ROOT, "%.${decimals}f", this)

/** A neutral palette: the benchmark measures the drawing, not Onyx's theme. */
private val BACKDROP = Color(0xFF16181D)

private val BENCHMARK_STYLE = GraphStyle(
    background = BACKDROP,
    colorOf = { key ->
        when (key) {
            "index" -> Color(0xFF7AA2F7)
            "daily" -> Color(0xFF9ECE6A)
            "source" -> Color(0xFFE0AF68)
            "project" -> Color(0xFFBB9AF7)
            else -> Color(0xFF7DCFFF)
        }
    },
    edge = Color(0xFF3B4048),
    edgeRaised = Color(0xFF7AA2F7),
    focusNode = Color(0xFF7AA2F7),
    placeholderNode = Color(0xFF565B66),
    nodeRing = Color(0xFFC0CAF5),
    focusRing = Color(0xFF7AA2F7),
    label = Color(0xFFA9B1D6),
    labelRaised = Color(0xFFC0CAF5),
    labelHover = Color(0xFF24283B),
    chipText = Color(0xFF737AA2),
    chipTextRaised = Color(0xFFC0CAF5),
    cardSurface = Color(0xFF1F2335),
    cardBorder = Color(0xFF2F3549),
    cardTitle = Color(0xFFC0CAF5),
    cardDetail = Color(0xFF737AA2),
    labelStyle = TextStyle(fontSize = 11.sp),
    chipStyle = TextStyle(fontSize = 9.sp),
    cardTitleStyle = TextStyle(fontSize = 13.sp),
    cardDetailStyle = TextStyle(fontSize = 11.sp),
)

// ---------------------------------------------------------------------------------------------
// The dataset: a whole vault's shape, generated the same way on every run.
// ---------------------------------------------------------------------------------------------

/** One note as a vault hands it over: an identity and words, with no geometry yet. */
private class RawNote(val id: String, val title: String, val kind: String, val detail: String)

/** One relationship between two notes, named by its predicate. */
private class RawRelation(val sourceId: String, val targetId: String, val predicate: String)

/** What a generated size is: the vault's notes and relationships, before any model value exists. */
private class Vault(val notes: List<RawNote>, val relations: List<RawRelation>)

/** A graph ready to draw, and the id index the canvas and the chip placement both need. */
private class DrawableGraph(val nodes: List<GraphNode>, val edges: List<GraphEdge>, val byId: Map<String, GraphNode>)

/**
 * A whole-vault picture of [size] notes, generated the same way on every run.
 *
 * The shape of a real vault, not a grid: a spanning relationship so the picture is connected, then
 * the rest of the edges drawn at random between any two notes, with roughly 1.3 relationships per
 * note. Ids and labels are what the app's own model holds — `path:` keys and note titles — because a
 * benchmark that measures a `Node 4213` label measures a different text-layout cost from the one a
 * vault pays.
 */
private object SyntheticGraph {
    /** The vault's raw material: what a real one would hand the model, timed on its own. */
    fun source(size: Int): Vault {
        val random = Random(SEED)
        val notes = ArrayList<RawNote>(size)
        for (index in 0 until size) {
            val topic = TOPICS[index % TOPICS.size]
            val title = "$topic ${index / TOPICS.size + 1}"
            notes += RawNote(
                id = "path:notes/${slug(title)}.md",
                title = title,
                kind = KINDS[index % KINDS.size],
                detail = "${KINDS[index % KINDS.size]} · notes/${slug(title)}.md",
            )
        }

        val relations = ArrayList<RawRelation>((size * 1.3f).toInt())
        // One relationship per note to an earlier one, so the graph is connected the way a vault is;
        // then the remaining 0.3 per note between arbitrary pairs.
        for (index in 1 until size) {
            relations += RawRelation(
                sourceId = notes[(index - 1) / 2].id,
                targetId = notes[index].id,
                predicate = PREDICATES[random.nextInt(PREDICATES.size)],
            )
        }
        repeat((size * 0.3f).toInt()) {
            if (size == 0) return@repeat
            relations += RawRelation(
                sourceId = notes[random.nextInt(size)].id,
                targetId = notes[random.nextInt(size)].id,
                predicate = PREDICATES[random.nextInt(PREDICATES.size)],
            )
        }
        return Vault(notes, relations)
    }

    /** The model's own values, as the app's adapter builds them from a vault's records. */
    fun build(vault: Vault): DrawableGraph {
        val nodes = ArrayList<GraphNode>(vault.notes.size)
        for ((index, note) in vault.notes.withIndex()) {
            nodes += GraphNode(
                id = note.id,
                label = note.title,
                styleKey = note.kind,
                position = GraphPoint.Centre,
                focused = index == 0,
                placeholder = index % 10 == 9,
                detail = note.detail,
            )
        }
        val edges = ArrayList<GraphEdge>(vault.relations.size)
        for (relation in vault.relations) {
            edges += GraphEdge(relation.sourceId, relation.targetId, relation.predicate)
        }
        return DrawableGraph(nodes, edges, nodes.associateBy { it.id })
    }

    /**
     * Where each node sits: a disc filled outwards, deterministic in the node's index.
     *
     * The shape a real layout returns — points in the model's own `0..1` space, computed once and
     * never per frame. The real layouts are the ring around the focus in `sharedUI` (capped at a
     * neighbourhood) and the engine's force simulation behind `layout` for a whole vault; this disc
     * is neither, deliberately: the render stage measures the drawing, and a layout whose cost is
     * being measured elsewhere must not be paid for here.
     */
    fun layout(nodes: List<GraphNode>): List<GraphNode> {
        val size = nodes.size
        if (size == 0) return nodes
        val placed = ArrayList<GraphNode>(size)
        for ((index, node) in nodes.withIndex()) {
            val angle = index * GOLDEN_ANGLE
            val radius = if (size <= 1) 0f else sqrt(index.toFloat() / size)
            val cosine = cos(angle)
            val sine = sin(angle)
            placed += node.copy(
                position = GraphPoint(0.5f + 0.46f * radius * cosine, 0.5f + 0.46f * radius * sine),
                labelSide = when {
                    sine < -0.5f -> GraphLabelSide.Above
                    sine > 0.5f -> GraphLabelSide.Below
                    cosine >= 0 -> GraphLabelSide.Right
                    else -> GraphLabelSide.Left
                },
            )
        }
        return placed
    }

    /** The graph the render stage hands the canvas, with the layer [variant] asks to be left out. */
    fun drawable(size: Int, variant: Variant): DrawableGraph {
        val built = build(source(size))
        val nodes = layout(built.nodes)
        val edges = when (variant) {
            Variant.Full, Variant.Idle -> built.edges
            Variant.NoChips -> built.edges.map { edge -> edge.copy(label = null) }
            Variant.NoEdges -> emptyList()
        }
        return DrawableGraph(nodes, edges, nodes.associateBy { it.id })
    }

    private fun slug(title: String): String =
        title.lowercase().replace(' ', '-').replace("/", "-")

    /** The angle that spreads points evenly as the disc fills: a stable, unremarkable layout. */
    private const val GOLDEN_ANGLE = 2.3999632f

    private val KINDS = listOf("note", "index", "daily", "source", "project")

    private val PREDICATES = listOf(
        "links to",
        "cites",
        "supports",
        "contradicts",
        "expands on",
        "follows",
        "replaces",
    )

    /** Ordinary note topics: titles a vault of thirteen thousand notes actually contains. */
    private val TOPICS = listOf(
        "Zettelkasten method",
        "Spaced repetition",
        "Reading list",
        "Knowledge graph",
        "Meeting notes",
        "Design review",
        "Release checklist",
        "Incident report",
        "Vault structure",
        "Linking strategy",
        "Search behaviour",
        "Graph rendering",
        "Performance budget",
        "Note properties",
        "Backlink panel",
        "Tag taxonomy",
        "Daily journal",
        "Project brief",
        "Architecture notes",
        "Engine protocol",
        "Markdown parser",
        "Keyboard shortcuts",
        "Command palette",
        "Window chrome",
        "Theme tokens",
        "Colour contrast",
        "Type scale",
        "Iconography",
        "Onboarding flow",
        "Sync conflict",
        "Attachment handling",
        "Import from Obsidian",
        "Migration plan",
        "Test strategy",
        "Benchmark results",
        "Accessibility audit",
        "Screen reader",
        "Focus order",
        "Data model",
        "Graph layout",
        "Force simulation",
        "Cluster detection",
        "Local graph",
        "Whole vault view",
        "Filter chips",
        "Predicate vocabulary",
        "Note templates",
        "Capture workflow",
    )
}

// ---------------------------------------------------------------------------------------------
// Timing: counted, never open-ended, and with a grandfather clock for the one that could be.
// ---------------------------------------------------------------------------------------------

/** A measurement's value, the mean milliseconds one iteration took, and its fastest iteration. */
private class Measurement<T>(val value: T, val milliseconds: Double, val minMilliseconds: Double)

/**
 * Runs [block] [iterations] times after [warmup] untimed ones and reports the mean and the fastest
 * iteration, so a first iteration that pays for compilation does not become the answer and the
 * spread between them says how much of the number is the measurement itself.
 */
private inline fun <T> measure(iterations: Int, warmup: Int = 0, block: () -> T): Measurement<T> {
    repeat(warmup) { block() }
    var value: T? = null
    var total = 0L
    var fastest = Long.MAX_VALUE
    repeat(iterations) {
        val started = System.nanoTime()
        value = block()
        val elapsed = System.nanoTime() - started
        total += elapsed
        fastest = minOf(fastest, elapsed)
    }
    @Suppress("UNCHECKED_CAST")
    return Measurement(
        value = value as T,
        milliseconds = total / 1_000_000.0 / iterations,
        minMilliseconds = fastest / 1_000_000.0,
    )
}

/**
 * Runs [block] on a worker and gives up on it after [seconds], returning `null` when it did not
 * finish in time. The worker is a daemon thread that cannot be stopped, which is why the caller must
 * leave the process as soon as it has reported: a measurement abandoned is a measurement that keeps
 * burning a core, and nothing here pretends otherwise.
 */
private fun <T> measureBounded(seconds: Long, block: () -> T): Measurement<T>? {
    var result: Measurement<T>? = null
    val worker = Thread({
        val started = System.nanoTime()
        val value = block()
        val elapsed = System.nanoTime() - started
        result = Measurement(value, elapsed / 1_000_000.0, elapsed / 1_000_000.0)
    }, "graph-benchmark-chip-placement").apply { isDaemon = true }
    worker.start()
    worker.join(seconds * 1_000L)
    if (worker.isAlive) return null
    return result
}
