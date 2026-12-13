import KotlinModules
import SwiftUI
import UniformTypeIdentifiers

/// What the app shows while no vault is open: the mark, the name, and the two things a launcher is
/// for — the way in, and the vaults that were opened before.
///
/// The shape is the desktop launcher's, in one column because a phone has one: the wordmark and the
/// panel first, then the recent vaults under them. The order is the order of the steps, so a first
/// launch reads top to bottom and a returning one scrolls past the panel it has already used.
///
/// **What is not here.** On the desktop a vault is any folder the person picks, and the launcher
/// opens the platform's folder chooser. iOS has no such picker in this version: a vault lives in the
/// app's own Documents directory, which is why the panel says so where a person would look for a
/// picker instead of offering one that cannot work — the same rule the Android host follows.
struct LauncherView: View {
    @ObservedObject var model: OnyxModel
    @State private var choosingVault = false
    @State private var importError: String?

    var body: some View {
        List {
            Section {
                header
                    .listRowInsets(EdgeInsets(top: 20, leading: 20, bottom: 4, trailing: 20))
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                if let message = model.error {
                    ErrorBanner(text: message)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                }
                panel
                    .listRowInsets(EdgeInsets(top: 4, leading: 20, bottom: 12, trailing: 20))
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
            }
            Section {
                RecentVaultRows(model: model)
            } header: {
                Text("Recent vaults")
            } footer: {
                Text(
                    "A vault is a folder of Markdown files. Your notes stay in plain files on this "
                        + "device — no account, no sync."
                )
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .fileImporter(
            isPresented: $choosingVault,
            allowedContentTypes: [.folder],
            allowsMultipleSelection: false
        ) { result in
            switch result {
            case let .success(urls):
                guard let folder = urls.first else { return }
                Task { await model.importVault(from: folder) }
            case let .failure(failure):
                importError = failure.localizedDescription
            }
        }
        .alert("Vault could not be selected", isPresented: Binding(
            get: { importError != nil },
            set: { if !$0 { importError = nil } }
        )) {
            Button("OK") { importError = nil }
        } message: {
            Text(importError ?? "")
        }
    }

    /// The mark, the name, and the one line that says what Onyx is.
    private var header: some View {
        HStack(alignment: .center, spacing: 14) {
            OnyxMark(size: 52)
            VStack(alignment: .leading, spacing: 3) {
                Text("Onyx")
                    .font(.system(.largeTitle, design: .serif).weight(.semibold))
                Text("A local-first Markdown vault for notes that link to each other.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
    }

    /// The ways in: the vault the app ships, and the sentence a host without a folder chooser owes
    /// the person looking for one.
    private var panel: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Open a vault")
                    .font(.headline)
                Text("Open the vault Onyx ships with, or copy a folder from Files into Onyx's private storage. The original folder stays unchanged.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Button {
                Task { await model.openBundledVault() }
            } label: {
                Text("Open the Onyx vault")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.regular)
            .disabled(model.busy)

            Button {
                choosingVault = true
            } label: {
                Text("Choose a folder from Files…")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            .controlSize(.regular)
            .disabled(model.busy || model.editing)

            Divider()

            VStack(alignment: .leading, spacing: 3) {
                Text("Where your vault lives")
                    .font(.subheadline.weight(.semibold))
                Text("Onyx imports a private copy under Documents/Imported Vaults. Later edits in Onyx do not sync back to the original.")
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(.secondarySystemGroupedBackground))
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }
}

/// The remembered vaults, newest first: the label, the folder, and what state the folder is in.
///
/// A row that opens is a button that opens it; a row whose folder is gone says so where the row is,
/// and every row can be removed from the list by a swipe — the list is a convenience, the folder is
/// the vault, so removing a row never touches the notes.
private struct RecentVaultRows: View {
    @ObservedObject var model: OnyxModel

    var body: some View {
        if model.recents.isEmpty {
            Text("No vault has been opened yet.")
                .font(.callout)
                .foregroundStyle(.secondary)
        } else {
            ForEach(model.recents, id: \.path) { vault in
                row(vault)
            }
        }
    }

    private func row(_ vault: RecentVault) -> some View {
        let state = model.recentsAvailability[vault.path]
        return Button {
            Task { await model.openVault(at: vault.path) }
        } label: {
            HStack(alignment: .center, spacing: 10) {
                Image(systemName: "folder")
                    .foregroundStyle(.tint)
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(vault.name)
                            .font(.body)
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                        if let label = stateLabel(state) {
                            Text(label)
                                .font(.caption2.weight(.medium))
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(Color.secondary.opacity(0.15))
                                .clipShape(Capsule())
                                .foregroundStyle(.secondary)
                        }
                    }
                    Text(vault.path)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(role: .destructive) {
                model.removeRecent(vault)
            } label: {
                Label("Remove", systemImage: "minus.circle")
            }
        }
        .contextMenu {
            Button(role: .destructive) {
                model.removeRecent(vault)
            } label: {
                Label("Remove from Recent Vaults", systemImage: "minus.circle")
            }
        }
    }

    /// What a row adds to its label when the folder is not a vault that would open.
    private func stateLabel(_ state: RecentVaultAvailability?) -> String? {
        if state == .missing { return "Missing" }
        if state == .unreadable { return "Unreadable" }
        return nil
    }
}

/// The app's mark, drawn the way the desktop draws it: three linked nodes in a rounded tile, so the
/// launcher looks like the same application on every host.
struct OnyxMark: View {
    let size: CGFloat

    var body: some View {
        Canvas { context, canvas in
            let rect = CGRect(origin: .zero, size: canvas)
            let tile = RoundedRectangle(cornerRadius: canvas.width * 0.24, style: .continuous)
            context.fill(tile.path(in: rect), with: .color(Color(.secondarySystemBackground)))
            context.stroke(
                tile.path(in: rect),
                with: .color(Color(.separator)),
                lineWidth: max(canvas.width * 0.012, 1))

            let nodes = [
                CGPoint(x: canvas.width * 0.30, y: canvas.height * 0.68),
                CGPoint(x: canvas.width * 0.70, y: canvas.height * 0.68),
                CGPoint(x: canvas.width * 0.50, y: canvas.height * 0.32),
            ]
            var links = Path()
            links.addLines([nodes[0], nodes[1], nodes[2], nodes[0]])
            context.stroke(
                links,
                with: .color(Color(.tertiaryLabel)),
                lineWidth: max(canvas.width * 0.028, 1))
            for node in nodes {
                let dot = CGRect(
                    x: node.x - canvas.width * 0.075,
                    y: node.y - canvas.width * 0.075,
                    width: canvas.width * 0.15,
                    height: canvas.width * 0.15)
                context.fill(Path(ellipseIn: dot), with: .color(.accentColor))
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
