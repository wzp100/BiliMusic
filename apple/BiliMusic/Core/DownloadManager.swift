import Foundation
import Combine
#if os(macOS)
import AppKit
#endif

struct OfflineTrack: Identifiable, Codable, Hashable, Sendable {
    var track: Track
    var fileName: String
    var fileSize: Int64
    var downloadedAt: String
    var audioMimeType: String

    var id: String { track.id }
}

enum DownloadState: Equatable {
    case queued
    case downloading(Double)
    case failed(String)
}

/// 可恢复的离线音频缓存。
///
/// 文件先写入临时目录，校验成功后才以原子方式移入下载目录并登记索引。
/// 索引只保存相对文件名，因此用户移动下载目录后不会出现失效的绝对路径。
@MainActor
final class DownloadManager: ObservableObject {
    @Published private(set) var items: [OfflineTrack] = []
    @Published private(set) var states: [String: DownloadState] = [:]
    @Published private(set) var pendingTracks: [String: Track] = [:]

    private static let indexKey = "bilimusic_downloads_v1"
    private var tasks: [String: Task<Void, Never>] = [:]
    private var cancellables = Set<AnyCancellable>()
    private var currentDirectoryURL: URL

    init() {
        currentDirectoryURL = Self.directoryURL
        loadIndex()
        removeMissingFiles()
        NotificationCenter.default.publisher(for: .biliSettingsChanged)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in
                self?.handleDirectoryChange()
            }
            .store(in: &cancellables)
    }

    var totalBytes: Int64 {
        items.reduce(0) { $0 + $1.fileSize }
    }

    var isDownloading: Bool {
        !pendingTracks.isEmpty
    }

    static var defaultDirectoryURL: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return base
            .appendingPathComponent("BiliMusic", isDirectory: true)
            .appendingPathComponent("Downloads", isDirectory: true)
    }

    static var directoryURL: URL {
        let settings = LibraryStore.settings()
        if !settings.downloadDir.isEmpty {
            return URL(fileURLWithPath: settings.downloadDir, isDirectory: true)
        }
        return defaultDirectoryURL
    }

    func localURL(for track: Track) -> URL? {
        guard let item = items.first(where: { $0.track.id == track.id }) else { return nil }
        let url = Self.directoryURL.appendingPathComponent(item.fileName)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    func isDownloaded(_ track: Track) -> Bool {
        localURL(for: track) != nil
    }

    func offlineMimeType(for track: Track) -> String? {
        items.first(where: { $0.track.id == track.id })?.audioMimeType
    }

    func state(for track: Track) -> DownloadState? {
        states[track.id]
    }

    func download(_ track: Track) {
        guard tasks[track.id] == nil, !isDownloaded(track) else { return }
        pendingTracks[track.id] = track
        states[track.id] = .queued
        tasks[track.id] = Task { [weak self] in
            guard let self else { return }
            do {
                try await performDownload(track)
            } catch is CancellationError {
                states[track.id] = nil
                pendingTracks[track.id] = nil
            } catch {
                if Task.isCancelled || (error as? URLError)?.code == .cancelled {
                    states[track.id] = nil
                    pendingTracks[track.id] = nil
                    tasks[track.id] = nil
                    return
                }
                let message = (error as? LocalizedError)?.errorDescription
                    ?? error.localizedDescription
                states[track.id] = .failed(message)
            }
            tasks[track.id] = nil
            notifyChanged()
        }
    }

    func retryFailed() {
        let failed = pendingTracks.filter {
            if case .failed = states[$0.key] { return true }
            return false
        }
        for track in failed.values {
            states[track.id] = nil
            pendingTracks[track.id] = nil
            download(track)
        }
    }

    func cancel(_ track: Track) {
        tasks[track.id]?.cancel()
        tasks[track.id] = nil
        states[track.id] = nil
        pendingTracks[track.id] = nil
        notifyChanged()
    }

    func remove(_ track: Track) {
        cancel(track)
        guard let index = items.firstIndex(where: { $0.track.id == track.id }) else { return }
        let item = items.remove(at: index)
        let url = Self.directoryURL.appendingPathComponent(item.fileName)
        try? FileManager.default.removeItem(at: url)
        saveIndex()
        notifyChanged()
    }

    func removeAll() {
        for task in tasks.values { task.cancel() }
        tasks.removeAll()
        for item in items {
            try? FileManager.default.removeItem(
                at: Self.directoryURL.appendingPathComponent(item.fileName)
            )
        }
        items = []
        states = [:]
        pendingTracks = [:]
        saveIndex()
        notifyChanged()
    }

    func retry(_ track: Track) {
        states[track.id] = nil
        download(track)
    }

    func openDownloadDirectory() {
        #if os(macOS)
        let url = Self.directoryURL
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        NSWorkspace.shared.open(url)
        #endif
    }

    /// 播放器在决定是否联网解析音源前调用。
    func offlineURL(for track: Track) -> URL? {
        localURL(for: track)
    }

    private func performDownload(_ track: Track) async throws {
        var resolved = track
        resolved.audioMimeType = nil
        do {
            let source = try await BiliPlayAPI.extractAudio(
                bvid: track.bvid.isEmpty ? track.id : track.bvid,
                aid: track.aid,
                cid: track.cid,
                quality: LibraryStore.settings().downloadQuality
            )
            resolved.audioUrl = source.audioUrl
            resolved.audioMimeType = source.audioMimeType
            if resolved.duration == 0 { resolved.duration = source.duration }
            if resolved.cid == nil, source.cid > 0 { resolved.cid = String(source.cid) }
            if resolved.aid == nil, source.aid > 0 { resolved.aid = String(source.aid) }
        } catch {
            guard resolved.audioUrl?.isEmpty == false else { throw error }
        }

        guard let audioURL = resolved.audioUrl.flatMap(URL.init(string:)) else {
            throw BiliError.unsupported("没有可下载的音频地址")
        }
        let directory = Self.directoryURL
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)

        let fileName = Self.fileName(for: resolved)
        let destination = directory.appendingPathComponent(fileName)
        let temporary = directory.appendingPathComponent(".\(fileName).\(UUID().uuidString).part")
        try? FileManager.default.removeItem(at: temporary)

        let downloader = DownloadDelegate { [weak self] progress in
            Task { @MainActor in
                self?.states[track.id] = .downloading(progress)
            }
        }
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 30
        configuration.timeoutIntervalForResource = 60 * 60
        let session = URLSession(
            configuration: configuration,
            delegate: downloader,
            delegateQueue: nil
        )
        defer { session.invalidateAndCancel() }

        var request = URLRequest(url: audioURL)
        for (key, value) in BiliSession.streamHeaders {
            request.setValue(value, forHTTPHeaderField: key)
        }
        request.setValue("audio/mp4, audio/*;q=0.9, */*;q=0.8", forHTTPHeaderField: "Accept")

        let (temporaryURL, response) = try await session.download(for: request)
        try Task.checkCancellation()
        guard let http = response as? HTTPURLResponse else {
            throw BiliError.transport("下载响应无效")
        }
        guard (200..<300).contains(http.statusCode) else {
            throw BiliError.transport("下载失败（HTTP \(http.statusCode)）")
        }
        let size = (try? temporaryURL.resourceValues(forKeys: [.fileSizeKey]).fileSize).map(Int64.init) ?? 0
        guard size > 1024 else {
            throw BiliError.transport("下载内容为空或已失效")
        }
        try? FileManager.default.removeItem(at: temporary)
        try FileManager.default.moveItem(at: temporaryURL, to: temporary)

        let mimeType = resolved.audioMimeType ?? http.mimeType ?? "audio/mp4"
        let item = OfflineTrack(
            track: resolved,
            fileName: fileName,
            fileSize: size,
            downloadedAt: ISO8601DateFormatter().string(from: Date()),
            audioMimeType: mimeType
        )
        try? FileManager.default.removeItem(at: destination)
        try FileManager.default.moveItem(at: temporary, to: destination)
        items.removeAll { $0.track.id == track.id }
        items.insert(item, at: 0)
        states[track.id] = nil
        pendingTracks[track.id] = nil
        saveIndex()
        notifyChanged()
    }

    private func loadIndex() {
        guard let data = UserDefaults.standard.data(forKey: Self.indexKey),
              let decoded = try? JSONDecoder().decode([OfflineTrack].self, from: data) else {
            items = []
            return
        }
        items = decoded
    }

    private func saveIndex() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        UserDefaults.standard.set(data, forKey: Self.indexKey)
    }

    private func removeMissingFiles() {
        let directory = Self.directoryURL
        let missing = items.filter {
            !FileManager.default.fileExists(
                atPath: directory.appendingPathComponent($0.fileName).path
            )
        }
        if !missing.isEmpty {
            let ids = Set(missing.map(\.id))
            items.removeAll { ids.contains($0.id) }
            saveIndex()
        }
    }

    private func handleDirectoryChange() {
        let next = Self.directoryURL
        guard next.standardizedFileURL != currentDirectoryURL.standardizedFileURL else {
            removeMissingFiles()
            return
        }
        migrateDownloads(from: currentDirectoryURL, to: next)
        currentDirectoryURL = next
        removeMissingFiles()
    }

    private func migrateDownloads(from source: URL, to destination: URL) {
        guard source.standardizedFileURL != destination.standardizedFileURL else { return }
        try? FileManager.default.createDirectory(
            at: destination,
            withIntermediateDirectories: true
        )
        for item in items {
            let from = source.appendingPathComponent(item.fileName)
            let to = destination.appendingPathComponent(item.fileName)
            guard FileManager.default.fileExists(atPath: from.path) else { continue }
            if FileManager.default.fileExists(atPath: to.path) {
                try? FileManager.default.removeItem(at: from)
            } else {
                try? FileManager.default.moveItem(at: from, to: to)
            }
        }
    }

    private func notifyChanged() {
        NotificationCenter.default.post(name: .biliDownloadsChanged, object: nil)
    }

    private static func fileName(for track: Track) -> String {
        let safeID = track.id
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: ":", with: "_")
        let hint = "\((track.audioUrl ?? "").lowercased()) \((track.audioMimeType ?? "").lowercased())"
        let ext: String
        if hint.contains("mpeg") || hint.contains(".mp3") {
            ext = "mp3"
        } else if hint.contains("flac") {
            ext = "flac"
        } else {
            ext = "m4a"
        }
        return "\(safeID).\(ext)"
    }
}

private final class DownloadDelegate: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let onProgress: @Sendable (Double) -> Void

    init(onProgress: @escaping @Sendable (Double) -> Void) {
        self.onProgress = onProgress
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        guard totalBytesExpectedToWrite > 0 else { return }
        onProgress(min(1, Double(totalBytesWritten) / Double(totalBytesExpectedToWrite)))
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {}
}
