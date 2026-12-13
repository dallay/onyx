import XCTest
@testable import app

final class WordCountTests: XCTestCase {
    func testEmptyAndWhitespaceOnlyBodiesHaveNoWords() {
        XCTAssertEqual(WordCount.count(in: ""), 0)
        XCTAssertEqual(WordCount.count(in: " \t\n\r\u{00a0}\u{2003}"), 0)
    }

    func testCountsWhitespaceDelimitedTokensWithoutParsingPunctuationOrMarkdown() {
        XCTAssertEqual(WordCount.count(in: "## title\n**bold word**\t[a](b)"), 5)
    }

    func testRecountsEachCurrentDraft() {
        XCTAssertEqual(WordCount.count(in: "first"), 1)
        XCTAssertEqual(WordCount.count(in: "first\nsecond third"), 3)
    }
}