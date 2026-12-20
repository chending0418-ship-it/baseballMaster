import SwiftUI
import UniformTypeIdentifiers

private struct TeamEditorContext: Identifiable {
    let id = UUID()
    let team: Team?
}

private struct PlayerEditorContext: Identifiable {
    let id = UUID()
    let teamID: UUID
    let player: Player?
}

struct TeamRosterView: View {
    @EnvironmentObject private var store: GameStore
    @State private var showingStatisticsLinks = false
    @State private var editorContext: TeamEditorContext?
    @State private var teamPendingDeletion: Team?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                SharedTeamsEntryView(directory: store.teamSharing)
                SectionHeader(title: "本机球队管理", subtitle: "\(store.teams.count) 支球队")

                if store.teams.isEmpty {
                    BMCard {
                        VStack(spacing: 12) {
                            Text("还没有球队，历史比赛和统计仍可查看。")
                            Button("创建第一支球队") { editorContext = TeamEditorContext(team: nil) }
                                .buttonStyle(PrimaryButtonStyle())
                        }
                    }
                }
                LazyVStack(spacing: 12) {
                    ForEach(store.teams) { team in
                        HStack(spacing: 0) {
                            NavigationLink(destination: TeamDetailView(teamID: team.id)) {
                                HStack(spacing: 13) {
                                    TeamMark(team: team, size: 52)
                                    VStack(alignment: .leading, spacing: 5) {
                                        HStack(spacing: 7) {
                                            Text(team.name + (team.isDemo == true ? " · Demo" : ""))
                                                .font(.system(size: 18, weight: .bold))
                                                .foregroundStyle(BMTheme.navy)
                                            if team.id == store.currentTeam?.id {
                                                Text("当前")
                                                    .font(.system(size: 10, weight: .black))
                                                    .foregroundStyle(BMTheme.green)
                                                    .padding(.horizontal, 7)
                                                    .padding(.vertical, 3)
                                                    .background(BMTheme.greenSoft)
                                                    .clipShape(Capsule())
                                            }
                                        }
                                        Text("\(team.city) · \(team.players.count) 名球员")
                                            .font(.system(size: 13, weight: .medium))
                                            .foregroundStyle(BMTheme.secondaryText)
                                    }
                                    Spacer()
                                    Image(systemName: "chevron.right")
                                        .font(.system(size: 12, weight: .bold))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                                .padding(.vertical, 14)
                                .padding(.leading, 14)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("team-card-\(team.shortName)")

                            Menu {
                                if team.id != store.currentTeam?.id {
                                    Button {
                                        store.setCurrentTeam(id: team.id)
                                    } label: {
                                        Label("设为当前球队", systemImage: "checkmark.circle")
                                    }
                                }
                                Button {
                                    editorContext = TeamEditorContext(team: team)
                                } label: {
                                    Label("编辑球队", systemImage: "pencil")
                                }
                                Button(role: .destructive) {
                                    teamPendingDeletion = team
                                } label: {
                                    Label("删除球队", systemImage: "trash")
                                }
                            } label: {
                                Image(systemName: "ellipsis.circle")
                                    .font(.system(size: 20))
                                    .foregroundStyle(BMTheme.secondaryText)
                                    .frame(width: 50, height: 60)
                            }
                            .accessibilityLabel("管理\(team.name)")
                        }
                        .background(BMTheme.surface)
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .stroke(BMTheme.line.opacity(0.75), lineWidth: 1)
                        }
                    }
                }

            }
            .padding(BMTheme.horizontalPadding)
        }
        .bmScreenBackground()
        .navigationTitle("球队")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("合并统计") { showingStatisticsLinks = true }
                    .accessibilityIdentifier("season-links")
                    .accessibilityHint("把同一支球队或同一名球员的多份记录合在一起统计")
            }
        }
        .sheet(isPresented: $showingStatisticsLinks) {
            NavigationStack {
                SeasonHub(initialTeamID: store.mainTabSelection.statisticsTeam.flatMap(UUID.init(uuidString:)),
                          access: store.teamSharing, invalidate: {}) { scope, save in
                    SeasonLinkScreen(input: scope.input, catalog: scope.catalog, book: scope.book, save: save)
                }
            }.tint(BMTheme.green)
        }
        .alert("球队暂不能删除", isPresented: Binding(get: { store.actionErrorMessage != nil }, set: { if !$0 { store.actionErrorMessage = nil } })) {
            Button("查看比赛／赛程") { store.selectedTab = 0; store.actionErrorMessage = nil }
            Button("知道了", role: .cancel) { store.actionErrorMessage = nil }
        } message: { Text(store.actionErrorMessage ?? "") }

        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    editorContext = TeamEditorContext(team: nil)
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("添加球队")
                .accessibilityIdentifier("add-team")
            }
        }
        .sheet(item: $editorContext) { context in
            TeamEditorSheet(team: context.team)
                .environmentObject(store)
        }
        .confirmationDialog(
            "删除球队？",
            isPresented: Binding(
                get: { teamPendingDeletion != nil },
                set: { if !$0 { teamPendingDeletion = nil } }
            ),
            presenting: teamPendingDeletion
        ) { team in
            Button("删除“\(team.name)”", role: .destructive) {
                _ = store.deleteTeam(id: team.id)
                teamPendingDeletion = nil
            }
            Button("取消", role: .cancel) {
                teamPendingDeletion = nil
            }
        } message: { team in
            Text("球队及名单中的 \(team.players.count) 名球员会被删除；历史比赛和统计保留。")
        }
    }
}

struct TeamDetailView: View {
    @EnvironmentObject private var store: GameStore
    let teamID: UUID

    @State private var playerEditorContext: PlayerEditorContext?
    @State private var teamEditorContext: TeamEditorContext?
    @State private var playerPendingDeletion: Player?
    @State private var showBulkImport = false

    var body: some View {
        Group {
            if let team = store.team(withID: teamID) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        BMCard {
                            HStack(spacing: 14) {
                                TeamMark(team: team, size: 60)
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(team.name + (team.isDemo == true ? " · Demo" : ""))
                                        .font(.system(size: 23, weight: .black))
                                        .foregroundStyle(BMTheme.navy)
                                    Text("\(team.city) · 简称 \(team.shortName)")
                                        .font(.system(size: 13, weight: .medium))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                                Spacer()
                                VStack(spacing: 2) {
                                    Text("\(team.players.count)")
                                        .accessibilityIdentifier("roster-player-count")
                                        .font(.system(size: 28, weight: .black, design: .rounded))
                                        .foregroundStyle(BMTheme.green)
                                    Text("球员")
                                        .font(.system(size: 11, weight: .bold))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                            }
                        }

                        HStack {
                            SectionHeader(title: "球队名单")
                            Button {
                                playerEditorContext = PlayerEditorContext(teamID: teamID, player: nil)
                            } label: {
                                Label("添加", systemImage: "person.badge.plus")
                                    .font(.system(size: 14, weight: .bold))
                            }
                            .foregroundStyle(BMTheme.green)
                            .accessibilityIdentifier("add-player")
                            Button("批量输入") { showBulkImport = true }
                                .font(.system(size: 14, weight: .semibold)).foregroundStyle(BMTheme.green)
                                .accessibilityIdentifier("bulk-add-players")
                        }

                        if team.players.isEmpty {
                            BMCard {
                                VStack(spacing: 10) {
                                    Image(systemName: "person.3")
                                        .font(.system(size: 28))
                                        .foregroundStyle(BMTheme.secondaryText)
                                    Text("还没有球员")
                                        .font(.system(size: 17, weight: .bold))
                                        .foregroundStyle(BMTheme.navy)
                                    Button("添加第一名球员") {
                                        playerEditorContext = PlayerEditorContext(teamID: teamID, player: nil)
                                    }
                                    .font(.system(size: 14, weight: .bold))
                                    .foregroundStyle(BMTheme.green)
                                }
                                .frame(maxWidth: .infinity, minHeight: 120)
                            }
                        } else {
                            LazyVStack(spacing: 10) {
                                ForEach(team.sortedPlayers) { player in
                                    HStack(spacing: 0) {
                                        NavigationLink(destination: PlayerDetailView(player: player)) {
                                            PlayerRow(player: player)
                                                .padding(.vertical, 13)
                                                .padding(.leading, 14)
                                        }
                                        .buttonStyle(.plain)
                                        .accessibilityIdentifier("player-card-\(player.name)")

                                        Menu {
                                            Button {
                                                playerEditorContext = PlayerEditorContext(teamID: teamID, player: player)
                                            } label: {
                                                Label("编辑球员", systemImage: "pencil")
                                            }
                                            Button(role: .destructive) {
                                                playerPendingDeletion = player
                                            } label: {
                                                Label("删除球员", systemImage: "trash")
                                            }
                                        } label: {
                                            Image(systemName: "ellipsis.circle")
                                                .font(.system(size: 20))
                                                .foregroundStyle(BMTheme.secondaryText)
                                                .frame(width: 50, height: 58)
                                        }
                                        .accessibilityLabel("管理\(player.name)")
                                    }
                                    .background(BMTheme.surface)
                                    .clipShape(RoundedRectangle(cornerRadius: 15, style: .continuous))
                                }
                            }
                        }
                    }
                    .padding(BMTheme.horizontalPadding)
                }
                .bmScreenBackground()
                .navigationTitle(team.shortName)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            teamEditorContext = TeamEditorContext(team: team)
                        } label: {
                            Image(systemName: "pencil")
                        }
                        .accessibilityLabel("编辑球队")
                    }
                }
            } else {
                VStack(spacing: 12) {
                    Image(systemName: "person.3")
                        .font(.system(size: 34))
                        .foregroundStyle(BMTheme.secondaryText)
                    Text("球队不存在")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(BMTheme.navy)
                    Text("该球队可能已经被删除。")
                        .font(.system(size: 14))
                        .foregroundStyle(BMTheme.secondaryText)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .bmScreenBackground()
            }
        }
        .sheet(item: $playerEditorContext) { context in
            PlayerEditorSheet(teamID: context.teamID, player: context.player)
                .environmentObject(store)
        }
        .sheet(isPresented: $showBulkImport) {
            LocalBulkRosterImportSheet(teamID: teamID).environmentObject(store)
        }
        .sheet(item: $teamEditorContext) { context in
            TeamEditorSheet(team: context.team)
                .environmentObject(store)
        }
        .confirmationDialog(
            "删除球员？",
            isPresented: Binding(
                get: { playerPendingDeletion != nil },
                set: { if !$0 { playerPendingDeletion = nil } }
            ),
            presenting: playerPendingDeletion
        ) { player in
            Button("删除“\(player.name)”", role: .destructive) {
                store.deletePlayer(from: teamID, playerID: player.id)
                playerPendingDeletion = nil
            }
            Button("取消", role: .cancel) {
                playerPendingDeletion = nil
            }
        } message: { player in
            Text("球员资料及其比赛统计会被删除，此操作无法撤销。")
        }
    }
}

struct TeamEditorSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var store: GameStore
    let team: Team?
    let isOpponent: Bool

    @State private var name: String
    @State private var shortName: String
    @State private var city: String

    init(team: Team?, isOpponent: Bool = false) {
        self.team = team
        self.isOpponent = isOpponent
        _name = State(initialValue: team?.name ?? "")
        _shortName = State(initialValue: team?.shortName ?? "")
        _city = State(initialValue: team?.city ?? "")
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("基本资料") {
                    TextField("球队全称", text: $name)
                    TextField("球队简称", text: $shortName)
                    TextField("所在城市", text: $city)
                }
                Section {
                    Text("球员数量由球队名单自动统计，不需要手动填写。")
                        .font(.footnote)
                        .foregroundStyle(BMTheme.secondaryText)
                }
            }
            .navigationTitle(team == nil ? (isOpponent ? "添加对手" : "添加球队") : "编辑球队")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        if let team {
                            if isOpponent {
                                store.updateOpponentTeam(id: team.id, name: name, shortName: shortName, city: city)
                            } else {
                                store.updateTeam(id: team.id, name: name, shortName: shortName, city: city)
                            }
                        } else {
                            if isOpponent {
                                store.addOpponentTeam(name: name, shortName: shortName, city: city)
                            } else {
                                store.addTeam(name: name, shortName: shortName, city: city)
                            }
                        }
                        dismiss()
                    }
                    .disabled(!isValid)
                }
            }
        }
    }

    private var isValid: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !shortName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !city.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

private struct JerseyNumberInput: Identifiable {
    let id = UUID()
    var text: String
}

