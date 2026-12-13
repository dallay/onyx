import XCTest
import KotlinModules
@testable import app

final class MarkdownEditorPresentationTests: XCTestCase {
    func testLivePreviewKeepsSourceAndMapsVisibleOffsets() {
        let source = "**bold** "
        let end = Int32(source.utf16.count)
        let presentation = MarkdownKt.markdownEditorPresentation(
            source: source,
            selectionStart: end,
            selectionEndExclusive: end,
            livePreview: true)

        XCTAssertEqual(presentation.sourceText, source)
        XCTAssertEqual(presentation.displayText, "bold ")
        XCTAssertEqual(presentation.displayOffsetToSource(offset: 0), 2)
        XCTAssertEqual(presentation.displayOffsetToSource(offset: 4), 6)
        XCTAssertEqual(presentation.displayOffsetToSource(offset: 5), end)
    }

    func testSourceModeUsesIdentityOffsets() {
        let source = "**bold**"
        let presentation = MarkdownKt.markdownEditorPresentation(
            source: source,
            selectionStart: 0,
            selectionEndExclusive: 0,
            livePreview: false)

        XCTAssertEqual(presentation.displayText, source)
        XCTAssertEqual(presentation.sourceOffsetToDisplay(offset: 4), 4)
        XCTAssertEqual(presentation.displayOffsetToSource(offset: 4), 4)
    }
}