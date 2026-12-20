import SwiftUI

struct LocalGraphFiltersView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: OnyxModel

    @State private var newGroupQuery = ""
    @State private var newGroupColor = "palette-0"

    private var filters: IOSGraphFilters { model.localGraphFilters }

    var body: some View {
        NavigationStack {
            Form {
                Section("Neighbourhood") {
                    Stepper(
                        "Depth: \(model.localGraphPreferences.depth)",
                        value: Binding(
                            get: { model.localGraphPreferences.depth },
                            set: { updateOptions(depth: $0) }),
                        in: 1...5)
                    Toggle("Outgoing links", isOn: optionBinding(\.outgoing))
                    Toggle("Backlinks", isOn: optionBinding(\.backlinks))
                    Toggle("Links within the same note", isOn: optionBinding(\.internalLinks))
                }

                Section("Visible node types") {
                    Toggle("Attachments", isOn: filterBinding(\.showAttachments))
                    Toggle("Tags", isOn: filterBinding(\.showTags))
                    Toggle("Orphans", isOn: filterBinding(\.showOrphans))
                    Toggle("Unresolved links", isOn: filterBinding(\.showUnresolved))
                }

                Section("Search") {
                    TextField("path:, tag:, line:, /regex/", text: filterBinding(\.searchQuery))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    if model.localGraphQueryBusy { ProgressView("Filtering graph…") }
                    if let error = model.localGraphQueryErrors[filters.searchQuery] {
                        Text(error).font(.caption).foregroundStyle(.red)
                    }
                    if let error = model.localGraphPreferencesError {
                        Text(error).font(.caption).foregroundStyle(.red)
                    }
                    Button("Clear local filters", role: .destructive) {
                        Task { await model.updateLocalGraphFilters(IOSGraphFilters()) }
                    }
                }

                Section("Color groups") {
                    ForEach(filters.colorGroups) { group in
                        HStack {
                            Toggle(group.query, isOn: groupBinding(group, keyPath: \.visible))
                            Circle()
                                .fill(color(for: group.color))
                                .frame(width: 12, height: 12)
                                .accessibilityHidden(true)
                            Button(role: .destructive) {
                                updateFilters { value in
                                    value.colorGroups.removeAll { $0.id == group.id }
                                }
                            } label: {
                                Image(systemName: "minus.circle")
                            }
                            .accessibilityLabel("Remove group \(group.query)")
                        }
                        if let error = model.localGraphQueryErrors[group.query] {
                            Text(error).font(.caption).foregroundStyle(.red)
                        }
                    }

                    TextField("Group query", text: $newGroupQuery)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Picker("Group color", selection: $newGroupColor) {
                        ForEach(0..<6, id: \.self) { index in
                            Text("Color \(index + 1)").tag("palette-\(index)")
                        }
                    }
                    Button("Add color group", systemImage: "plus") {
                        let query = newGroupQuery.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !query.isEmpty else { return }
                        updateFilters { value in
                            value.colorGroups.append(
                                IOSGraphColorGroup(
                                    id: UUID().uuidString,
                                    query: query,
                                    color: newGroupColor))
                        }
                        newGroupQuery = ""
                    }
                    .disabled(newGroupQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .navigationTitle("Local graph filters")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private func filterBinding<Value>(_ keyPath: WritableKeyPath<IOSGraphFilters, Value>) -> Binding<Value> {
        Binding(
            get: { filters[keyPath: keyPath] },
            set: { value in updateFilters { $0[keyPath: keyPath] = value } })
    }

    private func optionBinding(_ keyPath: WritableKeyPath<IOSGraphPreferences, Bool>) -> Binding<Bool> {
        Binding(
            get: { model.localGraphPreferences[keyPath: keyPath] },
            set: { value in updateOptions(keyPath: keyPath, value: value) })
    }

    private func groupBinding(
        _ group: IOSGraphColorGroup,
        keyPath: WritableKeyPath<IOSGraphColorGroup, Bool>
    ) -> Binding<Bool> {
        Binding(
            get: { group[keyPath: keyPath] },
            set: { value in
                updateFilters { filters in
                    guard let index = filters.colorGroups.firstIndex(where: { $0.id == group.id }) else { return }
                    filters.colorGroups[index][keyPath: keyPath] = value
                }
            })
    }

    private func updateFilters(_ update: (inout IOSGraphFilters) -> Void) {
        var updated = filters
        update(&updated)
        Task { await model.updateLocalGraphFilters(updated) }
    }

    private func updateOptions<Value>(keyPath: WritableKeyPath<IOSGraphPreferences, Value>, value: Value) {
        var updated = model.localGraphPreferences
        updated[keyPath: keyPath] = value
        Task {
            await model.updateLocalGraphOptions(
                depth: updated.depth,
                outgoing: updated.outgoing,
                backlinks: updated.backlinks,
                internalLinks: updated.internalLinks)
        }
    }

    private func updateOptions(depth: Int) {
        let current = model.localGraphPreferences
        Task {
            await model.updateLocalGraphOptions(
                depth: depth,
                outgoing: current.outgoing,
                backlinks: current.backlinks,
                internalLinks: current.internalLinks)
        }
    }

    private func color(for key: String) -> Color {
        let index = Int(key.replacingOccurrences(of: "palette-", with: "")) ?? 0
        return [Color.blue, .orange, .purple, .green, .pink, .cyan][index % 6]
    }
}