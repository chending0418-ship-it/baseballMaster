# E 至 H · 整场记分、恢复与切换条件

[56 项验收表](validation.md) · [阵容和责任](responsibility.md) · [九局原生对照](reference.md) · [Apple 验证](apple-validation.md) · [D 短段记分](../pitches-d/README.md)

**本页描述独立整场试用文件。** 当前普通构建已在[原有正式记分台](live-desk.md)调用共用判定，继续由平台保存比赛。下文的试用开关和文件路由仅适用于独立测试宿主。只读统计、逐球练习和私有整场试用有各自的构建入口。验证用同一批合成资料，未迁移真实比赛，未改变线上协议。本机试用记录独立保存，不能当作正式备份导入。

## 怎样保证同一场比赛只算一次

1. 宿主核验许可，按 [ScoringRoutes](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/ScoringRoutes.kt) 选唯一写入者。禁用新场后，已经开打的场次保留原路径。只读查询和影子试算没有保存权。
2. 宿主取当前文件、操作序号与记分权代次，交给 [OfflineMatch.evaluate](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/OfflineMatch.kt)。输出为本次逐步结果和候选记录。预览没有可保存记录。取消预览不写盘，过期或冲突要重新取局面。
3. 在宿主写入锁内重读权限与文件，再执行 `checkCommit`。同一步同内容重试不重复提交。旧修订、同 ID 不同内容、权限已变、开局被改或记录损坏时拒绝。只有确认后的候选记录才能原子替换应用私有文件。写失败保留上一个版本。
4. 比分展示、统计与播报消费已确认版本。测试宿主只使用私有存储，另以本机接收器检查成功后的一次通知。没有给演示程序接入线上直播。原生提交阶段的打投守和自责分计算不再叠加到试用结果。
5. 重开时从原始开局和有序操作重放。运行中的检查点只接受同一个实例此前验证过的完整记录，包含 ID 和修订校验。重新启动、内容变化或未命中缓存时从头重放。内存副本隔离可变球员和统计表，原始事件、更正和版本随记录保留。

## 哪些比赛可以接着记

| 输入来源 | 如何读取 | 允许续记和回传的路径 |
| --- | --- | --- |
| 旧本机比赛、升级前已开局 | 原生读取器，按原有资料和版本核对 | 原生。可单独开启只读试算，无权改变原比赛 |
| 新本机，未启用试用 | 原生 | 原生。不能在比赛途中因开关变化换计算方式 |
| 新本机，仅测试宿主启用 | 本机创建的版本 1 记录，绑定开局规则和球员 | 唯一写入者为 `kmp-local`。停止新场后仍可重开，不能导出为正式备份 |
| 试用记录交给旧读者、来源不符、无写权限或文件受损 | 保护原件 | 无写入。使用能识别该版本的宿主，从最后成功保存的原件重开 |
| Apple、Android 正式备份 | 平台先验格式、来源、身份和操作链，导入前预览 | 原生按已支持的格式继续和回传。版本不明、同 ID 不同历史或无法无损续记时保留原件 |
| 已确认共享比赛 | 只读统计按可见范围，排除草稿 | 原生先核对岗位、授权和当前版本，直播只看正式提交 |
| 分工、交接、撤权或过期设备 | 原生核对当前记分权和权限代次 | 过期写入被拒。断网排队、重连及重复回执仍走原生 |
| 未知来源或版本 | 不猜测身份、规则、权限 | 保护原件，不能继续试写 |

`statistics`、`shadow` 和 `localTrial` 独立，缺省关闭。`imports` 和 `shared` 即使传入开启也被列为阻止项。在识别来源之后，原生仍需执行自身全部权限与兼容性检查。这个选择器不授予权限。出现异常先停止新场。兼容读取器必须核对完整事件、责任、日志、历史、统计和下一步状态，`reviewFallback` 只在显式确认且全部相同后返回可复核。它不会自动换引擎、删除原档或覆盖本机比赛。

## 记录与旧档边界

- [MatchHeader 和 MatchRecord](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/rules/MatchRecord.kt) 固定场次、来源、路径、规则版本、开赛毫秒、双方名单、守位与比赛规则。记录格式为 8 个十六进制校验字符、点和 JSON 正文。FNV-1a 用于发现意外破损，权限和来源必须由宿主独立核验。跨端比较按 JSON 类型、键和值以及数组顺序执行，不要求对象键的打印顺序相同。
- 每步带稳定 ID、记分时间和动作。更正、插入、撤回、撤销和新分支保留操作链。重放找出首个失效操作，整批拒绝。支持单批至多 512 步、整场至多 4,096 步、打包记录至多 4,194,304 个 Kotlin 字符。普通投球和简单终场命令复用规则入口，其他判定用同一套完整命令处理。
- 私有开局为双边现役名单加替补和守位的有限格式，不接收独立 DH 和二刀流开局。相关规则在 E 用独立构造的完整局面验证。未覆盖的比赛不能用简化开局替代。
- [HistoryIndex](../../shared/scoring-engine/src/seasonPlayMain/kotlin/cc/baseballmaster/scoring/HistoryIndex.kt) 只读已由平台解码并验证的状态，保留 Apple 检查点、旧前缀、多事件、日志、更正前版本，以及 Android 命令、游标、重做位置和更正边界。历史与逐球命令使用不同的嵌套深度上限。旧资料索引始终不可写。
- 赛会成员及已确认球队关联单独演练。缺映射、同名、冲突或确认前数据改变时先停下复核。独立关系文件不改变原备份格式，未取得关系映射时不能按名称自动覆盖。

## 复验整场

按 [共用库环境](../../shared/scoring-engine/README.md) 建好本机工具与缓存，在 [D 验收](../pitches-d/validation.md) 完成后依次执行。以下命令使用相邻工作树，产物和测试证据一律在各自的 `output/` 内。

```sh
python3 scripts/kmp/make-series.py
BM_KMP_WORKERS=1 scripts/kmp/build.sh season-play --offline
scripts/kmp/run-native-tests.sh season-play
python3 scripts/validation/kmp-long-reference.py --parity-only
python3 scripts/validation/kmp-long-reference.py --protection-only
python3 scripts/validation/kmp-apple-match.py
(
  cd ../baseball-scorekeeper-android || exit 1
  BM_KMP_ROOT="$(cd ../baseball-scorekeeper && pwd)" scripts/android/verify-season-play.sh --offline --emulator
)
python3 scripts/kmp/compare-season-play.py --android-root ../baseball-scorekeeper-android
python3 scripts/validation/kmp-recovery.py --android-root ../baseball-scorekeeper-android
```

[独立手算脚本](../../scripts/kmp/make-series.py) 复核 [series.json](series.json)。[三端对照](../../scripts/kmp/compare-season-play.py) 检查 13 个分段、305 个操作、三端 6 份记录、重启前后进程与写次数、Swift 的 14 个公共字段及旧 Android 对照。[换端读取](../../scripts/validation/kmp-recovery.py) 让 JVM 读 iPhone 和 iPad 文件、模拟器中的 Swift 读 Android 文件，核对 120 球处继续一球和终场重开。副本仅用于验证相同私有记录在不同运行时的兼容性。原生包导入和权限见 G 验收，两类测试不可相互替代。
