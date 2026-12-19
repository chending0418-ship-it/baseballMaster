# Apple 离线验证

本轮使用 iOS 26.2 的 iPhone 17 Pro 与 iPad Pro 11 英寸 M5 模拟器。验证程序在本仓库的 output 下复制工程和替换入口。安装、读写和清理都只针对本次创建的临时设备。使用合成比赛和指定的历史联调样本，正式工程、用户资料、比赛路由及签名配置保持原状。

## D　逐球判定

在 iOS 工作树根目录执行以下命令。重跑单台设备可将 all 改成 phone 或 pad。要复用编译产物，加 --reuse-build，输入指纹不一致时脚本会中止。

~~~sh
scripts/kmp/build.sh pitches
python3 scripts/validation/kmp-apple-pitches.py all
python3 scripts/validation/kmp-apple-pitches.py release
~~~

- [独立工作台](../../BaseballMaster/PitchLab) 显示比分、球数、局次和实际垒况。候选改判先交给共用引擎重算，确认后才覆盖当前快照。撤销、重做、重新开启比赛均可在本机离线完成。
- [交互用例](../../BaseballMasterUITests/PitchLabScreens.swift) 在两台模拟器实际点选第四坏球、取消、暴投、普通保送改判、撤销、重做和下一球，复核第三出局的先后顺序、封杀、再见安打、终场、重开及捕逸。
- [桥接与操作测试](../../BaseballMasterTests/PitchLabNativeTests.swift) 只将 request 发送给共用引擎，从真实返回值提取 expected 对应的字段。两台设备分别核对 19 例。手机另跑原有 PitchRulingTests、BattingRulingTests、PlayActionTests 和 PlayRulingMigrationTests。
- 本轮手机通过 52 项单元测试和 1 项完整交互测试，平板通过 4 项单元测试和 1 项完整交互测试。均无失败或跳过。两个平台各导出 10 张系统截图，位于 output/kmp-d/screens。判定值、输入指纹和测试包位于 output/kmp-d/apple。
- 原版迁移测试中的 9 项依赖 Build 38 外部档案。脚本核对目录中附带的 SHA-256 清单，再把指定的 24 份合成输入复制到临时设备。归档目录缺失时这些项目会被 XCTest 明确标为跳过。

通用 iOS 设备目标的 Release 构建通过。验证程序为未签名的 arm64 应用，包含 ScoringKitPitchEngine，主二进制 9,509,752 字节，应用目录文件合计 16,696,771 字节。该尺寸仅描述本轮合成记分工作台，不适用于生产包体变化评估。

## E、G　原生责任判定、合并和往返

[交换脚本](../../scripts/validation/kmp-apple-exchange.py) 使用实际 GameStore、历史回放器、备份读取器和临时 Core Data 数据库。脚本要求两个工作树在同一 apps 目录。先按 Android 验证流程生成发送包。下列两个步骤之间须由 Android 原生程序接收本轮各设备的输出、续记并返回。

~~~sh
python3 scripts/validation/kmp-apple-exchange.py all
# Android 完成 iPhone 和 iPad 两组回传后
python3 scripts/validation/kmp-apple-exchange.py all --reuse-build --replies
~~~

| 来源 | 路径和用途 |
|---|---|
| iOS 工作树的旧版合成包 | output/validation/android/0.9.0/build38、output/validation/android/0.9.0/f09/native 及 output/validation/3.2.0/cross-build37/live-swing.bmandroid |
| Android 工作树本轮生成 | output/kmp-g/exchange 下的 build38、pro、returns、merge-fixtures 和 android-cups.json |
| Apple 本轮导出 | output/kmp-g/exchange 下的 phone 和 pad 目录，各 22 份文件与一份 SHA-256 清单 |
| Android 再次返回 | Android 工作树 output/kmp-g/exchange 下对应的 phone 和 pad 目录，按设备配对，保留输入文件 SHA-256 |
| 验证日志 | iOS 工作树 output/kmp-g/apple 下的 phone、pad 及各自的 -return 日志、测试包和输入清单 |

手机和平板各通过首轮 127 项测试。包括先发与替换、代跑责任、投手责任、自责分、人工复核、更正和旧档回放。两种格式各用已有 20 场接收 8 场，识别新增 5 场、重复 2 场、冲突 1 场。重启后与 Android 合并结果逐场核对 25 个身份、局面和操作 ID。重复导入时识别 7 场重复和 1 场冲突。

Android 接续后，iPhone 和 iPad 各使用本机的 7 份原档，核对对应的 13 份新回传，分别通过 5 项复验。包含 iOS 发起的 17 场、Android 发起的 20 场、两种格式的分投手自责分复核与撤销，以及同分不同操作的挥空记录。挥空记录保留一次更正，重开后从 6 次操作续到 7 次。两轮每台设备共 132 项，均无失败或跳过。

[关联恢复](../../BaseballMaster/MatchLab/SeasonRecovery.swift) 使用独立 JSON 和 C 的 SeasonBook，赛会按来源比赛 ID 恢复，球队对应关系单独校验。缺少本机球队时需要确认，现有归属冲突、不可见比赛或过期预览会阻止写入。该文件仅用于验证，不更改原备份格式。

