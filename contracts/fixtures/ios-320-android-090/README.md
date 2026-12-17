# iOS 3.2.0 与 Android 0.9.0 同球记分对照

`same-play-cases.json` 是 2026-12-17 Android 0.9.0 的 [e517f9a](https://github.com/chending0418-ship-it/baseballMaster/commit/e517f9a98e52ba2ff2493c2817acb2c9100e1084) 工作树中 Kotlin 单元测试 `SamePlayActionTest.prototypeSnapshotsAndSyntheticCasesKeepOriginalAndFinalDecisions` 的原始合成输出，来源为 `output/validation/android/0.9.0/same-play-cases.json`。SHA-256 为 `02bc2ee8c07a445d46c976f2ec493aa0c7bfdfd39c7907cd6fac452fdf77b904`。只打入 iOS 测试包，未改原 android-parity 样例及 manifest。

用 Xcode 运行 `BaseballMasterTests/PlayActionTests/testKotlinSamePlayCasesAgainstNativeScoringAndReplay`。Swift 用样例中的两支球队另开一场比赛，从 setup 和 command 重新记分。对照 Kotlin 的起始局面、打者、最终逐人去向、球数、垒位、棒次、得分、失误、安打、打点与个人统计，再校验 iOS 本机的直播投影、历史重放和整球撤销重做。

| 例 | 要核对的差异 |
| --- | --- |
| A1 / A2 | PB 后捕手传偏或三垒手漏接，同一得分分别归 E2 或 E5 |
| B | 一垒打后 E9 至三垒，垒打数为 1 |
| C01 / C04 | 暴投带本球坏球或先盗垒再传偏，分别核对投手和跑者统计 |
| C06b | 同球坏球与捕手传二垒牵制，目标垒、接应人与失误责任分开 |
| C07-relay / C07-tag | 借传进垒或抢垒被杀，保留原安打 |
| C08-one / C08-two | 一次失误影响两人或同一守备员两次独立失误 |

原始起点以 0 表示打者，1 至 3 表示本球开始时的垒位。分段去向 4 为本垒，-1 为出局。初始决定的 0 表示停留。每个 followUps 数组元素代表一次动作，legs 表示受影响的各名跑者。普通失误没有传球路线时不推断传球。样例只覆盖这些局面，不代表两端已经能读写对方整场数据。Android 输出变化时，先复核变更原因，保留旧对照依据。

## 本机备份迁移

首批六个原生导出的合成文件用于 I320-04，来源、操作顺序、预期结果和验收边界见[双向备份迁移交接](../../ios-320-android-090-backup.md)。在本目录运行 `shasum -a 256 -c backup-sha256.txt` 核对文件。

`personal-only.bmandroid` 来自 Android 0.9.0 Build 37 的原生 Room 测试，含 1 条个人记录、2025 年赛季和 0 场比赛。用 `AndroidBackupReturnTests` 验证整机回传、归属核对、重启、去重和损坏数据拒绝写入。
