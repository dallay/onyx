import Foundation
import SwiftUI

/// The one route into the app that is not the UI: it opens a note's graph on launch.
///
/// This is a developer entry point, in the same spirit as `desktopApp/src/GraphBenchmark.kt`: nothing
/// in the app reaches it — no menu item, no button, no flag in the model — and it does nothing unless
/// the process is started with `--graph-screen`. It exists because the environment the graph's
/// screenshots are taken in has no way to inject touches (no Simulator app to click in, no touch
/// automation tool installed), so the only honest way to capture the drawing is to ask for it before
/// the first frame.
///
/// It takes the same path a person does — select the note, then switch the pane to its graph — so the
/// picture it produces is the picture the switch produces, not a special case in the renderer.
///
/// **Debug only.** The trigger is inside `#if DEBUG`, so a release build compiles none of it: the
/// arguments are not read, nothing is selected and no screen is opened from a launch argument. The
/// `DEBUG` condition is what the app target's Debug configuration sets
/// (`SWIFT_ACTIVE_COMPILATION_CONDITIONS = "DEBUG $(inherited)"` in `iosApp/module.xcodeproj`), so the
/// screenshots this route takes are still reproducible from a Debug build while a Release build has
/// no developer entry point at all.
enum GraphScreenshotRoute {
#if DEBUG
    /// The argument that asks for the graph on start.
    static let graphArgument = "--graph-screen"

    /// The argument that asks for the note itself on start, so the pane it was switched from can be
    /// captured too: it is the check that the graph's arrival changed nothing about the document.
    static let noteArgument = "--note-screen"

    /// Whether this launch asked for a note to be opened on start.
    static var isAsked: Bool {
        let arguments = ProcessInfo.processInfo.arguments
        return arguments.contains(graphArgument) || arguments.contains(noteArgument)
    }

    /// Pushes the first note, and switches the pane to its graph when the graph was asked for.
    @MainActor
    static func show(in model: OnyxModel, path: Binding<[NoteSummary]>) async {
        guard isAsked, let note = model.notes.first else { return }
        path.wrappedValue = [note]
        guard ProcessInfo.processInfo.arguments.contains(graphArgument) else { return }
        await model.showGraph()
    }
#else
    /// In a release build the route is not compiled in: a launch argument cannot open a screen.
    @MainActor
    static func show(in model: OnyxModel, path: Binding<[NoteSummary]>) async {}
#endif
}
