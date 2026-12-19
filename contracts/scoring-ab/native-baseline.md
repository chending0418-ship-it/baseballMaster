# 共用记分 A 阶段 · 原生计算与冻结样本基线

2026-12-19 · A03 计算入口、A05 字段对应、A06 样本核验、A07 差异判定

两端原生基线均为 `8285ef38ed`，包含 iOS 3.3.0 和 Android 1.0.0 的需求计划。以下对照保留当时的行为，方便确认差异来源。B 阶段只试算[四场统计和 C02](pilot.json)，不从其他原生能力推断 KMP 已支持整场、备份或直播。

## 复核材料

在记录大师仓库根目录执行以下命令，只读取现有合成材料，不启动 App、引擎和服务。第二条命令需要本机保留的 Android Build 38 联调目录。其他机器请传入该目录的实际位置。

```sh
python3 scripts/validation/verify-scoring-baseline.py
python3 scripts/validation/verify-scoring-baseline.py --build38 ../baseball-scorekeeper-android/output/validation/android/0.9.0/build38
```

[核验脚本](../../scripts/validation/verify-scoring-baseline.py)将索引按相对路径排序，用 SHA-256 固定七份原始 manifest、scope、赛季和球队样例、双向备份清单及同球案例。再逐项查摘要、模式、起点、动作和期望状态。两种命令均已在本机通过。显式指定缺失的联调目录会失败。未提供参数时单列外部材料未核对。

| [冻结样例](../fixtures/android-parity/README.md) | 初态数 | 动作数 | 可对照状态 | 覆盖与限度 |
| --- | ---: | ---: | ---: | --- |
| [scoring](../fixtures/android-parity/scoring/manifest.json) | 30 | 149 | 179 | 三种模式的局面、打投守、有效跑者责任 |
| [history](../fixtures/android-parity/history/manifest.json) | 6 | 24 | 30 | 暂停、补换投与撤回、代跑再上场、守位、人工责任、阵容映射。部分步骤另有时钟、更正和缺失标记 |
| [remaining](../fixtures/android-parity/remaining/manifest.json) | 5 | 28 | 33 | 突破僵局、延长赛、双换人、待核、人工局面 |
| [catalog](../fixtures/android-parity/catalog/manifest.json) | 68 | 288 | 356 | 三种模式跑垒、17 类判罚、慢垒扩展棒次 |
| **上述四组小计** | **109** | **489** | **598** | 每个文件只算一次初态 |
| [投球种子，单列](../fixtures/android-parity/manifest.json) | 3 | 24 | 27 | 三种模式，只有球数、垒况、棒次等指定字段 |

这些样例记录的导出基线是 `40df3d2`。本次核验提供原始输入和期望状态的完整性证据，**清单核验本身不执行引擎**。本轮 Android 定向回归另跑旧逻辑，未用 KMP 重放全套 598＋27 个状态。投球种子的动作是 `action`，其余四组为 `command`。`historyInsert`、`historyInsertMany`、`historyAmend`、`historyRevert` 由 `ScoringParityTest` 调用历史编辑接口，不能当作业务命令发往服务。导出使用的真实 iOS 初态、原始文件及其摘要不可因新旧差异而更新。

### 不计入 598＋27 的资料

