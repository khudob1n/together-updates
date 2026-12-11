import AVFoundation
import ImageIO
import Photos
import PhotosUI
import QuickLook
import TogetherKit
import UIKit
import UniformTypeIdentifiers

final class TogetherChatMedia: NSObject, ChatMediaIos {
    weak var host: UIViewController?
    private var pickResult: ((ChatPickedFile?, String?) -> Void)?
    private var fileLimit = 0
    private var recorder: AVAudioRecorder?
    private var voiceRequest: UUID?
    private var videoRequest: UUID?
    private var videoRecorder: TogetherVideoNoteRecorder?
    private weak var videoPreview: VideoNoteCameraView?
    private var videoPreviewDual = false
    private var player: AVAudioPlayer?
    private var playbackFinished: (() -> Void)?
    private var previewItem: NSURL?
    private var previewFinished: ((String?) -> Void)?

    func pick(source: String, limit: Int32, result: @escaping (ChatPickedFile?, String?) -> Void) {
        guard let host, pickResult == nil else {
            result(nil, "не удалось открыть выбор вложения")
            return
        }

        fileLimit = Int(limit)
        pickResult = result
        var presenter = host
        while let presented = presenter.presentedViewController, !presented.isBeingDismissed { presenter = presented }
        switch source {
        case "Library":
            var configuration = PHPickerConfiguration()
            configuration.filter = .any(of: [.images, .videos])
            configuration.preferredAssetRepresentationMode = .current
            configuration.selectionLimit = 1
            let picker = PHPickerViewController(configuration: configuration)
            picker.delegate = self
            presenter.present(picker, animated: true)
        case "Documents":
            let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.item], asCopy: true)
            picker.delegate = self
            presenter.present(picker, animated: true)
        default:
            completePick(nil, "не удалось открыть выбор вложения")
        }
    }

    func makeAttachmentCamera() -> AttachmentCameraIos { TogetherAttachmentCamera() }

    func requestGalleryAccess(result: @escaping (String?) -> Void) {
        PHPhotoLibrary.requestAuthorization(for: .readWrite) { status in
            DispatchQueue.main.async {
                result(status == .authorized || status == .limited ? nil : "нет доступа к фото")
            }
        }
    }

    func galleryPage(offset: Int32, limit: Int32) -> String {
        let options = PHFetchOptions()
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        options.predicate = NSPredicate(format: "mediaType == %d OR mediaType == %d",
            PHAssetMediaType.image.rawValue, PHAssetMediaType.video.rawValue)
        let assets = PHAsset.fetchAssets(with: options)
        let start = Int(offset)
        guard start >= 0, start < assets.count, limit > 0 else { return "[]" }
        let page: [[String: Any]] = (start..<min(assets.count, start + Int(limit))).map { index in
            let asset = assets.object(at: index)
            return ["id": asset.localIdentifier, "video": asset.mediaType == .video]
        }
        guard let data = try? JSONSerialization.data(withJSONObject: page) else { return "[]" }
        return String(data: data, encoding: .utf8) ?? "[]"
    }

    func requestGalleryThumbnail(id: String, result: @escaping (String?) -> Void) {
        guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).firstObject else {
            result(nil)
            return
        }
        let options = PHImageRequestOptions()
        options.deliveryMode = .highQualityFormat
        options.resizeMode = .fast
        PHImageManager.default().requestImage(
            for: asset, targetSize: CGSize(width: 240, height: 240), contentMode: .aspectFill, options: options
        ) { image, details in
            if details?[PHImageResultIsDegradedKey] as? Bool == true { return }
            result(image?.jpegData(compressionQuality: 0.8)?.base64EncodedString())
        }
    }

    func pickGalleryItem(id: String, limit: Int32, result: @escaping (ChatPickedFile?, String?) -> Void) {
        guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).firstObject else {
            result(nil, "файл недоступен")
            return
        }
        let resources = PHAssetResource.assetResources(for: asset)
        let video = asset.mediaType == .video
        let preferred: PHAssetResourceType = video ? .fullSizeVideo : .fullSizePhoto
        let original: PHAssetResourceType = video ? .video : .photo
        guard let resource = resources.first(where: { $0.type == preferred })
            ?? resources.first(where: { $0.type == original }) else {
            result(nil, "файл недоступен")
            return
        }
        let options = PHAssetResourceRequestOptions()
        options.isNetworkAccessAllowed = true
        let destination = FileManager.default.temporaryDirectory
            .appendingPathComponent("together-pick-\(UUID().uuidString)")
        PHAssetResourceManager.default().writeData(for: resource, toFile: destination, options: options) { failure in
            do {
                if let failure { throw failure }
                let values = try destination.resourceValues(forKeys: [.fileSizeKey])
                guard let size = values.fileSize, size > 0 else { throw FileError.unavailable }
                guard size <= Int(limit) else { throw FileError.tooLarge }
                let mime = UTType(resource.uniformTypeIdentifier)?.preferredMIMEType
                    ?? (video ? "video/mp4" : "image/jpeg")
                let file = ChatPickedFile(path: destination.path, name: resource.originalFilename, mime: mime)
                DispatchQueue.main.async { result(file, nil) }
            } catch {
                try? FileManager.default.removeItem(at: destination)
                let message = Self.describe(error)
                DispatchQueue.main.async { result(nil, message) }
            }
        }
    }

    private func completePick(_ file: ChatPickedFile?, _ error: String? = nil) {
        let callback = pickResult
        pickResult = nil
        callback?(file, error)
    }

    private static func copy(_ source: URL, name: String, mime: String, limit: Int) throws -> ChatPickedFile {
        let values = try source.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard values.isRegularFile == true, let size = values.fileSize, size > 0 else {
            throw FileError.unavailable
        }
        guard size <= limit else { throw FileError.tooLarge }
        let target = FileManager.default.temporaryDirectory.appendingPathComponent("together-pick-\(UUID().uuidString)")
        try FileManager.default.copyItem(at: source, to: target)
        return ChatPickedFile(path: target.path, name: name, mime: mime)
    }

    private static func describe(_ error: Error) -> String {
        if let fileError = error as? FileError, fileError == .tooLarge {
            return "максимальный размер файла — 20 МБ"
        }
        return "файл недоступен"
    }

    private enum FileError: Error { case tooLarge, unavailable }

    func startVoice(limitSeconds: Int32, result: @escaping (String?) -> Void) {
        let session = AVAudioSession.sharedInstance()
        let request = UUID()
        voiceRequest = request
        let onPermission: (Bool) -> Void = { [weak self] allowed in
            DispatchQueue.main.async {
                guard let self, self.voiceRequest == request else {
                    result("запись отменена")
                    return
                }
                self.voiceRequest = nil
                guard allowed else {
                    result("разреши доступ к микрофону в настройках")
                    return
                }
                let url = FileManager.default.temporaryDirectory
                    .appendingPathComponent("together-voice-\(UUID().uuidString).m4a")
                do {
                    try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker])
                    try session.setActive(true)
                    let recorder = try AVAudioRecorder(url: url, settings: [
                        AVFormatIDKey: kAudioFormatMPEG4AAC,
                        AVSampleRateKey: 44_100,
                        AVNumberOfChannelsKey: 1,
                        AVEncoderBitRateKey: 64_000,
                    ])
                    recorder.isMeteringEnabled = true
                    guard recorder.record(forDuration: Double(limitSeconds)) else { throw FileError.unavailable }
                    self.recorder = recorder
                    result(nil)
                } catch {
                    try? FileManager.default.removeItem(at: url)
                    try? session.setActive(false, options: [.notifyOthersOnDeactivation])
                    result("не удалось включить микрофон")
                }
            }
        }
        if #available(iOS 17, *) {
            AVAudioApplication.requestRecordPermission(completionHandler: onPermission)
        } else {
            session.requestRecordPermission(onPermission)
        }
    }

    func voiceRecordingLevel() -> Float {
        guard let recorder, recorder.isRecording else { return 0 }
        recorder.updateMeters()
        return pow(10, recorder.peakPower(forChannel: 0) / 20)
    }

    func finishVoice() -> ChatPickedFile? {
        guard let recorder else { return nil }
        recorder.stop()
        self.recorder = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
        return ChatPickedFile(path: recorder.url.path, name: "голосовое сообщение.m4a", mime: "audio/mp4")
    }

    func cancelVoice() {
        voiceRequest = nil
        guard let file = finishVoice() else { return }
        try? FileManager.default.removeItem(atPath: file.path)
    }

    func supportsVideoNoteCameraSwitch() -> Bool {
        TogetherVideoNoteRecorder.camera(back: true) != nil && TogetherVideoNoteRecorder.camera(back: false) != nil
    }

    func supportsFrontVideoNoteCamera() -> Bool { TogetherVideoNoteRecorder.camera(back: false) != nil }

    func supportsDualVideoNote() -> Bool { TogetherVideoNoteRecorder.supportsDual }

    func supportsVideoNoteTorch() -> Bool { TogetherVideoNoteRecorder.camera(back: true)?.hasTorch == true }

    func startVideoNote(limitSeconds: Int32, limitBytes: Int32, back: Bool, dual: Bool, result: @escaping (String?) -> Void) {
        let request = UUID()
        videoRequest = request
        Task { @MainActor in
            let camera = await AVCaptureDevice.requestAccess(for: .video)
            guard videoRequest == request else {
                result("запись отменена")
                return
            }
            let microphone = camera ? await AVCaptureDevice.requestAccess(for: .audio) : false
            guard videoRequest == request else {
                result("запись отменена")
                return
            }
            videoRequest = nil
            guard camera && microphone else {
                result("разреши доступ к камере и микрофону в настройках")
                return
            }
            let recorder = TogetherVideoNoteRecorder(seconds: Int(limitSeconds), limit: Int(limitBytes), back: back, dual: dual)
            videoRecorder = recorder
            videoPreviewDual = dual
            videoPreview?.dual = dual
            recorder.preview = { [weak self, weak recorder] frame in
                if self?.videoRecorder === recorder { self?.videoPreview?.image = frame }
            }
            recorder.start(result)
        }
    }

    func switchVideoNoteCamera(result: @escaping (String?) -> Void) {
        guard let videoRecorder else { result("нет активной видеозаписи"); return }
        videoRecorder.switchCamera(result)
    }

    func setVideoNoteDual(enabled: Bool, result: @escaping (String?) -> Void) {
        guard let videoRecorder else { result("нет активной видеозаписи"); return }
        videoRecorder.setDual(enabled) { [weak self, weak videoRecorder] error in
            if error == nil && self?.videoRecorder === videoRecorder {
                self?.videoPreviewDual = enabled
                self?.videoPreview?.dual = enabled
            }
            result(error)
        }
    }

    func setVideoNoteTorch(enabled: Bool, result: @escaping (String?) -> Void) {
        guard let videoRecorder else { result("нет активной видеозаписи"); return }
        videoRecorder.setTorch(enabled, result)
    }

    func setVideoNoteZoom(ratio: Float) {
        videoRecorder?.setZoom(ratio)
    }

    func finishVideoNote(result: @escaping (ChatPickedFile?, String?) -> Void) {
        guard let videoRecorder else {
            result(nil, "нет активной видеозаписи")
            return
        }
        videoRecorder.finish { [weak self, weak videoRecorder] file, error in
            if self?.videoRecorder === videoRecorder {
                self?.videoPreview?.image = nil
                self?.videoPreviewDual = false
                self?.videoRecorder = nil
            }
            result(file, error)
        }
    }

    func cancelVideoNote() {
        videoRequest = nil
        videoPreview?.image = nil
        videoPreviewDual = false
        videoRecorder?.cancel()
        videoRecorder = nil
    }

    func makeVideoNoteCamera() -> UIView {
        let view = VideoNoteCameraView()
        view.dual = videoPreviewDual
        videoPreview = view
        return view
    }

    func videoNotePreviewFrame() -> Data? {
        videoPreview?.image?.jpegData(compressionQuality: 0.8)
    }

    func videoNotePreviewReady() -> Bool {
        videoPreview?.image != nil
    }

    func videoNoteRecordingLevel() -> Float { videoRecorder?.recordingLevel ?? 0 }

    func makeVideoNotePlayer(path: String, circle: Bool, fill: Bool, legacyDual: Bool,
                             finished: @escaping (String?) -> Void) -> UIView {
        VideoNotePlaybackView(path: path, circle: circle, fill: fill, legacyDual: legacyDual, finished: finished)
    }

    func updateVideoNotePlayer(view: UIView, paused: Bool, speed: Float) {
        (view as? VideoNotePlaybackView)?.updatePlayback(paused: paused, speed: speed)
    }

    func videoNotePosition(view: UIView) -> Int64 {
        (view as? VideoNotePlaybackView)?.positionMillis ?? 0
    }

    func seekVideoNote(view: UIView, positionMillis: Int64) {
        (view as? VideoNotePlaybackView)?.seek(positionMillis: positionMillis)
    }

    func stopVideoNotePlayer(view: UIView) {
        (view as? VideoNotePlaybackView)?.stop()
    }

    func playVoice(path: String, speed: Float, startAtMillis: Int64, finished: @escaping () -> Void) -> Bool {
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playback, mode: .spokenAudio)
            try session.setActive(true)
            let player = try AVAudioPlayer(contentsOf: URL(fileURLWithPath: path))
            player.delegate = self
            player.enableRate = true
            player.rate = speed
            player.currentTime = min(max(0, player.duration - 0.001), max(0, Double(startAtMillis) / 1_000))
            guard player.play() else { throw FileError.unavailable }
            self.player = player
            playbackFinished = finished
            return true
        } catch {
            try? session.setActive(false, options: [.notifyOthersOnDeactivation])
            return false
        }
    }

    func stopVoice() {
        guard let player else { return }
        player.stop()
        self.player = nil
        playbackFinished = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
    }

    func pauseVoice(paused: Bool) {
        if paused { player?.pause() }
        else { player?.play() }
    }

    func setVoiceSpeed(speed: Float) { player?.rate = speed }

    func voicePosition() -> Int64 { Int64((player?.currentTime ?? 0) * 1_000) }

    func seekVoice(positionMillis: Int64) {
        if let player { player.currentTime = min(max(0, player.duration - 0.001), max(0, Double(positionMillis) / 1_000)) }
    }

    func inspectNote(path: String, video: Bool, waveformBars: Int32, result: @escaping (String?) -> Void) {
        DispatchQueue.global(qos: .utility).async {
            let url = URL(fileURLWithPath: path)
            let details = video ? Self.inspectVideo(url) : Self.inspectVoice(url, bars: Int(waveformBars))
            let json = details.flatMap { try? JSONSerialization.data(withJSONObject: $0) }
                .flatMap { String(data: $0, encoding: .utf8) }
            DispatchQueue.main.async { result(json) }
        }
    }

    func inspectPhoto(path: String, maxDimension: Int32, result: @escaping (String?) -> Void) {
        DispatchQueue.global(qos: .utility).async {
            let url = URL(fileURLWithPath: path)
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: Int(maxDimension),
            ]
            let source = CGImageSourceCreateWithURL(url as CFURL, nil)
            let thumbnail = source.flatMap { CGImageSourceCreateThumbnailAtIndex($0, 0, options as CFDictionary) }
            let cover = url.deletingLastPathComponent().appendingPathComponent("note-cover.jpg")
            var ready = false
            if let thumbnail, let data = UIImage(cgImage: thumbnail).jpegData(compressionQuality: 0.88) {
                ready = (try? data.write(to: cover, options: .atomic)) != nil
            }
            let success = ready
            DispatchQueue.main.async { result(success ? nil : "не удалось открыть фото") }
        }
    }

    private static func inspectVideo(_ url: URL) -> [String: Any]? {
        let asset = AVURLAsset(url: url)
        let duration = asset.duration.seconds
        guard duration.isFinite, duration > 0, duration < Double(Int.max) / 1_000 else { return nil }
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 384, height: 384)
        if let image = try? generator.copyCGImage(at: CMTime(seconds: min(0.2, duration / 4), preferredTimescale: 600),
                                                  actualTime: nil) {
            let cover = url.deletingLastPathComponent().appendingPathComponent("note-cover.jpg")
            try? UIImage(cgImage: image).jpegData(compressionQuality: 0.84)?.write(to: cover, options: .atomic)
        }
        return ["duration_ms": Int(duration * 1_000), "peaks": []]
    }

    private static func inspectVoice(_ url: URL, bars: Int) -> [String: Any]? {
        guard bars > 0, let file = try? AVAudioFile(forReading: url), file.length > 0,
              let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 4096) else { return nil }
        let durationMillis = Double(file.length) / file.processingFormat.sampleRate * 1_000
        guard durationMillis.isFinite, durationMillis > 0, durationMillis < Double(Int.max) else { return nil }
        let duration = Int(durationMillis)
        var peaks = [Float](repeating: 0, count: bars)
        while file.framePosition < file.length {
            let start = file.framePosition
            do { try file.read(into: buffer) } catch { break }
            guard buffer.frameLength > 0, let samples = buffer.floatChannelData?[0] else { break }
            for frame in stride(from: 0, to: Int(buffer.frameLength), by: 4) {
                let bar = min(bars - 1, Int((start + Int64(frame)) * Int64(bars) / file.length))
                let amplitude = abs(samples[frame])
                if amplitude.isFinite { peaks[bar] = max(peaks[bar], amplitude) }
            }
        }
        let maxPeak = max(peaks.max() ?? 0, 0.001)
        let samples = peaks.map { Int($0 / maxPeak * 255) }
        return ["duration_ms": duration, "peaks": samples]
    }

    func preview(path: String, finished: @escaping (String?) -> Void) {
        guard let host, host.presentedViewController == nil else {
            finished("не удалось открыть файл")
            return
        }
        let item = NSURL(fileURLWithPath: path)
        if QLPreviewController.canPreview(item) {
            previewItem = item
            previewFinished = finished
            let preview = QLPreviewController()
            preview.dataSource = self
            preview.delegate = self
            host.present(preview, animated: true)
        } else {
            let share = UIActivityViewController(activityItems: [item], applicationActivities: nil)
            share.completionWithItemsHandler = { _, _, _, error in
                finished(error == nil ? nil : "не удалось открыть файл")
            }
            share.popoverPresentationController?.sourceView = host.view
            share.popoverPresentationController?.sourceRect = CGRect(
                x: host.view.bounds.midX, y: host.view.bounds.midY, width: 1, height: 1
            )
            host.present(share, animated: true)
        }
    }
}

