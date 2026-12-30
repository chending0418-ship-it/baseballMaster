# 棒球比赛记录大师 · Android 当前入口

更新于 2026-12-30。本文件是 Android 唯一现行状态入口。

**下一次常规更新 · 已排期**　[历史比赛完整同步与自动续传](<plans/下一版 发布功能计划.md#android-next-history>) 为必带项。开工先核对本地分支 `codex/android/history-recovery-20261230`，打包前核验候选版本。修复已独立验收，尚未合入或发布，版本号待定。

**Android 1.0.0（43）官网正式版。** 2026-12-21 00:16（北京时间）[官网下载区](https://baseballmaster.cc/scorekeeper#download)已恢复 1.0.0。[签名、覆盖更新和验证](releases/1.0.0-Build43-官网正式版.md) · [版本计划](<plans/1.0.0 发布功能计划.md#five-tabs>)。原官网版在本机直接更新，保留比赛。官网的（39）下载继续关闭。

**Android 1.0.0（39）历史撤回记录。** 2026-12-20 16:58（北京时间）[官网](https://baseballmaster.cc/scorekeeper#download)恢复 0.9.0（38）。两个入口、客户端识别来源及四个网页已复核，39 的 APK 和校验文件均返回 404。已安装用户可直接更新到（43）。

**1.0.0（43）分发前验证。** [正式服务与双端验证](../../ios/docs/releases/3.3.0/Build5-球队赛会与双端验证.md) · [版本计划](<plans/1.0.0 发布功能计划.md#five-tabs>)。12 月 20 日 23:29 球队赛会服务上线。签名 APK 在模拟器通过 38 → 43、39 → 43 直接覆盖和公网双向读写。632 项测试及手机、折叠屏调试版回归通过。该阶段官网提供 0.9.0（38），现已更新。

**1.0.0 五入口开发阶段记录。** [赛会与统计](../../contracts/statistics-c/team-cups.md#五个入口) · [版本计划](<plans/1.0.0 发布功能计划.md#five-tabs>) · [PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94)。比赛、球队、赛会、统计、我的。个人赛会离线可用。球队赛会按单支共享球队授权，该阶段仅做本地联调。632 项测试通过，手机与折叠屏完成原生模拟器验证。已构建 Debug 和未签名 Release，未重新开放下载或更新。下面的（42）不含五入口改动。

**1.0.0 五入口功能预览。** [三场比赛，一届赛会](../../docs/design/marketing/ios-3.3.0-android-1.0.0/tournament/README.md)用 Android 手机和折叠屏原生模拟器画面展示球队赛会及对手统计。微信与小红书材料统一留存于 iOS 工作树。尚未投放，未恢复官网下载。

**1.0.0（42）五入口改动前的本地候选。** [下拉菜单与合并统计](../../contracts/statistics-c/team-cups.md) · [版本计划](<plans/1.0.0 发布功能计划.md#cup-menu>) · [PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94)。统计和筛选比赛页用一行菜单列出当前球队参加的赛会。「合并统计」解释重复记录的处理方式，预览按选中的对象计算。手机和折叠屏模拟器验证通过，手机另测 24 个赛会及签名包 39 → 42 直接覆盖。已完成本地签名，未恢复官网分发。

**1.0.0（41）已被（42）替代。** [按参赛球队选择赛会](../../contracts/statistics-c/team-cups.md) · [版本计划](<plans/1.0.0 发布功能计划.md#team-cups>) · [PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94)。统计页直接列出当前球队参加的赛会。切换球队后只保留有效选择，旧分组按已有比赛自动识别。手机、折叠屏模拟器和签名包 39 → 40 → 41 连续覆盖验证通过。未恢复官网分发。

**1.0.0（40）上次本地候选。** [修复与回归](../../contracts/statistics-c/installation-regression.md) · [签名与验证](releases/1.0.0-Build40-统计及练习.md)。使用相同包名与签名轮换链。尚未重新开放下载或更新。

**1.0.0 开发验证。** [最新赛会及身份关联交接](../../contracts/statistics-c/handoff.md) · [功能计划](<plans/1.0.0 发布功能计划.md>) · [双端宣传源稿](../../docs/design/marketing/ios-3.3.0-android-1.0.0/README.md)。两版视频均以产品与 BM 标志定格，未投放。Android 与 Apple 文件支持带入本机赛会分组和已确认的球队、球员关联，预览后手动合并，冲突保留本机。原有球场与页面布局保留。Room 升级到 7。核心、应用和本机服务 621 项通过。手机与折叠屏使用系统选择器，折叠屏双向跨屏强停重开通过。开发阶段沿用预览配置和调试签名。官网曾发布独立签名的 Build 39，现已撤下。

**此前统计和记分台。** [统计、赛会与重放性能](../../contracts/statistics-c/live.md) · [前次记分报告](../../contracts/season-play/development-report.md) · [交接与旧档](../../contracts/season-play/handoff.md)。补记换投后的二次重放已修复，488 次来源导入全部通过。处理了 Android 确认先发后有时停在首页的问题。含 Android 的 7 轮双设备复验均通过，核心、应用及本机服务共 577 项通过。短时对照三轮，每版 144 次，记球至 Room 保存的中位耗时为 8.73 → 8.83 毫秒，实体设备待验。折叠屏模拟器通过展开、半开、闭合、撤销、改判和强停重开，保留原球场。本轮已在原应用接入统计筛选、全部比赛和赛会管理，600 项回归通过。对照开发起点，两轮各用相同的 27 条操作，每设备每版 96 次。手机与折叠屏重放中位耗时分别降低 44.8% 和 53.8%，同进程重开比赛中位耗时分别降低 34.8% 和 39.7%。当时分组和身份关联限本机，后续文件交接见上。

**1.0.0 正式记分台接入 KMP（此前）。** [当前进展](<plans/1.0.0 发布功能计划.md#a100-live>)。Android 默认构建已由原“现场记分”页面调用共用规则。保留九人球场、垒位、操作区、Room 和历史。首次接入的 572 项 JVM 与本机回环测试通过，未跳过。Android 12 临时模拟器通过 6 项仪器测试，含强停续记。8 组接入前后截图除时钟与比赛计时外像素一致。构建仍沿用 0.9.0（38）配置，未分发。此前隔离验证的“正式版保持原状”仅描述当时的状态。

**1.0.0 整场与互导验证（此前）。** [E 至 H 记录](releases/KMP-EH-2026-12-20.md)覆盖离线整场记分、投手责任、重启、两端续记和受保护的回退演练。修复只读导入把换边或手动改局误算为投手登板的问题。已核对 109 组样例、598 帧，当时存在的旧 Swift 换投异常已在后续复验修复。额外原型检查的限制仍保留。该阶段未改动正式记分入口。参见[三端验证](../../contracts/season-play/validation.md)。

**1.0.0 逐球验证（此前）。** [D 阶段](<plans/1.0.0 发布功能计划.md#a100-engine>) 已在隔离 Android 构建验证第四坏球、改判、第三出局和再见安打。默认 53 项、独立 6 项 JVM 测试及 1 项离线模拟器流程通过，覆盖 19 个合成场景并保存 12 张原始截图。详见[三端记录](../../contracts/pitches-d/validation.md)。该阶段仅使用独立验证页。

| 项目 | 当前依据 |
| --- | --- |
| 历史 0.9.0 官网测试版 | 北京时间 2026-12-18 01:58 已发布 [0.9.0 Build 38](https://baseballmaster.cc/assets/android/0.9.0-build38/BaseballMaster-Android-0.9.0-build38.apk)。[官网下载页](https://baseballmaster.cc/scorekeeper#download) · [SHA-256](https://baseballmaster.cc/assets/android/0.9.0-build38/SHA256SUMS.txt) · [发布记录](<plans/0.9.0 发布功能计划.md#website-build38>)。原设备直接覆盖更新，不卸载、不清数据。 |
| 0.9.0 Build 38 | [签名测试 APK](../../output/releases/android/0.9.0/build38/BaseballMaster-Android-0.9.0-build38.apk) 已发布到官网，487 项 JVM 测试通过。Android 12 模拟器通过 20 项连续界面测试及平板尺寸横竖屏复测。从官网 Build 37 覆盖安装后，4 场比赛保留，甲队改判后可续记。[复杂局面与得分判定](<plans/0.9.0 发布功能计划.md#build38>) 已接入计分、历史、直播和双向备份。iPhone 续记后回到原 20 场 Room 库，只接续 C02，其余 19 场及球队不变。另验证 iOS 17 场和原 4 场库接续，多投手部分自责分可留待逐人复核，支持取消上一结果后重算。 |
| 0.9.0 Build 37 | [Build 37 签名测试 APK](../../output/releases/android/0.9.0/build37/BaseballMaster-Android-0.9.0-build37.apk) 在 Android 12 模拟器从 Build 36 覆盖升级。原 4 场只更新甲队，强停后可再记一球。416 项 JVM 测试通过。两种备份均支持合并及逐场确认接续。Swift 核心已核对 14 个回传文件，iOS 端后续已修复个人记录回传并复验。[AN04 / F09 联调交接](<plans/0.9.0 发布功能计划.md#f09-build37>) · [草稿 PR #88](https://github.com/chending0418-ship-it/baseballMaster/pull/88)。 |
| 0.9.0 首轮联调 | [Build 36 签名测试 APK](../../output/releases/android/0.9.0/build36/BaseballMaster-Android-0.9.0-build36.apk) 已从 0.8.8 覆盖升级，原库 156 场保留。391 项 JVM 测试通过。与 iOS 3.2.0 完成换岗、DH、同球失误及交接回传。[联调记录](<plans/0.9.0 发布功能计划.md#cross-320>) |
| 1.0.0 开发验证 · 2026-12-20 | 对应 [iOS 3.3.0](<../../ios/docs/plans/3.3.0 发布功能计划.md#i330-02>)。[KMP A＋B](../../contracts/scoring-ab/validation.md) 后，[C 阶段](<plans/1.0.0 发布功能计划.md#a100-engine>) 在独立构建接入[球队统计](<plans/1.0.0 发布功能计划.md#a100-02>)、[跨年筛选](<plans/1.0.0 发布功能计划.md#a100-03>)及[本机赛会](<plans/1.0.0 发布功能计划.md#a100-04>)。后续[正式入口接入和重放优化](../../contracts/statistics-c/live.md)保留原生统计和原记分台。独立构建当时的 8 项 JVM 和 1 项 API 31 模拟器仪器测试通过，9 张原图覆盖清空恢复与年度统计回退，详见[三端验收](../../contracts/statistics-c/validation.md)。当时默认与验证包均构建通过，原生统计未变，未分发。 |
| 0.8.8 官网紧急修复 | **Build 35**。官网 0.8.7 覆盖升级、原始库留存、长记录读取和异常隔离已通过模拟器验证。已于北京时间 12 月 16 日 20:01 发布至[官网下载](https://baseballmaster.cc/scorekeeper#download)，实际故障设备待验证。[版本计划与安装包](<plans/0.8.8 发布功能计划.md>) |
| 0.8.7 本地签名 | 2026-12-09 已出 Build 34 官网渠道 Release 签名包，从官网下载的 Build 33 覆盖升级后，比赛和球队数据逐行一致，原场次可续记。[产物及升级回执](releases/0.8.7-Build34-覆盖升级.md)。经生产跨端验收，此包已发布至官网。 |
| 0.8.7 生产验收 | iOS 3.1.5 生成 1∶0 完赛报告，Android 0.8.7（34）普通队员在最终签名包直接打开 PDF。正文、18 名球员评价、快照和生成时间完全一致。[版本计划及证据](<plans/0.8.7 发布功能计划.md#website-build34>) |
| 0.8.6 版本验收 | **Build 33**。Android 可管阵容、记局面或接任局面员。已在模拟器实录 iOS 管阵容／Android 记局面、双 Android 换投与交接，以及 iOS → Android → iOS 逐球历史往返。覆盖 Build 32 后保留原有比赛和球队。[版本计划与验收](<plans/0.8.6 发布功能计划.md#android-build33>) · [签名 APK](../../output/releases/android/0.8.6/build33/BaseballMaster-Android-0.8.6-build33.apk) · [微信单图《分工协作记录》](../../output/marketing/0.8.6/wechat/2026-11-24/build33/Android-0.8.6-分工协作记录.png) · [iOS 与 Android 共用微信宣传图](../../output/marketing/ios-3.1.4-android-0.8.6/wechat/iOS-Android-分工协作记录.png) |
| 0.8.7 官网分发历史 | **0.8.7（Build 34）**，北京时间 2026-12-09 15:12 发布。两个 Android 下载入口指向同一包，Build 33 旧直链保留。[官网下载](https://baseballmaster.cc/scorekeeper#download) · [签名 APK](https://baseballmaster.cc/assets/android/0.8.7-build34/BaseballMaster-Android-0.8.7-build34.apk) · [校验文件](https://baseballmaster.cc/assets/android/0.8.7-build34/SHA256SUMS.txt) |
| 0.8.5 验收 | 239 项已逐条登记证据、适用构建及分期。Build 30 完成球队赛程双向联调，Build 31 完成在线比赛分析及四路球队固定 OBS 转播源联调。347 项 JVM 测试通过。按用户要求使用模拟器。[版本计划与实拍](<plans/0.8.5 发布功能计划.md>) · [PR #69](https://github.com/chending0418-ship-it/baseballMaster/pull/69) |
| 0.8.3 维护版 | 共享球队统计、官网更新提醒、可读的 PDF 文件名、共享历史打席标签和紧凑分类切换已交付。覆盖升级和发布证据见 [0.8.3 发布功能计划](<plans/0.8.3 发布功能计划.md>) |
| 无限期搁置 · 2026-12-16 | 语音记分已移出双端需求和验收范围，不指定后续版本。以往安排见[Android 总计划](plans/ANDROID-APK.md)。 |
| 1.0.0 发布 | 用户已于 2026-11-16 确认暂缓。1.0.x 现有实现及历史发布记录按 [PR #58](https://github.com/chending0418-ship-it/baseballMaster/pull/58)、[PR #60](https://github.com/chending0418-ship-it/baseballMaster/pull/60) 追溯 |
| 工程及产物 | Android Studio 打开 `android/`。包名与签名沿用官网 0.8.2，验证与交付产物归本工作树 `output/` |
| 0.8.5 Build 30 球队赛程验收 | 球队赛程对照 iOS 3.1.3 Build 6，两端各自实际发布、改期、取消，并在另一端用普通成员核对。核心和应用 338 项通过。最终 APK、逐项截图与同库流畅度回执见 [Build 30 版本计划](<plans/0.8.5 发布功能计划.md#android-build30>)。 |
| 0.8.5 Build 31 官网构建 | 新增在线分析三种范围和四路球队固定 OBS 源。关联球队开赛自动启用空闲来源，已有比赛需确认切换。347 项 JVM 测试通过，模拟器覆盖 Build 30 保留 48 场比赛和 2 支球队。[验收明细及双端实拍](<plans/0.8.5 发布功能计划.md#android-build31>)。 |
| iOS 3.1.3 功能对齐 | [Android 三项服务接入清单](<plans/0.8.5 发布功能计划.md#ios313-services>)：球队赛程已在 Build 30 完成双向联调，Build 31 新增单场、全年与勾选场次在线分析，以及球队四路固定 OBS 浏览器源。[Build 31 联调及截图](<plans/0.8.5 发布功能计划.md#android-build31>)。 |
| 平台边界 | 双向备份和合并导入恢复开发，见 [0.9.0 计划](<plans/0.9.0 发布功能计划.md#ios320-04>)。正式赛后归档上传仍由 [Android 总计划](plans/ANDROID-APK.md) 跟踪。0.8.3 的正式共享统计使用已有球队服务读取接口 |
| iOS／服务 | [iOS CURRENT](../../ios/docs/CURRENT.md)，共享服务由 iOS／服务工作区维护 |

阶段一文档与契约归位已通过 [PR #49](https://github.com/chending0418-ship-it/baseballMaster/pull/49) 采用。历史归档记录保留在 [维护说明](../../docs/maintenance/2026-11-05-docs-contracts-stage1.md)。

2026-12-09 已备妥[官网与渠道发布材料](releases/0.8.7-渠道发布准备.md)。Android 官网已更新到 Build 34。12 月 10 日用户确认微信和小红书宣传均已发布。
