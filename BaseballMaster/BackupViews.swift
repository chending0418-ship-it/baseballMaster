import SwiftUI
import UniformTypeIdentifiers

extension UTType {
    static let baseballAndroidBackup = UTType(importedAs: "com.jasonchen.baseballmaster.android-backup", conformingTo: .data)
    static let baseballBackup = UTType(exportedAs: "com.jasonchen.baseballmaster.backup", conformingTo: .data)
}

struct BackupManagementView: View {
    @EnvironmentObject private var store: GameStore
    @State private var importing = false
    @State private var merging = false
    @State private var reading = false
    @State private var mergeRequest: BackupMergeRequest?
    @State private var pendingBackup: LocalBackup?
    @State private var confirmRestore = false
    @State private var shareFile: ExportedReportFile?
    @State private var error: String?
    @State private var restored = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Label(store.requiresDataRecovery ? "原数据已保护" : "本地备份与恢复", systemImage: "externaldrive.badge.checkmark")
                    .font(.title2.bold())
                Text(store.requiresDataRecovery
                     ? "数据库无法完整读取。为避免覆盖原记录，已暂停记分和编辑；请选择完整备份恢复。恢复时会保留原数据库文件。"
                     : "备份包含球队、名单、年度比赛档案及逐球记录。你可以存入“文件”或通过系统分享转移到另一台设备。")
                    .foregroundStyle(BMTheme.secondaryText)
                if !store.requiresDataRecovery {
                    Button {
                        perform { shareFile = ExportedReportFile(url: try store.exportBackup()) }
                    } label: { Label("导出完整备份", systemImage: "square.and.arrow.up") }
                        .buttonStyle(PrimaryButtonStyle())
                        .accessibilityIdentifier("export-local-backup")
                    Button {
                        merging = true
                        importing = true
                    } label: { Label("合并导入", systemImage: "plus.rectangle.on.folder") }
                        .buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("merge-local-backup")
                    Text("可选用 iPhone、iPad 或 Android 备份。逐场核对后再新增比赛、接续另一台设备的进度，或导入个人记录。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                if store.requiresDataRecovery {
                    Button { perform { shareFile = ExportedReportFile(url: try store.exportOriginalData()) } }
                        label: { Label("导出原始资料供恢复", systemImage: "externaldrive") }
                        .buttonStyle(SecondaryButtonStyle())
                    Text("原始资料包含受保护的数据库文件；导出不会替换当前资料。可在排除存储问题后重新启动 App 重试。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                ForEach(store.upgradeBackupURLs, id: \.path) { url in
                    Button("查看升级保留备份") {
                        perform { pendingBackup = try LocalBackup.read(url); confirmRestore = true }
                    }.buttonStyle(SecondaryButtonStyle())
                    Button("导出这份升级保留备份") { shareFile = ExportedReportFile(url: url) }
                        .buttonStyle(SecondaryButtonStyle())
                }
                if !store.mergeBackupURLs.isEmpty {
                    DisclosureGroup("合并前的完整备份") {
                        ForEach(store.mergeBackupURLs, id: \.path) { url in
                            Button {
                                perform { pendingBackup = try LocalBackup.read(url); confirmRestore = true }
                            } label: {
                                let date = try? url.resourceValues(forKeys: [.creationDateKey]).creationDate
                                Label(date?.formatted(date: .abbreviated, time: .standard) ?? "查看合并前备份",
                                      systemImage: "clock.arrow.circlepath")
                            }
                        }
                    }
                }
                Button { merging = false; importing = true } label: { Label("选择备份文件恢复", systemImage: "square.and.arrow.down") }
                    .buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("import-local-backup")
                NavigationLink("球队完整档案") { TeamArchiveLibraryView() }.buttonStyle(SecondaryButtonStyle())
                if let url = store.automaticBackupURLs.first {
                    Button {
                        perform { pendingBackup = try LocalBackup.read(url); confirmRestore = true }
                    } label: { Label("使用最近自动备份恢复", systemImage: "clock.arrow.circlepath") }
                        .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                        .accessibilityIdentifier("restore-automatic-backup")
                }
                BMCard {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("备份说明").font(.headline)
                        Text("启动和退到后台时自动保留最近 3 份完整备份；升级保留备份独立保存，不参与轮换。自动备份仍在 App 内，卸载 App 会一并删除。请定期导出到 App 之外保存。")
                        Text("只有 iPhone 或 iPad 的完整备份可用于恢复。恢复会替换本机全部数据。合并导入前会另外保留一份完整备份。备份未加密，请妥善保管。")
                    }.font(.subheadline).fixedSize(horizontal: false, vertical: true)
                }
                if let pendingBackup, let snapshot = try? pendingBackup.snapshot() {
                    Text("备份时间：\(ReportPDFCanvas.dateText(pendingBackup.createdAt, includesTime: true))\n\(snapshot.teams.count) 支本队 · \(snapshot.opponentTeams.count) 支对手 · \(snapshot.games.count) 场比赛")
                        .font(.subheadline)
                        .accessibilityIdentifier("backup-import-summary")
                }
            }.padding(BMTheme.horizontalPadding)
        }
        .bmScreenBackground()
        .navigationTitle("备份与恢复")
        .navigationBarTitleDisplayMode(.inline)
        .fileImporter(isPresented: $importing, allowedContentTypes: [.baseballBackup, .baseballAndroidBackup, .json, .data]) { result in
            if case .failure(let error) = result, (error as? CocoaError)?.code == .userCancelled { return }
            perform { readFile(try result.get()) }
        }
        .disabled(reading)
        .overlay { if reading { ProgressView("正在校验备份…").padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14)) } }
        .sheet(item: $mergeRequest) { BackupMergeSheet(request: $0) }
        .alert("替换本机全部数据？", isPresented: $confirmRestore) {
            Button("取消", role: .cancel) {}
            Button("确认恢复", role: .destructive) {
                perform {
                    guard let pendingBackup else { return }
                    try store.restoreBackup(pendingBackup)
                    self.pendingBackup = nil
                    restored = true
                }
            }
        } message: {
            if let pendingBackup, let snapshot = try? pendingBackup.snapshot() {
                Text("将恢复 \(ReportPDFCanvas.dateText(pendingBackup.createdAt, includesTime: true)) 的备份：\(snapshot.teams.count) 支本队、\(snapshot.games.count) 场比赛。当前数据库会另行保留，恢复后不能通过记分撤销返回。")
            }
        }
        .alert("操作未完成", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("知道了", role: .cancel) {}
        } message: { Text(error ?? "") }
        .alert("数据已恢复", isPresented: $restored) { Button("完成", role: .cancel) {} }
        .sheet(item: $shareFile) { file in ActivityShareSheet(items: [file.url]) }
    }

    private func readFile(_ url: URL) {
        pendingBackup = nil
        if merging || url.pathExtension.lowercased() == "bmandroid" {
            mergeRequest = BackupMergeRequest(url: url)
            return
        }
        reading = true
        Task { @MainActor in
            defer { reading = false }
            do {
                let bytes = try await Task.detached(priority: .userInitiated) {
                    try LocalBackup.readContents(url)
                }.value
                struct Header: Decodable { let format: String }
                if (try? JSONDecoder().decode(Header.self, from: bytes).format) == AndroidBackupReader.format {
                    mergeRequest = BackupMergeRequest(url: url)
                    return
                }
                let backup = try JSONDecoder().decode(LocalBackup.self, from: bytes)
                _ = try backup.snapshot()
                pendingBackup = backup
                confirmRestore = true
            } catch { self.error = error.localizedDescription }
        }
    }

    private func perform(_ operation: () throws -> Void) {
        do { try operation() } catch { self.error = error.localizedDescription }
    }
}

