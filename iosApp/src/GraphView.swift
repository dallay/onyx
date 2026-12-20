import SwiftUI
import KotlinModules

/// The note pane's graph: the open note in the middle, the notes it links to and the notes that link
/// to it around it, and the typed relationships between them.
///
/// **What draws what.** The picture is not computed here. `graphModel` is asked to plot a scene for
/// the current pane and viewport, and it answers with the numbers this canvas reads: where each
/// visible dot is and how big, where each edge runs and where the three corners of its arrowhead are,
/// where each label box sits and whether it may be drawn at all, and — through the same model's
/// `placePredicateChips` — where each predicate chip goes. Hit testing, panning and zooming are the
/// model's too (`hitTest`, `labelHitTest`, `GraphViewport`). This file is paint, gestures and a
/// toolbar.
///
/// **Everything on the pane is one canvas.** There is no view per node and no text element per label:
/// dots are batched into one path per kind, edges and arrowheads into one path for the quiet lines and
/// one for the raised ones, and the names are drawn as text in the same pass. A picture of eleven
/// notes and one of fifteen thousand go down the same path.
///
/// **What is kept off the frame path.** The Kotlin nodes and edges are built once per picture
/// (`GraphDrawing`), not once per frame; names are fitted and measured once per picture
/// (`GraphLabelLayout`); and the predicate chips are placed only when the view comes to rest — a pan
/// slides the plan it already has, a zoom shows none until it settles — so a frame of a drag reads
/// arrays and fills paths.
struct GraphPane: View {
    @ObservedObject var model: OnyxModel

    /// The note this screen was pushed with; the picture is only drawn when it is that note's.
    let note: NoteSummary

    /// Pushes another note of the vault, from a node on the canvas.
    let open: (NoteSummary) -> Void

    /// Where the picture currently is: the model's own value, so every transition is a function of
    /// the previous one.
    @State private var viewport = GraphViewport(scale: 1, offset: GraphOffset(x: 0, y: 0))

    /// The scene the drawing fills on every frame, and the one the chip planner fills when it runs.
    /// They are kept apart so planning never rewrites the picture under a frame being drawn.
    @State private var scene = GraphScene()
    @State private var scratch = GraphScene()

    @State private var drawings = GraphDrawingCache()
    @State private var chipPlan: ChipPlan?

    /// The drawing area, in points, as the last layout measured it.
    @State private var paneSize = CGSize.zero

    /// The node under the pointer, on a host that has one: its dot's ring, its name and its lines
    /// are drawn raised, exactly as the Compose canvas raises the node the pointer is on.
    @State private var hovered: String?
    @State private var filtersPresented = false

    /// The pan in progress, so a drag of no distance is a tap rather than a pan.
    @State private var pan = CGSize.zero
    @State private var panning = false
    @State private var magnification: CGFloat = 1

    /// Whether the keyboard is on the canvas: arrows pan, `=` and `-` zoom, `0` resets.
    @FocusState private var keyboardFocused: Bool

    private let metrics = GraphMetricsPoints.metrics

    /// The pane in the model's own pixels: SwiftUI's points are the drawing's pixels here, because
    /// both are already device independent.
    private var pane: GraphSize {
        GraphSize(width: Float(paneSize.width), height: Float(paneSize.height))
    }

    /// The rectangle the picture's `0..1` positions are placed into.
    private var frame: GraphFrame {
        GraphViewportKt.graphFrame(size: pane, metrics: metrics)
    }

