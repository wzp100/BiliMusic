import Foundation

/// The shipping Observation client and the real Rust event stream. Only the
/// OS audio output is replaced. AVFoundation is exercised by the Apple runners.
@MainActor
private final class AudioRecorder: PlaybackOutput {
    var actions: [AudioAction] = []
    var updates: [PlaybackState] = []
    var closed = false
    let send: (Command) -> Void

    init(_ send: @escaping (Command) -> Void) { self.send = send }
    func execute(_ action: AudioAction) {
        precondition(!closed)
        actions.append(action)
    }
    func update(_ state: PlaybackState) {
        precondition(!closed)
        updates.append(state)
    }
    func close() { closed = true }
}

@MainActor
private func eventually(_ label: String, until matches: () -> Bool) async throws {
    let deadline = ContinuousClock.now + .seconds(12)
    while !matches() {
        precondition(ContinuousClock.now < deadline, "Timed out waiting for \(label)")
        try await Task.sleep(nanoseconds: 10_000_000)
    }
}

@MainActor
private func verifyStartup(at root: URL) async throws {
    let files = FileManager.default
    let client = MusicClient()
    defer { client.stop() }
    await client.start(open: { throw CocoaError(.fileReadNoPermission) },
        persist: { _ in preconditionFailure("Unexpected secret write") },
        makeAudio: { _ in preconditionFailure("Installation did not open") })
    guard case .failed = client.startup else { fatalError("Missing installation error") }

    func open(_ folder: String, legacy: String, isolated: Bool = true) async throws -> AudioRecorder {
        let directory = root.appendingPathComponent(folder, isDirectory: true)
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data("offline-v1".utf8).write(to: directory.appendingPathComponent("offline.test"))
        let install = Installation(root: directory, vault: "", snapshot: legacy, isolated: isolated, canPersist: false)
        var output: AudioRecorder?
        await client.start(open: { install }, persist: { _ in preconditionFailure("Unexpected secret write") },
            makeAudio: { send in
                precondition(client.startup == .opening && client.library == nil)
                let audio = AudioRecorder(send)
                output = audio
                return audio
            })
        guard let output else { fatalError("Missing audio output") }
        return output
    }

    // The native constructor succeeds, but the real Rust worker cannot open
    // SQLite when a directory already occupies the file name.
    let obstacle = root.appendingPathComponent("blocked/bilimusic.sqlite3", isDirectory: true)
    try files.createDirectory(at: obstacle, withIntermediateDirectories: true)
    let failed = try await open("blocked", legacy: "", isolated: false)
    try await eventually("terminated worker") { client.startup == .failed("无法读写本地资料库") }
    precondition(failed.closed && client.credentialWarning != nil)
    client.message = ""
    client.send(.createPlaylist(name: "Unavailable", description: ""))
    precondition(client.startup == .failed("无法读写本地资料库") && client.library == nil)
    precondition(files.fileExists(atPath: obstacle.path))

    let empty = try await open("empty", legacy: "")
    try await eventually("empty library ready") { client.startup == .ready }
    precondition(client.credentialWarning == nil && client.library?.playlists.isEmpty == true)
    precondition(client.player != nil && client.player?.current == nil && client.queue.isEmpty)
    precondition(client.settings != nil && client.auth != nil && client.sync != nil)
    precondition(client.lyrics != nil && client.downloads.isEmpty && client.version != nil)
    failed.send(.createPlaylist(name: "Retired", description: ""))
    client.send(.createPlaylist(name: "First", description: ""))
    try await eventually("first user action") { client.library?.playlists.map(\.name) == ["First"] }
    client.stop()
    precondition(empty.closed && client.startup == .opening)

    let recovered = try await open("invalid-import", legacy: "{")
    try await eventually("recoverable import warning") { client.startup == .ready }
    precondition(!client.message.isEmpty && !recovered.closed)
    client.send(.createPlaylist(name: "Recovered", description: ""))
    try await eventually("use after import warning") { client.library?.playlists.first?.name == "Recovered" }
    client.stop()
    precondition(recovered.closed && client.startup == .opening)
    print("Swift startup, storage failure and reopen passed")
}

