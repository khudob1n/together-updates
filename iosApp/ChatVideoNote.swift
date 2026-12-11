import AVFoundation
import TogetherKit
import UIKit

final class TogetherVideoNoteRecorder: NSObject, AVCaptureFileOutputRecordingDelegate {
    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "together.video-note")
    private let output = AVCaptureMovieFileOutput()
    private let source = FileManager.default.temporaryDirectory
        .appendingPathComponent("together-camera-\(UUID().uuidString).mov")
    private let seconds: Int
    private let limit: Int
    private var started: ((String?) -> Void)?
    private var finished: ((ChatPickedFile?, String?) -> Void)?
    private var finalized = false
    private var valid = false
    private var discarded = false
    private var exporter: AVAssetExportSession?

    init(seconds: Int, limit: Int) {
        self.seconds = seconds
        self.limit = limit
    }

    func start(_ result: @escaping (String?) -> Void) {
        queue.async {
            guard
                let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front)
                    ?? AVCaptureDevice.default(for: .video),
                let microphone = AVCaptureDevice.default(for: .audio),
                let videoInput = try? AVCaptureDeviceInput(device: camera),
                let audioInput = try? AVCaptureDeviceInput(device: microphone)
            else {
                DispatchQueue.main.async { result("на устройстве нет камеры или микрофона") }
                return
            }

            self.session.beginConfiguration()
            if self.session.canSetSessionPreset(.vga640x480) { self.session.sessionPreset = .vga640x480 }
            guard self.session.canAddInput(videoInput) else {
                self.session.commitConfiguration()
                DispatchQueue.main.async { result("не удалось открыть камеру") }
                return
            }
            self.session.addInput(videoInput)
            guard self.session.canAddInput(audioInput), self.session.canAddOutput(self.output) else {
                self.session.commitConfiguration()
                DispatchQueue.main.async { result("не удалось включить видео со звуком") }
                return
            }
            self.session.addInput(audioInput)
            self.session.addOutput(self.output)
            self.session.commitConfiguration()
            self.output.maxRecordedDuration = CMTime(seconds: Double(self.seconds), preferredTimescale: 600)
            self.output.maxRecordedFileSize = Int64(self.limit) - 128 * 1024
            if let connection = self.output.connection(with: .video) {
                if connection.isVideoOrientationSupported { connection.videoOrientation = .portrait }
                if connection.isVideoMirroringSupported {
                    connection.automaticallyAdjustsVideoMirroring = false
                    connection.isVideoMirrored = camera.position == .front
                }
                if self.output.availableVideoCodecTypes.contains(.h264) {
                    self.output.setOutputSettings([AVVideoCodecKey: AVVideoCodecType.h264], for: connection)
                }
            }

            self.session.startRunning()
            guard self.session.isRunning else {
                DispatchQueue.main.async { result("не удалось запустить камеру") }
                return
            }
            self.started = result
            self.output.startRecording(to: self.source, recordingDelegate: self)
        }
    }

    func finish(_ result: @escaping (ChatPickedFile?, String?) -> Void) {
        queue.async {
            self.finished = result
            if self.finalized { self.complete() }
            else if self.output.isRecording { self.output.stopRecording() }
        }
    }

    func cancel() {
        queue.async {
            self.discarded = true
            self.exporter?.cancelExport()
            if self.output.isRecording { self.output.stopRecording() }
            else if self.session.isRunning { self.session.stopRunning() }
            if self.finalized { self.complete() }
        }
    }

    func fileOutput(_ output: AVCaptureFileOutput, didStartRecordingTo fileURL: URL, from connections: [AVCaptureConnection]) {
        queue.async { self.deliverStart(self.discarded ? "запись отменена" : nil) }
    }

    func fileOutput(
        _ output: AVCaptureFileOutput, didFinishRecordingTo outputFileURL: URL,
        from connections: [AVCaptureConnection], error: Error?
    ) {
        queue.async {
            self.finalized = true
            self.valid = error == nil ||
                (error as NSError?)?.userInfo[AVErrorRecordingSuccessfullyFinishedKey] as? Bool == true
            if self.session.isRunning { self.session.stopRunning() }
            self.deliverStart("не удалось запустить запись видео")
            self.complete()
        }
    }

    private func deliverStart(_ error: String?) {
        guard let callback = started else { return }
        started = nil
        DispatchQueue.main.async { callback(error) }
    }

    private func complete() {
        if discarded {
            try? FileManager.default.removeItem(at: source)
            deliver(nil, "запись отменена")
            return
        }
        guard finished != nil, exporter == nil else { return }
        guard valid,
              let export = AVAssetExportSession(url: source) else {
            try? FileManager.default.removeItem(at: source)
            deliver(nil, "не удалось сохранить видеозапись")
            return
        }
        let target = FileManager.default.temporaryDirectory
            .appendingPathComponent("together-note-\(UUID().uuidString).mp4")
        export.outputURL = target
        export.outputFileType = .mp4
        export.shouldOptimizeForNetworkUse = true
        exporter = export
        export.exportAsynchronously {
            self.queue.async {
                try? FileManager.default.removeItem(at: self.source)
                let size = (try? target.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
                guard !self.discarded, export.status == .completed, size > 0, size <= self.limit else {
                    try? FileManager.default.removeItem(at: target)
                    self.deliver(nil, size > self.limit ? "максимальный размер файла — 20 МБ" : "не удалось сохранить видео")
                    return
                }
                self.deliver(ChatPickedFile(path: target.path, name: "видеокружок.mp4", mime: "video/mp4"), nil)
            }
        }
    }

    private func deliver(_ file: ChatPickedFile?, _ error: String?) {
        guard let callback = finished else {
            if let file { try? FileManager.default.removeItem(atPath: file.path) }
            return
        }
        finished = nil
        DispatchQueue.main.async { callback(file, error) }
    }
}

private extension AVAssetExportSession {
    convenience init?(url: URL) {
        self.init(asset: AVURLAsset(url: url), presetName: AVAssetExportPresetPassthrough)
        if !supportedFileTypes.contains(.mp4) { return nil }
    }
}

final class VideoNoteCameraView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
    var cameraLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }

    init() {
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        clipsToBounds = true
        cameraLayer.videoGravity = .resizeAspectFill
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        layer.cornerRadius = min(bounds.width, bounds.height) / 2
        if let connection = cameraLayer.connection, connection.isVideoOrientationSupported {
            connection.videoOrientation = .portrait
        }
    }
}

final class VideoNotePlaybackView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    private var player: AVPlayer?
    private var observers: [NSObjectProtocol] = []

    init(path: String, finished: @escaping (String?) -> Void) {
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        clipsToBounds = true
        let player = AVPlayer(url: URL(fileURLWithPath: path))
        self.player = player
        let videoLayer = layer as! AVPlayerLayer
        videoLayer.player = player
        videoLayer.videoGravity = .resizeAspectFill
        let item = player.currentItem
        observers.append(NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { _ in finished(nil) })
        observers.append(NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main
        ) { _ in finished("не удалось воспроизвести видео") })
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        player.play()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        layer.cornerRadius = min(bounds.width, bounds.height) / 2
    }

    func stop() {
        player?.pause()
        player = nil
        (layer as? AVPlayerLayer)?.player = nil
        observers.forEach(NotificationCenter.default.removeObserver)
        observers.removeAll()
    }

    deinit { observers.forEach(NotificationCenter.default.removeObserver) }
}
