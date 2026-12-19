import XCTest
import UIKit

@MainActor final class SeasonCScreens: XCTestCase {
    private let app = XCUIApplication()

    private func tap(_ id: String, scroll: Bool = false) {
        let control = app.buttons[id].firstMatch
        guard control.exists || control.waitForExistence(timeout: 8) else { return XCTFail("No button \(id)") }
        if scroll {
            for _ in 0..<4 where !control.isHittable { app.swipeUp() }
            if UIDevice.current.userInterfaceIdiom == .phone { shot("lineup") }
        }
        control.tap()
    }

    private func shot(_ name: String) {
        // Capture the operating system surface after the sheet transition completes.
        Thread.sleep(forTimeInterval: 0.55)
        let file = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
        file.name = "season-" + name
        file.lifetime = .keepAlways
        add(file)
    }

    func testNativeScreensAndFallback() {
        continueAfterFailure = false
        app.launchArguments = ["--season-c-preview", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        XCTAssertTrue(app.buttons["season-filter"].waitForExistence(timeout: 15))
        XCTAssertTrue(app.staticTexts["1 胜 1 负"].waitForExistence(timeout: 4))
        shot("cup")
        let initialFilter = app.buttons["season-filter"].firstMatch.frame
        func verifyFilterPosition() {
            let current = app.buttons["season-filter"].firstMatch.frame
            XCTAssertEqual(current.minX, initialFilter.minX, accuracy: 1)
            XCTAssertEqual(current.minY, initialFilter.minY, accuracy: 1)
            if UIDevice.current.userInterfaceIdiom == .pad {
                XCTAssertLessThan(current.midX, app.frame.midX)
            }
        }
        tap("season-filter")
        XCTAssertTrue(app.buttons["season-apply"].waitForExistence(timeout: 5))
        shot("filter")
        tap("season-clear")
        tap("season-cancel")
        XCTAssertTrue(app.staticTexts["1 胜 1 负"].waitForExistence(timeout: 6))
        tap("season-tournament")
        XCTAssertTrue(app.buttons["season-all"].waitForExistence(timeout: 5))
        shot("tournament")
        tap("season-close")
        tap("season-analysis")
        XCTAssertTrue(app.buttons["season-close"].waitForExistence(timeout: 5))
        shot("analysis")
        tap("season-close")
        tap("season-filter")
        tap("season-clear")
        XCTAssertTrue(app.staticTexts["已选 0 场"].waitForExistence(timeout: 5))
        tap("season-apply")
        XCTAssertTrue(app.staticTexts["还没有勾选比赛"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["全选当前范围"].exists)
        XCTAssertFalse(app.buttons["season-analysis"].exists)
        XCTAssertFalse(app.buttons["season-pdf"].exists)
        shot("empty")
        verifyFilterPosition()
        if UIDevice.current.userInterfaceIdiom == .pad {
            XCTAssertGreaterThan(app.buttons["全选当前范围"].firstMatch.frame.midX, app.frame.midX)
        }
        tap("全选当前范围")
        XCTAssertTrue(app.staticTexts["2 场比赛"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["1 胜 1 负"].exists)
        verifyFilterPosition()
        tap("season-player-林澈", scroll: true)
        XCTAssertTrue(app.staticTexts["击球分布"].waitForExistence(timeout: 5))
        shot("player")
        tap("season-close")
        if !app.buttons["season-team"].isHittable { app.swipeDown() }
        tap("season-tournament")
        tap("season-all")
        XCTAssertTrue(app.staticTexts["2 胜 1 负"].waitForExistence(timeout: 6))
        tap("season-team")
        XCTAssertTrue(app.buttons["season-club-星野"].waitForExistence(timeout: 5))
        shot("teams")
        tap("season-club-星野")
        XCTAssertTrue(app.staticTexts["1 胜 0 负"].waitForExistence(timeout: 6))
        shot("missing")
        tap("season-options")
        if app.buttons["season-disable"].exists { tap("season-disable") } else { tap("查看原版统计") }
        XCTAssertTrue(app.buttons["season-enable"].waitForExistence(timeout: 6))
        tap("season-enable")
        XCTAssertTrue(app.staticTexts["1 胜 0 负"].waitForExistence(timeout: 6))
        app.terminate()
    }
}
