import SwiftUI
import KotlinModules
import UIKit

@MainActor
struct SelectableTextEditor: UIViewRepresentable {
    @Binding var text: String
    @Binding var selectedRange: NSRange
    @Binding var isFocused: Bool
    var isLivePreview = true
    var isSlashMenuOpen = false
    var onCommand: (String) -> Bool = { _ in false }

    func makeUIView(context: Context) -> SlashCommandTextView {
        let textView = SlashCommandTextView()
        textView.delegate = context.coordinator
        textView.commandHandler = onCommand
        textView.isSlashMenuOpen = isSlashMenuOpen
        textView.font = editorFont
        textView.autocorrectionType = .no
        textView.autocapitalizationType = .none
        textView.backgroundColor = .clear
        textView.keyboardDismissMode = .interactive
        textView.textContainerInset = UIEdgeInsets(top: 8, left: 8, bottom: 8, right: 8)
        let presentation = editorPresentation(for: text, selection: validSelection)
        context.coordinator.presentation = presentation
        context.coordinator.isLivePreview = isLivePreview
        context.coordinator.renderedSignature = presentationSignature(presentation)
        textView.attributedText = attributedText(for: presentation)
        textView.selectedRange = displaySelection(for: validSelection, presentation: presentation)
        return textView
    }

