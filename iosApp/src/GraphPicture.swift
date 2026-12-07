import CoreGraphics
import Foundation
import KotlinModules

/// What identifies a note inside a graph: its path, or its title when the payload names it without
/// one. The same rule `noteGraphKey` applies in the shared model, so a node's id is what the desktop
/// pane would have used.
func graphKey(of note: NoteRef) -> String {
    note.path.isEmpty ? "title:\(note.title.lowercased())" : "path:\(note.path)"
}

/// The same key, for a note the app already holds as a Swift value.
func graphKey(of note: NoteSummary) -> String {
    note.path.isEmpty ? "title:\(note.title.lowercased())" : "path:\(note.path)"
}

/// One directed relationship of the picture, reduced to the ids the renderer joins nodes by.
///
/// The engine's `GraphEdge` carries two whole `NoteRef`s; a scene only ever needs the two ends and
/// the words on the line, so the heavy part is dropped here rather than held by the view.
struct GraphRelation: Hashable {
    let sourceKey: String
    let targetKey: String
    let predicate: String

    init(sourceKey: String, targetKey: String, predicate: String) {
        self.sourceKey = sourceKey
        self.targetKey = targetKey
        self.predicate = predicate
    }

    init(_ edge: GraphEdge) {
        self.init(
            sourceKey: graphKey(of: edge.source),
            targetKey: graphKey(of: edge.target),
            predicate: edge.predicate)
    }
}

/// The side of its dot a node's label is drawn on, as the shared model's enum.
///
/// `GraphLabelSide` is a Kotlin enum object, which Swift can read but not switch over, so it is
/// converted once when the picture is built and the drawing stays in Swift's own vocabulary.
enum GraphLabelSideKind: Hashable {
    case left
    case right
    case above
    case below

    /// The model's own value, handed to `GraphNode` unchanged.
    var kotlin: GraphLabelSide {
        switch self {
        case .left: return GraphLabelSide.left
        case .right: return GraphLabelSide.right
        case .above: return GraphLabelSide.above
        case .below: return GraphLabelSide.below
        }
    }
}

/// One note the picture draws, with where and how it is drawn.
struct GraphNodePicture: Hashable {
    /// The node id the renderer uses, which is also what an edge names its ends by.
    let key: String
    /// The note the node stands for, which is what a tap opens.
    let note: NoteSummary
    /// Where the note sits in the graph's own space, `0..1` on both axes.
    let position: CGPoint
    let labelSide: GraphLabelSideKind
    /// Whether this is the note the picture is centred on.
    let focused: Bool
    /// Whether the vault does not hold this note, so a tap has nothing to open.
    let unknown: Bool
}

/// The whole picture the graph draws: the focused note in the middle, the notes around it, and the
/// relationships between them.
struct GraphPicture: Hashable {
    let focus: NoteSummary
    let nodes: [GraphNodePicture]
    let relations: [GraphRelation]
    /// Every distinct direct neighbour of `focus`, drawn or not, so the pane can say what it left out.
    let neighbourCount: Int
    let cap: Int

    var focusKey: String { graphKey(of: focus) }

    /// How many neighbours are on screen: every node but the focused one.
    var drawnNeighbours: Int { nodes.lazy.filter { !$0.focused }.count }

    /// How many neighbours the cap left out; `0` when the whole neighbourhood fits.
    var hiddenNeighbours: Int { max(0, neighbourCount - drawnNeighbours) }

    /// Whether the pane has to say that the picture is partial.
    var truncated: Bool { hiddenNeighbours > 0 }

    /// Whether there is anything around the focused note at all.
    var hasNeighbours: Bool { drawnNeighbours > 0 }

    /// Whether the note has a relationship with itself, which the canvas draws as a loop.
    var hasSelfLink: Bool {
        relations.contains { $0.sourceKey == focusKey && $0.targetKey == focusKey }
    }

    /// The kinds on screen, ordered, so the legend and the palette agree on one sequence.
    var kinds: [String] { Array(Set(nodes.map { $0.note.kind })).sorted() }
}

/// Builds the picture the graph draws from one `graph <note> --direction both` answer.
///
/// **Why this is Swift.** Everything that turns the picture into pixels lives in `graphModel` and is
/// called from here: the culled scene, the label boxes and their visibility, the arrowheads, hit
/// testing, the viewport and the predicate chip placement. What a note's *neighbourhood* is — which
/// notes are drawn, where they sit on the ring, which side their label takes and how the cap is
/// counted — is `localNoteGraph` in `sharedUI/src@jvm/OnyxNoteGraph.jvm.kt`, and that module is
/// Compose-only (`platforms: [android, jvm]`), so an iOS host cannot link it. The rule below is a
/// transcription of that function and must be kept in step with it; the honest fix is to move
/// `localNoteGraph` and its constants into `graphModel`, which is Compose-free and already linked
/// here, so all three hosts share one layout instead of two.
///
/// The rules transcribed, in the order the Kotlin applies them:
///
/// - A neighbour is the far end of any edge that touches the focus in either direction; an edge from
///   the focus to itself is the loop on the focus, not a second node.
/// - Neighbours are drawn in the one shared pane order (title without case, then path), capped, so
///   the same vault always yields the same picture on every platform.
/// - Only relationships between two drawn notes are part of the picture, and one
///   `source → predicate → target` triple is one line, compared without case on the predicate.
/// - The focus sits at the middle; the neighbours ring it on an ellipse from the top, clockwise,
///   with their labels fanning outwards.
/// - A neighbour the vault's listing does not hold is drawn hollow: the pane cannot open it.
enum GraphPictureLayout {
    /// The shared `LOCAL_GRAPH_NEIGHBOUR_CAP`; restated because that module cannot be linked here.
    static let neighbourCap = 10

