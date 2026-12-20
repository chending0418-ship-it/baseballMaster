# 统计与赛会正式入口、历史重放优化

2026-12-20 · [iOS 3.3.0](<../../ios/docs/plans/3.3.0 发布功能计划.md>) · [Android 1.0.0](<../../android/docs/plans/1.0.0 发布功能计划.md>) · [草稿 PR #93](https://github.com/chending0418-ship-it/baseballMaster/pull/93)

## 范围

在原 App 的「统计」页面和「比赛 → 最近比赛 → 全部比赛」接入。用户无须进入单独的验证程序、打开测试开关、重新建队或重录历史比赛。保留原有球场、现场记分控件、平台视觉样式、年度快捷入口和保存路径。此次未改备份格式、服务协议、签名、版本号或更新提醒。仍在开发分支，未合并、部署、上传、审核或分发。

| 实际操作 | 检查结果 |
| --- | --- |
| 从球队列表选仅当过对手的海鹰 | 全部时间 3 场，2 胜 1 负，得 9 分失 6 分。跨年杯 2 场，1 胜 1 负，得 7 分失 6 分。整届仍为 3 场。 |
| 再选日期、模式或场次 | 取相交范围，保留同日双赛的两个来源。取消筛选保留原范围。清空后显示 0 场，恢复全选不丢赛会。日期按比赛当地日计算。 |
| 查球员、击球图、PDF 和分析输入 | 跨年杯林澈 5 打数 2 安打，打率 .400，有 5 个落点。Apple 缩到 12 月 30 日后显示 .500、有 2 个落点。Android 限到 12 月 31 日后海鹰 1 场、得 4 失 1。Android 实际 PDF 核对球队与球员均为跨年杯 2 场。分析验到本地范围和输入，未向线上 AI 发送。 |
| 查看历史或共享比赛 | 比赛当时的阵容、角色与稳定 ID 决定归属。选观赛双方分别计算。共享观赛的归档球队可能只是存储方，不能凭归档身份获得胜负。权限失效时失效旧数据，同来源去重，同名和同背号不自动归并。 |
| 从比赛页批量分组 | 初始空选，全选仅限当前可见范围。选中后可新建或加入赛会。在统计页手选后也可分组。改名、增删场次、转入取消和确认、重启、删除均核对，原比赛保留。赛会按明确选中的来源保存，不自动纳入相邻日期的比赛。 |

赛会和手工身份关联只写本机。Apple 使用应用支持目录下的原子文件，Android 使用应用自己的不备份目录和 AtomicFile。保存前复核旧版关系，防止另一个窗口的修改被覆盖。换机时现有比赛备份仍可用，但不会还原这些分组和关联。关系备份、跨设备合并冲突预览、真实账号联网撤权、正式分享与真机体验单列待验。

## 工程变更

- [共用统计](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/SeasonEngine.kt)提供一次性查询和只读索引。授权范围、球队、比赛内容、赛会或关联变化后重建，切换日期或手选场次可复用。保留原始记录和权限校验。查询在后台执行，过期结果不用于当前界面。
- Apple 由 [SeasonHub](../../BaseballMaster/Season/SeasonHub.swift) 向[原统计页](../../BaseballMaster/StatisticsViews.swift)提供当前快照。Android [原统计页](../../android/app/src/main/java/cc/baseballmaster/scorekeeper/StatisticsScreen.kt)与[全部比赛](../../android/app/src/main/java/cc/baseballmaster/scorekeeper/AllSeasonGames.kt)共享同一来源和赛会管理逻辑。两端仅接入本机授权可见、已确认的共享资料。
- Apple 在内部重放的一条指令完成后，只保留判罚及取消所需的两个近邻状态。只重映射实际命中的标识，重放比较减少中间数组，保存预览不重复保留逐步快照。现场记分可撤销的 30 步未减少。新增长打席、取消与标识一致性测试。
- KMP 和 Android 保持逐条校验。按需复制变化前的打投守数据，避免为普通指令创建整份多余快照。可写球员、统计行和投手责任映射单独复制。Android 本机普通记分沿用当前事务已读且校验过的对象，共享写入与导入保留各自的校验路径。
- iOS 与 Android 分别在既有工作树开发，提交按功能拆分，同步到一条集成分支。两平台计划与 CURRENT 分别更新。原图、安装包、合成备份、测试日志和逐样本计时留在各自忽略的 output 中。原工作区的设计稿目录未纳入提交。

## 验证记录

- 共同规则在 JVM 与 Kotlin/Native 各 164 项通过，两边分别核对 645 份参考状态和 47 项规则断言，差异 0。对照文件由 `scripts/validation/verify-pitch-parity.py` 生成。
- Apple 普通目标使用本地服务和合成旧档，选定 540 项通过，无跳过。其中 14 项为统计、分组和权限范围原生测试。包括旧 Swift 补记换投和 Android 续记后的两份备份回读。另行执行 iPhone 17 Pro Max、iPad Pro 11 英寸 M5 的操作流程，覆盖统计与赛会、旧年度入口、批量选择及 VoiceOver 状态断言。单元套件未包含线上、双机驱动和长期大赛季性能测试。
- Android 默认应用的 364 项核心、149 项应用、68 项球队协作和 10 项直播回环共 591 项通过，无跳过。Debug 与未签名 Release 包检查通过，验证共用源码内容、正常入口、无内置合成资料。手机和折叠屏的测试均用合成 Room 资料和隔离授权目录。
- 资料和权限不变时，Apple 对 6 场比赛的 8 种查询逐一核对完整结果。Debug 下完整构造和复用索引交错各 4 组，每组取单次查询平均数，再取四组中位数，4.71 → 2.10 毫秒（缩短 55.4%）。此项在并行负载下执行，只衡量查询内核，主性能对照另行串行执行。

## 计时

同一设备内交替运行，变化为优化版相对前一版 KMP 的耗时差。负值表示耗时缩短。不同平台的数据和构建配置不同，不做跨平台速度排名。P95 使用排序后向上取整的 95% 分位。每组预热后保留全部有效样本。测量业务操作，不代表触摸到屏幕刷新的延迟。

结果以独立模拟器的前后对照为准。

请在比较时分别保留重放、记一球、撤销和重开数据。

- Apple 用 iOS 26.2 arm64 模拟器、Xcode 27.3、Release 优化并允许 XCTest 访问。iPhone 17 Pro 和 iPad Pro 11 英寸 M5。每次用独立 Core Data 文件，录入 60 球，重开并重放 60 球，校验操作标识、球数与结果。每组预热 1 场，再计 60 次记球和其他操作各 24 次。重放范围为 `previewCorrection(captureStates: false)`。
- Android 用 Android 12 API 31、arm64、Debug、2 核 2 GB 的隔离模拟器，Pixel 5 与 7.6 英寸折叠屏配置。每轮交错安装 8 组，每组预热 8 次后测 12 次。25 球和一次阵容操作后，测第 26 球写入 Room、关闭重开、`History.draft` 重放 27 条操作、补记换投预览与撤销保存。折叠重建另用实际姿态切换测试。
- 计时基线为开发起点 `0f346bf`。Apple 复用已核验的 `3110bc5` 二进制，两个提交的业务源码、工程、构建脚本与共用计算一致。计时候选为 `99ea780`，后续统计界面和投影修正未改动计时路径。探针、应用哈希、每次采样、顺序和设备信息写入本机结果。另与接入 KMP 前的 `d05ccb4` 同机复核，详细值见本地报告。

## 复验入口

使用合成数据和新建的模拟器。先构建再独占机器计时，按顺序执行，避免多台 AVD 和多个编译进程同时挤占内存。以下命令在对应平台工作树执行。历史交换额外需要往期已核验的本地合成包，缺少时应标为未测。

```sh
# Apple
python3 -B scripts/validation/kmp-apple-statistics-live.py
python3 -B scripts/validation/kmp-apple-release.py
python3 -B scripts/validation/kmp-live-regression.py --exchange
python3 -B scripts/validation/kmp-live-timing.py --compare-with <前次两版计时目录> --build-only
python3 -B scripts/validation/kmp-live-timing.py --built <本轮目录>
python3 -B scripts/validation/kmp-live-timing.py --built <本轮目录> --candidate-first --model pad --model phone

# Android
scripts/android/verify-live-scoring.sh --exchange --offline
python3 -B scripts/android/verify-live-statistics.py --device both
python3 -B scripts/android/verify-all-games.py --device both
python3 -B scripts/android/benchmark-live-scoring.py prepare --baseline 0f346bf --candidate HEAD
python3 -B scripts/android/benchmark-live-scoring.py run <新计时目录> --model pixel_5
python3 -B scripts/android/benchmark-live-scoring.py run <另一新计时目录> --model '7.6in Foldable'
```

Apple 主截图在 `output/validation/3.3.0/statistics-live/screens/`，本地总报告在同级 `report/`。Android 原图、界面树、PDF、安装包摘要与姿态回执在 `output/validation/1.0.0/stats-live/`，原始计时在 `output/validation/1.0.0/android-latency/`。测试资料与用户比赛分开。
