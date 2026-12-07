import Foundation
import KotlinModules
import SwiftUI

/// The one route into the app that is not the UI: it opens a vault — and a note's graph or its
/// document — on launch.
///
/// This is a developer entry point, in the same spirit as `desktopApp/src/GraphBenchmark.kt`: nothing
/// in the app reaches it — no menu item, no button, no flag in the model — and it does nothing unless
/// the process is started with one of the arguments below. It exists because the environment the
/// screenshots in `design/` are taken in has no way to inject touches (no Simulator app to click in,
/// no touch automation tool installed), so the only honest way to capture a screen is to ask for it
/// before the first frame.
///
/// It takes the same path a person does — tap a recent vault, then a note, then the pane's switch —
/// so the pictures it produces are the pictures those taps produce, not a special case in a renderer.
///
/// **Debug only.** The trigger is inside `#if DEBUG`, so a release build compiles none of it: the
/// arguments are not read, nothing is opened and no screen is shown from a launch argument. The
/// `DEBUG` condition is what the app target's Debug configuration sets
/// (`SWIFT_ACTIVE_COMPILATION_CONDITIONS = "DEBUG $(inherited)"` in `iosApp/module.xcodeproj`), so a
/// Debug build reproduces every screenshot while a Release build has no developer entry point at all.
enum GraphScreenshotRoute {
#if DEBUG
    /// The argument that asks for the graph of the first note on start.
    static let graphArgument = "--graph-screen"

    /// The argument that asks for the note itself on start, so the pane it was switched from can be
    /// captured too: it is the check that the graph's arrival changed nothing about the document.
    static let noteArgument = "--note-screen"

    /// The argument that asks for the vault's notes list and nothing else, which is the picture the
    /// launcher's own `Open the Onyx vault` produces after tapping it.
    static let vaultArgument = "--vault-screen"

    /// Whether this launch asked for any screen other than the launcher.
    static var isAsked: Bool {
        let arguments = ProcessInfo.processInfo.arguments
        return arguments.contains(graphArgument)
            || arguments.contains(noteArgument)
            || arguments.contains(vaultArgument)
    }

    /// Opens the vault the app ships, then the note the argument asked for.
    @MainActor
    static func show(in model: OnyxModel, path: Binding<[NoteSummary]>) async {
        guard isAsked else { return }
        let arguments = ProcessInfo.processInfo.arguments
        // A screen of a vault needs a vault: a recent one is opened exactly as a tap opens it, and
        // a fresh install has none yet, so the seeded vault is opened the way the panel's button
        // opens it.
        if !model.isOpen, let recent = model.recents.first {
            await model.openVault(at: recent.path)
        }
        if !model.isOpen { await model.openBundledVault() }
        guard model.isOpen, let note = model.notes.first else { return }
        guard !arguments.contains(vaultArgument) else { return }
        path.wrappedValue = [note]
        guard arguments.contains(graphArgument) else { return }
        // Reading the note first is what the pushed note screen does, and the graph is a view of the
        // note that is already open — so the switch has something to centre on.
        await model.select(note)
        await model.showGraph()
    }
#else
    /// In a release build the route is not compiled in: a launch argument cannot open a screen.
    @MainActor
    static func show(in model: OnyxModel, path: Binding<[NoteSummary]>) async {}
#endif
}