struct TeamArchiveExportView: View {
    let teamID: UUID
    @ObservedObject var directory: TeamSharingStore
    @State private var busy = false
    @State private var share: ExportedReportFile?
    @State private var error: String?
    var body: some View {
        List {
            Text("导出全队名单、比赛、规则和球员对应关系，也保留回收站中的记录与删除标记。尚未同步到球队的记录请另外保存。")
            Text("文件不含设备授权、恢复码和观看链接。它可以在「我的 → 备份与恢复 → 球队完整档案」校验并导入为本机只读档案。档案未加密，请妥善保管。")
            Button(busy ? "正在导出并校验…" : "导出完整档案") { Task {
                busy = true; error = nil; defer { busy = false }
                do {
                    guard let client = directory.service as? TeamServiceClient else { throw LocalDataError.invalid("请连接球队服务后导出。") }
                    share = ExportedReportFile(url: try await client.exportTeamArchive(teamID: teamID))
                } catch { self.error = error.localizedDescription }
            } }.disabled(busy).accessibilityIdentifier("export-team-archive")
            if busy { ProgressView("逐场读取球队记录；资料有变化时会提示重新导出。") }
            if let error { Text(error).foregroundStyle(BMTheme.orange) }
        }.navigationTitle("球队完整档案").navigationBarTitleDisplayMode(.inline)
            .sheet(item: $share) { ActivityShareSheet(items: [$0.url]) }
    }
}

