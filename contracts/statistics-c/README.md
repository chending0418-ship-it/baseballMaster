# C · 共用只读统计

[共用库与构建方法](../../shared/scoring-engine/README.md) · [验收记录](validation.md) · [旧赛季基线](legacy.md)

正式应用已接入[球队统计、赛会管理与历史重放优化](live.md)。下述接口保留一次性查询。连续筛选时可使用 `SeasonEngine.prepare` 创建限定到一份授权输入的 `PreparedSeason`，每次仅交付新查询。资料、来源、权限或分组变化即丢弃旧实例。

Swift 通过 ScoringKit 调用 `SeasonEngine().evaluate(input:)`，Android 调用 `cc.baseballmaster.scoring.SeasonEngine().evaluate(input)`。每次传入一份只读 JSON，返回当前查询结果。库不持久化会话、令牌或结果。宿主在查询前判定权限，决定哪些本地比赛和已确认共享版本可用。

## 版本 1 的输入

完整示例见 [season.json](season.json)。A、B、C 分别代表北岸、海鹰和南湾，cup 为跨年杯，B7 为林澈。下例只列一场。省略未知字段，稳定 ID 使用非空字符串。

```json
{
  "version":1,
  "teams":[{"id":"B","name":"海鹰"}],
  "cups":[{"id":"cup","name":"跨年杯","members":["g1"]}],
  "games":[{"id":"g1","source":"g1","revision":1,"access":"local","date":"2026-12-30","zone":"Asia/Shanghai","mode":"baseball","status":"final","observation":false,"away":"A","home":"B","awayRuns":5,"homeRuns":3,"players":[{"team":"B","id":"B7","name":"林澈","number":"7","batting":{"hits":1,"atBats":2},"pitching":{"outsRecorded":3},"fielding":{"errors":0},"points":[{"x":0.4,"y":0.5,"label":"一垒安打"}]}]}],
  "teamLinks":{"oldB":"B"},
  "playerLinks":[{"team":"B","from":"old7","to":"B7"}],
  "query":{"team":"B","cup":"cup","from":"2026-12-30","to":"2027-01-02","mode":"baseball","selected":["g1"]}
}
```

| 字段 | 约定 |
| --- | --- |
| version、games、query | 必填。版本为 1。输入上限为 32 × 1024² 个 Kotlin 字符和 10,000 场，单场查询最多处理 1,024 行球员数据。 |
| teams | 可见球队目录，可含没有完赛的球队。比赛双方补入目录。过滤草稿、失权的共享版本时要同步收窄目录及可用的身份关联。 |
| teamLinks、playerLinks | 仅接收明确确认的稳定 ID 对应关系。球员关联限同一球队。重名、同号及同时开赛都不构成同一身份。不可将一场的主客双方合为一队，或把当场两个出场人归并为一人。 |
| cups | 本机维护的赛会，成员使用比赛来源 source。只保留本轮可见成员。每场至多归属一届，转入须由宿主确认，取消不写入。删除赛会只解除关系。 |
| games[] | 必填 id、access、away、home、status。source 默认 id。revision 为非负整数。access 只纳入 local、confirmed。draft、revoked 会被忽略。同源副本除标识、权限和修订号外须内容一致，否则报冲突。相同内容优先本地副本。宿主先选出已确认版本，库不会按到达顺序或最大版本号覆盖矛盾事实。 |
| 状态与日期 | status 可取 scheduled、inProgress、final、practice。mode 默认 baseball。observation 标识观赛。赛前优先 plannedMs，已赛优先 actualMs，缺首选时间时用另一项。两者均用 Unix 毫秒和比赛当地时区 zone。无时间戳可用历史当地日 date。遇未知时区或无效日保留比赛，不按设备时区猜测，限定日期时不入选。 |
| 比分与记录 | awayRuns、homeRuns 为双方得分。pending 表示待复核条数。incomplete 表示资料不全。coverage 可声明有完整资料的球队 ID。仅有比分时省略 players。有完整终场比分的完赛才计入战绩。 |
| players[] | 按参赛球队提交实际登场者，每人每场一条。team、id 必填。name、number 为字符串。打击、投球和守备的累计字段名沿用 BattingLine、PitchingLine、FieldingLine。缺项省略，已知零才写 0。points 使用 0 到 1 的 x 和 y 坐标及 label。 |

## 筛选和明细

- `query.team` 选择统计视角，省略时查全部可见比赛或整届赛会，各场只列一次，不生成任何球队的胜负。
- `cup`、`from`、`to`、`mode` 与 `selected` 取交集。当地日为 YYYY-MM-DD，含首尾日。主界面切到一届时重置年度限制，仍可在届内限定日期。`selected` 省略表示全选，空数组表示已清空，数组成员为 source。
- `summaryOnly: true` 返回相同的统计和出场来源，省去逐场球员行与击球点。钻入单个球员时用 `detailPlayer` 指定归并后的 ID，并传入同一球队和筛选条件。两项不可同时启用。两项都省略时返回所有明细。

## 返回及失败处理

成功时 `ok` 为 true，数据位于 `result`。失败时仅有 `ok: false` 与 `error`。遇来源、身份、赛会冲突或请求错误时不交付部分结果。宿主可以切回原统计。数据或权限变化后，旧请求的结果不再用于当前视图。

| 输出 | 含义 |
| --- | --- |
| teams、cups、matches | 已收窄权限的目录、赛会及当前条件下可勾选的比赛。每场保留来源、实际使用的记录 ID、版本、主客和可用日期。 |
| selectedIds、ids、excluded | 选中来源、实际计入来源、已选但未计入的原因。未开赛、进行中、练习和缺比分分别列出。 |
| wins、losses、ties、runs、allowed | 从所选球队视角计算的胜负平及得失分。pending 为待复核条数，incomplete 为所选视角明细不足的计入场次。 |
| totals、players | 累计的打投守计数和分项覆盖场数 coverage。球员另有 games、ids、逐场 lines 和带 source 的 points。导出、球员详情、击球图和分析按同一组来源取数，个人范围再限于该人实际出场的比赛。 |

打率、上垒率、长打率、OPS 和守备率从累计计数重算，保留三位小数。沿用现有 sacrifices 字段计算上垒率，OPS 先相加再取舍。没有分母或同类记录所需字段不齐时不返回虚构的比率。投球按出局数累加，5 个出局为 1.2 局，6 个为 2.0 局。缺失项目与已知 0 分开显示。

此接口是本地计算用的临时数据结构。赛会和身份关系没有加入原比赛、备份或共享协议。