struct PlayerEditorSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var store: GameStore
    let teamID: UUID
    let player: Player?
    let isOpponent: Bool

    @State private var chineseName: String
    @State private var englishName: String
    @State private var showBulkImport = false
    @State private var numberInputs: [JerseyNumberInput]

    init(teamID: UUID, player: Player?, isOpponent: Bool = false) {
        self.teamID = teamID
        self.player = player
        self.isOpponent = isOpponent
        _chineseName = State(initialValue: player?.chineseName ?? "")
        _englishName = State(initialValue: player?.englishName ?? "")
        let inputs: [JerseyNumberInput]
        if let player, !player.numbers.isEmpty {
            inputs = player.numberTexts.map { JerseyNumberInput(text: $0) }
        } else {
            inputs = [JerseyNumberInput(text: "")]
        }
        _numberInputs = State(initialValue: inputs)
    }

    var body: some View {
        NavigationStack {
            Form {
                if player == nil {
                    Section {
                        Button { showBulkImport = true } label: {
                            Label("批量输入名单", systemImage: "person.3.sequence")
                        }.accessibilityIdentifier("open-bulk-roster")
                    }
                }
                Section("姓名") {
                    TextField("中文名", text: $chineseName)
                    TextField("英文名", text: $englishName)
                        .textInputAutocapitalization(.words)
                        .autocorrectionDisabled()
                }

                Section("背号") {
                    ForEach($numberInputs) { $input in
                        HStack {
                            TextField("背号", text: $input.text)
                                .keyboardType(.numberPad)
                            if numberInputs.count > 1 {
                                Button(role: .destructive) {
                                    numberInputs.removeAll { $0.id == input.id }
                                } label: {
                                    Image(systemName: "minus.circle.fill")
                                }
                                .buttonStyle(.borderless)
                                .accessibilityLabel("删除这个背号")
                            }
                        }
                    }

                    Button {
                        numberInputs.append(JerseyNumberInput(text: ""))
                    } label: {
                        Label("添加另一个背号", systemImage: "plus.circle")
                    }
                }

                if duplicateNumberWarning {
                    Text("同队已有相同背号，仍可保存；请确认姓名或其他号码以便区分。")
                        .foregroundStyle(BMTheme.orange)
                }
                if !numbersAreValid {
                    Section {
                        Label("背号需为 0–99 或 00；0 与 00 不同，同一球员的号码不能重复。", systemImage: "exclamationmark.triangle.fill")
                            .font(.footnote)
                            .foregroundStyle(BMTheme.orange)
                    }
                }

                Section {
                    Text("球员基本资料不记录常用守位；防守位置以每场比赛的实际阵容为准。")
                        .font(.footnote)
                        .foregroundStyle(BMTheme.secondaryText)
                }
            }
            .navigationTitle(player == nil ? "添加球员" : "编辑球员")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        save()
                        dismiss()
                    }
                    .fontWeight(.bold)
                    .disabled(!isValid)
                }
            }
        }
        .sheet(isPresented: $showBulkImport) {
            LocalBulkRosterImportSheet(teamID: teamID, isOpponent: isOpponent).environmentObject(store)
        }
    }

    private var parsedNumberTexts: [String]? {
        let texts = numberInputs.map { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) }
        return Player.validNumberTexts(texts) ? texts : nil
    }
    private var numbersAreValid: Bool { parsedNumberTexts != nil }
    private var isValid: Bool { numbersAreValid }
    private var duplicateNumberWarning: Bool {
        let roster = isOpponent ? store.opponentTeam(withID: teamID) : store.team(withID: teamID)
        return roster?.players.contains { other in
            other.id != player?.id && !Set(other.numberTexts).isDisjoint(with: parsedNumberTexts ?? [])
        } ?? false
    }

    private func save() {
        guard let labels = parsedNumberTexts else { return }
        let numbers = labels.compactMap(Int.init)
        if let player {
            if isOpponent {
                store.updateOpponentPlayer(
                    in: teamID,
                    playerID: player.id,
                    chineseName: chineseName,
                    englishName: englishName,
                    numbers: numbers,
                    numberTexts: labels
                )
            } else {
                store.updatePlayer(
                    in: teamID,
                    playerID: player.id,
                    chineseName: chineseName,
                    englishName: englishName,
                    numbers: numbers,
                    numberTexts: labels
                )
            }
        } else {
            if isOpponent {
                store.addOpponentPlayer(
                    to: teamID,
                    chineseName: chineseName,
                    englishName: englishName,
                    numbers: numbers,
                    numberTexts: labels
                )
            } else {
                store.addPlayer(
                    to: teamID,
                    chineseName: chineseName,
                    englishName: englishName,
                    numbers: numbers,
                    numberTexts: labels
                )
            }
        }
    }
}

private struct OpponentTeamEditorContext: Identifiable {
    let id = UUID()
    let team: Team?
}

private enum NewGameMode: String, CaseIterable, Identifiable {
    case team = "本队比赛"
    case spectator = "观赛记录"

    var id: String { rawValue }
}

struct NewGameSetupView: View {
    @EnvironmentObject private var store: GameStore
    @State private var mode = NewGameMode.team
    @State private var selectedTeamID: UUID?
    @State private var selectedOpponentID: UUID?
    @State private var spectatorAwayTeamID: UUID?
    @State private var spectatorHomeTeamID: UUID?
    @State private var isHome = false
    @State private var versionRules = GameRules()
    @AppStorage(RecordingMethod.preferenceKey) private var defaultRecordingMethod = RecordingMethod.traditional
    @State private var recordingMethod: RecordingMethod?
    @State private var innings = 6
    @State private var fieldersCount = 9
    @State private var hasTimeLimit = false
    @State private var timeLimitMinutes = 90
    @State private var timeWarningMinutes = 10
    @State private var hasPitchLimit = false
    @State private var pitchLimitText = "80"
    @State private var pitchWarningRemaining = 10
    @State private var hasPitcherInningsLimit = false
    @State private var pitcherInningsLimit = 3
    @State private var usesDesignatedHitter = false
    @State private var allowsTwoWayPlayer = false
    @State private var scheduleForLater = false
    @State private var configureScheduleNow = false
    @State private var scheduledAt = Date().addingTimeInterval(86_400)
    @State private var backfill = false
    @State private var playedAt = Date()
    @State private var showLineup = false
    @State private var showScheduleConfirmation = false
    @State private var showScheduledCreated = false
    @State private var createdGameID: UUID?
    @State private var venue = ""
    @State private var publishing = false
    @State private var publicationResult: String?
    @State private var publishAfterLineup = false
    @State private var shareTeamID: UUID?
    @State private var personalCup: String?
    @State private var cupOptions: [SeasonCup] = []
    @State private var posterGame: StoredGame?

    init(scheduleForLater: Bool = false, configureScheduleNow: Bool = false) {
        _selectedTeamID = State(initialValue: nil)
        _selectedOpponentID = State(initialValue: nil)
        _spectatorAwayTeamID = State(initialValue: nil)
        _spectatorHomeTeamID = State(initialValue: nil)
        _scheduleForLater = State(initialValue: scheduleForLater)
        _configureScheduleNow = State(initialValue: configureScheduleNow)
    }

    private var selectedTeam: Team? {
        store.recordableTeams.first(where: { $0.id == selectedTeamID })
    }

    private var selectedOpponent: Team? {
        store.opponentTeams.first(where: { $0.id == selectedOpponentID })
    }

    private var spectatorAwayTeam: Team? {
        store.opponentTeams.first(where: { $0.id == spectatorAwayTeamID })
    }

    private var spectatorHomeTeam: Team? {
        store.opponentTeams.first(where: { $0.id == spectatorHomeTeamID })
    }

    private var rules: GameRules {
        var value = GameRules(
            scheduledInnings: innings,
            fieldersCount: fieldersCount,
            timeLimitMinutes: hasTimeLimit ? timeLimitMinutes : nil,
            timeWarningMinutes: hasTimeLimit ? timeWarningMinutes : nil,
            pitchLimit: hasPitchLimit ? PitchLimitInput.value(pitchLimitText) : nil,
            pitchWarningRemaining: hasPitchLimit ? pitchWarningRemaining : nil,
            pitcherInningsLimit: hasPitcherInningsLimit ? pitcherInningsLimit : nil,
            usesDesignatedHitter: usesDesignatedHitter,
            allowsTwoWayPlayer: usesDesignatedHitter && allowsTwoWayPlayer
        )
        value.recordingMethod = recordingMethod ?? defaultRecordingMethod
        value.mode = versionRules.mode
        value.halfInningRunLimit = versionRules.halfInningRunLimit
        value.coachPitchLimit = versionRules.coachPitchLimit
        if versionRules.isSlowPitch {
            value.fieldersCount = 10
            value.scheduledInnings = versionRules.scheduledInnings
            value.initialBalls = versionRules.startingBalls; value.initialStrikes = versionRules.startingStrikes
            value.twoStrikeFoulPolicy = versionRules.twoStrikeFoulPolicy
            value.competitionFormat = versionRules.competitionFormat ?? .timed
            value.inningsLimit = versionRules.inningsLimit
            value.timeLimitMinutes = versionRules.timeLimitMinutes
            value.timeWarningMinutes = versionRules.timeWarningMinutes ?? 5
            value.rulesVersion = 2
        }
        return value
    }

