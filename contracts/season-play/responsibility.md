# E　阵容、投手责任与赛季事实

## 实测范围

2026-12-20 使用 `-PseasonPlay=enabled` 编译[共用源码](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/rules) 和[公共测试](../../shared/scoring-engine/src/seasonPlayTest/kotlin/cc/baseballmaster/scoring/rules)。JVM 和 Kotlin/Native（iOS 模拟器）各通过 158 项测试。按类名和方法名逐一核对其中的 **8 个 E 测试类、51 项测试，两端均为 51 项通过，0 失败、0 跳过**。所有输入均为合成数据。平台端谁拥有写权、重开和同步副作用由宿主另行验收。

| 项目 | 规则与已验证事实 | 主要测试 |
| --- | --- | --- |
| E01 阵容与限额 | 先发可在开赛前更换。已开赛调序保持当前打者身份。按人核对替补、退场、再上、同时双换与错误配对。独立 DH 允许投手不进九棒，二刀流可仅换投手或同时更换 DH。慢垒 12 棒轮换仍为 10 人守备。投手登板预警和投球数独立 | `DesignatedHitterTest` 5 项、`DoubleSwitchResponsibilityTest` 4 项、`LineupResponsibilityTest` 5 项、`PitcherLimitsTest` 4 项 |
| E02 换人责任 | 逐一遍历 0–3 坏、0–2 好的 12 种换投球数。3 坏，或 2 坏且不足 2 好时，后续保送归原投手。打成安打则归继任投手。两好换打者后，三振归原打者，安打归新打者。代跑与再上延续跑者责任，野选连续封杀也核对责任转移 | `pitcherChangingDuringAnAppearanceTransfersOnlyQualifyingWalkCounts`、`twoStrikeReplacementCarriesOnlyStrikeoutResponsibility`、`reentryAndReliefPreserveTheRunnerAndWalkOwners` |
| E03 半局自责 | 按各投手登板时点重建无失误情形。捕逸与失误导致提前得分时先排除，后续本垒打等能确定本来就会得分时补计。保留暴投和投手犯规。错过第三出局不抹掉继任投手的责任，真实出局避免重复。验证自动跑者、妨碍、不死三振、牺牲失误和漏接双杀 | `EarnedRunReconstructionTest` 共 21 项，含 E02、E03 和 E04 |
| E04 历史版本与改判 | 旧操作缺版本维持原状。混合半局不确定时待核，单改打点不能解除自责待核。多投手总数无法唯一分摊时保留待核。按投手复核后解除，撤回更正恢复原待核。未知版本、同 ID 上事件与命令版本冲突均拒绝输出 | `legacyHalfKeepsItsScoresAndRequestsReviewRatherThanChangingTheRecord`、`manualDoubleKeepsPartialTotalPendingUntilPitcherReviewAndRestoresItOnRevert`、`previousVersionPendingAndManualResolutionAreNotDoubleCounted` |
| E05 打投守分项 | 使用当球对应的捕手、接应球员、刺杀、助杀和失误。原本应被传杀但漏接安全时，盗垒失败与实际出局区分记录。未分配的失误可待核，个人认领后队失误只记一次。教练投球无个人投手行 | `CatcherResponsibilityTest` 4 项、`RunnerErrorCreditTest` 2 项及下述逐半局对照 |
| E06 单次计算 | E 只读有效比赛快照，沿用 D 的 MatchEngine、HalfInningRuns 和 History 结果。读取前后游戏 JSON 一致，修正旧登板统计使用副本，未对局面重新执行判定。F 负责写命令和恢复。平台原生写入保护、提交事务、广播与云同步须由宿主另证 | `completeHalvesAndFinalScoreFeedTheSameSeasonRows`、`pitcherLimitUsesMoundConfirmationAndActualPitchesAcrossHalves` |
| E07 半局、终场与 C | 第一个例子逐半局验算打投守，再将终场提交给 C 的主客队查询。第二个例子用 F 的 300 球序列走到终场，核对 18 个半局和个人总数。覆盖比分缺项、无权来源及异常输入 | `ResponsibilityFactsTest` 6 项 |

## 可复用接口

调用 [ResponsibilityEngine](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/rules/ResponsibilityEngine.kt) 的 `evaluate(input: String)`，在 JSON 根传 `version=1` 和 `state` 对象。先由宿主确认访问权，输入 D 的 `result.state` 或 F 的顶层 `state`，两者均需请求 `includeState=true`。同一模块内可直接调用 `Game.responsibilityFacts()`。只传当前有效局面，旧检查点与原始手稿的可信重放属于 F。

- `source` 默认为比赛 ID。宿主提供跨副本一致的来源 ID，确认所属、访问权和当前已批准版本。
- `access` 默认为 `local`，只适用于已授权的本地比赛。共享版本显式传 `confirmed`，按 `ourTeamID` 限定一侧个人行、球队汇总和登板明细，省去持垒责任图。缺少关联队、草稿或失权输入拒绝。这个字段本身不验证权限，不能用它给不可见来源授权。
- `observation` 可显式指定。省略时按无本队且双方均为对方球队的条件识别观赛。
- 输入上限为 32 × 1024² 个 Kotlin 字符，单场最多 1,024 名球员。错误只返回 `ok=false` 和 `error`。验证异常包括非法游标、重复事件、未知版本、无对应投手的责任、打击分项冲突和无权来源。接口不用于验真任意导入的历史备份。