    var body: some View {
        Group {
            if let picture = model.graph, picture.focus.path == note.path {
                pictureBody(picture)
            } else if let message = model.graphError {
                failure(message)
            } else {
                loading
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .sheet(isPresented: $filtersPresented) {
            LocalGraphFiltersView(model: model)
        }
    }

    // MARK: - The picture

    @ViewBuilder
    private func pictureBody(_ picture: LocalNoteGraph) -> some View {
        let drawing = drawings.contents(of: picture).drawing
        // One column: the legend and the controls, what the picture has to say, then the canvas.
        // The parts are siblings inside this stack rather than inside the screen's own stack, so the
        // canvas is the only thing that grows and the toolbar keeps its height.
        VStack(spacing: 0) {
            GraphToolbar(
                picture: picture,
                palette: drawing.palette,
                moved: viewport.isMoved,
                zoom: { factor in zoom(by: factor, drawing: drawing) },
                reset: { reset(drawing: drawing) },
                showFilters: { filtersPresented = true })
            if picture.hasNeighbours {
                if picture.truncated {
                    Text(capNotice(picture))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 4)
                }
                canvas(picture, drawing: drawing)
            } else {
                // Nothing to frame and nothing to zoom: a note with no relationships gets its
                // sentence, not a legend and a reset button for a picture that is not there.
                Text(emptyMessage(picture))
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .padding(20)
            }
        }
    }

    private func canvas(_ picture: LocalNoteGraph, drawing: GraphDrawing) -> some View {
        let contents = drawings.contents(of: picture)
        return Canvas { context, size in
            paint(
                &context,
                drawing: contents.drawing,
                labels: contents.labels,
                frame: GraphViewportKt.graphFrame(
                    size: GraphSize(width: Float(size.width), height: Float(size.height)),
                    metrics: metrics),
                pane: GraphSize(width: Float(size.width), height: Float(size.height)))
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(Rectangle())
        .gesture(drag(drawing: drawing))
        .simultaneousGesture(magnify(drawing: drawing))
        // A host with a pointer raises the node under it, as the desktop canvas does; a finger has no
        // hover, so this simply never fires on a phone.
        .onContinuousHover { phase in
            switch phase {
            case let .active(point):
                hovered = nodeUnder(point, drawing: drawing)?.id
            case .ended:
                hovered = nil
            }
        }
        .focusable()
        .focused($keyboardFocused)
        .onKeyPress(.leftArrow) {
            panBy(x: -GraphViewportKt.GRAPH_PAN_STEP, y: 0, drawing: drawing)
        }
        .onKeyPress(.rightArrow) {
            panBy(x: GraphViewportKt.GRAPH_PAN_STEP, y: 0, drawing: drawing)
        }
        .onKeyPress(.upArrow) {
            panBy(x: 0, y: -GraphViewportKt.GRAPH_PAN_STEP, drawing: drawing)
        }
        .onKeyPress(.downArrow) {
            panBy(x: 0, y: GraphViewportKt.GRAPH_PAN_STEP, drawing: drawing)
        }
        .onKeyPress(keys: ["=", "+"], phases: .down) { _ in
            zoom(by: GraphViewportKt.GRAPH_ZOOM_STEP, drawing: drawing)
            return .handled
        }
        .onKeyPress(keys: ["-"], phases: .down) { _ in
            zoom(by: 1 / GraphViewportKt.GRAPH_ZOOM_STEP, drawing: drawing)
            return .handled
        }
        .onKeyPress(keys: ["0"], phases: .down) { _ in
            reset(drawing: drawing)
            return .handled
        }
        .accessibilityElement()
        .accessibilityLabel("Graph of \(picture.focus.title) and the notes around it")
        .accessibilityHint("Drag to pan, pinch to zoom, and choose a note to open it.")
        .accessibilityActions {
            ForEach(openable(picture)) { note in
                Button(note.title) { open(note) }
            }
        }
        // The chips are placed when the pane has a size, when it is resized, and when the picture is
        // replaced; every gesture places them again when it ends. Nothing about that runs on the
        // frame path.
        .onGeometryChange(for: CGSize.self) { proxy in proxy.size } action: { size in
            measure(size, drawing: drawing)
        }
        .onChange(of: picture) { _, _ in
            settle(drawing: drawing, viewport: viewport)
        }
    }

    /// Records the pane's size and places the chips for it.
    private func measure(_ size: CGSize, drawing: GraphDrawing) {
        paneSize = size
        guard size.width > 0, size.height > 0 else { return }
        settle(drawing: drawing, viewport: viewport)
    }

    /// The nodes of `picture` a reader can open, in picture order: what the canvas offers as its
    /// accessibility actions. A neighbour the vault does not hold is drawn but has nothing to open.
    private func openable(_ picture: LocalNoteGraph) -> [NoteSummary] {
        picture.nodes.compactMap { node in
            guard node.openable, let note = node.note else { return nil }
            return NoteSummary(note)
        }
    }

    // MARK: - Gestures

    /// A drag pans the picture; a drag that never travelled is a tap on whatever is under it.
    ///
    /// The two are one gesture rather than two competing ones: a tap is a drag of no distance, which
    /// is how the Compose canvas stacks its tap detector under its transform gesture.
    private func drag(drawing: GraphDrawing) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                let travelled = abs(value.translation.width) + abs(value.translation.height)
                if !panning && travelled <= 3 { return }
                panning = true
                let step = CGSize(
                    width: value.translation.width - pan.width,
                    height: value.translation.height - pan.height)
                pan = value.translation
                viewport = viewport.pannedBy(
                    delta: GraphOffset(x: Float(step.width), y: Float(step.height)))
            }
            .onEnded { value in
                let travelled = abs(value.translation.width) + abs(value.translation.height)
                pan = .zero
                if panning || travelled > 3 {
                    panning = false
                    settle(drawing: drawing, viewport: viewport)
                } else {
                    panning = false
                    activate(at: value.startLocation, drawing: drawing)
                }
            }
    }