    private var validationMessages: [String] {
        var messages: [String] = []
        if (!scheduleForLater || configureScheduleNow), hasPitchLimit, PitchLimitInput.value(pitchLimitText) == nil {
            messages.append(PitchLimitInput.invalidMessage)
        }
        if mode == .spectator {
            guard let away = spectatorAwayTeam, let home = spectatorHomeTeam else {
                messages.append("请选择观赛的客队和主队")
                if store.opponentTeams.count < 2 { messages.append("观赛记录至少需要创建 2 支对手球队") }
                if !scheduleForLater, let issue = rules.startingValidationMessage { messages.append(issue) }
        return messages
            }
            if away.id == home.id { messages.append("观赛的客队和主队不能相同") }
            if scheduleForLater && !configureScheduleNow { return messages }
            let requiredPlayers = fieldersCount + (usesDesignatedHitter && !allowsTwoWayPlayer ? 1 : 0)
            if away.players.count < requiredPlayers {
                messages.append("客队至少需要 \(requiredPlayers) 名球员，当前有 \(away.players.count) 名")
            }
            if home.players.count < requiredPlayers {
                messages.append("主队至少需要 \(requiredPlayers) 名球员，当前有 \(home.players.count) 名")
            }
            return messages
        }
        guard let selectedTeam else {
            messages.append("请选择本队")
            if selectedOpponent == nil { messages.append("请选择对手球队") }
            return messages
        }
        guard let selectedOpponent else {
            messages.append("请选择对手球队")
            return messages
        }
        if scheduleForLater && !configureScheduleNow { return messages }
        let requiredPlayers = fieldersCount + (usesDesignatedHitter && !allowsTwoWayPlayer ? 1 : 0)
        if selectedTeam.players.count < requiredPlayers {
            messages.append("本队至少需要 \(requiredPlayers) 名球员，当前有 \(selectedTeam.players.count) 名")
        }
        if selectedOpponent.players.count < requiredPlayers {
            messages.append("对手至少需要 \(requiredPlayers) 名球员，当前有 \(selectedOpponent.players.count) 名")
        }
        return messages
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                RecordingMethodPicker(method: Binding(
                    get: { recordingMethod ?? defaultRecordingMethod },
                    set: { recordingMethod = $0 }
                ))
                SectionHeader(
                    title: "参赛球队",
                    subtitle: scheduleForLater ? "安排时只需基本信息" : "第 1 步，共 2 步"
                )
                Picker("记录类型", selection: $mode) {
                    ForEach(NewGameMode.allCases) { value in Text(value.rawValue).tag(value) }
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("game-mode-picker")

                BMCard {
                    VStack(spacing: 0) {
                        if mode == .team {
                            settingPickerRow(title: "本队", icon: "person.3.fill") {
                                Picker("本队", selection: $selectedTeamID) {
                                    ForEach(store.scheduleTeamChoices) { team in
                                        Text(team.shortName).tag(Optional(team.id))
                                    }
                                }
                                .pickerStyle(.menu).accessibilityIdentifier("new-game-own-team")
                            }

                            Divider().padding(.leading, 42)

                            settingPickerRow(title: "对手", icon: "shield.fill") {
                                if store.opponentTeams.isEmpty {
                                    Text("尚未创建")
                                        .foregroundStyle(BMTheme.orange)
                                } else {
                                    Picker("对手", selection: $selectedOpponentID) {
                                        ForEach(store.opponentTeams) { team in
                                            Text("\(team.shortName) · \(team.players.count) 人").tag(Optional(team.id))
                                        }
                                    }
                                    .pickerStyle(.menu)
                                }
                            }
                        } else {
                            settingPickerRow(title: "客队 · 先攻", icon: "airplane.departure") {
                                Picker("观赛客队", selection: $spectatorAwayTeamID) {
                                    ForEach(store.opponentTeams) { team in
                                        Text("\(team.shortName) · \(team.players.count) 人").tag(Optional(team.id))
                                    }
                                }
                                .pickerStyle(.menu)
                            }

                            Divider().padding(.leading, 42)

                            settingPickerRow(title: "主队 · 后攻", icon: "house.fill") {
                                Picker("观赛主队", selection: $spectatorHomeTeamID) {
                                    ForEach(store.opponentTeams) { team in
                                        Text("\(team.shortName) · \(team.players.count) 人").tag(Optional(team.id))
                                    }
                                }
                                .pickerStyle(.menu)
                            }
                        }

                        Divider().padding(.leading, 42)

                        NavigationLink(destination: OpponentTeamsView()) {
                            Label("管理对手球队和名单", systemImage: "person.3.sequence.fill")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(BMTheme.green)
                                .frame(maxWidth: .infinity, minHeight: 50, alignment: .leading)
                        }
                        .accessibilityIdentifier("manage-opponents")
                    }
                }

                if mode == .team {
                    SectionHeader(title: "主客关系")
                    BMCard {
                        settingPickerRow(title: "本队身份", icon: "house.fill") {
                            Picker("本队身份", selection: $isHome) {
                                Text("客队 · 先攻").tag(false)
                                Text("主队 · 后攻").tag(true)
                            }
                            .pickerStyle(.menu)
                        }
                    }
                }

                SectionHeader(title: "比赛时间")
                BMCard {
                    VStack(spacing: 0) {
                        Toggle("安排未来比赛", isOn: $scheduleForLater)
                            .font(.system(size: 15, weight: .semibold))
                            .tint(BMTheme.green)
                            .frame(minHeight: 54)
                        if scheduleForLater {
                            Divider()
                            DatePicker(
                                "开赛时间",
                                selection: $scheduledAt,
                                in: Date()...,
                                displayedComponents: [.date, .hourAndMinute]
                            )
                            .font(.system(size: 15, weight: .semibold))
                            .frame(minHeight: 58)
                            .accessibilityIdentifier("scheduled-game-date")
                            if mode == .team {
                                Divider()
                                settingPickerRow(title: "场地", icon: "mappin.and.ellipse") {
                                    TextField("选填", text: $venue).multilineTextAlignment(.trailing)
                                }
                            }

                        } else {
                            Divider()
                            Toggle("补填过去的比赛", isOn: $backfill)
                                .tint(BMTheme.green)
                                .frame(minHeight: 54)
                                .accessibilityIdentifier("backfill-game-toggle")
                            if backfill {
                                Divider()
                                DatePicker("比赛时间", selection: $playedAt, in: ...Date(),
                                           displayedComponents: [.date, .hourAndMinute])
                                    .frame(minHeight: 58)
                                    .accessibilityIdentifier("backfill-game-date")
                                Text("选择实际比赛日期与时间，计时仍从开始记录后独立计算。")
                                    .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                                    .padding(.bottom, 10)
                            }
                        }
                    }
                }

                if scheduleForLater {
                    BMCard {
                        VStack(alignment: .leading, spacing: 12) {
                            Label(
                                "可以只保存双方球队和时间；名单、规则、棒次与守位也可以现在设置，或留到开赛前补充。",
                                systemImage: "calendar.badge.checkmark"
                            )
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(BMTheme.secondaryText)
                            .fixedSize(horizontal: false, vertical: true)
                            Divider()
                            Toggle("现在完成赛前设置", isOn: $configureScheduleNow)
                                .font(.system(size: 15, weight: .semibold))
                                .tint(BMTheme.green)
                                .frame(minHeight: 44)
                                .accessibilityIdentifier("configure-schedule-now")
                        }
                    }
                }

                if !scheduleForLater || configureScheduleNow {
                    SectionHeader(title: "比赛规则")
                    BMCard {
                        VStack(spacing: 0) {
                            if !versionRules.isSlowPitch {
                            settingPickerRow(title: "规定局数", icon: "number.circle.fill") {
                                Picker("规定局数", selection: $innings) {
                                    ForEach(1...9, id: \.self) { Text("\($0) 局").tag($0) }
                                }
                                .pickerStyle(.menu)
                            }
                            }

                            Divider().padding(.leading, 42)

                            settingPickerRow(title: "守备人数", icon: "person.3.fill") {
                                Picker("守备人数", selection: $fieldersCount) {
                                    ForEach(versionRules.isSlowPitch ? [10] : Array(6...9), id: \.self) { Text("\($0) 人").tag($0) }
                                }
                                .pickerStyle(.menu)
                            }

                            Divider().padding(.leading, 42)

                            Toggle("启用指定打击 DH", isOn: $usesDesignatedHitter)
                                .disabled(versionRules.gameMode != .standard)
                                .font(.system(size: 15, weight: .semibold))
                                .tint(BMTheme.green)
                                .frame(minHeight: 54)
                            if usesDesignatedHitter {
                                Divider().padding(.leading, 42)
                                Toggle("允许投手兼任 DH（大谷条款）", isOn: $allowsTwoWayPlayer)
                                    .font(.system(size: 14, weight: .semibold))
                                    .tint(BMTheme.green)
                                    .frame(minHeight: 54)
                            }
                        }
                    }

                    BM11RulesControls(rules: $versionRules)
                        .onChange(of: versionRules.gameMode) { mode in
                            fieldersCount = mode == .slowPitch ? 10 : 9
                            if mode != .standard {
                                usesDesignatedHitter = false; allowsTwoWayPlayer = false
                                hasPitchLimit = false; hasPitcherInningsLimit = false
                            }
                        }
                    SectionHeader(title: versionRules.isSlowPitch ? "投手提醒" : "时间与投球提醒", subtitle: "只提醒，不自动结束比赛")
                    BMCard {
                        VStack(spacing: 0) {
                            if !versionRules.isSlowPitch {
                            Toggle("比赛时间限制", isOn: $hasTimeLimit)
                                .font(.system(size: 15, weight: .semibold))
                                .tint(BMTheme.green)
                                .frame(minHeight: 54)
                            if hasTimeLimit {
                                Divider()
                                settingPickerRow(title: "比赛时长", icon: "timer") {
                                    Picker("比赛时长", selection: $timeLimitMinutes) {
                                        ForEach([60, 75, 90, 120], id: \.self) { Text("\($0) 分钟").tag($0) }
                                    }
                                    .pickerStyle(.menu)
                                }
                                Divider().padding(.leading, 42)
                                settingPickerRow(title: "提前提醒", icon: "bell.fill") {
                                    Picker("提前提醒", selection: $timeWarningMinutes) {
                                        ForEach([5, 10, 15, 20], id: \.self) { Text("剩余 \($0) 分").tag($0) }
                                    }
                                    .pickerStyle(.menu)
                                }
                            }

                            Divider()
                            }

                            Toggle("单投手球数限制", isOn: $hasPitchLimit)
                                .disabled(versionRules.gameMode == .coachPitch)
                                .font(.system(size: 15, weight: .semibold))
                                .tint(BMTheme.green)
                                .frame(minHeight: 54)
                            if hasPitchLimit {
                                Divider()
                                settingPickerRow(title: "投球上限", icon: "baseball.fill") {
                                    PitchLimitInput(text: $pitchLimitText)
                                }
                                Text("球数到限只提醒，可继续记分。")
                                    .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                Divider().padding(.leading, 42)
                                settingPickerRow(title: "提前提醒", icon: "bell.fill") {
                                    Picker("投球提醒", selection: $pitchWarningRemaining) {
                                        ForEach([5, 10, 15, 20], id: \.self) { Text("剩余 \($0) 球").tag($0) }
                                    }
                                    .pickerStyle(.menu)
                                }
                            }

                            Divider()

                            Toggle("单投手局数限制", isOn: $hasPitcherInningsLimit)
                                .disabled(versionRules.gameMode == .coachPitch)
                                .font(.system(size: 15, weight: .semibold))
                                .tint(BMTheme.green)
                                .frame(minHeight: 54)
                            if hasPitcherInningsLimit {
                                Divider()
                                Text("达到球数或登板局数只提醒，仍可继续记分。明确确认登板即计一局，自动沿用投手时实际投球才计新局。")
                                    .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                                settingPickerRow(title: "投球局数上限", icon: "number.circle.fill") {
                                    Picker("投球局数上限", selection: $pitcherInningsLimit) {
                                        ForEach(1...7, id: \.self) { Text("\($0) 局").tag($0) }
                                    }
                                    .pickerStyle(.menu)
                                }
                            }
                        }
                    }
                }

                if !validationMessages.isEmpty {
                    BMCard {
                        VStack(alignment: .leading, spacing: 7) {
                            ForEach(validationMessages, id: \.self) { message in
                                Label(message, systemImage: "exclamationmark.triangle.fill")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundStyle(BMTheme.orange)
                            }
                        }
                    }
                }

                if scheduleForLater && mode == .team {
                    ScheduleSharingHint(teamID: selectedTeamID)
                    if let target = store.scheduleTeam(for: selectedTeamID) {
                        if configureScheduleNow {
                            Toggle("确认阵容后发布到球队赛程", isOn: $publishAfterLineup)
                                .tint(BMTheme.green)
                        } else {
                            Text("发布后，" + target.name + " 全体成员可在「比赛」中查看。")
                                .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                            Button {
                                publishing = true
                                saveSchedule(showResult: false)
                                guard let id = createdGameID else { publishing = false; return }
                                Task { @MainActor in
                                    do {
                                        try await store.publishSchedule(id, date: scheduledAt, venue: venue)
                                        publicationResult = "已发布到球队赛程，队员可在「比赛 → 即将进行」查看。"
                                    } catch {
                                        publicationResult = "球队发布尚未确认。打开这场比赛安排可核对或重试。" + error.localizedDescription
                                    }
                                    publishing = false; showScheduledCreated = true
                                }
                            } label: {
                                Label(publishing ? "正在发布…" : "发布到球队赛程", systemImage: "calendar.badge.plus")
                            }
                            .buttonStyle(PrimaryButtonStyle())
                            .disabled(publishing || !validationMessages.isEmpty || venue.utf16.count > 120)
                            .accessibilityIdentifier("publish-team-schedule")
                        }
                    }
                } else {
                    BMCard { ShareDestinationPicker(teamID: $shareTeamID) }
                }

                if !cupOptions.isEmpty {
                    BMCard {
                        HStack {
                            Label("个人赛会", systemImage: "trophy")
                                .font(.headline).foregroundStyle(BMTheme.navy).layoutPriority(1)
                            Spacer(minLength: 8)
                            Picker("个人赛会", selection: $personalCup) {
                                Text("不加入").tag(String?.none)
                                ForEach(cupOptions) { cup in Text(cup.name).tag(Optional(cup.id)) }
                            }.pickerStyle(.menu).tint(BMTheme.green)
                                .accessibilityIdentifier("new-game-personal-cup")
                        }.frame(minHeight: 44)
                    }
                }
                Button {
                    if scheduleForLater && !configureScheduleNow {
                        showScheduleConfirmation = true
                    } else {
                        if mode == .team {
                            guard let selectedTeamID else { return }
                            store.setCurrentTeam(id: selectedTeamID)
                        }
                        showLineup = true
                    }
                } label: {
                    HStack {
                        Text(scheduleForLater && !configureScheduleNow ? (mode == .team && store.scheduleTeam(for: selectedTeamID) != nil ? "仅保存比赛安排" : "保存比赛安排") : "下一步：设置阵容")
                        Spacer()
                        Image(systemName: scheduleForLater && !configureScheduleNow ? "calendar.badge.plus" : "arrow.right")
                    }
                }
                .buttonStyle(ScheduleSaveStyle(secondary: scheduleForLater && mode == .team && !configureScheduleNow && store.scheduleTeam(for: selectedTeamID) != nil))
                .disabled(publishing || !validationMessages.isEmpty || (scheduleForLater && venue.utf16.count > 120))
                .opacity(validationMessages.isEmpty ? 1 : 0.45)
                .accessibilityIdentifier("continue-to-lineup")
            }
            .padding(BMTheme.horizontalPadding)
        }
        .bmScreenBackground()
        .navigationTitle("新比赛")
        .scrollDismissesKeyboard(.interactively)
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: selectedTeamID) { id in
            shareTeamID = store.scheduleTeam(for: id)?.id
        }
        .onAppear {
            cupOptions = (try? store.loadSeasonBook().cups) ?? []
            if !cupOptions.contains(where: { $0.id == personalCup }) { personalCup = nil }
            if selectedTeamID == nil || !store.recordableTeams.contains(where: { $0.id == selectedTeamID }) {
                let currentID = store.currentTeam?.id
                selectedTeamID = store.scheduleTeamChoices.first(where: { $0.id == currentID })?.id
                    ?? store.scheduleTeamChoices.first(where: { store.scheduleTeam(for: $0.id)?.id == currentID })?.id
                    ?? store.scheduleTeamChoices.first?.id
            }
            if selectedOpponentID == nil || !store.opponentTeams.contains(where: { $0.id == selectedOpponentID }) {
                selectedOpponentID = store.opponentTeams.first?.id
            }
            if spectatorAwayTeamID == nil || !store.opponentTeams.contains(where: { $0.id == spectatorAwayTeamID }) {
                spectatorAwayTeamID = store.opponentTeams.first?.id
            }
            if spectatorHomeTeamID == nil || !store.opponentTeams.contains(where: { $0.id == spectatorHomeTeamID }) {
                spectatorHomeTeamID = store.opponentTeams.dropFirst().first?.id
            }
        }
        .navigationDestination(isPresented: $showLineup) {
            if mode == .spectator, let away = spectatorAwayTeam, let home = spectatorHomeTeam {
                ObservedGameLineupView(
                    awayTeam: away,
                    homeTeam: home,
                    rules: rules,
                    scheduledAt: scheduleForLater ? scheduledAt : Date(),
                    playedAt: !scheduleForLater && backfill ? playedAt : nil,
                    startImmediately: !scheduleForLater,
                    shareTeamID: shareTeamID, personalCup: personalCup
                )
            } else if let opponent = selectedOpponent, let own = selectedTeam {
                ObservedGameLineupView(
                    awayTeam: isHome ? opponent : own,
                    homeTeam: isHome ? own : opponent,
                    rules: rules,
                    scheduledAt: scheduleForLater ? scheduledAt : Date(),
                    playedAt: !scheduleForLater && backfill ? playedAt : nil,
                    startImmediately: !scheduleForLater,
                    ourTeamID: own.id,
                    shareTeamID: shareTeamID, personalCup: personalCup,
                    scheduleVenue: venue, publishTeamSchedule: scheduleForLater && publishAfterLineup && store.scheduleTeam(for: own.id) != nil
                )
            }
        }
        .alert("保存比赛安排？", isPresented: $showScheduleConfirmation) {
            Button("取消", role: .cancel) {}
            Button("保存安排") { saveSchedule() }
        } message: {
            Text("只保存双方球队、主客关系和开赛时间。名单、比赛规则、棒次与守位会在开赛前设置。")
        }
        .sheet(item: $posterGame) { stored in
            NavigationStack {
                GamePosterView(game: stored)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("完成") { posterGame = nil; store.returnToGameHome() }
                                .accessibilityIdentifier("close-created-game-poster")
                        }
                    }
            }
        }
        .alert("比赛安排已保存", isPresented: $showScheduledCreated) {
            Button("返回比赛首页") { store.returnToGameHome() }
            Button("制作宣传海报") { posterGame = store.games.first { $0.id == createdGameID } }
        } message: {
            Text(publicationResult ?? ("可从比赛首页的“即将进行”打开，并在开赛前补充名单和完成设置。" + scheduledSharingResult))
        }
    }

    private var scheduledSharingResult: String {
        shareTeamID == nil ? "" : "\n已预设赛后上传目标；比赛结束后仍需确认是否上传。现在只保存在本机。"
    }

    private func saveSchedule(showResult: Bool = true) {
        publicationResult = nil
        if mode == .spectator {
            guard let away = spectatorAwayTeam, let home = spectatorHomeTeam else { return }
            createdGameID = store.scheduleObservedGame(awayTeam: away, homeTeam: home, scheduledAt: scheduledAt)
        } else {
            guard let ourTeam = selectedTeam, let opponent = selectedOpponent else { return }
            createdGameID = store.scheduleGame(
                ourTeam: ourTeam,
                opponent: opponent,
                isHome: isHome,
                scheduledAt: scheduledAt, venue: venue
            )
        }
        if let createdGameID {
            _ = store.setPostgameUploadTarget(gameID: createdGameID, teamID: shareTeamID)
            store.assignNewGame(createdGameID, toPersonalCup: personalCup)
        }
        showScheduledCreated = showResult && createdGameID != nil
    }

    private func settingPickerRow<Content: View>(title: String, icon: String, @ViewBuilder content: () -> Content) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .foregroundStyle(BMTheme.green)
                .frame(width: 30)
            Text(title)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(BMTheme.navy)
            Spacer()
            content()
        }
        .frame(minHeight: 58)
    }
}

