import XCTest

final class BattingRulingUITests: XCTestCase {
    private let app = XCUIApplication()

    private func start(_ method: String) {
        continueAfterFailure = false
        app.launchArguments = ["--practice-preview", "-showPracticeGuidance", "NO"]
        app.launch()
        app.segmentedControls["recording-method-picker"].buttons[method].tap()
        press("start-practice-inning")
        press("ball-in-play")
        if app.buttons["确认开赛"].waitForExistence(timeout: 1) { app.buttons["确认开赛"].tap() }
    }

    private func reveal(_ element: XCUIElement) {
        XCTAssertTrue(element.waitForExistence(timeout: 6))
        app.revealScoringControl(element, inEditor: element.identifier.hasPrefix("batting-"))
    }

    private func press(_ id: String) {
        let button = app.buttons[id].firstMatch
        reveal(button)
        button.tap()
    }

    private func selectCall(_ title: String) {
        press("batting-ruling")
        select("batting-call", title)
    }

    private func select(_ identifier: String, _ title: String) {
        press(identifier)
        let option = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
        XCTAssertTrue(option.waitForExistence(timeout: 4))
        option.tap()
    }

    private func preview(_ fragments: String...) {
        let awarded = app.staticTexts["batting-awarded-preview"].firstMatch
        reveal(awarded)
        for fragment in fragments { XCTAssertTrue(awarded.label.contains(fragment), awarded.label) }
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = fragments.joined(separator: "-")
        screenshot.lifetime = .keepAlways
        add(screenshot)
    }

    private func pitches(_ count: Int) {
        XCTAssertTrue(app.buttons["ball-in-play"].waitForExistence(timeout: 5))
        let pitcher = app.descendants(matching: .any)["current-pitcher"].firstMatch
        XCTAssertTrue(pitcher.label.contains("本场已投 \(count) 球"), pitcher.label)
    }

    func testBasicCatchInterferenceKeepsThirdRunnerAndAwardsBatterFirst() {
        start("基础版")
        press("arrival-到三垒")
        press("cause-正常打上垒")
        pitches(1)
        press("ball-in-play")
        press("arrival-打者出局")
        press("cause-接杀后跑者得分")
        selectCall("接受捕手干扰判罚")
        preview("停留", "到一垒")
        press("confirm-runners")
        pitches(2)
    }

    func testBasicSacrificeBuntErrorRequiresFielderAndRecordsOnePitch() {
        start("基础版")
        press("arrival-到一垒")
        press("cause-正常打上垒")
        pitches(1)
        press("ball-in-play")
        press("arrival-到一垒")
        press("cause-触击后失误上垒")
        select("batting-fielder-失误责任", "投手")
        let call = app.buttons["batting-ruling"].firstMatch
        reveal(call)
        XCTAssertTrue(call.label.contains("E1"), call.label)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "牺牲触击成立及投手失误"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        press("confirm-runners")
        pitches(2)
    }

    func testBasicSingleWithNoRunnerCanAddOutOfPlayThrow() {
        start("基础版")
        press("arrival-到一垒")
        press("hit-ruling-review")
        selectCall("内野第一传出界")
        press("confirm-runners")
        let alert = app.alerts["无法保存这次记录"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["知道了"].tap()
        // The same editor and the original pitch must survive a validation error.
        select("batting-fielder-出界传球人", "游击手")
        preview("到二垒")
        press("confirm-runners")
        pitches(1)
    }

    func testProFirstThrowIntoDugoutReopensWithoutAwardingTwice() {
        start("Pro 版")
        press("quick-outcome-1B")
        press("contact-type-hardGround")
        app.otherElements["contact-field"].coordinate(withNormalizedOffset: CGVector(dx: 0.42, dy: 0.35)).tap()
        press("situation-fielder-6")
        press("situation-review-ruling")
        selectCall("内野第一传出界")
        preview("到二垒")
        press("confirm-situation-play")
        pitches(1)
        press("amend-situation-play")
        preview("到二垒")
        press("confirm-situation-play")
        pitches(1)
    }
}
