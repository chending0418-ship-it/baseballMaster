# iOS 3.3.0（1）本地归档

2026-12-20 从 `64ff20b9f19912abb92414dc717458f77e06e824` 的 BaseballMaster Release 目标归档，工作树已跟踪文件无改动。Xcode 27.3，设备目标 generic/platform=iOS，构建参数 `MARKETING_VERSION=3.3.0 CURRENT_PROJECT_VERSION=1`。未改工程的默认版本设置。

| 核对项 | 结果 |
| --- | --- |
| 标识与系统 | com.jasonchen.baseballmaster，最低 iOS 16.0，iphoneos27.3，iPhone 和 iPad |
| 归档检查 | codesign 严格校验通过，归档副本逐文件一致。可在 Organizer 选择 3.3.0（1）。 |
| 可执行文件与 dSYM | UUID 同为 88D49A49-40F1-3A29-A7A8-41D4CB813FAB |
| 可执行文件 SHA-256 | `56c1587e5491e65de2d0b24c325d7198c0a32f447bfa8707bea20d0468683539` |
| 记分与统计 | 设备二进制中核对 ScoringKitLiveScoring、ScoringKitSeasonEngine、ScoringKitPreparedSeason |
| 隐私 | PrivacyInfo.xcprivacy 格式通过，导出合规字段见[核对说明](PRIVACY-REVIEW.md) |
| 文件 | `output/releases/3.3.0/build1/BaseballMaster-3.3.0-build1.xcarchive`，审核材料单独保存在 `output/releases/3.3.0/BaseballMaster-3.3.0-AppStore.zip` |

应用内原生截图从同版模拟器 UI 测试导出，使用合成比赛。iPhone 6.9 英寸与 iPad 13 英寸各 6 张。截图来源和顺序见[截图索引](截图索引.md)。归档含设备目标签名，截图来自模拟器，两者独立核验。

本次仅准备归档和审核资料。尚未执行 App Store 分发导出、上传、审核提交或发布。账号持有人自行提交。构建是否被接受以 Apple 后台为准。