struct TeamArchiveLibraryView: View {
    private struct Item: Identifiable { let url: URL; let name: String; let count: Int; var id: URL { url } }
    @State private var items: [Item] = []
    @State private var importing = false
    @State private var pending: URL?
    @State private var summary: String?
    @State private var error: String?
    var body: some View {
        List {
            Text("保存共享球队导出的完整档案，离线查看比赛和名单。导入不会替换当前球队，也不会让你重新加入球队或恢复管理、观看权限。")
            Button("选择球队档案文件") { importing = true }.accessibilityIdentifier("import-team-archive")
            if let error { Text(error).foregroundStyle(BMTheme.orange) }
            ForEach(items) { item in NavigationLink { TeamArchiveReaderView(url: item.url) } label: {
                VStack(alignment: .leading) { Text(item.name); Text("\(item.count) 场比赛 · 本机只读档案").font(.caption).foregroundStyle(BMTheme.secondaryText) }
            } }
        }.navigationTitle("球队完整档案").navigationBarTitleDisplayMode(.inline).task { reload() }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.data, .json]) { result in
                do { let url = try result.get(); let archive = try PortableTeamArchive.validate(url); pending = url; summary = "\(archive.manifest.profile.name) · \(archive.records.filter { !$0.deleted }.count) 场有效比赛。导入后保留为本机只读档案。" }
                catch { self.error = error.localizedDescription }
            }
            .alert("档案校验通过", isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } })) {
                Button("取消", role: .cancel) { pending = nil }
                Button("导入到本机") { do { if let pending { _ = try PortableTeamArchive.restore(pending) }; pending = nil; reload() } catch { self.error = error.localizedDescription } }
            } message: { Text(summary ?? "") }
    }
    private func reload() {
        do { items = try FileManager.default.contentsOfDirectory(at: PortableTeamArchive.library(), includingPropertiesForKeys: nil).filter { $0.pathExtension == "bmteam" }.map { url in
            let archive = try PortableTeamArchive.validate(url); return Item(url: url, name: archive.manifest.profile.name, count: archive.records.filter { !$0.deleted }.count)
        }; error = nil } catch { self.error = error.localizedDescription }
    }
}

struct TeamArchiveReaderView: View {
    let url: URL
    private struct Presentation: Identifiable { let id = UUID(); let store: GameStore; let analysisKey: GameAnalysisKey }
    @State private var archive: VerifiedTeamArchive?
    @State private var presentation: Presentation?
    @State private var error: String?
    var body: some View {
        List {
            if let archive {
                Section(archive.manifest.profile.name) {
                    Text("这份档案保存在本机，包含导出时的比分和名单。共享球队后续的修改不会更新这份文件。")
                    ShareLink("分享这份档案", item: url)
                }
                Section("球队名单") { ForEach(archive.manifest.profile.players) { player in
                    Text("\(player.numberText) \(player.name)" + (player.isArchived ? " · 已停用" : ""))
                } }
                Section("比赛记录") { ForEach(archive.records) { record in
                    if let game = record.payload {
                        Button { do {
                            let copy = GameStore(persistenceURL: nil); try copy.installSharedCopy(game); copy.openGame(id: game.id); copy.readOnlyPresentation = true
                            presentation = Presentation(store: copy, analysisKey: .shared(team: archive.manifest.profile.id, game: record.id))
                        } catch { self.error = error.localizedDescription } } label: {
                            VStack(alignment: .leading) { Text("\(game.state.awayTeam.name) vs \(game.state.homeTeam.name)"); Text(record.deleted ? "导出时已在回收站" : game.effectivePlayedAt.formatted(date: .abbreviated, time: .shortened)).font(.caption) }
                        }
                    } else { Text("已清除的比赛 · 仅保留删除标记").foregroundStyle(BMTheme.secondaryText) }
                } }
            }
            if let error { Text(error).foregroundStyle(BMTheme.orange) }
        }.navigationTitle("本机球队档案").navigationBarTitleDisplayMode(.inline)
            .task { do { archive = try PortableTeamArchive.validate(url) } catch { self.error = error.localizedDescription } }
            .sheet(item: $presentation) { item in NavigationStack { BoxScoreView(analysisKey: item.analysisKey).environmentObject(item.store).toolbar { Button("完成") { presentation = nil } } } }
    }
}

struct BackupMergeRequest: Identifiable {
    let id = UUID()
    let url: URL
    #if DEBUG
    var afterPreview: (() throws -> Void)?
    #endif

