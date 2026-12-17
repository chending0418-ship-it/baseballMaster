# iOS 3.2.0（2）归档与分发

## 本次使用 Build 2

2026-12-18 使用 `f385699c5a3005d6eae13a754cb5fa699d3e95bc` 的 Release 配置归档，工程与应用源码在归档前均无未提交修改。使用命令行参数 `MARKETING_VERSION=3.2.0 CURRENT_PROJECT_VERSION=2`。Build 1 为此前本地试导包，未上传。Build 2 包含取消上一结果后按原垒况判罚、打席继续时录入自责分、跨端判罚历史与复核状态校验。

| 项目 | 核验结果 |
| --- | --- |
| Bundle ID | `com.jasonchen.baseballmaster` |
| 设备 | iPhone、iPad，最低 iOS 16.0，SDK iphoneos27.3 |
| Xcode Organizer | 2026-12-18 的 BaseballMaster 3.2.0（2），归档与副本一致，应用签名验证通过，主程序与 dSYM 的 UUID 相同 |
| 归档主程序 SHA-256 | `fd4c7166b39f180f87eb169a25f41ba589d90575951beebb1015b4fceb89798c` |
| 文件关联 | iOS 备份、Android 整机备份及球队档案 |
| 加密字段 | ITSAppUsesNonExemptEncryption 为 false |

工作树归档在 `output/releases/3.2.0/build2/BaseballMaster-3.2.0-build2.xcarchive`。归档、签名文件和日志均留在本机。

## 分发状态

Build 2 归档完成。Mac 锁屏期间，Xcode 无法访问签名凭据，尚未导出分发 IPA 或上传。App Store Connect 需要 Apple 账号本人通过验证。尚无提交审核或上架回执。

## 审核素材

记分、判定、阵容、统计和合并页共 12 张原生截图。6.9 英寸 iPhone 和 13 英寸 iPad 各 6 张，均为无透明通道的原尺寸 PNG。每组两张来自交互测试，另四张来自应用内合成数据。取图时为 3.2.0（1），图中页面与 Build 2 相同。图片和文案位于工作树 `output/releases/3.2.0/BaseballMaster-3.2.0-AppStore.zip`。
