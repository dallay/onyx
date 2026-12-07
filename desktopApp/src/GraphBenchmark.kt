package com.dallay.onyx.benchmark

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.dallay.onyx.graphcanvas.GraphCanvas
import com.dallay.onyx.graphcanvas.GraphCanvasState
import com.dallay.onyx.graphcanvas.GraphStyle
import com.dallay.onyx.graphmodel.GRAPH_CHIP_POSITION
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphLabelSide
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphPoint
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphPredicateChip
import com.dallay.onyx.graphmodel.GraphRect
import com.dallay.onyx.graphmodel.GraphSize
import com.dallay.onyx.graphmodel.GraphViewport
import com.dallay.onyx.graphmodel.graphFrame
import com.dallay.onyx.graphmodel.graphMetrics
import com.dallay.onyx.graphmodel.hitTest
import com.dallay.onyx.graphmodel.placePredicateChips
import com.dallay.onyx.graphmodel.titleRect
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import java.util.Locale
import kotlin.random.Random
import kotlin.system.exitProcess

/**
 * The developer-only scale benchmark for the Compose graph renderer.
 *
 * It is not part of the app: nothing in the window's flow reaches this file, no menu opens it and no
 * argument to `com.dallay.onyx.MainKt` starts it. It is a second entry point, run deliberately from
 * a shell while working on the renderer's performance:
 *
 * ```
 * ./kotlin run -m desktopApp -p jvm -v release \
 *     --main-class com.dallay.onyx.benchmark.GraphBenchmarkKt -- --nodes=1000 --stage=render
 * ```
 *
 * Two stages, because the picture can stall before it is ever drawn and a stall with two causes
 * measured as one number explains nothing:
 *
 * - `probe` measures the pure model on the same data — positions, hit testing and predicate chip
 *   placement — with no window at all.
 * - `render` draws the real [GraphCanvas] in a hidden-from-the-app window, reports the time to the
 *   first frame and then the frame intervals of three seconds of continuous panning.
 *
 * Every run is bounded by a watchdog: if a stage cannot produce its numbers within
 * `--watchdog-seconds`, the process prints what it was doing and halts with exit code 70 instead of
 * hanging a terminal. A size that stalls is a result, not a failure of the benchmark.
 */
fun main(args: Array<String>) {
    val options = BenchmarkOptions.parse(args)
    when (options.stage) {
        Stage.Probe -> runProbe(options)
        Stage.Render -> runRender(options)
    }
}

/** What the model can be asked, and what the renderer can be asked, kept apart on purpose. */
private enum class Stage { Probe, Render }

/** The benchmark's settings, with the defaults the recorded table was produced with. */
private data class BenchmarkOptions(
    val nodes: Int,
    val stage: Stage,
    val animationSeconds: Double,
    val watchdogSeconds: Int,
) {
    companion object {
        fun parse(args: Array<String>): BenchmarkOptions {
            val values = args.mapNotNull { argument ->
                val parts = argument.split('=', limit = 2)
                if (parts.size == 2) parts[0].removePrefix("--") to parts[1] else null
            }.toMap()
            return BenchmarkOptions(
                nodes = values["nodes"]?.toIntOrNull() ?: 1_000,
                stage = if (values["stage"] == "probe") Stage.Probe else Stage.Render,
                animationSeconds = values["animation-seconds"]?.toDoubleOrNull() ?: 3.0,
                watchdogSeconds = values["watchdog-seconds"]?.toIntOrNull() ?: 120,
            )
        }
    }
}

/** The screen density the probe assumes: the one this benchmark's window gets on a Mac. */
private const val DENSITY = 2f

/** The window the render stage draws into, in px, so a probe and a render frame the same picture. */
private const val WINDOW_WIDTH_DP = 1400f
private const val WINDOW_HEIGHT_DP = 900f

/** The seed every dataset is generated from, so two runs measure the same graph. */
private const val SEED = 20_270_107L

/** A line on stdout, flushed at once: a watchdog halt must not swallow the numbers already printed. */
private fun report(line: String) {
    println(line)
    System.out.flush()
}

/**
 * Halts the process if [what] has not finished in [seconds] and says so, so a stall is attributed
 * instead of looking like a hung command.
 */
private fun startWatchdog(seconds: Int, what: String) {
    Thread({
        try {
            Thread.sleep(seconds * 1_000L)
        } catch (_: InterruptedException) {
            return@Thread
        }
        report("RESULT watchdog=tripped stage=$what after_seconds=$seconds")
        Runtime.getRuntime().halt(70)
    }, "graph-benchmark-watchdog").apply { isDaemon = true }.start()
}

/**
 * The model side of one size: how long the pure functions take on this data, with no Compose in the
 * process at all.
 *
 * Chip placement is the part that can run for minutes, so it is measured twice: the first hundred
 * chips against every obstacle, which is affordable at every size, and then the whole set, which the
 * watchdog bounds. The prefix is what lets a stalled size still say how its cost grows.
 */