@MainActor
func verifyAppleClient(snapshot: String) async throws {
    let files = FileManager.default
    let root = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try files.createDirectory(at: root, withIntermediateDirectories: true)
    defer { try? files.removeItem(at: root) }
    try await verifyStartup(at: root)
    try Data("offline-v1".utf8).write(to: root.appendingPathComponent("offline.test"))
    let resources = Installation(root: root, vault: "", snapshot: snapshot, isolated: true, canPersist: false)
    let client = MusicClient()
    defer { client.stop() }
    var output: AudioRecorder?
    await client.start(open: { resources }, persist: { _ in
        preconditionFailure("An isolated client must never write credentials")
    }, makeAudio: { send in
        let audio = AudioRecorder(send)
        output = audio
        return audio
    })
    guard let audio = output else { fatalError("Missing audio output") }
    try await eventually("startup") { client.startup == .ready }
    precondition(client.library != nil && client.settings != nil)
    guard let track = client.library?.playlists.first?.tracks.first else {
        fatalError("No imported track")
    }
    client.send(.browse(feed: .parts, query: "BV1Test00000"))
    try await eventually("catalog") { client.page?.tracks.count == 2 && client.pending.isEmpty }
    precondition(client.page?.tracks.last?.title == "P2 · 尾声")
    // The comments overlay has its own cursor. Reopening the same song
    // must discard the old rows before asynchronous replies can arrive.
    client.send(.commentPage(query: "6061", append: false))
    try await eventually("first comments page") {
        client.commentPage?.details.count == 1 && client.pending.isEmpty
    }
    precondition(client.commentPage?.hasMore == true)
    client.send(.commentPage(query: "6061", append: true))
    try await eventually("second comments page") {
        client.commentPage?.details.map(\.id) == ["1241", "1242"] && client.pending.isEmpty
    }
    precondition(client.commentPage?.hasMore == false)
    client.send(.commentPage(query: "6061", append: false))
    precondition(client.commentPage == nil && client.page?.tracks.count == 2)
    try await eventually("reopened comments") {
        client.commentPage?.details.map(\.id) == ["1241"] && client.pending.isEmpty
    }
    precondition(client.page?.tracks.last?.title == "P2 · 尾声")
    print("Swift comment pagination passed")
    client.send(.play(track: track))
    try await eventually("load") { audio.actions.contains { $0.op == .load } }
    guard let load = audio.actions.last(where: { $0.op == .load }) else { fatalError() }
    precondition(client.player?.current?.track.id == track.id)
    precondition(client.resolution?.online == false)
    let id = load.instance
    audio.send(.feedback(instance: id, signal: .ready, value: 0))
    try await eventually("play") { audio.actions.contains { $0.op == .play && $0.instance == id } }
    audio.send(.feedback(instance: id, signal: .playing, value: 0))
    audio.send(.feedback(instance: id, signal: .position, value: 1500))
    try await eventually("playback progress") { client.position == 1500 && client.player?.phase == .playing }
    precondition(audio.updates.last?.instance == id && audio.updates.last?.phase == .playing)
    client.send(.pause)
    try await eventually("pause") { audio.actions.contains { $0.op == .pause && $0.instance == id } }
    audio.send(.feedback(instance: id, signal: .paused, value: 0))
    try await eventually("paused") { client.player?.phase == .paused }
    client.stop()
    precondition(audio.closed)
    precondition(client.player == nil && client.resolution == nil && client.queue.isEmpty)
    precondition(client.library == nil && client.auth == nil && client.sync == nil)
    precondition(client.page == nil && client.commentPage == nil)
    precondition(client.lyrics == nil && client.candidates.isEmpty && client.downloads.isEmpty)
    // Reopen on a different database. An old audio callback must not
    // dispatch a command to the new instance even when the numbers repeat.
    let second = root.appendingPathComponent("second")
    try files.createDirectory(at: second, withIntermediateDirectories: true)
    try Data("offline-v1".utf8).write(to: second.appendingPathComponent("offline.test"))
    let fresh = Installation(root: second, vault: "", snapshot: snapshot, isolated: true, canPersist: false)
    await client.start(open: { fresh }, persist: { _ in
        preconditionFailure("Unexpected secret write")
    }, makeAudio: { send in
        let next = AudioRecorder(send)
        output = next
        return next
    })
    guard let next = output, next !== audio else { fatalError("No new audio session") }
    try await eventually("second startup") { client.startup == .ready }
    audio.send(.play(track: track))
    client.send(.browse(feed: .users, query: "fresh"))
    try await eventually("second catalog") {
        client.page?.query == "fresh" && client.page?.details.isEmpty == false && client.pending.isEmpty
    }
    precondition(client.player?.current == nil && !next.actions.contains { $0.op == .load })
    client.stop()
    precondition(next.closed)
}
