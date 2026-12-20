import CryptoKit
import XCTest

/// Exercises the same statistics tab and sheets as a normal launch. The fixture
/// provides saved games, rosters and one named tournament, never screen contents.
@MainActor final class StatisticsScreens: XCTestCase {
    private let app = XCUIApplication()

    private func launch(sharedCup: Bool = false) throws {
        let device = ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] ?? ""
        try XCTSkipUnless(device.hasPrefix("BM-LiveStats-"),
                          "Run scripts/validation/kmp-apple-statistics-live.py on a disposable simulator")
        continueAfterFailure = false
        let fixture = try XCTUnwrap(Bundle(for: type(of: self)).url(forResource: "season", withExtension: "json"))
        app.launchEnvironment["BM_SEASON_FIXTURE"] = String(decoding: try Data(contentsOf: fixture), as: UTF8.self)
        if sharedCup { app.launchEnvironment["BM_SHARED_CUP"] = "1" }
        app.launchArguments = ["--season-c-preview", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        require(app.buttons["stats-team-picker"], timeout: 20)
    }

    private func require(_ element: XCUIElement, timeout: TimeInterval = 6,
                         file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.exists || element.waitForExistence(timeout: timeout),
                      "Missing \(element). \(app.debugDescription)", file: file, line: line)
    }

    private func tap(_ id: String, scroll: Bool = false, file: StaticString = #filePath, line: UInt = #line) {
        let button = app.buttons[id].firstMatch
        if scroll {
            // A partially visible menu can be reported as hittable while its
            // center is still inside the system gesture area.
            let bottom = app.frame.maxY - 44
            for _ in 0..<5 {
                if button.isHittable && button.frame.maxY <= bottom { break }
                app.swipeUp()
            }
        }
        require(button, file: file, line: line)
        XCTAssertTrue(button.isEnabled || button.wait(for: \.isEnabled, toEqual: true, timeout: 5),
                      "Disabled \(id)", file: file, line: line)
        button.tap()
    }

    private func shot(_ name: String) {
        // Allow system sheet animations to finish before preserving the native PNG.
        Thread.sleep(forTimeInterval: 0.6)
        let png = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
        png.name = "stats-live-" + name
        png.lifetime = .keepAlways
        add(png)
    }

    private func record(_ wins: Int, _ losses: Int, _ ties: Int = 0,
                        file: StaticString = #filePath, line: UInt = #line) {
        let label = "\(wins + losses + ties) 场比赛 · \(wins)胜\(losses)负\(ties)平"
        let expected = NSPredicate(format: "identifier == 'stats-team-record' AND label == %@", label)
        require(app.staticTexts.matching(expected).firstMatch, file: file, line: line)
    }

    private func team(_ name: String, capture: Bool = false) {
        tap("stats-team-picker")
        let option = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        require(option)
        if capture { shot("teams") }
        option.tap()
    }

    private func player(average: String, points: Int, capture: Bool = false) {
        tap("stats-player-林澈", scroll: true)
        require(app.staticTexts["击球分布"])
        require(app.staticTexts["\(points) 个落点"])
        require(app.staticTexts[average])
        if capture { shot("player") }
        tap("season-close")
        for _ in 0..<4 {
            if app.buttons["stats-open-game-filter"].isHittable { break }
            app.swipeDown()
        }
    }

    func testStatisticsAndTournamentManagement() throws {
        try launch()
        // Select the known doubleheader year explicitly to make this test independent of the host clock.
        tap("stats-season-picker")
        tap("2026 年")
        record(1, 1)
        shot("overview")
        tap("赛会")
        tap("season-card-跨年杯")
        require(app.staticTexts["赛会对阵"])
        shot("tournament")
        tap("season-use-跨年杯", scroll: true)
        record(1, 0, 1) // The January tie is included even though the previous year was selected.
        team("海鹰", capture: true)
        record(1, 1)
        shot("cup")
        tap("open-season-analysis")
        require(app.staticTexts.matching(NSPredicate(format: "label CONTAINS '累计得 7 分，失 6 分'")).firstMatch)
        shot("analysis")
        tap("season-close")
        tap("export-team-season-pdf")
        require(app.staticTexts["report-pdf-page-count"])
        require(app.buttons["share-report-pdf"])
        shot("pdf")
        tap("close-report-pdf")
        player(average: ".400", points: 5, capture: true)
        verifyFilter()
        verifyAllTeams()
        verifyTournamentChanges()
        app.terminate()
    }

    private func cupMenu(_ name: String, count: Int) {
        let menu = app.buttons.matching(NSPredicate(format: "identifier == 'stats-cup-menu' AND value == %@", name)).firstMatch
        require(menu)
        XCTAssertTrue(menu.label.contains(String(count)))
    }

    func testTeamCupChoice() throws {
        try launch(sharedCup: true)
        tap("stats-season-picker")
        tap("2026 年")
        record(1, 1)
        tap("stats-open-game-filter")
        tap("stats-select-game-" + matchID("g2"))
        tap("stats-apply-game-filter")
        record(1, 0)
        tap("stats-season-picker")
        tap("2027 年")
        record(0, 0, 1)
        shot("year-changed")
        tap("赛会")
        require(app.buttons["season-card-跨年杯"])
        shot("tournaments")
        tap("球队赛会")
        require(app.buttons["shared-cup-stats-冬季邀请赛"])
        XCTAssertFalse(app.buttons["shared-cup-create-星野"].exists)
        shot("shared-tournaments")
        tap("shared-cup-stats-冬季邀请赛")
        require(app.staticTexts["1 场进行中，暂不计入战绩。"])
        record(0, 0)
        shot("unplayed")
        team("东港")
        record(0, 0)
        XCTAssertFalse(app.buttons["stats-cup-menu"].exists)
        tap("赛会")
        tap("个人赛会")
        tap("season-create")
        member("g2")
        shot("create-personal")
        let field = nameField()
        field.tap()
        field.typeText("2026 Coastal League U12")
        tap("保存")
        require(app.staticTexts["赛会对阵"])
        shot("personal-detail")
        tap("season-use-2026 Coastal League U12", scroll: true)
        // A single game has two equally valid participants. Do not silently guess.
        let opponent = "season-team-" + matchID("B")
        require(app.buttons[opponent])
        require(app.buttons["season-team-" + matchID("A")])
        XCTAssertFalse(app.buttons["season-team-" + matchID("G")].exists)
        shot("choose-participant")
        tap(opponent)
        record(1, 0)
        cupMenu("2026 Coastal League U12", count: 2)
        XCTAssertFalse(app.buttons["跨年杯"].exists)
        tap("stats-cup-menu")
        require(app.buttons["不限赛会"])
        require(app.buttons["2026 Coastal League U12"])
        shot("cup-menu")
        tap("跨年杯")
        cupMenu("跨年杯", count: 2)
        XCTAssertFalse(app.buttons["2026 Coastal League U12"].exists)
        shot("direct-cups")
        tap("stats-open-game-filter")
        tap("stats-cup-menu")
        tap("2026 Coastal League U12")
        require(app.staticTexts["已选 1 场"])
        tap("season-cancel")
        cupMenu("跨年杯", count: 2)
        tap("球队")
        tap("season-links")
        require(app.staticTexts["同一支球队有两份记录？"])
        shot("merge-team")
        tap("球员")
        require(app.staticTexts["同一名球员有两份记录？"])
        shot("merge-player")
        tap("season-close")
        tap("统计")
        cupMenu("跨年杯", count: 2)
        tap("stats-cup-menu")
        tap("不限赛会")
        record(2, 1)
        tap("stats-cup-menu")
        tap("跨年杯")
        team("飞羽")
        record(0, 1)
        // The full suite can leave 飞羽's own Lake U12 in this simulator.
        // Neither of 海鹰's tournaments may follow the team switch.
        XCTAssertFalse(app.buttons["2026 Coastal League U12"].exists)
        XCTAssertFalse(app.buttons["跨年杯"].exists)
        if app.buttons["stats-cup-menu"].exists { cupMenu("不限赛会", count: 1) }
        tap("stats-open-game-filter")
        require(app.staticTexts["已选 1 场"])
        XCTAssertFalse(app.buttons["2026 Coastal League U12"].exists)
        tap("season-cancel")
        app.terminate()
    }

    private func verifyFilter() {
        tap("stats-open-game-filter")
        require(app.staticTexts["已选 2 场"])
        let row = matchRows.firstMatch
        XCTAssertTrue(row.label.contains("普通比赛"))
        XCTAssertEqual(row.value as? String, "已选择")
        shot("filter")
        tap("清空")
        require(app.staticTexts["已选 0 场"])
        XCTAssertEqual(row.value as? String, "未选择")
        tap("season-cancel")
        record(1, 1)
        tap("stats-open-game-filter")
        tap("单日")
        require(app.staticTexts["已选 1 场"])
        shot("date")
        tap("stats-apply-game-filter")
        record(0, 1)
        player(average: ".500", points: 2)
        tap("stats-open-game-filter")
        tap("全部")
        require(app.staticTexts["已选 2 场"])
        tap("清空")
        require(app.staticTexts["已选 0 场"])
        tap("stats-apply-game-filter")
        record(0, 0)
        require(app.buttons["stats-reset-games"])
        require(app.staticTexts["还没有勾选比赛"])
        for id in ["open-season-analysis", "export-team-season-pdf"] {
            let action = app.buttons[id]
            XCTAssertFalse(action.exists && action.isEnabled)
        }
        shot("empty")
        tap("stats-reset-games")
        record(1, 1) // Restoring the selection must keep the original tournament.
    }

    private func verifyAllTeams() {
        tap("stats-cup-menu")
        tap("不限赛会")
        record(2, 1)
        shot("all-games")
        team("飞羽")
        record(0, 1) // Only a spectator game, no local team.
        team("青松")
        record(1, 1) // Opposite side of that spectator game, plus the confirmed shared game.
        team("星野")
        record(1, 0)
        team("东港")
        record(0, 0) // Known opponent with no saved games.
        team("海鹰")
        record(2, 1)
    }

    // Same synthetic identities as SeasonCFixture. The two December 30 games
    // intentionally have the same teams and date, so never select by date alone.
    private func matchID(_ game: String) -> String {
        let bytes = SHA256.hash(data: Data(("season-c." + game).utf8)).prefix(16)
        return NSUUID(uuidBytes: Array(bytes)).uuidString.lowercased()
    }

    private func member(_ game: String) {
        tap("season-member-" + matchID(game), scroll: true)
    }

    private func nameField() -> XCUIElement {
        let field = app.textFields["season-cup-name"]
        let list = app.collectionViews.containing(.textField, identifier: "season-cup-name").firstMatch
        for _ in 0..<3 {
            // On a tablet the sheet's navigation bar may cover the tap point
            // even when a sliver of the name field is still hittable.
            if field.isHittable && (!list.exists || list.frame.contains(field.frame)) { break }
            if list.exists { list.swipeDown() } else { app.swipeDown() }
        }
        require(field)
        return field
    }

    private func verifyTournamentChanges() {
        tap("赛会")
        tap("season-create")
        require(app.textFields["season-cup-name"])
        XCTAssertFalse(app.buttons["保存"].isEnabled)
        member("g5")
        member("g2")
        let name = nameField()
        name.tap()
        name.typeText("Coast")
        shot("create")
        tap("保存")
        tap("season-use-Coast", scroll: true)
        record(1, 0) // Only g2 involves 海鹰.
        tap("赛会")
        tap("season-card-Coast")
        tap("season-more-Coast", scroll: true)
        tap("编辑赛会")
        member("g5")
        member("g3")
        let edited = nameField()
        edited.tap()
        edited.typeText(" U12")
        tap("保存")
        let conflict = app.alerts["转入其他赛会的比赛？"]
        require(conflict)
        shot("transfer")
        conflict.buttons["取消"].tap()
        require(app.textFields["season-cup-name"])
        tap("保存")
        require(conflict)
        conflict.buttons["确认转入"].tap()
        tap("season-use-Coast U12", scroll: true)
        record(2, 0)

        app.terminate()
        app.launch()
        require(app.buttons["stats-team-picker"], timeout: 20)
        tap("赛会")
        require(app.buttons["season-card-Coast U12"])
        XCTAssertFalse(app.buttons["season-card-Coast"].exists)
        tap("season-card-跨年杯")
        tap("season-use-跨年杯", scroll: true)
        team("海鹰")
        record(0, 1) // g3 is no longer in 跨年杯.
        tap("赛会")
        tap("season-card-Coast U12")
        tap("season-use-Coast U12", scroll: true)
        record(2, 0)
        cupMenu("Coast U12", count: 2)
        shot("team-cups")
        tap("stats-cup-menu")
        tap("跨年杯")
        record(0, 1)
        tap("stats-cup-menu")
        tap("Coast U12")
        record(2, 0)
        shot("reopened")
        tap("赛会")
        tap("season-card-Coast U12")
        tap("season-more-Coast U12", scroll: true)
        tap("删除赛会")
        let deletion = app.alerts["删除赛会？"]
        require(deletion)
        shot("delete")
        deletion.buttons["取消"].tap()
        tap("season-more-Coast U12", scroll: true)
        tap("删除赛会")
        require(deletion)
        deletion.buttons["删除赛会"].tap()
        require(app.buttons["season-create"])
        XCTAssertFalse(app.buttons["season-card-Coast U12"].exists)
        tap("统计")
        record(2, 1)
        // 海鹰 is selected, but only 青松 is common to these two games.
        tap("赛会")
        tap("season-create")
        member("g5")
        member("g6")
        let field = nameField()
        field.tap()
        field.typeText("Lake U12")
        tap("保存")
        tap("season-use-Lake U12", scroll: true)
        record(1, 1)
        cupMenu("Lake U12", count: 1)
        XCTAssertFalse(app.buttons["跨年杯"].exists)
        shot("other-team-created")
        team("海鹰")
        record(2, 1)
        cupMenu("不限赛会", count: 1)
        XCTAssertFalse(app.buttons["Lake U12"].exists)
        shot("team-switched")
        team("东港")
        record(0, 0)
        XCTAssertFalse(app.buttons["stats-cup-menu"].exists)
        require(app.buttons["赛会"])
        shot("no-team-cups")
        openAllGames()
        tap("全选")
        require(app.staticTexts["已选 6 场"])
        shot("retained")
    }

    private var matchRows: XCUIElementQuery {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'stats-select-game-'"))
    }

    private func openAllGames() {
        tap("比赛")
        tap("season-all-games", scroll: true)
        require(app.staticTexts["已选 0 场"])
        XCTAssertEqual(matchRows.count, 6)
        XCTAssertFalse(app.buttons["season-add-selected"].isEnabled)
    }

    func testAllGamesSelectionAndAccessibility() throws {
        try launch()
        openAllGames()
        shot("home-list")
        let row = matchRows.firstMatch
        XCTAssertTrue(row.label.contains("普通比赛"))
        XCTAssertEqual(row.value as? String, "未选择")
        tap("全选")
        require(app.staticTexts["已选 6 场"])
        XCTAssertEqual(row.value as? String, "已选择")
        shot("home-all")
        tap("单日")
        require(app.staticTexts["已选 2 场"])
        XCTAssertEqual(matchRows.count, 2)
        require(app.staticTexts["范围外的 4 场不加入赛会。"])
        tap("season-reset")
        require(app.staticTexts["已选 0 场"])
        XCTAssertEqual(matchRows.count, 6)
        tap("单日")
        tap("全选")
        require(app.staticTexts["已选 2 场"])
        tap("全部")
        require(app.staticTexts["已选 2 场"])
        XCTAssertEqual(matchRows.count, 6)
        tap("清空")
        require(app.staticTexts["已选 0 场"])
        tap("stats-select-game-" + matchID("g1"), scroll: true)
        tap("stats-select-game-" + matchID("g2"), scroll: true)
        require(app.staticTexts["已选 2 场"])
        for _ in 0..<3 {
            if app.buttons["season-add-selected"].isHittable { break }
            app.swipeDown()
        }
        tap("season-add-selected")
        require(app.buttons["新建个人赛会"])
        require(app.buttons["加入「跨年杯」"])
        shot("home-choice")
        tap("新建个人赛会")
        require(app.textFields["season-cup-name"])
        tap("取消")
        require(app.staticTexts["已选 2 场"])
        tap("season-add-selected")
        tap("加入「跨年杯」")
        require(app.textFields["season-cup-name"])
        XCTAssertEqual(app.textFields["season-cup-name"].value as? String, "跨年杯")
        tap("取消")
        require(app.staticTexts["已选 2 场"])
        tap("清空")
        require(app.staticTexts["已选 0 场"])
        XCTAssertEqual(row.value as? String, "未选择")
        app.terminate()
    }
}