    func read() async throws -> (contents: Data, digest: String) {
        try await Task.detached(priority: .userInitiated) { [url] in
            let data = try LocalBackup.readContents(url)
            return (data, LocalBackup.digest(data))
        }.value
    }
}

private struct BackupMergeSelection {
    var additions = Set<UUID>()
    var updates = Set<UUID>()
    var distinct = Set<UUID>()
    var records = Set<UUID>()

    var count: Int { additions.count + distinct.count }
    var isEmpty: Bool { count == 0 && updates.isEmpty && records.isEmpty }
    var summary: String {
        var parts = ["新增 \(count) 场"]
        if !updates.isEmpty { parts.append("接续 \(updates.count) 场") }
        if !records.isEmpty { parts.append("个人记录 \(records.count) 条") }
        return parts.joined(separator: " · ")
    }
}

struct BackupMergeSheet: View {
    let request: BackupMergeRequest
    @EnvironmentObject private var store: GameStore
    @Environment(\.dismiss) private var dismiss
    @State private var preview: BackupMergePreview?
    @State private var digest: String?
    @State private var selection = BackupMergeSelection()
    @State private var comparing: BackupMergeRow?
    @State private var confirmUpdates = false
    @State private var confirmLeave: UUID?
    @State private var completed = false
    @State private var error: String?
    @State private var operation: Operation = .read

    private enum Operation: Equatable {
        case read, idle, merge, leave(UUID)
    }

    private var writing: Bool { operation != .idle && operation != .read }

