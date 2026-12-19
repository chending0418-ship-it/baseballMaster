# D07 逐球规则对照

## 证据范围

本表核验 [KMP 规则层](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules) 的内存命令和 [公共测试](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/rules)。冻结数据全部由合成比赛生成，来源和统计边界见 [A 阶段清单](../scoring-ab/native-baseline.md)。规则依据为[同球补充判定 v1](../play-ruling-v1.md)和 [3.2.0 的局面与反例](<../../ios/docs/plans/3.2.0 发布功能计划.md#i320-05>)。

| 证据 | 原始预期 | 本次核验 | 不包含 |
| --- | --- | --- | --- |
| 旧 Swift 快照 | iOS XCTest 导出，manifest 基线 `40df3d2` | 109 组共 598 个状态，加 3 组逐球种子共 27 个状态 | 当期 Swift 重新导出、旧档整机导入 |
| [Android 同球](../fixtures/ios-320-android-090/README.md) | Android 0.9.0 合成的 10 例 | 每例独立开局，经 setup 重建前态，比较本球前后共 20 个快照 | 10 例之外的 C02 等局面、直播投影、平台备份 |
| 规则断言 | Android 的 Build38PlayDecisionTest、SamePlayActionTest、RunAdjudicationTest 及新增边界断言 | 41 个判定测试和 6 个 D06 边界测试，逐项见下表 | 这些分支没有逐球 Swift 冻结预期，不能算入 645 个快照 |
| 基础换边 | PitchParityTest 的补充测试 | 连续 9 球未挥棒且均判好球，3 出局后切至一局下半，客队下轮从第 4 棒开始，主队仍从第 1 棒开始 | 此项只看测试报告，不额外计算快照或规则标记 |

**2026-12-20 最终核对。** `season-play` 构建使用相同的 Kotlin 源码，JVM 和 Kotlin/Native（iOS 模拟器）各通过 158 项测试。单独读取两端日志后，D07 在每端均核准 645 个快照，逐字段一致。41 个判定和 6 个 D06 边界测试共 47 项全部通过。两端报告的未解释差异均为 0。快照和判定标记来自这批测试，不另加到 158 项中。iPhone、iPad 和 Android 原生入口、UI、持久化、同步及发版分别验收。

## 逐步比较口径

[测试入口](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/rules/FrozenRuleParityTest.kt) 先读 manifest，校验每组文件数、模式和步数。测试只把初态及命令传给引擎，读回实际结果后再取预期逐字段比较。每个普通步骤都经过 GameJson 序列化再读回。文件内步骤编号从 1 开始，0 是初态。

| 组 | 初态 | 后续状态 | 合计 | 主要核对点 |
| --- | ---: | ---: | ---: | --- |
| [scoring](../fixtures/android-parity/scoring/manifest.json) | 30 | 149 | 179 | 三种赛制、打击跑垒、守备、投打责任、撤销重做、限分、再见和重开 |
| [history](../fixtures/android-parity/history/manifest.json) | 6 | 24 | 30 | 补记防守调整与换投、代跑再上、人工复核、恢复及中断 |
| [remaining](../fixtures/android-parity/remaining/manifest.json) | 5 | 28 | 33 | 双换、手改局面、待定球复核、延长和自动跑者 |
| [catalog](../fixtures/android-parity/catalog/manifest.json) | 68 | 288 | 356 | 跑垒及违例目录，67 条显式去向命令额外走一次默认建议路径 |
| [pitch](../fixtures/android-parity/manifest.json) | 3 | 24 | 27 | 教练投球上限、慢垒界外机会、标准棒球的坏球、好球、保送和三振 |
| [same](../fixtures/ios-320-android-090/same-play-cases.json) | 10 | 10 | 20 | A1、A2、B、C01、C04、C06b、C07-relay、C07-tag、C08-one、C08-two |

**645 个快照共 19,613 个顶层字段。** 字段内的对象、数组、数值、布尔值、字符串和空值按完整结构比较。除了下列原生约定，不宽免额外字段、丢失字段或数值差异。

- 598 个状态各比 32 个字段，含局、攻守、球数、出局、棒次与打序、投手、垒位、各局及累计得分、安打和失误、投打守明细、在垒跑者责任、自动跑者、终场和待确认状态。投打守只留非全零行，跑者归属只比仍在垒者，两个跑者集合按 ID 排序。8 个带复核状态的快照另比 `statisticsIncomplete`、`correctionCount`、`clockRunning`。不从缺失值推测这些状态。
- 27 个种子状态各比 9 个字段。垒上球员按本队名单下标表示，空垒为 −1。10 个同球例的前态各比 10 个字段，另验打者 ID。后态各比 11 个字段，含局面、投球与得分等五项增量、三类个人统计、最终去向和事件原文。先核验原命令和分段，再经读档、整球撤销与重做核验最终结果。
- 旧 Swift 普通命令保留缺失的 `earnedRunVersion`，按步号 × 1,000 毫秒设时钟，以文件名和步号确定 ID。复核命令把样例位置绑定到当场事件 ID，历史命令通过 History 执行。种子、同球和判定测试使用固定时钟起点 `1790000000001` 与递增 ID。新规则命令用版本 1，专测旧记录时显式保留旧版本。相同输入分支从同一局面独立执行。
- 旧 catalog 的显式去向和省略去向须生成同样的局面及统计。额外执行的建议分支不增加快照数。旧同球的多态守备字段保留 `cc.baseballmaster.core.RunnerDefenseCredit.*` 名称，序列化兼容性随同核验。

## D01–D07 逐项范围

| 项目 | 可检索的实测路径 | 边界 |
| --- | --- | --- |
| D01 确定性 | [RuleTestSupport](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/rules/RuleTestSupport.kt) 固定 ID 与时间，测试机和模拟器使用同一组命令，历史插入与修订走引擎的逻辑时钟 | 重复、乱序请求等公开入口限制由接口测试负责 |
| D02 开局与轮换 | `hits-standard`、`hits-coachPitch`、`hits-slowPitch`、三种种子、连续三出局、`D06/clock` 和 `D06/reopen` 分别核对十人及九人守备 | 不外推到全部 DH、二刀流和轮转组合 |
| D03 投球与进垒 | `awards-and-ownership`、`dropped-third-strike`、`illegal-slowPitch`、两组 `foul-bunt`、C01–C03 | 未穷举所有球数和跑者组合 |
| D04 击球与判罚 | `hits-*`、`pro-*`、`special-*`、B、C07–C12 | 原选择留在命令，裁定后的实际去向与统计落在事件及局面 |
| D05 跑垒与守备 | `runners`、`catalog`、A、C04–C08 | 区分同球原垒、接应目标、最后去向、个人失误和待核责任 |
| D06 半局与终场 | `run-cap`、`walkoff`、`regulation-reopen`、`remaining-tiebreak`、`third-out-timing-true/false`、C13–C14 及下表六项 | 实测固定时点和显式判罚，不推断设备计时器及提醒 UI |
| D07 重放对照 | 逐步 `BM_PARITY` 与分支 `BM_CASE`，独立脚本再次校验 | 旧样例里没有逐步预期的分支只列单测，保留缺口 |

## 同球和判定逐项表

表中右栏是 `BM_CASE` 的短名。按组和短名可检索 [Build38PlayDecisionTest](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/rules/Build38PlayDecisionTest.kt)、[SamePlayActionTest](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/rules/SamePlayActionTest.kt)、[RunAdjudicationTest](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/rules/RunAdjudicationTest.kt) 和运行日志。每个短名可含多种输入和反例，全部断言通过后才输出一条标记。

| 组 | 实际裁决、差异原因及反例 | 测试短名 |
| --- | --- | --- |
| A | 捕逸后传偏记 E2，改判三垒手漏接转 E5，得分和 PB 各一次。移除后续失误时保留原球和 PB。旧式两笔记录不推断牵制 | `passed-error` `old-entries` `remove-throw` |
| B | 一垒打后 E9 到三垒，打者仍为 1 垒打数。后续本垒打重算责任。与真三垒打、纯失误对照 | `hit-value` |
| C01 | 暴投记在现投手，继承跑者归原投手，另计 E2。无人推进前已传杀则只记本球与 2→5 守备，不加 WP、PB 或盗垒失败。拒绝把安全推进伪作出局 | `inherited` `loose-out` |
| C02 | 满垒第四坏球只强迫推进为 1 分、1 打点。二垒跑者额外得分后为 2 分、1 打点。WP 转 PB 时投手自责从 2 降为 1。移除额外推进恢复普通保送。拒绝重复、无实际推进或错误原垒 | `forced-walk` `change-owner` `remove-extra` |
| C03 | 三振保留，按 WP、PB、传偏或漏接分别计责。一垒有人且不足两出局时打者不能因漏接安全上垒。两出局时可跑，第三出局前未到一垒则取消得分 | `missed-strike` `eligibility` |
| C04 | 盗二后因传偏到三垒计 1 次盗垒和 E2。只到二垒不加失误、WP 或 PB。原本能传杀却漏接，记盗垒失败、捕手助杀及接应失误，无实际出局。拒绝错误目标和同一人传接 | `steal-error` `dropped-steal` |
| C05 | 双盗前跑者被杀时后跑者留二垒且无盗垒，两人成功各记一次。守方不防守按野选，有人出局时拒绝该判法。旧无版本记录保留原统计 | `double-steal` |
| C06 | 回垒被杀与向前被杀区分盗垒失败，1→3→6→3→4 中同一人只记一次助杀。摆脱与失误进垒分开。拒绝错误原垒、重复传接和额外投球 | `rundown` `wrong-runner` |
| **C06b** | 捕手投球后传二垒牵制。二垒跑者因传偏到三垒或得分，责任为 E2，不加盗垒、盗垒失败、打点、出局、PB、WP。未认责先记队失误，确认游击手漏接后个人为 E6，队失误仍为 1。改判保留后续球、球数和事件 ID。拒绝重复补错、界外球或终结打席的投球并入牵制 | `pickoff` `pending` `last-pitch` `reassign` `terminal` |
| C07 | 一垒打后借传到二或抢二被杀，均保留一垒打。触杀记 9 助杀、6 刺杀。下半局二垒打借传后再失误仍保留 2 垒打数。拒绝无路线、断裂推进及重复责任 | `relay-tag` `invalid-legs` `bottom-half` |
| C08 | 两人因同一 E9 推进只计一次，合计 2 分、1 打点。随后同人另一次传偏累计 2 次。改判正常处理恢复 1 分、0 失误。拒绝中间垒位重叠和超越前跑者 | `shared-error` `order` |
| C09 | 6→4→3 转传偏未多进垒记 1 出局、0 失误，本例 1 打点。漏接本可双杀的球记 E3、1 出局、0 打点。完成双杀计两出局。拒绝责任冲突，旧无版本双杀的原打点保留 | `broken-double` `old-rbi` |
| C10 | 牺牲触击或牺牲高飞伴失误，保留牺牲，0 打数、0 出局。正常处理则 1 出局。拒绝无得分的牺牲高飞和缺失误依据的安全上垒 | `sacrifice` |
| C11 | 按投球时判给两垒与按出手时判给两垒得分不同。原始去向写命令，裁定去向写事件。已推进的例外须满足全部条件，拒绝重叠或矛盾垒位 | `award` |
| C12 | 接受捕手妨碍时只记 E2 和强迫推进。保留原击球时只计实际出局、得分。全员已推进则沿用击球结果。拒绝把干扰责任记到外野手 | `interference` |
| **C13** | 两出局后逐人核对触本垒时序，分支分别得 0、1、2 分，打点及自责同步。两人中仅首人先到时只计 1 分。封杀或打者未到一垒取消全部得分。漏踩、提前离垒、强迫申诉替换第三出局，不另加第四个。改判后保留下半局首球。拒绝缺时间判定或申诉垒位错误 | `each-touch` `appeal` `force` `before-first` `timing` `winning-tag` |
| **C14** | 末局下普通三垒打按制胜需要截至 1 或 2 分，安打价值受致胜跑者推进与打者实际到垒限制。越墙本垒打计 3 分、4 垒打数。拒绝非再见局面强填裁定。撤回更正恢复旧记录二垒打的 2 分。若第三出局前制胜分已到，仍优先提示再见确认 | `winning-distance` `old-correction` `home-run`，另见 C13 的 `winning-tag` |
| invalid | 未知自责版本、错误命令上的判定、多个冲突裁决和不适用赛制均拒绝，比较原局面序列化内容确认未变 | `incompatible` |

C02 有两种起点。三次一垒打后第四坏球的累计为 7 球、1 保送、3 安打。三次故意保送后第四坏球的累计为 4 球、4 保送、0 安打。测试分别断言这两个累计，按本次保送增量核对判定，避免误报历史差异。上述命令在本次内存测试中构造，外部 Build 38 档案的独立核对方法见 [A 阶段清单](../scoring-ab/native-baseline.md)。

## D06 新增边界

[InningBoundaryTest](../../shared/scoring-engine/src/commonTest/kotlin/cc/baseballmaster/scoring/rules/InningBoundaryTest.kt) 中拒绝分支检查异常和原局面。成功分支另行核验 JSON 存取和撤销重做。

| 短名 | 测试路径及裁决 |
| --- | --- |
| `run-cap` | 半局限 2 分，两安后本垒打只计 2 分、2 打点，待确认时拒绝新球。确认换边后重设额度，继续后下一支本垒打仍不追加得分 |
| `cap-walkoff` | 末局下限 1 分，触顶且制胜优先再见。仅追平则先确认限分，再确认常规局结束或进入下一局 |
| `extra` | 平分后继续，确认普通延长赛，不自动放人。拒绝提前确认、重复确认和无待放跑者时跳过 |
| `placement` | 一二垒自动跑者，拒绝不合法垒位、打者、对方球员、一人占两垒或一垒放两人。本垒打得 3 分、1 自责。下半局重新放置，跳过则待核 |
| `clock` | 慢垒 1 分钟，暂停不走时。剩 1 毫秒拒绝延长，时间到且平分可确认延长，显式按时限结束则计 60,000 毫秒，无虚构投球 |
| `reopen` | 天气原因手动终场，拒绝非法原因、重复终场和终场后投球。重开保留原垒位及球数，下一球仅加一次 |

## 复现与差异处理

从仓库根执行。JVM 使用 Gradle 报告目录，iOS 测试脚本把 `BM_FIXTURES` 指向同一个冻结目录。以下完整命令需要本机已有 JDK、Kotlin/Native 和可用的 iOS 模拟器运行时。

```sh
python3 scripts/validation/verify-pitch-parity.py --fixtures-only
scripts/kmp/build.sh season-play
scripts/kmp/run-native-tests.sh season-play
python3 scripts/validation/verify-pitch-parity.py \
  --jvm output/kmp-season-play/test-results/jvmTest \
  --native output/kmp-season-play/native-tests.log \
  --output output/kmp-season-play/parity.json
```

1. [清单脚本](../../scripts/validation/verify-scoring-baseline.py) 先校验原 manifest 索引和文件 SHA-256。仅用 `--fixtures-only` 可检查固定预期，不会执行或证明任何引擎。
2. 每步深比较成功后输出 `BM_PARITY|组|文件或例名|步号|字段数|摘要`。摘要是按对象键排序、保留数组顺序的紧凑 JSON 经 UTF-8 编码后计算的 FNV-1a 32 位校验值，只用于核对日志。独立规则测试全部断言通过后才输出 `BM_CASE|组|短名|ok`。
3. [核验脚本](../../scripts/validation/verify-pitch-parity.py) 重新读取冻结 JSON，重算每步的字段数和校验值，各自检查两个运行时，拒绝缺步、重复、未知、受损标记或失败报告。双端都通过后生成包含各步、测试短名和空差异列表的 `parity.json`。本轮报告保存在已忽略的 `output/kmp-season-play/`。如只需独立构建 D，可将两条构建和运行命令的参数改为 `pitches`，同时把三个报告路径改用 `output/kmp-d/`。
4. 一旦出现差异，保留失败日志，按组、文件、步号、字段定位，检查首个分歧前的状态和原命令。先核对版本、动作 ID、时钟、自动去向和手工改判，再对照原生裁定。记录双方实际值、原因和裁决，补充反例，重跑双方。尚未裁决的差异阻止通过，不通过更改冻结结果或扩大字段过滤范围消除差异。
