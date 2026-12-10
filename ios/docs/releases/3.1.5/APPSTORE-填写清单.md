# 棒球比赛记录大师 3.1.5｜App Store Connect 填写包

准备于 2026-12-09。简体中文商店沿用既有应用记录和 App ID 6802063886，Bundle ID 为 `com.jasonchen.baseballmaster`。中国区公开商店当天查询为 3.1.4。3.1.5 的旧 TestFlight Build 1、2 不包含本次完整范围。

| 字段 | 填写内容 |
| --- | --- |
| 名称 | 棒球比赛记录大师 |
| 副标题 | 棒球慢垒记分、球队共享与统计 |
| 宣传文本 | [复制](promotional-text-zh-Hans.txt) |
| 描述 | [复制](description-zh-Hans.txt) |
| 此版本新增内容 | [复制](whats-new-zh-Hans.txt) |
| 关键词 | [复制](keywords-zh-Hans.txt)，保留半角逗号 |
| 营销 URL | https://baseballmaster.cc/scorekeeper |
| 支持 URL | https://baseballmaster.cc/scorekeeper/support.html |
| 隐私政策 URL | https://baseballmaster.cc/scorekeeper/privacy.html |
| 审核备注 | [英文](review-notes-en.txt)或[中文](review-notes-zh-Hans.txt)，仅供 App Review |
| 截图 | 本工作树 `output/releases/3.1.5/2026-12-09/02-AppStore/screenshots/`，按平台与文件序号上传原始 PNG。iPhone 6.9 英寸和 iPad 13 英寸各 3 张，展示现场记分、赛前阵容和球队统计，全部使用合成数据。 |
| 保留项 | 审核联系方式、备案、地区和定价沿用上版，在后台复核。日语及语音不属于本候选。 |

截图从当前发布分支的 Debug 模拟器直接截取，画面为实际 App 界面。最终签名归档完成后对照三页；如有界面变化再替换。11 月候选的 [artwork.json](artwork.json) 仅供追溯，不要与本包混用。

提交时核对[隐私与权限](PRIVACY-REVIEW.md)，用生产报告服务验证两位授权成员读取同一报告，再选择包含最终改动的新 Build。发布服务、分发与审核均以真实回执另记。本次只准备材料。

[Apple 版本字段](https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information/) · [Apple 截屏规格](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/)

[截图来源、包内版本和审核参考](截图取证.md)。本包未创建正式归档，工程的默认版本不能直接当作送审版本。

随后已生成 [Build 3 归档与本地导出 IPA](Build3-本地归档.md)。2026-12-10 用户确认 Build 3 已上传并提交 App Store 审核。审核结果及上架状态尚未确认。上文的材料准备记录保留原日期口径。