    var body: some View {
        NavigationStack {
            Group {
                if let preview {
                    List {
                        summary(preview)
                        if !preview.identity.issues.isEmpty { identities(preview) }
                        games(preview)
                        if !preview.recordRows.isEmpty { records(preview) }
                    }
                    .safeAreaInset(edge: .bottom) { confirmation }
                    .navigationDestination(isPresented: Binding(
                        get: { comparing != nil }, set: { if !$0 { comparing = nil } }
                    )) {
                        if let row = comparing { comparison(row, in: preview) }
                    }
                    .disabled(writing || completed)
                } else if operation == .read {
                    ProgressView("正在校验备份…")
                } else {
                    Color.clear
                }
            }
            .navigationTitle("合并预览")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                        .disabled(writing || completed)
                        .accessibilityIdentifier("cancel-merge-backup")
                }
            }
        }
        .interactiveDismissDisabled(writing)
        .task(id: operation) { await perform(operation) }
        .alert("接续这 \(selection.updates.count) 场比赛？", isPresented: $confirmUpdates) {
            Button("取消", role: .cancel) {}
            Button("确认接续并合并") { operation = .merge }
        } message: {
            Text("这将把所选本机比赛更新到备份中的进度。会先保留一份完整备份，其他比赛保持原样。")
        }
        .alert("退出当前比赛？", isPresented: Binding(get: { confirmLeave != nil }, set: { if !$0 { confirmLeave = nil } }),
               presenting: confirmLeave) { id in
            Button("取消", role: .cancel) {}
            Button("退出并重新核对", role: .destructive) { operation = .leave(id) }
        } message: { _ in
            Text("退出会保留本机逐球记录，但会清空本次记分的撤销和重做。退出后仍需单独确认接续，取消合并不会重新进入比赛。")
        }
        .alert("未合并", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("关闭预览") { dismiss() }
        } message: { Text(error ?? "") }
        .alert("合并完成", isPresented: $completed) {
            Button("完成") { dismiss() }
        } message: { Text((onlyRelations ? "已合并赛会与关联" : selection.summary) + "。已保留合并前的完整备份。") }
    }

    private func summary(_ preview: BackupMergePreview) -> some View {
        let source = preview.source
        return Section {
            VStack(alignment: .leading, spacing: 6) {
                Text(request.url.lastPathComponent).font(.headline)
                Text(source.createdAt?.formatted(date: .abbreviated, time: .shortened) ?? "文件未记录备份时间")
                Text("\(source.teamCount) 支球队 · \(source.playerCount) 名球员 · \(source.seasonCount) 个赛季")
                Text("共 \(preview.rows.count) 场 · 进行中 \(source.ongoingCount) 场")
            }
            .font(.subheadline)
            .accessibilityIdentifier("merge-file-summary")
        } header: { Text(source.name) } footer: {
            Text("只预选确定新增的比赛。合并前会保存本机完整备份，设备授权和管理权限不会随文件转移。" + relations(preview).summary)
        }
    }

    private func identities(_ preview: BackupMergePreview) -> some View {
        Section {
            ForEach(preview.identity.issues) { issue in
                BackupIdentityMenu(issue: issue, choices: preview.choices) { candidateID, separate in
                    resolve(issue, as: candidateID, separate: separate, in: preview)
                }
            }
        } header: { Text("核对同名球队和球员") } footer: {
            Text("先核对球队，再核对球员。关联后保留本机名单。暂缓的资料和相关比赛不会导入。")
        }
    }

    private func games(_ preview: BackupMergePreview) -> some View {
        Section {
            if preview.rows.isEmpty { Text("没有比赛") }
            ForEach(preview.rows) { row in
                BackupMatchRow(row: row, selection: $selection) { id in
                    confirmLeave = id
                } compare: {
                    comparing = row
                }
            }
        } header: { Text("按场选择") } footer: {
            Text("仅导入所选比赛和关联资料。无法确认进度的比赛会保留本机版本，可稍后重新打开备份核对。")
        }
    }

    @ViewBuilder
    private func comparison(_ row: BackupMergeRow, in preview: BackupMergePreview) -> some View {
        let games = preview.identity.resolved.snapshot.games
        if let id = row.gameID, let incoming = games.first(where: { $0.id == id }) {
            BackupMatchComparison(incoming: incoming,
                                  otherIncoming: games.filter { row.incomingIDs.contains($0.id) },
                                  local: store.games.filter { row.localIDs.contains($0.id) })
        }
    }

    private func records(_ preview: BackupMergePreview) -> some View {
        Section {
            ForEach(preview.recordRows) { row in
                VStack(alignment: .leading, spacing: 5) {
                    if let id = row.selectableID {
                        Toggle(row.title, isOn: $selection.records.contains(id))
                            .accessibilityIdentifier("merge-record-\(row.id)")
                    } else {
                        Text(row.title)
                    }
                    BackupMergeDetail(row: row)
                }
            }
        } header: { Text("独立个人记录") } footer: {
            Text("仅选择需要补录的个人记录。比赛产生的统计会按导入后的比赛重新计算。")
        }
    }

    private func relations(_ preview: BackupMergePreview) -> SeasonMergePlan {
        preview.seasonPlan(for: selection.additions.union(selection.distinct).union(selection.updates))
    }

    private var onlyRelations: Bool {
        selection.isEmpty && preview.map { relations($0).changed } == true
    }

    private var confirmation: some View {
        Button {
            if selection.updates.isEmpty { operation = .merge }
            else { confirmUpdates = true }
        } label: {
            Text(writing ? "正在校验…" : onlyRelations ? "确认合并赛会与关联" : "确认合并 · \(selection.summary)")
        }
        .buttonStyle(PrimaryButtonStyle())
        .disabled(selection.isEmpty && !onlyRelations)
        .opacity(selection.isEmpty && !onlyRelations ? 0.5 : 1)
        .accessibilityIdentifier("confirm-merge-backup")
        .padding(.horizontal, BMTheme.horizontalPadding)
        .padding(.vertical, 8)
        .background(.regularMaterial)
    }

    private func resolve(_ issue: BackupIdentityIssue, as candidate: UUID?, separate: Bool, in preview: BackupMergePreview) {
        var choices = preview.choices
        choices.links[issue.id] = candidate
        if separate { choices.separate.insert(issue.id) }
        else { choices.separate.remove(issue.id) }
        guard choices != preview.choices else { return }
        if issue.isTeam {
            for player in preview.identity.issues where !player.isTeam && player.teamID == issue.id {
                choices.links[player.id] = nil
                choices.separate.remove(player.id)
            }
        }
        do { try refresh(from: preview, choices: choices) }
        catch { self.error = error.localizedDescription }
    }

    private func refresh(from previous: BackupMergePreview, choices: BackupIdentityChoices) throws {
        let updated = try store.previewMerge(previous.source, choices: choices)
        let excluded = previous.additions.subtracting(selection.additions)
        selection.additions = updated.additions.subtracting(excluded)
        selection.records.formIntersection(updated.recordAdditions)
        // A different roster can change which existing game is being compared.
        selection.updates.removeAll()
        selection.distinct.removeAll()
        preview = updated
    }

    @MainActor
    private func perform(_ action: Operation) async {
        guard action != .idle else { return }
        defer { if !Task.isCancelled { operation = .idle } }
        do {
            guard !store.requiresDataRecovery else {
                throw LocalDataError.invalid("请先在“备份与恢复”中使用 iPhone 或 iPad 完整备份恢复本机资料。")
            }
            let file = try await request.read()
            try Task.checkCancellation()
            if action == .read {
                let loaded = try store.previewMerge(BackupMergeSource.decode(file.contents))
                digest = file.digest
                selection.additions = loaded.additions
                preview = loaded
                #if DEBUG
                try request.afterPreview?()
                #endif
                return
            }
            guard let preview, digest == file.digest else {
                throw LocalDataError.invalid("预览后备份文件已更改，请重新打开核对。")
            }
            switch action {
            case .leave(let id):
                try store.leaveActiveGameBeforeMerge(preview, gameID: id)
                try refresh(from: preview, choices: preview.choices)
            case .merge:
                try store.mergeBackup(preview, selecting: selection.additions, continuing: selection.updates,
                                      distinct: selection.distinct, records: selection.records)
                completed = true
            default: break
            }
        } catch {
            if !Task.isCancelled { self.error = error.localizedDescription }
        }
    }
}

