# D · 共用逐球规则

[三端验收](validation.md) · [逐项判定与冻结样例](parity.md) · [19 组独立验收输入和期望](cases.json) · [整场恢复](../season-play/README.md)

## 接入边界

[PitchEngine](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/PitchEngine.kt) 供 Swift 和 Kotlin 调用。每次从独立初态重算一段操作。程序只提交完整成功的结果。没有数据库、直播、时区库、UUID 生成器或设备时间依赖。独立练习入口不打开当前比赛，关闭练习不会留下比赛。整场版本、检查点和持久化另见 E 至 H。

KMP 的 [rules](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules) 基于现有 [Android 规则](../../android/core/src/main/kotlin/cc/baseballmaster/core) 提取，在 commonMain 编译成同一套 JVM 和 Apple 实现。保留历史类型名、旧命令和操作版本语义。日期调整、时区合法性、在线赛程快照及用户权限由宿主处理。D 阶段以原 Swift 和 Kotlin 路径作独立对照。此后的[正式记分台接入](../season-play/live-desk.md)使用共用判定，仍保留原页面和平台存储。

## 输入

示例为三局上，一出局、满垒、三坏一好。第四坏球发生暴投，二垒跑者额外回本垒。

```json
{
  "version": 1,
  "initial": {
    "mode": "standard", "inning": 3, "innings": 6, "top": true, "outs": 1,
    "balls": 3, "strikes": 1, "bases": [1, 2, 3], "batter": 4, "awayRuns": 1, "homeRuns": 2
  },
  "steps": [{"id": "op1", "at": 1000, "action": "fourthBallWP"}]
}
```

- `initial` 可省略，默认普通棒球一局上第 1 棒。棒次从 1 起，垒包依次为一、二、三垒，0 表示空垒。初始分数放入第一局，不能据此反推先前个人统计。常规和教练投球使用 9 位守备员，慢投垒球使用 10 位，默认一坏一好。可指定 `halfRunLimit`、`coachPitchLimit` 和 `oneExtraFoul`。
- 每一步带非空唯一 ID 和已记录的正整数毫秒，时间不倒退，同一时刻按数组顺序。可带预期 `revision`。内部未带时间的合成命令以局内逻辑时间递增，新增 ID 由修订、游标和本局已有 ID 派生。更正沿用原球身份和时间。
- `action` 可选普通坏球、未挥棒好球、挥空、界外、触身、故意保送、两好球后触击界外、一至三垒安打、本垒打、地滚或飞球出局。另有半局结束、确认、继续、延长赛和重新开启。具体拼写和全部可用字段见 [PitchSeries.kt](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules/PitchSeries.kt)。
- `fourthBallWP`、`fourthBallPB` 表示满垒时原二垒跑者除强迫推进外还得分。仅强迫推进用 `ball`。两出局满垒的 `timingTag` 要求 `before` 明确给出在第三出局前回本垒的原垒位。`[]` 表示无人，缺答不入账，`[2]` 会越过前位跑者，拒绝。`timingForce` 是原一垒跑者在二垒被封杀。
- 高阶判定可用 `command` 代替 `action`，按命令类型检查字段。支持本球初始决定、后续多段推进、守备、三振未接住、盗垒、申诉、判罚、慢垒非法投球等。确有必要时用 `includeState:true` 同时查看原始输入、裁定事件和完整派生局面。练习内球员 ID 为 `away-1`、`home-2` 等，真实个人身份不进入练习。
- 上限为 128 步、1,048,576 个 Kotlin 字符、12 层嵌套。此入口只为短段验证。整场使用 `OfflineMatch`，保留真实操作分支和更正版本。

## 结果和拒绝

`ok:true` 时读取 `result`。例中北岸由 1 比 2 改为 3 比 2，投 1 球，1 次保送、1 打点、1 暴投，下一位是第 5 棒，垒包为 `[4,1,0]`。得分、打点和事件以这一段为统计范围，初始比分计入总比分。终场、平分延长和半局限分分别用 `finish`、`extra`、`half` 提醒。正式终场前需明确确认。

`ok:false` 时没有可替换局面的 `result`。错误含原因、面向用户的文本以及发生错误的步骤下标（从 0 起）。未知版本、矛盾字段、重复操作、时间倒退、失效修订、跑者重垒、缺少先后判定、待确认时继续记球等均不可推进。固定样例的 `expected` 只进入测试，不能用作运行时规则。
