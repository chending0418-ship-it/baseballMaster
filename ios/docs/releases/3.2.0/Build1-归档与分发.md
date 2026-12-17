# iOS 3.2.0（1）归档与分发

2026-12-18 使用 `c94bd78209f8cff1a12179114b5f54acddcfc2e9` 构建，归档前业务源码和工程无未提交修改。使用 Release 配置，命令行显式指定 `MARKETING_VERSION=3.2.0 CURRENT_PROJECT_VERSION=1`。签名配置、包标识和生产服务不变。

| 核对项 | 实际结果 |
| --- | --- |
| 应用 | 棒球比赛记录大师，`com.jasonchen.baseballmaster` |
| 构建 | iPhone、iPad，最低 iOS 16.0，SDK iphoneos27.3 |
| 归档 | Xcode Archive 成功，已复制到 Organizer 对应日期目录并核对内容与签名 |
| 本地导出 | App Store Connect 模式，Apple Distribution 签名。IPA 解压、严格签名、版本、包标识、分发描述文件和调试权限检查通过 |
| 本地 IPA SHA-256 | `4084367625eeb27a1840d4e6de295e9ec73325a2e8b2ef7b8f9114a7b9cf0897` |
| 文件关联 | 同时声明 iOS 备份、Android 整机备份及球队档案 |
| 导出合规字段 | 归档的 ITSAppUsesNonExemptEncryption 为 false |

工作树 `output/releases/3.2.0/build1/` 保存真实归档、`local-appstore-export/BaseballMaster.ipa`、核验清单和 Xcode 日志。IPA 供 App Store 分发核对。仅向审核或发布流程提供所需材料，不公开分发签名文件和日志。
