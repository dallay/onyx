import CoreGraphics
import Foundation
import KotlinModules

/// One predicate chip placed on the pane, with the words it draws measured once for it.
struct PlacedChip {
    /// The ids of the edge the chip names, so its line can be raised with it.
    let sourceId: String
    let targetId: String
    /// The whole predicate, for anything that has room to say it.
    let text: String
    /// The words the chip draws, ellipsised where the pane was too narrow for all of them.
    let drawn: String
    /// The size of those words, so they are centred in the chip as the Compose canvas centres them.
    let textSize: CGSize
    /// The corner the shared placement gave the chip.
    let topLeft: CGPoint
    /// The chip's own box.
    let size: CGSize
}

/// The predicate chips of one rest position, and the viewport they were placed for.
///
/// Two things make this a plan rather than a per-frame computation. A chip is expensive — measured,
/// pushed clear of every node, every label and every other chip — so it is placed only when the view
/// comes to rest, never on the frame path; and a placement is only right for the viewport it was made
/// for, so the plan carries that viewport and the drawing decides whether it may use it. A pan moves
/// the whole picture, so a plan made a moment ago still holds if the view only slid; a zoom does not,
/// and the chips wait the zoom out instead of being drawn in the wrong places.
struct GraphChipPlan {
    let viewport: GraphViewport
    let chips: [PlacedChip]
}

