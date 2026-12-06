import KotlinModules
import SwiftUI

struct ComposeView: UIViewControllerRepresentable {
    /// The text the engine session produced, or the message explaining why it produced none.
    let report: String

    func makeUIViewController(context: Context) -> some UIViewController {
        ViewControllerKt.ViewController(report: report)
    }
    func updateUIViewController(_ uiViewController: UIViewControllerType, context: Context) {}
}

struct ContentView: View {
    /// Starts as the state the app is in, so the screen is never blank, and becomes the
    /// engine's answers as soon as the in-process session replied.
    @State private var report = "Opening the bundled vault…"

    var body: some View {
        ComposeView(report: report)
            // A new report needs a new Compose view controller: the text is the only input.
            .id(report)
            .ignoresSafeArea()
            .task {
                report = EngineProbe.run()
            }
    }
}

@main
struct iosApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
