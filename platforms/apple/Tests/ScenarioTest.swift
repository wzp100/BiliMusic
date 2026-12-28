import XCTest
import CoreGraphics
import ImageIO
#if os(macOS)
import AppKit
#else
import UIKit
#endif

/// XCTest drives the installed product. Each case gets a separate application
/// data directory; re-launching in the middle of a case keeps that directory.
class ScenarioTest: XCTestCase {
    private enum Issue: Error { case invalid(String), timeout(String) }

    @MainActor
    func scenario(_ id: String) throws {
        continueAfterFailure = false
        let url = try XCTUnwrap(Bundle(for: ScenarioTest.self).url(forResource: "ui", withExtension: "json"))
        let document = try JSONSerialization.jsonObject(with: Data(contentsOf: url))
        let cases = try XCTUnwrap(document as? [String: [[String: Any]]])
        let steps = try XCTUnwrap(cases[id])
        XCTAssertGreaterThan(steps.count, 1)
        let app = XCUIApplication()
        app.launchEnvironment["BILIMUSIC_UI_TEST"] = UUID().uuidString
        app.launchArguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        defer { app.terminate() }
        let runner = Driver(app)
        try runner.waitForLoad()
        for (index, step) in steps.enumerated() {
            do {
                try runner.run(step)
                if id == "playback.expanded", step["expect"] as? String == "playback.seek" {
                    try runner.verifyPlayerLayout()
                    attachScreen(app, "player")
                }
            } catch {
                attachScreen(app, "\(id)-\(index + 1)-failure")
                // Input steps may contain credentials or an entire import.
                let action = ["tap", "input", "adjust", "platform", "window", "on", "expect", "absent"]
                    .first { step[$0] != nil } ?? "unknown"
                let control = step[action] as? String ?? ""
                XCTFail("\(id), step \(index + 1) \(action) \(control): \(error)")
                throw error
            }
        }
        #if os(macOS)
        let expectsSidebar = true
        if id == "lyrics.desktop" { try runner.verifyOverlayCanReopen() }
        if id == "playback.system" {
            try runner.run(["platform": "playback.system"])
            try runner.run(["expect": "player.playing"])
            try runner.run(["expect": "playback.pause"])
        }
        #else
        let expectsSidebar = UIDevice.current.userInterfaceIdiom == .pad
        #endif
        if expectsSidebar, id == "library.playlist.create" {
            let name = steps.first { $0["input"] as? String == "playlist.name" }?["value"] as? String
            try runner.verifySidebarSelectionIsolation(destination: XCTUnwrap(name))
        }
        if ["playback.expanded", "lyrics.display", "settings.theme", "library.playlist.edit"].contains(id) {
            attachScreen(app, id)
        }
    }

    @MainActor
    private func attachScreen(_ app: XCUIApplication, _ label: String) {
        let screen = app.screenshot()
        XCTAssertGreaterThan(screen.pngRepresentation.count, 1024)
        let attachment = XCTAttachment(screenshot: screen)
        attachment.name = label
        attachment.lifetime = .keepAlways
        add(attachment)
        // Compare visual invariants rather than OS-specific text antialiasing.
        guard let source = CGImageSourceCreateWithData(screen.pngRepresentation as CFData, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
            XCTFail("Cannot decode app snapshot")
            return
        }
        XCTAssertGreaterThan(image.width, 280)
        XCTAssertGreaterThan(image.height, 280)
        let side = 192
        var pixels = [UInt8](repeating: 0, count: side * side)
        pixels.withUnsafeMutableBytes { bytes in
            let color = CGColorSpaceCreateDeviceGray()
            guard let context = CGContext(data: bytes.baseAddress, width: side, height: side,
                bitsPerComponent: 8, bytesPerRow: side, space: color,
                bitmapInfo: CGImageAlphaInfo.none.rawValue) else {
                XCTFail("Cannot inspect app snapshot")
                return
            }
            context.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
        }
        XCTAssertGreaterThan(Int(pixels.max() ?? 0) - Int(pixels.min() ?? 0), 64, "Blank window")
        if label == "settings.theme" {
            let mean = pixels.reduce(0) { $0 + Int($1) } / pixels.count
            XCTAssertLessThan(mean, 140, "Dark preference did not recolor this window")
        }
    }