struct OpponentTeamsView: View {
    @EnvironmentObject private var store: GameStore
    @State private var editorContext: OpponentTeamEditorContext?
    @State private var teamPendingDeletion: Team?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                SectionHeader(title: "对手球队", subtitle: "与本队资料分开保存")
                if store.opponentTeams.isEmpty {
                    BMCard {
                        VStack(spacing: 10) {
                            Image(systemName: "shield.slash")
                                .font(.system(size: 28))
                                .foregroundStyle(BMTheme.secondaryText)
                            Text("还没有对手球队")
                                .font(.system(size: 17, weight: .bold))
                                .foregroundStyle(BMTheme.navy)
                            Button("添加第一个对手") {
                                editorContext = OpponentTeamEditorContext(team: nil)
                            }
                            .fontWeight(.bold)
                            .foregroundStyle(BMTheme.green)
                        }
                        .frame(maxWidth: .infinity, minHeight: 130)
                    }
                } else {
                    ForEach(store.opponentTeams) { team in
                        HStack(spacing: 0) {
                            NavigationLink(destination: OpponentTeamDetailView(teamID: team.id)) {
                                HStack(spacing: 12) {
                                    TeamMark(team: team, size: 46)
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(team.name + (team.isDemo == true ? " · Demo" : ""))
                                            .font(.system(size: 17, weight: .bold))
                                            .foregroundStyle(BMTheme.navy)
                                        Text("\(team.city) · \(team.players.count) 名球员")
                                            .font(.system(size: 12))
                                            .foregroundStyle(BMTheme.secondaryText)
                                    }
                                    Spacer()
                                    Image(systemName: "chevron.right")
                                        .font(.system(size: 12, weight: .bold))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                                .padding(.leading, 14)
                                .padding(.vertical, 13)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("opponent-card-\(team.shortName)")

                            Menu {
                                Button("编辑球队", systemImage: "pencil") {
                                    editorContext = OpponentTeamEditorContext(team: team)
                                }
                                Button("删除球队", systemImage: "trash", role: .destructive) {
                                    teamPendingDeletion = team
                                }
                            } label: {
                                Image(systemName: "ellipsis.circle")
                                    .font(.system(size: 20))
                                    .foregroundStyle(BMTheme.secondaryText)
                                    .frame(width: 50, height: 58)
                            }
                        }
                        .background(BMTheme.surface)
                        .clipShape(RoundedRectangle(cornerRadius: 15))
                    }
                }
            }
            .padding(BMTheme.horizontalPadding)
        }
        .bmScreenBackground()
        .navigationTitle("对手管理")
        .alert("球队暂不能删除", isPresented: Binding(get: { store.actionErrorMessage != nil }, set: { if !$0 { store.actionErrorMessage = nil } })) {
            Button("查看比赛／赛程") { store.selectedTab = 0; store.actionErrorMessage = nil }
            Button("知道了", role: .cancel) { store.actionErrorMessage = nil }
        } message: { Text(store.actionErrorMessage ?? "") }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { editorContext = OpponentTeamEditorContext(team: nil) } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("添加对手球队")
                .accessibilityIdentifier("add-opponent-team")
            }
        }
        .sheet(item: $editorContext) { context in
            TeamEditorSheet(team: context.team, isOpponent: true)
                .environmentObject(store)
        }
        .confirmationDialog(
            "删除对手球队？",
            isPresented: Binding(
                get: { teamPendingDeletion != nil },
                set: { if !$0 { teamPendingDeletion = nil } }
            ),
            presenting: teamPendingDeletion
        ) { team in
            Button("删除“\(team.name)”", role: .destructive) {
                _ = store.deleteOpponentTeam(id: team.id)
                teamPendingDeletion = nil
            }
            Button("取消", role: .cancel) { teamPendingDeletion = nil }
        } message: { team in
            Text("该球队与 \(team.players.count) 名球员会从可选对手中删除；已完成的比赛记录不受影响。")
        }
    }
}

struct OpponentTeamDetailView: View {
    @EnvironmentObject private var store: GameStore
    let teamID: UUID
    @State private var playerEditorContext: PlayerEditorContext?
    @State private var playerPendingDeletion: Player?
    @State private var showBulkImport = false

    var body: some View {
        Group {
            if let team = store.opponentTeam(withID: teamID) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        BMCard {
                            HStack {
                                TeamMark(team: team, size: 52)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(team.name + (team.isDemo == true ? " · Demo" : ""))
                                        .font(.system(size: 20, weight: .black))
                                        .foregroundStyle(BMTheme.navy)
                                    Text("\(team.city) · \(team.players.count) 名球员")
                                        .font(.system(size: 13))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                                Spacer()
                                VStack(spacing: 2) {
                                    Text("\(team.players.count)")
                                        .font(.title2.bold()).foregroundStyle(BMTheme.green)
                                        .accessibilityIdentifier("roster-player-count")
                                    Text("球员").font(.caption)
                                }
                            }
                        }

                        HStack {
                            SectionHeader(title: "对手名单")
                            Button {
                                playerEditorContext = PlayerEditorContext(teamID: teamID, player: nil)
                            } label: {
                                Label("添加", systemImage: "person.badge.plus")
                                    .font(.system(size: 14, weight: .bold))
                            }
                            .foregroundStyle(BMTheme.green)
                            .accessibilityIdentifier("add-opponent-player")
                            Button("批量输入") { showBulkImport = true }
                                .font(.system(size: 14, weight: .semibold)).foregroundStyle(BMTheme.green)
                                .accessibilityIdentifier("bulk-add-players")
                        }

                        if team.players.count < 9 {
                            Button {
                                fillPlaceholderPlayers(team)
                            } label: {
                                Label("补足到 9 名占位球员", systemImage: "wand.and.stars")
                            }
                            .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                            .accessibilityIdentifier("fill-opponent-roster")
                        }

                        if team.players.isEmpty {
                            BMCard {
                                Text("添加真实姓名，或先用占位球员快速开始。")
                                    .font(.system(size: 14))
                                    .foregroundStyle(BMTheme.secondaryText)
                                    .frame(maxWidth: .infinity, minHeight: 80)
                            }
                        } else {
                            ForEach(team.sortedPlayers) { player in
                                HStack {
                                    PlayerRow(player: player)
                                    Menu {
                                        Button("编辑球员", systemImage: "pencil") {
                                            playerEditorContext = PlayerEditorContext(teamID: teamID, player: player)
                                        }
                                        Button("删除球员", systemImage: "trash", role: .destructive) {
                                            playerPendingDeletion = player
                                        }
                                    } label: {
                                        Image(systemName: "ellipsis.circle")
                                            .font(.system(size: 20))
                                            .foregroundStyle(BMTheme.secondaryText)
                                    }
                                }
                                .padding(14)
                                .background(BMTheme.surface)
                                .clipShape(RoundedRectangle(cornerRadius: 15))
                            }
                        }
                    }
                    .padding(BMTheme.horizontalPadding)
                }
            } else {
                VStack(spacing: 12) {
                    Image(systemName: "shield.slash")
                        .font(.system(size: 32))
                        .foregroundStyle(BMTheme.secondaryText)
                    Text("对手球队不存在")
                        .font(.system(size: 19, weight: .bold))
                        .foregroundStyle(BMTheme.navy)
                    Text("该球队可能已经被删除。")
                        .font(.system(size: 14))
                        .foregroundStyle(BMTheme.secondaryText)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .bmScreenBackground()
        .navigationTitle("对手名单")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showBulkImport) {
            LocalBulkRosterImportSheet(teamID: teamID, isOpponent: true).environmentObject(store)
        }
        .sheet(item: $playerEditorContext) { context in
            PlayerEditorSheet(teamID: context.teamID, player: context.player, isOpponent: true)
                .environmentObject(store)
        }
        .confirmationDialog(
            "删除球员？",
            isPresented: Binding(
                get: { playerPendingDeletion != nil },
                set: { if !$0 { playerPendingDeletion = nil } }
            ),
            presenting: playerPendingDeletion
        ) { player in
            Button("删除“\(player.name)”", role: .destructive) {
                store.deleteOpponentPlayer(from: teamID, playerID: player.id)
                playerPendingDeletion = nil
            }
            Button("取消", role: .cancel) { playerPendingDeletion = nil }
        }
    }

    private func fillPlaceholderPlayers(_ team: Team) {
        let usedNumbers = Set(team.players.flatMap(\.numbers))
        var number = 1
        for index in team.players.count..<9 {
            while usedNumbers.contains(number) { number += 1 }
            _ = store.addOpponentPlayer(
                to: team.id,
                chineseName: "对手球员 \(index + 1)",
                englishName: "Opponent \(index + 1)",
                numbers: [number]
            )
            number += 1
        }
    }
}

struct ScheduledGamePreparationView: View {
    @EnvironmentObject private var store: GameStore
    let gameID: UUID

    @State private var rules = GameRules()
    @State private var pitchLimitText = "80"
    @State private var didLoadRules = false
    @State private var showLineup = false

    private var stored: StoredGame? {
        store.games.first(where: { $0.id == gameID && $0.status == .scheduled })
    }

    private var localTeam: Team? {
        guard let id = stored?.ourTeamID else { return nil }
        return store.team(withID: id)
    }

    private var localOpponent: Team? {
        guard let id = stored?.opponentTeamID else { return nil }
        return store.opponentTeam(withID: id)
    }

    private var observedAwayTeam: Team? {
        guard let id = stored?.state.awayTeam.id else { return nil }
        return store.opponentTeam(withID: id)
    }

    private var observedHomeTeam: Team? {
        guard let id = stored?.state.homeTeam.id else { return nil }
        return store.opponentTeam(withID: id)
    }

    private var configuredRules: GameRules {
        var result = rules
        if rules.pitchLimit != nil { result.pitchLimit = PitchLimitInput.value(pitchLimitText) }
        return result
    }

    private var validationMessages: [String] {
        guard let stored else { return ["比赛安排不存在"] }
        if rules.pitchLimit != nil, configuredRules.pitchLimit == nil { return [PitchLimitInput.invalidMessage] }
        let requiredPlayers = rules.fieldersCount + (rules.designatedHitterEnabled && !rules.twoWayPlayerEnabled ? 1 : 0)
        if stored.isObservation {
            guard let away = observedAwayTeam, let home = observedHomeTeam else {
                return ["观赛球队已被删除，请重新创建比赛安排"]
            }
            return [
                away.players.count < requiredPlayers
                    ? "客队至少需要 \(requiredPlayers) 名球员，当前有 \(away.players.count) 名"
                    : nil,
                home.players.count < requiredPlayers
                    ? "主队至少需要 \(requiredPlayers) 名球员，当前有 \(home.players.count) 名"
                    : nil
            ].compactMap { $0 }
        }
        guard let team = localTeam, let opponent = localOpponent else {
            return ["参赛球队已被删除，请重新创建比赛安排"]
        }
        return [
            team.players.count < requiredPlayers
                ? "本队至少需要 \(requiredPlayers) 名球员，当前有 \(team.players.count) 名"
                : nil,
            opponent.players.count < requiredPlayers
                ? "对手至少需要 \(requiredPlayers) 名球员，当前有 \(opponent.players.count) 名"
                : nil
        ].compactMap { $0 }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                BMCard {
                    VStack(alignment: .leading, spacing: 6) {
                        Label("赛前准备", systemImage: "checklist")
                            .font(.system(size: 18, weight: .bold))
                            .foregroundStyle(BMTheme.green)
                        Text("可补充双方名单、确认比赛规则，再设置本场棒次与守位。已经提前设置过的内容会保留，可继续修改。")
                            .font(.system(size: 13))
                            .foregroundStyle(BMTheme.secondaryText)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                SectionHeader(title: "球队名单", subtitle: "不足时可先进入补充")
                if let stored, stored.isObservation {
                    rosterLink(team: observedAwayTeam, role: "客队名单", isOpponent: true)
                    rosterLink(team: observedHomeTeam, role: "主队名单", isOpponent: true)
                } else {
                    rosterLink(team: localTeam, role: "本队名单", isOpponent: false)
                    rosterLink(team: localOpponent, role: "对手名单", isOpponent: true)
                }

                GameRulesEditor(rules: $rules, pitchLimitText: $pitchLimitText)

                if !validationMessages.isEmpty {
                    BMCard {
                        VStack(alignment: .leading, spacing: 7) {
                            ForEach(validationMessages, id: \.self) { message in
                                Label(message, systemImage: "exclamationmark.triangle.fill")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundStyle(BMTheme.orange)
                            }
                        }
                    }
                }

                if let stored = store.games.first(where: { $0.id == gameID }), stored.sharedGameID == nil {
                    BMCard { LocalMatchShareView(game: stored) }
                }
                Button {
                    showLineup = true
                } label: {
                    HStack {
                        Text("下一步：确认阵容")
                        Spacer()
                        Image(systemName: "arrow.right")
                    }
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(!validationMessages.isEmpty)
                .opacity(validationMessages.isEmpty ? 1 : 0.45)
                .accessibilityIdentifier("continue-scheduled-lineup")
            }
            .padding(BMTheme.horizontalPadding)
        }
        .bmScreenBackground()
        .navigationTitle("赛前设置")
        .scrollDismissesKeyboard(.interactively)
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard !didLoadRules, let stored else { return }
            rules = stored.rules
            pitchLimitText = stored.rules.pitchLimit.map(String.init) ?? "80"
            didLoadRules = true
        }
        .navigationDestination(isPresented: $showLineup) {
            if let stored, stored.isObservation,
               let away = observedAwayTeam,
               let home = observedHomeTeam {
                ObservedGameLineupView(
                    awayTeam: away,
                    homeTeam: home,
                    rules: configuredRules,
                    startImmediately: true,
                    scheduledGameID: gameID,
                    initialAwayLineup: stored.savedStartingLineup(home: false),
                    initialHomeLineup: stored.savedStartingLineup(home: true)
                )
            } else if let stored,
                      let team = localTeam,
                      let opponent = localOpponent {
                ObservedGameLineupView(
                    awayTeam: stored.isHome ? opponent : team,
                    homeTeam: stored.isHome ? team : opponent,
                    rules: configuredRules,
                    startImmediately: true,
                    scheduledGameID: gameID,
                    ourTeamID: team.id,
                    initialAwayLineup: stored.savedStartingLineup(home: false),
                    initialHomeLineup: stored.savedStartingLineup(home: true)
                )
            }
        }
    }

