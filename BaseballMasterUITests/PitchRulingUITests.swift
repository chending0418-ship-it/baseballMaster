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

extension PitchRulingUITests {
    /// Runs on the regular home and scoring screens, with the regular on-disk
    /// store. Only seed a game on the disposable simulator created by the runner.
    func testLiveDeskWalkUndoRecoveryAndStrikeout() throws {
        let device = ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] ?? ""
        try XCTSkipUnless(device.hasPrefix("BM-LiveDesk-"), "Run scripts/validation/kmp-apple-live.py on a fresh simulator")
        let arguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
                         "-appAppearance", device.hasPrefix("BM-LiveDesk-dark-") ? "dark" : "light", "--verify-live-scoring"]
        app.launchArguments = arguments + ["--v30-match-fixture", "--v30-match-unstarted"]
        app.launch()
        let game = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "continue-game-")).firstMatch
        XCTAssertTrue(game.waitForExistence(timeout: 12))
        let gameID = game.identifier
        game.tap()

        let pitcher = app.descendants(matching: .any)["current-pitcher"].firstMatch
        let batter = app.descendants(matching: .any)["current-batter"].firstMatch
        func verify(_ count: Int, balls: Int, strikes: Int, outs: Int, bases: Set<Int>, runs: Int = 0) {
            XCTAssertTrue(pitcher.exists || pitcher.waitForExistence(timeout: 6))
            XCTAssertTrue(pitcher.label.contains("本场已投 \(count) 球"), pitcher.label)
            for label in ["\(balls)坏球", "\(strikes)好球", "\(outs)出局"] {
                let indicator = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
                XCTAssertTrue(indicator.exists || indicator.waitForExistence(timeout: 3), label)
            }
            for number in 1...3 {
                let key = "base-\(number)-" + (bases.contains(number) ? "occupied" : "empty")
                XCTAssertTrue(app.descendants(matching: .any)[key].firstMatch.exists, key)
            }
            let scoreboard = app.staticTexts.matching(NSPredicate(format: "label IN %@", ["0", "1", "2", ":"]))
            XCTAssertEqual((0...2).map { scoreboard.element(boundBy: $0).label }, [String(runs), ":", "0"])
        }
        func capture(_ name: String) {
            // Let navigation transitions and the selected runner button settle.
            if ["opening", "decision", "reopened"].contains(name) { Thread.sleep(forTimeInterval: 0.8) }
            let attachment = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation,
                                          uniformTypeIdentifier: "public.png")
            attachment.name = "live-desk-" + name
            attachment.lifetime = .keepAlways
            add(attachment)
        }

        verify(0, balls: 0, strikes: 0, outs: 0, bases: [])
        let firstBatter = batter.label
        capture("opening")
        app.activate()
        press("pitch-坏球")
        let opening = app.alerts["确认双方阵容并开赛？"]
        if !opening.waitForExistence(timeout: 5) {
            // A freshly booted simulator can lose the first touch to SpringBoard.
            // Don't repeat a scoring action. Verify a pristine pre-game first,
            // then open the starting-lineup confirmation via Play Ball instead.
            XCTAssertFalse(app.alerts.firstMatch.exists)
            verify(0, balls: 0, strikes: 0, outs: 0, bases: [])
            press("start-game-clock")
            XCTAssertTrue(opening.waitForExistence(timeout: 6))
            opening.buttons["确认开赛"].tap()
            press("pitch-坏球")
        } else {
            opening.buttons["确认开赛"].tap()
        }
        for action in ["看振", "挥空", "界外", "坏球", "坏球"] { press("pitch-" + action) }
        verify(6, balls: 3, strikes: 2, outs: 0, bases: [])
        capture("full-count")
        press("pitch-坏球")
        verify(7, balls: 0, strikes: 0, outs: 0, bases: [1])
        XCTAssertNotEqual(firstBatter, batter.label)
        capture("first-walk")

        for _ in 0..<2 {
            press("open-special-events")
            press("special-ibb")
        }
        for action in ["看振", "坏球", "坏球", "坏球"] { press("pitch-" + action) }
        verify(11, balls: 3, strikes: 1, outs: 0, bases: [1, 2, 3])
        let cleanup = batter.label
        capture("loaded")
        press("pitch-坏球")
        verify(12, balls: 0, strikes: 0, outs: 0, bases: [1, 2, 3], runs: 1)
        let nextBatter = batter.label
        XCTAssertNotEqual(cleanup, nextBatter)
        capture("walk")
        press("undo-last-play")
        verify(11, balls: 3, strikes: 1, outs: 0, bases: [1, 2, 3])
        XCTAssertEqual(batter.label, cleanup)
        capture("undo")
        press("redo-last-play")
        verify(12, balls: 0, strikes: 0, outs: 0, bases: [1, 2, 3], runs: 1)
        XCTAssertEqual(batter.label, nextBatter)
        capture("redo")
        press("undo-last-play")
        verify(11, balls: 3, strikes: 1, outs: 0, bases: [1, 2, 3])
        press("open-special-events")
        press("special-fourth-ball")
        press("runner-base-二垒")
        choose("暴投 WP")
        press("runner-destination-得分")
        capture("decision")
        press("confirm-runners")
        verify(12, balls: 0, strikes: 0, outs: 0, bases: [1, 2], runs: 2)
        capture("wild")
        let batterAfterWalk = batter.label

        app.terminate()
        app.launchArguments = arguments
        app.launch()
        press(gameID)
        verify(12, balls: 0, strikes: 0, outs: 0, bases: [1, 2], runs: 2)
        XCTAssertEqual(batter.label, batterAfterWalk)
        capture("reopened")
        for _ in 0..<3 { press("pitch-看振") }
        verify(15, balls: 0, strikes: 0, outs: 1, bases: [1, 2], runs: 2)
        XCTAssertNotEqual(batter.label, batterAfterWalk)
        capture("strikeout")
    }
}
