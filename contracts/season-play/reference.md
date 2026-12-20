# F07　九局 300 球只读对照

## 核验结果

2026-12-20 在本机 arm64 JVM 使用 [series.json](series.json) 的九局合成比赛核对旧 Android 和本轮最终 KMP 构建。**开局和 305 次操作后的业务状态一致，13 个分段均符合预期，未解释差异 0。** 终场客队 1∶0。300 球中有 138 个坏球和 162 个判定好球。另有换投、代跑、更正、撤回更正、终场确认各一次。更正和撤回各保留一条审计记录，终场的有效命令和事件各 303 条。

首轮构建做了一次计时，最终构建只核对功能和四球隔离结果。两次长场保留的全部 306 行记录逐项一致，包括每步局面、事件数量和完整规范化状态摘要。终场摘要为 `569778d1c49ee625e0f67006c157e275e26266076ea67e47ec32b7555e0311f3`。

- [Java 对照程序](../../scripts/validation/kmp-long-reference.java) 直接调用旧 Android 业务包 `cc.baseballmaster.core` 的 `MatchEngine.apply`、`correct` 及 `History.commit`。不调用 Android 应用，不读写用户数据库。
- KMP 一侧在同一 JVM 调用 `MatchRecordKt.consume` 取得每步完整状态。另走公开的 `OfflineMatch.evaluate` 分段输入，检查每步 `trace` 与内部计算一致，每段末尾公开 `state` 与内部状态一致，`result` 与 [独立生成的手算预期](../../scripts/kmp/make-series.py) 一致。双方各自构造开局，不从对方的结果设定当前状态。
- 逐步比较完整序列化 Game，包括开局 78 个和后续各 79 个顶层字段、所有可见事件、有效命令、原球 ID 与时间、选手和守备身份、垒位、逐局比分、投打守明细、跑者原投手、登板局、待核、检查点和更正历史。额外比较当前打者与投手 ID。字符串、数组和对象按内容比较，成功后记录 KMP 规范化状态的 SHA-256 供定位，摘要不替代字段断言。
- 旧 Android 现场创建更正审计 UUID 并读取系统时间，KMP 使用确定性身份和逻辑时钟。先检查两侧各自审计 ID 非空且与更正操作一一对应，创建时刻为正且与其显示记录一致。最终核对还要求每条审计的 ID 和时间跨步骤保持稳定。仅在对照副本中把审计 ID 和时间对齐到各自的 `o288`、`o289` 与输入时间，包含更正时的 `updatedAt` 和显示记录中的时间。理由、原始球时间、受影响的操作、原记录、变更摘要和恢复边界均继续比较。

## 分段复核

| 段 | 操作号 | 实投 | 局面 | 本段核对 |
| --- | ---: | ---: | --- | --- |
| firstWalk | 4 | 4 | 一上 | A1 四坏球保送，B9 投 4 球 |
| substitutions | 6 | 4 | 一上 | B10 接替投手，A10 代跑，球数不变 |
| inherited | 18 | 16 | 一上 | 三次后续保送，A10 得分归 B9，客队领先 1∶0 |
| pitch34 | 36 | 34 | 一下 | 首个半局结束，轮到 B1 |
| pitch52 | 54 | 52 | 二上 | 首局结束，轮到 A8 |
| pitch105 | 107 | 105 | 三下 | A9 36 球，B9 4 球，B10 65 球 |
| pitch120 | 122 | 120 | 四上 | 三局结束，A9 累计 51 球 |
| restored | 122 | 120 | 四上 | Android 重新解码原 Game，KMP 新实例仅用 record 恢复，不多写操作 |
| pitch285 | 287 | 285 | 九下 | A9 126 球，B9 4 球，B10 155 球 |
| corrected | 288 | 285 | 九下 | 操作 `o22` 即第 20 球，原看振好球改为挥空。保留首球以来的全部 ID 和投手 |
| reverted | 289 | 285 | 九下 | 撤回后恢复第 20 球原判，保留两次审计 |
| pitch300 | 304 | 300 | 九下 | 三出局后 `regulationHalf` 待确认，A9 累计 141 球 |
| final | 305 | 300 | 已结束 | 终场 1∶0，待确认清空，双方投球出局数各 27 |

球员明细、半局自责和转入只读赛季统计的结果见 [E07](responsibility.md)。本项覆盖旧 Android 核心与 KMP JVM 的离线计算。Swift 原生逐步对照、应用接管写入、云端权限及真机交付另有验收范围。

## 负面演练