    @ViewBuilder
    private func rosterLink(team: Team?, role: String, isOpponent: Bool) -> some View {
        if let team {
            NavigationLink {
                if isOpponent {
                    OpponentTeamDetailView(teamID: team.id)
                } else {
                    TeamDetailView(teamID: team.id)
                }
            } label: {
                HStack(spacing: 12) {
                    TeamMark(team: team, size: 42)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(role)
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(BMTheme.secondaryText)
                        Text("\(team.name) · \(team.players.count) 人")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(BMTheme.navy)
                    }
                    Spacer()
                    Image(systemName: "person.badge.plus")
                        .foregroundStyle(BMTheme.green)
                    Image(systemName: "chevron.right")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(BMTheme.secondaryText)
                }
                .padding(13)
                .background(BMTheme.surface)
                .clipShape(RoundedRectangle(cornerRadius: 15))
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("scheduled-roster-\(role)")
        }
    }
}

private struct PitchLimitInput: View {
    @Binding var text: String
    @FocusState private var focused: Bool

    static let invalidMessage = "投球上限请输入 1 至 1,000,000 的整数。"

    static func value(_ text: String) -> Int? {
        let normalized = text.trimmingCharacters(in: .whitespacesAndNewlines)
            .applyingTransform(.fullwidthToHalfwidth, reverse: false)
        guard let normalized, let limit = Int(normalized), (1...1_000_000).contains(limit) else { return nil }
        return limit
    }

    var body: some View {
        HStack(spacing: 6) {
            TextField("球数", text: $text)
                .keyboardType(.numberPad)
                .multilineTextAlignment(.trailing)
                .textFieldStyle(.roundedBorder)
                .frame(width: 100)
                .accessibilityLabel("投球上限")
                .accessibilityIdentifier("pitch-limit-input")
                .focused($focused)
            Text("球").foregroundStyle(BMTheme.secondaryText)
        }
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                if focused {
                    Spacer()
                    Button("完成") { focused = false }.accessibilityIdentifier("dismiss-pitch-limit-keyboard")
                }
            }
        }
    }
}

private struct GameRulesEditor: View {
    @Binding var rules: GameRules
    @Binding var pitchLimitText: String

    private var hasTimeLimit: Binding<Bool> {
        Binding(
            get: { rules.timeLimitMinutes != nil },
            set: { enabled in
                rules.timeLimitMinutes = enabled ? (rules.timeLimitMinutes ?? 90) : nil
                rules.timeWarningMinutes = enabled ? (rules.timeWarningMinutes ?? 10) : nil
            }
        )
    }

    private var hasPitchLimit: Binding<Bool> {
        Binding(
            get: { rules.pitchLimit != nil },
            set: { enabled in
                rules.pitchLimit = enabled ? (rules.pitchLimit ?? 80) : nil
                rules.pitchWarningRemaining = enabled ? (rules.pitchWarningRemaining ?? 10) : nil
            }
        )
    }

    private var hasPitcherInningsLimit: Binding<Bool> {
        Binding(
            get: { rules.pitcherInningsLimit != nil },
            set: { enabled in rules.pitcherInningsLimit = enabled ? (rules.pitcherInningsLimit ?? 3) : nil }
        )
    }

    private var usesDesignatedHitter: Binding<Bool> {
        Binding(
            get: { rules.designatedHitterEnabled },
            set: { enabled in
                rules.usesDesignatedHitter = enabled
                if !enabled { rules.allowsTwoWayPlayer = false }
            }
        )
    }

    private var allowsTwoWayPlayer: Binding<Bool> {
        Binding(
            get: { rules.twoWayPlayerEnabled },
            set: { rules.allowsTwoWayPlayer = $0 }
        )
    }

    var body: some View {
        RecordingMethodPicker(method: Binding(get: { rules.effectiveRecordingMethod }, set: { rules.recordingMethod = $0 }))
        SectionHeader(title: "比赛规则")
        BMCard {
            VStack(spacing: 0) {
            BM11RulesControls(rules: $rules)
                settingPickerRow(title: "规定局数", icon: "number.circle.fill") {
                    Picker("规定局数", selection: $rules.scheduledInnings) {
                        ForEach(1...9, id: \.self) { Text("\($0) 局").tag($0) }
                    }
                    .pickerStyle(.menu)
                }
                Divider().padding(.leading, 42)
                settingPickerRow(title: "守备人数", icon: "person.3.fill") {
                    Picker("守备人数", selection: $rules.fieldersCount) {
                        ForEach(rules.isSlowPitch ? [10] : Array(6...9), id: \.self) { Text("\($0) 人").tag($0) }
                    }
                    .pickerStyle(.menu)
                }
                Divider().padding(.leading, 42)
                Toggle("启用指定打击 DH", isOn: usesDesignatedHitter)
                    .disabled(rules.gameMode != .standard)
                    .font(.system(size: 15, weight: .semibold))
                    .tint(BMTheme.green)
                    .frame(minHeight: 54)
                if rules.designatedHitterEnabled {
                    Divider().padding(.leading, 42)
                    Toggle("允许投手兼任 DH（大谷条款）", isOn: allowsTwoWayPlayer)
                        .font(.system(size: 14, weight: .semibold))
                        .tint(BMTheme.green)
                        .frame(minHeight: 54)
                }
            }
        }

        SectionHeader(title: "时间与投球提醒", subtitle: "只提醒，不自动结束比赛")
        BMCard {
            VStack(spacing: 0) {
                Toggle("比赛时间限制", isOn: hasTimeLimit)
                    .font(.system(size: 15, weight: .semibold))
                    .tint(BMTheme.green)
                    .frame(minHeight: 54)
                if rules.timeLimitMinutes != nil {
                    Divider()
                    settingPickerRow(title: "比赛时长", icon: "timer") {
                        Picker(
                            "比赛时长",
                            selection: Binding(
                                get: { rules.timeLimitMinutes ?? 90 },
                                set: { rules.timeLimitMinutes = $0 }
                            )
                        ) {
                            ForEach([60, 75, 90, 120], id: \.self) { Text("\($0) 分钟").tag($0) }
                        }
                        .pickerStyle(.menu)
                    }
                    Divider().padding(.leading, 42)
                    settingPickerRow(title: "提前提醒", icon: "bell.fill") {
                        Picker(
                            "提前提醒",
                            selection: Binding(
                                get: { rules.timeWarningMinutes ?? 10 },
                                set: { rules.timeWarningMinutes = $0 }
                            )
                        ) {
                            ForEach([5, 10, 15, 20], id: \.self) { Text("剩余 \($0) 分").tag($0) }
                        }
                        .pickerStyle(.menu)
                    }
                }

                Divider()
                Toggle("单投手球数限制", isOn: hasPitchLimit)
                    .disabled(rules.gameMode == .coachPitch)
                    .font(.system(size: 15, weight: .semibold))
                    .tint(BMTheme.green)
                    .frame(minHeight: 54)
                if rules.pitchLimit != nil {
                    Divider()
                    settingPickerRow(title: "投球上限", icon: "baseball.fill") {
                        PitchLimitInput(text: $pitchLimitText)
                    }
                    Text("球数到限只提醒，可继续记分。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Divider().padding(.leading, 42)
                    settingPickerRow(title: "提前提醒", icon: "bell.fill") {
                        Picker(
                            "投球提醒",
                            selection: Binding(
                                get: { rules.pitchWarningRemaining ?? 10 },
                                set: { rules.pitchWarningRemaining = $0 }
                            )
                        ) {
                            ForEach([5, 10, 15, 20], id: \.self) { Text("剩余 \($0) 球").tag($0) }
                        }
                        .pickerStyle(.menu)
                    }
                }

                Divider()
                Toggle("单投手局数限制", isOn: hasPitcherInningsLimit)
                    .disabled(rules.gameMode == .coachPitch)
                    .font(.system(size: 15, weight: .semibold))
                    .tint(BMTheme.green)
                    .frame(minHeight: 54)
                if rules.pitcherInningsLimit != nil {
                    Divider()
                    Text("达到球数或登板局数只提醒，仍可继续记分。明确确认登板即计一局，自动沿用投手时实际投球才计新局。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                    settingPickerRow(title: "投球局数上限", icon: "number.circle.fill") {
                        Picker(
                            "投球局数上限",
                            selection: Binding(
                                get: { rules.pitcherInningsLimit ?? 3 },
                                set: { rules.pitcherInningsLimit = $0 }
                            )
                        ) {
                            ForEach(1...7, id: \.self) { Text("\($0) 局").tag($0) }
                        }
                        .pickerStyle(.menu)
                    }
                }
            }
        }
    }

    private func settingPickerRow<Content: View>(
        title: String,
        icon: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .foregroundStyle(BMTheme.green)
                .frame(width: 30)
            Text(title)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(BMTheme.navy)
            Spacer()
            content()
        }
        .frame(minHeight: 58)
    }
}

struct LineupSelectionView: View {
    @EnvironmentObject private var store: GameStore
    let opponent: Team
    let isHome: Bool
    let rules: GameRules
    let scheduledAt: Date
    let startImmediately: Bool
    let lineupTeamID: UUID?
    let scheduledGameID: UUID?

    @State private var assignments: [LineupAssignment]
    @State private var showConfirmation = false
    @State private var showGame = false
    @State private var showScheduledCreated = false
    @State private var createdGameID: UUID?
    @State private var posterGame: StoredGame?
    @State private var historyMessage: String?
    @State private var draggingPlayerID: UUID?

    init(
        opponent: Team,
        isHome: Bool,
        rules: GameRules,
        scheduledAt: Date = Date(),
        startImmediately: Bool = true,
        lineupTeamID: UUID? = nil,
        scheduledGameID: UUID? = nil,
        initialLineup: [LineupAssignment] = []
    ) {
        self.opponent = opponent
        self.isHome = isHome
        self.rules = rules
        self.scheduledAt = scheduledAt
        self.startImmediately = startImmediately
        self.lineupTeamID = lineupTeamID
        self.scheduledGameID = scheduledGameID
        _assignments = State(initialValue: initialLineup)
    }

    init(opponent: Team, isHome: Bool, innings: Int) {
        self.init(
            opponent: opponent,
            isHome: isHome,
            rules: GameRules(scheduledInnings: innings),
            scheduledAt: Date(),
            startImmediately: true
        )
    }

    private var lineupTeam: Team {
        lineupTeamID.flatMap(store.team(withID:)) ?? store.currentTeam ?? Team(name: "请选择球队", shortName: "", city: "", players: [])
    }

    private var benchPlayers: [Player] {
        lineupTeam.sortedPlayers.filter { player in
            !assignments.contains(where: { $0.playerID == player.id })
        }
    }

    private var designatedHitter: Player? {
        if rules.twoWayPlayerEnabled,
           let pitcherAssignment = assignments.first(where: { $0.position == .pitcher }) {
            return lineupTeam.players.first(where: { $0.id == pitcherAssignment.playerID })
        }
        return nil
    }

    private var validationMessages: [String] {
        var messages: [String] = []
        if assignments.count != rules.fieldersCount {
            messages.append("需要选择 \(rules.fieldersCount) 名先发，当前为 \(assignments.count) 名")
        }
        if Set(assignments.map(\.playerID)).count != assignments.count {
            messages.append("同一名球员不能重复进入打序")
        }
        if Set(assignments.map(\.position)).count != assignments.count {
            messages.append("同一个守备位置不能安排两名先发")
        }
        if rules.fieldersCount >= 2 && !assignments.contains(where: { $0.position == .pitcher }) {
            messages.append("先发阵容必须包含投手")
        }
        if rules.fieldersCount >= 2 && !assignments.contains(where: { $0.position == .catcher }) {
            messages.append("先发阵容必须包含捕手")
        }
        if rules.designatedHitterEnabled && designatedHitter == nil {
            messages.append("DH 赛制需要指定打者；非大谷条款时名单需比守备人数多 1 人")
        }
        return messages
    }

    var body: some View {
        if rules.separateDesignatedHitter {
            ObservedGameLineupView(
                awayTeam: isHome ? opponent : lineupTeam, homeTeam: isHome ? lineupTeam : opponent,
                rules: rules, scheduledAt: scheduledAt, startImmediately: startImmediately,
                scheduledGameID: scheduledGameID, ourTeamID: lineupTeam.id,
                initialAwayLineup: isHome ? [] : assignments, initialHomeLineup: isHome ? assignments : []
            )
        } else {
            singleTeamLineup
        }
    }

