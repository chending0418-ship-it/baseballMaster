# 按参赛球队选择赛会

2026-12-20 · [PR #94](https://github.com/chending0418-ship-it/baseballMaster/pull/94) · [iOS 3.3.0](<../../ios/docs/plans/3.3.0 发布功能计划.md>) · [Android 1.0.0](<../../android/docs/plans/1.0.0 发布功能计划.md>)

统计页曾经允许把一支未参赛的球队和另一支球队的赛会一起用于查询。引擎按交集返回零场，用户看不到刚选的比赛。两端现在都先确定统计对象，再显示这支球队可以选择的赛会。

## 参赛关系

- [SeasonIndex](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/SeasonIndex.kt) 只使用已授权且通过冲突检查的比赛来源。主客双方、观赛比赛中的球队和已确认的逐场共享身份均可查询。历史身份沿用明确的关联。名称、建赛时页面上选中的球队和当前记分球队都不能决定归属。
- [PreparedSeason](../../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/SeasonEngine.kt) 在当次快照中按需建立索引。赛会选项独立于日期、模式、当前赛会和手选场次。成员、比赛或权限变化后重新计算。空赛会仍可在管理页编辑。
- 沿用已有的比赛来源分组和备份格式。无需迁移、重建或给整届赛会指定唯一球队。原始统计查询仍严格按条件取交集，只有页面处理失效的选择。

## 页面行为

| 操作 | 预期 |
| --- | --- |
| 选择球队 | 按原有顺序直接列出这支球队参加的赛会。没有相关赛会时保留管理入口，隐藏单选项。 |
| 点选赛会 | 选中该队整届比赛，重置之前的日期、模式和手选场次。之后可以继续筛选。战绩只计入符合条件的完赛。 |
| 切换球队 | 如果新球队也参赛，则保留赛会。否则退出该赛会。两种情形都清除上一队手选的比赛。 |
| 从统计页新建赛会 | 优先保留参赛的当前球队。若当前队没参赛，且所有可见对阵只有一支共同球队，则查看该队。无法唯一确定时，iOS 在保存前列出参赛球队，Android 保存后在赛会详情中点选参赛队。 |
| 从全部比赛建赛或添加比赛 | 允许跨球队、跨日期选场，加入其他赛会仍需确认转移。全局管理可查看其他赛会，不会改变当前记分球队。 |
| 修改、转移、撤权或恢复 | 以可见来源重新判断参赛关系。不能继续对未参赛球队应用旧赛会，也不能把旧分组当成新的访问权限。 |

## 复验

在各平台工作树执行。两端的设备脚本只使用临时模拟器和合成数据。两个 Apple 界面脚本调用使用同一个编译目录，依次执行即可。

```sh
# iOS 和共用引擎
scripts/kmp/build.sh stats
scripts/kmp/run-native-tests.sh stats
python3 -B scripts/validation/kmp-live-regression.py --exchange
python3 -B scripts/validation/kmp-apple-statistics-live.py
python3 -B scripts/validation/kmp-apple-statistics-live.py --team-cups --reuse-build

# Android
scripts/android/verify-live-scoring.sh --offline --exchange
python3 -B scripts/android/verify-live-statistics.py --device both
```

## 2026-12-20 本地结果

| 检查范围 | 结果 |
| --- | --- |
| KMP | JVM 与 Kotlin/Native 各 39 项通过。包含参赛双方、已确认共享身份、撤权、冲突隔离、历史身份、多个赛会及无赛会。 |
| iOS | 选定原生回归 555 项通过。iPhone 17 Pro Max 通过 3 项原有流程，iPad 11 英寸通过 4 项，包含新建后选队。独立检查 6.3、6.9 和 13 英寸的多赛会选择，还在 6.3 英寸深色模式复核。 |
| Android | 选定回归 623 项通过。模拟器手机和折叠屏各通过 2 项界面流程，含进程重启。分别导出 12 和 18 张原图及各 2 份 PDF。内外屏切换覆盖 6 个场景。 |
| 录入时统计页停留在别队 | iPhone 和 iPad 从海鹰队创建含两场青松队比赛的 Lake U12。保存后显示青松队的 1 胜 1 负，切回海鹰队显示其 3 场比赛。Android 从飞羽队建赛后显示海鹰队的两场比赛，切回飞羽队显示其 1 场，不保留海鹰队的赛会。 |
| 官网旧包直接覆盖 | Android 39 → 41 只在 39 恢复一次含跨端赛会的备份。东岸青棒在旧赛会里有一场完赛和一场未完赛。41 点选该赛会显示已选 2 / 2 场，战绩 1 场 1 平，与 39 一致。 |
| 连续签名覆盖 | Android 39 → 40 → 41 只在 39 恢复一次原生备份。41 的跨年杯选中北岸及北岸旧队共 2 场，两场均未结束，战绩为 0 场。 |

统计页面回归使用合成数据，没有读取用户数据库。设备均为模拟器。构建及提审状态分见 [iOS（3）](../../ios/docs/releases/3.3.0/Build3-归档与分发.md) 和 [Android（41）](<../../android/docs/plans/1.0.0 发布功能计划.md#team-cups>)。

### 耗时

本机 JVM 合成 1,000 场比赛，按每届 10 场分成 100 个赛会。交替使用样例 g1、g3，均有 B 队参赛。首查在引擎准备好比赛快照之后计时，包含首次建立球队索引。热查询交替选择 A、B 两队。新建赛会用 10 场比赛和无关的当前队，核实唯一共同球队为 B。没有计入渲染、网络或写盘。

| 操作 | 测量次数 | 中位耗时 | P95 |
| --- | ---: | ---: | ---: |
| 首次获取 100 个赛会 | 30 | 1.196 毫秒 | 1.966 毫秒 |
| 复用同一快照查询 | 1,000 | 1.084 微秒 | 2.667 微秒 |
| 从 10 场比赛判断参赛球队 | 1,000 | 7.167 微秒 | 30.334 微秒 |

原有 `scripts/kmp/build.sh stats-bench --offline` 在 1,000 场、不带赛会的摘要查询下预热 3 次、各测 30 次。改动前后中位数为 45.91 和 45.41 毫秒，P95 为 49.92 和 56.53 毫秒。该次尾部耗时增加，不能据此推断整页提速或变慢。交互上，从统计页切换赛会只需点一次。

工作树内的校验记录位于各自 `output/validation/<版本>/team-cups/`。重新制作审核图时，在 iOS 工作树将 `statistics-live` 下三组 `--team-cups` 的设备 JSON 与 `screens/<设备>-direct-cups.png` 按原目录结构保存在 `output/releases/3.3.0/proof/team-cups-build3/`。保留 `proof/artwork-build2` 及原有源图，再运行 `node scripts/release/render-appstore-3.3.0.cjs`。核对仅三张对手统计图变化，其他 20 张必须逐字节一致。