仅用前 4 球。Java 核验进程在 macOS 沙箱内执行，策略禁止网络和文件写入。新建临时文件的写探针已被拒绝。父脚本在进程退出后保存结果。

| 注入 | 拒绝码 | 拒绝后验证 |
| --- | --- | --- |
| 重用原操作 ID 并改动投球内容 | `ID_CONFLICT` | 无候选记录、局面、轨迹或部分结果 |
| 将写入权设为无效 | `ACCESS_DENIED` | 同上 |
| 破坏记录校验内容 | `DAMAGED_RECORD` | 同上 |

每次拒绝后重新提交原记录和空操作，KMP 返回同一条 `record` 和原局面。旧 Android Game 的序列化内容在三次拒绝后均逐字不变。这里的网络隔离由沙箱策略提供，未向直播服务发送测试请求。正式应用的写入保护需由相应平台入口独立证明。

另用 JDK 的 `jdeps --ignore-missing-deps -verbose:class -filter:none output/kmp-season-play/libs/scoring-engine-jvm.jar` 检查最终构建。以 `cc.baseballmaster.scoring.` 开头的 184 个源类共有 4,221 对不同的直接类引用。目标未命中旧 Android 核心 `cc.baseballmaster.core.`、Android 与 AndroidX、`java.io.`、`java.net.`、`java.nio.file.`、`kotlin.io.`、`javax.net.`、`okhttp3.` 或 `io.ktor.`。此检查只涵盖 JAR 内可静态识别的直接依赖，不覆盖宿主行为或第三方库的间接调用。

## 本机测量口径

只对首轮构建计时一次，OpenJDK 25.0.3、arm64、最大 Java 堆 768 MB。每步依次计时并累计，旧 Android 调用合计 2,931.341 毫秒，首轮 KMP 调用合计 165.990 毫秒。旧路径含命令适配、每步完整复制和历史改判，KMP 路径使用归该次重放独占的局面并直接处理普通投球。公开入口的分段重放先于逐步对照执行，不计入两列时间。比较、摘要、文件、编译、UI 和落库耗时不计入。两者复制策略、预热状态和调用边界不同，单次结果不能用来估算手机端的提速比例或最终构建耗时。

| 本次输入 | SHA-256 |
| --- | --- |
| `series.json` | `9a57d4fcd3414ee85ed24c81bf714083cc55ce316ad054e0657d8bc7f6530223` |
| 原生 `core.jar`，修正读取登板局之前 | `850f23a01d88d42eced464e6b8b89851cf831293996dc238f18976aa66df54a3` |
| 原生 `core.jar`，修正读取登板局后复核 306 个状态及隔离 | `e1a3f92ac6fa8276ca05f3f748e3465916c92913ee1b4c1d232fe81c2beab8fc` |
| 首轮 KMP `scoring-engine-jvm.jar`，含计时 | `0e4e13072463ccb4134d386f5e4e20a7610c29512a566d906a5d7938e72f14d6` |
| 最终 KMP `scoring-engine-jvm.jar`，功能与隔离 | `daf5be5da86b6b1b543ba7eefcc568748b5d0c6c134832b71dc764d35d265fc5` |

## 复现

[启动脚本](../../scripts/validation/kmp-long-reference.py) 复用本地已构建的 JAR 和已有 Kotlin 运行库，不修改两端业务代码或 Gradle 配置。默认读相邻 Android 工作树的 `output/kmp-d/android/build/core/libs/core.jar`、当前工作树的 `output/kmp-season-play/libs/scoring-engine-jvm.jar` 和 `output/cache/kmp-gradle/caches/modules-2/files-2.1`。可用 `--android-jar`、`--kmp-jar`、`--cache`、`--jdk` 显式选择。脚本将两份业务 JAR 复制到临时目录，使用本地缓存的 Kotlin 2.5.0 和 kotlinx.serialization 1.9.0 编译并运行对照程序。

```sh
python3 scripts/validation/kmp-long-reference.py --parity-only
python3 scripts/validation/kmp-long-reference.py --protection-only
```

最终构建的长场逐步证据位于 `output/kmp-season-play/reference-parity.json`，四球隔离结果位于 `output/kmp-season-play/reference-protection.json`。首轮证据保留在 `output/kmp-season-play/reference.json`，去掉 `--parity-only` 会重新计时并覆盖它。这些文件均记录实际加载的 JAR 的哈希，受 Git 忽略。遇状态不符时按错误中的步号和字段路径定位，保留首个分歧的原输入与原生裁判依据。