    private var singleTeamLineup: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("打序与本场守位")
                                .font(.system(size: 21, weight: .black))
                                .foregroundStyle(BMTheme.navy)
                            Text("长按球员行拖动棒次，点击守位可更改本场位置")
                                .font(.system(size: 13))
                                .foregroundStyle(BMTheme.secondaryText)
                        }
                        Spacer()
                        Text("\(assignments.count)/\(rules.fieldersCount)")
                            .font(.system(size: 17, weight: .black, design: .rounded))
                            .foregroundStyle(assignments.count == rules.fieldersCount ? BMTheme.green : BMTheme.orange)
                    }

                    HStack(spacing: 10) {
                        Button("沿用上一场") { reusePreviousLineup() }
                            .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                            .accessibilityIdentifier("reuse-previous-lineup")
                        Button("恢复默认") { assignments = defaultAssignments() }
                            .buttonStyle(SecondaryButtonStyle(color: BMTheme.orange))
                    }

                    SectionHeader(title: "先发与打序", subtitle: "守位不可重复")
                    LazyVStack(spacing: 9) {
                        ForEach(Array(assignments.enumerated()), id: \.element.playerID) { index, assignment in
                            if let player = lineupTeam.players.first(where: { $0.id == assignment.playerID }) {
                                HStack(spacing: 10) {
                                    Image(systemName: "line.3.horizontal")
                                        .font(.system(size: 15, weight: .bold))
                                        .foregroundStyle(BMTheme.secondaryText)
                                        .accessibilityLabel("拖动\(player.name)调整棒次")
                                        .accessibilityIdentifier("lineup-drag-\(player.name)")
                                        .onDrag {
                                            draggingPlayerID = assignment.playerID
                                            return NSItemProvider(object: assignment.playerID.uuidString as NSString)
                                        }
                                    Text("\(index + 1)")
                                        .font(.system(size: 15, weight: .black, design: .rounded))
                                        .foregroundStyle(.white)
                                        .frame(width: 30, height: 30)
                                        .background(BMTheme.green)
                                        .clipShape(Circle())
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(player.name)
                                            .font(.system(size: 15, weight: .bold))
                                            .foregroundStyle(BMTheme.navy)
                                        Text(player.numbersText)
                                            .font(.system(size: 11))
                                            .foregroundStyle(BMTheme.secondaryText)
                                    }
                                    Spacer()
                                    Menu {
                                        ForEach(FieldPosition.allCases) { position in
                                            Button(position.fullName) {
                                                assignments[index].position = position
                                            }
                                        }
                                    } label: {
                                        Text(assignment.position?.shortName ?? "暂不守备")
                                            .font(.system(size: 13, weight: .black))
                                            .foregroundStyle(BMTheme.green)
                                            .padding(.horizontal, 9)
                                            .padding(.vertical, 7)
                                            .background(BMTheme.greenSoft)
                                            .clipShape(Capsule())
                                    }
                                    Button { move(index, offset: -1) } label: {
                                        Image(systemName: "chevron.up")
                                    }
                                    .disabled(index == 0)
                                    Button { move(index, offset: 1) } label: {
                                        Image(systemName: "chevron.down")
                                    }
                                    .disabled(index == assignments.count - 1)
                                    Button(role: .destructive) { remove(at: index) } label: {
                                        Image(systemName: "xmark.circle.fill")
                                    }
                                }
                                .buttonStyle(.borderless)
                                .padding(12)
                                .background(BMTheme.surface)
                                .clipShape(RoundedRectangle(cornerRadius: 14))
                                .opacity(draggingPlayerID == assignment.playerID ? 0.55 : 1)
                                .onDrop(
                                    of: [UTType.text],
                                    delegate: LineupDropDelegate(
                                        targetID: assignment.playerID,
                                        assignments: $assignments,
                                        draggingPlayerID: $draggingPlayerID
                                    )
                                )
                            }
                        }
                    }

                    SectionHeader(title: "替补球员", subtitle: "\(benchPlayers.count) 人")
                    if benchPlayers.isEmpty {
                        BMCard {
                            Text("所有球员都已进入先发阵容")
                                .font(.system(size: 13))
                                .foregroundStyle(BMTheme.secondaryText)
                                .frame(maxWidth: .infinity, minHeight: 55)
                        }
                    } else {
                        LazyVStack(spacing: 9) {
                            ForEach(benchPlayers) { player in
                                Button {
                                    addStarter(player)
                                } label: {
                                    HStack {
                                        PlayerRow(player: player)
                                        Image(systemName: assignments.count < rules.fieldersCount ? "plus.circle.fill" : "person.crop.circle.badge.checkmark")
                                            .font(.system(size: 21))
                                            .foregroundStyle(assignments.count < rules.fieldersCount ? BMTheme.green : BMTheme.secondaryText)
                                    }
                                    .padding(13)
                                    .background(BMTheme.surface)
                                    .clipShape(RoundedRectangle(cornerRadius: 14))
                                }
                                .buttonStyle(.plain)
                                .disabled(assignments.count >= rules.fieldersCount)
                            }
                        }
                    }

                    if rules.designatedHitterEnabled, let designatedHitter {
                        BMCard {
                            HStack(spacing: 12) {
                                Image(systemName: "figure.baseball")
                                    .foregroundStyle(BMTheme.green)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(rules.twoWayPlayerEnabled ? "投手兼任 DH（大谷条款）" : "指定打击 DH")
                                        .font(.system(size: 14, weight: .bold))
                                        .foregroundStyle(BMTheme.navy)
                                    Text("#\(designatedHitter.numberText) \(designatedHitter.name) · 实际进入打序，投手保留守备身份")
                                        .font(.system(size: 12))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                            }
                        }
                    }

                    if !validationMessages.isEmpty {
                        BMCard {
                            VStack(alignment: .leading, spacing: 7) {
                                ForEach(validationMessages, id: \.self) { message in
                                    Label(message, systemImage: "exclamationmark.triangle.fill")
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(BMTheme.orange)
                                }
                            }
                        }
                    }
                }
                .padding(BMTheme.horizontalPadding)
            }

            Button(startImmediately ? "检查阵容并开始比赛" : "检查阵容并创建比赛") {
                showConfirmation = true
            }
            .buttonStyle(PrimaryButtonStyle())
            .disabled(!validationMessages.isEmpty)
            .opacity(validationMessages.isEmpty ? 1 : 0.45)
            .accessibilityIdentifier("confirm-lineup")
            .padding(.horizontal, BMTheme.horizontalPadding)
            .padding(.vertical, 12)
            .background(BMTheme.background)
        }
        .bmScreenBackground()
        .navigationTitle("选择先发")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            let availableIDs = Set(lineupTeam.players.map(\.id))
            assignments.removeAll { !availableIDs.contains($0.playerID) }
            normalizeBattingOrder()
            if assignments.isEmpty { assignments = defaultAssignments() }
        }
        .alert(startImmediately ? "确认开始比赛？" : "确认创建未来比赛？", isPresented: $showConfirmation) {
            Button("取消", role: .cancel) {}
            Button(startImmediately ? "开始比赛" : "创建比赛") {
                if let scheduledGameID {
                    showGame = store.startScheduledGame(
                        id: scheduledGameID,
                        rules: rules,
                        lineup: assignments
                    )
                } else {
                    createdGameID = store.startNewGame(
                        opponent: opponent,
                        isHome: isHome,
                        rules: rules,
                        lineup: assignments,
                        scheduledAt: scheduledAt,
                        startImmediately: startImmediately
                    )
                    if startImmediately {
                        showGame = createdGameID != nil
                    } else {
                        showScheduledCreated = createdGameID != nil
                    }
                }
            }
        } message: {
            Text(confirmationSummary)
        }
        .alert("无法沿用", isPresented: Binding(
            get: { historyMessage != nil },
            set: { if !$0 { historyMessage = nil } }
        )) {
            Button("知道了", role: .cancel) { historyMessage = nil }
        } message: {
            Text(historyMessage ?? "")
        }
        .sheet(item: $posterGame) { stored in
            NavigationStack {
                GamePosterView(game: stored)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("完成") { posterGame = nil; store.returnToGameHome() }
                                .accessibilityIdentifier("close-created-game-poster")
                        }
                    }
            }
        }
        .alert("比赛已创建", isPresented: $showScheduledCreated) {
            Button("返回比赛首页") { store.returnToGameHome() }
            Button("制作宣传海报") { posterGame = store.games.first { $0.id == createdGameID } }
        } message: {
            Text("比赛将在 \(scheduledAt.formatted(date: .abbreviated, time: .shortened)) 显示于“即将进行”，届时可手动开始记录。")
        }
        .navigationDestination(isPresented: $showGame) {
            ScorekeepingView(showsGameHomeButton: true)
        }
    }

    private var confirmationSummary: String {
        var parts = [
            "\(lineupTeam.shortName) 对 \(opponent.shortName)",
            isHome ? "本队为主队、后攻" : "本队为客队、先攻",
            "\(rules.scheduledInnings) 局，\(rules.fieldersCount) 人守备"
        ]
        if !startImmediately {
            parts.append("开赛：\(scheduledAt.formatted(date: .abbreviated, time: .shortened))")
        }
        if let minutes = rules.timeLimitMinutes {
            parts.append("\(minutes) 分钟限制，剩余 \(rules.timeWarningMinutes ?? 0) 分钟提醒")
        }
        if let pitches = rules.pitchLimit {
            parts.append("单投手 \(pitches) 球提醒上限，剩余 \(rules.pitchWarningRemaining ?? 0) 球提醒")
        }
        if let innings = rules.pitcherInningsLimit {
            parts.append("单投手登板 \(innings) 局时提醒（明确确认登板或实际投球计入）")
        }
        if rules.designatedHitterEnabled {
            parts.append(rules.twoWayPlayerEnabled ? "启用大谷条款" : "启用指定打击 DH")
        }
        return parts.joined(separator: "\n")
    }

    private func defaultAssignments() -> [LineupAssignment] {
        Array(lineupTeam.players.prefix(rules.fieldersCount)).enumerated().map { index, player in
            LineupAssignment(
                playerID: player.id,
                battingOrder: index + 1,
                position: FieldPosition.allCases[index]
            )
        }
    }

    private func reusePreviousLineup() {
        guard let previous = store.previousLineup(for: lineupTeam.id, excluding: scheduledGameID) else {
            historyMessage = "这支球队还没有可沿用的历史阵容。"
            return
        }
        let availableIDs = Set(lineupTeam.players.map(\.id))
        let retained = previous
            .filter { availableIDs.contains($0.playerID) }
            .prefix(rules.fieldersCount)
        guard retained.count == rules.fieldersCount else {
            historyMessage = "上一场的部分球员已不在当前名单中，请重新选择。"
            return
        }
        assignments = retained.enumerated().map { index, assignment in
            LineupAssignment(playerID: assignment.playerID, battingOrder: index + 1, position: assignment.position)
        }
    }

    private func addStarter(_ player: Player) {
        guard assignments.count < rules.fieldersCount else { return }
        let usedPositions = Set(assignments.map(\.position))
        let position = FieldPosition.allCases.first(where: { !usedPositions.contains($0) }) ?? .rightField
        assignments.append(LineupAssignment(playerID: player.id, battingOrder: assignments.count + 1, position: position))
    }

    private func remove(at index: Int) {
        assignments.remove(at: index)
        normalizeBattingOrder()
    }

    private func move(_ index: Int, offset: Int) {
        let destination = index + offset
        guard assignments.indices.contains(index), assignments.indices.contains(destination) else { return }
        assignments.swapAt(index, destination)
        normalizeBattingOrder()
    }

    private func normalizeBattingOrder() {
        for index in assignments.indices { assignments[index].battingOrder = index + 1 }
    }
}

struct ObservedGameLineupView: View {
    @EnvironmentObject private var store: GameStore
    let awayTeam: Team
    let homeTeam: Team
    let rules: GameRules
    let scheduledAt: Date
    let playedAt: Date?
    let startImmediately: Bool
    let scheduledGameID: UUID?
    let ourTeamID: UUID?
    let shareTeamID: UUID?
    let personalCup: String?
    let scheduleVenue: String
    let publishTeamSchedule: Bool
    @State private var publicationMessage: String?
    @State private var savedMessage: String?

    @State private var draggingPlayerID: UUID?
    @State private var showConfirmation = false
    @State private var scheduleDeskKey: ScheduleMatchKey?
    @State private var showGame = false
    @State private var showScheduledCreated = false
    @State private var createdGameID: UUID?
    @State private var posterGame: StoredGame?
    @State private var awayAssignments: [LineupAssignment]
    @State private var homeAssignments: [LineupAssignment]

    init(
        awayTeam: Team,
        homeTeam: Team,
        rules: GameRules,
        scheduledAt: Date = Date(),
        playedAt: Date? = nil,
        startImmediately: Bool = true,
        scheduledGameID: UUID? = nil,
        ourTeamID: UUID? = nil,
        shareTeamID: UUID? = nil,
        personalCup: String? = nil,
        scheduleVenue: String = "", publishTeamSchedule: Bool = false,
        initialAwayLineup: [LineupAssignment] = [],
        initialHomeLineup: [LineupAssignment] = []
    ) {
        self.awayTeam = awayTeam
        self.homeTeam = homeTeam
        self.rules = rules
        self.scheduledAt = scheduledAt
        self.playedAt = playedAt
        self.startImmediately = startImmediately
        self.scheduledGameID = scheduledGameID
        self.shareTeamID = shareTeamID
        self.personalCup = personalCup
        self.scheduleVenue = scheduleVenue
        self.publishTeamSchedule = publishTeamSchedule
        self.ourTeamID = ourTeamID
        _awayAssignments = State(initialValue: Self.preparedLineup(initialAwayLineup, for: awayTeam, rules: rules))
        _homeAssignments = State(initialValue: Self.preparedLineup(initialHomeLineup, for: homeTeam, rules: rules))
    }

    private static func preparedLineup(_ initial: [LineupAssignment], for team: Team, rules: GameRules) -> [LineupAssignment] {
        let playerIDs = Set(team.players.map(\.id))
        var seen = Set<UUID>()
        // Keep absent DH starters visible until the scorer explicitly replaces them.
        var result = initial.sorted { $0.battingOrder < $1.battingOrder }.filter {
            (rules.separateDesignatedHitter || playerIDs.contains($0.playerID)) && seen.insert($0.playerID).inserted
        }
        if !rules.isSlowPitch { result = Array(result.prefix(rules.fieldersCount)) }
        if rules.separateDesignatedHitter {
            seen.formUnion(result.compactMap(\.designatedHitterID))
            if !result.isEmpty && !result.contains(where: { $0.position == .pitcher }) {
                result[0].position = .pitcher
                result[0].designatedHitterID = nil
            }
        } else {
            for i in result.indices { result[i].designatedHitterID = nil }
        }
        for player in team.players where result.count < rules.fieldersCount && !seen.contains(player.id) {
            let usedPositions = Set(result.compactMap(\.position))
            let position = rules.positions.first(where: { !usedPositions.contains($0) }) ?? .rightField
            result.append(LineupAssignment(playerID: player.id, battingOrder: result.count + 1, position: position))
            seen.insert(player.id)
        }
        for index in result.indices { result[index].battingOrder = index + 1 }
        return result
    }

