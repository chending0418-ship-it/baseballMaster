# 棒球比赛记录大师 · iOS 当前入口

更新于 2026-12-17。本文件是 iOS 唯一现行状态入口。

| 项目 | 当前依据 |
| --- | --- |
| 3.2.0 开发中 | [草稿 PR #89](https://github.com/chending0418-ship-it/baseballMaster/pull/89) · [iOS 3.2.0 发布功能计划](<plans/3.2.0 发布功能计划.md>) 承接原 3.1.6，按[Android 0.9.0 计划](<https://github.com/chending0418-ship-it/baseballMaster/blob/e517f9a98e52ba2ff2493c2817acb2c9100e1084/android/docs/plans/0.9.0%20发布功能计划.md>)对齐。首批实现同球连续进垒、先发投手与 DH 分列、备份合并预览及部分得分判定。首轮本地回归 419 项（含 iOS 双机），iPhone 界面 5 项、iPad 界面 1 项通过。[Android 0.9.0 独立开发 PR #88](https://github.com/chending0418-ship-it/baseballMaster/pull/88) 的 10 个合成局面对照通过。首轮联调已用 Android 签名 Build 36 验证投手与 DH、代跑、同球得分及两端交接续记。[备份迁移](<plans/3.2.0 发布功能计划.md#i320-file-test>) 已支持 Android 本机已开赛、已结束及赛程合并、改判接续、身份确认和失败回滚，普通投球文件往返通过。[Build 37 联调](<plans/3.2.0 发布功能计划.md#i320-build37>)已验证双向接续、同球改判、换投与换 DH、20＋8 和独立个人记录，修复了 Android 整机备份回传漏掉个人记录及赛季的问题。iOS 单机 450 项通过，2 项双机跳过。iPad 迁移专项 39 项通过，iPhone 与 iPad 均通过回传界面和两次重启试验。模拟器和合成资料，未做真机验收。iOS 未打包、未上传。 |
| 3.1.5 归档与送审 | 2026-12-09 已生成 Build 3 的 [Xcode 归档、Apple Distribution 签名 IPA 与核对回执](releases/3.1.5/Build3-本地归档.md)。12 月 10 日用户确认 Build 3 已上传并提交 App Store 审核。审核结果和上架状态尚未确认。球队服务已部署，[跨端生产验收通过](releases/3.1.5/共享报告生产验收.md)。 |
| 3.1.4 功能计划 | [3.1.4 发布功能计划](<plans/3.1.4 发布功能计划.md>) 已实现指派、双人记录、赛中补员及中途交接，见[开发 PR #76](https://github.com/chending0418-ship-it/baseballMaster/pull/76)。守备传球布局已按评审图调整。[双机试测指南](releases/3.1.4/双机试测指南.md)。iPhone／iPad 双模拟器代跑得分联调通过；线上双人实录已启用并通过 iPhone／iPad 双模拟器公网验证。3.1.4（1）已上传 TestFlight，13:41 收到 Apple 回执。[测试重点](releases/3.1.4/TestFlight-测试重点.txt)。Android 联调及测试组安装另行跟踪。 |
| 当前发布 | **用户于 2026-11-05 确认：iOS 3.1.2 已通过审核并上架**。2026-11-23 查看 App Store Connect 时已显示 iOS 3.1.3 可分发。未核对该正式版的上架时间和二进制 Build |
| 源码配置 | 工程默认值仍为 3.1.4（Build 1）。3.2.0 在隔离开发分支使用命令行覆盖版本进行模拟器验证，正式 Build 未定。3.1.5 的新发布范围、旧候选及后续整合见[版本计划](<plans/3.1.5 发布功能计划.md>)。 |
| 历史计划 | [3.1.2 发布功能计划](<plans/3.1.2 发布功能计划.md>)；[上版计划](<plans/3.1.1 发布功能计划.md>) |
| 3.1.3 TestFlight 候选 | [3.1.3 发布功能计划](<plans/3.1.3 发布功能计划.md>)。候选分支整合 [PR #67](https://github.com/chending0418-ship-it/baseballMaster/pull/67) 的记分、直播、纠错、统计和滚动改动，以及 [PR #68](https://github.com/chending0418-ship-it/baseballMaster/pull/68) 的[比赛分析与品牌 PDF](plans/比赛分析.md)。整合验收完成。Build 4 加入四垒跑者确认图和守备栏排版调整。用户于 2026-11-17 确认 Build 4 已从 TestFlight 安装，四个主 Tab 仍有卡顿。Build 5 已修正主 Tab 重复刷新与共享比赛的无变化写入，Pro 击球后复用四垒确认图，签名归档已交付，待用户上传及真机复核。线上球队服务已启用比赛分析。 |
| 3.1.3 Build 6 | 已完成 Release 签名归档。11 月 18 日 13:27（北京时间）上海球队服务已启用球队赛程。公网独立记分员和成员身份验证了发布、查看、改期、取消和重试去重。2026-11-18，用户确认已将 Build 6 上传至 TestFlight。Apple 构建处理、测试组分发及真机安装待确认。见[版本计划 I313-11](<plans/3.1.3 发布功能计划.md>) 与[草稿 PR #71](https://github.com/chending0418-ship-it/baseballMaster/pull/71)。 |
| 捕手守备统计 | [3.1.3 的 Build 3](<plans/3.1.3 发布功能计划.md>) 已支持捕手阻杀 CCS 和捕逸 PB 的记分、守备统计与 PDF。 |
| iOS 3.1.5 | **Build 3 已送审。** 范围包括固定转播源修复、投手限额、主屏幕全名和服务器保存的赛后 AI 报告。12 月 3 日追加球队赛程修复，确认双方阵容后先保存，再直接打开本场记录岗位。12 月 6 日已纳入单场文字直播逐人技术统计。记分端发送双方上场球员的打击、投球和失误，观众使用原链接查看。日语版已从本次发布范围剥离，后续版本待定。共享 AI 复盘及配套球队服务已整合进 [#80](https://github.com/chending0418-ship-it/baseballMaster/pull/80)，对应 Android 0.8.7 已接入 [#85](https://github.com/chending0418-ship-it/baseballMaster/pull/85)。12 月 9 日共享报告服务已部署，Android Build 34 已在官网分发。实际 OBS 联调按 12 月 2 日决定跳过。[发布计划与核对结果](<plans/3.1.5 发布功能计划.md>) |
| 语音记分 | 按 2026-12-16 计划无限期搁置，移出本版需求和验收。语音历史记录仅供追溯。共用记分引擎和快垒 DP/FLEX 均未纳入本版。 |
| 3.1.5 送审材料 | 11 月 10 日已上传的 Build 2 含语音。12 月 2 日官网已更新中英文赛后报告隐私说明。共享报告已在生产启用。[官网变更](https://github.com/chending0418-ship-it/baseballmaster.cc/pull/8)[送审清单](releases/3.1.5/APPSTORE-填写清单.md) |
| 发布资料 | [3.1.2 材料入口](releases/3.1.2/README-先看这里.md)、[正式归档证据](releases/3.1.2/ARCHIVE.md)、[开发与验收](releases/3.1.2/DEVELOPMENT.md)；其中按日期保留的“未上传／未上架”为历史阶段 |
| 服务状态 | 上海球队服务于 2026-11-17 启用 `game-analysis`。球队健康检查通过，其他服务未重启。部署和在线验收见 3.1.3 计划 |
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