    /// A pinch zooms about the fingers, keeping the point between them where it is.
    private func magnify(drawing: GraphDrawing) -> some Gesture {
        MagnifyGesture(minimumScaleDelta: 0.01)
            .onChanged { value in
                guard value.magnification > 0, magnification > 0 else { return }
                let factor = value.magnification / magnification
                magnification = value.magnification
                let pivot = GraphOffset(
                    x: Float(value.startAnchor.x) * pane.width,
                    y: Float(value.startAnchor.y) * pane.height)
                viewport = viewport.zoomedAbout(
                    pivot: pivot,
                    centre: frame.centre,
                    factor: Float(factor))
            }
            .onEnded { _ in
                magnification = 1
                settle(drawing: drawing, viewport: viewport)
            }
    }

    /// Opens the note under `point`, when the model says a node or a name is there.
    private func activate(at point: CGPoint, drawing: GraphDrawing) {
        guard let hit = nodeUnder(point, drawing: drawing), !hit.placeholder,
            let target = drawing.openableNote(id: hit.id)
        else { return }
        open(target)
    }

    /// The node the model says is under `point`, if any.
    ///
    /// The model answers it: a dot's reach at the current zoom first, then a label's box, so a tap or
    /// a pointer on a name finds its note exactly as one on the dot does.
    private func nodeUnder(_ point: CGPoint, drawing: GraphDrawing) -> GraphNode? {
        let at = GraphOffset(x: Float(point.x), y: Float(point.y))
        return GraphViewportKt.hitTest(
            nodes: drawing.nodes,
            point: at,
            frame: frame,
            viewport: viewport,
            metrics: metrics)
            ?? GraphViewportKt.labelHitTest(
                nodes: drawing.nodes,
                point: at,
                frame: frame,
                viewport: viewport,
                pane: pane,
                metrics: metrics)
    }

    // MARK: - View transitions

    /// Places the predicate chips for where the view is now.
    ///
    /// The plan is the shared model's (`planPredicateChips`): which edges are candidates, where each
    /// chip starts, what it may not cover and the corner it is given are all `graphModel`'s, so this
    /// canvas and the Compose one place chips by the same code. The one thing left here is the
    /// platform's half — the words and the box they need — measured once per predicate and kept for
    /// the drawing.
    private func settle(drawing: GraphDrawing, viewport: GraphViewport) {
        guard paneSize.width > 0, paneSize.height > 0 else { return }
        let pane = self.pane
        let metrics = self.metrics
        var words: [String: MeasuredPredicate] = [:]
        let plan = PredicateChipsKt.planPredicateChips(
            nodes: drawing.nodes,
            lookup: drawing.lookup,
            edges: drawing.edges,
            frame: frame,
            viewport: viewport,
            pane: pane,
            metrics: metrics,
            scratch: scratch,
            measure: { text in
                let measured = GraphTypeface.measure(text, metrics: metrics)
                words[text] = measured
                return measured.chipSize
            })
        chipPlan = ChipPlan(plan: plan, words: words)
    }

    private func zoom(by factor: Float, drawing: GraphDrawing) {
        guard paneSize.width > 0, paneSize.height > 0 else { return }
        // The drawing places every node from the middle of the plot outwards, so changing the scale
        // alone keeps the focused note where it is — what a zoom button should do with no pointer to
        // anchor on.
        let next = viewport.zoomed(factor: factor)
        viewport = next
        settle(drawing: drawing, viewport: next)
    }