    private var lineupValidationMessages: [String] {
        if rules.separateDesignatedHitter {
            return [store.lineupValidationMessage(awayAssignments, team: awayTeam, rules: rules),
                    store.lineupValidationMessage(homeAssignments, team: homeTeam, rules: rules)].compactMap { $0 }
        }
        return lineupErrors(assignments: awayAssignments, role: "客队") + lineupErrors(assignments: homeAssignments, role: "主队")
    }
    private var validationMessages: [String] {
        var errors = lineupValidationMessages
        if startImmediately, let issue = rules.startingValidationMessage { errors.append(issue) }
        return errors
    }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    BMCard {
                        VStack(alignment: .leading, spacing: 7) {
                            Label(ourTeamID == nil ? "观赛记录" : "双方赛前阵容", systemImage: ourTeamID == nil ? "eye.fill" : "person.3.fill")
                                .font(.system(size: 18, weight: .bold))
                                .foregroundStyle(BMTheme.green)
                            Text(ourTeamID == nil ? "双方都不会被计为本方球队；确认双方棒次、守位和先发球员，记录过程中仍可调整。" : "分别确认双方棒次、守位和先发投手。本队比赛身份与统计保持，比赛开始后仍可调整双方阵容。")
                                .font(.system(size: 13))
                                .foregroundStyle(BMTheme.secondaryText)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }

                    editableObservedLineup(team: awayTeam, role: "客队 · 先攻", assignments: $awayAssignments)
                    editableObservedLineup(team: homeTeam, role: "主队 · 后攻", assignments: $homeAssignments)

                    if !validationMessages.isEmpty {
                        BMCard {
                            VStack(alignment: .leading, spacing: 7) {
                                ForEach(validationMessages, id: \.self) { message in
                                    Label(message, systemImage: "exclamationmark.triangle.fill")
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(BMTheme.orange)
                                }
                            }
                        }
                    }
                }
                .padding(BMTheme.horizontalPadding)
            }

            if let scheduledGameID {
                if let savedMessage { Text(savedMessage).font(.footnote).foregroundStyle(BMTheme.green) }
                Button("保存赛前阵容") {
                    if saveLineups(for: scheduledGameID) {
                        savedMessage = "双方阵容已保存，可继续调整或稍后开赛"
                    }
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(!lineupValidationMessages.isEmpty)
                .accessibilityIdentifier("save-pregame-lineups")
                .padding(.horizontal, BMTheme.horizontalPadding)
            }
            Button(startImmediately ? "确认双方阵容并开始记录" : "确认双方阵容并创建比赛") {
                if let scheduledGameID {
                    guard let game = store.games.first(where: { $0.id == scheduledGameID }) else {
                        store.actionErrorMessage = String(localized: "比赛安排已变化，请返回比赛安排核对。")
                        return
                    }
                    if let key = store.scheduleKey(game) {
                        guard saveLineups(for: scheduledGameID) else { return }
                        scheduleDeskKey = key
                        return
                    }
                }
                showConfirmation = true
            }
            .buttonStyle(PrimaryButtonStyle())
            .disabled(!validationMessages.isEmpty || createdGameID != nil)
            .opacity(validationMessages.isEmpty ? 1 : 0.45)
            .accessibilityIdentifier(ourTeamID == nil ? "confirm-observed-lineup" : "confirm-lineup")
            .padding(.horizontal, BMTheme.horizontalPadding)
            .padding(.vertical, 12)
            .background(BMTheme.background)
        }
        .bmScreenBackground()
        .navigationTitle(ourTeamID == nil ? "观赛阵容" : "双方阵容")
        .navigationBarTitleDisplayMode(.inline)
        .gameActionErrorAlert(store)
        .alert(ourTeamID == nil ? (startImmediately ? "开始观赛记录？" : "创建未来观赛？") : (startImmediately ? "建立比赛并开始记录？" : "确认创建未来比赛？"), isPresented: $showConfirmation) {
            Button("取消", role: .cancel) {}
            Button(startImmediately ? "开始记录" : "创建比赛") {
                if let ourTeamID {
                    let isHome = homeTeam.id == ourTeamID
                    let opponent = isHome ? awayTeam : homeTeam
                    let ownLineup = isHome ? homeAssignments : awayAssignments
                    let opponentLineup = isHome ? awayAssignments : homeAssignments
                    if let scheduledGameID {
                        showGame = store.startScheduledGame(id: scheduledGameID, rules: rules, lineup: ownLineup, opponentLineup: opponentLineup)
                    } else {
                        store.setCurrentTeam(id: ourTeamID)
                        createdGameID = store.startNewGame(opponent: opponent, isHome: isHome, rules: rules, lineup: ownLineup,
                                                          opponentLineup: opponentLineup, scheduledAt: scheduledAt, playedAt: playedAt, startImmediately: startImmediately)
                        if startImmediately { showGame = createdGameID != nil }
                        else if let id = createdGameID {
                            if !scheduleVenue.isEmpty { store.saveScheduleVenue(id, venue: scheduleVenue) }
                            if publishTeamSchedule {
                                Task { @MainActor in
                                    do { try await store.publishSchedule(id, date: scheduledAt, venue: scheduleVenue)
                                        publicationMessage = "球队赛程已发布。"
                                    } catch { publicationMessage = "球队发布尚未确认，可从比赛安排重试。" + error.localizedDescription }
                                    showScheduledCreated = true
                                }
                            } else { showScheduledCreated = true }
                        }
                    }
                } else if let scheduledGameID {
                    showGame = store.startScheduledObservedGame(
                        id: scheduledGameID,
                        rules: rules,
                        awayLineup: awayAssignments,
                        homeLineup: homeAssignments
                    )
                } else {
                    createdGameID = store.createObservedGame(
                        awayTeam: awayTeam,
                        homeTeam: homeTeam,
                        rules: rules,
                        awayLineup: awayAssignments,
                        homeLineup: homeAssignments,
                        scheduledAt: scheduledAt,
                        playedAt: playedAt,
                        startImmediately: startImmediately
                    )
                    if startImmediately { showGame = createdGameID != nil } else { showScheduledCreated = createdGameID != nil }
                }
            }
        } message: {
            Text(confirmationSummary)
        }
        .onChange(of: createdGameID) { id in
            if let id {
                _ = store.setPostgameUploadTarget(gameID: id, teamID: shareTeamID)
                store.assignNewGame(id, toPersonalCup: personalCup)
            }
        }
        .sheet(item: $posterGame) { stored in
            NavigationStack {
                GamePosterView(game: stored)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("完成") { posterGame = nil; store.returnToGameHome() }
                                .accessibilityIdentifier("close-created-game-poster")
                        }
                    }
            }
        }
        .alert("比赛已创建", isPresented: $showScheduledCreated) {
            Button("返回比赛首页") { store.returnToGameHome() }
            Button("制作宣传海报") { posterGame = store.games.first { $0.id == createdGameID } }
        } message: {
            Text(publicationMessage ?? "双方阵容已保存，可从比赛首页的“即将进行”中继续调整并开赛。")
        }
        .navigationDestination(isPresented: Binding(
            get: { scheduleDeskKey != nil },
            set: { if !$0 { scheduleDeskKey = nil } }
        )) {
            if let scheduleDeskKey {
                ScheduleScoringDesk(key: scheduleDeskKey, useSavedPregameLineup: true)
            }
        }
        .navigationDestination(isPresented: $showGame) {
            ScorekeepingView(showsGameHomeButton: true)
        }
    }

    private func saveLineups(for gameID: UUID) -> Bool {
        savedMessage = nil
        return store.saveScheduledLineups(id: gameID, rules: rules, awayLineup: awayAssignments, homeLineup: homeAssignments)
    }

    private func editableObservedLineup(
        team: Team,
        role: String,
        assignments: Binding<[LineupAssignment]>
    ) -> some View {
        let selectedIDs = Set(assignments.wrappedValue.map(\.playerID))
        let bench = team.sortedPlayers.filter { !selectedIDs.contains($0.id) }
        return VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: role, subtitle: "\(team.name) · \(assignments.wrappedValue.count) 棒 · 守备 \(assignments.wrappedValue.compactMap(\.position).count)/\(rules.fieldersCount)")
            if let previous = store.previousLineup(for: team.id, excluding: scheduledGameID, mode: rules.gameMode) {
                Button("沿用上一场阵容") {
                    if rules.separateDesignatedHitter {
                        assignments.wrappedValue = Self.preparedLineup(previous, for: team, rules: rules)
                        return
                    }
                    let rosterIDs = Set(team.players.map(\.id))
                    assignments.wrappedValue = previous.filter { rosterIDs.contains($0.playerID) }.enumerated().map {
                        LineupAssignment(playerID: $0.element.playerID, battingOrder: $0.offset + 1, position: $0.element.position)
                    }
                }
            }
            if rules.isSlowPitch {
                Menu("增加打者／全员加入") {
                    ForEach(bench) { player in
                        Button(player.lineupSelectionText) {
                            assignments.wrappedValue.append(LineupAssignment(playerID: player.id, battingOrder: assignments.wrappedValue.count + 1, position: nil))
                        }
                    }
                    Button("全员加入打序") {
                        for player in bench { assignments.wrappedValue.append(LineupAssignment(playerID: player.id, battingOrder: assignments.wrappedValue.count + 1, position: nil)) }
                    }
                }
            }
            if rules.separateDesignatedHitter {
                StartingDHRows(team: team, assignments: assignments)
            } else {
                standardRows(assignments, team: team, bench: bench, role: role)
            }
        }
    }

    private func standardRows(_ assignments: Binding<[LineupAssignment]>, team: Team, bench: [Player], role: String) -> some View {
        ForEach(Array(assignments.wrappedValue.enumerated()), id: \.element.playerID) { index, assignment in
            if let player = team.players.first(where: { $0.id == assignment.playerID }) {
                HStack(spacing: 8) {
                    Text("\(index + 1)")
                        .font(.system(size: 14, weight: .black, design: .rounded))
                        .foregroundStyle(.white)
                        .frame(width: 29, height: 29)
                        .background(BMTheme.green)
                        .clipShape(Circle())
                        .accessibilityIdentifier("observed-lineup-order-\(assignment.playerID)")
                    VStack(alignment: .leading, spacing: 2) {
                        Text(player.name)
                            .font(.system(size: 14, weight: .bold))
                            .foregroundStyle(BMTheme.navy)
                        Text(player.numbersText)
                            .font(.system(size: 11))
                            .foregroundStyle(BMTheme.secondaryText)
                    }
                    Spacer()
                    if rules.isSlowPitch {
                        Button(role: .destructive) {
                            assignments.wrappedValue.remove(at: index)
                            for slot in assignments.wrappedValue.indices { assignments.wrappedValue[slot].battingOrder = slot + 1 }
                        } label: { Image(systemName: "minus.circle") }
                    }
                    if !bench.isEmpty {
                        Menu {
                            ForEach(bench) { replacement in
                                Button(replacement.lineupSelectionText) {
                                    assignments.wrappedValue[index].playerID = replacement.id
                                }
                            }
                        } label: {
                            Image(systemName: "person.2.badge.gearshape.fill")
                                .foregroundStyle(BMTheme.secondaryText)
                        }
                        .accessibilityLabel("更换\(player.name)")
                        .accessibilityIdentifier("lineup-player-menu-\(role)-\(index)")
                    }
                    Menu {
                        if rules.isSlowPitch {
                            Button("暂不守备 · 额外打者") { assignments.wrappedValue[index].position = nil }
                        }
                        ForEach(rules.positions) { position in
                            Button(position.fullName) {
                                let previous = assignments.wrappedValue[index].position
                                if let other = assignments.wrappedValue.indices.first(where: { $0 != index && assignments.wrappedValue[$0].position == position }) {
                                    assignments.wrappedValue[other].position = previous
                                }
                                assignments.wrappedValue[index].position = position
                            }
                        }
                    } label: {
                        Text(assignment.position?.shortName ?? "暂不守备")
                            .font(.system(size: 12, weight: .bold))
                            .foregroundStyle(BMTheme.green)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 6)
                            .background(BMTheme.greenSoft)
                            .clipShape(Capsule())
                    }
                    Button {
                        moveObservedLineup(assignments, index: index, offset: -1)
                    } label: {
                        Image(systemName: "chevron.up")
                    }
                    .disabled(index == 0)
                    Button {
                        moveObservedLineup(assignments, index: index, offset: 1)
                    } label: {
                        Image(systemName: "chevron.down")
                    }
                    .accessibilityLabel("下移\(player.name)的棒次")
                    .accessibilityIdentifier("lineup-move-down-\(role)-\(index)")
                    .disabled(index == assignments.wrappedValue.count - 1)
                }
                .buttonStyle(.borderless)
                .padding(12)
                .background(BMTheme.surface)
                .clipShape(RoundedRectangle(cornerRadius: 13))
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("observed-lineup-row-\(team.id)-\(assignment.playerID)")
                .onDrag {
                    draggingPlayerID = assignment.playerID
                    return NSItemProvider(object: assignment.playerID.uuidString as NSString)
                }
                .onDrop(of: [UTType.text], delegate: LineupDropDelegate(
                    targetID: assignment.playerID, assignments: assignments,
                    draggingPlayerID: $draggingPlayerID))
            }
        }
    }

    private func moveObservedLineup(
        _ assignments: Binding<[LineupAssignment]>,
        index: Int,
        offset: Int
    ) {
        let destination = index + offset
        guard assignments.wrappedValue.indices.contains(index),
              assignments.wrappedValue.indices.contains(destination) else { return }
        assignments.wrappedValue.swapAt(index, destination)
        for position in assignments.wrappedValue.indices {
            assignments.wrappedValue[position].battingOrder = position + 1
        }
    }

    private func lineupErrors(assignments: [LineupAssignment], role: String) -> [String] {
        var messages: [String] = []
        if rules.isSlowPitch ? assignments.count < 10 : assignments.count != rules.fieldersCount {
            messages.append("\(role)需要至少 \(rules.fieldersCount) 个有效棒次")
        }
        if Set(assignments.map(\.playerID)).count != assignments.count {
            messages.append("\(role)先发球员不能重复")
        }
        let defense = assignments.compactMap(\.position)
        if defense.count != rules.fieldersCount { messages.append("\(role)需要 \(rules.fieldersCount) 人守备，当前 \(defense.count) 人") }
        if Set(defense).count != defense.count {
            messages.append("\(role)守备位置不能重复")
        }
        if !assignments.contains(where: { $0.position == .pitcher }) {
            messages.append("\(role)必须包含投手")
        }
        if !assignments.contains(where: { $0.position == .catcher }) {
            messages.append("\(role)必须包含捕手")
        }
        return messages
    }

    private var confirmationSummary: String {
        var text = "\(awayTeam.shortName)（客队）对 \(homeTeam.shortName)（主队）\n\(rules.summary)"
        if rules.separateDesignatedHitter {
            for (team, order) in [(awayTeam, awayAssignments), (homeTeam, homeAssignments)] {
                if let detail = StartingLineup(slots: order).summary(for: team) { text += "\n" + detail }
            }
        }
        if let playedAt { text += "\n补填比赛：\(playedAt.formatted(date: .abbreviated, time: .shortened))" }
        if !startImmediately {
            text += "\n开赛：\(scheduledAt.formatted(date: .abbreviated, time: .shortened))"
        }
        return text
    }
}

