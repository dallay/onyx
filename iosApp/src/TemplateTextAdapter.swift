import Foundation
import KotlinModules

struct TemplateTextInsertion: Equatable {
    let text: String
    let selectedRange: NSRange
}

enum TemplateTextAdapter {
    static func replacingSelection(
        _ selection: NSRange,
        in draft: String,
        with insertedText: String
    ) -> TemplateTextInsertion? {
        let length = (draft as NSString).length
        guard selection.location != NSNotFound,
              selection.location >= 0,
              selection.length >= 0,
              selection.location <= length,
              selection.length <= length - selection.location,
              selection.location <= Int(Int32.max),
              selection.length <= Int(Int32.max) - selection.location
        else { return nil }
        let insertion = TemplateInsertionKt.insertTemplateText(
            draft: draft,
            insertedText: insertedText,
            selectionStartUtf16: Int32(selection.location),
            selectionEndUtf16: Int32(selection.location + selection.length))
        return TemplateTextInsertion(
            text: insertion.text,
            selectedRange: NSRange(location: Int(insertion.cursorUtf16), length: 0))
    }
}