/// Seed a separate simulator so a long tournament history cannot leak into the six-game tests.
@MainActor final class ManyCupStatisticsScreens: XCTestCase {
    func testLongCupMenu() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"]?.hasPrefix("BM-LiveStats-") == true)
        continueAfterFailure = false
        typealias Row = [String: Any]
        let url = try XCTUnwrap(Bundle(for: type(of: self)).url(forResource: "season", withExtension: "json"))
        var sample = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? Row)
        let game = try XCTUnwrap((sample["games"] as? [Row])?.first)
        var games = [Row](), cups = [Row]()
        for i in 1...24 {
            let id = "game-\(i)"
            var match = game
            match["id"] = id
            match["source"] = id
            games.append(match)
            cups.append(["id": "t-\(i)", "name": "第\(i)届青少年邀请赛", "members": [id]])
        }
        sample["games"] = games
        sample["cups"] = cups
        let app = XCUIApplication()
        app.launchEnvironment["BM_SEASON_FIXTURE"] = String(decoding: try JSONSerialization.data(withJSONObject: sample), as: UTF8.self)
        app.launchArguments = ["--season-c-preview", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        defer { app.terminate() }
        let menu = app.buttons["stats-cup-menu"].firstMatch
        XCTAssertTrue(menu.waitForExistence(timeout: 20))
        XCTAssertTrue(menu.label.contains("24"))
        XCTAssertEqual(menu.value as? String, "不限赛会")
        let filter = app.buttons["stats-open-game-filter"].firstMatch
        XCTAssertTrue(filter.isHittable)
        let before = filter.frame.minY
        func capture(_ name: String) {
            let shot = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
            shot.name = "stats-live-" + name
            shot.lifetime = .keepAlways
            add(shot)
        }
        capture("many-closed")
        menu.tap()
        let first = app.buttons["第1届青少年邀请赛"]
        XCTAssertTrue(first.waitForExistence(timeout: 5))
        capture("many-open")
        first.tap()
        XCTAssertTrue(app.staticTexts["已选 1 / 1 场"].waitForExistence(timeout: 5))
        XCTAssertEqual(menu.value as? String, "第1届青少年邀请赛")
        XCTAssertEqual(filter.frame.minY, before, accuracy: 1)
        capture("many-chosen")
    }
}

