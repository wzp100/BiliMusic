import XCTest

final class BiliMusicUITests: XCTestCase {
    private let app = XCUIApplication(bundleIdentifier: "com.hanversion.bilimusic.ios")

    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launchArguments += [
            "-AppleLanguages", "(zh-Hans)",
            "-AppleLocale", "zh_CN",
        ]
        app.launch()
    }

    func testIOSPlaybackAndNowPlaying() throws {
        let firstTrack = app.buttons.matching(
            NSPredicate(format: "label CONTAINS %@", "绝区零")
        ).firstMatch
        XCTAssertTrue(firstTrack.waitForExistence(timeout: 30), "首页排行榜未加载")
        firstTrack.tap()

        let miniPlayer = app.buttons["ios.miniPlayer.open"]
        XCTAssertTrue(miniPlayer.waitForExistence(timeout: 20), "底部迷你播放器未出现")

        miniPlayer.tap()

        let playButton = app.buttons["nowPlaying.play"]
        XCTAssertTrue(playButton.waitForExistence(timeout: 15), "播放页未打开")
        XCTAssertTrue(app.staticTexts["歌词"].waitForExistence(timeout: 15), "播放页歌词区未出现")

        if playButton.label == "播放" {
            playButton.tap()
        }

        let progress = app.sliders["nowPlaying.progress"]
        XCTAssertTrue(progress.waitForExistence(timeout: 10), "播放进度控件未出现")
        let initialValue = progress.value as? String ?? ""
        let advanced = NSPredicate { object, _ in
            guard let slider = object as? XCUIElement else { return false }
            return (slider.value as? String) != initialValue
        }
        expectation(for: advanced, evaluatedWith: progress)
        waitForExpectations(timeout: 15)

        app.buttons["nowPlaying.close"].tap()
        XCTAssertTrue(miniPlayer.waitForExistence(timeout: 10), "关闭播放页后迷你播放器未恢复")
    }

    func testCaptureDeviceAudioRoute() throws {
        let firstTrack = app.buttons.matching(
            NSPredicate(format: "label CONTAINS %@", "绝区零")
        ).firstMatch
        XCTAssertTrue(firstTrack.waitForExistence(timeout: 30), "首页排行榜未加载")
        firstTrack.tap()

        let miniPlayer = app.buttons["ios.miniPlayer.open"]
        XCTAssertTrue(miniPlayer.waitForExistence(timeout: 20), "底部迷你播放器未出现")
        miniPlayer.tap()

        let playButton = app.buttons["nowPlaying.play"]
        XCTAssertTrue(playButton.waitForExistence(timeout: 15), "播放页未打开")
        if playButton.label == "播放" {
            playButton.tap()
        }

        let route = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS %@", "系统音量")
        ).firstMatch
        XCTAssertTrue(route.waitForExistence(timeout: 15), "未显示音频输出状态")

        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = "DeviceAudioOutput"
        attachment.lifetime = .keepAlways
        add(attachment)

        XCTAssertTrue(route.label.contains("系统音量"))
    }

    func testNowPlayingCompactLayoutScreenshot() throws {
        let firstTrack = app.buttons.matching(
            NSPredicate(format: "label CONTAINS %@", "绝区零")
        ).firstMatch
        XCTAssertTrue(firstTrack.waitForExistence(timeout: 30), "首页排行榜未加载")
        firstTrack.tap()

        let miniPlayer = app.buttons["ios.miniPlayer.open"]
        XCTAssertTrue(miniPlayer.waitForExistence(timeout: 20))
        miniPlayer.tap()

        let playButton = app.buttons["nowPlaying.play"]
        XCTAssertTrue(playButton.waitForExistence(timeout: 15))
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = "NowPlayingCompactLayout"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testIOSPageLayoutsStayInsideScreen() throws {
        let discoverTitle = app.staticTexts["发现新声音"]
        XCTAssertTrue(discoverTitle.waitForExistence(timeout: 30), "发现页 Hero 未加载")
        assertInsideScreen(discoverTitle)
        captureScreen(named: "DiscoverCompactLayout")

        let recommendTab = app.descendants(matching: .any)
            .matching(identifier: "推荐")
            .firstMatch
        XCTAssertTrue(recommendTab.waitForExistence(timeout: 10), "推荐标签页不存在")
        recommendTab.tap()

        let recommendSubtitle = app.staticTexts[
            "来自 B站音乐中心的热歌与新歌，用更接近音乐应用的方式呈现。"
        ]
        XCTAssertTrue(recommendSubtitle.waitForExistence(timeout: 20), "推荐页 Hero 未加载")
        assertInsideScreen(recommendSubtitle)
        captureScreen(named: "RecommendCompactLayout")

        let libraryTab = app.descendants(matching: .any)
            .matching(identifier: "资料库")
            .firstMatch
        XCTAssertTrue(libraryTab.waitForExistence(timeout: 10), "资料库标签页不存在")
        libraryTab.tap()

        let libraryTitle = app.staticTexts["最近播放"]
        XCTAssertTrue(libraryTitle.waitForExistence(timeout: 20), "资料库 Hero 未加载")
        assertInsideScreen(libraryTitle)
        captureScreen(named: "LibraryCompactLayout")
    }

    private func assertInsideScreen(
        _ element: XCUIElement,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        let screen = app.windows.firstMatch.frame
        XCTAssertGreaterThanOrEqual(
            element.frame.minX,
            screen.minX - 1,
            "UI 超出屏幕左侧：\(element.label)",
            file: file,
            line: line
        )
        XCTAssertLessThanOrEqual(
            element.frame.maxX,
            screen.maxX + 1,
            "UI 超出屏幕右侧：\(element.label)",
            file: file,
            line: line
        )
    }

    private func captureScreen(named name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
