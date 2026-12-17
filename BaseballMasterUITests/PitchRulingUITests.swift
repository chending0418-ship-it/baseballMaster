import XCTest

/// Seed a double, optionally followed by two intentional walks and three
/// balls. Each tested play goes through the native iPhone and iPad controls.
final class PitchRulingUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func launch(loaded: Bool = false) {
        app.launchArguments = ["--situation-compound-preview"] + (loaded ? ["--pitch-ruling-loaded"] : [])
        app.launch()
    }

    private func press(_ identifier: String) {
        let element = app.buttons[identifier].firstMatch
        let editorItem = ["pitch-ruling", "runner-destination-", "pitch-route-", "runner-pitch"].contains { identifier.hasPrefix($0) }
        // SwiftUI materializes the destination grid lazily below the diamond.
        // Scroll it into view before asking XCTest to resolve individual cells.
        if !editorItem && !element.exists { XCTAssertTrue(element.waitForExistence(timeout: 6), identifier) }
        app.revealScoringControl(element, inEditor: editorItem, lazyID: editorItem ? identifier : nil)
        element.tap()
    }

    private func choose(_ label: String) {
        press("pitch-ruling")
        let item = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 4), label)
        item.tap()
    }

    private func confirm(_ name: String, pitches: Int) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
        press("confirm-runners")
        XCTAssertTrue(app.buttons["ball-in-play"].waitForExistence(timeout: 6))
        let pitcher = app.descendants(matching: .any)["current-pitcher"].firstMatch
        XCTAssertTrue(pitcher.label.contains("本场已投 \(pitches) 球"), pitcher.label)
    }

    private func base(_ number: Int, occupied: Bool) {
        let key = "base-\(number)-" + (occupied ? "occupied" : "empty")
        XCTAssertTrue(app.descendants(matching: .any)[key].firstMatch.waitForExistence(timeout: 5), key)
    }

    func testFourthBallWildPitchAfterForcedWalk() {
        launch(loaded: true)
        base(1, occupied: true)
        base(2, occupied: true)
        base(3, occupied: true)
        press("open-special-events")
        press("special-fourth-ball")
        press("runner-base-二垒")
        choose("暴投 WP")
        press("runner-destination-得分")
        confirm("C02-满垒四坏暴投", pitches: 5)
        base(1, occupied: true)
        base(2, occupied: true)
        base(3, occupied: false)
    }

    func testDroppedThirdStrikeThrowToFirst() {
        launch()
        for _ in 0..<2 { press("pitch-看振") }
        press("open-special-events")
        press("special-dropped-third")
        choose("捡球后打者出局")
        press("runner-base-二垒")
        press("runner-destination-到三垒")
        confirm("C03-第三好球捕手传一垒", pitches: 4)
        base(1, occupied: false)
        base(2, occupied: false)
        base(3, occupied: true)
    }

    func testIntentionalWalkStillAcceptsTheWholeRow() {
        launch()
        press("open-special-events")
        let walk = app.buttons["special-ibb"].firstMatch
        XCTAssertTrue(walk.waitForExistence(timeout: 6))
        walk.coordinate(withNormalizedOffset: CGVector(dx: 0.74, dy: 0.5)).tap()
        base(1, occupied: true)
        base(2, occupied: true)
        XCTAssertFalse(walk.exists)
    }

    func testRepeatedRundownRouteDoesNotCountPitch() {
        launch()
        press("open-runner-events")
        press("runner-event-投手牵制与夹杀")
        choose("转向下一垒被杀")
        for position in [6, 5, 6] { press("pitch-route-\(position)") }
        confirm("C06-投手牵制连续夹杀", pitches: 1)
        base(2, occupied: false)
    }

    func testCatcherThrowsOutRunnerOnLooseBall() {
        launch()
        press("open-runner-events")
        press("runner-event-漏球后传杀")
        press("pitch-route-5")
        press("runner-pitch")
        let choice = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "本球坏球")).firstMatch
        XCTAssertTrue(choice.waitForExistence(timeout: 4))
        choice.tap()
        confirm("C01-漏球后传杀", pitches: 2)
        base(2, occupied: false)
    }
}

extension PitchRulingUITests {
    func testCustomBalkAllowsEarnedRunWhileBatterContinues() {
        launch(loaded: true)
        press("open-special-events")
        press("special-violations")
        press("violation-category-投手")
        press("custom-violation-投手犯规")
        let stepper = app.steppers["violation-earned-runs"].firstMatch
        XCTAssertTrue(stepper.waitForExistence(timeout: 5))
        if !stepper.isHittable { app.swipeUp() }
        XCTAssertTrue(stepper.isEnabled)
        XCTAssertFalse(app.staticTexts["打击结果"].exists)
        stepper.buttons.element(boundBy: 1).tap()
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "投手犯规-打席继续与自责分"
        shot.lifetime = .keepAlways
        add(shot)
        press("confirm-custom-violation")
        XCTAssertTrue(app.buttons["ball-in-play"].waitForExistence(timeout: 6))
        base(3, occupied: true)
    }
}

extension PitchRulingUITests {
    func testCancelledDoubleRestoresBatterBeforeAwardingFirst() {
        launch()
        base(2, occupied: true)
        press("open-special-events")
        press("special-violations")
        press("violation-category-捕手")
        press("custom-violation-捕手干扰打击")
        let previous = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "上一比赛结果")).firstMatch
        XCTAssertTrue(previous.waitForExistence(timeout: 5))
        previous.tap()
        let cancel = app.buttons["取消上一比赛结果"].firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        cancel.tap()
        press("confirm-custom-violation")
        XCTAssertTrue(app.buttons["ball-in-play"].waitForExistence(timeout: 6))
        base(2, occupied: false)
        base(1, occupied: true)
    }
}