private extension Binding where Value == Set<UUID> {
    func contains(_ id: UUID) -> Binding<Bool> {
        Binding<Bool>(get: { wrappedValue.contains(id) }, set: { on in
            if on { wrappedValue.insert(id) }
            else { wrappedValue.remove(id) }
        })
    }
}

private struct BackupIdentityMenu: View {
    let issue: BackupIdentityIssue
    let choices: BackupIdentityChoices
    let select: (UUID?, Bool) -> Void

    private var decision: String {
        if choices.separate.contains(issue.id) { return "新建独立资料" }
        if let candidate = issue.candidates.first(where: { $0.id == choices.links[issue.id] }) {
            return "已关联 · \(candidate.title) · \(candidate.detail)"
        }
        return "暂缓导入"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Label(issue.title, systemImage: issue.isTeam ? "person.3" : "person")
                .font(.headline)
            Text(issue.detail).font(.footnote).foregroundStyle(BMTheme.secondaryText)
            Menu {
                ForEach(issue.candidates) { candidate in
                    Button { select(candidate.id, false) } label: {
                        Text("关联到 \(candidate.title)")
                        Text(candidate.detail)
                    }
                    .disabled(choices.links.contains { $0.key != issue.id && $0.value == candidate.id })
                    .accessibilityIdentifier("merge-link-\(candidate.id)")
                }
                Button("新建独立资料") { select(nil, true) }
                Button("暂缓导入") { select(nil, false) }
            } label: {
                Label(decision, systemImage: "chevron.up.chevron.down")
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            }
            .accessibilityIdentifier(issue.isTeam ? "merge-team-\(issue.id)" : "merge-player-\(issue.id)")
        }
    }
}

private struct BackupMergeDetail: View {
    let row: BackupMergeRow

    var body: some View {
        Text(row.detail).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
        Text("\(row.status.rawValue) · \(row.reason)").font(.footnote)
    }
}

private struct BackupMatchRow: View {
    let row: BackupMergeRow
    @Binding var selection: BackupMergeSelection
    let leave: (UUID) -> Void
    let compare: () -> Void
    @State private var confirmDistinct = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let id = row.selectableID {
                Toggle(row.title, isOn: $selection.additions.contains(id))
                    .accessibilityIdentifier("merge-game-\(row.id)")
            } else {
                Text(row.title).font(.headline)
            }
            BackupMergeDetail(row: row)
            if let id = row.gameID {
                if !row.localIDs.isEmpty || !row.incomingIDs.isEmpty {
                    // A NavigationLink makes the whole list cell navigable, including the toggles.
                    Button(action: compare) {
                        Label("对比两份记录", systemImage: "doc.on.doc")
                            .frame(minHeight: 44)
                    }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("compare-merge-\(row.id)")
                }
                if row.canLeaveActive {
                    Button("退出当前比赛后再核对") { leave(id) }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("leave-merge-\(row.id)")
                } else if row.status == .continuation {
                    Toggle("接续备份中的进度", isOn: $selection.updates.contains(id))
                        .accessibilityIdentifier("continue-merge-\(row.id)")
                } else if row.status == .possibleDuplicate {
                    Toggle("确认为另一场，单独新增", isOn: Binding(get: { selection.distinct.contains(id) },
                        set: { include in
                            if include { confirmDistinct = true }
                            else { selection.distinct.remove(id) }
                        }))
                        .accessibilityIdentifier("distinct-merge-\(row.id)")
                        .alert("确定是两场不同的比赛？", isPresented: $confirmDistinct) {
                            Button("取消", role: .cancel) {}
                            Button("确认为另一场") { selection.distinct.insert(id) }
                        } message: {
                            Text("两场比赛分别导入后都会计入统计。如果同一场比赛由两台设备分别记录，请取消。")
                        }
                }
            }
        }
        .padding(.vertical, 4)
    }
}