extension TogetherChatMedia: PHPickerViewControllerDelegate {
    func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
        picker.dismiss(animated: true)
        guard let provider = results.first?.itemProvider else {
            completePick(nil)
            return
        }
        guard let type = provider.registeredTypeIdentifiers.compactMap({ UTType($0) }).first(where: {
            ($0.conforms(to: .image) || $0.conforms(to: .movie)) && $0.preferredMIMEType != nil
        }), let mime = type.preferredMIMEType else {
            completePick(nil, "не удалось распознать формат фото или видео")
            return
        }
        let label = type.conforms(to: .image) ? "фото" : "видео"
        let name = provider.suggestedName ?? label
        let fullName: String
        if let ext = type.preferredFilenameExtension, (name as NSString).pathExtension.isEmpty {
            fullName = name + "." + ext
        } else {
            fullName = name
        }
        let limit = fileLimit
        provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { [weak self] url, _ in
            guard let url else {
                DispatchQueue.main.async { self?.completePick(nil, "файл недоступен") }
                return
            }
            do {
                let file = try Self.copy(url, name: fullName, mime: mime, limit: limit)
                DispatchQueue.main.async { self?.completePick(file) }
            } catch {
                DispatchQueue.main.async { self?.completePick(nil, Self.describe(error)) }
            }
        }
    }
}

