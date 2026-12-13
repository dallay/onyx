import SwiftUI

struct TemplatePickerView: View {
    @ObservedObject var model: OnyxModel
    @Environment(\.dismiss) private var dismiss

    @State private var folder = ""
    @State private var dateFormat = ""
    @State private var timeFormat = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("Templates") {
                    if model.templateLoading, model.templatePaths.isEmpty {
                        ProgressView("Loading templates")
                    } else if model.templatePaths.isEmpty {
                        Text("No templates in \(model.templateConfiguration.folder).")
                            .foregroundStyle(.secondary)
                    } else {
                        ForEach(model.templatePaths, id: \.self) { path in
                            Button {
                                Task {
                                    guard (try? await model.insertTemplate(path)) == true else {
                                        return
                                    }
                                    dismiss()
                                }
                            } label: {
                                Text(path)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .contentShape(Rectangle())
                            }
                            .disabled(
                                model.templateLoading || model.templateSaving || model.templateReading)
                        }
                    }
                }

                Section("Settings") {
                    TextField("Folder", text: $folder)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .disabled(model.templateReading)
                    TextField("Date format", text: $dateFormat)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .disabled(model.templateReading)
                    TextField("Time format", text: $timeFormat)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .disabled(model.templateReading)
                    Button("Save settings") {
                        Task {
                            await model.saveTemplateConfiguration(
                                TemplateConfiguration(
                                    folder: folder,
                                    dateFormat: dateFormat,
                                    timeFormat: timeFormat))
                        }
                    }
                    .disabled(
                        model.templateLoading || model.templateSaving || model.templateReading)
                }

                if let error = model.templateError {
                    Section { ErrorBanner(text: error) }
                }
            }
            .navigationTitle("Templates")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .disabled(model.templateReading)
                }
            }
            .task {
                await model.loadTemplates()
                folder = model.templateConfiguration.folder
                dateFormat = model.templateConfiguration.dateFormat
                timeFormat = model.templateConfiguration.timeFormat
            }
        }
        .interactiveDismissDisabled(
            model.templateLoading || model.templateSaving || model.templateReading)
    }
}