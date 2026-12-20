# 棒球比赛记录大师 3.3.0 提审材料

适用于含「比赛、球队、赛会、统计、我的」五个入口的 iOS 版本。准备日期为 2026 年 12 月 20 日。应用 ID 为 6802063886，Bundle ID 为 `com.jasonchen.baseballmaster`。

**配套的本地归档为 3.3.0（5）。** 旧的（4）没有独立赛会页。当前先由应用负责人自测，尚未上传 TestFlight 或提交审核。开发测试 IPA 仅供已登记设备安装。确认发布时，使用 Xcode Organizer 中的（5）归档，由负责人自行上传和送审。

## 送审前

- [x] 已核验 3.3.0（5）本地归档和开发包。正式服务已通过 iOS 原生客户端与 Android 签名安装包的双向读写和权限验证。个人赛会可在本机使用。
- [ ] 真机自测时，先保留旧数据并做一份本机备份，核对五个入口、无赛会统计、个人赛会离线创建、不同球队的赛会筛选以及练习结果。测试队已解散，不可用作审核邀请。
- [ ] 在 Xcode Organizer 中核对实际应用名称、版本、构建号、签名和隐私信息，上传后按处理回执选择正确构建。核对真机上 iPhone 与 iPad 的场地、赛会对阵、统计和报告是否与本包一致。
- [ ] 复核支持、营销、隐私页面和后台隐私回答，检查审核联系人、加密申报、定价与区域。确认在线服务的访问说明。如果审核需要体验团队权限，另备有效的审核专用邀请及说明，不提供真实球队数据。

## 填写简体中文资料

[进入 App Store Connect](https://appstoreconnect.apple.com/apps/6802063886/distribution/ios/version/inflight) 后，以后台现有应用的 3.3.0 版本页为准。名称沿用原名称。副标题、关键词和文案为建议稿。

| 位置 | 文件或填写内容 |
| --- | --- |
| 名称 | [应用名称](name-zh-Hans.txt) |
| 副标题 | [棒球慢垒记分、赛会管理与球队统计](subtitle-zh-Hans.txt) |
| 此版本的新增内容 | [更新说明](whats-new-zh-Hans.txt) |
| 宣传文本 | [宣传文本](promotional-text-zh-Hans.txt) |
| 描述 | [完整描述](description-zh-Hans.txt) |
| 关键词 | [半角逗号分隔的关键词](keywords-zh-Hans.txt) |
| 支持网址 | https://baseballmaster.cc/scorekeeper/support.html |
| 营销网址 | https://baseballmaster.cc/scorekeeper |
| 隐私政策 | https://baseballmaster.cc/scorekeeper/privacy.html |
| 截图、标题、搜索结果 | [按设备和位置选择图片](截图索引.md) |
| 审核备注 | 建议粘贴 [英文说明](review-notes-en.txt)，[中文版](review-notes-zh-Hans.txt)供核对。不要放进公开描述。 |
| 审核附件 | 只附 ReviewDemo.zip。内含合成备份 WinterCup.bmbackup，无真实用户数据。若不附样例，删除审核备注中可选附件一节。 |
| 隐私核对 | [隐私与权限清单](PRIVACY-REVIEW.md) |
| 编辑推荐 | [可选推荐稿](编辑推荐.txt)，独立于商店描述和审核备注 |

提交前在后台预览每种设备和图片裁切，按实际发布计划选择发布时间。微信和小红书短片含三维示意，单独用于社交渠道，不作为 App Store 的应用预览视频上传。

文案长度参照 [Apple 平台版本信息](https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information/)。素材包内的 SHA256SUMS.txt 供本地核验。