extension TogetherChatMedia: UIDocumentPickerDelegate {
    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        guard let url = urls.first else {
            completePick(nil)
            return
        }
        copyPickedURL(url, name: url.lastPathComponent, fallbackMime: "application/octet-stream")
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        completePick(nil)
    }

    private func copyPickedURL(_ url: URL, name: String, fallbackMime: String) {
        let limit = fileLimit
        let accessed = url.startAccessingSecurityScopedResource()
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            defer { if accessed { url.stopAccessingSecurityScopedResource() } }
            let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? fallbackMime
            do {
                let file = try Self.copy(url, name: name, mime: mime, limit: limit)
                DispatchQueue.main.async { self?.completePick(file) }
            } catch {
                DispatchQueue.main.async { self?.completePick(nil, Self.describe(error)) }
            }
        }
    }
}

extension TogetherChatMedia: QLPreviewControllerDataSource, QLPreviewControllerDelegate {
    func numberOfPreviewItems(in controller: QLPreviewController) -> Int { previewItem == nil ? 0 : 1 }

    func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> QLPreviewItem {
        previewItem ?? NSURL()
    }

    func previewControllerDidDismiss(_ controller: QLPreviewController) {
        let callback = previewFinished
        previewItem = nil
        previewFinished = nil
        callback?(nil)
    }
}

