import CoreGraphics
import Foundation
import KotlinModules

/// The picture as the shared renderer's own model: one Kotlin `GraphNode` per note and one
/// `GraphEdge_` per relationship, built once when the picture changes.
///
/// The neighbourhood itself — which notes are drawn, where they sit and which side their label takes
/// — is `localNoteGraph` in `graphModel`, the same function the desktop pane calls; nothing about it
/// is decided here. A scene is plotted from these on every frame, so they are made here rather than
/// in the drawing closure: a frame of a pan reads arrays, and converts nothing.
final class GraphDrawing {
    let picture: LocalNoteGraph
    /// The colours this picture's kinds are drawn in, built with it rather than per frame.
    let palette: GraphPalette
    let nodes: [GraphNode]
    /// graphModel's edge: two ids and the words on the line. The engine's own type is `GraphEdge`.
    let edges: [GraphEdge_]
    let lookup: GraphNodeLookup

    init(picture: LocalNoteGraph) {
        self.picture = picture
        palette = GraphPalette(kinds: picture.kinds)
        nodes = picture.nodes.map { node in
            GraphNode(
                id: node.key,
                label: node.note.title,
                styleKey: node.note.kind,
                position: node.position,
                labelSide: node.labelSide,
                focused: node.focused,
                placeholder: node.unknown,
                detail: node.unknown
                    ? "\(node.note.kind) \u{00B7} not in this vault"
                    : "\(node.note.kind) \u{00B7} \(node.note.path)",
                dotScale: 1.0)
        }
        edges = picture.edges.map { relation in
            GraphEdge_(
                sourceId: relation.sourceKey,
                targetId: relation.targetKey,
                label: relation.predicate)
        }
        // Built when the picture changes rather than when a frame is drawn: resolving an edge's ends
        // by searching the node list would make every frame quadratic in the picture.
        lookup = GraphNodeLookup(nodes: nodes)
    }

    /// The note a node stands for, when that node can be opened.
    func openableNote(id: String) -> NoteSummary? {
        guard let node = picture.nodes.first(where: { $0.key == id }), !node.unknown else {
            return nil
        }
        return NoteSummary(node.note)
    }
}

/// The names of one picture, ellipsised into their boxes and measured once.
///
/// Text is the one thing on this canvas that is measured rather than drawn, and measuring it per
/// frame is what the desktop renderer paid ten microseconds a node for. The shared model reserves a
/// fixed box per label, so each name is fitted into that box here — once per picture, keyed by the
/// node's position in the picture, exactly as the Compose typography cache does.
final class GraphLabelLayout {
    private let texts: [String]
    private let widths: [CGFloat]

    init(nodes: [GraphNode], width: CGFloat) {
        texts = nodes.map { GraphTypeface.fitting($0.label, font: GraphTypeface.labelFont, maxWidth: width) }
        widths = texts.map { GraphTypeface.size(of: $0, font: GraphTypeface.labelFont).width }
    }

    /// The words drawn for the node at `index` in the picture.
    func text(at index: Int) -> String { texts[index] }

    /// How wide those words are, so a label can be aligned inside its box as it is drawn.
    func width(at index: Int) -> CGFloat { widths[index] }
}

/// The Kotlin objects one picture is drawn from, rebuilt only when the picture itself changes.
///
/// SwiftUI evaluates a view's body on every state change, so the conversion cannot live there: a pan
/// changes the viewport sixty times a second and must not build fifteen thousand nodes with it.
final class GraphDrawingCache {
    private var picture: LocalNoteGraph?
    private var drawing: GraphDrawing?
    private var labels: GraphLabelLayout?

    /// The render model and the names for `picture`, built at most once per distinct picture.
    func contents(of picture: LocalNoteGraph) -> (drawing: GraphDrawing, labels: GraphLabelLayout) {
        if let drawing, let labels, self.picture == picture {
            return (drawing, labels)
        }
        let built = GraphDrawing(picture: picture)
        let measured = GraphLabelLayout(
            nodes: built.nodes,
            width: CGFloat(GraphMetricsPoints.metrics.labelWidth))
        self.picture = picture
        drawing = built
        labels = measured
        return (built, measured)
    }
}

/// The drawing's sizes in the canvas's own coordinate space.
///
/// SwiftUI draws in points, which are already device independent, so the shared metrics are taken at
/// a density of one: a node is seven points across, a label box ninety-six by sixteen. Passing the
/// screen's scale here would multiply every number twice — once by the model and once by the canvas.
enum GraphMetricsPoints {
    static let metrics = GraphMetricsKt.graphMetrics(densityScale: 1)
}