private fun runProbe(options: BenchmarkOptions) {
    startWatchdog(options.watchdogSeconds, "probe")
    val generatedAt = System.nanoTime()
    val graph = SyntheticGraph.of(options.nodes)
    val generatedMs = (System.nanoTime() - generatedAt) / 1_000_000.0
    report(
        "RESULT stage=probe nodes=${graph.nodes.size} edges=${graph.edges.size} " +
            "generate_ms=${generatedMs.round()}",
    )

    val metrics = graphMetrics(DENSITY)
    val pane = GraphSize(WINDOW_WIDTH_DP * DENSITY, WINDOW_HEIGHT_DP * DENSITY)
    val frame = graphFrame(pane, metrics)
    val viewport = GraphViewport()

    // The same walk the drawing does in composition: every node, every frame.
    var sink = 0f
    val positionsAt = System.nanoTime()
    repeat(3) {
        for (node in graph.nodes) sink += frame.place(node.position, viewport).x
    }
    val positionsMs = (System.nanoTime() - positionsAt) / 3_000_000.0
    report("RESULT stage=probe nodes=${options.nodes} positions_ms=${positionsMs.round()}")

    // A pointer moving over the picture asks this on every move event.
    val hitAt = System.nanoTime()
    val hitRepeats = 20
    repeat(hitRepeats) { index ->
        val point = GraphOffset(
            pane.width * (index % 10) / 10f + 0.5f,
            pane.height * (index / 10) / 2f + 0.5f,
        )
        hitTest(graph.nodes, point, frame, viewport, metrics)?.let { sink += it.label.length }
    }
    val hitUs = (System.nanoTime() - hitAt) / 1_000.0 / hitRepeats
    report("RESULT stage=probe nodes=${options.nodes} hit_test_us=${hitUs.round(2)}")

    val obstacles = graph.nodes.flatMap { node ->
        val at = frame.place(node.position, viewport)
        val radius = if (node.focused) metrics.focusRadius else metrics.nodeRadius
        listOf(
            GraphRect(center = at, radius = radius + metrics.chipGap),
            titleRect(node, at, pane, metrics),
        )
    }
    val chips = graph.edges.mapNotNull { edge ->
        val from = graph.byId.getValue(edge.sourceId)
        val to = graph.byId.getValue(edge.targetId)
        val fromAt = frame.place(from.position, viewport)
        val toAt = frame.place(to.position, viewport)
        val span = toAt - fromAt
        val length = span.getDistance()
        if (length <= 0f) return@mapNotNull null
        val text = edge.label ?: return@mapNotNull null
        // The drawing measures the text; here its width is estimated from the characters, which is
        // close enough for a cost measurement and takes the text measurer out of the model's way.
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
    val bounds = GraphRect(GraphOffset.Zero, pane).deflate(metrics.hairline)
    val step = ((chips.maxOfOrNull { it.size.height } ?: 0f) + metrics.chipGap) / 2f

    val sampleAt = System.nanoTime()
    placePredicateChips(chips.take(100), obstacles, bounds, step, metrics.chipGap)
    val sampleMs = (System.nanoTime() - sampleAt) / 1_000_000.0
    report(
        "RESULT stage=probe nodes=${options.nodes} chips=${chips.size} obstacles=${obstacles.size} " +
            "chip_placement_first_100_ms=${sampleMs.round()}",
    )

    val fullAt = System.nanoTime()
    val placements = placePredicateChips(chips, obstacles, bounds, step, metrics.chipGap)
    val fullMs = (System.nanoTime() - fullAt) / 1_000_000.0
    report(
        "RESULT stage=probe nodes=${options.nodes} chip_placement_full_ms=${fullMs.round()} " +
            "placed=${placements.size} sink=${sink.toLong()}",
    )
}

/**
 * The render side: the real canvas, in a real window, with three seconds of continuous panning.
 *
 * The pan is applied to the same [GraphCanvasState] the app's toolbar drives, so every frame does
 * the work a user's drag does: place every node, lay out every chip, compose every label and draw.
 * A frame interval is the wall clock between two `withFrameNanos` callbacks, so a frame that takes a
 * second shows up as one sample of a second, not as a dropped frame nobody notices.
 */
private fun runRender(options: BenchmarkOptions) {
    val processStart = System.nanoTime()
    val generatedAt = System.nanoTime()
    val graph = SyntheticGraph.of(options.nodes)
    val generatedMs = (System.nanoTime() - generatedAt) / 1_000_000.0
    report(
        "RESULT stage=render nodes=${graph.nodes.size} edges=${graph.edges.size} " +
            "generate_ms=${generatedMs.round()}",
    )

    val state = GraphCanvasState()
    startWatchdog(options.watchdogSeconds, "render")
    application {
        Window(
            onCloseRequest = ::exitApplication,
            state = rememberWindowState(size = DpSize(WINDOW_WIDTH_DP.dp, WINDOW_HEIGHT_DP.dp)),
            title = "Onyx graph benchmark — ${graph.nodes.size} nodes",
        ) {
            val composedAt = remember { System.nanoTime() }
            LaunchedEffect(Unit) {
                var firstFrame = 0L
                withFrameNanos { frameTime -> firstFrame = frameTime }
                val firstDrawnAt = System.nanoTime()
                report(
                    "RESULT stage=render nodes=${graph.nodes.size} measured=true " +
                        "first_draw_ms=${((firstDrawnAt - processStart) / 1_000_000.0).round()} " +
                        "compose_to_first_draw_ms=${((firstDrawnAt - composedAt) / 1_000_000.0).round()}",
                )

                val intervals = ArrayList<Long>(512)
                var previous = System.nanoTime()
                val animationStart = previous
                var step = 0
                while (true) {
                    withFrameNanos { }
                    val now = System.nanoTime()
                    intervals += now - previous
                    previous = now
                    if (now - animationStart >= (options.animationSeconds * 1_000_000_000.0).toLong()) break
                    step++
                    // A drag, as the pointer delivers one: the whole picture moves every frame.
                    state.viewport = GraphViewport(offset = GraphOffset(sin(step * 0.05f) * 24f, 0f))
                }

                val sorted = intervals.sorted()
                val p50 = sorted[(sorted.size * 0.50).toInt().coerceAtMost(sorted.lastIndex)]
                val p95 = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)]
                report(
                    "RESULT stage=render nodes=${graph.nodes.size} frames=${intervals.size} " +
                        "p50_ms=${(p50 / 1_000_000.0).round(2)} " +
                        "p95_ms=${(p95 / 1_000_000.0).round(2)} " +
                        "max_ms=${(sorted.last() / 1_000_000.0).round(2)} " +
                        "rss_mb=${residentMegabytes().let { if (it.isNaN()) "n/a" else it.round() }} " +
                        "heap_mb=${heapMegabytes().round()}",
                )
                exitProcess(0)
            }
            Box(Modifier.fillMaxSize().background(BACKDROP)) {
                GraphCanvas(
                    nodes = graph.nodes,
                    edges = graph.edges,
                    style = BENCHMARK_STYLE,
                    modifier = Modifier.fillMaxSize(),
                    state = state,
                )
            }
        }
    }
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