private struct BackupMatchComparison: View {
    let incoming: StoredGame
    let otherIncoming: [StoredGame]
    let local: [StoredGame]

    var body: some View {
        List {
            game(incoming, title: "备份中的比赛")
            ForEach(local) { match in game(match, title: "本机比赛") }
            ForEach(otherIncoming) { match in game(match, title: "备份中的其他比赛") }
            if local.isEmpty && otherIncoming.isEmpty { Text("本机比赛已变化，请重新打开备份。") }
        }
        .navigationTitle("对比两份记录")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func game(_ game: StoredGame, title: String) -> some View {
        let state = game.state
        let operations = state.historyJournal?.operations ?? []
        let revisions = state.correctionRevisions ?? []
        return Section(title) {
            VStack(alignment: .leading, spacing: 5) {
                Text("\(state.awayTeam.name) \(state.awayScore) : \(state.homeScore) \(state.homeTeam.name)").font(.headline)
                Text(game.dateText)
                if let venue = game.scheduleVenue, !venue.isEmpty { Text(venue) }
                if game.status == .scheduled {
                    Text("未开赛")
                } else {
                    Text("第 \(state.inning) 局\(state.isTop ? "上" : "下") · \(game.status == .completed ? "已结束" : "进行中")")
                    Text("\(state.balls) 坏球 · \(state.strikes) 好球 · \(state.outs) 出局")
                }
            }
            .font(.subheadline)
            if !operations.isEmpty {
                DisclosureGroup("逐球操作 · \(operations.count) 次") {
                    ForEach(operations.reversed()) { op in
                        Text("\(op.location) · \(op.title)").font(.subheadline)
                    }
                }
            }
            if !state.playLog.isEmpty {
                DisclosureGroup("比赛记录 · \(state.playLog.count) 条") {
                    ForEach(state.playLog) { log in
                        Text("第 \(log.inning) 局\(log.isTop ? "上" : "下") · \(log.text)").font(.subheadline)
                    }
                }
            }
            if !revisions.isEmpty {
                DisclosureGroup("更正历史 · \(revisions.count) 次") {
                    ForEach(revisions.reversed()) { revision in
                        VStack(alignment: .leading) {
                            Text(revision.reason)
                            Text(revision.summary.joined(separator: "\n")).font(.footnote)
                        }
                    }
                }
            }
        }
    }
}

#if DEBUG
/// Exercises the real file reader and persistence path in an isolated, disposable store.
struct BackupMergeFixture: View {
    @EnvironmentObject private var store: GameStore
    @State private var request: BackupMergeRequest?
    @State private var error: String?
    @State private var started = false