    /// The shared `LOCAL_GRAPH_RING_X` and `LOCAL_GRAPH_RING_Y`.
    static let ringX: CGFloat = 0.36
    static let ringY: CGFloat = 0.30

    /// The shared `LABEL_VERTICAL_SHARE`: how vertical a neighbour must be to label above or below.
    static let labelVerticalShare: CGFloat = 0.5

    /// The picture of `focus`, from the edges the engine answered for it.
    ///
    /// `known` is the vault's listing: a neighbour that is not in it, or one the payload names
    /// without a path, is drawn hollow and cannot be opened. An empty listing means "unknown is not
    /// knowable here", and no neighbour is marked.
    static func build(
        focus: NoteSummary,
        edges: [GraphEdge],
        known: [NoteSummary],
        cap: Int = neighbourCap
    ) -> GraphPicture {
        let focusKey = graphKey(of: focus)
        let relations = edges.map(GraphRelation.init)

        // One entry per distinct neighbour, in the order the engine first named it, keeping the
        // spelling that first named it — as the shared layout does.
        var neighbours: [String: NoteRef] = [:]
        var encounter: [String] = []
        for edge in edges {
            let sourceKey = graphKey(of: edge.source)
            let targetKey = graphKey(of: edge.target)
            let neighbour: NoteRef?
            if sourceKey == focusKey {
                neighbour = targetKey == focusKey ? nil : edge.target
            } else if targetKey == focusKey {
                neighbour = edge.source
            } else {
                neighbour = nil
            }
            guard let neighbour else { continue }
            let key = graphKey(of: neighbour)
            if neighbours[key] == nil {
                neighbours[key] = neighbour
                encounter.append(key)
            }
        }

        // The order is Kotlin's, not this file's: `notesInPaneOrder` is the same function the desktop
        // pane and the vault list use, so the two platforms cannot drift apart.
        let ordered = NoteOrderKt.notesInPaneOrder(notes: encounter.compactMap { neighbours[$0] })
        let drawn = Array(ordered.prefix(max(cap, 0)))

        var drawnKeys: Set<String> = [focusKey]
        for note in drawn { drawnKeys.insert(graphKey(of: note)) }

        // Only relationships between two drawn notes are in the picture, and only once each. The NUL
        // cannot appear in a path or a predicate, so two different triples cannot build one key.
        var seen: Set<String> = []
        var kept: [GraphRelation] = []
        for relation in relations {
            if !drawnKeys.contains(relation.sourceKey) { continue }
            if !drawnKeys.contains(relation.targetKey) { continue }
            let identity = "\(relation.sourceKey)\u{0}\(relation.predicate.lowercased())\u{0}\(relation.targetKey)"
            if !seen.insert(identity).inserted { continue }
            kept.append(relation)
        }

        let knownKeys: Set<String>? = known.isEmpty ? nil : Set(known.map { graphKey(of: $0) })

        var nodes: [GraphNodePicture] = [
            GraphNodePicture(
                key: focusKey,
                note: focus,
                position: CGPoint(x: 0.5, y: 0.5),
                labelSide: .below,
                focused: true,
                unknown: false)
        ]
        for (index, note) in drawn.enumerated() {
            // Starting at the top and going clockwise: one neighbour sits above the focus, two sit
            // above and below, and so on.
            let angle = -Double.pi / 2 + 2 * Double.pi * Double(index) / Double(drawn.count)
            let cosine = CGFloat(cos(angle))
            let sine = CGFloat(sin(angle))
            let key = graphKey(of: note)
            nodes.append(
                GraphNodePicture(
                    key: key,
                    note: NoteSummary(note),
                    position: CGPoint(x: 0.5 + ringX * cosine, y: 0.5 + ringY * sine),
                    labelSide: labelSide(cosine, sine),
                    focused: false,
                    unknown: note.path.isEmpty || (knownKeys.map { !$0.contains(key) } ?? false)))
        }

        return GraphPicture(
            focus: focus,
            nodes: nodes,
            relations: kept,
            neighbourCount: neighbours.count,
            cap: cap)
    }

    /// Above or below a neighbour that is mostly over or under the focus; else beside it.
    private static func labelSide(_ cosine: CGFloat, _ sine: CGFloat) -> GraphLabelSideKind {
        if sine < -labelVerticalShare { return .above }
        if sine > labelVerticalShare { return .below }
        return cosine >= 0 ? .right : .left
    }
}
