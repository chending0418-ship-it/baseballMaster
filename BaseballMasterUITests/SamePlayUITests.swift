import XCTest

final class SamePlayUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func reveal(_ element: XCUIElement) {
        XCTAssertTrue(element.waitForExistence(timeout: 5))
        let tracked = ["action-", "follow-", "remove-follow-up-", "runner-destination-", "runner-pitch",
                       "add-follow-up", "add-pickoff"].contains { element.identifier.hasPrefix($0) }
        app.revealScoringControl(element, inEditor: tracked)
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


extension XCUIApplication {
    /// SwiftUI may report a button behind a safeAreaInset as hittable. Use
    /// the sheet's actual bounds and footer, including the iPad form sheet.
    func revealScoringControl(_ element: XCUIElement, inEditor: Bool, lazyID: String? = nil,
                              file: StaticString = #filePath, line: UInt = #line) {
        let id = lazyID ?? element.identifier
        let dockedSubmit = id == "confirm-situation-play" && otherElements["docked-situation-editor"].exists
        if !inEditor && !dockedSubmit && element.isHittable { return }
        let screen = frame
        let scroll = scrollViews.containing(.any, identifier: id).firstMatch
        let viewport = inEditor && scroll.exists ? scroll.frame.intersection(screen) : screen
        var top = viewport.minY + 76
        var bottom = viewport.maxY - (dockedSubmit ? 80 : 12)
        if inEditor {
            let confirm = buttons["confirm-runners"].firstMatch
            if confirm.exists {
                top = viewport.minY + 106
                bottom = min(bottom, confirm.frame.minY - 8)
            } else {
                let save = buttons["confirm-situation-play"].firstMatch
                if save.exists { bottom = min(bottom, save.frame.minY - 40) }
            }
        }
        let middle = (top + bottom) / 2
        let offset = min(140, max(30, (bottom - top) * 0.20))
        for _ in 0..<8 {
            let found = lazyID == nil || element.exists
            let rect = found ? element.frame : CGRect(x: viewport.midX, y: bottom + 1, width: 0, height: 0)
            if found && element.isHittable && ((!inEditor && !dockedSubmit) || (rect.midY >= top && rect.midY <= bottom)) { return }
            let x = min(0.85, max(0.15, (rect.midX - screen.minX) / screen.width))
            let distance = rect.midY < middle ? -offset : offset
            let start = coordinate(withNormalizedOffset: CGVector(dx: x, dy: (middle + distance - screen.minY) / screen.height))
            let end = coordinate(withNormalizedOffset: CGVector(dx: x, dy: (middle - distance - screen.minY) / screen.height))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        XCTFail("Control outside visible content (y \(top)...\(bottom)): \(element.debugDescription)", file: file, line: line)
    }
}