    func updateUIView(_ textView: SlashCommandTextView, context: Context) {
        context.coordinator.parent = self
        textView.commandHandler = onCommand
        if textView.isSlashMenuOpen != isSlashMenuOpen {
            textView.isSlashMenuOpen = isSlashMenuOpen
        }
        let presentation = editorPresentation(for: text, selection: validSelection)
        let signature = presentationSignature(presentation)
        if textView.markedTextRange == nil {
            if textView.text != presentation.displayText
                || context.coordinator.renderedSignature != signature
                || context.coordinator.isLivePreview != isLivePreview {
                context.coordinator.presentation = presentation
                context.coordinator.renderedSignature = signature
                context.coordinator.isLivePreview = isLivePreview
                textView.attributedText = attributedText(for: presentation)
            } else {
                context.coordinator.presentation = presentation
            }
            textView.font = editorFont
            let displaySelection = displaySelection(for: validSelection, presentation: presentation)
            if textView.selectedRange != displaySelection { textView.selectedRange = displaySelection }
        }
        if isFocused, !textView.isFirstResponder {
            textView.becomeFirstResponder()
        } else if !isFocused, textView.isFirstResponder {
            textView.resignFirstResponder()
        }
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    private var validSelection: NSRange {
        let length = (text as NSString).length
        let location = min(max(selectedRange.location, 0), length)
        let rangeLength = min(max(selectedRange.length, 0), length - location)
        return NSRange(location: location, length: rangeLength)
    }

    private var editorFont: UIFont {
        let size = UIFont.preferredFont(forTextStyle: .body).pointSize
        return isLivePreview
            ? UIFont.systemFont(ofSize: size)
            : UIFont.monospacedSystemFont(ofSize: size, weight: .regular)
    }

    fileprivate func editorPresentation(for source: String, selection: NSRange) -> MarkdownEditorPresentation {
        MarkdownKt.markdownEditorPresentation(
            source: source,
            selectionStart: Int32(selection.location),
            selectionEndExclusive: Int32(NSMaxRange(selection)),
            livePreview: isLivePreview)
    }

    fileprivate func displaySelection(
        for sourceSelection: NSRange,
        presentation: MarkdownEditorPresentation
    ) -> NSRange {
        let start = Int(presentation.sourceOffsetToDisplay(offset: Int32(sourceSelection.location)))
        let end = Int(presentation.sourceOffsetToDisplay(offset: Int32(NSMaxRange(sourceSelection))))
        return NSRange(location: start, length: max(0, end - start))
    }

    fileprivate func sourceSelection(
        for visibleSelection: NSRange,
        presentation: MarkdownEditorPresentation
    ) -> NSRange {
        let start = Int(presentation.displayOffsetToSource(offset: Int32(visibleSelection.location)))
        let end = Int(presentation.displayOffsetToSource(offset: Int32(NSMaxRange(visibleSelection))))
        return NSRange(location: start, length: max(0, end - start))
    }

    fileprivate func attributedText(for presentation: MarkdownEditorPresentation) -> NSAttributedString {
        let result = NSMutableAttributedString(
            string: presentation.displayText,
            attributes: [.font: editorFont, .foregroundColor: UIColor.label])
        guard isLivePreview else { return result }

        for styledRange in presentation.styledRanges {
            let sourceStart = Int(styledRange.range.start)
            let sourceEnd = Int(styledRange.range.endExclusive)
            let start = Int(presentation.sourceOffsetToDisplay(offset: Int32(sourceStart)))
            let end = Int(presentation.sourceOffsetToDisplay(offset: Int32(sourceEnd)))
            guard start < end else { continue }
            let range = NSRange(location: start, length: end - start)
            switch styledRange.styleName {
            case "Strong":
                addFontTrait(.traitBold, to: range, in: result)
            case "Emphasis":
                addFontTrait(.traitItalic, to: range, in: result)
            case "Code":
                result.addAttribute(
                    .font,
                    value: UIFont.monospacedSystemFont(ofSize: editorFont.pointSize, weight: .regular),
                    range: range)
                result.addAttribute(.backgroundColor, value: UIColor.tertiarySystemFill, range: range)
            case "Link":
                result.addAttribute(.foregroundColor, value: UIColor.link, range: range)
                result.addAttribute(.underlineStyle, value: NSUnderlineStyle.single.rawValue, range: range)
            default:
                break
            }
        }
        return result
    }

    private func addFontTrait(
        _ trait: UIFontDescriptor.SymbolicTraits,
        to range: NSRange,
        in attributedText: NSMutableAttributedString
    ) {
        let font = attributedText.attribute(.font, at: range.location, effectiveRange: nil) as? UIFont ?? editorFont
        var traits = font.fontDescriptor.symbolicTraits
        traits.insert(trait)
        let descriptor = font.fontDescriptor.withSymbolicTraits(traits) ?? font.fontDescriptor
        attributedText.addAttribute(.font, value: UIFont(descriptor: descriptor, size: font.pointSize), range: range)
    }

    private func presentationSignature(_ presentation: MarkdownEditorPresentation) -> String {
        var signature = presentation.displayText
        for styledRange in presentation.styledRanges {
            signature += "|\(styledRange.range.start):\(styledRange.range.endExclusive):\(styledRange.styleName)"
        }
        for range in presentation.hiddenSyntax {
            signature += "|\(range.start):\(range.endExclusive)"
        }
        return signature
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: SelectableTextEditor
        var presentation: MarkdownEditorPresentation?
        var renderedSignature = ""
        var isLivePreview = true
        private var pendingDisplayEdit: PendingDisplayEdit?

        init(_ parent: SelectableTextEditor) {
            self.parent = parent
        }

        func textViewDidChange(_ textView: UITextView) {
            guard textView.markedTextRange == nil,
                  let previousPresentation = presentation else {
                pendingDisplayEdit = nil
                return
            }
            let visibleText = textView.text ?? ""
            guard visibleText != previousPresentation.displayText else {
                pendingDisplayEdit = nil
                return
            }

            let change = pendingDisplayEdit.flatMap { pending -> DisplayTextChange? in
                guard pending.presentation.displayText == previousPresentation.displayText else { return nil }
                let expected = (previousPresentation.displayText as NSString)
                    .replacingCharacters(in: pending.range, with: pending.replacement)
                guard expected == visibleText else { return nil }
                return DisplayTextChange(range: pending.range, replacement: pending.replacement)
            } ?? displayTextChange(from: previousPresentation.displayText, to: visibleText)
            pendingDisplayEdit = nil

            let sourceStart = Int(previousPresentation.displayOffsetToSource(offset: Int32(change.range.location)))
            let sourceEnd = Int(previousPresentation.displayOffsetToSource(offset: Int32(NSMaxRange(change.range))))
            let sourceRange = NSRange(location: sourceStart, length: max(0, sourceEnd - sourceStart))
            let updatedSource = (parent.text as NSString)
                .replacingCharacters(in: sourceRange, with: change.replacement)
            let sourceCaret = sourceRange.location + (change.replacement as NSString).length
            let sourceSelection = NSRange(location: sourceCaret, length: 0)
            parent.text = updatedSource
            parent.selectedRange = sourceSelection

            let nextPresentation = parent.editorPresentation(for: updatedSource, selection: sourceSelection)
            presentation = nextPresentation
            renderedSignature = parent.presentationSignature(nextPresentation)
            isLivePreview = parent.isLivePreview
            textView.font = parent.editorFont
            textView.attributedText = parent.attributedText(for: nextPresentation)
            textView.selectedRange = parent.displaySelection(for: sourceSelection, presentation: nextPresentation)
        }

        func textViewDidChangeSelection(_ textView: UITextView) {
            guard textView.markedTextRange == nil,
                  let presentation,
                  textView.text == presentation.displayText else { return }
            parent.selectedRange = parent.sourceSelection(for: textView.selectedRange, presentation: presentation)
        }

        func textView(
            _ textView: UITextView,
            shouldChangeTextIn range: NSRange,
            replacementText replacement: String
        ) -> Bool {
            if replacement == "\n", parent.isSlashMenuOpen {
                return !parent.onCommand("enter")
            }
            if let presentation {
                pendingDisplayEdit = PendingDisplayEdit(
                    range: range,
                    replacement: replacement,
                    presentation: presentation)
            }
            return true
        }

        private func displayTextChange(from old: String, to new: String) -> DisplayTextChange {
            let oldText = old as NSString
            let newText = new as NSString
            var prefix = 0
            while prefix < min(oldText.length, newText.length),
                  oldText.character(at: prefix) == newText.character(at: prefix) {
                prefix += 1
            }
            if prefix > 0, prefix < oldText.length, prefix < newText.length,
               isHighSurrogate(oldText.character(at: prefix - 1)),
               isHighSurrogate(newText.character(at: prefix - 1)),
               isLowSurrogate(oldText.character(at: prefix)),
               isLowSurrogate(newText.character(at: prefix)) {
                prefix -= 1
            }

            var suffix = 0
            while suffix < oldText.length - prefix,
                  suffix < newText.length - prefix,
                  oldText.character(at: oldText.length - suffix - 1)
                    == newText.character(at: newText.length - suffix - 1) {
                suffix += 1
            }
            let oldSuffixStart = oldText.length - suffix
            let newSuffixStart = newText.length - suffix
            if suffix > 0, oldSuffixStart > 0, newSuffixStart > 0,
               isLowSurrogate(oldText.character(at: oldSuffixStart)),
               isLowSurrogate(newText.character(at: newSuffixStart)),
               isHighSurrogate(oldText.character(at: oldSuffixStart - 1)),
               isHighSurrogate(newText.character(at: newSuffixStart - 1)) {
                suffix -= 1
            }

            let oldRange = NSRange(location: prefix, length: oldText.length - prefix - suffix)
            let newRange = NSRange(location: prefix, length: newText.length - prefix - suffix)
            return DisplayTextChange(range: oldRange, replacement: newText.substring(with: newRange))
        }

        private func isHighSurrogate(_ value: unichar) -> Bool { (0xD800...0xDBFF).contains(value) }

        private func isLowSurrogate(_ value: unichar) -> Bool { (0xDC00...0xDFFF).contains(value) }

        private struct PendingDisplayEdit {
            let range: NSRange
            let replacement: String
            let presentation: MarkdownEditorPresentation
        }

        private struct DisplayTextChange {
            let range: NSRange
            let replacement: String
        }

        func textViewDidBeginEditing(_ textView: UITextView) {
            parent.isFocused = true
        }

        func textViewDidEndEditing(_ textView: UITextView) {
            parent.isFocused = false
        }
    }
}

@MainActor
final class SlashCommandTextView: UITextView {
    var isSlashMenuOpen = false
    var commandHandler: ((String) -> Bool)?

