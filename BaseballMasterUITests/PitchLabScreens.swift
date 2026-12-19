import XCTest

@MainActor final class PitchLabScreens: XCTestCase {
    private let app = XCUIApplication()

    private func button(_ id: String) -> XCUIElement {
        let item = app.buttons["pitch-" + id].firstMatch
        XCTAssertTrue(item.exists || item.waitForExistence(timeout: 7), "Missing \(id)")
        return item
    }

    private func tap(_ id: String) {
        let item = button(id)
        XCTAssertTrue(item.isEnabled, "\(id) is disabled")
        item.tap()
    }

    private func visible(_ text: String) {
        let element = app.staticTexts[text].firstMatch
        XCTAssertTrue(element.exists || element.waitForExistence(timeout: 7), "Missing \(text)")
    }

    private func label(_ id: String, _ expected: String) {
        let item = app.staticTexts["pitch-" + id].firstMatch
        XCTAssertTrue(item.exists || item.waitForExistence(timeout: 7), "Missing \(id)")
        XCTAssertEqual(item.label, expected)
    }

    private func shot(_ name: String) {
        Thread.sleep(forTimeInterval: 0.55)
        let file = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
        file.name = "pitch-" + name
        file.lifetime = .keepAlways
        add(file)
    }

    func testOfflineScoring() {
        continueAfterFailure = false
        app.launchArguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        visible("3 局上")
        visible("坏球 3")
        visible("好球 1")
        visible("出局 1")
        label("away-score", "1")
        label("home-score", "2")
        shot("ready")
        tap("ball")
        visible("第四坏球，跑者怎么进垒？")
        shot("decision")
        tap("cancel")
        visible("坏球 3")
        label("away-score", "1")
        tap("ball")
        tap("walk-fourthBallWP")
        label("last-runs", "得 2 分")
        label("away-score", "3")
        shot("wild")
        tap("correct")
        tap("walk-ball")
        visible("核对改判")
        label("away-score", "3")
        shot("review")
        tap("cancel")
        label("away-score", "3")
        tap("correct")
        tap("walk-ball")
        tap("confirm-correction")
        visible("已改判")
        label("away-score", "2")
        label("last-runs", "得 1 分")
        XCTAssertTrue(button("undo").label.contains("撤销改判"))
        shot("corrected")
        tap("undo")
        visible("已撤销改判")
        label("away-score", "3")
        tap("redo")
        visible("已重做")
        label("away-score", "2")
        tap("calledStrike")
        visible("好球 1")
        label("away-score", "2")
        XCTAssertFalse(app.buttons["pitch-redo"].firstMatch.exists)
        shot("next")

        tap("examples")
        tap("switch-timing")
        visible("5 局上")
        visible("出局 2")
        tap("third-out")
        XCTAssertFalse(button("confirm-tag").isEnabled)
        tap("before-3-no")
        tap("before-2-yes")
        visible("二垒跑者不能先于三垒跑者得分，请核对顺序。")
        XCTAssertFalse(button("confirm-tag").isEnabled)
        tap("before-3-yes")
        tap("before-2-no")
        XCTAssertTrue(button("confirm-tag").isEnabled)
        shot("timing")
        tap("confirm-tag")
        visible("5 局下")
        visible("出局 0")
        label("away-score", "3")
        tap("undo")
        tap("third-out")
        app.segmentedControls.buttons["二垒封杀"].firstMatch.tap()
        tap("confirm-force")
        visible("5 局下")
        label("away-score", "2")

        tap("examples")
        tap("switch-walkoff")
        visible("6 局下")
        tap("quick-single")
        label("home-score", "4")
        XCTAssertTrue(button("confirm").isEnabled)
        XCTAssertFalse(app.buttons["pitch-ball"].firstMatch.exists)
        shot("walkoff")
        tap("confirm")
        visible("终场")
        visible("海鹰获胜")
        shot("final")
        tap("reopen")
        tap("confirm-reopen")
        visible("已重新开启比赛")
        label("home-score", "4")
        shot("reopened")
        tap("ball")
        visible("坏球 1")

        tap("examples")
        tap("switch-loaded")
        visible("3 局上")
        visible("好球 1")
        label("away-score", "2")
        tap("undo")
        tap("undo")
        tap("undo")
        visible("坏球 3")
        tap("ball")
        tap("walk-fourthBallPB")
        visible("四坏保送 · 捕逸")
        label("last-runs", "得 2 分")
        label("away-score", "3")
    }
}