成功时 `ok=true`，各项位于 `result`。

| 字段 | 用法 |
| --- | --- |
| `game` | 直接作为 [C 统计](../statistics-c/README.md) 的一个 `games[]` 成员。仅完赛传实际出场的个人行。赛前、进行中与练习保留各自状态。普通棒球用 `baseball`，另有 `coachPitch`、`slowPitch`。比赛日沿用记录的实际时间、开始时间、计划时间、有效创建时间及赛地时区 |
| `teams` | 每侧的 `runs/hits/errors` 为球队账面值。`totals` 使用与 C 相同的个人分项累计和比率。未认领的队失误不强分给个人，不能倒推个人责任 |
| `usage` | 每名有记录的投手及当前投手的实投数、实际出局数、已确认的登板局集合、限额和提示。局集合逐局去重，统计 IP 用实际出局数换算。教练投球不输出投手用量 |
| `owners` | 仅本地未预告局面提供当前打者、投手、保送及三振责任，另列仍在垒的跑者归属、自动跑者及非自责标记。换下的旧跑者不再出现在在垒责任中 |
| `halves` | 按比赛顺序给出已进入的半局、该半局得分及待核数。进行中的当前半局也列出。球员打投守按当前有效局面累计，逐半局明细通过相应半局结束时的快照核对 |
| `pending` | 按生效事件列出待核 ID、局次及是否待认捕手、自责或多投手分摊。`charges` 仅在本地自责待核时列出该次实际失分责任，后续补计的自责不重复分摊 |

[登板提示](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/rules/PitcherLimits.kt) 在本局真实投球、比赛开始或换投确认时计入。`PITCH_WARNING` 只提示当前投手，达到或超过投球限额为 `PITCH_LIMIT`。`INNINGS_LIMIT` 与 `INNINGS_EXCEEDED` 区分用满和超过登板额度。记录不全时显示 `INNINGS_INCOMPLETE`，省略剩余局数。提示不会自动换投、记出局或结束比赛。已结束比赛和练习不提示。

[出场及赛季转接](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/rules/SeasonGame.kt) 结合打序、守备、已退场者和实际分项，以球员 ID 去重。未出场替补不进入球员统计。同名球员按 ID 分开。仅提交记录中的打投守分项和实测击球点，不从区域推造坐标。只有球队人数、打击记录和完整性满足条件时才填写该队的明细覆盖。仅比分的比赛不凭名单补个人行。

## 两场手算验收

**一局平局。** 客队首棒一垒安打，10 号代跑，主队换投，客队二棒本垒打，随后 6→3 滚地出局、三振和中外野接杀。上半局客队得 2 分、2 安打、2 打点。主队两名投手各 1 失分、1 自责，合计 7 球、3 个出局。两次带守备路线的出局合计 2 刺杀、1 助杀。三振单独计入投手出局，不虚构个人刺杀。

下半局主队首棒因 E6 上垒，再由本垒打追平，随后三个出局。客队 10 号投手失 2 分、1 自责，游击手 1 失误。终场双方各 5 打数、10 名出场者、投 1.0 局。C 查询双方各得 1 场平局，得失分均为 2。先发首棒保留安打和击球点，代跑者保留得分。逐项比较双方 E 与 C 的 `totals`，并检查读前、读后局面不变。

**九局 300 球。** 按 [13 段请求](series.json) 逐段传入 F 的 `OfflineMatch`，后一段带前一段返回的记录。终场取 `state`，经 E 生成 `game` 直接交给 C。预期源于 [A 的手算](../scoring-ab/native-baseline.md)。仅一局上得 1 分，其余 17 个半局 0 分，客队 1∶0 胜。双方分别 31 和 27 个打席，各 27 打数、27 三振、0 安打、0 失误、投 9.0 局。A1 得保送，A10 得分，无待核项。

| 投手 | 球数 | 面对打者 | 出局数 | 三振 | 保送 | 失分 | 自责 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| B9 | 4 | 1 | 0 | 0 | 1 | 1 | 1 |
| B10 | 155 | 30 | 27 | 27 | 3 | 0 | 0 |
| A9 | 141 | 27 | 27 | 27 | 0 | 0 | 0 |

## 复核

在仓库根执行 `scripts/kmp/build.sh season-play` 后运行 `scripts/kmp/run-native-tests.sh season-play`。JVM 逐例结果在 `output/kmp-season-play/test-results/jvmTest/`，iOS 模拟器输出在 `output/kmp-season-play/native-tests.log`。按上表 8 个测试类读取 JVM 的 `testcase`，从方法名去除 `[jvm]` 后与 Native 的 `[ OK ]` 行逐一匹配。按完整类名和方法名检查次数，避免将其他阶段的测试重复计入 E。另见 [D 的逐球核对](../pitches-d/parity.md) 和 [F 的旧 Android 核心对照](reference.md)。
