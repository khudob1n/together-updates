import AVFoundation
import CoreImage
import TogetherKit
import UIKit

private struct NoteCircle {
    let x: CGFloat
    let y: CGFloat
    let radius: CGFloat

    func rect(in bounds: CGRect, flipped: Bool) -> CGRect {
        let r = min(bounds.width, bounds.height) * radius
        let centerX = bounds.minX + x * bounds.width
        let centerY = bounds.minY + (flipped ? 1 - y : y) * bounds.height
        return CGRect(x: centerX - r, y: centerY - r, width: r * 2, height: r * 2)
    }
}

private let mainNoteCircle = NoteCircle(x: 0.405, y: 0.607, radius: 0.39)
private let secondaryNoteCircle = NoteCircle(x: 0.73, y: 0.273, radius: 0.258)

private let noteSquirclePoints: [CGPoint] = (0..<128).map { index in
    let angle = 2 * CGFloat.pi * CGFloat(index) / 128
    let x = cos(angle)
    let y = sin(angle)
    return CGPoint(x: x < 0 ? -sqrt(abs(x)) : sqrt(x), y: y < 0 ? -sqrt(abs(y)) : sqrt(y))
}

private func singleNoteMask(in bounds: CGRect) -> CGPath {
    let path = CGMutablePath()
    let points = noteSquirclePoints.map { point in
        CGPoint(x: bounds.midX + point.x * bounds.width / 2, y: bounds.midY + point.y * bounds.height / 2)
    }
    path.addLines(between: points)
    path.closeSubpath()
    return path
}

private func dualNoteMask(in bounds: CGRect, legacy: Bool = false) -> CGPath {
    let path = CGMutablePath()
    for circle in [mainNoteCircle, secondaryNoteCircle] {
        let rect = circle.rect(in: bounds, flipped: false)
        if legacy { path.addEllipse(in: rect) }
        else { path.addPath(singleNoteMask(in: rect)) }
    }
    return path
}

private func noteAspectFill(_ image: CIImage, into rect: CGRect) -> CIImage {
    let scale = max(rect.width / image.extent.width, rect.height / image.extent.height)
    let scaled = image.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
    return scaled.transformed(by: CGAffineTransform(
        translationX: rect.midX - scaled.extent.midX, y: rect.midY - scaled.extent.midY
    )).cropped(to: rect)
}

private struct DualNoteFrame {
    private let canvas: CGRect
    private let mainRect: CGRect
    private let secondaryRect: CGRect
    private let mainMask: CIImage
    private let secondaryMask: CIImage
    private let background: CIImage

    init(canvas: CGRect) {
        self.canvas = canvas
        mainRect = mainNoteCircle.rect(in: canvas, flipped: true)
        secondaryRect = secondaryNoteCircle.rect(in: canvas, flipped: true)
        mainMask = Self.squircleMask(mainRect, canvas: canvas)
        secondaryMask = Self.squircleMask(secondaryRect, canvas: canvas)
        background = CIImage(color: .black).cropped(to: canvas)
    }

    func render(primary: CIImage, secondary: CIImage?) -> CIImage {
        let main = blend(noteAspectFill(primary, into: mainRect), mask: mainMask, over: background)
        var inset = noteAspectFill(secondary ?? primary, into: secondaryRect)
        if secondary == nil {
            inset = inset.clampedToExtent()
                .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 56])
                .cropped(to: secondaryRect)
        }
        return blend(inset, mask: secondaryMask, over: main)
    }

    private static func squircleMask(_ rect: CGRect, canvas: CGRect) -> CIImage {
        let fallback = CIImage(color: .white).cropped(to: rect)
        guard let context = CGContext(data: nil, width: Int(canvas.width), height: Int(canvas.height),
                                      bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceGray(),
                                      bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return fallback }
        context.setFillColor(gray: 0, alpha: 1)
        context.fill(canvas)
        context.setFillColor(gray: 1, alpha: 1)
        context.addPath(singleNoteMask(in: rect))
        context.fillPath()
        return context.makeImage().map { CIImage(cgImage: $0) } ?? fallback
    }

    private func blend(_ image: CIImage, mask: CIImage, over base: CIImage) -> CIImage {
        image.applyingFilter("CIBlendWithMask", parameters: [
            kCIInputBackgroundImageKey: base,
            kCIInputMaskImageKey: mask,
        ]).cropped(to: canvas)
    }
}

