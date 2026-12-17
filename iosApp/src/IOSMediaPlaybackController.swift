import Combine
import UIKit
import VLCKit

enum IOSMediaPlaybackState: Equatable {
    case idle
    case opening
    case playing
    case paused
    case stopped
    case failed(String)
}

protocol IOSMediaPlayerEngineDelegate: AnyObject {
    func mediaPlayerEngine(_ engine: IOSMediaPlayerEngine, didChange state: IOSMediaPlaybackState)
}

protocol IOSMediaPlayerEngine: AnyObject {
    var delegate: IOSMediaPlayerEngineDelegate? { get set }

    func setMedia(url: URL)
    func setDrawable(_ view: UIView?)
    func play()
    func pause()
    func stop()
}

final class IOSMediaPlaybackController: ObservableObject, IOSMediaPlayerEngineDelegate {
    @Published private(set) var state: IOSMediaPlaybackState = .idle

    private let url: URL
    private let engineFactory: () -> IOSMediaPlayerEngine
    private var engine: IOSMediaPlayerEngine?
    private weak var videoSurface: UIView?

    init(
        url: URL,
        engineFactory: @escaping () -> IOSMediaPlayerEngine = { VLCKitMediaPlayerEngine() }
    ) {
        self.url = url
        self.engineFactory = engineFactory
    }

    func togglePlayback() {
        switch state {
        case .playing:
            engine?.pause()
        case .opening:
            break
        case .paused:
            engine?.play()
        case .failed, .stopped:
            stop()
            startPlayback()
        case .idle:
            startPlayback()
        }
    }

    func attachVideoSurface(_ view: UIView) {
        videoSurface = view
        engine?.setDrawable(view)
    }

    func detachVideoSurface(_ view: UIView) {
        guard videoSurface === view else { return }
        videoSurface = nil
        engine?.setDrawable(nil)
    }

    func stop() {
        guard let engine else {
            videoSurface = nil
            state = .stopped
            return
        }
        self.engine = nil
        engine.delegate = nil
        engine.stop()
        engine.setDrawable(nil)
        videoSurface = nil
        state = .stopped
    }

    func mediaPlayerEngine(_ engine: IOSMediaPlayerEngine, didChange state: IOSMediaPlaybackState) {
        guard self.engine === engine else { return }
        self.state = state
    }

    private func startPlayback() {
        let engine = engineFactory()
        self.engine = engine
        engine.delegate = self
        state = .opening
        engine.setMedia(url: url)
        engine.setDrawable(videoSurface)
        engine.play()
    }
}

private final class VLCKitMediaPlayerEngine: NSObject, IOSMediaPlayerEngine, VLCMediaPlayerDelegate {
    weak var delegate: IOSMediaPlayerEngineDelegate?

    private let player = VLCMediaPlayer()
    private var media: VLCMedia?

    override init() {
        super.init()
        player.delegate = self
    }

    func setMedia(url: URL) {
        guard let media = VLCMedia(url: url) else {
            delegate?.mediaPlayerEngine(self, didChange: .failed("Unable to open this media file."))
            return
        }
        self.media = media
        player.media = media
    }

    func setDrawable(_ view: UIView?) {
        player.drawable = view
    }

    func play() {
        guard media != nil else { return }
        player.play()
    }

    func pause() {
        player.pause()
    }

    func stop() {
        player.stop()
        player.delegate = nil
        player.media = nil
        player.drawable = nil
        media = nil
    }

    func mediaPlayerStateChanged(_ newState: VLCMediaPlayerState) {
        let state: IOSMediaPlaybackState
        switch newState {
        case .opening:
            state = .opening
        case .playing:
            state = .playing
        case .paused:
            state = .paused
        case .stopped, .stopping:
            state = .stopped
        case .error:
            state = .failed("VLCKit could not play this file.")
        case .nothingSpecial:
            return
        @unknown default:
            state = .failed("VLCKit reported an unknown playback state.")
        }
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            delegate?.mediaPlayerEngine(self, didChange: state)
        }
    }
}