- [本场和年度投影](../fixtures/android-parity/performance/manifest.json)含 7 个来源、3 条命令。核对来源去重、跨年、球队、模式及缺项。另有[赛季样例](../fixtures/android-parity/stats/ios-season-reference.json)和球队归档。参照 `PerformanceParityTest`、`SeasonStatisticsParityTest`。
- [同球 10 例](../fixtures/ios-320-android-090/README.md)覆盖 A1、A2、B、C01、C04、C06b、C07 两分支和 C08 两分支。**没有 C02**。局面的其余分支沿用[同球判定 v1](../play-ruling-v1.md)及 [3.2.0 规则与反例](<../../ios/docs/plans/3.2.0 发布功能计划.md#i320-05>)。完整对照还需两端原生测试与外部历史档案。
- [旧备份 manifest](../fixtures/android-parity/backup/manifest.json)列出 13 份备份和 1 份操作目录，含原版本 1、2、3、4、6 的 iOS 备份和 v7 样例。未找到原生 v5 历史样本，改写其他样本的版本号不能填补空缺。[双向样例](../fixtures/ios-320-android-090/backup-sha256.txt)另有 7 份，包括 0 场比赛、1 条个人记录的整机文件。
- [Build 38 联调表](<../../ios/docs/plans/3.2.0 发布功能计划.md#i320-build38>)中的 12 个校验值与本机原件相符。外部目录 `exchange` 的 29 条及 `split-er` 的 11 条校验也相符，三份清单有交集，不相加。联调包不随 Git 分发。脚本附查 C02 已保存的操作、事件、投手累计及回传局面，不导入文件或写数据库。
- iOS `PlayRulingMigrationTests` 的外部文件、Android `Build38AppleReturnTest` 的 `BM_038_IOS` 等输入缺失时会跳过部分用例。Android 默认 `test` 排除了 `swiftWireTest`、`swiftCommandStateTest`、`swiftSessionTest` 对应的三类测试，实际跨端复验需另备 Swift 产物并分别运行。原生、KMP、导入、续记、回传分别登记通过、失败、缺输入和未执行。

### 同球判定检查索引

| 组 | 应分辨的两种或多种结果 |
| --- | --- |
| C01–C03 | 暴投后传偏与直接传杀，第四坏球仅强迫推进与额外进垒，第三好未接、自动出局、传杀、漏接或传偏 |
| C04–C06b | 盗垒后再进垒、双盗传杀、守方无意防守、夹杀方向、捕手牵制二垒传偏。C06b 无盗垒，原投球保留，E2 和得分各一次 |
| C07–C08 | 一垒打后借传、被杀或 E9 到三垒。一项失误影响多人仍记一次，两次独立失误分别记 |
| C09–C12 | 双杀只取一个出局、牺牲与失误并存、出界判垒的基准时刻、捕手干扰后只采用获准结果 |
| C13–C14 | 触杀只计第三出局前有效跑分，封杀或击跑员未到一垒时不得分，申诉不增加第四个出局。再见普通安打与合法越墙本垒打分别计 1、3 分 |

原生复核入口为 [PitchRulingTests](../../BaseballMasterTests/PitchRulingTests.swift)、[BattingRulingTests](../../BaseballMasterTests/BattingRulingTests.swift)、[PlayRulingMigrationTests](../../BaseballMasterTests/PlayRulingMigrationTests.swift)、[EarnedRunReconstructionTests](../../BaseballMasterTests/EarnedRunReconstructionTests.swift) 和 [Build38PlayDecisionTest](../../android/core/src/test/kotlin/cc/baseballmaster/core/Build38PlayDecisionTest.kt)、[HalfInningRunsTest](../../android/core/src/test/kotlin/cc/baseballmaster/core/HalfInningRunsTest.kt)。

## A03 · 入口和责任

下表 Swift 文件位于 [BaseballMaster](../../BaseballMaster)，Kotlin 计算文件位于 [core](../../android/core/src/main/kotlin/cc/baseballmaster/core)，存储和授权位于 [app](../../android/app/src/main/java/cc/baseballmaster/scorekeeper)。用符号名定位，避免按行号误读后续改动。

| 入口 | iOS | Android | 试算或后续迁移边界 |
| --- | --- | --- | --- |
| 开局与赛制 | `GameRules.lockedForGame`、`StartingLineup`、`GameState.init` | `MatchFactory`、`Rules`、`StartingDhLineup` | 宿主确认名单和规则快照。计算使用开局时的赛制和守位，不能用当前设置覆盖 |
| 逐球与保送 | `GameStore.recordPitch`、`fourthBallDecisions`、`applyWalkWithoutUndo`、`PitchRuling` | `MatchEngine.apply` → `Session.run` → `pitch`、`MatchEngine.forced`、`PitchDecision` | B 只验证 C02 初态后的增量。一次操作可同时包含一球和一个打席结果 |
| 击球与同球推进 | `applyPlay`、`resolveRunners`、`applyFollowUps`、`BattingRuling` | `Session.play`、`BattingDecision`、`Command.finalDecisions` | 分开原始去向、判垒和各段实际结果。按动作给失误，不按人数重复给失误 |
| 跑垒与守备 | `recordRunnerEvent`、`PlayAction`、`RunnerDefenseCredit` | `Session.runner`、`runnerDefense`、`PlayAction` | 区分同球附带投球和独立跑垒。按动作前当时守位查责任人，保留传接顺序 |
| 违规与复核 | `recordViolation`、`reviewPendingEvent`、`replacePendingEventSituation` | `Session.adjudication`、`review`、`RunAdjudication` | 保留原判与有效结果。先剔除无效得分，再判打点和终场。未补全的必选项不能部分提交 |
| 替换阵容 | `requestLineupChange`、`confirmPitcherChange`、`replaceRunner`、`saveLineup` | `Session.lineup`、`PitcherInningUsage`、`History.substitutionCandidates` | 宿主持有阵容岗位和确认权。换投、代跑、两好换打者、DH、退场与再上场要保留当时责任 |
| 局末与比赛状态 | `endHalfWithoutUndo`、`resolveGameDecision`、`confirmExtraInning`、`finishGame`、`reopenGame` | `Session.walkOff`、`decision` 和 `run` 中的结束、恢复、延长赛命令 | 半局限分、待换局、自动跑者、再见和终场按顺序处理。区分本球已完成后的待确认和本球缺判 |
| 自责分 | `captureHistoryOperation` → `reconcileEarnedRuns`、`EarnedRunHalf` | `withEarnedRunVersion`、`HalfInningRuns.update`、`confirm` | 按投手与半局核算，保留继承跑者和待核。人工责任优先，不能同时运行两套补算 |
| 撤销与更正 | `GameStore.undo/redo`、`previewCorrection`、`executeHistoryCommand`、`saveCorrection`、`draftRevertingCorrection` | `MatchEngine.undo/redo/correct`、`History.preview/run/commit/revertingDraft` | 先在隔离状态重放，定位最早失效操作。确认后才允许宿主提交，更正链与当前有效状态分别核对 |
| 统计 | `GameStore.statisticsTeams`、`Statistics.swift` 中的 `officialStatisticsGames`、`completedStatisticsGames`、`seasonStatistics` | `LocalMatchSource.statisticsTeams`、`SeasonStatisticsCalculator.calculate`、`ReportStatisticsProjection.gameParticipants`、`SharedTeamStatistics.kt` | B 从已筛明权限的合成事实计算。旧版按本队、年度筛选并排除观赛，不能拿它判定新需求的对错 |
| 原生写入 | `beginAtomicAction` → `commitAtomicAction` → `LocalBackup.validate` → `upsertGame` 或 `replaceAll` | `GameRepository.mutate` 在 Room 事务内校验操作、来源、岗位、修订并写 `OperationEntity` 与比赛 | 宿主独写。失败恢复旧局面，保存成功后才同步。试算无库句柄、网络和通知回调 |
| 导入与接续 | `BackupMergeSource.decode`、`AndroidGameReplay.restore/verifySource`、`AndroidSourceReturn.recover`、`BackupGameVersion`、`previewMerge/mergeBackup` | `AndroidDeviceBackup`、`DeviceMergeHistory.kt`、`AppleMerge.open/commit`、`AppleGameContinuation`、`AppleJournalEdit` | 先验原件、开局与操作前缀。以合并预览和用户确认为准，单独验证不同来源，B 不接管这些入口 |

**特别容易重复执行的部分。** iOS 提交阶段仍计算换投前保送责任、代跑继承、两好球三振责任和半局限分，捕获操作时再重建自责分。保存后才调用 `liveBroadcasts.requestSync`、`teamBroadcasts.requestSync` 和 `sharedMatches.saved`。Android 的本机路径先做 `upgradeLegacy`，Apple 来源路径先验 `original/current` 与当前投影，再执行 `appleEdit` 或 `appendCommand`。这两条路径不能因本机样例通过就同时启用。测试宿主为生成对照可用隔离存储。调用候选库前后须核对原局面、历史、修订及同步副作用不变。

## A05 · 逐字段对应及不能逆推的内容

对照 [Models.swift](../../BaseballMaster/Models.swift)、[HistoryCorrection.swift](../../BaseballMaster/HistoryCorrection.swift)、[Scoring.kt](../../android/core/src/main/kotlin/cc/baseballmaster/core/Scoring.kt) 与 [History.kt](../../android/core/src/main/kotlin/cc/baseballmaster/core/History.kt)。这张表用于核对原始语义，超出 `pilot.json` 的字段仍由原生保存，不能从试算结果反向生成整场资料。

| 含义 | Swift | Kotlin | 对照或保护要求 |
| --- | --- | --- | --- |
| 比赛与来源 | `StoredGame.id/historySourceID/sharedTeamID/sharedGameID/backupLinks` | `Game.id/historySourceID/appleSourceID/sharedRosterOrigin`、`AppleGameSourceEntity` | 来源、备份容器、比赛是不同身份。只接受已确认映射。UUID 可核对规范大小写，别把不透明 ID 当 UUID。双赛分开 |
| 主客与状态 | `state.awayTeam/homeTeam`、`status`、`isSpectator`、`ourTeamID` | `away/home`、`isFinal/isScheduled/practice`、`ourTeamID` 和双方 `isOpponent` | iOS 状态 0 进行、1 完成、2 预定。Android 原生观赛条件为无本队、双方均为对手且非练习。缺本队一项不足以确定。B 只用已确认完赛事实 |
| 比赛日期 | `playedAt/startedAt/scheduledAt/createdAt`、`playedTimeZoneID` | 同名时间及 `MatchDates.effectivePlayedAt/localPlayedAt` | 已赛按所列顺序取有效时间，赛前优先计划时间。Apple Date 默认为自 2001-01-01 UTC 秒数，Android 主记录为 Unix 毫秒。换算加 978307200 秒再乘 1000。保存原值及精度，毫秒不能恢复原亚毫秒 |
| 日期边界 | `StoredGame.playedTimeZone` 回退到 `.current` | `ZoneId.of` 无法识别时 `localPlayedAt` 可空，旧字段默认值也可能掩盖缺失 | B 直接接收确定的当地公历日期。旧档时区无法确定则待核，不用查看设备时区猜测。不要把有效比赛日期与比赛时钟混用 |
| 赛制和时钟 | `rulesSnapshot` 或 `rules` 的 `mode/scheduledInnings/competitionFormat/inningsLimit/halfInningRunLimit`、`clockElapsedSeconds` | `rules.mode/innings/timed/inningsLimit/halfRunLimit`、`clockElapsedMs` | 固定模式、时间赛、警示与限制、起始球数和生效点。另核对 `twoStrikeFoulPolicy` ↔ `oneExtraFoul`、`coachPitchLimit`、局末提示。比赛时钟应重放记录时刻 |
| 阵容与守位 | `homeBattingOrderIDs/homeFieldingPlayerIDs/activeHomePitcherID/homeDesignatedHitterID/homeExitedPlayerIDs`，客队同理 | `homeOrder/homePositions/homePitcherID/homeDesignatedHitterID/exitedPlayers`，客队同理 | 棒次、守位、投手、DH 分开。退场集合按当场球队身份拆分。慢垒第十守位与普通守备路线 1–9 不混用。投手限局记录不可由出局数简单逆推 |
| 球员与出场 | `Player.id/jerseyNumbers`、`sharedPlayerLinks`、`statisticsParticipants` | `Player.id/jerseyNumbers`、`rosterIDsBySourceID`、`gameParticipants` | 保留当时快照、退场、替补和确定的链接。号码 0 和 00 分开，同名或同号不合并。球员稳定标识与单场棒位分开 |
| 局面与计数 | `inning/isTop/outs/balls/strikes/extraFoulUsed/plateAppearancePitchCount`、`baseRunners` | 前六项同名，`appearancePitches`、`bases` | 字典按一、二、三垒转成固定三槽，空垒占位。别靠字典顺序、球数或打席数推算实际投球总数 |
| 得分、安打和失误 | `awayRunsByInning/homeRunsByInning`、`awayScore/homeScore`、两侧 `Hits/Errors` | 分局数组及 `awayRuns/homeRuns`、两侧 `Hits/Errors` | 先检查分局和总分，区分未打局与零分。切换球队视角只交换得失分归属，不换比赛中的攻守 |
| 操作与命令 | `HistoryOperation.id/command/context/timestamp`、`correctedAt` | `RecordedCommand.id/command/context`、`command.at` | 宿主分配一次、重放复用。区分正常动作时间和改判时间。`PitchAction` 的 Swift 原始中文字符串由枚举语义对应 Kotlin 名称和 B 的 `ball/calledStrike`，不按界面标题映射 |
| 事件与日志 | `eventIDs/logIDs/nextAppearanceID`、`ScoringEventRecord.beforeSituation/afterSituation/effectiveScorerIDs` | `PitchEntry.id/before/after/decisions`、`visibleOperationIDs()` | 同一操作可有多个事件，取消后原操作可能无有效事件。跨端比较操作作用及得分先后，同端往返要求每个已有 ID 和顺序保留 |
| 打席身份 | `plateAppearances/currentPlateAppearanceID`、`plateAppearanceBatterID`、两侧中断打席 ID | `AppearanceProjection.build`、`batterID/batterIDs` 和前后棒次 | Android 投影不能重建全部 Apple 打席、事件或日志标识。原件与映射须保留，跑者作为主角也不能取代该打席的打者 |
| 原始跑者决定 | `RunnerDecision.player/origin/destination/defense`、`battedBall` | `Decision.playerID/origin/destination/runnerDefense`、`observation` | 原点 0 为打者、1–3 为原垒。去向 −1 出局、0 停留、1–3 到垒、4 得分。核对该时刻人和垒，防止错配代跑 |
| 补充判定与推进 | `followUps/runnerPitch/playRuling` | `command.followUps/pitch/includesPitch/playRuling`、`entries` 中的实际去向 | `pitchAdvances` 是强迫以外的原垒和终垒对。`battingAtThrow` 是出手时位置，含义不同。保留 `legs`、守备路线、目标垒、失误责任和原始判定，不把最终垒位当安打价值 |
| 先后与责任 | `scoredBeforeThirdOut/caughtDuringDoubleSteal`、`runnerPitcherIDs/unearnedRunnerIDs/automaticRunnerIDs` | 判定与集合对应，另有 `runnerOwnersBefore/unearnedBefore/automaticBefore` | 缺失、明确否、待核要分开。保留 `walkResponsiblePitcherID/strikeoutResponsibleBatterID`。换投不改原跑者责任，代跑须继承 |
| 打投守与复核 | `batting/pitching/fielding/reportFielding`、`statisticsRuling`、`errors` | 同名统计、`statisticsRuling`、`additionalErrors` | 保留逐人原始计数，投球局数按出局数累计。捕逸、捕手阻杀用已归属的报告值。缺守备责任或缺个人明细不能补成 0。打率按总安打除总打数，不能平均单场比率 |
| 操作级规则 | `HistoryOperation.earnedRunVersion`、`earnedRunHalf` | `Command.earnedRunVersion`、`PitchEntry.earnedRunVersion` | 缺失走旧语义，1 用对应重建规则，更正沿用原版本。未知版本或判定停止有损重放。半局缓存只在完整操作及结果核对后重建，手工复核与待核保留 |
| 检查点与有效历史 | `HistoryJournal.version/legacyPrefix/checkpoint/operations`，`undoStack/redoStack` | `checkpoint/incompletePrefix/journal/cursor/correctionBoundary` | Apple 原生历史版本 1，不能虚构 Kotlin 游标。Android 区分游标前有效命令、可重做分支和撤销边界。缺失前缀只作起点，不伪造早期操作 |
| 更正与并发 | `GameCorrectionRevision.previousJournal/appliedOperationIDs`、`baseRevision` | `HistoryRevision.previousCheckpoint/previousRecords/appliedOperationIDs`、`baseRevision` | 保留原因、变更前的链及其关联。预览后修订或授权改变则重做预览。操作重复与同 ID 异内容分开处理 |
| 共享与赛会 | `officialStatisticsGames`、`sharedPlayerLinks` | `SharedMatchDocument.statisticsGame`、`sourceIDs`、`playerLinks` | 只用有权读取的已确认版本。旧共享投影可仅有本队个人数据，不能据此补对手。赛会由宿主提供明确成员，既有逐球记录不含这个归属 |
| 文件、版本和回传 | `LocalBackup` 写 v7，外层检查 v1–7。`AndroidBackupReader` 检查 Android 外层 v1–3 | `AppleBackupEnvelope.inspect`、`AndroidDeviceBackup`、`GameEntity.payloadVersion` 1–5 | 各层版本独立，Android 行版本 5 的预告赛与缺少的 Apple v5 样本无关。两种文件都核对外层格式、有效载荷摘要和内容。原始包及当前包不可由投影替换 |

**不可逆时的处理。** 一条终局记录不能恢复未记录的动作。同一比分不能证明同一场或同一历史。按 [双向备份契约](../ios-320-android-090-backup.md) 先核对来源、开局、操作前缀和更正链。不能无损表示的比赛保护原件并禁用有损写入。需要接续时沿用原生预览和授权流程，不能根据修改时间或投影直接覆盖。后续 G 阶段另测两方向非空库 20 加 8，5 场新增、2 场重复、1 场冲突保留本机，结果仍为 25 场。

## A07 · 可人工复核的三个起点

### 四场跨年杯 · B05

采用 [3.3.0 双端样例](<../../ios/docs/plans/3.3.0 发布功能计划.md#i330-checks>)。甲、乙、丙依次对应 A、B、C。2026-12-30 的 g1 为甲 5∶3 乙，g2 为乙 2∶0 甲。12 月 31 日观赛 g3 为乙 4∶1 丙。2027-01-02 的 g4 为丙 2∶2 甲。均为完赛。只有 g1、g3、g4 是杯赛。

| 查询 | 计入比赛 | 胜／负／平 | 得分／失分 |
| --- | --- | --- | --- |
| 乙全部 | g1、g2、g3 | 2／1／0 | 9／6 |
| 乙杯赛 | g1、g3 | 1／1／0 | 7／6 |
| 乙杯赛与 12 月 30 日交集 | g1 | 0／1／0 | 3／5 |
| 甲杯赛 | g1、g4 | 1／0／1 | 7／5 |
| 丙杯赛 | g3、g4 | 0／1／1 | 3／6 |
| 整届 | g1、g3、g4 | 不合并两侧战绩 | 三场，不能把两侧视角加成六场 |

乙的 B7 在 g1 为 2 打数 1 安打，g3 为 3 打数 1 安打。累计 5 打数 2 安打，打率 .400。保留 g2 检查同日双赛，保留 g3 检查观赛，保留 g4 检查跨年。统计按场次 ID 核对，不能只看总计。实际数据中的访问、来源去重、同队归并、缺项和时区处理留到 C 单独验证。

### 满垒第四坏球 · B06

固定三坏零好、攻方打者 H、一二三垒依次 R1、R2、R3。每行数字是相对这一起点的**累计有效值**。`c1` 只更正 `p1`，`r1` 只撤回 `c1`，不会产生新投球。R3 的强迫得分才给打点。

| 操作 | 投球／完成打席／保送 | 打点／得分／暴投／捕逸 | 一、二、三垒 | 得分先后 | 坏、好球 |
| --- | --- | --- | --- | --- | --- |
| p1 第四坏，`fourthBallWP`，额外推进 `[2,4]` | 1／1／1 | 1／2／1／0 | H、R1、空 | R3、R2 | 0、0 |
| c1 更正为普通强迫推进 | 1／1／1 | 1／1／0／0 | H、R1、R2 | R3 | 0、0 |
| r1 撤回更正 | 1／1／1 | 1／2／1／0 | H、R1、空 | R3、R2 | 0、0 |
| p2 下一打者记好球 | 2／1／1 | 1／2／1／0 | H、R1、空 | R3、R2 | 0、1 |

**历史档案的陷阱。** 两份 Build 38 合成原档铺垫不同。Apple 的 `ios-rulings.bmbackup` 先三次故意保送，全场 4 球、4 保送、0 安打。Android 的 `exchange/C02.bmandroid` 先三次一垒安打，全场 7 球、1 保送、3 安打。末球作用一致，比较它们时必须对齐起点并取差值。更正结果观察的是同一 Apple 操作身份，原判只关联一条击球结果，`ios-c02-forced.bmbackup` 改判后关联投球、保送两条事件，仍只新增一球。`ios-c02-reviewed.bmbackup` 的人工复核把 2 失分中 1 分判为自责。历史回传 `android-c02-resumed.bmandroid` 另有好球、坏球，局面为 1 坏 1 好，不能代替表中只追记一个好球的 p2。

另保留原生反例。投球序列的进垒对缺一项、重复跑者、未知判定或把第四坏补判用在好球上，不能产生局面、投球或提交副作用。仅强迫推进不能计 WP、PB。Android `android-cancel-reviewed.bmandroid` 的六个操作只有五条有效记录，按原始操作数累计会多算。

### 九局 300 球 · 后续 D–F 基线

以下是**待重放**的确定性合成序列，用于预先锁定预期。A＋B 不对长比赛给出引擎通过结论。

1. 普通棒球 9 局，不设时间、半局得分、投球数和投手局数上限，不用 DH、自动跑者和让分。初始无出局、空垒、0 坏 0 好。双方分别按 A1–A9、B1–B9 打序。按打序的守位编号均为 7、8、9、3、4、5、6、2、1。A10 可替左外场，B10 可替投手。A 客队先攻。用角色一一绑定固定人员 ID。操作序号递增，固定 UTC 2026-12-30 01 时为起点，每操作加 1 秒。回放沿用原身份与时刻。
2. 一局上，B9 对 A1 实投连续 4 坏球。确认换投 B10 接替 B9 的第 9 棒和投手。A10 在一垒代跑，接替 A1 第 1 棒与左外场，保留 B9 的责任。B10 对 A2、A3、A4 各实投 4 坏球。第 16 球后 A10 得分，A4 得 1 打点，垒上 A4、A3、A2，仍零出局。禁止用故意保送代替实投。
3. 从 A5 起按实际打序，接下来每半局三名打者均看振。按全场先后，前 14 次三振各为 3 坏再 3 好，其余 40 次各为 2 坏再 3 好。每球独立记录。半局结束按原生提示换局，九局下结束后确认终场。换人和局末确认无额外投球。
4. 在第 34、52、105、120、285 球后分别核对一上、一下、三上、三下、九上结束状态。第 120 球后保存重开。第 285 球后固定选第 20 球，即首个三振的第一个好球，把看振好球改为挥空，再撤回更正。两次核对历史及所有下游分项。继续最后 15 球。

手算投球数为 16 ＋ 14 × 6 ＋ 40 × 5 ＝ 300。客队 1∶0，双方各 27 个出局，客队 31 打席、主队 27 打席，各 27 打数、27 三振、0 安打、0 失误。A1 得保送，A10 得分。前 14 次三振中 8 次为 B10 投球、6 次为 A9 投球，每次比其余三振多 1 球。

| 投手 | 投球 | 面对打者 | 出局／三振 | 保送 | 失分／自责 |
| --- | ---: | ---: | --- | ---: | --- |
| B9 | 4 | 1 | 0／0 | 1 | 1／1 |
| B10 | 155 | 30 | 27／27 | 3 | 0／0 |
| A9 | 141 | 27 | 27／27 | 0 | 0／0 |

## 复现差异的最小记录

1. 固定样例名、源提交、库版本、规则及动作版本、输入摘要、平台、系统、构建配置、资料来源和初态。只保留合成数据。
2. 每一步按操作顺序记录操作 ID、目标 ID、有效分支、原始判定、计入的事件身份及归属、人工预期、两端原生、JVM 和 Apple 调用的结果。逐字段比较局次、球数、垒位和人员、得分先后、阵容、责任、分项、待核和终场。仅投影支持的子集可标通过，未提供的数据列明未覆盖。
3. 首个差异保存操作前后最小输入、字段路径及四路结果，区分规则、输入映射、版本、历史身份和写入副作用。先检查起点和字段是否存在，再用当时规则、人工裁决和独立预期判定。不能简单选两份相同的实现作标准。未知版本、无法映射或未解释的计分偏差阻止对应场景切换。
4. 基线测量固定设备、系统和优化配置。区分全新与增量构建、应用体积与库大小、首次与热调用、数据转换与计算、模拟器与真机。列出样本数、单位、计时范围与内存测法。长场重放、前段更正重算和真机点按到落库均独立测量，不能用合成输入耗时代替。