final class TogetherVideoNoteRecorder: NSObject,
    AVCaptureVideoDataOutputSampleBufferDelegate, AVCaptureAudioDataOutputSampleBufferDelegate {
    static func camera(back: Bool) -> AVCaptureDevice? {
        let discovery = AVCaptureDevice.DiscoverySession(
            deviceTypes: [.builtInWideAngleCamera, .builtInTrueDepthCamera],
            mediaType: .video, position: back ? .back : .front
        )
        return discovery.devices.first { $0.deviceType == .builtInWideAngleCamera } ?? discovery.devices.first
    }

    static var supportsDual: Bool {
        guard AVCaptureMultiCamSession.isMultiCamSupported,
              let front = camera(back: false), let back = camera(back: true),
              dualFormat(for: front) != nil, dualFormat(for: back) != nil else { return false }
        let discovery = AVCaptureDevice.DiscoverySession(
            deviceTypes: [.builtInWideAngleCamera, .builtInTrueDepthCamera], mediaType: .video, position: .unspecified
        )
        return discovery.supportedMultiCamDeviceSets.contains { $0.contains(front) && $0.contains(back) }
    }

    var preview: ((UIImage) -> Void)?
    private let queue = DispatchQueue(label: "together.video-note")
    private let context = CIContext(options: [.cacheIntermediates: false])
    private let session: AVCaptureSession
    private var primaryOutput = AVCaptureVideoDataOutput()
    private var secondaryOutput = AVCaptureVideoDataOutput()
    private let audioOutput = AVCaptureAudioDataOutput()
    private let audioMeterLock = NSLock()
    private var audioLevel: Float = 0
    var recordingLevel: Float {
        audioMeterLock.lock()
        defer { audioMeterLock.unlock() }
        return audioLevel
    }
    private let destination = FileManager.default.temporaryDirectory
        .appendingPathComponent("together-note-\(UUID().uuidString).mp4")
    private var exportDestination: URL { destination.deletingPathExtension().appendingPathExtension("blurred.mp4") }
    private var pendingExport: AVAssetExportSession?
    private let seconds: Int
    private let limit: Int
    private var dual: Bool
    private var back: Bool
    private var primaryInput: AVCaptureDeviceInput?
    private var secondaryInput: AVCaptureDeviceInput?
    private var secondaryFrame: CIImage?
    private var zoom: CGFloat = 1
    private var writer: AVAssetWriter?
    private var videoInput: AVAssetWriterInput?
    private var audioInput: AVAssetWriterInput?
    private var pixels: AVAssetWriterInputPixelBufferAdaptor?
    private var firstFrame: CMTime?
    private var lastVideoFrame: CMTime?
    private var frameCount = 0
    private var started: ((String?) -> Void)?
    private var finishing = false
    private var cancelled = false
    private var usedDual = false
    private var leadingSingleDuration: CMTime?
    private let canvas = CGRect(x: 0, y: 0, width: 480, height: 480)
    private lazy var dualFrame = DualNoteFrame(canvas: canvas)

    init(seconds: Int, limit: Int, back: Bool, dual: Bool) {
        self.seconds = seconds
        self.limit = limit
        self.back = back
        self.dual = dual
        session = Self.supportsDual ? AVCaptureMultiCamSession() : AVCaptureSession()
    }

    func start(_ result: @escaping (String?) -> Void) {
        queue.async {
            self.started = result
            do {
                try self.configure()
                try self.prepareWriter()
                self.session.startRunning()
                guard self.session.isRunning else { throw Failure.setup }
                self.queue.asyncAfter(deadline: .now() + 5) { [weak self] in
                    guard let self, self.started != nil else { return }
                    self.deliverStart(self.dual ? "не удалось запустить обе камеры" : "не удалось запустить камеру")
                    self.cleanUp()
                }
            } catch {
                self.deliverStart(self.dual ? "не удалось запустить обе камеры. Выбери одну камеру" :
                    "не удалось начать видеозапись")
                self.cleanUp()
            }
        }
    }

    private func configure() throws {
        if dual && !(session is AVCaptureMultiCamSession) { throw Failure.setup }
        guard let camera = Self.camera(back: back) ?? (dual ? nil : Self.camera(back: !back)),
              let microphone = AVCaptureDevice.default(for: .audio) else { throw Failure.setup }
        back = camera.position == .back
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        if !(session is AVCaptureMultiCamSession), session.canSetSessionPreset(.vga640x480) {
            session.sessionPreset = .vga640x480
        }
        try addVideoOutput(primaryOutput)
        primaryInput = try connect(camera, to: primaryOutput)

        if dual { try addSecondaryCamera() }

        let microphoneInput = try AVCaptureDeviceInput(device: microphone)
        guard session.canAddInput(microphoneInput), session.canAddOutput(audioOutput) else { throw Failure.setup }
        session.addInputWithNoConnections(microphoneInput)
        session.addOutputWithNoConnections(audioOutput)
        guard let audioPort = microphoneInput.ports.first(where: { $0.mediaType == .audio }) else { throw Failure.setup }
        let audioConnection = AVCaptureConnection(inputPorts: [audioPort], output: audioOutput)
        guard session.canAddConnection(audioConnection) else { throw Failure.setup }
        session.addConnection(audioConnection)
        audioOutput.setSampleBufferDelegate(self, queue: queue)
    }

    private func addVideoOutput(_ output: AVCaptureVideoDataOutput) throws {
        guard session.canAddOutput(output) else { throw Failure.setup }
        output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        output.alwaysDiscardsLateVideoFrames = true
        session.addOutputWithNoConnections(output)
        output.setSampleBufferDelegate(self, queue: queue)
    }

    private func connect(_ device: AVCaptureDevice, to output: AVCaptureVideoDataOutput) throws -> AVCaptureDeviceInput {
        if session is AVCaptureMultiCamSession { try configureDualFormat(device) }
        let input = try AVCaptureDeviceInput(device: device)
        try attach(input, to: output)
        applyZoom(to: device)
        return input
    }

    private func attach(_ input: AVCaptureDeviceInput, to output: AVCaptureVideoDataOutput) throws {
        guard session.canAddInput(input),
              let port = input.ports.first(where: { $0.mediaType == .video }) else { throw Failure.setup }
        session.addInputWithNoConnections(input)
        let connection = AVCaptureConnection(inputPorts: [port], output: output)
        guard session.canAddConnection(connection) else {
            session.removeInput(input)
            throw Failure.setup
        }
        session.addConnection(connection)
        if connection.isVideoOrientationSupported { connection.videoOrientation = .portrait }
        if connection.isVideoMirroringSupported {
            connection.automaticallyAdjustsVideoMirroring = false
            connection.isVideoMirrored = input.device.position == .front
        }
    }

    private static func dualFormat(for device: AVCaptureDevice) -> AVCaptureDevice.Format? {
        device.formats.filter { format in
            let size = CMVideoFormatDescriptionGetDimensions(format.formatDescription)
            return format.isMultiCamSupported && size.width <= 1280 && size.height <= 720 &&
                format.videoSupportedFrameRateRanges.contains { $0.minFrameRate <= 24 && $0.maxFrameRate >= 24 }
        }.min(by: { formatScore($0) < formatScore($1) })
    }

    private func configureDualFormat(_ device: AVCaptureDevice) throws {
        guard let format = Self.dualFormat(for: device) else { throw Failure.setup }
        try device.lockForConfiguration()
        defer { device.unlockForConfiguration() }
        device.activeFormat = format
        let frameDuration = CMTime(value: 1, timescale: 24)
        device.activeVideoMinFrameDuration = frameDuration
        device.activeVideoMaxFrameDuration = frameDuration
    }

    private static func formatScore(_ format: AVCaptureDevice.Format) -> Int32 {
        let size = CMVideoFormatDescriptionGetDimensions(format.formatDescription)
        return abs(size.width - 640) + abs(size.height - 480)
    }

    private func addSecondaryCamera() throws {
        guard let secondary = Self.camera(back: !back) else { throw Failure.setup }
        try addVideoOutput(secondaryOutput)
        do {
            secondaryInput = try connect(secondary, to: secondaryOutput)
        } catch {
            session.removeOutput(secondaryOutput)
            throw error
        }
    }

    func setDual(_ enabled: Bool, _ result: @escaping (String?) -> Void) {
        queue.async {
            guard self.session is AVCaptureMultiCamSession, !self.finishing, !self.cancelled else {
                DispatchQueue.main.async { result("запись с двух камер сейчас недоступна") }
                return
            }
            if self.dual == enabled {
                DispatchQueue.main.async { result(nil) }
                return
            }
            self.session.beginConfiguration()
            let message: String?
            do {
                if enabled {
                    try self.addSecondaryCamera()
                } else if let secondary = self.secondaryInput {
                    if secondary.device.hasTorch { try? self.updateTorch(false) }
                    self.session.removeInput(secondary)
                    self.session.removeOutput(self.secondaryOutput)
                    self.secondaryInput = nil
                    self.secondaryFrame = nil
                }
                self.dual = enabled
                message = nil
            } catch {
                message = "не удалось запустить вторую камеру"
            }
            self.session.commitConfiguration()
            DispatchQueue.main.async { result(message) }
        }
    }

    func switchCamera(_ result: @escaping (String?) -> Void) {
        queue.async {
            guard !self.finishing, !self.cancelled, let previous = self.primaryInput else {
                DispatchQueue.main.async { result("вторая камера недоступна") }
                return
            }
            if self.dual, let secondary = self.secondaryInput {
                try? self.updateTorch(false)
                self.primaryInput = secondary
                self.secondaryInput = previous
                let oldPrimary = self.primaryOutput
                self.primaryOutput = self.secondaryOutput
                self.secondaryOutput = oldPrimary
                self.secondaryFrame = nil
                self.back.toggle()
                DispatchQueue.main.async { result(nil) }
                return
            }
            guard let camera = Self.camera(back: !self.back) else {
                DispatchQueue.main.async { result("вторая камера недоступна") }
                return
            }
            let torchWasOn = previous.device.hasTorch && previous.device.torchMode == .on
            try? self.updateTorch(false)
            self.session.beginConfiguration()
            self.session.removeInput(previous)
            let message: String?
            do {
                self.primaryInput = try self.connect(camera, to: self.primaryOutput)
                self.back.toggle()
                message = nil
            } catch {
                try? self.attach(previous, to: self.primaryOutput)
                message = "не удалось переключить камеру"
            }
            self.session.commitConfiguration()
            if message != nil && torchWasOn { try? self.updateTorch(true) }
            DispatchQueue.main.async { result(message) }
        }
    }

    func setTorch(_ enabled: Bool, _ result: @escaping (String?) -> Void) {
        queue.async {
            let message: String?
            do {
                guard !self.finishing, !self.cancelled else { throw Failure.setup }
                try self.updateTorch(enabled)
                message = nil
            } catch {
                message = "вспышка сейчас недоступна"
            }
            DispatchQueue.main.async { result(message) }
        }
    }

    func setZoom(_ ratio: Float) {
        queue.async {
            guard !self.finishing, !self.cancelled else { return }
            self.zoom = CGFloat(ratio)
            for input in [self.primaryInput, self.secondaryInput].compactMap({ $0 }) {
                self.applyZoom(to: input.device)
            }
        }
    }

    private func applyZoom(to device: AVCaptureDevice) {
        guard (try? device.lockForConfiguration()) != nil else { return }
        defer { device.unlockForConfiguration() }
        device.videoZoomFactor = min(device.maxAvailableVideoZoomFactor, max(device.minAvailableVideoZoomFactor, zoom))
    }

    private func updateTorch(_ enabled: Bool) throws {
        guard let device = [primaryInput, secondaryInput].compactMap({ $0?.device }).first(where: { $0.hasTorch }) else {
            if enabled { throw Failure.setup }
            return
        }
        let mode: AVCaptureDevice.TorchMode = enabled ? .on : .off
        if device.torchMode == mode { return }
        guard device.isTorchModeSupported(mode), !enabled || device.isTorchAvailable else { throw Failure.setup }
        try device.lockForConfiguration()
        defer { device.unlockForConfiguration() }
        device.torchMode = mode
    }

    private func prepareWriter() throws {
        let writer = try AVAssetWriter(outputURL: destination, fileType: .mp4)
        writer.shouldOptimizeForNetworkUse = true
        let video = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: Int(canvas.width), AVVideoHeightKey: Int(canvas.height),
            AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: 1_750_000],
        ])
        let audio = AVAssetWriterInput(mediaType: .audio, outputSettings: [
            AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44_100,
            AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 64_000,
        ])
        video.expectsMediaDataInRealTime = true
        audio.expectsMediaDataInRealTime = true
        guard writer.canAdd(video), writer.canAdd(audio) else { throw Failure.setup }
        writer.add(video)
        writer.add(audio)
        pixels = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: video, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: Int(canvas.width),
            kCVPixelBufferHeightKey as String: Int(canvas.height),
            kCVPixelBufferIOSurfacePropertiesKey as String: [:],
        ])
        self.writer = writer
        videoInput = video
        audioInput = audio
        guard writer.startWriting() else { throw Failure.setup }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sample: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard !finishing, !cancelled, let writer, writer.status == .writing else { return }
        let time = CMSampleBufferGetPresentationTimeStamp(sample)
        if let firstFrame, CMTimeGetSeconds(time - firstFrame) >= Double(seconds) { return }
        if output === audioOutput {
            if let channel = connection.audioChannels.first {
                let level = pow(10, channel.averagePowerLevel / 20)
                audioMeterLock.lock()
                audioLevel = level.isFinite ? level : 0
                audioMeterLock.unlock()
            }
            if let firstFrame, time >= firstFrame, let audioInput, audioInput.isReadyForMoreMediaData {
                audioInput.append(sample)
            }
            return
        }
        guard let surface = CMSampleBufferGetImageBuffer(sample) else { return }
        let frame = CIImage(cvPixelBuffer: surface)
        if output === secondaryOutput {
            if dual { secondaryFrame = frame }
            return
        }
        guard let pixels, let videoInput else { return }
        if let lastVideoFrame, time <= lastVideoFrame { return }
        if firstFrame == nil {
            writer.startSession(atSourceTime: time)
            firstFrame = time
        }
        guard videoInput.isReadyForMoreMediaData, let pool = pixels.pixelBufferPool else { return }
        var rendered: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &rendered) == kCVReturnSuccess,
              let rendered else { return }
        let full = noteAspectFill(frame, into: canvas)
        let image = dual || usedDual ? dualFrame.render(primary: frame, secondary: dual ? secondaryFrame : nil) : full
        context.render(image, to: rendered, bounds: canvas, colorSpace: CGColorSpaceCreateDeviceRGB())
        guard pixels.append(rendered, withPresentationTime: time) else { return }
        if dual && !usedDual {
            if lastVideoFrame != nil, let firstFrame {
                leadingSingleDuration = time - firstFrame
            }
            usedDual = true
        }
        lastVideoFrame = time
        deliverStart(nil)
        frameCount += 1
        let previewFrame = dual ? CIImage(cvPixelBuffer: rendered) : full
        if frameCount % 2 == 1, let cgImage = context.createCGImage(previewFrame, from: canvas) {
            let frame = UIImage(cgImage: cgImage)
            DispatchQueue.main.async { [weak self] in self?.preview?(frame) }
        }
    }

    func finish(_ result: @escaping (ChatPickedFile?, String?) -> Void) {
        queue.async {
            guard !self.finishing, !self.cancelled, let writer = self.writer, writer.status == .writing,
                  self.frameCount > 0 else {
                self.cleanUp()
                DispatchQueue.main.async { result(nil, "не удалось сохранить видеозапись") }
                return
            }
            self.finishing = true
            try? self.updateTorch(false)
            self.session.stopRunning()
            self.videoInput?.markAsFinished()
            self.audioInput?.markAsFinished()
            writer.finishWriting {
                self.queue.async {
                    let size = (try? self.destination.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
                    guard !self.cancelled, writer.status == .completed, size > 0, size <= self.limit else {
                        self.cleanUp()
                        DispatchQueue.main.async {
                            result(nil, size > self.limit ? "максимальный размер файла — 20 МБ" :
                                "не удалось сохранить видеозапись")
                        }
                        return
                    }
                    if let duration = self.leadingSingleDuration {
                        self.exportLeadingBlur(upTo: duration, result: result)
                    } else {
                        self.deliverRecording(self.destination, result: result)
                    }
                }
            }
        }
    }

    private func exportLeadingBlur(upTo duration: CMTime, result: @escaping (ChatPickedFile?, String?) -> Void) {
        let asset = AVURLAsset(url: destination)
        guard let exporter = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetMediumQuality) else {
            deliverRecording(destination, result: result)
            return
        }
        let layout = dualFrame
        exporter.videoComposition = AVVideoComposition(asset: asset) { request in
            let frame = request.sourceImage
            let image = request.compositionTime < duration ? layout.render(primary: frame, secondary: nil) : frame
            request.finish(with: image, context: nil)
        }
        let output = exportDestination
        exporter.outputURL = output
        exporter.outputFileType = .mp4
        exporter.fileLengthLimit = Int64(limit)
        exporter.shouldOptimizeForNetworkUse = true
        pendingExport = exporter
        exporter.exportAsynchronously {
            self.queue.async {
                self.pendingExport = nil
                guard !self.cancelled else {
                    try? FileManager.default.removeItem(at: output)
                    DispatchQueue.main.async { result(nil, "запись отменена") }
                    return
                }
                let size = (try? output.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
                if exporter.status == .completed && size > 0 && size <= self.limit {
                    try? FileManager.default.removeItem(at: self.destination)
                    self.deliverRecording(output, result: result)
                } else {
                    try? FileManager.default.removeItem(at: output)
                    self.deliverRecording(self.destination, result: result)
                }
            }
        }
    }

    private func deliverRecording(_ url: URL, result: @escaping (ChatPickedFile?, String?) -> Void) {
        let name = usedDual ? "видеокружок-две-камеры-сквиркл.mp4" : "видеокружок.mp4"
        let file = ChatPickedFile(path: url.path, name: name, mime: "video/mp4")
        DispatchQueue.main.async { result(file, nil) }
    }

    func cancel() {
        queue.async {
            self.deliverStart("запись отменена")
            self.cleanUp()
        }
    }

    private func deliverStart(_ error: String?) {
        guard let callback = started else { return }
        started = nil
        DispatchQueue.main.async { callback(error) }
    }

    private func cleanUp() {
        cancelled = true
        try? updateTorch(false)
        if session.isRunning { session.stopRunning() }
        if writer?.status == .writing { writer?.cancelWriting() }
        pendingExport?.cancelExport()
        try? FileManager.default.removeItem(at: destination)
    }

    private enum Failure: Error { case setup }
}

