import CoreGraphics
import Foundation
import KotlinModules
import UIKit

/// The picture's words: one font per role, and the two measurements the drawing needs from them.
///
/// The shared model reserves a fixed box for a label and a measured box for a predicate, both in the
/// drawing's own pixels, so text has to be fitted into a box rather than allowed to grow: a long name
/// is ellipsised inside the room the placement kept for it, exactly as the Compose canvas does with
/// its text layouts.
enum GraphTypeface {
    /// A node's name. Dynamic Type is honoured, but capped: the label box the model reserves is a
    /// fixed sixteen points high, and a name larger than it would be drawn outside its own room.
    static let labelFont = UIFontMetrics(forTextStyle: .caption2)
        .scaledFont(for: UIFont.systemFont(ofSize: 11), maximumPointSize: 14)

    /// A predicate chip's words, and a tooltip's: smaller than a name and a little heavier, so a
    /// predicate reads as a label on a line rather than as a second node.
    static let chipFont = UIFontMetrics(forTextStyle: .caption2)
        .scaledFont(for: UIFont.systemFont(ofSize: 10, weight: .semibold), maximumPointSize: 12)

    /// The size one line of `text` takes in `font`, rounded up so a fit test never clips a pixel.
    static func size(of text: String, font: UIFont) -> CGSize {
        let measured = (text as NSString).size(withAttributes: [.font: font])
        return CGSize(width: ceil(measured.width), height: ceil(measured.height))
    }

    /// `text`, shortened with an ellipsis to the widest prefix of it that fits `maxWidth`.
    ///
    /// The last characters are not simply dropped: the fit is measured, so the words drawn are the
    /// words the box holds. A text that already fits is returned unchanged.
    static func fitting(_ text: String, font: UIFont, maxWidth: CGFloat) -> String {
        guard maxWidth > 0, size(of: text, font: font).width > maxWidth else { return text }
        let ellipsis = "\u{2026}"
        var cut = text
        while !cut.isEmpty {
            cut.removeLast()
            let candidate = cut + ellipsis
            if size(of: candidate, font: font).width <= maxWidth {
                return candidate
            }
        }
        return ellipsis
    }
}

/// A predicate's words as its chip draws them: the short form for the box, the size of the room
/// around them, and the whole predicate for the reader who asks for it.
struct MeasuredPredicate {
    /// The words the chip shows, ellipsised where the pane is too narrow for the whole predicate.
    let drawn: String
    /// The size of those words, so the chip can centre them in its own box.
    let textSize: CGSize
    /// The box the chip takes: the words plus their padding, in the model's own pixels.
    let chipSize: GraphSize
}

extension GraphTypeface {
    /// Measures `text` into a chip the way the Compose canvas measures one.
    ///
    /// The words are capped at the model's `chipMaxWidth`, and a predicate wider than the cap is
    /// measured again with the ellipsis it is drawn with, so the box the placement reserves is the
    /// box the chip takes. This is the platform half of the shared `predicateText`, which cannot be
    /// reached here because it needs a Compose `TextMeasurer`.
    static func measure(_ text: String, metrics: GraphMetrics) -> MeasuredPredicate {
        let cap = CGFloat(metrics.chipMaxWidth)
        let natural = size(of: text, font: chipFont)
        let drawn = natural.width > cap
            ? fitting(text, font: chipFont, maxWidth: cap)
            : text
        let textSize = size(of: drawn, font: chipFont)
        let chipSize = GraphSize(
            width: Float(textSize.width + CGFloat(metrics.chipPadX) * 2),
            height: Float(textSize.height + CGFloat(metrics.chipPadY) * 2))
        return MeasuredPredicate(drawn: drawn, textSize: textSize, chipSize: chipSize)
    }
}

/// The chips of one rest position: the shared model's placement, and the words this pane's own
/// typeface measured for each predicate.
///
/// The placement is `GraphChipPlan` from `graphModel` — the same plan the Compose canvas draws — so
/// only the measurement is kept beside it, keyed by the predicate it belongs to.
struct ChipPlan {
    let plan: GraphChipPlan
    let words: [String: MeasuredPredicate]
}
