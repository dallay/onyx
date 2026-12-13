import XCTest
@testable import app

final class TemplateTextAdapterTests: XCTestCase {
    func testReplacingSelectedUTF16RangeAroundEmojiUpdatesTextAndCollapsedCaret() {
        let draft = "before 🙂 after"
        let insertedText = "template 🌱"
        let selection = NSRange(
            location: ("before " as NSString).length,
            length: ("🙂" as NSString).length)

        let insertion = TemplateTextAdapter.replacingSelection(
            selection, in: draft, with: insertedText)

        XCTAssertEqual(insertion?.text, "before template 🌱 after")
        XCTAssertEqual(
            insertion?.selectedRange,
            NSRange(location: ("before template 🌱" as NSString).length, length: 0))
    }

    func testInsertingAtCollapsedCaretAfterEmojiUsesUTF16Offset() {
        let draft = "🙂 after"
        let insertedText = "🧠"
        let selection = NSRange(location: ("🙂" as NSString).length, length: 0)

        let insertion = TemplateTextAdapter.replacingSelection(
            selection, in: draft, with: insertedText)

        XCTAssertEqual(insertion?.text, "🙂🧠 after")
        XCTAssertEqual(
            insertion?.selectedRange,
            NSRange(location: ("🙂🧠" as NSString).length, length: 0))
    }

    func testRejectingSelectionOutsideDraft() {
        let draft = "note"
        let selection = NSRange(location: (draft as NSString).length + 1, length: 0)

        XCTAssertNil(
            TemplateTextAdapter.replacingSelection(selection, in: draft, with: "template"))
    }
}