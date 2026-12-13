import Foundation

func chooseRandomNote(from notes: [NoteSummary], nextIndex: (Int) -> Int) -> NoteSummary? {
    guard !notes.isEmpty else { return nil }
    let index = nextIndex(notes.count)
    guard notes.indices.contains(index) else { return nil }
    return notes[index]
}