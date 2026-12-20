# 跨设备交接与补记换投复验

2026-12-20 · [原记分台](live-desk.md) · [iOS 3.3.0](<../../ios/docs/plans/3.3.0 发布功能计划.md#i330-01>) · [Android 1.0.0](<../../android/docs/plans/1.0.0 发布功能计划.md#a100-live>) · [草稿 PR #93](https://github.com/chending0418-ship-it/baseballMaster/pull/93)

## 旧档重放

使用修复前的 `615496a` 编译 Swift 对照程序，按[原始合成样例](../fixtures/android-parity/history/history-lineup-after-missed-pitcher-scoring.json)记一颗坏球、交换二垒手和游击手、记一颗好球，再补记两球之间的换投。第一次保存的局面正确，但阵容指令里仍是原投手。旧版在内存里再次重放、关闭后读档重放都把第 2 球归给了原投手。

| 核对项 | 旧版第二次重放 | 修复后的重放 |
| --- | --- | --- |
| 1 号投手 | 2 球，其中 1 个好球 | 1 个坏球 |
| 12 号投手 | 0 球 | 1 个好球 |
| 现役投手及对应打序位置 | 1 号 | 12 号 |
| 二游交换 | 保留 | 保留，4 号守游击、6 号守二垒 |

新更正把实际执行的阵容和当时的局面一起保存。旧档只在更正记录能证明是同一条未改动的阵容操作时恢复原意。无证据、操作不符或投球明细被改动而重放不符时，继续拒绝写入。明确换回原投手按实际选择处理。没有重写旧备份、批量迁移比赛或更改备份格式。

本轮使用的旧版 Swift 合成文件为 `missed-pitcher.bmbackup`，SHA-256 为 `5260c1d8af2fa3a21e8aad9ee5b87be98a03bac06ea958b0711997bdeff26def`。iPhone 模拟器通过原生备份读取和逐球校验，重放后逐字节核对原文件。另用新建比赛验证重开、续记界外球和撤回补记，撤回后 3 球归原投手，二游交换保留。

从 109 组样例取得 598 帧和 489 次动作。对照 Swift 二次重放、Kotlin 本机重放、Kotlin 对 Swift 日志重放和来源导入四个环节，各核对 488 次。全部通过，已删除原来允许跳过一次差异的例外。另保留[其他旧样例的限制](validation.md)，不把这批结果推广到全部历史备份。

Android 允许原来只有一个数字背号的球员补写完全相同的数字文字，保留「07」与「7」的差异。只在开场日志的其他字段完全相同、时间戳解码成相同有限 Double 时兼容不同十进制写法。新旧备份均可保留原件。输入错误号码、多值标签、相邻时间值或改变的日志内容时，仍按来源保护检查处理。

## 交接范围

每轮在本机启动独立的内存服务，使用临时球队和合成比赛。Apple 使用普通工程的 GameStore 与球队服务客户端，Android 使用普通调试包、仪器测试和 Room。全部为模拟器。未连接生产账号和线上球队，未使用实体设备。界面、服务端、发布版本和签名配置没有改动。

| 组合 | 场景 | 观察到的结果 |
| --- | --- | --- |
| iPhone 17 Pro 与 iPad Pro 11 英寸 M5 | 分别由手机和平板开局，实际交出并接回同一场 | 临场代跑得 1 分，接手方记 1 坏，原设备取回后记 1 好。原操作、事件及日志前缀不变。两次交接均验证本机不能继续记球、旧设备提交旧局面被拒绝。 |
| iPhone 与 Android 手机 | Apple 记分、Android 记分、同一球交出再收回 | 三轮分别核对岗位与得分。往返时保留第 4 棒指定打击、投手、临场代跑、暴投和捕手传球失误。Android 模拟接收回执丢失，重新打开 Room 后追加坏球，交回 Apple 记好球。最终 1 分、1 失误、2 坏 1 好。 |
| iPad 与 Android 手机 | 同样三轮 | 两端得分、失误、球数及事件序列一致。 |
| 两台 Android 手机 | 断网后重连、丢回执、先记一球再确认阵容员的换投、换机续记并完赛 | 原投手负责换投确认前的好球，新投手负责随后的界外球。接手端恢复 7 条操作，重开 Room 后追加坏球，确认得 1 分并完赛。 |

其中有真实记分权转移的为五轮，另外四轮验证分工和同步。每轮两端的测试都必须通过。Apple 使用 iOS 26.2 模拟器，Android 手机为 API 31、Pixel 5 尺寸的 ARM64 模拟器。

**双 Android 首轮失败原因。** 确认先发后，Room 写入成功，赛程从「即将进行」移到「正在进行」。原卡片被移除时取消了尚未完成的操作，用户留在首页。两次复现均有原生测试日志，第二次还核对到正在进行的比赛和「继续比赛」。改由 ViewModel 完成岗位领取和确认，避免跳转覆盖另外打开的比赛。复跑通过，未增加补点步骤，未修改 Compose 页面。

## 可折叠设备

带外屏的 7.6 英寸 Android 12 模拟器，每次切换都读取铰链角度与系统提交的姿态，不手工修改窗口尺寸。内屏 1768 × 2208，外屏 884 × 2208。测试按真实控件操作，读取主程序数据库，核对比赛版本、逐球操作 ID、垒位、球数和九名守备，保存 13 份原始画面。

1. 内屏第 11 球满垒，3 坏 1 好。半开、闭合后数据保持。
2. 外屏第 12 球保送得 1 分。撤销回 11 球、恢复至 12 球。展开仍是 1 分。
3. 撤销后改记第四坏球暴投，12 球、2 比 0、一二垒有人。闭合强停，从外屏重开时局面完整。
4. 再展开，连记三个好球。第 15 球，1 出局，比分和垒位保持。

该场景覆盖原记分台。没有推断所有折叠机型、横竖屏、系统多窗口及赛会统计页面都已通过。

## 复验方法

- iOS 工作树运行 `python3 scripts/validation/kmp-live-regression.py --exchange`。需要既有 Build 37、Build 38、G 阶段合成资料。若要检查这次旧档和续记回传，再加 `--legacy-pitcher <旧档路径> --continued-pitcher <Android回传路径>`。两份摘要必须分别出现在 XCTest 日志。
- Android 工作树执行 `scripts/android/verify-live-scoring.sh --exchange --offline`。需已有 SDK 和合成互导档。执行 `BM_SWIFT_LEGACY_REPLAY="<旧档路径>" scripts/android/verify-swift-returns.sh` 生成 `sessions/legacy-pitcher-continued.bmbackup`。未指定旧档时仍会用新样例中的更正前指令复现旧格式。
- iOS 工作树执行 `python3 scripts/validation/kmp-live-handoff.py output/validation/3.3.0/kmp-live/unit/DerivedData/Build/Products/BaseballMaster_iphonesimulator*.xctestrun`。可用 `--group apple`、`phone`、`pad`、`android` 分组。运行前准备好 Android 普通调试包和仪器包，两个工作树保持同一套客户端与测试逻辑。核对安装包和 iOS 主程序摘要，清理专用模拟器和包含临时身份的测试清单。
- Android 工作树执行 `python3 scripts/android/verify-live-fold.py`。使用临时折叠屏，确认铰链、应用、测试包和每阶段原图。各端证据保留在本工作树被忽略的 `output/validation/<目标版本>/kmp-live/`。