    override var keyCommands: [UIKeyCommand]? {
        guard isSlashMenuOpen else { return super.keyCommands }
        return (super.keyCommands ?? []) + [
            UIKeyCommand(
                input: UIKeyCommand.inputUpArrow,
                modifierFlags: [],
                action: #selector(moveSlashSelectionUp(_:))),
            UIKeyCommand(
                input: UIKeyCommand.inputDownArrow,
                modifierFlags: [],
                action: #selector(moveSlashSelectionDown(_:))),
            UIKeyCommand(
                input: UIKeyCommand.inputEscape,
                modifierFlags: [],
                action: #selector(dismissSlashMenu(_:))),
            UIKeyCommand(
                input: "\r",
                modifierFlags: [],
                action: #selector(runSlashSelection(_:))),
        ]
    }

    @objc private func moveSlashSelectionUp(_ command: UIKeyCommand) {
        _ = commandHandler?("up")
    }

    @objc private func moveSlashSelectionDown(_ command: UIKeyCommand) {
        _ = commandHandler?("down")
    }

    @objc private func dismissSlashMenu(_ command: UIKeyCommand) {
        _ = commandHandler?("escape")
    }

    @objc private func runSlashSelection(_ command: UIKeyCommand) {
        _ = commandHandler?("enter")
    }
}