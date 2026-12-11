import AVFoundation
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
    private var player: AVAudioPlayer?
    private var playbackFinished: (() -> Void)?
    private var previewItem: NSURL?
    private var previewFinished: ((String?) -> Void)?

    func pick(source: String, limit: Int32, result: @escaping (ChatPickedFile?, String?) -> Void) {
        guard let host, host.presentedViewController == nil else {
            result(nil, "не удалось открыть выбор вложения")
            return
        }

        fileLimit = Int(limit)
        pickResult = result
        switch source {
        case "Library":
            var configuration = PHPickerConfiguration()
            configuration.filter = .any(of: [.images, .videos])
            configuration.preferredAssetRepresentationMode = .current
            configuration.selectionLimit = 1
            let picker = PHPickerViewController(configuration: configuration)
            picker.delegate = self
            host.present(picker, animated: true)
        case "Documents":
            let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.item], asCopy: true)
            picker.delegate = self
            host.present(picker, animated: true)
        default:
            completePick(nil, "не удалось открыть выбор вложения")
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

    func startVideoNote(limitSeconds: Int32, limitBytes: Int32, result: @escaping (String?) -> Void) {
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
            let recorder = TogetherVideoNoteRecorder(seconds: Int(limitSeconds), limit: Int(limitBytes))
            videoRecorder = recorder
            videoPreview?.cameraLayer.session = recorder.session
            recorder.start(result)
        }
    }

    func finishVideoNote(result: @escaping (ChatPickedFile?, String?) -> Void) {
        guard let videoRecorder else {
            result(nil, "нет активной видеозаписи")
            return
        }
        videoRecorder.finish { [weak self, weak videoRecorder] file, error in
            if self?.videoRecorder === videoRecorder {
                self?.videoPreview?.cameraLayer.session = nil
                self?.videoRecorder = nil
            }
            result(file, error)
        }
    }

    func cancelVideoNote() {
        videoRequest = nil
        videoPreview?.cameraLayer.session = nil
        videoRecorder?.cancel()
        videoRecorder = nil
    }

    func makeVideoNoteCamera() -> UIView {
        let view = VideoNoteCameraView()
        view.cameraLayer.session = videoRecorder?.session
        videoPreview = view
        return view
    }

    func makeVideoNotePlayer(path: String, finished: @escaping (String?) -> Void) -> UIView {
        VideoNotePlaybackView(path: path, finished: finished)
    }

    func stopVideoNotePlayer(view: UIView) {
        (view as? VideoNotePlaybackView)?.stop()
    }

    func playVoice(path: String, finished: @escaping () -> Void) -> Bool {
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playback, mode: .spokenAudio)
            try session.setActive(true)
            let player = try AVAudioPlayer(contentsOf: URL(fileURLWithPath: path))
            player.delegate = self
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
