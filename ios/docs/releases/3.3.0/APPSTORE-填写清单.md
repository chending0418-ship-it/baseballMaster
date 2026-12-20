# 棒球比赛记录大师 3.3.0 提审清单

[打开 App Store Connect](https://appstoreconnect.apple.com/apps/6802063886/distribution/ios/version/inflight) · [中国区商店](https://apps.apple.com/cn/app/id6802063886)

本机已归档 3.3.0（4），没有上传或提交审核。2026 年 12 月 20 日查到中国区公开版本为 3.1.5。沿用原应用，App ID 为 6802063886，Bundle ID 为 `com.jasonchen.baseballmaster`。若后台已有待处理版本或构建，以实际状态为准，先核对再操作。

## 1. 在 Xcode 中选择归档

打开 Window → Organizer → Archives，选 2026 年 12 月 20 日的 BaseballMaster **3.3.0（4）**。核对[归档记录](Build4-归档与分发.md)后，通过 Distribute App → App Store Connect 上传。等待 Apple 处理完成，再在 3.3.0 的版本页选对应构建。若上传时 Xcode 调整了构建号，请核对上传回执。

请跳过 3.3.0（1）至（3）归档。（4）包含历史比赛统计和练习结果修复，支持在下拉菜单中选择本队赛会，并说明何时使用「合并统计」。用户自行上传并提交审核。

## 2. 填写简体中文版本资料

| 字段 | 填写内容 |
| --- | --- |
| 应用名称 | 棒球比赛记录大师 |
| 副标题建议 | 棒球慢垒记分、赛会与球队统计 |
| 版本 | 3.3.0 |
| 此版本新增内容 | [更新说明](whats-new-zh-Hans.txt) |
| 宣传文本 | [宣传文本](promotional-text-zh-Hans.txt) |
| 描述 | [应用描述](description-zh-Hans.txt) |
| 关键词 | [关键词](keywords-zh-Hans.txt)，保留半角逗号 |
| 营销网址 | https://baseballmaster.cc/scorekeeper |
| 支持网址 | https://baseballmaster.cc/scorekeeper/support.html |
| 隐私政策 | https://baseballmaster.cc/scorekeeper/privacy.html |
| 图片 | 按设备选择 screenshots/iPhone-6.3、screenshots/iPad-13 或独立的 screenshots/iPhone-6.9，各 6 张，按 01 至 06 上传。详见[截图索引](截图索引.md)。 |
| 审核备注 | 建议复制 [英文](review-notes-en.txt)，[中文](review-notes-zh-Hans.txt)供核对。不要放到公开描述。 |
| 登录与联系 | 本机功能无需账号。使用现有审核联系人，检查联系方式可用。共享球队按角色授权。 |
| 可选审核附件 | 素材包内 ReviewDemo.zip 仅含一份合成比赛备份。适合帮助审核人员直接体验赛会。未附加也可以按说明手动建赛。 |

## 3. 提交前核对

- [ ] 上传后再次核对版本、构建号、设备和加密信息，检查图片顺序与预览。不要将整个提审素材包放进审核附件。
- [ ] 对照[隐私核对](PRIVACY-REVIEW.md)检查后台回答、支持网址、现有备案和上架区域。按实际情况确认定价和发布时间。
- [ ] 在准备提交的版本上抽查一局记分、查看对手统计、赛会筛选与备份预览。审核演示使用虚构资料。
- [ ] 由账号持有人决定提交和发布时间，留存上传、提交、审核及上架回执。

[Apple 版本字段](https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information/) · [截图规格](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/) · [提交审核](https://developer.apple.com/help/app-store-connect/manage-submissions-to-app-review/submit-an-app/)
