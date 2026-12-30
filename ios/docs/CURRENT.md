# 棒球比赛记录大师 · iOS 当前入口

更新于 2026-12-30。本文件是 iOS 唯一现行状态入口。

**下一次常规更新 · 2026-12-30 已排期**　[历史比赛完整同步与自动续传](<plans/下一版 发布功能计划.md#ios-next-history>) 为必带项。开工先核对本地分支 `codex/ios/history-recovery-20261230`，打包前核验候选版本。修复已独立验收，尚未合入或发布，版本号待定。

| 项目 | 当前依据 |
| --- | --- |
| **3.3.0（5）已上架 · 2026-12-21** | [中国区 App Store](https://apps.apple.com/cn/app/id6802063886) 于北京时间 2026-12-21 14:23:38 发布 3.3.0。12 月 24 日核对 App Store Connect，版本状态为「可分发」，构建为 Build 5。正式版已启用 KMP 现场记分判定及球队、赛会统计。详见[版本计划与上架记录](<plans/3.3.0 发布功能计划.md#app-store-release>)。 |
| 3.3.0（5）归档与服务 · 2026-12-20 | [归档、正式服务与双端验证](releases/3.3.0/Build5-球队赛会与双端验证.md) · [商店材料](releases/3.3.0/tournament/APPSTORE-填写清单.md) · [PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94)。12 月 20 日 23:29 正式服务新增球队赛会，已验证 iOS 与 Android（43）双向读写。Xcode 本地设备归档和登记设备开发测试包已核验。[Android 1.0.0（43）](../../android/docs/releases/1.0.0-Build43-官网正式版.md)已在官网分发。 |
| 3.3.0 五入口材料 · 2026-12-20 | [商店填写清单](releases/3.3.0/tournament/APPSTORE-填写清单.md) · [截图、标题与搜索结果](releases/3.3.0/tournament/截图索引.md) · [微信与小红书](../../docs/design/marketing/ios-3.3.0-android-1.0.0/tournament/README.md)。iPhone 6.3、iPad 13、iPhone 6.9 英寸各 6 张商店图，另含 5 张编辑素材。传播材料含 2 版短片、16 张图及 5 份文案。材料对应（5）。截至 12 月 20 日材料核验时，尚未提交或投放。正式上架情况见本表首行。 |
| 3.3.0 五入口开发版 · 2026-12-20 | [赛会与统计](../../contracts/statistics-c/team-cups.md#五个入口) · [版本计划](<plans/3.3.0 发布功能计划.md#five-tabs>) · [PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94)。比赛、球队、赛会、统计、我的。支持个人赛会、单支共享球队赛会和直接查看参赛队统计。选定回归 562 项通过，iPhone 6.3 英寸与 iPad 13 英寸原生模拟器留存 53 张截图。该阶段仅做本地联调。后续部署见（5），下面的（4）不含本轮功能。 |
| 3.3.0 模拟器验证 | [统计页深色复验](../../contracts/statistics-c/team-cups.md#复验)和记分台截图使用 `--dark`。脚本会等 SpringBoard 稳定后再切换外观。App 和归档不变。 |
| 3.3.0（4）五入口改动前的本地候选 · 2026-12-20 | [赛会下拉菜单和合并统计](../../contracts/statistics-c/team-cups.md)，[PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94)。选队后只占一行，显示赛会数和当前选项。球队改名、球员重复建档时可预览合并统计。已完成[设备归档](releases/3.3.0/Build4-归档与分发.md)、[审核说明](releases/3.3.0/APPSTORE-填写清单.md)和[三种尺寸的统计图](releases/3.3.0/截图索引.md)。截至该次归档，尚未上传或提交审核。正式上架的是（5）。|
| 3.3.0（3）已被（4）替代 | [按参赛球队直接选择赛会](../../contracts/statistics-c/team-cups.md)，[PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94)。已有赛会自动识别，统计页不会把赛会套用在未参赛的球队上。已完成[本地归档](releases/3.3.0/Build3-归档与分发.md)。曾在统计页展开全部赛会。审核清单已更新至（4）。|
| 3.3.0（2）已被（3）替代 | [3.3.0（2）](releases/3.3.0/Build2-归档与分发.md)解决未建赛会时本机与归档副本冲突、练习打开正式比赛结果。无 Build 2 上传、审核或上架回执。|
| 3.2.0 联调 | [iOS 计划](<plans/3.2.0 发布功能计划.md>) · [PR #89](https://github.com/chending0418-ship-it/baseballMaster/pull/89) · [Android 0.9.0 PR #88](https://github.com/chending0418-ship-it/baseballMaster/pull/88)。两项 PR 均已合入 main。[Android Build 38 已在官网分发](<../../android/docs/plans/0.9.0 发布功能计划.md#website-build38>)。已实现同球进垒、先发投手与 DH、非空库双向迁移、组合判定及按半局与投手重建自责分。iPhone 517 项单机测试、iPad 123 项专项、两台 Apple 设备各 23 项界面测试通过。另通过一轮双 Apple 设备交接与三轮混合设备交接。实测和限制见 [Build 38 交接记录](<plans/3.2.0 发布功能计划.md#i320-build38>)。 |
| 3.2.0 分发 | [商店文案与审核说明](releases/3.2.0/APPSTORE-填写清单.md)。[Build 3](releases/3.2.0/Build3-归档与分发.md) 已在 Xcode 归档并核验。双尺寸共 12 张截图。锁屏时无法读取分发签名凭据，尚未上传、提交审核或上架。 |
| 3.3.0 开发验证 · 2026-12-20 | [所有球队独立统计](<plans/3.3.0 发布功能计划.md#i330-02>)，包括只当过对手的球队。支持[按时间或赛会筛选](<plans/3.3.0 发布功能计划.md#i330-03>)和[多选比赛组成赛会](<plans/3.3.0 发布功能计划.md#i330-04>)。对应 [Android 1.0.0](<../../android/docs/plans/1.0.0 发布功能计划.md#a100-02>)。[共用记分引擎](<plans/3.3.0 发布功能计划.md#i330-01>) 以独立构建验证 [只读统计](../../contracts/statistics-c/validation.md)、[逐球判定](../../contracts/pitches-d/validation.md) 和[整场恢复、双向续记及试用开关](../../contracts/season-play/validation.md)。三端模拟器离线重放同一场九局 300 球。[原正式记分台接入](../../contracts/season-play/live-desk.md)已在普通构建使用 KMP 计算，保留原有球场、按钮和原生保存流程。[补记换投修复与交接](../../contracts/season-play/handoff.md)完成模拟器 5 轮交接、4 轮同步。统计、筛选和赛会管理现已进入普通构建，详见[统计接入、回归与重放性能](../../contracts/statistics-c/live.md)。当时选定 540 项通过，随后补测同号代跑与救援投手、安打改判和两份报告。原生界面各完成 3 项。重放 60 球的中位耗时在 iPhone 由 55.32 降到 12.50 毫秒，在 iPad 由 53.37 降到 12.08 毫秒。此前 iPhone 部分写盘与重开操作的 P95 小幅上升。原 [525 项回归及首次测速](../../contracts/season-play/development-report.md)保留作旧记录。[本轮赛会及身份关联备份、跨设备交接与测速](../../contracts/statistics-c/handoff.md)在原生文件合并流程中处理分组和已确认的球队与球员关联。选定 553 项回归通过，iPhone 和 iPad 各读回 8 个文件。记一球、撤销、重做和重开比赛的 P95 分别缩短 72.1%、76.6%、75.7% 和 45.8%。[双端宣传稿](../../docs/design/marketing/ios-3.3.0-android-1.0.0/README.md)已生成，两版视频均以产品与 BM 标志定格，未投放。截至该次开发验证，真机和真实授权仍待验，尚未分发。后续上架结果见本表首行。 |
| 3.1.5 已上架 | 2026-12-09 已生成 Build 3 的 [Xcode 归档、Apple Distribution 签名 IPA 与核对回执](releases/3.1.5/Build3-本地归档.md)。12 月 10 日用户确认 Build 3 已上传并提交 App Store 审核。12 月 18 日查询[中国区商店](https://apps.apple.com/cn/app/id6802063886)，确认版本 3.1.5 于 12 月 10 日上架。球队服务已部署，[跨端生产验收通过](releases/3.1.5/共享报告生产验收.md)。 |
| 3.1.4 功能计划 | [3.1.4 发布功能计划](<plans/3.1.4 发布功能计划.md>) 已实现指派、双人记录、赛中补员及中途交接，见[开发 PR #76](https://github.com/chending0418-ship-it/baseballMaster/pull/76)。守备传球布局已按评审图调整。[双机试测指南](releases/3.1.4/双机试测指南.md)。iPhone／iPad 双模拟器代跑得分联调通过；线上双人实录已启用并通过 iPhone／iPad 双模拟器公网验证。3.1.4（1）已上传 TestFlight，13:41 收到 Apple 回执。[测试重点](releases/3.1.4/TestFlight-测试重点.txt)。Android 联调及测试组安装另行跟踪。 |
| 3.1.2 与 3.1.3 发布记录 | **用户于 2026-11-05 确认：iOS 3.1.2 已通过审核并上架**。2026-11-23 查看 App Store Connect 时已显示 iOS 3.1.3 可分发。未核对该正式版的上架时间和二进制 Build |
| 历史构建配置 | 工程默认值当时为 3.1.4（Build 1）。3.2.0 使用命令行覆盖为 3.2.0（3）。3.1.5 的新发布范围、旧候选及后续整合见[版本计划](<plans/3.1.5 发布功能计划.md>)。 |
| 历史计划 | [3.1.2 发布功能计划](<plans/3.1.2 发布功能计划.md>)；[上版计划](<plans/3.1.1 发布功能计划.md>) |
| 3.1.3 TestFlight 候选 | [3.1.3 发布功能计划](<plans/3.1.3 发布功能计划.md>)。候选分支整合 [PR #67](https://github.com/chending0418-ship-it/baseballMaster/pull/67) 的记分、直播、纠错、统计和滚动改动，以及 [PR #68](https://github.com/chending0418-ship-it/baseballMaster/pull/68) 的[比赛分析与品牌 PDF](plans/比赛分析.md)。整合验收完成。Build 4 加入四垒跑者确认图和守备栏排版调整。用户于 2026-11-17 确认 Build 4 已从 TestFlight 安装，四个主 Tab 仍有卡顿。Build 5 已修正主 Tab 重复刷新与共享比赛的无变化写入，Pro 击球后复用四垒确认图，签名归档已交付，待用户上传及真机复核。线上球队服务已启用比赛分析。 |
| 3.1.3 Build 6 | 已完成 Release 签名归档。11 月 18 日 13:27（北京时间）上海球队服务已启用球队赛程。公网独立记分员和成员身份验证了发布、查看、改期、取消和重试去重。2026-11-18，用户确认已将 Build 6 上传至 TestFlight。Apple 构建处理、测试组分发及真机安装待确认。见[版本计划 I313-11](<plans/3.1.3 发布功能计划.md>) 与[草稿 PR #71](https://github.com/chending0418-ship-it/baseballMaster/pull/71)。 |
| 捕手守备统计 | [3.1.3 的 Build 3](<plans/3.1.3 发布功能计划.md>) 已支持捕手阻杀 CCS 和捕逸 PB 的记分、守备统计与 PDF。 |
| iOS 3.1.5 | **Build 3 已送审，3.1.5 已上架。** 范围包括固定转播源修复、投手限额、主屏幕全名和服务器保存的赛后 AI 报告。12 月 3 日追加球队赛程修复，确认双方阵容后先保存，再直接打开本场记录岗位。12 月 6 日已纳入单场文字直播逐人技术统计。记分端发送双方上场球员的打击、投球和失误，观众使用原链接查看。日语版已从本次发布范围剥离，后续版本待定。共享 AI 复盘及配套球队服务已整合进 [#80](https://github.com/chending0418-ship-it/baseballMaster/pull/80)，对应 Android 0.8.7 已接入 [#85](https://github.com/chending0418-ship-it/baseballMaster/pull/85)。12 月 9 日共享报告服务已部署，Android Build 34 已在官网分发。实际 OBS 联调按 12 月 2 日决定跳过。[发布计划与核对结果](<plans/3.1.5 发布功能计划.md>) |
| 语音记分 | 按 2026-12-16 计划无限期搁置，移出本版需求和验收。语音历史记录仅供追溯。共用记分引擎和快垒 DP/FLEX 均未纳入 3.2.0。 |
| 3.1.5 送审材料 | 11 月 10 日已上传的 Build 2 含语音。12 月 2 日官网已更新中英文赛后报告隐私说明。共享报告已在生产启用。[官网变更](https://github.com/chending0418-ship-it/baseballmaster.cc/pull/8)[送审清单](releases/3.1.5/APPSTORE-填写清单.md) |
| 发布资料 | [3.1.2 材料入口](releases/3.1.2/README-先看这里.md)、[正式归档证据](releases/3.1.2/ARCHIVE.md)、[开发与验收](releases/3.1.2/DEVELOPMENT.md)；其中按日期保留的“未上传／未上架”为历史阶段 |
| 服务状态 | 上海球队服务于 2026-11-17 启用 `game-analysis`。球队健康检查通过，其他服务未重启。部署和在线验收见 3.1.3 计划 |
| 共享服务 · 2026-12-30 已上线 | [PR #96](https://github.com/chending0418-ship-it/baseballMaster/pull/96) 合并提交 `75a879c`，北京时间 18:07 上线。已验证[历史比赛同步、删除归档、转播和开屏](<plans/3.3.0 发布功能计划.md#service-review-20261230>)及[备份、回退与兼容性](../../collaboration/deploy/verify-service-bundle.md#production-20261230)。本次只发布服务，未更新客户端。iOS 3.3.0（5）上架记录见 [PR #95](https://github.com/chending0418-ship-it/baseballMaster/pull/95)。 |
| 共享服务维护 | [collaboration](../../collaboration/PROTOCOL.md)、[live](../../live/README.md)仍由 iOS／服务工作入口管理 |
| Admin 实时直播 | 「打开观赛页」支持临时直播与共享球队直播。验证与上海生产部署回执见 [PR #50](https://github.com/chending0418-ship-it/baseballMaster/pull/50) |
| Android | [Android CURRENT](../../android/docs/CURRENT.md)，独立版本与发布计划，不在此复制进度 |
| 当前维护 | [文档与契约阶段一](../../docs/maintenance/2026-11-05-docs-contracts-stage1.md)，[PR #49](https://github.com/chending0418-ship-it/baseballMaster/pull/49) 已合入，两个正式工作目录已采用新布局 |
| 共享资料 | [契约](../../contracts/README.md)、[设计与需求](../../docs/README.md)；[历史 3.1.0 计划](<plans/3.1.0 发布功能计划.md>) |

真实旧比赛原件核对等产品遗留继续按本版计划跟踪。上架不自动代表这些事项完成。3.1.5 的签名测试与分发状态见候选版本计划。

本次审查整改及采用边界：[旧 CURRENT 分流与两个工作目录同步步骤](../../docs/maintenance/2026-11-05-stage1-adoption.md)。采用后新增状态写入对应平台的现行入口和版本计划。

本机原有维护工作已保全并恢复：开屏上传修复仍属 [PR #47](https://github.com/chending0418-ship-it/baseballMaster/pull/47)，未部署；证书维护的已执行回执与源码属于 [PR #48](https://github.com/chending0418-ship-it/baseballMaster/pull/48)，保持原已部署／未合并的阶段边界。iOS 正式工作目录中，旧 3.1.0 计划的两项本机进度勾选已迁入其新计划，原始补丁可恢复，不推定其他版本的发布状态。

上海 HTTPS 证书由 Certbot 和专属定时器自动续签。线上校验和回退说明见 [证书维护回执](../../collaboration/deploy/2026-11-05-certificate-auto-renew.md)，代码及回执见 [PR #48](https://github.com/chending0418-ship-it/baseballMaster/pull/48)。

2026-12-09 已完成[简体中文商店材料](releases/3.1.5/APPSTORE-填写清单.md)与双端官网、微信、小红书发布准备。3.1.5 模拟器导出 iPhone、iPad 各三张原始界面图。中国区公开商店当日返回 3.1.4。Build 3 已在本地签名归档。共享报告已部署并经两端实测，Android 已在官网发布。12 月 10 日用户确认微信、小红书宣传均已发布。