    private func reset(drawing: GraphDrawing) {
        guard paneSize.width > 0, paneSize.height > 0 else { return }
        let fresh = GraphViewport(scale: 1, offset: GraphOffset(x: 0, y: 0))
        viewport = fresh
        settle(drawing: drawing, viewport: fresh)
    }

    @discardableResult
    private func panBy(x: Float, y: Float, drawing: GraphDrawing) -> KeyPress.Result {
        let next = viewport.pannedBy(delta: GraphOffset(x: x, y: y))
        viewport = next
        settle(drawing: drawing, viewport: next)
        return .handled
    }

    // MARK: - The messages

    /// The one sentence a note with nothing around it needs, worded as the desktop pane words it.
    private func emptyMessage(_ picture: LocalNoteGraph) -> String {
        if picture.hasSelfLink {
            return "\(picture.focus.title) only links to itself, so there is no neighbourhood to draw."
        }
        return "\(picture.focus.title) links nowhere, and no note links to it."
    }

    /// The one sentence a capped picture needs: the drawing is partial and the pane says so, rather
    /// than truncating the neighbourhood silently.
    private func capNotice(_ picture: LocalNoteGraph) -> String {
        let hidden = picture.hiddenNeighbours
        let more = hidden == 1 ? "is" : "are"
        return "Showing \(picture.drawnNeighbours) of \(picture.neighbourCount) notes around "
            + "\(picture.focus.title); \(hidden) more \(more) not drawn."
    }

