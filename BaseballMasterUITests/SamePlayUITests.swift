import XCTest

final class SamePlayUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func reveal(_ element: XCUIElement) {
        if !element.exists { XCTAssertTrue(element.waitForExistence(timeout: 5)) }
        let scrollContent = ["action-", "follow-", "remove-follow-up-", "runner-destination-", "runner-pitch"]
            .contains { element.identifier.hasPrefix($0) }
        for _ in 0..<8 {
            if element.isHittable && (!scrollContent || (element.frame.minY > 140 && element.frame.maxY < app.frame.maxY - 105)) { break }
            let above = element.frame.midY < app.frame.midY
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: above ? 0.35 : 0.70))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: above ? 0.65 : 0.40))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        XCTAssertTrue(element.isHittable, element.debugDescription)
    }

    private func tap(_ element: XCUIElement) {
        reveal(element)
        element.tap()
    }

    private func press(_ identifier: String) {
        tap(app.buttons[identifier].firstMatch)
    }

    private func choose(_ identifier: String, _ label: String) {
        press(identifier)
        let choice = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
        XCTAssertTrue(choice.waitForExistence(timeout: 4))
        choice.tap()
    }

    private func startPractice(_ method: String) {
        app.launchArguments = ["--practice-preview", "-showPracticeGuidance", "NO"]
        app.launch()
        tap(app.segmentedControls["recording-method-picker"].buttons[method])
        press("start-practice-inning")
        press("ball-in-play")
        if app.buttons["确认开赛"].waitForExistence(timeout: 1) { app.buttons["确认开赛"].tap() }
    }

    private func assertSummary(_ fragments: String...) {
        let summary = app.staticTexts["follow-summary-0"].firstMatch
        reveal(summary)
        for fragment in fragments { XCTAssertTrue(summary.label.contains(fragment), summary.label) }
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = fragments.joined(separator: "-")
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func assertPitchCount(_ count: Int) {
        XCTAssertTrue(app.buttons["ball-in-play"].waitForExistence(timeout: 5))
        let pitcher = app.descendants(matching: .any)["current-pitcher"].firstMatch
        XCTAssertTrue(pitcher.label.contains("本场已投 \(count) 球"), pitcher.label)
    }

    func testPassedBallCanRemoveAndReassignThrowingErrorToThirdBaseman() {
        app.launchArguments = ["--situation-compound-preview"]
        app.launch()
        press("open-runner-events")
        press("runner-event-捕逸 PB")
        press("add-follow-up")
        assertSummary("传三垒", "E2", "三垒 → 得分")
        press("remove-follow-up-0")
        XCTAssertTrue(app.buttons["runner-destination-到三垒"].isSelected)
        press("add-follow-up")
        choose("action-kind-0", "接球失误")
        assertSummary("责任人待确认")
        choose("action-receiver-0", "三垒手")
        assertSummary("接球失误", "E5")
        press("confirm-runners")
        assertPitchCount(1)
    }

    func testBasicSingleWithErrorEndsOnThird() {
        startPractice("基础版")
        press("arrival-到一垒")
        press("hit-continuation")
        choose("action-error-0", "右外野手")
        choose("follow-0-0", "三垒")
        assertSummary("E9", "一垒 → 三垒")
        press("confirm-runners")
        assertPitchCount(1)
    }

    func testProSingleWithErrorReopensAsOnePlay() {
        startPractice("Pro 版")
        press("quick-outcome-1B")
        press("contact-type-hardGround")
        app.otherElements["contact-field"].coordinate(withNormalizedOffset: CGVector(dx: 0.78, dy: 0.32)).tap()
        press("situation-fielder-9")
        press("add-follow-up")
        choose("action-error-0", "右外野手")
        choose("follow-0-0", "三垒")
        assertSummary("E9", "一垒 → 三垒")
        press("confirm-situation-play")
        assertPitchCount(1)
        press("amend-situation-play")
        assertSummary("E9", "一垒 → 三垒")
        press("confirm-situation-play")
        assertPitchCount(1)
    }

    func testCatcherPickoffCanAmendLastPitchWithoutAddingAnotherPitch() {
        app.launchArguments = ["--situation-compound-preview"]
        app.launch()
        press("pitch-坏球")
        press("open-runner-events")
        press("runner-event-失误进垒")
        press("runner-destination-得分")
        press("add-pickoff")
        choose("runner-pitch", "补入上一球")
        assertSummary("捕手传二垒牵制", "E2", "二垒 → 三垒 → 得分")
        press("confirm-runners")
        assertPitchCount(2)
    }
}