extension TogetherChatMedia: AVAudioPlayerDelegate {
    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        playbackFinished?()
    }

    func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: Error?) {
        playbackFinished?()
    }
}

private final class TogetherAttachmentCamera: NSObject, AttachmentCameraIos,
    AVCapturePhotoCaptureDelegate, AVCaptureFileOutputRecordingDelegate {
    private let queue = DispatchQueue(label: "together.attachment-camera")
    private let session = AVCaptureSession()
    private let photo = AVCapturePhotoOutput()
    private let movie = AVCaptureMovieFileOutput()
    private weak var preview: AttachmentCameraView?
    private var closed = false
    private var photoResult: ((ChatPickedFile?, String?) -> Void)?
    private var movieResult: ((ChatPickedFile?, String?) -> Void)?
    private var movieStarted: (() -> Void)?
    private var photoLimit = 0
    private var movieLimit = 0

    func makePreview() -> UIView {
        let view = AttachmentCameraView()
        view.cameraLayer.session = session
        preview = view
        return view
    }

    func open(video: Bool, front: Bool, result: @escaping (String?) -> Void) {
        Task { @MainActor in
            guard await AVCaptureDevice.requestAccess(for: .video) else {
                result("разреши доступ к камере в настройках")
                return
            }
            if video {
                guard await AVCaptureDevice.requestAccess(for: .audio) else {
                    result("разреши доступ к микрофону в настройках")
                    return
                }
            }
            queue.async {
                let message = self.configure(video: video, front: front)
                DispatchQueue.main.async {
                    self.preview?.setNeedsLayout()
                    result(message)
                }
            }
        }
    }

    private func configure(video: Bool, front: Bool) -> String? {
        guard !closed, !movie.isRecording, photoResult == nil,
              let device = TogetherVideoNoteRecorder.camera(back: !front)
                  ?? TogetherVideoNoteRecorder.camera(back: front),
              let input = try? AVCaptureDeviceInput(device: device) else {
            return "камера недоступна на этом устройстве"
        }
        let output: AVCaptureOutput = video ? movie : photo
        session.beginConfiguration()
        session.inputs.forEach { session.removeInput($0) }
        session.outputs.forEach { session.removeOutput($0) }
        let preset: AVCaptureSession.Preset = video ? .hd1280x720 : .photo
        if session.canSetSessionPreset(preset) { session.sessionPreset = preset }
        guard session.canAddInput(input), session.canAddOutput(output) else {
            session.commitConfiguration()
            return "не удалось открыть камеру"
        }
        session.addInput(input)
        if video {
            guard let microphone = AVCaptureDevice.default(for: .audio),
                  let audio = try? AVCaptureDeviceInput(device: microphone), session.canAddInput(audio) else {
                session.commitConfiguration()
                return "не удалось включить микрофон"
            }
            session.addInput(audio)
        }
        session.addOutput(output)
        if let connection = output.connection(with: .video) {
            if connection.isVideoOrientationSupported { connection.videoOrientation = .portrait }
            if connection.isVideoMirroringSupported {
                connection.automaticallyAdjustsVideoMirroring = false
                connection.isVideoMirrored = device.position == .front
            }
            if video && movie.availableVideoCodecTypes.contains(.h264) {
                movie.setOutputSettings([AVVideoCodecKey: AVVideoCodecType.h264], for: connection)
            }
        }
        session.commitConfiguration()
        if !session.isRunning { session.startRunning() }
        return session.isRunning ? nil : "не удалось открыть камеру"
    }

    func takePhoto(limit: Int32, result: @escaping (ChatPickedFile?, String?) -> Void) {
        queue.async {
            guard !self.closed, self.photoResult == nil, self.photo.connection(with: .video) != nil else {
                DispatchQueue.main.async { result(nil, "камера ещё не готова") }
                return
            }
            self.photoLimit = Int(limit)
            self.photoResult = result
            let settings = self.photo.availablePhotoCodecTypes.contains(.jpeg)
                ? AVCapturePhotoSettings(format: [AVVideoCodecKey: AVVideoCodecType.jpeg])
                : AVCapturePhotoSettings()
            self.photo.capturePhoto(with: settings, delegate: self)
        }
    }

    func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: Error?) {
        queue.async {
            guard let completion = self.photoResult else { return }
            self.photoResult = nil
            guard !self.closed, error == nil, let data = photo.fileDataRepresentation(), !data.isEmpty else {
                DispatchQueue.main.async { completion(nil, "не удалось сделать фото") }
                return
            }
            guard data.count <= self.photoLimit else {
                DispatchQueue.main.async { completion(nil, "максимальный размер файла — 20 мб") }
                return
            }
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("together-photo-\(UUID().uuidString).jpg")
            do {
                try data.write(to: url, options: .atomic)
                let file = ChatPickedFile(path: url.path, name: "фото.jpg", mime: "image/jpeg")
                DispatchQueue.main.async { completion(file, nil) }
            } catch {
                try? FileManager.default.removeItem(at: url)
                DispatchQueue.main.async { completion(nil, "не удалось сохранить фото") }
            }
        }
    }

    func recordVideo(limit: Int32, started: @escaping () -> Void,
                     result: @escaping (ChatPickedFile?, String?) -> Void) {
        queue.async {
            guard !self.closed, !self.movie.isRecording, self.movieResult == nil,
                  self.movie.connection(with: .video) != nil else {
                DispatchQueue.main.async { result(nil, "камера ещё не готова") }
                return
            }
            self.movieLimit = Int(limit)
            self.movieResult = result
            self.movieStarted = started
            self.movie.maxRecordedDuration = CMTime(seconds: 60, preferredTimescale: 600)
            self.movie.maxRecordedFileSize = Int64(limit) - 128 * 1024
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("together-movie-\(UUID().uuidString).mov")
            self.movie.startRecording(to: url, recordingDelegate: self)
        }
    }

    func fileOutput(_ output: AVCaptureFileOutput, didStartRecordingTo fileURL: URL, from connections: [AVCaptureConnection]) {
        queue.async {
            guard !self.closed, let started = self.movieStarted else { return }
            self.movieStarted = nil
            DispatchQueue.main.async { started() }
        }
    }

    func fileOutput(_ output: AVCaptureFileOutput, didFinishRecordingTo outputFileURL: URL,
                    from connections: [AVCaptureConnection], error: Error?) {
        queue.async {
            let completion = self.movieResult
            self.movieResult = nil
            self.movieStarted = nil
            let size = (try? outputFileURL.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            let usable = error == nil || (error as NSError?)?.userInfo[AVErrorRecordingSuccessfullyFinishedKey] as? Bool == true
            guard !self.closed, let completion, usable, size > 0, size <= self.movieLimit else {
                try? FileManager.default.removeItem(at: outputFileURL)
                let message = size > self.movieLimit ? "максимальный размер файла — 20 мб" : "не удалось записать видео"
                DispatchQueue.main.async { completion?(nil, message) }
                return
            }
            let file = ChatPickedFile(path: outputFileURL.path, name: "видео.mov", mime: "video/quicktime")
            DispatchQueue.main.async { completion(file, nil) }
        }
    }

    func stopVideo() {
        queue.async {
            if self.movie.isRecording { self.movie.stopRecording() }
        }
    }

    func close() {
        preview?.cameraLayer.session = nil
        queue.async {
            self.closed = true
            if self.movie.isRecording { self.movie.stopRecording() }
            if self.session.isRunning { self.session.stopRunning() }
        }
    }
}

private final class AttachmentCameraView: UIView {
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
        if let connection = cameraLayer.connection, connection.isVideoOrientationSupported {
            connection.videoOrientation = .portrait
        }
    }
}
