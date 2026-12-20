# iOS 3.3.0（4）本地归档

2026-12-20 从 `9fe32bcdf575bb68c627338402b8320a1ccb6c10` 的产品源码完成 Release 设备归档。本版沿用（3）的参赛球队判断，赛会改用单行下拉菜单。「合并统计」说明了球队改名、球员重复建档时的用途，预览和解除入口保留。

| 核对项 | 结果 |
| --- | --- |
| 标识与系统 | com.jasonchen.baseballmaster，最低 iOS 16.0，iphoneos27.3，iPhone 和 iPad |
| 构建 | Release，3.3.0，Build 4，含 KMP 统计引擎 |
| 完整性 | codesign 严格校验通过。已放入 Xcode 的 2026-12-20 归档目录，逐文件比对一致 |
| 可执行文件与 dSYM | UUID 均为 A107A0D2-3714-31B8-9AC6-26761294873C |
| 可执行文件 SHA-256 | `89a60742e7f5c59bfe46ed8bdb441dd85d64ddf2cbca92236734c8ad00c3eb06` |
| 隐私清单 SHA-256 | `8bcf4b4a77180019444e26e45588a124f8438ec402e3ab40e22125c58a863f42` |

在 Xcode Organizer 选择 BaseballMaster 3.3.0（4）。未上传、未提交审核、未上架。账号持有人按[填写清单](APPSTORE-填写清单.md)自行办理。已有 TestFlight 安装来自用户反馈，未核实其构建号。

本地归档、审核包和校验记录分别位于本工作树 `output/releases/3.3.0/build4/` 下的 `BaseballMaster-3.3.0-build4.xcarchive`、`BaseballMaster-3.3.0-Build4-AppStore.zip` 和 `verification.json`。模拟器测试使用合成数据，商店图和实际界面截图分开保存。详见[截图索引](截图索引.md)。
