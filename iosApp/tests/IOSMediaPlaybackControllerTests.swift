import AVFoundation
import Combine
import CoreVideo
import UIKit
import XCTest
@testable import app

@MainActor
final class IOSMediaPlaybackControllerTests: XCTestCase {
    func testPlayerStartsOnlyAfterExplicitPlayAction() {
        let mediaURL = URL(fileURLWithPath: "/vault/audio.mp3")
        var engines: [FakeIOSMediaPlayerEngine] = []
        let controller = IOSMediaPlaybackController(url: mediaURL) {
            let engine = FakeIOSMediaPlayerEngine()
            engines.append(engine)
            return engine
        }

        XCTAssertEqual(controller.state, .idle)
        XCTAssertTrue(engines.isEmpty)

        controller.togglePlayback()

        XCTAssertEqual(engines.count, 1)
        XCTAssertEqual(engines[0].mediaURL, mediaURL)
        XCTAssertEqual(engines[0].playCount, 1)
        XCTAssertEqual(controller.state, .playing)
    }

    func testPlaybackCanPauseAndResumeOnTheSameEngine() {
        let engine = FakeIOSMediaPlayerEngine()
        let controller = IOSMediaPlaybackController(url: URL(fileURLWithPath: "/vault/audio.mp3")) {
            engine
        }

        controller.togglePlayback()
        controller.togglePlayback()

        XCTAssertEqual(controller.state, .paused)
        XCTAssertEqual(engine.pauseCount, 1)

        controller.togglePlayback()

        XCTAssertEqual(controller.state, .playing)
        XCTAssertEqual(engine.playCount, 2)
    }

    func testStopReleasesThePlayerAndItsVideoSurface() {
        let engine = FakeIOSMediaPlayerEngine()
        let controller = IOSMediaPlaybackController(url: URL(fileURLWithPath: "/vault/video.mp4")) {
            engine
        }
        let videoSurface = UIView()
        controller.attachVideoSurface(videoSurface)
        controller.togglePlayback()

        controller.stop()

        XCTAssertEqual(engine.stopCount, 1)
        XCTAssertNil(engine.videoSurface)
        XCTAssertNil(engine.delegate)
        XCTAssertEqual(controller.state, .stopped)
    }

    func testEngineFailureIsPublishedForTheEmbed() {
        let engine = FakeIOSMediaPlayerEngine()
        let controller = IOSMediaPlaybackController(url: URL(fileURLWithPath: "/vault/video.mp4")) {
            engine
        }
        controller.togglePlayback()

        engine.send(.failed("Unable to decode media"))

        XCTAssertEqual(controller.state, .failed("Unable to decode media"))
    }

    func testVLCKitPlaysGeneratedLocalAudioAndStops() async throws {
        let mediaURL = try makeSilentWaveFile()
        defer { try? FileManager.default.removeItem(at: mediaURL) }
        let controller = IOSMediaPlaybackController(url: mediaURL)
        defer { controller.stop() }

        let playing = expectation(description: "VLCKit reports audio playback")
        let subscription = controller.$state.sink { state in
            if state == .playing {
                playing.fulfill()
            }
        }
        defer { subscription.cancel() }

        controller.togglePlayback()
        await fulfillment(of: [playing], timeout: 15)
        controller.stop()

        XCTAssertEqual(controller.state, .stopped)
    }

