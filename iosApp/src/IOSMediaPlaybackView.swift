import SwiftUI
import UIKit

struct IOSMediaPlaybackView: View {
    let url: URL
    let isVideo: Bool

    @StateObject private var controller: IOSMediaPlaybackController

    init(url: URL, isVideo: Bool) {
        self.url = url
        self.isVideo = isVideo
        _controller = StateObject(wrappedValue: IOSMediaPlaybackController(url: url))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if isVideo {
                IOSMediaVideoSurface(controller: controller)
                    .frame(maxWidth: .infinity)
                    .aspectRatio(16 / 9, contentMode: .fit)
                    .background(Color.black)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
            }
            HStack(spacing: 8) {
                Button(action: controller.togglePlayback) {
                    Label(
                        controller.state == .playing ? "Pause" : "Play",
                        systemImage: controller.state == .playing ? "pause.fill" : "play.fill")
                }
                .buttonStyle(.bordered)
                .disabled(controller.state == .opening)

                Text(url.lastPathComponent)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            if case let .failed(message) = controller.state {
                Label(message, systemImage: "exclamationmark.triangle")
                    .font(.caption)
                    .foregroundStyle(.red)
            }
        }
        .onDisappear(perform: controller.stop)
    }
}

private struct IOSMediaVideoSurface: UIViewRepresentable {
    @ObservedObject var controller: IOSMediaPlaybackController

    final class Coordinator {
        weak var controller: IOSMediaPlaybackController?

        init(controller: IOSMediaPlaybackController) {
            self.controller = controller
        }
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(controller: controller)
    }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .black
        controller.attachVideoSurface(view)
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        controller.attachVideoSurface(uiView)
    }

    static func dismantleUIView(_ uiView: UIView, coordinator: Coordinator) {
        coordinator.controller?.detachVideoSurface(uiView)
    }
}