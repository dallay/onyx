import SwiftUI

struct DailyNotesSettingsView: View {
    @ObservedObject var model: OnyxModel
    @Environment(\.dismiss) private var dismiss

    @State private var folder = ""
    @State private var dateFormat = ""
    @State private var templatePath = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("New note") {
                    TextField("Folder", text: $folder, prompt: Text("Vault root"))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    TextField("Date format", text: $dateFormat, prompt: Text("YYYY-MM-DD"))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                }

                Section("Markdown template") {
                    Picker("Template", selection: $templatePath) {
                        Text("No template").tag("")
                        ForEach(model.dailyNotesTemplatePaths, id: \.self) { path in
                            Text(path).tag(path)
                        }
                    }
                    if model.dailyNotesTemplatePaths.isEmpty && !model.dailyNotesLoading {
                        Text("No Markdown templates found.")
                            .foregroundStyle(.secondary)
                    }
                }

                if model.dailyNotesLoading {
                    Section { ProgressView("Loading Daily Notes settings") }
                }

                if let error = model.dailyNotesError {
                    Section { ErrorBanner(text: error) }
                }

                Section {
                    Button("Save settings") {
                        Task {
                            await model.saveDailyNotesConfiguration(
                                DailyNotesConfiguration(
                                    folder: folder,
                                    dateFormat: dateFormat,
                                    template: templatePath.isEmpty ? nil : templatePath))
                        }
                    }
                    .disabled(model.dailyNotesLoading || model.dailyNotesSaving)
                    if model.dailyNotesSaving {
                        ProgressView("Saving Daily Notes settings")
                    }
                }
            }
            .disabled(model.dailyNotesLoading || model.dailyNotesSaving)
            .navigationTitle("Daily Notes")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .disabled(model.dailyNotesLoading || model.dailyNotesSaving)
                }
            }
            .task {
                await model.loadDailyNotes()
                folder = model.dailyNotesConfiguration.folder
                dateFormat = model.dailyNotesConfiguration.dateFormat
                templatePath = model.dailyNotesConfiguration.template ?? ""
            }
        }
        .interactiveDismissDisabled(model.dailyNotesLoading || model.dailyNotesSaving)
    }
}

struct ZkPrefixerSettingsView: View {
    @ObservedObject var model: OnyxModel
    @Environment(\.dismiss) private var dismiss

    @State private var format = ""
    @State private var templatePath = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("Zettelkasten ID") {
                    TextField("Date format", text: $format, prompt: Text("YYYYMMDDHHmm"))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Text("If an ID already exists, Onyx adds a numeric suffix.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                Section("Markdown template") {
                    Picker("Template", selection: $templatePath) {
                        Text("No template").tag("")
                        ForEach(model.zkPrefixerTemplatePaths, id: \.self) { path in
                            Text(path).tag(path)
                        }
                    }
                    if model.zkPrefixerTemplatePaths.isEmpty && !model.zkPrefixerLoading {
                        Text("No Markdown templates found.")
                            .foregroundStyle(.secondary)
                    }
                }

                if model.zkPrefixerLoading {
                    Section { ProgressView("Loading ZK Prefixer settings") }
                }
                if let error = model.zkPrefixerError {
                    Section { ErrorBanner(text: error) }
                }
                Section {
                    Button("Save settings") {
                        Task {
                            await model.saveZkPrefixerConfiguration(
                                ZkPrefixerConfiguration(
                                    format: format,
                                    template: templatePath.isEmpty ? nil : templatePath))
                            if model.zkPrefixerError == nil { dismiss() }
                        }
                    }
                    .disabled(model.zkPrefixerLoading || model.zkPrefixerSaving)
                    if model.zkPrefixerSaving {
                        ProgressView("Saving ZK Prefixer settings")
                    }
                }
            }
            .disabled(model.zkPrefixerLoading || model.zkPrefixerSaving)
            .navigationTitle("ZK Prefixer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .disabled(model.zkPrefixerLoading || model.zkPrefixerSaving)
                }
            }
            .task {
                await model.loadZkPrefixerSettings()
                format = model.zkPrefixerConfiguration.format
                templatePath = model.zkPrefixerConfiguration.template ?? ""
            }
        }
        .interactiveDismissDisabled(model.zkPrefixerLoading || model.zkPrefixerSaving)
    }
}