/// Separate disposable store. No tournament sidecar or seeded membership is created.
@MainActor final class NoCupStatisticsScreens: XCTestCase {
    func testFreshAndPublishedHistoryWithoutCups() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"]?.hasPrefix("BM-NoCup-") == true)
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        let tab = app.descendants(matching: .any).matching(
            NSPredicate(format: "identifier == 'chart.bar.fill' OR label == '统计'")).firstMatch
        guard tab.waitForExistence(timeout: 15) else { return XCTFail(app.debugDescription) }
        tab.tap()
        let empty = app.staticTexts["还没有球队"].firstMatch
        let fresh = empty.waitForExistence(timeout: 4) || app.buttons["stats-team-picker"].exists ||
            app.descendants(matching: .any)["stats-no-teams"].exists
        func shot(_ name: String) {
            Thread.sleep(forTimeInterval: 0.5)
            let screenshot = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
            screenshot.name = "stats-live-" + name
            screenshot.lifetime = .keepAlways
            add(screenshot)
        }
        shot("new-install")
        XCTAssertTrue(fresh)
        app.terminate()

        let fixture = try XCTUnwrap(Bundle(for: type(of: self)).url(forResource: "season", withExtension: "json"))
        typealias Row = [String: Any]
        var input = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: fixture)) as? Row)
        let list = try XCTUnwrap(input["games"] as? [Row])
        var published = list[0]
        published["access"] = "confirmed"
        published["id"] = "archive"
        published["away"] = "F"
        published["players"] = (published["players"] as? [Row])?.map { player -> Row in
            var row = player
            if player["team"] as? String == "A" { row["team"] = "F" }
            return row
        }
        input["games"] = [list[0], list[1], published]
        input["cups"] = []
        app.launchEnvironment["BM_SEASON_FIXTURE"] = String(decoding: try JSONSerialization.data(withJSONObject: input), as: UTF8.self)
        app.launchArguments += ["--season-c-preview"]
        app.launch()
        let ready = app.buttons["stats-team-picker"].waitForExistence(timeout: 10)
        shot("history-without-cups")
        guard ready else { return XCTFail("Local game plus its published copy blocked statistics") }
        app.buttons["stats-season-picker"].tap()
        app.buttons["2026 年"].tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "identifier == 'stats-team-record' AND label BEGINSWITH '2 场比赛'")).firstMatch.waitForExistence(timeout: 5))
        shot("two-games")
        XCTAssertFalse(app.buttons["stats-cup-menu"].exists)
        app.buttons["赛会"].firstMatch.tap()
        let create = app.buttons["season-create"]
        XCTAssertTrue(create.waitForExistence(timeout: 6))
        shot("no-tournaments")
        create.tap()
        let name = app.textFields["season-cup-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 6))
        name.tap()
        name.typeText("Summer Cup")
        app.buttons["保存"].tap()
        let stats = app.buttons["season-use-Summer Cup"]
        let addGames = app.buttons["season-add-games"]
        XCTAssertTrue(addGames.waitForExistence(timeout: 6))
        XCTAssertFalse(stats.exists)
        shot("empty-tournament")
        addGames.tap()
        XCTAssertTrue(app.textFields["season-cup-name"].waitForExistence(timeout: 6))
        app.buttons["取消"].firstMatch.tap()
        app.buttons["比赛"].firstMatch.tap()
        let start = app.buttons["start-new-game"]
        XCTAssertTrue(start.waitForExistence(timeout: 6))
        start.tap()
        let future = app.switches["安排未来比赛"]
        for _ in 0..<5 where !future.isHittable { app.swipeUp() }
        XCTAssertTrue(future.isHittable)
        future.tap()
        XCTAssertTrue(app.staticTexts["开赛时间"].waitForExistence(timeout: 6))
        let choice = app.buttons["new-game-personal-cup"].firstMatch
        for _ in 0..<7 {
            if choice.isHittable && choice.frame.maxY < app.frame.maxY - 90 { break }
            app.swipeUp()
        }
        XCTAssertTrue(choice.isHittable)
        choice.tap()
        let option = app.buttons["Summer Cup"].firstMatch
        XCTAssertTrue(option.waitForExistence(timeout: 6))
        option.tap()
        let selected = NSPredicate(format: "identifier == 'new-game-personal-cup' AND (label CONTAINS 'Summer Cup' OR value == 'Summer Cup')")
        XCTAssertTrue(app.buttons.matching(selected).firstMatch.waitForExistence(timeout: 5))
        shot("new-game-cup")
        let save = app.buttons["continue-to-lineup"]
        for _ in 0..<4 where !save.isHittable { app.swipeUp() }
        XCTAssertTrue(save.isHittable && save.isEnabled)
        save.tap()
        let confirm = app.alerts["保存比赛安排？"].buttons["保存安排"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 6))
        confirm.tap()
        let home = app.alerts["比赛安排已保存"].buttons["返回比赛首页"]
        XCTAssertTrue(home.waitForExistence(timeout: 6))
        home.tap()
        app.buttons["赛会"].firstMatch.tap()
        let card = app.buttons["season-card-Summer Cup"]
        if card.waitForExistence(timeout: 2) && card.isHittable { card.tap() }
        XCTAssertTrue(stats.waitForExistence(timeout: 6))
        XCTAssertTrue(stats.isEnabled)
        shot("scheduled-tournament")
        stats.tap()
        XCTAssertTrue(app.staticTexts["1 场未开赛，暂不计入战绩。"].waitForExistence(timeout: 6))
        shot("scheduled-statistics")
        app.terminate()
    }
}