private struct LineupDropDelegate: DropDelegate {
    let targetID: UUID
    @Binding var assignments: [LineupAssignment]
    @Binding var draggingPlayerID: UUID?

    func dropEntered(info: DropInfo) {
        guard let draggingPlayerID,
              draggingPlayerID != targetID,
              let sourceIndex = assignments.firstIndex(where: { $0.playerID == draggingPlayerID }),
              let targetIndex = assignments.firstIndex(where: { $0.playerID == targetID }) else { return }
        withAnimation(.easeInOut(duration: 0.18)) {
            assignments.move(
                fromOffsets: IndexSet(integer: sourceIndex),
                toOffset: targetIndex > sourceIndex ? targetIndex + 1 : targetIndex
            )
            for index in assignments.indices {
                assignments[index].battingOrder = index + 1
            }
        }
    }

    func dropUpdated(info: DropInfo) -> DropProposal? {
        DropProposal(operation: .move)
    }

    func performDrop(info: DropInfo) -> Bool {
        draggingPlayerID = nil
        return true
    }

    func dropExited(info: DropInfo) {}
}

#Preview("球队名单") {
    NavigationStack { TeamRosterView() }
        .environmentObject(GameStore())
}

#Preview("比赛设置") {
    NavigationStack { NewGameSetupView() }
        .environmentObject(GameStore())
}

#Preview("先发选择") {
    let store = GameStore()
    NavigationStack {
        LineupSelectionView(opponent: store.opponentTeams[0], isHome: false, innings: 6)
    }
    .environmentObject(store)
}

struct BM11RulesControls: View {
    @Binding var rules: GameRules
    @FocusState private var editingDuration: Bool
    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 12) {
                Picker("比赛模式", selection: Binding(get: { rules.gameMode }, set: { mode in
                    rules.mode = mode
                    rules.fieldersCount = mode == .slowPitch ? 10 : 9
                    rules.initialBalls = mode == .slowPitch ? 1 : nil
                    rules.initialStrikes = mode == .slowPitch ? 1 : nil
                    rules.competitionFormat = mode == .slowPitch ? .timed : nil
                    rules.twoStrikeFoulPolicy = nil; rules.inningsLimit = nil
                    rules.timeLimitMinutes = nil
                    rules.rulesVersion = mode == .slowPitch ? 2 : nil
                    if mode != .standard {
                        rules.usesDesignatedHitter = false; rules.allowsTwoWayPlayer = false
                        rules.pitchLimit = nil; rules.pitchWarningRemaining = nil; rules.pitcherInningsLimit = nil
                        rules.coachPitchLimit = rules.coachPitchLimit ?? 6
                    }
                })) {
                    ForEach(GameMode.allCases) { Text($0.title).tag($0) }
                }
                .accessibilityIdentifier("game-mode")
                if rules.isSlowPitch {
                    Picker("赛制", selection: Binding(get: { rules.competitionFormat ?? .timed }, set: { rules.competitionFormat = $0 })) {
                        ForEach(CompetitionFormat.allCases) { Text($0.title).tag($0) }
                    }
                    if rules.isTimeGame {
                        TextField("比赛时长（分钟，开赛前填写）", text: Binding(get: { rules.timeLimitMinutes.map(String.init) ?? "" }, set: { rules.timeLimitMinutes = Int($0) }))
                            .keyboardType(.numberPad).accessibilityIdentifier("slow-pitch-time-limit")
                            .focused($editingDuration)
                        Toggle("同时设置局数上限", isOn: Binding(get: { rules.inningsLimit != nil }, set: { rules.inningsLimit = $0 ? 7 : nil }))
                        if rules.inningsLimit != nil {
                            Stepper("局数上限 \(rules.inningsLimit ?? 7) 局", value: Binding(get: { rules.inningsLimit ?? 7 }, set: { rules.inningsLimit = $0 }), in: 1...99)
                        }
                        Text("到时提示，由记录员依裁判决定继续或确认结束，不截断打席。")
                            .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                    } else {
                        Stepper("规定局数 \(rules.scheduledInnings) 局", value: $rules.scheduledInnings, in: 1...99)
                    }
                    Stepper("初始好球 \(rules.startingStrikes)", value: Binding(get: { rules.startingStrikes }, set: { rules.initialStrikes = $0 }), in: 0...2)
                    Stepper("初始坏球 \(rules.startingBalls)", value: Binding(get: { rules.startingBalls }, set: { rules.initialBalls = $0 }), in: 0...3)
                    Picker("两好后界外", selection: $rules.twoStrikeFoulPolicy) {
                        Text("开赛前请选择").tag(Optional<TwoStrikeFoulPolicy>.none)
                        ForEach(TwoStrikeFoulPolicy.allCases) { Text($0.title).tag(Optional($0)) }
                    }.accessibilityIdentifier("slow-pitch-foul-policy")
                    Text("10 人守备，打序可多于 10 人；预设球数不计实际投球。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                if rules.gameMode == .coachPitch {
                    Stepper("每打席最多 \(rules.coachPitchLimit ?? 6) 球", value: Binding(get: { rules.coachPitchLimit ?? 6 }, set: { rules.coachPitchLimit = $0 }), in: 1...20)
                    Text("末球界外或球数用尽出局；触身继续并计球，不四坏保送。P 位球员只记录打击与守备。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                Toggle("每半局得分上限", isOn: Binding(get: { rules.halfInningRunLimit != nil }, set: { rules.halfInningRunLimit = $0 ? 6 : nil }))
                    .accessibilityIdentifier("half-run-limit")
                if rules.halfInningRunLimit != nil {
                    Stepper("每半局最多 \(rules.halfInningRunLimit ?? 6) 分", value: Binding(get: { rules.halfInningRunLimit ?? 6 }, set: { rules.halfInningRunLimit = $0 }), in: 1...99)
                    Text("超额分不计；达限后确认换边，适用于最后一局和延长局。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
            }
        }
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("完成") { editingDuration = false }
                    .accessibilityIdentifier("dismiss-rule-keyboard")
            }
        }
    }
}

/// A DH occupies a batting slot. The pitcher above the order shares only its
/// defensive assignment, never its place in the rotation.
private struct StartingDHRows: View {
    let team: Team
    @Binding var assignments: [LineupAssignment]
    @State private var dragging: UUID?
    @State private var proposed: [LineupAssignment]?

    private var lineup: StartingLineup { StartingLineup(slots: assignments) }
    private var bench: [Player] {
        let occupied = lineup.selected
        return team.sortedPlayers.filter { !occupied.contains($0.id) }
    }
    private func player(_ id: UUID?) -> Player? { team.players.first { $0.id == id } }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Menu {
                ForEach(team.sortedPlayers.filter { $0.id != lineup.pitcherID }) { candidate in
                    Button(candidate.lineupSelectionText) {
                        propose(lineup.selectingPitcher(candidate.id), selecting: candidate.id)
                    }
                }
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("先发投手 P · 不打击").font(.caption.bold()).foregroundStyle(BMTheme.green)
                        Text(player(lineup.pitcherID)?.lineupSelectionText ?? "请重新指定投手")
                            .font(.subheadline.bold()).foregroundStyle(BMTheme.navy)
                    }
                    Spacer()
                    Label("换投手", systemImage: "chevron.down").font(.footnote.bold())
                }
                .padding(12).background(BMTheme.surface, in: RoundedRectangle(cornerRadius: 13))
            }
            .accessibilityLabel("先发投手 P · 不打击，" + (player(lineup.pitcherID)?.lineupSelectionText ?? "请重新指定投手") + "，换投手")
            .accessibilityIdentifier("starting-pitcher-\(team.id)")
            HStack {
                Menu(player(lineup.hitterID) == nil ? "选择 DH" : "换 DH") { hitterChoices }
                    .accessibilityIdentifier("starting-dh-\(team.id)")
                Spacer()
                if let dh = lineup.hitterID, player(dh) != nil, player(lineup.pitcherID) != nil {
                    Button("投手和 DH 互换") { proposed = lineup.selectingPitcher(dh) }
                        .accessibilityIdentifier("swap-p-dh-\(team.id)")
                }
            }
            .font(.subheadline.weight(.semibold)).padding(.horizontal, 8)
            ForEach(Array(assignments.enumerated()), id: \.element.playerID) { index, slot in
                battingRow(slot, index: index)
            }
        }
        .tint(BMTheme.green)
        .alert("确认调整先发？", isPresented: Binding(get: { proposed != nil }, set: { if !$0 { proposed = nil } }),
               presenting: proposed) { change in
            Button("确认") { assignments = change; proposed = nil }
            Button("取消", role: .cancel) { proposed = nil }
        } message: { change in
            Text(preview(change))
        }
    }

    private func propose(_ change: [LineupAssignment]?, selecting id: UUID) {
        guard let change else { return }
        if lineup.selected.contains(id) { proposed = change }
        else { assignments = change }
    }

    private func preview(_ change: [LineupAssignment]) -> String {
        let result = StartingLineup(slots: change)
        var lines = [result.summary(for: team) ?? "投手 " + (player(result.pitcherID)?.compactName ?? "待确认")]
        for (index, slot) in change.enumerated() where slot.position != .pitcher && slot != assignments[index] {
            let name = player(slot.playerID)?.compactName ?? "待确认"
            lines.append("第 \(index + 1) 棒 · \(name) 接替\(slot.position?.fullName ?? "原守位")")
        }
        return lines.joined(separator: "\n")
    }

    @ViewBuilder private var hitterChoices: some View {
        ForEach(bench) { candidate in
            Button(candidate.lineupSelectionText) { propose(lineup.selectingDH(candidate.id), selecting: candidate.id) }
        }
        ForEach(assignments.filter { $0.position != .pitcher }) { slot in
            if let candidate = player(slot.playerID) {
                appoint(candidate, title: candidate.lineupSelectionText, atOwnSlot: false, position: slot.position)
            }
        }
        if player(lineup.hitterID) != nil, let p = player(lineup.pitcherID) {
            Button("\(p.lineupSelectionText) · 与 DH 互换") { proposed = lineup.selectingDH(p.id) }
        }
    }

    @ViewBuilder private func appoint(_ candidate: Player, title: String, atOwnSlot: Bool, position: FieldPosition?) -> some View {
        if player(lineup.hitterID) == nil {
            Menu(title) {
                ForEach(bench) { replacement in
                    Button("\(replacement.lineupSelectionText) 接替\(position?.fullName ?? "原守位")") {
                        proposed = lineup.selectingDH(candidate.id, atOwnSlot: atOwnSlot, replacement: replacement.id)
                    }
                }
            }
        } else {
            Button(title) { proposed = lineup.selectingDH(candidate.id, atOwnSlot: atOwnSlot) }
        }
    }

    private func battingRow(_ slot: LineupAssignment, index: Int) -> some View {
        let isDH = slot.position == .pitcher
        let batter = player(isDH ? slot.designatedHitterID : slot.playerID)
        return HStack(spacing: 8) {
            Text("\(index + 1)").font(.system(size: 14, weight: .black, design: .rounded))
                .foregroundStyle(.white).frame(width: 29, height: 29).background(BMTheme.green, in: Circle())
            Menu {
                if isDH {
                    hitterChoices
                } else {
                    ForEach(bench) { replacement in
                        Button(replacement.lineupSelectionText) { assignments[index].playerID = replacement.id }
                    }
                }
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(batter?.name ?? (isDH ? "请选择 DH" : "请重新指定"))
                        .font(.subheadline.bold()).foregroundStyle(batter == nil ? BMTheme.orange : BMTheme.navy)
                    Text(batter?.numbersText ?? "点击选人").font(.caption).foregroundStyle(BMTheme.secondaryText)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }.accessibilityIdentifier("starting-batter-\(team.id)-\(index)")
            Menu {
                if isDH {
                    hitterChoices
                } else {
                    if let batter { appoint(batter, title: "指定打击 DH", atOwnSlot: true, position: slot.position) }
                    ForEach(FieldPosition.allCases.filter { $0 != .pitcher && $0 != .free }) { position in
                        Button(position.fullName) {
                            var next = assignments
                            if let other = next.firstIndex(where: { $0.position == position }) {
                                next[other].position = slot.position
                            }
                            next[index].position = position
                            if next != assignments { proposed = next }
                        }
                    }
                }
            } label: {
                Text(isDH ? "DH" : (slot.position?.shortName ?? "守位"))
                    .font(.caption.bold()).padding(.horizontal, 8).padding(.vertical, 6)
                    .background(BMTheme.greenSoft, in: Capsule())
            }
            .accessibilityIdentifier("starting-role-\(team.id)-\(index)")
            ForEach([-1, 1], id: \.self) { offset in
                Button {
                    assignments.swapAt(index, index + offset)
                    for i in assignments.indices { assignments[i].battingOrder = i + 1 }
                } label: {
                    Image(systemName: offset < 0 ? "chevron.up" : "chevron.down").frame(width: 26, height: 36)
                }
                .accessibilityLabel(offset < 0 ? "棒次前移" : "棒次后移")
                .disabled(!assignments.indices.contains(index + offset))
            }
        }
        .buttonStyle(.borderless)
        .padding(12).background(BMTheme.surface, in: RoundedRectangle(cornerRadius: 13))
        .onDrag {
            dragging = slot.playerID
            return NSItemProvider(object: slot.playerID.uuidString as NSString)
        }
        .onDrop(of: [UTType.text], delegate: LineupDropDelegate(
            targetID: slot.playerID, assignments: $assignments, draggingPlayerID: $dragging))
    }
}