/**
 * A whole-vault picture of [size] notes, generated the same way on every run.
 *
 * The shape of a real vault, not a grid: a spanning relationship so the picture is connected, then
 * the rest of the edges drawn at random between any two notes, with roughly 1.3 relationships per
 * note. Ids and labels are what the app's own model holds — `path:` keys and note titles — because a
 * benchmark that measures a `Node 4213` label measures a different text-layout cost from the one a
 * vault pays.
 */
private class SyntheticGraph(val nodes: List<GraphNode>, val edges: List<GraphEdge>) {
    val byId: Map<String, GraphNode> = nodes.associateBy { it.id }

    companion object {
        fun of(size: Int): SyntheticGraph {
            val random = Random(SEED)
            val nodes = ArrayList<GraphNode>(size)
            for (index in 0 until size) {
                val topic = TOPICS[index % TOPICS.size]
                val title = "$topic ${index / TOPICS.size + 1}"
                // A disc, filled outwards: a stable layout the benchmark does not have to compute,
                // which is what the renderer sees in the app as well.
                val angle = index * GOLDEN_ANGLE
                val radius = if (size <= 1) 0f else sqrt(index.toFloat() / size)
                val cosine = cos(angle)
                val sine = sin(angle)
                nodes += GraphNode(
                    id = "path:notes/${slug(title)}.md",
                    label = title,
                    styleKey = KINDS[index % KINDS.size],
                    position = GraphPoint(
                        x = 0.5f + 0.46f * radius * cosine,
                        y = 0.5f + 0.46f * radius * sine,
                    ),
                    labelSide = when {
                        sine < -0.5f -> GraphLabelSide.Above
                        sine > 0.5f -> GraphLabelSide.Below
                        cosine >= 0 -> GraphLabelSide.Right
                        else -> GraphLabelSide.Left
                    },
                    focused = index == 0,
                    placeholder = index % 10 == 9,
                    detail = "${KINDS[index % KINDS.size]} · notes/${slug(title)}.md",
                )
            }

            val edges = ArrayList<GraphEdge>((size * 1.3f).toInt())
            // One relationship per note to an earlier one, so the graph is connected the way a vault
            // is; then the remaining 0.3 per note between arbitrary pairs.
            for (index in 1 until size) {
                edges += GraphEdge(
                    sourceId = nodes[(index - 1) / 2].id,
                    targetId = nodes[index].id,
                    label = PREDICATES[random.nextInt(PREDICATES.size)],
                )
            }
            repeat((size * 0.3f).toInt()) {
                edges += GraphEdge(
                    sourceId = nodes[random.nextInt(size)].id,
                    targetId = nodes[random.nextInt(size)].id,
                    label = PREDICATES[random.nextInt(PREDICATES.size)],
                )
            }
            return SyntheticGraph(nodes, edges)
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
}