    var body: some View {
        if let value = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix("--cross37-store=") }),
           let runID = UUID(uuidString: String(value.dropFirst("--cross37-store=".count))) {
            AndroidReturnFixture(runID: runID)
        } else {
            syntheticFixture
        }
    }

    private var syntheticFixture: some View {
        VStack {
            if let error { Text(error) }
            Text("比赛 \(store.games.count) · 个人记录 \(store.playerGameRecords.count) · 备份 \(store.mergeBackupURLs.count)")
                .accessibilityIdentifier("fixture-merge-counts")
            Text("好球 \(store.games.first?.state.strikes ?? 0)")
                .accessibilityIdentifier("fixture-merge-strikes")
            if let team = store.currentTeam, let player = team.players.first,
               let incoming = store.games.first?.state.homeTeam {
                Text(team.id == incoming.id && player.id == incoming.players.first?.id ? "沿用本机球队和球员" : "独立资料")
                    .accessibilityIdentifier("fixture-merge-identity")
            }
        }
        .task {
            guard !started else { return }
            started = true
            do { request = try fixture() }
            catch { self.error = error.localizedDescription }
        }
        .sheet(item: $request) { BackupMergeSheet(request: $0) }
    }

    private func fixture() throws -> BackupMergeRequest {
        guard let directory = store.backupDirectory, let own = store.currentTeam,
              let player = own.players.first, let opponent = store.opponentTeams.first else {
            throw LocalDataError.invalid("无法准备合成资料")
        }
        let arguments = ProcessInfo.processInfo.arguments
        let incoming: RosterSnapshot
        if arguments.contains("--merge-continue") {
            store.startNewGame(opponent: opponent, isHome: false, innings: 6, lineup: Array(own.players.prefix(9)))
            store.recordPitch(.ball)
            guard let id = store.activeGameID else { throw LocalDataError.invalid("无法创建合成比赛") }
            let remote = GameStore(persistenceURL: nil)
            remote.teams = store.teams
            remote.currentTeam = own
            remote.opponentTeams = store.opponentTeams
            remote.seasons = store.seasons
            remote.games = store.games
            remote.openGame(id: id)
            remote.recordPitch(.calledStrike)
            incoming = remote.makeRosterSnapshot()
        } else if arguments.contains("--merge-identity") {
            let other = Player(chineseName: player.chineseName, englishName: player.englishName, numbers: player.numbers)
            let team = Team(name: own.name, shortName: own.shortName, city: own.city, players: [other])
            let remote = GameStore(persistenceURL: nil)
            remote.teams = [team]
            remote.currentTeam = team
            remote.opponentTeams = [opponent]
            remote.scheduleGame(ourTeam: team, opponent: opponent, isHome: true, scheduledAt: Date())
            incoming = remote.makeRosterSnapshot()
        } else {
            let date = Date(timeIntervalSince1970: 1_800_000_000)
            let id = store.scheduleGame(ourTeam: own, opponent: opponent, isHome: true, scheduledAt: date, venue: "一号球场")
            guard let local = store.games.first(where: { $0.id == id }) else { throw LocalDataError.invalid("无法安排合成比赛") }
            var next = local
            next.id = UUID()
            next.scheduleVenue = "二号球场"
            let distinct = arguments.contains("--merge-distinct")
            if !distinct { next.scheduledAt = date.addingTimeInterval(86_400) }
            let record = PlayerGameRecord(playerID: player.id, seasonID: local.seasonID, date: date,
                                          opponent: opponent.name, result: "胜", batting: BattingLine())
            incoming = RosterSnapshot(teams: [own], opponentTeams: [opponent], currentTeamID: own.id,
                                      seasons: store.seasons, playerGameRecords: distinct ? [] : [record],
                                      games: distinct ? [next] : [next, local])
        }
        let url = directory.appendingPathComponent("合成比赛.bmbackup")
        try LocalBackup(snapshot: incoming).write(to: url)
        var file = BackupMergeRequest(url: url)
        if arguments.contains("--merge-stale-file") {
            file.afterPreview = { try Data().write(to: url, options: .atomic) }
        }
        return file
    }
}

/// Optional simulator-only exercise with two synthetic files copied into the sandbox.
/// Each run has its own database, retained across the test's process restarts.
private struct AndroidReturnFixture: View {
    @StateObject private var store: GameStore
    @State private var request: BackupMergeRequest?
    private let first: URL
    private let returned: URL

    init(runID: UUID) {
        let root = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Cross37")
        first = root.appendingPathComponent("ios-resumed.bmbackup")
        returned = root.appendingPathComponent("whole.bmandroid")
        let db = FileManager.default.temporaryDirectory.appendingPathComponent(runID.uuidString)
            .appendingPathComponent("BaseballMaster.sqlite")
        _store = StateObject(wrappedValue: GameStore(persistenceURL: db))
    }

    var body: some View {
        VStack {
            Text("比赛 \(store.games.count) · 个人记录 \(store.playerGameRecords.count) · 备份 \(store.mergeBackupURLs.count)")
                .accessibilityIdentifier("fixture-merge-counts")
            if ProcessInfo.processInfo.arguments.contains("--cross37-reopen") {
                if let game = store.activeStoredGame {
                    let state = game.state
                    Text("\(state.awayScore)∶\(state.homeScore) · \(state.balls) 坏 \(state.strikes) 好 · 三垒\(state.baseRunners[.third] == nil ? "空" : "有人") · \(state.historyJournal?.operations.count ?? 0) 次操作 · \(state.correctionRevisions?.count ?? 0) 次改判")
                        .font(.caption)
                        .accessibilityIdentifier("fixture-return-state")
                    NavigationStack { ScorekeepingView() }.environmentObject(store)
                }
            } else if FileManager.default.fileExists(atPath: first.path),
                      FileManager.default.fileExists(atPath: returned.path) {
                Button("选择 iPad 原件") { request = BackupMergeRequest(url: first) }
                Button("选择 Android 整机备份") { request = BackupMergeRequest(url: returned) }
            } else {
                Text("请先提供两端合成备份").accessibilityIdentifier("fixture-return-missing")
            }
        }
        .sheet(item: $request) { BackupMergeSheet(request: $0).environmentObject(store) }
    }
}
#endif
