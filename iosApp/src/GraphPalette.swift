import SwiftUI
import UIKit

/// The drawing's colours and its kinds palette, taken from the system's own semantic colours.
///
/// The renderer owns no colour — the desktop supplies every one of these from the window's tokens,
/// and this is the iOS equivalent of that value: backgrounds, edges, rings and label inks are the
/// platform's semantic colours, so the graph follows the system between light and dark by itself.
/// A kind's colour is decided here and nowhere else; the renderer only asks by style key.
struct GraphPalette {
    /// The colour behind the drawing: node rims and chip bodies mask the lines with it.
    let background = Color(.systemBackground)
    /// A quiet edge: a hairline the picture is drawn on, not a border of a control.
    let edge = Color(.systemGray2)
    /// An edge touching the node the picture is raised on.
    let edgeRaised = Color.accentColor
    /// The node the picture is centred on.
    let focusNode = Color.accentColor
    /// A placeholder node's outline: a note the vault does not hold.
    let placeholderNode = Color(.systemGray2)
    /// The ring around the focused node.
    let nodeRing = Color(.label)
    /// The ring around the canvas while the keyboard is on it.
    let focusRing = Color.accentColor
    /// A label's words.
    let label = Color.secondary
    /// A label's words while its node carries the pointer or the keyboard.
    let labelRaised = Color.primary
    /// The background of a label that carries the pointer or the keyboard.
    let labelHover = Color(.tertiarySystemFill)
    /// A predicate chip's words.
    let chipText = Color(.tertiaryLabel)
    /// A predicate chip's words while its line is raised.
    let chipTextRaised = Color.primary

    /// The kinds on screen, in the order the legend names them.
    let kinds: [String]

    private let kindColors: [Color]

    init(kinds: [String]) {
        self.kinds = kinds
        kindColors = GraphPalette.palette.map { Color(uiColor: $0) }
    }

    /// The colour of `kind`, spread over the palette by the place the kind takes in `kinds`.
    ///
    /// The palette is sampled across the whole list rather than stepped one at a time, so a graph
    /// that happens to show seven kinds still gets seven colours out of a six-colour palette instead
    /// of repeating one: what matters is telling the kinds *on screen* apart.
    func color(of kind: String) -> Color {
        if kind.hasPrefix("group:") {
            let token = kind.replacingOccurrences(of: "group:", with: "")
            if token.hasPrefix("palette-"),
               let index = Int(token.replacingOccurrences(of: "palette-", with: "")),
               !kindColors.isEmpty {
                return kindColors[index % kindColors.count]
            }
        }
        guard let index = kinds.firstIndex(of: kind), !kinds.isEmpty else {
            return kindColors.first ?? Color.accentColor
        }
        let slot = index * kindColors.count / kinds.count
        return kindColors[min(max(slot, 0), kindColors.count - 1)]
    }

    /// The six colours a kind is drawn in, derived from the theme's own tokens rather than invented:
    /// the tint leads, and the rest are the tint taken towards the label, secondary-label and system
    /// red tokens. A palette built this way follows the system between its appearances by itself.
    private static let palette: [UIColor] = [
        .tintColor,
        mix(.tintColor, .label, 0.55),
        .secondaryLabel,
        mix(.tintColor, .systemRed, 0.55),
        mix(.secondaryLabel, .label, 0.45),
        mix(.tintColor, .systemGray3, 0.6),
    ]

    /// One colour taken `share` of the way towards another, resolved per appearance.
    ///
    /// The semantic colours are dynamic: they answer differently in light and dark. Mixing them by
    /// resolving the components in this call would freeze the result at whichever appearance was
    /// current when the palette was built, so the mix is a dynamic colour of its own and is resolved
    /// by the system every time it is drawn.
    private static func mix(_ base: UIColor, _ other: UIColor, _ share: CGFloat) -> UIColor {
        UIColor { traits in
            let from = base.resolvedColor(with: traits).rgba
            let to = other.resolvedColor(with: traits).rgba
            return UIColor(
                red: from.red + (to.red - from.red) * share,
                green: from.green + (to.green - from.green) * share,
                blue: from.blue + (to.blue - from.blue) * share,
                alpha: from.alpha + (to.alpha - from.alpha) * share)
        }
    }
}

private extension UIColor {
    /// The colour's components in sRGB, or grey as a fallback for a colour that has none.
    var rgba: (red: CGFloat, green: CGFloat, blue: CGFloat, alpha: CGFloat) {
        var red: CGFloat = 0
        var green: CGFloat = 0
        var blue: CGFloat = 0
        var alpha: CGFloat = 1
        if getRed(&red, green: &green, blue: &blue, alpha: &alpha) {
            return (red, green, blue, alpha)
        }
        var white: CGFloat = 0
        if getWhite(&white, alpha: &alpha) {
            return (white, white, white, alpha)
        }
        return (0.5, 0.5, 0.5, alpha)
    }
}
