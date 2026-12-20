# 共用记分引擎 A＋B · 试算接口 v1

本目录只定义合成验证用的输入和期望。客户端正式记分、链接、存储、直播和备份协议保持原样。首轮验收以 [pilot.json](pilot.json) 和 [原生基线](native-baseline.md) 为准。复验步骤见 [共用库](../../shared/scoring-engine/README.md)。

## 使用边界

- 调用者只能传入脱离数据库和网络的值。KMP 的 `ScoringProbe` 不持有可变会话、写入句柄或回调。每个请求从自己的起点重算，App 版本、引擎制品、数据格式版本与记分规则版本分开记录。
- `ping()` 返回 `scoring-ab/1`，`evaluate(input)` 收、发一份 JSON 字符串。版本 `version=1` 仅涵盖下述固定规则及已确认数据。成功返回 `ok=true` 和 `result`，失败仅有 `ok=false` 和 `error`，不回显输入或返回部分得分。
- JSON 对象由调用方编码，键唯一。ID 是区分大小写的非空字符串，最长 128 个 UTF-16 码元，号码 00 和 0 不等价。原始 UUID、打席和事件身份在本机映射，无随机生成和当前时间依赖。上限 1,048,576 个 UTF-16 码元和 12 层容器。
- 本版只接收完整且获准查看的合成数据。宿主负责确认来源与修订、可见版本、身份关联、当地日期、名单与统计完整度。无法确定则留在原生路径并标记待核，不传空值伪装真实的零。除明确标为可省略的键，其他键均为必填，不能以 null 替代缺失。未支持的规则禁止降格提交到本接口。

## stats · 四场跨年杯

`kind=stats`。取样例的 `stats`，按 `statsCases` 逐个替换 `query`。只有请求进入库，`expected` 始终由测试端独立比对。

| 范围 | 字段和约束 |
| --- | --- |
| games | 最多 4096 行，按输入顺序。每行含稳定来源 id、当地 date、away、home、awayRuns、homeRuns、status、observation 和 batting。可选 cup 指已确认的本机赛会映射 |
| 场次 | 时间为已解析的公历 YYYY-MM-DD，按当地自然日比较。主客 ID 不同，得分为 0 至 10000 的整数。status 支持 final、scheduled、inProgress、practice。仅 final 计入，布尔值 observation 为真同样计入 |
| batting | 每行 team 和 player 为复合身份，同场每人一行。hits 与 atBats 为 0 至 10000 的整数，安打不得超过打数。空数组表示没有目标打者记录。试算样例不含未授权或不完整个人数据 |
| query | team、cup、from、to 均可省略。player 必须同时指定 team。日期为包含首尾的交集，未传日期时不限定年份 |
| result | ids 为实际计入的场次，保持首次输入顺序。同源同内容只计一次，冲突拒绝整个请求。未选球队时只返回 ids。选队另回 wins、losses、ties、runs 和 allowed，双方按当场身份独立计算 |
| 球员 | 选人另回 hits、atBats 与 average。合计分子和分母后按千分位整数四舍五入，满值为 1.000，零分母回 JSON null，展示由宿主决定 |

逐项人工基准为乙队全期 3 场得 9 失 6、杯赛 2 场得 7 失 6、日期叠加杯赛只取 g1，杯赛甲 1 胜 1 平、丙 1 负 1 平，全杯去重后 3 场。B7 合并两次出场为 2 安打除以 5 打数，得到 .400。没有直接平均单场打率。

## c02 · 从同一起点重放

`kind=c02`。使用标准棒球、满垒、三坏球、无待定判罚、无半局限分或再见裁剪的检查点。开始时比赛已有累计与本轮增量分开。start 包含 balls=3、strikes 为 0 至 2、按一二三垒排列的 bases 和 batter。四人身份不重叠。operations 有 1 至 64 条，按数组顺序处理。每步使用唯一 id 和 type。

| type | 行为 |
| --- | --- |
| ball | 仅能作为第一球。强迫推进一次。可省略 pitchCase，或指定 fourthBallWP 或 fourthBallPB。pitchAdvances 可省略或为空，均按普通保送处理。额外推进必须声明原因 |
| correct | target 指原始球 ID，以本条 pitchCase 和 pitchAdvances 完整替换判定。均省略表示改回普通保送。从原始满垒起点重算，保留已记的后续好球 |
| revert | target 指最近尚未撤回的更正 ID。恢复上一版有效判定，不增加投球 |
| calledStrike | 仅覆盖下一名打者的一记看振好球。单次调用中最多一球。前一打席已经结束，球数重新起算 |

额外进垒按原始垒位和最终垒位成对传入。原位 0 为击跑员，其余为 1 至 3。终点 4 为本垒。不得重复指定原位、停在强迫位置、后退、重垒或越过前方跑者。强迫挤回计打点，暴投或捕逸的额外得分不加打点。

result.steps 的每行含 id，以及从检查点累计的 pitches、plateAppearances、walks、rbi、runs、wp、pb，当前 balls、strikes、bases 和按先后顺序的 scored。bases 空垒用 JSON null。跨端按实际效果比较，原生事件条数与原始 ID 在各自平台独立核对。

| 样例操作 | 投球增量 | 保送 / 打点 | 得分 / 暴投 | 一二三垒 | 球数 |
| --- | ---: | --- | --- | --- | --- |
| p1 第四坏球暴投 | 1 | 1 / 1 | 2 / 1 | H、R1、空 | 0 坏 0 好 |
| c1 改回仅强迫 | 1 | 1 / 1 | 1 / 0 | H、R1、R2 | 0 坏 0 好 |
| r1 撤回更正 | 1 | 1 / 1 | 2 / 1 | H、R1、空 | 0 坏 0 好 |
| p2 下一球 | 2 | 1 / 1 | 2 / 1 | H、R1、空 | 0 坏 1 好 |

## 拒绝与保留

| 错误 | 含义 |
| --- | --- |
| INVALID_INPUT | 无法解析、字段类型或上限错误、起点身份重复、非法移动或顺序 |
| UNSUPPORTED_VERSION / UNSUPPORTED_KIND / UNSUPPORTED_FIELD | 新版本、新请求或未知字段 |
| UNSUPPORTED_CHECKPOINT / UNSUPPORTED_RULING / UNSUPPORTED_OPERATION | 超出当前试算的局面、判定或操作 |
| DUPLICATE_ID / HISTORY_CONFLICT | 同一请求中操作重复，或更正与撤回的目标不适用 |
| SOURCE_CONFLICT | 同一场来源出现不同事实，交回宿主处理 |

任一失败均不提交、不推送、不擅自丢弃未知原始值。整份相同请求可重复调用，结果相同。真实比赛的人工复核、撤销栈、继承投手、自责分版本、主客角色变化、异地日期回退、跨端接续与正式写入仍按原生路径处理。未覆盖的完整规则需另行扩展接口与样例。
