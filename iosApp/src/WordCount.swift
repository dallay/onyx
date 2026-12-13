enum WordCount {
    static func count(in text: String) -> Int {
        text.split(whereSeparator: \.isWhitespace).count
    }
}