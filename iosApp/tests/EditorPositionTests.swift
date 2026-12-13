import XCTest
@testable import app

final class EditorPositionTests: XCTestCase {
    func testTextStartIsLineOneColumnOne() {
        XCTAssertEqual(
            EditorPosition.label(in: "abc", selection: NSRange(location: 0, length: 0)),
            "Ln 1, Col 1")
    }

    func testMiddleOffsetCountsCharactersBeforeTheCaret() {
        XCTAssertEqual(
            EditorPosition.label(in: "abcdef", selection: NSRange(location: 3, length: 0)),
            "Ln 1, Col 4")
    }

    func testOffsetAfterNewlineStartsTheNextLine() {
        XCTAssertEqual(
            EditorPosition.label(
                in: "first\nsecond",
                selection: NSRange(location: 6, length: 0)),
            "Ln 2, Col 1")
    }

    func testSelectionUsesItsEndOffset() {
        XCTAssertEqual(
            EditorPosition.label(in: "abcdef", selection: NSRange(location: 2, length: 3)),
            "Ln 1, Col 6")
    }

    func testStaleOffsetsAreClampedToTextBounds() {
        XCTAssertEqual(
            EditorPosition.label(in: "abc", selection: NSRange(location: 99, length: 99)),
            "Ln 1, Col 4")
        XCTAssertEqual(
            EditorPosition.label(in: "abc", selection: NSRange(location: -2, length: 0)),
            "Ln 1, Col 1")
    }

    func testUnicodeOffsetsUseNSStringUTF16CodeUnits() {
        XCTAssertEqual(
            EditorPosition.label(in: "A😀B", selection: NSRange(location: 3, length: 0)),
            "Ln 1, Col 4")
    }
}