final class VideoNoteCameraView: UIImageView {
    private let shapeMask = CAShapeLayer()
    var dual = false { didSet { setNeedsLayout() } }

    init() {
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        clipsToBounds = true
        contentMode = .scaleAspectFill
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        shapeMask.frame = bounds
        shapeMask.path = dual ? dualNoteMask(in: shapeMask.bounds) : singleNoteMask(in: shapeMask.bounds)
        layer.mask = shapeMask
    }
}

final class VideoNotePlaybackView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    private var player: AVPlayer?
    private var observers: [NSObjectProtocol] = []
    private let circle: Bool
    private let dual: Bool
    private let legacyDual: Bool
    private let shapeMask = CAShapeLayer()
    private var paused = false
    private var speed: Float = 1
    private var seekRevision = 0
    private var seekTarget: Int64?

    init(path: String, circle: Bool, fill: Bool, legacyDual: Bool, finished: @escaping (String?) -> Void) {
        self.circle = circle
        dual = !circle && fill
        self.legacyDual = legacyDual
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        clipsToBounds = true
        let player = AVPlayer(url: URL(fileURLWithPath: path))
        self.player = player
        let videoLayer = layer as! AVPlayerLayer
        videoLayer.player = player
        videoLayer.videoGravity = fill ? .resizeAspectFill : .resizeAspect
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
        if circle || dual {
            shapeMask.frame = bounds
            shapeMask.path = dual ? dualNoteMask(in: shapeMask.bounds, legacy: legacyDual) : singleNoteMask(in: shapeMask.bounds)
            layer.mask = shapeMask
        }
    }

    func updatePlayback(paused: Bool, speed: Float) {
        guard self.paused != paused || self.speed != speed else { return }
        self.paused = paused
        self.speed = speed
        if paused { player?.pause() }
        else { player?.playImmediately(atRate: speed) }
    }

    var positionMillis: Int64 {
        if let seekTarget { return seekTarget }
        let time = player?.currentTime().seconds ?? 0
        return time.isFinite ? Int64(time * 1_000) : 0
    }

    func seek(positionMillis: Int64) {
        guard let player else { return }
        seekRevision += 1
        let revision = seekRevision
        seekTarget = max(0, positionMillis)
        player.seek(to: CMTime(value: seekTarget ?? 0, timescale: 1_000), toleranceBefore: .zero, toleranceAfter: .zero) {
            [weak self] _ in
            DispatchQueue.main.async {
                guard let self, self.seekRevision == revision else { return }
                self.seekTarget = nil
            }
        }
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
