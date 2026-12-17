import SwiftUI
import UniformTypeIdentifiers

extension UTType {
    static let baseballBackup = UTType(exportedAs: "com.jasonchen.baseballmaster.backup", conformingTo: .data)
}

struct BackupManagementView: View {
    @EnvironmentObject private var store: GameStore
    @State private var importing = false
    @State private var merging = false
    @State private var reading = false
    @State private var preview: BackupMergePreview?
    @State private var addedCount: Int?
    @State private var showAdded = false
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
                    Text("预览并选择要新增的比赛，保留本机原有资料。Android 备份目前仅支持本地未排阵赛程。")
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
                        Text("选择恢复会替换本机全部数据。只想添加比赛，请选择合并导入。合并前会另外保留一份完整备份。备份未加密，请妥善保管。")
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
        .fileImporter(isPresented: $importing, allowedContentTypes: [.baseballBackup, .json, .data]) { result in
            perform { readFile(try result.get()) }
        }
        .disabled(reading)
        .overlay { if reading { ProgressView("正在校验备份…").padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14)) } }
        .sheet(item: $preview, onDismiss: { showAdded = addedCount != nil }) { value in
            BackupMergeSheet(preview: value) { selection in
                try store.mergeBackup(value, selecting: selection)
                addedCount = selection.count
            }
        }
        .alert("合并完成", isPresented: $showAdded) {
            Button("完成", role: .cancel) { addedCount = nil }
        } message: { Text("新增 \(addedCount ?? 0) 场比赛。已保留本机原有资料和合并前备份。") }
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
        reading = true
        pendingBackup = nil
        Task { @MainActor in
            defer { reading = false }
            do {
                let selection = try await Task.detached(priority: .userInitiated) { [merge = merging] in
                    try ImportSelection.read(url, merging: merge)
                }.value
                switch selection {
                case .merge(let source): preview = try store.previewMerge(source)
                case .restore(let backup): pendingBackup = backup; confirmRestore = true
                }
            } catch { self.error = error.localizedDescription }
        }
    }

    private enum ImportSelection {
        case merge(BackupMergeSource)
        case restore(LocalBackup)

        static func read(_ url: URL, merging: Bool) throws -> Self {
            let bytes = try LocalBackup.readContents(url)
            struct Header: Decodable { let format: String }
            if merging || url.pathExtension.lowercased() == "bmandroid" ||
                (try? JSONDecoder().decode(Header.self, from: bytes).format) == AndroidBackupReader.format {
                return try .merge(BackupMergeSource.decode(bytes))
            }
            let backup = try JSONDecoder().decode(LocalBackup.self, from: bytes)
            _ = try backup.snapshot()
            return .restore(backup)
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

private struct BackupMergeSheet: View {
    @Environment(\.dismiss) private var dismiss
    let preview: BackupMergePreview
    let commit: (Set<UUID>) throws -> Void
    @State private var selected: Set<UUID>
    @State private var error: String?

    init(preview: BackupMergePreview, commit: @escaping (Set<UUID>) throws -> Void) {
        self.preview = preview
        self.commit = commit
        _selected = State(initialValue: preview.additions)
    }

    var body: some View {
        NavigationStack {
            List {
                Section(preview.source.name) {
                    if let date = preview.source.createdAt {
                        Text(date.formatted(date: .abbreviated, time: .shortened))
                    } else {
                        Text("文件未记录备份时间")
                    }
                    Text("\(preview.source.teamCount) 支球队 · \(preview.source.playerCount) 名球员 · \(preview.source.seasonCount) 个赛季")
                    Text("共 \(preview.rows.count) 场 · 进行中 \(preview.source.ongoingCount) 场")
                }
                Section {
                    ForEach(preview.rows) { row in
                        VStack(alignment: .leading, spacing: 5) {
                            if let id = row.selectableID {
                                Toggle(row.title, isOn: Binding(get: { selected.contains(id) }, set: { include in
                                    if include { selected.insert(id) } else { selected.remove(id) }
                                })).accessibilityIdentifier("merge-game-\(row.id)")
                            } else {
                                Text(row.title)
                            }
                            Text(row.detail).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                            Text("\(row.status.rawValue) · \(row.reason)").font(.footnote)
                        }
                    }
                } header: {
                    Text("按场选择")
                } footer: {
                    Text("仅新增所选比赛及关联名单和赛季。独立个人记录、球队档案和设备授权不导入。本机已有比赛不会被覆盖。")
                }
            }
            .navigationTitle("合并预览")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("新增 \(selected.count) 场") {
                        do { try commit(selected); dismiss() }
                        catch { self.error = error.localizedDescription }
                    }.disabled(selected.isEmpty).accessibilityIdentifier("confirm-merge-backup")
                }
            }
            .alert("未合并", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
                Button("关闭预览") { dismiss() }
            } message: { Text(error ?? "") }
        }
    }
}
