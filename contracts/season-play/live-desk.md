# 原有现场记分台接入 KMP

2026-12-20 · [iOS 3.3.0](<../../ios/docs/plans/3.3.0 发布功能计划.md#i330-01>) · [Android 1.0.0](<../../android/docs/plans/1.0.0 发布功能计划.md#a100-live>) · [草稿 PR #93](https://github.com/chending0418-ship-it/baseballMaster/pull/93)

[本轮开发与性能报告](development-report.md) · [补记换投、双设备及折叠屏复验](handoff.md)

## 使用范围

日常构建在已有「现场记分」入口使用共用规则。原有球场、守备员、垒位、记分区、开赛确认和撤销入口保持原样。普通投球仍点一次，第四坏球有额外推进时仍用「特殊／判罚」确认去向。没有增加选择引擎、切换比赛或迁移记录的步骤。

| 环节 | 实现与边界 |
| --- | --- |
| 共用计算 | [LiveScoring.kt](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules/LiveScoring.kt) 接收当球所需的值，判定普通／教练投球／慢垒的好坏球、界外和打席结束、保送强迫推进、跑者落位和有效得分、打击统计、再见安打、出局数、下一棒和半局确认。保留原来的跑者标识和输入顺序。 |
| iPhone、iPad | [原 GameStore](../../BaseballMaster/GameStore.swift)、[击球判罚](../../BaseballMaster/BattingRuling.swift)和[保送](../../BaseballMaster/PitchRuling.swift)经[适配器](../../BaseballMaster/LiveScoring.swift)使用同一份 Kotlin/Native 规则。Swift 继续管理人选、裁判输入合法性、历史版本、更正重放、球员责任和原子保存。普通保送的两条原有日志仍属同一笔操作。 |
| Android | [原 MatchEngine 入口](../../android/core/src/main/kotlin/cc/baseballmaster/core/MatchEngine.kt)转交[共用 MatchEngine](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules/MatchEngine.kt)。[编译规则](../../android/core/build.gradle.kts)直接使用共用 LiveScoring，与宿主模型有关的文件仅适配包名及导入。Android 提供时间、UUID、赛程和日期，沿用命令、撤销和 Room 写入。 |
| 存储和权限 | 保留平台原有记分权核验、Core Data／Room、共享回执、直播和备份。共用计算无权写入数据库、上传或发布。上轮[私有整场试用](README.md)和[逐球练习](../pitches-d/README.md)仍是独立入口，未把真实比赛改写为试用格式。 |

## 同一场比赛的实际操作

用合成的海浪对飞鹰，在正式页面从开赛记录到第 15 球。场上运动员和比分均由操作得出。以 `d05ccb4` 及其对应 Android 默认包作接入前对照，未改变产品 UI 源文件。

| 操作 | 核对内容 |
| --- | --- |
| 开局后两好再界外 | 打席继续。两次故意保送不增加投手球数。 |
| 第 11 球 | 满垒，三坏一好，无人出局，0 比 0。 |
| 第 12 球点坏球 | 保送挤回一分，满垒，1 比 0。 |
| 撤销、恢复、再撤销 | 在 11 球和 12 球之间来回，比分依次为 0 比 0、1 比 0、0 比 0。 |
| 第 12 球改记第四坏球暴投 | 二垒跑者额外回本垒。2 比 0，一、二垒有人。 |
| 重启续记 | 恢复 12 球和原局面。再记三次看振，总计 15 球，一出局，比分和垒位保持。 |

## 旧记录和改判

- 教练投球沿用各自已有记录的解释。Android 已手动设为 1 至 3 个坏球的局面，继续记球时既不累加坏球，也不抹掉这个手调值。撤销、恢复和重放都保留原命令。Apple 继续使用原有的教练投球计数方式。
- 末局下主队落后一分，三垒跑者追平、二垒跑者被触杀、打者在场内跑回本垒取胜。两端都验证主队 2 比 1、打者记本垒打、保留场内判罚，撤销和恢复后结果一致。把同一组跑垒内容标成越墙会被拒绝。原判罚标记和打者实际跑到的垒数分别保留，重放时不会混淆。见 [Apple 用例](../../BaseballMasterTests/BattingRulingTests.swift)和 [Android 用例](../../android/core/src/test/kotlin/cc/baseballmaster/core/RunAdjudicationTest.kt)。

## 首次接入实测记录

- 共用整场模式在 JVM 和 Kotlin/Native 各通过 163 项。逐个比较 645 条冻结状态的案例名、步序、字段数与摘要，结果一致。含 300 球整场恢复测试。正式 UI 操作到第 15 球。
- iPhone 17 Pro Max、iPad Pro 11 英寸 M5 模拟器，iOS 26.2。接入前和接入后各执行一条完整 UI 流程。调试二进制核对和系统日志显示，接入后每台有 16 次 KMP 逐球判定，第 12 球撤销后重新判定一次，最终只计 15 球。接入前同样操作无调用。设备目标 arm64 Release 未签名构建成功，静态链接共用规则，未打入练习页、测试标记或私有整场试用模块。
- Apple 端 22 对 PNG 中，5 对全图逐像素一致，13 对只有比赛计时变化。另 4 对保留原始差异。iPhone 开场有 133 个边缘像素不同，最大单通道差 2/255。iPad 判罚页有一处按钮按压状态差异。iPhone 暴投后、重启续记分别有 5 个和 26 个像素在计时以外不同，最大单通道差均为 1/255。Swift 和 Pillow 对每张原图的计数一致。两项未通过零容差的 `--check-desk`，严格检查未放宽。原记分台的布局、文字、按钮位置、比分和操作结果相同。
- iOS 正式工程在专用 iPhone 17 Pro 模拟器上通过 522 项单机测试，零跳过。包括本地协作与直播、旧档互导、权限、六局比赛和三种规则。另在 iPhone 17 Pro Max 模拟器通过 5 项操作，覆盖三振未接住传一垒、取消二垒安打后判给一垒、捕手牵制补记、安打加失误到三垒和首次传球进入休息区后重开。
- Android 正式工程通过核心 345 项、应用 149 项、本机球队协作 68 项和直播 10 项，零跳过。普通版 Debug、Release 及设备测试包均编译通过。两个普通包均核对到原有 MainActivity、共用 Session 和 LiveScoring，未包含独立练习台。
- Android 12，Pixel 5 尺寸的 ARM64 模拟器。接入前后各 8 张 1080 × 2340 原图，仅系统时间和比赛计时存在像素差异。七个主要局面在 Room 中的记分数据和记录位置一致，九名守备和十三个控件的位置、可用性一致。核对已安装包摘要和 ART 轨迹，第 12 球按键触发一次共用投球判定、三人强迫进垒、一次落位结算和一次换棒。另通过储存、改判和再见安打等专项，共 6 项设备测试。
- Android 与独立桌面 Swift 对照验证了 5 组编码、99 个操作场景和 109 组会话，共 598 帧，487 次来源导入核对。沿用[已知的补记换投后再次重放保护](../../android/docs/releases/KMP-EH-2026-12-20.md)，当时 1 例有差异的记录阻止自动改写。后续修复已通过 [488 次全量复验](handoff.md)。桌面工具使用接入前的 Swift 规则对照，iOS 实际执行另外以模拟器和系统日志核实。

## 复验

工作树分别为 `apps/baseball-scorekeeper` 和 `apps/baseball-scorekeeper-android`。编译要求见[共用库说明](../../shared/scoring-engine/README.md)。所有设备均为专用模拟器。仅使用合成资料和本机回环服务。

1. 在 iOS 入口执行 `scripts/kmp/build.sh season-play` 和 `scripts/kmp/run-native-tests.sh season-play`。已有对应的 Kotlin/Native 时可指定 `KOTLIN_NATIVE_HOME`。
2. 用 `python3 scripts/validation/kmp-live-regression.py --exchange` 跑普通工程单机用例。需本机 Build 37、38 和 G 的合成互导档案。没有档案时可去掉 `--exchange`，依赖它们的用例将跳过。双设备交接、生产 HTTPS 和长时性能不在此命令内。
3. 同一工作树运行 `python3 scripts/validation/kmp-apple-live.py --baseline d05ccb4` 和 `python3 scripts/validation/kmp-apple-live.py`。在 `output/validation/3.3.0/kmp-live/` 下取两套 `screens/`，用 `swift scripts/validation/kmp-apple-live-diff.swift <接入前截图目录> <接入后截图目录> --check-desk` 逐像素复核。两个设备各七个稳定局面，比赛计时以外的差异会导致检查失败。重复运行会使用新的输出目录。
4. 在 Android 入口执行 `BM_BASELINE_APK="<接入前的普通调试包路径>" scripts/android/verify-live-scoring.sh --emulator --exchange`。核对接入前包、当前两种构建、界面层级和方法调用轨迹。用已安装同架构 Pillow 的 Python 执行 `python3 scripts/android/check-live-scoring.py output/validation/1.0.0/kmp-live --before --pixels` 核对像素。互导另用 `scripts/android/verify-swift-returns.sh`。
5. 在 iOS 入口执行 `python3 scripts/kmp/live-gallery.py`。脚本检查配对、原始分辨率和 PNG 完整性，把两次验证的原图、摘要与可切换版本的 `screenshots.html` 归到 `output/validation/3.3.0/kmp-live/review/`。ZIP 解压后可离线查看。

本轮覆盖开发构建和模拟器。未在实体设备上试记，未进行线上多人交接、服务部署、合并、签名分发或商店提交。
