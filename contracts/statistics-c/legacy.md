# C07 · 旧赛季统计基线

[旧样例](../fixtures/android-parity/stats/ios-season-reference.json)来自 [Swift 的 testAndroidSeasonStatisticsReferenceExport](../../BaseballMasterTests/GameStoreTests.swift)，原生 Android 对照入口为 [SeasonStatisticsParityTest](../../android/core/src/test/kotlin/cc/baseballmaster/core/SeasonStatisticsParityTest.kt)。原件 SHA-256 为 `2e41185af95a251cfe4622b791c7f6c5eb7f2bbf9b5f26b54775e3b6b6969f2f`。

## 可复核的期望

本场为普通棒球。客队第一棒在一局上打出阳春本垒打，随后记录员手动结束比赛，客队 1∶0 获胜。两队同为 12 人名册，各有 9 名首发，未发生换人。同名同号的两位“球员1”分别为客队打者和主队投手。

| 旧赛季字段 | 共用结果 | 人工期望 |
| --- | --- | --- |
| games，wins，losses，ties，runs，runsAllowed | ids 的数量，wins，losses，ties，runs，allowed | 客队 1 场、1 胜、0 负、0 平，得 1 失 0 |
| batting 的 14 项 | totals.batting | 打席、打数、得分、安打、本垒打、打点各 1，其余 8 项为 0 |
| pitching 的 11 项 | totals.pitching | 客队未投球，均为 0 |
| fielding 的 4 项 | totals.fielding | 客队刺杀、助杀、失误、双杀均为 0 |

上述共 35 个数值是原始 iOS 赛季汇总。切换到主队另以终场的逐人记录和比分为依据。主队投手应有 1 球、1 好球、面对 1 人、被安打 1 次、失分 1、自责分 1，主队未打击，打率无分母。另测删掉全队投球明细后仍计胜场，投球覆盖为 0 场，以及查询下一年得到 0 场。

## 从终场映射到查询

1. [转换脚本](../../scripts/validation/verify-season-reference.py)校验原件摘要，读取 `initialGame` 的名册、标识和模式，以及 `steps` 最后一步的已完成局面。只取原打序中的首发 18 人。各队未上场的 3 人排除。以稳定 ID 分队，不按名字或号码关联。
2. Swift 的 `AndroidScoringScenario.canonical().lines` 明确省略全零记录。仅对这个固定样例，按其完整首发和唯一一次打席恢复非可空字段的已知零值。未记录的捕手阻杀、捕逸和击球点不补写。普通历史档缺项仍按[统计协议](README.md)处理。
3. 原件仅有创建时间和统计年度。按原 Android 样例的东八区日期回退得到 2026-10-27，查询范围取原件的 2026 年。没有用创建时间填充实际开赛时间或原始时区。
4. [legacy.json](legacy.json) 仅供测试。`request` 取单场投影，`expected` 单独保留 iOS 赛季汇总。[LegacySeasonTest](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/LegacySeasonTest.kt) 只将 `request` 送入共用查询，逐项核对汇总、球员及其单场记录。

## 复核方式与边界

仓库根目录执行 `python3 scripts/validation/verify-season-reference.py` 可只读检查源文件、手算结果与派生文件。加 `--write` 仅重建本目录的 `legacy.json`。两种命令都不运行引擎。JVM 与 Apple 的公共测试须独立执行并记录结果。

此对照从已保存的单场局面开始。它不验证逐球重算、备份导入、权限、跨年边界或设备时区转换。多场、赛会、共享可见性及缺项场景另用本阶段的其他样例验证。