    @MainActor
    private final class Driver {
        let app: XCUIApplication
        #if os(macOS)
        private var normalFrame: CGRect?
        #endif
        init(_ application: XCUIApplication) { app = application }

        func waitForLoad() throws {
            // Both controls belong to the ready application, even when its
            // library and playback queue are empty.
            let library = byID("nav.library")
            let player = byID("playback.restore")
            let failure = byID("startup.failed")
            try wait("application startup") { failure.exists || (library.exists && player.exists) }
            if failure.exists { throw Issue.invalid("startup failed \(label(failure))") }
        }

        func verifyPlayerLayout() throws {
            let title = try element("player.title")
            let slider = try element("playback.seek")
            try wait("player controls must appear below the title") {
                let top = title.frame
                let bottom = slider.frame
                return !top.isEmpty && !bottom.isEmpty && top.maxY <= bottom.minY + 1
            }
        }

        func verifySidebarSelectionIsolation(destination: String) throws {
            func pressNamed(_ id: String, _ name: String) throws {
                let buttons = app.buttons.matching(identifier: id)
                var match: XCUIElement?
                try wait("\(id) \(name)") {
                    match = buttons.allElementsBoundByIndex.first { self.label($0).contains(name) }
                    return match != nil
                }
                try press(XCTUnwrap(match))
            }
            // Give both playlists the same track so a stale checkmark could
            // remove a real song from the destination.
            try run(["tap": "playback.expanded"])
            try run(["on": "player.title", "text": "青鸟"])
            try run(["tap": "playlist.pick"])
            try pressNamed("library.playlist.add", destination)
            try run(["absent": "library.playlist.add"])
            try run(["tap": "panel.close"])
            try pressNamed("library.sidebar.open", "春日现场")
            try run(["on": "playlist.title", "text": "春日现场"])
            try run(["tap": "playlist.select"])
            try run(["on": "playback.play", "text": "青鸟"])
            try run(["tap": "playback.play"])
            try run(["expect": "library.playlist.remove"])
            try pressNamed("library.sidebar.open", destination)
            try run(["on": "playlist.title", "text": destination])
            try run(["on": "playlist.select", "text": "选择歌曲"])
            try run(["absent": "library.playlist.remove"])
            try run(["on": "playback.play", "text": "青鸟"])
        }

        #if os(macOS)
        func verifyOverlayCanReopen() throws {
            let close = try element("desktop.close")
            let line = try element("desktop.line")
            let lyric = label(line)
            try press(close)
            try wait("floating lyrics hidden") { !close.exists || !close.isHittable }
            try press(element("lyrics.desktop"))
            try wait("floating lyrics reopened") {
                close.exists && close.isHittable && line.exists && self.label(line) == lyric
            }
        }
        #endif

        private func wait(_ label: String, timeout: TimeInterval = 15, for condition: () -> Bool) throws {
            let deadline = Date().addingTimeInterval(timeout)
            repeat {
                if condition() { return }
                RunLoop.current.run(until: Date().addingTimeInterval(0.15))
            } while Date() < deadline
            throw Issue.timeout(label)
        }

        private func byID(_ id: String, index: Int = 0) -> XCUIElement {
            let items = app.descendants(matching: .any).matching(identifier: id)
            return items.element(boundBy: index)
        }
        private func element(_ id: String, _ index: Int = 0) throws -> XCUIElement {
            let item = byID(id, index: index)
            if id == "confirm" {
                let button = app.buttons["确定"].firstMatch
                try wait(id) { item.exists || button.exists }
                return item.exists ? item : button
            }
            try wait(id) { item.exists }
            return item
        }

        private func label(_ item: XCUIElement) -> String {
            var parts = [item.label, item.value as? String ?? ""]
            #if os(macOS)
            parts.append(item.title)
            #endif
            return parts.filter { !$0.isEmpty }.joined(separator: " ")
        }
        private func includes(_ value: String) -> Bool {
            let match = NSPredicate(format: "identifier == %@ OR label CONTAINS %@ OR value == %@", value, value, value)
            return app.descendants(matching: .any).matching(match).firstMatch.exists
        }
        private func number(_ item: XCUIElement) -> Double {
            let text = item.label.isEmpty ? (item.value as? String ?? "") : item.label
            let fields = text.trimmingCharacters(in: CharacterSet.whitespaces.union(CharacterSet(charactersIn: "%")))
                .split(separator: ":")
            guard !fields.isEmpty else { return .nan }
            return fields.reduce(0) { $0 * 60 + (Double($1) ?? .nan) }
        }
        private func selected(_ item: XCUIElement) -> Bool? {
            if let value = item.value as? NSNumber { return value.boolValue }
            switch (item.value as? String)?.lowercased() {
            case "1", "on", "开启", "打开": return true
            case "0", "off", "关闭": return false
            default: return nil
            }
        }
        private func press(_ item: XCUIElement) throws {
            try wait("enabled \(item.identifier)") { item.exists && item.isEnabled }
            #if os(macOS)
            try reveal(item)
            item.click()
            #else
            item.tap()
            #endif
        }

