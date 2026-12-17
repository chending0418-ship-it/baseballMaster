# iOS 3.1.5 Build 3 本地归档

2026-12-09。使用本发布分支提交 `94a570cc7add`，按此前已上传 Build 1、2 的记录选用 Build 3。Xcode 27.2（27B52）以 Release、generic/platform=iOS 归档，构建时显式指定版本与构建号，工程默认值保持原样。本次未向 App Store Connect 上传、验收或提交审核。

| 交付 | 实际核对 |
| --- | --- |
| [Xcode 归档](../../../../output/releases/3.1.5/build3/BaseballMaster-3.1.5-build3.xcarchive) · [便携 ZIP](../../../../output/releases/3.1.5/build3/BaseballMaster-3.1.5-build3.xcarchive.zip) | 3.1.5（3），com.jasonchen.baseballmaster，arm64，支持 iPhone 与 iPad，最低系统 16.0。归档使用自动开发签名，隐私清单通过检查。dSYM 与归档二进制 UUID 一致。 |
| [App Store 分发 IPA](../../../../output/releases/3.1.5/build3/local-appstore-export/BaseballMaster.ipa) | 以 app-store-connect 方式、export 目的地本地导出成功。解包复核仍为 3.1.5（3），Apple Distribution 签名及 App Store 描述文件，未包含测试设备列表，调试权限为 false。严格签名验证通过，导出后二进制仍匹配 dSYM。 |
| [校验值](../../../../output/releases/3.1.5/build3/SHA256SUMS.txt) · [机器回执](../../../../output/releases/3.1.5/build3/archive-receipt.json) | 归档压缩包和 IPA 均完成 ZIP 完整性及 SHA-256 检查。 |

本轮未进行 App Store Connect 构建处理、Apple 在线提交验证或生产共享报告联调。恢复分发前仍按版本计划核对生产报告服务和审核资料。
