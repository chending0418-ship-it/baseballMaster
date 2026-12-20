# iOS 3.3.0（3）本地归档

2026-12-20 从 `eb9227758bb198d491465decf44b31fc950e43f4` 的产品源码完成 Release 设备归档。此版包含（2）的统计、练习修复，并支持按参赛球队直接选择赛会。

| 核对项 | 结果 |
| --- | --- |
| 标识与系统 | com.jasonchen.baseballmaster，最低 iOS 16.0，iphoneos27.3，iPhone 和 iPad |
| 构建 | Release，3.3.0，Build 3，含 KMP 统计引擎 |
| 完整性 | codesign 严格校验通过。已放入 Xcode 的 2026-12-20 归档目录，逐文件比对一致 |
| 可执行文件与 dSYM | UUID 均为 8286C49C-AEBB-307F-8D08-A6294AE95173 |
| 可执行文件 SHA-256 | `ac8123c01b1b3690a76e00dd70e8838b493183b4d880b870991ef629cfa67bdb` |
| 隐私清单 SHA-256 | `8bcf4b4a77180019444e26e45588a124f8438ec402e3ab40e22125c58a863f42` |

在 Xcode Organizer 选择 BaseballMaster 3.3.0（3）。未上传、未提交审核、未上架。账号持有人按[填写清单](APPSTORE-填写清单.md)自行办理。已有 TestFlight 安装来自用户反馈，未核实其构建号。

本地归档、审核包和校验记录分别位于本工作树 `output/releases/3.3.0/build3/` 下的 `BaseballMaster-3.3.0-build3.xcarchive`、`BaseballMaster-3.3.0-Build3-AppStore.zip` 和 `verification.json`。模拟器测试使用合成数据，商店图和实际界面截图分开保存。详见[截图索引](截图索引.md)。