        #if os(macOS)
        private func reveal(_ item: XCUIElement) throws {
            guard !item.isHittable, !item.identifier.isEmpty else { return }
            // XCUITest may try to click a short horizontal scroller entirely
            // outside its parent. Scroll the outer page first, then let XCTest
            // handle any horizontal movement on the now-visible row.
            let ancestors = app.scrollViews.containing(.any, identifier: item.identifier)
            guard let page = ancestors.allElementsBoundByIndex.max(by: {
                $0.frame.height < $1.frame.height
            }) else { return }
            for _ in 0..<12 {
                if item.isHittable { return }
                let viewport = page.frame.intersection(app.windows.firstMatch.frame)
                guard !viewport.isEmpty else { break }
                let center = item.frame.midY
                let distance = viewport.midY - center
                if abs(distance) < 8 { break }
                let limit = max(48, viewport.height * 0.7)
                page.scroll(byDeltaX: 0, deltaY: max(-limit, min(limit, distance)))
                RunLoop.current.run(until: Date().addingTimeInterval(0.15))
            }
        }
        #endif

        private func replace(_ control: XCUIElement, _ text: String) throws {
            // On macOS a SwiftUI TextEditor can expose its surrounding
            // NSScrollView as the tagged element. Focus the actual editor.
            let editor = control.textViews.firstMatch
            let field = control.elementType == .scrollView && editor.exists ? editor : control
            try press(field)
            #if os(macOS)
            field.typeKey("a", modifierFlags: .command)
            #else
            if let old = field.value as? String, !old.isEmpty, old != field.placeholderValue {
                field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: old.count))
            }
            #endif
            field.typeText(text)
            #if os(iOS)
            let id = field.identifier
            if id.hasPrefix("dav.") || id.hasPrefix("auth.") {
                field.typeText("\n")
                try wait("keyboard dismissed after \(id)") { !self.app.keyboards.firstMatch.exists }
            }
            #endif
        }

        func run(_ step: [String: Any]) throws {
            let index = step["index"] as? Int ?? 0
            if let id = step["tap"] as? String {
                #if os(macOS)
                if id == "playback.fullscreen", normalFrame == nil { normalFrame = app.windows.firstMatch.frame }
                #endif
                try press(element(id, index))
            } else if let id = step["input"] as? String, let text = step["value"] as? String {
                try replace(element(id, index), text)
            } else if let id = step["adjust"] as? String, let fraction = step["fraction"] as? Double {
                let slider = try element(id, index)
                #if os(macOS)
                try reveal(slider)
                slider.coordinate(withNormalizedOffset: CGVector(dx: fraction, dy: 0.5)).click()
                #else
                // SwiftUI tracks may round accessibility increments. Drag the
                // thumb along the actual track and verify the displayed value
                // in the following scenario step, using the original tolerance.
                if !slider.isHittable { app.swipeUp() }
                try wait("visible \(id)") { slider.isHittable }
                let frame = slider.frame
                let radius = min(16, frame.height / 2)
                let start = slider.coordinate(withNormalizedOffset: .zero)
                func thumb(_ fraction: CGFloat) -> XCUICoordinate {
                    let x = radius + fraction * (frame.width - 2 * radius)
                    return start.withOffset(CGVector(dx: x, dy: frame.height / 2))
                }
                let initial = slider.normalizedSliderPosition
                guard (0...1).contains(initial) else { throw Issue.invalid("slider value \(id)") }
                thumb(initial).press(forDuration: 0.15, thenDragTo: thumb(CGFloat(fraction)))
                #endif
            } else if let id = step["platform"] as? String {
                try platform(id)
            } else if let id = step["window"] as? String {
                try window(id)
            } else if let id = step["on"] as? String {
                let item = try element(id, index)
                try wait("value of \(id) at \(index)") {
                    guard item.exists else { return false }
                    if let match = step["text"] as? String {
                        return self.label(item).contains(match) ||
                            item.staticTexts.allElementsBoundByIndex.contains { self.label($0).contains(match) }
                    }
                    if let active = step["selected"] as? Bool { return self.selected(item) == active }
                    if let value = step["number"] as? Double, let tolerance = step["tolerance"] as? Double {
                        return abs(self.number(item) - value) <= tolerance
                    }
                    return false
                }
            } else if let value = step["expect"] as? String {
                try wait(value) { self.includes(value) }
            } else if let value = step["absent"] as? String {
                try wait("removed \(value)") { !self.includes(value) }
            } else { throw Issue.invalid("unsupported action") }
        }

        private func platform(_ id: String) throws {
            switch id {
            case "playback.restore":
                app.terminate()
                app.launch()
                try waitForLoad()
            case "playback.background":
                let prior = number(try element("player.position"))
                guard prior.isFinite else { throw Issue.invalid("initial time") }
                #if os(macOS)
                app.typeKey("h", modifierFlags: .command)
                #else
                XCUIDevice.shared.press(.home)
                #endif
                try wait("background") { self.app.state == .runningBackground }
                RunLoop.current.run(until: Date().addingTimeInterval(2.6))
                app.activate()
                let time = try element("player.position")
                guard number(time) >= prior + 2 else { throw Issue.invalid("background time did not advance") }
            case "playback.system":
                #if os(macOS)
                // The same system-defined Play/Pause events as a media keyboard.
                // Let the Now Playing service pick up this application's
                // playback state before posting the first hardware event.
                RunLoop.current.run(until: Date().addingTimeInterval(0.6))
                for event in [0xA00, 0xB00] {
                    let key = try XCTUnwrap(NSEvent.otherEvent(with: .systemDefined, location: .zero,
                        modifierFlags: NSEvent.ModifierFlags(rawValue: UInt(event)), timestamp: ProcessInfo.processInfo.systemUptime,
                        windowNumber: 0, context: nil, subtype: 8, data1: (16 << 16) | event, data2: -1))
                    try XCTUnwrap(key.cgEvent).post(tap: .cghidEventTap)
                    RunLoop.current.run(until: Date().addingTimeInterval(0.08))
                }
                #else
                let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
                // Use the screen edge, not the application's safe area. A
                // long swipe can skip the first Control Center page on iOS 18+.
                let start = springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.005))
                let end = springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.38))
                start.press(forDuration: 0.1, thenDragTo: end)
                let selector = NSPredicate(format: "label IN %@ OR identifier IN %@ OR label BEGINSWITH %@ OR label BEGINSWITH %@", argumentArray: [
                    ["暂停", "Pause", "播放/暂停", "播放或暂停", "Play/Pause", "Play or Pause"],
                    ["Pause", "play-pause-button", "PlayPauseButton", "PlayPause", "playPauseButton"],
                    "Pause,", "暂停，"
                ])
                var pause: XCUIElement?
                try wait("system pause button") {
                    pause = springboard.buttons.matching(selector).allElementsBoundByIndex.first {
                        $0.isEnabled && $0.isHittable
                    }
                    return pause != nil
                }
                try XCTUnwrap(pause).tap()
                let bottom = springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.99))
                bottom.press(forDuration: 0.1, thenDragTo: start)
                app.activate()
                #endif
            default: throw Issue.invalid(id)
            }
        }

        private func window(_ state: String) throws {
            #if os(macOS)
            let window = app.windows.firstMatch
            try wait(state) {
                switch state {
                case "hidden":
                    return self.app.state != .notRunning && (!window.exists || !window.isHittable)
                case "fullscreen":
                    return window.exists && NSScreen.screens.contains {
                        abs($0.frame.width - window.frame.width) < 2 && abs($0.frame.height - window.frame.height) < 2
                    }
                case "normal":
                    guard window.exists, let original = self.normalFrame else { return false }
                    return abs(window.frame.width - original.width) < 2 && abs(window.frame.height - original.height) < 2
                default: return false
                }
            }
            #else
            throw Issue.invalid(state)
            #endif
        }
    }
}
