import SwiftUI

/// The note's frontmatter rows and the one property type this screen edits.
struct NotePropertiesView: View {
    @ObservedObject var model: OnyxModel
    let properties: [NotePropertyRow]

    @State private var draft: DatePropertyDraft?

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Properties")
                    .font(.headline)
                Spacer()
                Button("Add Date") {
                    model.clearDatePropertyError()
                    draft = .new
                }
                .disabled(model.busy || model.editing)
                .accessibilityIdentifier("add-date-property")
            }

            if properties.isEmpty {
                Text("No properties yet.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(properties) { property in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Text(property.key)
                            .font(.callout)
                            .foregroundStyle(.secondary)
                        Spacer(minLength: 8)
                        if let dateValue = property.dateValue {
                            Button(dateValue) {
                                model.clearDatePropertyError()
                                draft = .existing(property)
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel("Edit date property \(property.key)")
                        } else {
                            Text(property.value)
                                .font(.callout)
                                .textSelection(.enabled)
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
        }
        .sheet(item: $draft) { editorDraft in
            DatePropertyEditorView(model: model, draft: editorDraft)
        }
    }
}

private struct DatePropertyDraft: Identifiable {
    let id = UUID()
    let key: String
    let dateValue: String?
    let originalKey: String?

    static var new: DatePropertyDraft {
        DatePropertyDraft(key: "", dateValue: nil, originalKey: nil)
    }

    static func existing(_ property: NotePropertyRow) -> DatePropertyDraft {
        DatePropertyDraft(key: property.key, dateValue: property.dateValue, originalKey: property.key)
    }
}

private struct DatePropertyEditorView: View {
    @ObservedObject var model: OnyxModel
    @Environment(\.dismiss) private var dismiss

    private let draft: DatePropertyDraft
    @State private var key: String
    @State private var selectedDate: Date

    init(model: OnyxModel, draft: DatePropertyDraft) {
        self.model = model
        self.draft = draft
        _key = State(initialValue: draft.key)
        _selectedDate = State(initialValue: PropertyDateCodec.date(from: draft.dateValue))
    }

    private var saveDisabled: Bool {
        model.busy || key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Property") {
                    TextField("Property name", text: $key)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .disabled(draft.originalKey != nil)
                        .accessibilityIdentifier("date-property-key")
                }

                Section {
                    DatePicker("Date", selection: $selectedDate, displayedComponents: .date)
                        .datePickerStyle(.graphical)
                        .environment(\.calendar, PropertyDateCodec.utcCalendar)
                        .environment(\.timeZone, PropertyDateCodec.utcTimeZone)
                        .accessibilityIdentifier("date-property-picker")
                } footer: {
                    Text("Saved as YYYY-MM-DD.")
                }

                if let message = model.datePropertyError {
                    Section {
                        Text(message)
                            .font(.callout)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle(draft.originalKey == nil ? "Add Date property" : "Edit Date property")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        model.clearDatePropertyError()
                        dismiss()
                    }
                    .disabled(model.busy)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(model.busy ? "Saving\u{2026}" : "Save", action: save)
                        .disabled(saveDisabled)
                        .accessibilityIdentifier("save-date-property")
                }
            }
        }
        .interactiveDismissDisabled(model.busy)
    }

    private func save() {
        let value = PropertyDateCodec.string(from: selectedDate)
        Task { @MainActor in
            if await model.saveDateProperty(key: key, date: value, originalKey: draft.originalKey) {
                dismiss()
            }
        }
    }
}

private enum PropertyDateCodec {
    static var utcTimeZone: TimeZone { TimeZone(secondsFromGMT: 0) ?? .current }

    static var utcCalendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = utcTimeZone
        return calendar
    }

    static func date(from value: String?) -> Date {
        guard let value else { return Date() }
        let formatter = makeFormatter()
        guard let date = formatter.date(from: value), formatter.string(from: date) == value else {
            return Date()
        }
        return date
    }

    static func string(from date: Date) -> String { makeFormatter().string(from: date) }

    private static func makeFormatter() -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = utcCalendar
        formatter.timeZone = utcTimeZone
        formatter.dateFormat = "yyyy-MM-dd"
        formatter.isLenient = false
        return formatter
    }
}
