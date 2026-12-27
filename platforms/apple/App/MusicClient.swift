import Foundation
import Observation

struct Installation: Sendable {
    let root: URL
    let vault: String
    let snapshot: String
    let isolated: Bool
    let canPersist: Bool
}

@MainActor
protocol PlaybackOutput: AnyObject {
    func update(_ state: PlaybackState)
    func execute(_ action: AudioAction)
    func close()
}

/// Read-only projections. Observation invalidates the subviews reading position
/// and line independently of the queue, preferences and lyric text.
@MainActor @Observable
final class MusicClient {
    enum Startup: Equatable {
        case opening, ready, failed(String)
    }
    private(set) var startup: Startup = .opening
    private(set) var credentialWarning: String?
    private(set) var player: PlaybackState?
    @ObservationIgnored private(set) var resolution: ResolutionTiming?
    private(set) var position: Int64 = 0
    private(set) var duration: Int64 = 0
    private(set) var queue: [QueueItem] = []
    private(set) var library: LibraryState?
    private(set) var lyrics: LyricsState?
    private(set) var line: Int32?
    private(set) var offset: Int64 = 0
    private(set) var candidates: [Candidate] = []
    private(set) var auth: AuthState?
    private(set) var sync: SyncState?
    private(set) var settings: Settings?
    private(set) var page: Catalog?
    private(set) var commentPage: Catalog?
    private(set) var downloads: [Download] = []
    private(set) var progress: [String: Double] = [:]
    private(set) var pending: Set<Int64> = []
    private(set) var version: ReleaseInfo?
    var exported: String?
    var message = ""

    @ObservationIgnored private var core: MusicCore?
    @ObservationIgnored private var audio: (any PlaybackOutput)?
    @ObservationIgnored private var installationID: UUID?
    @ObservationIgnored private var commentResetRequest: Int64?

    func start(
        open: @escaping @Sendable () throws -> Installation,
        persist: @escaping @Sendable (String) throws -> Void,
        makeAudio: (@escaping (Command) -> Void) -> any PlaybackOutput
    ) async {
        guard installationID == nil else { return }
        let id = UUID()
        installationID = id
        startup = .opening
        credentialWarning = nil
        do {
            let installation = try await Task.detached { try open() }.value
            guard installationID == id else { return }
            if !installation.isolated && !installation.canPersist {
                credentialWarning = "钥匙串不可用，未覆盖原凭据"
            }
            let core = MusicCore(directory: installation.root.path, vault: installation.vault, legacy: installation.snapshot)
            self.core = core
            // A delayed callback from a retired player must never be routed
            // into another installation, even if instance numbers overlap.
            audio = makeAudio { [weak core] command in _ = core?.dispatch(command: command) }
            // A dedicated blocking consumer bounds delivery to the speed of the UI.
            DispatchQueue(label: "music.bili.events", qos: .userInitiated).async { [weak self] in
                var lastFailure: Failure?
                while let event = core.nextEvent() {
                    // Import warnings can also have request zero. Only the
                    // end of the stream confirms that the worker stopped.
                    if case .failed(0, let detail) = event { lastFailure = detail }
                    else { lastFailure = nil }
                    if case let .vault(value) = event {
                        if !installation.isolated {
                            do {
                                guard installation.canPersist else { throw CocoaError(.fileWriteNoPermission) }
                                try persist(value)
                            } catch { _ = core.dispatch(command: .vaultFailed) }
                        }
                    } else {
                        DispatchQueue.main.sync {
                            guard let self, self.core === core else { return }
                            self.receive(event)
                        }
                    }
                }
                let failure = lastFailure
                DispatchQueue.main.async { [weak self] in
                    guard let self, self.core === core else { return }
                    self.finish(failure: failure?.code == .storage
                        ? "无法读写本地资料库"
                        : failure?.message ?? "应用服务意外停止")
                }
            }
            if !installation.isolated { send(.browse(feed: .ranking, query: "")) }
        } catch {
            guard installationID == id else { return }
            finish(failure: "应用数据目录或迁移文件不可用")
        }
    }

    func stop() { finish(failure: nil) }

    private func finish(failure: String?) {
        installationID = nil
        audio?.close()
        audio = nil
        core?.shutdown()
        core = nil
        // Pending requests are scoped to the closed actor. There will be
        // no terminal events for operations cancelled during shutdown.
        pending.removeAll()
        player = nil
        resolution = nil
        position = 0
        duration = 0
        queue.removeAll()
        library = nil
        lyrics = nil
        line = nil
        offset = 0
        candidates.removeAll()
        auth = nil
        sync = nil
        settings = nil
        downloads.removeAll()
        progress.removeAll()
        version = nil
        page = nil
        commentPage = nil
        commentResetRequest = nil
        exported = nil
        message = ""
        if failure == nil { credentialWarning = nil }
        startup = failure.map(Startup.failed) ?? .opening
    }

    func send(_ command: Command) {
        guard let request = core?.dispatch(command: command), request > 0 else { return }
        if case .commentPage(_, false) = command {
            commentResetRequest = request
            commentPage = nil
        }
    }
    func change(_ update: (inout Settings) -> Void) {
        guard var value = settings else { return }
        update(&value)
        send(.saveSettings(settings: value))
    }
    private func receive(_ event: CoreEvent) {
        switch event {
        case .initialized: startup = .ready
        case .playback(let value):
            if value.instance != player?.instance { resolution = nil }
            player = value
            position = value.positionMs
            duration = value.durationMs
            audio?.update(value)
        case .position(let id, let ms, let length):
            guard id == player?.instance else { return }
            position = ms
            duration = length
        case .sourceResolved(let id, let timing):
            if id == player?.instance { resolution = timing }
        case .audio(let action): audio?.execute(action)
        case .queue(let items): queue = items
        case .library(let state): library = state
        case .lyrics(let state):
            lyrics = state
            line = state.activeIndex
            offset = state.offsetMs
        case .line(let id, let index):
            if id == player?.instance { line = index }
        case .offset(let ms): offset = ms
        case .candidates(let items): candidates = items
        case .downloads(let items):
            downloads = items
            progress.removeAll(keepingCapacity: true)
            for item in items { progress[item.track.id] = item.progress }
        case .downloadProgress(let id, let value): progress[id] = value
        case .results(let catalog): page = catalog
        case .commentResults(let catalog):
            // The core announces the new request before resetting its page.
            // Earlier queued results may belong to the same song.
            if let commentResetRequest, !pending.contains(commentResetRequest) { return }
            commentResetRequest = nil
            commentPage = catalog
        case .auth(let state): auth = state
        case .sync(let state): sync = state
        case .preferences(let value): settings = value
        case .version(let info): version = info
        case .exported(let json): exported = json
        case .busy(let id, let active):
            if active { pending.insert(id) } else { pending.remove(id) }
        case .failed(_, let error): message = error.message
        case .notice(let text): message = text
        case .vault: break
        }
    }
}