[岗位测试](../../BaseballMasterTests/MatchLabExchangeTests.swift) 使用进程内权限数据和实际记分入口，验证阵容员、开局未确认、交接中、错误设备、权限过期、比赛关闭、撤权时不能记球。另用现有内存服务替身检查断线重试、保存失败和重复同步。没有操作正式协作服务器，也没有向真实直播间发送数据。

## F、H　整场离线恢复与写入保护

~~~sh
scripts/kmp/build.sh season-play
python3 scripts/validation/kmp-apple-match.py all
~~~

[原生宿主](../../BaseballMaster/MatchLab/OfflineTrialStore.swift) 仅在验证目录持有一份 KMP 原始记录，提交前在同一把写锁下重读权限和磁盘状态。引擎允许写入时，宿主才原子替换同一文件。预览不写，重复确认不重复写。测试用例以外的正式开场和续记路径保持原状。

- [离线整场测试](../../BaseballMasterTests/MatchLabOfflineTests.swift) 在 120 球后结束首个 XCTest 进程，随后以新进程核对原文件摘要，关闭新场开关后继续已有比赛。另验权限撤销、权限代次变化、磁盘空间不足、原件损坏与重试。
- [原版对照](../../BaseballMasterTests/MatchLabComparisonTests.swift) 在独立的内存 GameStore 重走相同输入，不读取或接管试用记录。每段核对 14 个共同字段，包含各投手球数、比分、垒上身份、出局数、好坏球和待确认状态。旧实现与 KMP 的修订编号和改判表示分别核验。
- 路由测试覆盖默认关闭、显式试用、本机旧场、停开新场后恢复、旧读者保护及外来和共享比赛。回退检查器的阳性对照使用共用引擎自回放，受损候选必须拒绝并保留原件。通过此检查不表示已完成跨引擎格式转换。
- 日志、输入指纹、独立进程回执、120 球与终场原始记录及两份逐步轨迹在 output/kmp-season-play/apple 下。模拟器和调试构建的耗时仅供故障排查。真机耗时、正式版本启用、分发和上线另行验收。

本次手机和平板各通过 5 项测试，均跑完 13 段共 305 步。新进程恢复时验证原文件摘要，恢复本身没有多写一次。下表的写入数按测试用例中的分段提交统计，不代表每次投球都已独立落盘。

| 设备 | 开场和恢复进程 PID | 开场写入 | 恢复后写入 |
|---|---|---:|---:|
| iPhone | 3332 → 3471 | 7 | 5 |
| iPad | 4414 → 4637 | 7 | 5 |

第 120 球后为四局上，客队 1 比 0 领先。第 285 球后进入九局下，此时改判并撤回早先的一球，再继续到 300 球确认终场。客队以 1 比 0 获胜，A9 投 141 球，B9 投 4 球，B10 投 155 球。两台设备的同名产物逐字节相同。

| 产物 | SHA-256 |
|---|---|
| 120 球原始记录 | `7c6e1db4493939eae7b1c676498d9ad96f3f5dec94a9ab2dab609e083f25df23` |
| 终场原始记录 | `b9da354f000e54e16daec0a2ab837fce9180f24f40fda338ea739600dc9886f5` |
| 305 步轨迹 | `9f9ca0d0672bfa80ca289ba49c3ef8f3fbb4f76c92640fe342f46607fab3cc84` |

两台设备各自独立跑完原版 GameStore 的 305 步，13 个节点的 14 个共同字段全部一致。另将原版终场 GameState 直接编码送入只读索引，逐条核对 303 次操作、380 个记分事件、381 条比赛日志和 2 次改判记录。索引保留起始检查点、原操作及其事件和日志 ID，未修改试用记录。

## H02、H05　换端与逐次写入

分段测试完成后，另在空白 iPhone 和 iPad 模拟器运行 [Swift 驱动](../../scripts/validation/kmp-recovery.swift)。验证脚本 `python3 scripts/validation/kmp-recovery.py --android-root ../baseball-scorekeeper-android` 调用同一个 OfflineTrialStore，每一步都实际写盘，再提交同一份候选。第 120 球后结束首进程，再启新进程。每台均有 305 次原子写入、305 次重复确认被忽略，测试接收器得到 305 条本地通知。两台的中段和终场文件与先前分段保存的各自原件逐字节相同。Android 记录在模拟器 Swift 中重开，iPhone 和 iPad 记录也分别在 JVM 中重开。见 `output/kmp-season-play/recovery.json`。该接收器只模拟本机通知，未接入线上直播。

以下命令另验证同一宿主能链接到 iOS 设备版共用库。已核对产物为 iOS arm64，最低系统 16.0。未签名、未安装，不能代替在 iOS 16 上运行。

```sh
out="$PWD/output/kmp-season-play/release"
kit="$PWD/output/kmp-season-play/XCFrameworks/release/ScoringKit.xcframework/ios-arm64"
mkdir -p "$out"
xcrun --sdk iphoneos swiftc -O -whole-module-optimization -target arm64-apple-ios16.0 \
  -sdk "$(xcrun --sdk iphoneos --show-sdk-path)" -F "$kit" -framework ScoringKit \
  -Xlinker -no_adhoc_codesign -o "$out/RecoveryReader" \
  BaseballMaster/MatchLab/OfflineTrialStore.swift scripts/validation/kmp-recovery.swift
xcrun vtool -show-build "$out/RecoveryReader"
```
