# iOS 3.3.0 与 Android 1.0.0 开发报告

2026-12-20 · [iOS 计划](<../../ios/docs/plans/3.3.0 发布功能计划.md>) · [Android 计划](<../../android/docs/plans/1.0.0 发布功能计划.md>) · [草稿 PR #93](https://github.com/chending0418-ship-it/baseballMaster/pull/93)

**两个版本都在开发中。** 普通开发构建已通过原来的记分台调用共用规则。下列用户影响以安装该构建为前提。没有合入主分支、部署服务、上传商店或替换官网安装包，已安装旧版的用户不会因本轮开发自动获得修复。

## 一、改动与用户影响

| 使用场景 | 现在的行为 | 边界 |
| --- | --- | --- |
| 现场记分 | 继续使用原球场、九名守备、垒位与现有按钮。记一球、撤销、恢复、判罚都沿用原入口。没有引擎选项或迁移操作。 | 共用好坏球、打击、跑垒、得分、第三出局、换边等计算。权限、保存、日志和直播继续走原生流程。 |
| 补记更早的换投 | 后面只调整守位时，不会意外把已换下的投手换回来。重开后再记一球，投球数继续记在接替投手名下。明确再上场的原投手仍可登板。 | 只在更正历史能证明原指令时兼容旧档。无法证明或记录与重放矛盾的档案保留原件，阻止不安全的续写。 |
| 两台设备分工 | 仍由现有赛程入口及授权的记录员交接。接手方恢复原来的比赛、代跑得分、打序和球数。Android 确认先发后直接进入记分台，修复了有时还需在首页再点「继续比赛」的问题。 | 这次验证使用专用模拟器、临时球队及本机服务。真人、实体设备和公网网络质量仍需单独验收。 |
| 查看其他球队、筛选日期或管理赛会 | [独立验证版](../statistics-c/validation.md) 已能查看只做过对手的球队、按日期和赛会交叉筛选、任选多场组成赛会。 | 普通构建没有打开这一组新入口。旧用户现有统计流程保持原样。 |

[原记分台验证](live-desk.md)记录了接入前后 30 对原图及像素差异。本轮 Android 只在 MainActivity.kt 内调整了 ViewModel 的接手流程。该文件从第一个 @Composable 到末尾共 66,243 字节与接入前完全相同。Swift 仅改动历史重放，未改 SwiftUI。截图能说明当时显示的局面，逐球和存储一致性另由[交接与旧档复验](handoff.md)核对。

### 新版本提示

- Android 在首页进入前台时检查[官网](https://baseballmaster.cc/scorekeeper)的安装包链接。同一实例的自动检查间隔至少一小时。官网构建号高于已安装版本及已忽略的版本才显示首页卡片。「暂不提醒」只忽略该构建，「关于 → 检查更新」仍可手动检查。点击后去官网下载。断网、链接冲突或识别失败时不会宣告有更新。见[检查逻辑](../../android/app/src/main/java/cc/baseballmaster/scorekeeper/MainActivity.kt)、[入口](../../android/app/src/main/java/cc/baseballmaster/scorekeeper/ProfileSystemScreens.kt)及[官网识别条件](../../android/core/src/main/kotlin/cc/baseballmaster/core/WebsiteAndroidRelease.kt)。
- iPhone、iPad 暂无通用的应用内新版本提醒。[App Store 默认自动更新，也可手动更新](https://support.apple.com/zh-cn/102629)。遇到服务协议不兼容时已有的升级提示只处理那次错误。本次没有新增提示或向用户发通知。

## 二、开发和 Git 的变化

**记分规则更容易维护了。** 存储、协作和构建仍需要分别维护。仓库没有拆分，也没有创建第二套正式页面。相对正式入口接入前的 `d05ccb4`，仅统计 `BaseballMaster/`、`android/app/src/main`、`android/core/src/main` 和 `shared/scoring-engine/src/commonMain`，26 个文件增加 727 行、删除 3,351 行，净减少 2,624 行。这个口径不含前期的独立试验、测试、脚本与文档，不能当成整个 PR 的代码减量。

| 工作 | 当前维护位置 | 实际影响 |
| --- | --- | --- |
| 两端一致的球数、进垒、得分判定 | [LiveScoring.kt](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules/LiveScoring.kt) | 修改规则和补测试可以在一处进行。iOS 经静态框架调用，Android 由同一份源码编译。仍需分别跑 Swift 和 Kotlin 的原生流程。 |
| Android 记分与更正 | [共用源码](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules/)和[原生适配](../../android/core/src/main/kotlin/cc/baseballmaster/core/MatchEngine.kt) | 原有四个单独的判定文件已移除。普通 Android 构建复用八份规则源。Gradle 为部分源码适配包名及模型，须持续检查生成结果。 |
| iOS 保存、重放和界面 | [GameStore](../../BaseballMaster/GameStore.swift)、[转换层](../../BaseballMaster/LiveScoring.swift)、[历史更正](../../BaseballMaster/HistoryCorrection.swift) | 继续使用 SwiftUI 与 Core Data。普通 Xcode 构建新增 Gradle、JDK 和 Kotlin/Native 依赖。已验证本地构建，未用这次响应测试推断编译速度。 |
| 备份、权限和直播 | 原生存储、来源校验及既有服务 | 不能只改一端就认定双端兼容。此次投手问题同时补了原版 Swift 档、原生 Kotlin 和双端回传验证。 |

**工作区分工保持不变。** iOS 与服务从 `apps/baseball-scorekeeper/` 进入，Android 从 `apps/baseball-scorekeeper-android/` 进入。两者是同一 Git 仓库的两个工作树。共用引擎位于仓库内的 `shared/scoring-engine/`，合成样例保留在 `contracts/`。不需要另建仓库或手工搬运源码。两边的编译文件、模拟器数据和原始证据各自放在忽略的 `output/` 中。

**审查仍有重叠。** [需求 #90](https://github.com/chending0418-ship-it/baseballMaster/pull/90)、[基础 #91](https://github.com/chending0418-ship-it/baseballMaster/pull/91)、[统计 #92](https://github.com/chending0418-ship-it/baseballMaster/pull/92) 的分支头均是 [#93](https://github.com/chending0418-ship-it/baseballMaster/pull/93) 的祖先。四份草稿都以 `main` 为目标。建议以 #93 为当前集成审查入口，按规则、平台、兼容与验证分组看差异。合并策略确认前保留四份草稿。下一项独立功能从已确认的基线开始，避免让更多功能继续叠加在这条分支上。

## 三、尚未完成的版本工作

1. 两端将全队统计、按日期或赛会筛选、多场赛会管理接到普通版本。逐项检查仅当过对手的球队、同名球员、观赛、共享副本去重和报告范围。
2. 让赛会归属与球队身份关联随备份恢复和双向合并。冲突先预览再确认，验证撤销关联、真实账号撤权和历史档案保护。
3. iPhone、iPad 与 Android 实体验收，补最低系统、低性能设备、平板、旋转、系统分享和在线分析。用真实授权账号验证公网中途交接、重连、失权和回传。
4. [发布条件 H04、H06、H07](validation.md) 仍未全部满足。保留旧档和不兼容来源的原生处理。审查、正式版本号与构建号、签名、分发、审核、上架各自确认。
