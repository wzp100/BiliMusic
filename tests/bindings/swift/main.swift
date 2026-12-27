import Foundation

let root = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
func fixture(_ name: String) throws -> Data {
    try Data(contentsOf: root.appendingPathComponent("tests/\(name).json"))
}
let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
try Data("offline-v1".utf8).write(to: dir.appendingPathComponent("offline.test"))
let core = try MusicCore(directory: dir.path, vault: "", legacy: String(decoding: fixture("fixtures/library"), as: UTF8.self))
defer { core.shutdown(); try? FileManager.default.removeItem(at: dir) }

func wait<T>(_ read: (CoreEvent) -> T?) -> T {
    while let event = core.nextEvent() {
        if let value = read(event) { return value }
        if case .failed(_, let error) = event { fatalError(error.message) }
    }
    fatalError("Core terminated")
}
let scenario = try JSONSerialization.jsonObject(with: fixture("scenarios/rapid_switch")) as! [String:Any]
let expected = scenario["expect"] as! [String:Any]
let library: LibraryState = wait { if case .library(let l) = $0 { return l }; return nil }
let songs = library.playlists.first { $0.id == scenario["playlist"] as! String }!.tracks
precondition(songs[0].aid == "1000")
precondition(!mediaUserAgent().isEmpty && !mediaUserAgent().contains("\n"))
var instances: [String:Int64] = [:]
for step in scenario["steps"] as! [[String:String]] {
    if let key = step["play"] {
        let song = songs.first { $0.id == key }!
        precondition(core.dispatch(command: .play(track: song)) > 0)
        instances[key] = wait { if case .playback(let p) = $0, p.current?.track.id == key { return p.instance }; return nil }
    } else if let key = step["feedback"] {
        precondition(step["signal"] == "Ended")
        _ = core.dispatch(command: .feedback(instance: instances[key]!, signal: .ended, value: 0))
    } else if let lyric = step["text"] {
        _ = core.dispatch(command: .importLyrics(text: lyric))
    } else { fatalError("Unknown step") }
}
let lyrics: LyricsState = wait { if case .lyrics(let l) = $0, l.source == .imported { return l }; return nil }
precondition(lyrics.trackId == expected["lyrics"] as! String && lyrics.lines.count == expected["lines"] as! Int)
_ = core.dispatch(command: .snapshot)
let player: PlaybackState = wait { if case .playback(let p) = $0 { return p }; return nil }
precondition(player.current?.track.id == (expected["current"] as! String))
core.shutdown()
precondition(core.dispatch(command: .pause) == 0)
print("Swift playback.rapid_switch passed")

try await verifyAppleClient(snapshot: String(decoding: fixture("fixtures/library"), as: UTF8.self))
print("Swift Observation client passed")
