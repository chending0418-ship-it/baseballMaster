# 记录大师双向备份迁移 · Android 0.9.0 开发交接

2026-12-17 · iOS 3.2.0 [I320-04](<../ios/docs/plans/3.2.0 发布功能计划.md#i320-04>) · Android 0.9.0 AN04 / F09 · [iOS #89](https://github.com/chending0418-ship-it/baseballMaster/pull/89) · [Android #88](https://github.com/chending0418-ship-it/baseballMaster/pull/88)

<a id="build37"></a>

## Build 37 联调结果和复验

2026-12-17 · Android 代码 `50b3245`。下文的 Build 36 交接保留用于定位旧版问题。Build 37 的同球动作、独立 DH、换投、接续已有比赛及两种格式的回传均已用模拟器和原生存储测试复验。iOS 已补齐整机文件中独立个人记录及对应赛季，见 [iOS 联调记录](<../ios/docs/plans/3.2.0 发布功能计划.md#i320-build37>)。

| 物件 | SHA-256 |
| --- | --- |
| Android 0.9.0（37）签名 APK | `f1df26d0bb8c89dba135a885e68c540a954e9dbebdad2c816e55e9701d2eb3ab` |
| Android-0.9.0-Build37-F09-returns.zip | `e37644a4ec7e448460b67ec7ef2603048234bf5b0a18a37af16a1510ea390ab4` |
| 签名 APK 记看振的四场整机备份 native/whole.bmandroid | `b9af86477925394873e4bd23f3e2ebad890726fc6e918b17877785e7c18da859` |
| 签名 APK 记挥空后另导出的 live-swing.bmandroid | `1609c963a6800fb8f647e69a73815c40aa90e8fbc0d346954bb15d8a36e2956a` |
| iPad 在挥空后续记坏球的 04-back-to-android.bmbackup | `b59a2cc60c7570866d73f640791412df322dbec29a58eac58c3a8dddca051d64` |

1. 在 Android 工作树 `output/validation/android/0.9.0/f09/` 核对回传压缩包 SHA-256，再按解压后的 SHA256SUMS.txt 复核 91 个文件。两份补充往返文件在 iOS 工作树 `output/validation/3.2.0/cross-build37/`。均为合成资料。
2. 使用独立 iOS 模拟器，在被测 App 沙盒的 `Documents/Cross37/` 放入回传包的 `native/`、`returns/`、`merge-fixtures/` 三个目录。另把 `native/whole.bmandroid`、[iPad 更正原件](fixtures/ios-320-android-090/ios-resumed.bmbackup) 和补充的 `live-swing.bmandroid` 各复制一份到该目录第一层。缺少外部文件时对应专用用例跳过，仓库中的 [独立记录样例](fixtures/ios-320-android-090/personal-only.bmandroid) 仍可直接测试。
3. 执行 `BaseballMasterTests/AndroidBackupReturnTests` 与 `BaseballMasterUITests/BackupMergeUITests/testAndroid37NativeReturnAndRelaunch`。用例分别校验回传、数据库重开、接续和导出。界面试验应只接续原甲队，取消其他三场。首次重启后 0 坏 1 好，记坏球再重启后 1 坏 1 好、三垒有人、客队 1∶0，保留 5 个操作和 1 次更正。
4. 第二轮在原有四场且刚记挥空的 Android 库中合并 iPad 导出的 04-back-to-android.bmbackup。确认只接续 1 场。重启后再记坏球至 2 坏 1 好，重传同一文件应显示重复。看振和挥空版本各自拥有不同操作，两个版本互传应判为冲突。

## Build 36 原始交接

继续 Android 0.9.0 自己的开发分支。用户要求在保留接收机原有资料的前提下，两端可互相接手本机比赛，包括另一端的改判。先对照下列合成文件复现，再实现、测试，更新 Android 的 CURRENT 和单份 0.9.0 计划，保留后续联调用的导出文件和测试 APK。不要覆盖原签名 Build 36。两端不需要合并对方的开发分支。无需联网服务、共享球队、付费账号或真实球员资料。

### 已发现的 Android 问题

从 Android 功能提交 `5161c94` 单独构建调试程序，在 Android 12 API 31 模拟器上运行原生 Room / GameRepository 测试。每个文件单独建库，调用 `importAppleBackup` 两次，第二次须命中相同来源；选进行中比赛，用原 revision 调用 `pitch(id, PitchAction.calledStrike, revision)`，成功后导出 current 和整机包。此次测试未修改 Android 分支。

| 输入 | 现有结果 | Android 下一步 |
| --- | --- | --- |
| [ios-e9.bmbackup](fixtures/ios-320-android-090/ios-e9.bmbackup) | 可导入。续记在 AppleGameContinuation.kt 第 422 行拒绝 followUps | 按顺序核对击球、跑垒和后续失误，保留一垒安打与三垒跑者，续记后可导回 |
| [ios-seasons.bmbackup](fixtures/ios-320-android-090/ios-seasons.bmbackup) 和 [ipad-seasons.bmbackup](fixtures/ios-320-android-090/ipad-seasons.bmbackup) | iPhone、iPad 各自生成，均能导入 2025 已结束场和 2026 进行中场。带 DH 续记在第 406 行拒绝特殊规则 | 两个文件独立测试。各自换投手、换 DH、再记一球，核对原始和后续统计、棒次与投手责任 |
| [native-games.bmandroid](fixtures/ios-320-android-090/native-games.bmandroid) → [ios-resumed.bmbackup](fixtures/ios-320-android-090/ios-resumed.bmbackup) | Android 建 4 场，iPad 选择甲队场次，落库重启、续记、改判再导出。Android 空库能读取 1 场和 1 次改判，续记仍被第 406 行拒绝 | **优先在原有 4 场的库里试**。甲队一场应为可接续，另 3 场不变，不可建第 5 场。显式确认后写入，重启再记一球 |
| [apple-return.bmandroid](fixtures/ios-320-android-090/apple-return.bmandroid) | 普通比赛已跑通。iPhone 先记坏球，Android 原生引擎续记好球，原始包未变。iOS 读取整机包，选择接续、重启并再记坏球，仍只有一场 | 作为回归基线。内附 original 和 current 均为完整 Apple 备份，篡改外层局面后重算摘要须被拒绝 |

上表两端均使用模拟器和原生持久化、导出代码。Android 测试用独立调试构建和隔离数据库。完整双向场景仍须在 Android 改完后重新走客户端界面和重启流程。

## 实施顺序

1. **可回放的续记。** 检查 `core/.../AppleGameContinuation.kt` 的 checkRules、checkStateShape、操作与事件字段校验，和 `AppleReplayPrototype.kt` 对齐。覆盖普通棒球独立投手和 DH、换投、换 DH、捕逸防守归属、同球分段进垒、原投球、改判链与存量审计。新动作使用持久的操作 ID。保留旧记录全部字段及原始字节，不能删除未知字段来通过校验。遇到暂时无法写回的局面，在预览逐场解释，禁止降级为可写的纯快照。
2. **非空库按场确认。** `app/.../Storage.kt` 的 importAppleBackup 现会因同 ID 拒绝整包。`DeviceMerge.kt` 的 continuation 只提示候选。请在两种后缀共用预览与事务逻辑，区分新增、重复或旧版、可接续、待核对、暂不兼容。默认只选确定新增。依据同场 ID、相同开局、逐球操作和改判前历史证明单向延伸，不能只看 revision、比分、时间或操作数量。两边都改时保留本机并可看双方；同队同日双赛需明确确认。活动比赛必须先退出，再确认更新。
3. **保留身份和资料。** 名称、背号相同只作候选，显式确认并保存球队和球员的对应关系。保留 0 与 00、原始出场快照、退队资料和本机现役名单。独立个人记录按自身 ID 去重。支持只选择部分比赛，禁止将整包中未选的比赛、共享权限、密钥、直播或上传授权带入。预览后若文件或本机变动，停止并要求重看。落库前生成可读的本机恢复副本，比赛、球员、赛季、映射和操作在同一事务内完成。
4. **交回 iOS。** 优先沿用现有 `.bmbackup` v7 或 `.bmandroid` v1–3，按下方约定保留两端可验证的完整历史。若需新增字段或格式，先给出一份不含真实资料的最小样例和字段说明供 iOS 配合。保留 Android 自有整机恢复入口。不要触发线上同步、发布或服务部署。

## 文件和身份校验

- 两端文件均有 JSON 外层和 Base64 payload，checksum 为解码后 payload 的 SHA-256 小写十六进制。Apple 使用 Foundation 参考日期秒数，Android 主要用 Unix 毫秒。UUID 忽略大小写，禁止每次导入重建 UUID。iOS 允许本机比赛和个人记录有可选 `backupLinks: [{sourceID, localID}]`，仅作本机确认过的资料对应信息。外来映射本身不构成授权。iOS 共享比赛上传已排除此字段。
- Android 原生比赛保留 game.id、checkpoint、journal、cursor、historyRevisions 的 previousRecords 和 appliedOperationIDs。iOS 从开局逐条回放并对照棒次、跑者、得分、投手、DH 与统计。双方核对操作 **内容和顺序**，不比较显示文字或原始 JSON 字段顺序。Swift 检查点存于 historyJournal.checkpoint，逐球为 operations，改判前日志为 correctionRevisions[].previousJournal。Android 原生输入派生的 Apple 事件标识和日志标识由 Swift 确定性生成，请在回写时保留。
- 若走 Android 整机包回传已导入的 iOS 来源，appleSources[].gameID 和游戏的 appleSourceID 须指向 appleBackups[].id。id 为原始 `.bmbackup` 整文件的 SHA-256。original 不变，current 为包含新操作的有效完整备份，两个字段均为 Base64。内层和外层的比赛范围、阵容、局面、操作身份和顺序必须一致。原机接收其中一场时，不应隐式导入同包其他场次。需要拆分来源时请提供共同测试样例。
- 甲队原场 UUID 为 `6673a046-0d66-48f9-87ba-efe93e3e0e55`。二垒打后捕逸进三垒，捕手传三垒失误 E2，跑者回本垒得 1 分。iPad 追加一垒安打，因 E9 到三垒，再将 E9 更正为 E8。回传应为 1 局上、客队 1∶0、2 安打、主队 2 失误、三垒有人，3 个操作及 1 次更正，不能把 E9 和 E8 各算一次。另三场包括已结束且有改判、已换投手及 DH、未排阵赛程。
- Swift 端入口见 [读取 Android](../BaseballMaster/AndroidBackupReader.swift)、[原生回放](../BaseballMaster/AndroidGameReplay.swift)、[Apple 回传校验](../BaseballMaster/AndroidSourceReturn.swift)、[共同版本](../BaseballMaster/BackupGameVersion.swift)、[身份](../BaseballMaster/BackupIdentity.swift)和[合并事务](../BaseballMaster/BackupMerge.swift)。

## 交回联调

- 双向都跑“本机 20 场，传入 8 场，其中 5 新、2 重、1 冲突”，最终 25 场。重启、改文件名、重复导入仍为 25 场。补同名同号、换号、同日双赛、各自改判、预览中再记一球、旧版、取消、损坏、写入中断、权限隔离。
- 交回 Android 提交号、版本和实际构建号、测试结果、测试 APK 路径和摘要、上述三个续记场景导出的文件及 SHA-256，逐场列出前后球数、比分、打序、垒况、投手责任、守备失误和更正次数。只用合成资料，联调产物放 Android 工作树的 output。待本对话完成两端复验再勾选共同验收项。

## 合成文件校验

在本目录相邻的 `fixtures/ios-320-android-090/` 下运行 `shasum -a 256 -c backup-sha256.txt`。校验表见 [backup-sha256.txt](fixtures/ios-320-android-090/backup-sha256.txt)。首批六个文件和新增个人记录样例均独立于原同球样例，不改动已有归档或 manifest。
