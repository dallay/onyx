import SwiftUI

/// The whole app: SwiftUI owns the window, the shared Kotlin layer owns every query.
///
/// There is no Compose view controller any more: `RootView` is the screen, `OnyxModel` is its
/// state, and `VaultEngine` runs the shared client off the main thread.
@main
struct OnyxApp: App {
    @StateObject private var model = OnyxModel()

    var body: some Scene {
        WindowGroup {
            RootView(model: model)
        }
    }
}