/// Builds the chip plan for one rest position of the view.
///
/// The placement itself is the shared model's: `visiblePredicateChips` chooses the chips of the lines
/// on screen, in edge order and at most `GRAPH_CHIP_LIMIT` of them, and `placePredicateChips` nudges
/// each one clear of everything with its binned obstacle grid. What is written here is the half that
/// needs the platform: which predicates are candidates, how wide their words are, and which boxes
/// the chips may not cover. The Compose canvas does the same work in `graphCanvas/src/GraphChips.kt`,
/// which an iOS host cannot link because that module is Compose-only; keeping the two in step is a
/// standing cost until that adapter moves into `graphModel` beside the placement it feeds.
enum GraphChips {
    /// The chips a `viewport` of `drawing` shows, measured for `metrics` and placed by the model.
    ///
    /// `scratch` is the scene this fills to find what is visible. It is the caller's and must not be
    /// the scene the drawing is reading, or planning would rewrite the picture under the frame.
    static func plan(
        drawing: GraphDrawing,
        frame: GraphFrame,
        viewport: GraphViewport,
        pane: GraphSize,
        metrics: GraphMetrics,
        scratch: GraphScene
    ) -> GraphChipPlan {
        _ = scratch.plot(
            nodes: drawing.nodes,
            lookup: drawing.lookup,
            edges: drawing.edges,
            frame: frame,
            viewport: viewport,
            pane: pane,
            metrics: metrics)

        // A chip may not cover a dot or a name: the visible nodes and the labels the pane actually
        // shows are the obstacles, exactly as the Compose planner builds them.
        var obstacles: [GraphRect] = []
        obstacles.reserveCapacity(Int(scratch.nodeCount) * 2)
        for slot in 0..<Int(scratch.nodeCount) {
            let index = Int32(slot)
            let x = scratch.nodeX.get(index: index)
            let y = scratch.nodeY.get(index: index)
            obstacles.append(
                GraphRect(
                    center: GraphOffset(x: x, y: y),
                    radius: scratch.nodeRadius.get(index: index) + metrics.chipGap))
            if !scratch.labelVisible.get(index: index) { continue }
            obstacles.append(
                GraphRect(
                    offset: GraphOffset(
                        x: scratch.labelLeft.get(index: index),
                        y: scratch.labelTop.get(index: index)),
                    size: GraphSize(width: metrics.labelWidth, height: metrics.labelHeight)))
        }

        let bounds = GraphRect(offset: GraphOffset(x: 0, y: 0), size: pane)
            .deflate(delta: metrics.hairline)
        let limit = PredicateChipsKt.GRAPH_CHIP_LIMIT
        // An edge's chip starts at the same point of its line the drawing uses, and only an edge
        // whose chip could land on the pane is worth measuring.
        let window = bounds.inflate(
            delta: Float(metrics.chipMaxWidth) + metrics.chipPadX * 2)

        var candidates: [GraphPredicateChip] = []
        var measured: [ChipKey: MeasuredPredicate] = [:]
        candidates.reserveCapacity(Int(limit))
        for index in 0..<drawing.edges.count {
            if candidates.count >= Int(limit) { break }
            let edge = drawing.edges[index]
            // An edge from a node to itself is a loop above it; there is no line to write on.
            if edge.sourceId == edge.targetId { continue }
            guard let text = edge.label,
                !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            else { continue }
            let fromIndex = Int(drawing.lookup.indexOf(id: edge.sourceId))
            let toIndex = Int(drawing.lookup.indexOf(id: edge.targetId))
            if fromIndex < 0 || toIndex < 0 { continue }
            let from = frame.place(point: drawing.nodes[fromIndex].position, viewport: viewport)
            let to = frame.place(point: drawing.nodes[toIndex].position, viewport: viewport)
            let spanX = to.x - from.x
            let spanY = to.y - from.y
            let length = (spanX * spanX + spanY * spanY).squareRoot()
            if length <= 0 { continue }
            let anchor = GraphOffset(
                x: from.x + spanX * PredicateChipsKt.GRAPH_CHIP_POSITION,
                y: from.y + spanY * PredicateChipsKt.GRAPH_CHIP_POSITION)
            // The measurement is the expensive part of a chip, so an edge whose anchor is clear of
            // the pane is dropped before it, not after it.
            if !window.contains(point: anchor) { continue }
            let words = GraphTypeface.measure(text, metrics: metrics)
            let chip = GraphPredicateChip(
                sourceId: edge.sourceId,
                targetId: edge.targetId,
                text: text,
                anchor: anchor,
                direction: GraphOffset(x: spanX / length, y: spanY / length),
                size: words.chipSize)
            candidates.append(chip)
            measured[ChipKey(chip)] = words
        }

        let visible = PredicateChipsKt.visiblePredicateChips(
            chips: candidates,
            bounds: bounds,
            limit: limit)
        let tallest = visible.reduce(Float(0)) { tallest, chip in max(tallest, chip.size.height) }
        let placements = PredicateChipsKt.placePredicateChips(
            chips: visible,
            obstacles: obstacles,
            bounds: bounds,
            // Half a chip apart, so a chip slides into a gap narrower than a whole chip — the usual
            // case between the centre node and a neighbour close to it — instead of being thrown a
            // full chip off its line.
            step: (tallest + metrics.chipGap) / 2,
            gap: metrics.chipGap,
            limit: limit)

        var chips: [PlacedChip] = []
        chips.reserveCapacity(placements.count)
        for placement in placements {
            guard let words = measured[ChipKey(placement.chip)] else { continue }
            chips.append(
                PlacedChip(
                    sourceId: placement.chip.sourceId,
                    targetId: placement.chip.targetId,
                    text: placement.chip.text,
                    drawn: words.drawn,
                    textSize: words.textSize,
                    topLeft: CGPoint(
                        x: CGFloat(placement.topLeft.x),
                        y: CGFloat(placement.topLeft.y)),
                    size: CGSize(
                        width: CGFloat(placement.chip.size.width),
                        height: CGFloat(placement.chip.size.height))))
        }
        return GraphChipPlan(viewport: viewport, chips: chips)
    }
}

/// What identifies a measured chip: its words and the point of its line it starts at.
///
/// A chip is a Kotlin object, and a Swift dictionary keyed by one would rely on the interop's
/// `hash`; keying by the values the measurement was made from is stable and says exactly which chip
/// the words belong to.
private struct ChipKey: Hashable {
    let text: String
    let anchorX: Float
    let anchorY: Float

    init(_ chip: GraphPredicateChip) {
        text = chip.text
        anchorX = chip.anchor.x
        anchorY = chip.anchor.y
    }
}
