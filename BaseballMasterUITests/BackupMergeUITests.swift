import XCTest

final class BackupMergeUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    private func launch(_ arguments: String...) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--backup-merge-preview"] + arguments
        app.launch()
        XCTAssertTrue(app.buttons["confirm-merge-backup"].waitForExistence(timeout: 12), app.debugDescription)
        return app
    }

    private func capture(_ name: String, in app: XCUIApplication) {
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = name
        screenshot.lifetime = .keepAlways
        add(screenshot)
    }

    private func control(_ prefix: String, in app: XCUIApplication, type: XCUIElement.ElementType = .switch) -> XCUIElement {
        let query = app.descendants(matching: type).matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix))
        let element = query.firstMatch
        for _ in 0..<4 {
            if element.waitForExistence(timeout: 1), element.isHittable { return element }
            app.swipeUp()
        }
        XCTFail("无法找到 \(prefix) · \(app.debugDescription)")
        return element
    }

    private func tapSwitch(_ element: XCUIElement) {
        // SwiftUI reports the full label and the trailing UISwitch as one accessibility frame.
        let dx = max(0.5, 1 - 24 / max(1, element.frame.width))
        element.coordinate(withNormalizedOffset: CGVector(dx: dx, dy: 0.5)).tap()
    }

    private func finish(_ app: XCUIApplication, expecting counts: String) {
        let done = app.alerts["合并完成"].buttons["完成"]
        XCTAssertTrue(done.waitForExistence(timeout: 8), app.debugDescription)
        done.tap()
        check(app, counts: counts)
    }

    private func check(_ app: XCUIApplication, counts: String) {
        let result = app.staticTexts["fixture-merge-counts"]
        XCTAssertTrue(result.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertEqual(result.label, counts)
    }

    func testOnlyNewGameSelectedAndCancelWritesNothing() {
        let app = launch()
        XCTAssertTrue(app.buttons["confirm-merge-backup"].label.contains("新增 1 场"))
        capture("合并预览 · 只预选新比赛", in: app)
        let game = control("merge-game-", in: app)
        XCTAssertEqual(game.value as? String, "1")
        tapSwitch(game)
        XCTAssertFalse(app.buttons["confirm-merge-backup"].isEnabled)
        app.buttons["cancel-merge-backup"].tap()
        check(app, counts: "比赛 1 · 个人记录 0 · 备份 0")
    }

    func testNewGameAndOptionalPersonalRecordCommitOnce() {
        let app = launch()
        let record = control("merge-record-", in: app)
        XCTAssertEqual(record.value as? String, "0")
        tapSwitch(record)
        let confirm = app.buttons["confirm-merge-backup"]
        XCTAssertTrue(confirm.label.contains("个人记录 1 条"))
        capture("合并预览 · 独立个人记录", in: app)
        confirm.tap()
        finish(app, expecting: "比赛 2 · 个人记录 1 · 备份 1")
    }

    func testChangedSourceBlocksCommit() {
        let app = launch("--merge-stale-file")
        app.buttons["confirm-merge-backup"].tap()
        let alert = app.alerts["未合并"]
        XCTAssertTrue(alert.waitForExistence(timeout: 8), app.debugDescription)
        XCTAssertTrue(alert.staticTexts["预览后备份文件已更改，请重新打开核对。"].exists)
        alert.buttons["关闭预览"].tap()
        check(app, counts: "比赛 1 · 个人记录 0 · 备份 0")
    }

    func testCompareAndConfirmTwoDifferentGames() {
        let app = launch("--merge-distinct")
        let confirm = app.buttons["confirm-merge-backup"]
        XCTAssertFalse(confirm.isEnabled)
        control("compare-merge-", in: app, type: .button).tap()
        let bar = app.navigationBars["对比两份记录"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertTrue(app.staticTexts["二号球场"].exists)
        XCTAssertTrue(app.staticTexts["一号球场"].exists)
        capture("同队同时间 · 比较两场赛程", in: app)
        bar.buttons.firstMatch.tap()
        tapSwitch(control("distinct-merge-", in: app))
        app.alerts.buttons["确认为另一场"].tap()
        XCTAssertTrue(confirm.label.contains("新增 1 场"))
        confirm.tap()
        finish(app, expecting: "比赛 2 · 个人记录 0 · 备份 1")
    }

    func testSameNameTeamThenPlayerRequireSeparateDecisions() {
        let app = launch("--merge-identity")
        let confirm = app.buttons["confirm-merge-backup"]
        XCTAssertFalse(confirm.isEnabled)
        let link = app.buttons.matching(NSPredicate(format: "label BEGINSWITH '关联到' OR identifier BEGINSWITH 'merge-link-'")).firstMatch
        control("merge-team-", in: app, type: .button).tap()
        XCTAssertTrue(link.waitForExistence(timeout: 5), app.debugDescription)
        link.tap()
        let player = control("merge-player-", in: app, type: .button)
        XCTAssertFalse(confirm.isEnabled)
        capture("同名球队和球员 · 等待确认球员", in: app)
        player.tap()
        XCTAssertTrue(link.waitForExistence(timeout: 5), app.debugDescription)
        link.tap()
        XCTAssertTrue(confirm.label.contains("新增 1 场"))
        confirm.tap()
        finish(app, expecting: "比赛 1 · 个人记录 0 · 备份 1")
        XCTAssertEqual(app.staticTexts["fixture-merge-identity"].label, "沿用本机球队和球员")
    }

    func testContinuationRequiresLeavingActiveGameAndSecondConfirmation() {
        let app = launch("--merge-continue")
        let confirm = app.buttons["confirm-merge-backup"]
        XCTAssertFalse(confirm.isEnabled)
        control("leave-merge-", in: app, type: .button).tap()
        app.alerts.buttons["退出并重新核对"].tap()
        let update = control("continue-merge-", in: app)
        XCTAssertEqual(update.value as? String, "0")
        XCTAssertFalse(confirm.isEnabled)
        tapSwitch(update)
        XCTAssertTrue(confirm.label.contains("接续 1 场"))
        confirm.tap()
        let choice = app.alerts.buttons["确认接续并合并"]
        XCTAssertTrue(choice.waitForExistence(timeout: 5))
        capture("同场续记 · 二次确认", in: app)
        app.alerts.buttons["取消"].tap()
        confirm.tap()
        choice.tap()
        finish(app, expecting: "比赛 1 · 个人记录 0 · 备份 1")
        XCTAssertEqual(app.staticTexts["fixture-merge-strikes"].label, "好球 1")
    }
}