    private var loading: some View {
        VStack(alignment: .leading, spacing: 8) {
            if model.graphBusy {
                HStack(spacing: 8) {
                    ProgressView()
                    Text("Looking for the notes around \(note.title)\u{2026}")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
            } else {
                Text("There is no graph to draw for \(note.title).")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(20)
    }

    private func failure(_ message: String) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("The notes around \(note.title) could not be read: \(message)")
                .font(.callout)
                .foregroundStyle(.secondary)
            Button("Try again") {
                Task { await model.reloadGraph() }
            }
            .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(20)
    }
}

// MARK: - The frame

extension GraphPane {
    /// Draws one frame of the picture.
    ///
    /// The scene is filled again for the current viewport into arrays it already has, so a frame of a
    /// pan allocates nothing and recomposes nothing: the work is a walk of the arrays the model
    /// culled, and one path per kind of element.
    private func paint(
        _ context: inout GraphicsContext,
        drawing: GraphDrawing,
        labels: GraphLabelLayout,
        frame: GraphFrame,
        pane: GraphSize
    ) {
        _ = scene.plot(
            nodes: drawing.nodes,
            lookup: drawing.lookup,
            edges: drawing.edges,
            frame: frame,
            viewport: viewport,
            pane: pane,
            metrics: metrics,
            labelCellScale: 1)
        let palette = drawing.palette
        paintEdges(&context, drawing: drawing, palette: palette)
        paintNodes(&context, drawing: drawing, palette: palette)
        paintChips(&context, palette: palette, pane: pane)
        paintLabels(&context, drawing: drawing, labels: labels, palette: palette)
        if keyboardFocused {
            paintFocusRing(&context, pane: pane, palette: palette)
        }
    }

    /// The edges: each one's line and the two arms of its arrowhead, batched by kind.
    ///
    /// The quiet lines and the lines of the node under the pointer are two paths rather than two
    /// calls per segment — at fifteen thousand nodes there are some fifty-eight thousand segments in
    /// a frame, and a call each is a sixth of a second of it.
    private func paintEdges(
        _ context: inout GraphicsContext,
        drawing: GraphDrawing,
        palette: GraphPalette
    ) {
        var quiet = Path()
        var raised = Path()
        let stroke = CGFloat(GraphSceneKt.GRAPH_EDGE_STROKE_DP) * CGFloat(metrics.hairline)
        let loopRadius = CGFloat(metrics.focusRadius) * 1.9
        for slot in 0..<Int(scene.edgeCount) {
            let index = Int32(slot)
            let edge = drawing.edges[Int(scene.edgeIndex.get(index: index))]
            let from = CGPoint(
                x: CGFloat(scene.edgeFromX.get(index: index)),
                y: CGFloat(scene.edgeFromY.get(index: index)))
            if edge.sourceId == edge.targetId {
                // A node's relationship with itself has no line to put an arrow on: it is a loop
                // above the dot, drawn where the Compose painter draws it.
                var ring = Path()
                ring.addArc(
                    center: from,
                    radius: loopRadius,
                    startAngle: .degrees(200),
                    endAngle: .degrees(340),
                    clockwise: false)
                context.stroke(ring, with: .color(palette.edge), lineWidth: stroke)
                continue
            }
            let to = CGPoint(
                x: CGFloat(scene.edgeToX.get(index: index)),
                y: CGFloat(scene.edgeToY.get(index: index)))
            let tip = CGPoint(
                x: CGFloat(scene.arrowTipX.get(index: index)),
                y: CGFloat(scene.arrowTipY.get(index: index)))
            let back = CGPoint(
                x: CGFloat(scene.arrowBackX.get(index: index)),
                y: CGFloat(scene.arrowBackY.get(index: index)))
            let side = CGSize(
                width: CGFloat(scene.arrowSideX.get(index: index)),
                height: CGFloat(scene.arrowSideY.get(index: index)))
            var path = Path()
            path.move(to: from)
            path.addLine(to: to)
            path.move(to: tip)
            path.addLine(to: CGPoint(x: back.x + side.width, y: back.y + side.height))
            path.move(to: tip)
            path.addLine(to: CGPoint(x: back.x - side.width, y: back.y - side.height))
            if let hovered, edge.sourceId == hovered || edge.targetId == hovered {
                raised.addPath(path)
            } else {
                quiet.addPath(path)
            }
        }
        if !quiet.isEmpty {
            context.stroke(quiet, with: .color(palette.edge), lineWidth: stroke)
        }
        if !raised.isEmpty {
            context.stroke(
                raised,
                with: .color(palette.edgeRaised),
                lineWidth: CGFloat(GraphSceneKt.GRAPH_EDGE_RAISED_STROKE_DP) * CGFloat(metrics.hairline))
        }
    }

    /// The dots: batched by kind, with a rim in the background colour under each one so a line
    /// running into a node stops at it rather than through it.
    private func paintNodes(
        _ context: inout GraphicsContext,
        drawing: GraphDrawing,
        palette: GraphPalette
    ) {
        let hairline = CGFloat(metrics.hairline)
        var rims = Path()
        var focusRims = Path()
        var kinds: [String: Path] = [:]
        var hollow: [CGRect] = []
        var focusDot: CGPoint?
        for slot in 0..<Int(scene.nodeCount) {
            let index = Int32(slot)
            let node = drawing.nodes[Int(scene.nodeIndex.get(index: index))]
            let centre = CGPoint(
                x: CGFloat(scene.nodeX.get(index: index)),
                y: CGFloat(scene.nodeY.get(index: index)))
            let radius = CGFloat(scene.nodeRadius.get(index: index))
            let rim = circle(centre, radius + 1.5 * hairline)
            if node.focused {
                focusRims.addEllipse(in: rim)
            } else {
                rims.addEllipse(in: rim)
            }
            let dot = circle(centre, radius)
            if node.placeholder {
                hollow.append(dot)
            } else if node.focused {
                focusDot = centre
            } else {
                var path = kinds[node.styleKey] ?? Path()
                path.addEllipse(in: dot)
                kinds[node.styleKey] = path
            }
        }
        if !rims.isEmpty {
            context.fill(rims, with: .color(palette.background))
        }
        if !focusRims.isEmpty {
            context.fill(focusRims, with: .color(palette.background))
        }
        for (kind, path) in kinds {
            context.fill(path, with: .color(palette.color(of: kind)))
        }
        if let focusDot {
            context.fill(
                Path(ellipseIn: circle(focusDot, CGFloat(metrics.focusRadius))),
                with: .color(palette.focusNode))
        }
        // A placeholder is hollow, which a batched dot cannot be: only the dots that need a stroke of
        // their own are visited again, and a picture with none pays nothing for it.
        for box in hollow {
            context.stroke(
                Path(ellipseIn: box),
                with: .color(palette.placeholderNode),
                lineWidth: 1.5 * hairline)
        }
        // The focused node carries a ring of its own: it is the note the picture is about.
        if let focusDot {
            context.stroke(
                Path(ellipseIn: circle(focusDot, CGFloat(metrics.focusRadius) + 3 * hairline)),
                with: .color(palette.nodeRing),
                lineWidth: 1.5 * hairline)
        }
        // The node under the pointer carries the same ring at its own radius.
        if let hovered, hovered != drawing.picture.focusKey {
            for slot in 0..<Int(scene.nodeCount) {
                let index = Int32(slot)
                let node = drawing.nodes[Int(scene.nodeIndex.get(index: index))]
                guard node.id == hovered else { continue }
                let centre = CGPoint(
                    x: CGFloat(scene.nodeX.get(index: index)),
                    y: CGFloat(scene.nodeY.get(index: index)))
                context.stroke(
                    Path(ellipseIn: circle(centre, CGFloat(scene.nodeRadius.get(index: index)) + 3 * hairline)),
                    with: .color(palette.nodeRing),
                    lineWidth: 1.5 * hairline)
            }
        }
    }

    /// The names, painted from strings fitted once each, aligned inside the box the placement kept.
    ///
    /// A label to the left of its dot ends at the box's right edge, one above or below is centred, and
    /// one to the right starts at the box's left edge — so a name shorter than its box sits exactly
    /// where the box it replaces sat.
    ///
    /// Each name is drawn at the opacity `graphModel` gives it (`labelAlpha`): fully opaque at the
    /// framing the layout chose, fading as the picture is zoomed out, and absent from the scene below
    /// the threshold — the same rule, at the same zoom, as the Compose canvas.
    private func paintLabels(
        _ context: inout GraphicsContext,
        drawing: GraphDrawing,
        labels: GraphLabelLayout,
        palette: GraphPalette
    ) {
        let width = CGFloat(metrics.labelWidth)
        for slot in 0..<Int(scene.nodeCount) {
            let index = Int32(slot)
            guard scene.labelVisible.get(index: index) else { continue }
            let nodeIndex = Int(scene.nodeIndex.get(index: index))
            let node = drawing.nodes[nodeIndex]
            let left = CGFloat(scene.labelLeft.get(index: index))
            let top = CGFloat(scene.labelTop.get(index: index))
            let textWidth = labels.width(at: nodeIndex)
            let x: CGFloat
            if node.labelSide == GraphLabelSide.left {
                x = left + width - textWidth
            } else if node.labelSide == GraphLabelSide.right {
                x = left
            } else {
                // Above and below are centred on the box the placement kept for the name.
                x = left + (width - textWidth) / 2
            }
            let raised = hovered != nil && node.id == hovered
            let alpha = Double(scene.labelAlpha.get(index: index))
            if raised {
                // The box a name occupies is what the placement reserved, so the raised background
                // is the box itself rather than the words drawn in it — and it fades with them.
                context.fill(
                    Path(
                        roundedRect: CGRect(
                            x: left,
                            y: top,
                            width: width,
                            height: CGFloat(metrics.labelHeight)),
                        cornerRadius: 4),
                    with: .color(palette.labelHover.opacity(alpha)))
            }
            context.draw(
                text: labels.text(at: nodeIndex),
                font: GraphTypeface.labelFont,
                colour: (raised ? palette.labelRaised : palette.label).opacity(alpha),
                at: CGPoint(x: x, y: top))
        }
    }

    /// The predicate chips of the last rest position, slid by however far the view has moved since.
    ///
    /// A plan made at another viewport is still right when the view only slid — the whole picture
    /// moved, so the chips moved with it — and wrong when the view zoomed, so a zoom shows no chips
    /// until it comes to rest. That is the one honest compromise culling cannot make: a chip's box,
    /// and the words in it, are laid out at one size.
    private func paintChips(
        _ context: inout GraphicsContext,
        palette: GraphPalette,
        pane: GraphSize
    ) {
        guard let plan = chipPlan, plan.plan.viewport.scale == viewport.scale else { return }
        let shared = plan.plan
        let shiftX = CGFloat(viewport.offset.x - shared.viewport.offset.x)
        let shiftY = CGFloat(viewport.offset.y - shared.viewport.offset.y)
        let paneBox = CGRect(
            x: 0,
            y: 0,
            width: CGFloat(pane.width),
            height: CGFloat(pane.height))
        for placement in shared.chips {
            guard let words = plan.words[placement.chip.text] else { continue }
            let chip = placement.chip
            let box = CGRect(
                x: CGFloat(placement.topLeft.x) + shiftX,
                y: CGFloat(placement.topLeft.y) + shiftY,
                width: CGFloat(chip.size.width),
                height: CGFloat(chip.size.height))
            if !box.intersects(paneBox) { continue }
            // The chip's own background masks a little of the line it names, so the words read on
            // the picture rather than on top of it.
            context.fill(
                Path(roundedRect: box, cornerRadius: 2),
                with: .color(palette.background))
            let raised = hovered != nil && (chip.sourceId == hovered || chip.targetId == hovered)
            context.draw(
                text: words.drawn,
                font: GraphTypeface.chipFont,
                colour: raised ? palette.chipTextRaised : palette.chipText,
                at: CGPoint(
                    x: box.minX + CGFloat(metrics.chipPadX),
                    y: box.minY + (box.height - words.textSize.height) / 2))
        }
    }

    /// The ring around the whole canvas while the keyboard is on it.
    private func paintFocusRing(
        _ context: inout GraphicsContext,
        pane: GraphSize,
        palette: GraphPalette
    ) {
        let hairline = CGFloat(metrics.hairline)
        let box = CGRect(
            x: hairline,
            y: hairline,
            width: CGFloat(pane.width) - 2 * hairline,
            height: CGFloat(pane.height) - 2 * hairline)
        guard box.width > 0, box.height > 0 else { return }
        context.stroke(
            Path(roundedRect: box, cornerRadius: 6 * hairline),
            with: .color(palette.focusRing),
            lineWidth: 1.5 * hairline)
    }

    /// The box of a dot of `radius` around `centre`.
    private func circle(_ centre: CGPoint, _ radius: CGFloat) -> CGRect {
        CGRect(
            x: centre.x - radius,
            y: centre.y - radius,
            width: radius * 2,
            height: radius * 2)
    }
}

// MARK: - Drawing text in a canvas

extension GraphicsContext {
    /// One line of text with its top-left corner at `point`, drawn in `font`.
    ///
    /// SwiftUI's canvas draws text from a `Text`, so the fitted string and the font it was measured
    /// with are the two things it needs: the same pair the measurement was taken from.
    func draw(text: String, font: UIFont, colour: Color, at point: CGPoint) {
        draw(
            Text(text).font(Font(font)).foregroundColor(colour),
            at: point,
            anchor: .topLeading)
    }
}

// MARK: - The toolbar

/// The legend, the zoom controls and the one control the view has for its position.
///
/// The legend names every kind on screen with the colour its nodes are drawn in, so the palette is
/// readable rather than a set of colours the user has to guess at. Zoom has buttons as well as a
/// pinch, and the reset control is disabled while the view is already where the layout put it — which
/// the renderer's own viewport answers, so the two cannot disagree.
private struct GraphToolbar: View {
    let picture: LocalNoteGraph
    let palette: GraphPalette
    let moved: Bool
    let zoom: (Float) -> Void
    let reset: () -> Void
    let showFilters: () -> Void

    var body: some View {
        HStack(spacing: 8) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(picture.kinds, id: \.self) { kind in
                        HStack(spacing: 4) {
                            Circle()
                                .fill(palette.color(of: kind))
                                .frame(width: 8, height: 8)
                            Text(kind)
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                }
            }
            Button {
                zoom(1 / GraphViewportKt.GRAPH_ZOOM_STEP)
            } label: {
                Image(systemName: "minus")
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
            .accessibilityLabel("Zoom out of the graph")

            Button {
                zoom(GraphViewportKt.GRAPH_ZOOM_STEP)
            } label: {
                Image(systemName: "plus")
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
            .accessibilityLabel("Zoom into the graph")

            Button("Reset view", action: reset)
                .buttonStyle(.bordered)
                .controlSize(.small)
                .disabled(!moved)

            Button(action: showFilters) {
                Image(systemName: "line.3.horizontal.decrease.circle")
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
            .accessibilityLabel("Filter local graph")
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }
}