    func testVLCKitPlaysGeneratedLocalVideoOnAttachedSurface() async throws {
        let mediaURL = try await makeVideoFile()
        defer { try? FileManager.default.removeItem(at: mediaURL) }
        let controller = IOSMediaPlaybackController(url: mediaURL)
        defer { controller.stop() }
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 64, height: 64))
        let rootViewController = UIViewController()
        window.rootViewController = rootViewController
        window.makeKeyAndVisible()
        let videoSurface = UIView(frame: window.bounds)
        rootViewController.view.addSubview(videoSurface)
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }
        XCTAssertNotNil(videoSurface.window)
        controller.attachVideoSurface(videoSurface)

        let playing = expectation(description: "VLCKit reports video playback")
        let subscription = controller.$state.sink { state in
            if state == .playing {
                playing.fulfill()
            }
        }
        defer { subscription.cancel() }

        controller.togglePlayback()
        await fulfillment(of: [playing], timeout: 15)
        controller.stop()

        XCTAssertEqual(controller.state, .stopped)
    }

    private func makeSilentWaveFile() throws -> URL {
        let sampleRate: UInt32 = 8_000
        let dataSize = sampleRate * 2 * 5
        var data = Data("RIFF".utf8)
        appendLittleEndian(36 + dataSize, to: &data)
        data.append(contentsOf: "WAVEfmt ".utf8)
        appendLittleEndian(UInt32(16), to: &data)
        appendLittleEndian(UInt16(1), to: &data)
        appendLittleEndian(UInt16(1), to: &data)
        appendLittleEndian(sampleRate, to: &data)
        appendLittleEndian(sampleRate * 2, to: &data)
        appendLittleEndian(UInt16(2), to: &data)
        appendLittleEndian(UInt16(16), to: &data)
        data.append(contentsOf: "data".utf8)
        appendLittleEndian(dataSize, to: &data)
        data.append(contentsOf: repeatElement(0, count: Int(dataSize)))

        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("onyx-media-\(UUID().uuidString).wav")
        try data.write(to: url)
        return url
    }

    private func appendLittleEndian<T: FixedWidthInteger>(_ value: T, to data: inout Data) {
        var littleEndian = value.littleEndian
        withUnsafeBytes(of: &littleEndian) { data.append(contentsOf: $0) }
    }

    private func makeVideoFile() async throws -> URL {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("onyx-media-\(UUID().uuidString).mp4")
        do {
            let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
            let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
                AVVideoCodecKey: AVVideoCodecType.h264,
                AVVideoWidthKey: 64,
                AVVideoHeightKey: 64,
            ])
            input.expectsMediaDataInRealTime = false
            let adaptor = AVAssetWriterInputPixelBufferAdaptor(
                assetWriterInput: input,
                sourcePixelBufferAttributes: [
                    kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                    kCVPixelBufferWidthKey as String: 64,
                    kCVPixelBufferHeightKey as String: 64,
                    kCVPixelBufferCGImageCompatibilityKey as String: true,
                    kCVPixelBufferCGBitmapContextCompatibilityKey as String: true,
                ])
            writer.add(input)
            guard writer.startWriting() else {
                throw writer.error ?? NSError(domain: "IOSMediaPlaybackControllerTests", code: 1)
            }
            writer.startSession(atSourceTime: .zero)
            guard let pool = adaptor.pixelBufferPool else {
                throw NSError(domain: "IOSMediaPlaybackControllerTests", code: 2)
            }

            for frame in 0..<60 {
                while !input.isReadyForMoreMediaData {
                    try await Task.sleep(for: .milliseconds(5))
                }
                var pixelBuffer: CVPixelBuffer?
                guard CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &pixelBuffer) == kCVReturnSuccess,
                      let pixelBuffer,
                      CVPixelBufferLockBaseAddress(pixelBuffer, []) == kCVReturnSuccess,
                      let address = CVPixelBufferGetBaseAddress(pixelBuffer)
                else {
                    throw NSError(domain: "IOSMediaPlaybackControllerTests", code: 3)
                }
                let bytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer)
                address.initializeMemory(as: UInt8.self, repeating: 0x80, count: bytesPerRow * 64)
                CVPixelBufferUnlockBaseAddress(pixelBuffer, [])
                guard adaptor.append(pixelBuffer, withPresentationTime: CMTime(value: Int64(frame), timescale: 30))
                else {
                    throw writer.error ?? NSError(domain: "IOSMediaPlaybackControllerTests", code: 4)
                }
            }

            input.markAsFinished()
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                writer.finishWriting {
                    if writer.status == .completed {
                        continuation.resume()
                    } else {
                        continuation.resume(
                            throwing: writer.error ?? NSError(domain: "IOSMediaPlaybackControllerTests", code: 5))
                    }
                }
            }
            return url
        } catch {
            try? FileManager.default.removeItem(at: url)
            throw error
        }
    }
}

private final class FakeIOSMediaPlayerEngine: IOSMediaPlayerEngine {
    weak var delegate: IOSMediaPlayerEngineDelegate?
    private(set) var mediaURL: URL?
    private(set) var videoSurface: UIView?
    private(set) var playCount = 0
    private(set) var pauseCount = 0
    private(set) var stopCount = 0

    func setMedia(url: URL) {
        mediaURL = url
    }

    func setDrawable(_ view: UIView?) {
        videoSurface = view
    }

    func play() {
        playCount += 1
        send(.playing)
    }

    func pause() {
        pauseCount += 1
        send(.paused)
    }

    func stop() {
        stopCount += 1
    }

    func send(_ state: IOSMediaPlaybackState) {
        delegate?.mediaPlayerEngine(self, didChange: state)
    }
}