# 共享契约与对照样例

本目录为 iOS、Android 与共享服务提供可复用的格式及验证依据。

## 正式应用

[修改记分和验证](../shared/scoring-engine/README.md#change-scoring) · [记分台](season-play/live-desk.md) · [统计和赛会](statistics-c/live.md) · [备份与交接](statistics-c/handoff.md)。正式应用从同一份 KMP 源码取得判定与统计结果，权限、提交与历史兼容仍需双端复验。

## 分阶段试算记录

以下记录保留各阶段验证时的范围。正式应用与备份能力见上方。

[全部 56 项验收状态](season-play/validation.md) · [D 逐球规则](pitches-d/README.md) · [三端操作与截图](pitches-d/validation.md) · [E 阵容和自责分](season-play/responsibility.md) · [F 至 H 整场恢复、来源与回退](season-play/README.md)。默认构建保留原生记分。旧档、共享比赛与测试私有文件分开处理。

[C 阶段只读统计](statistics-c/README.md) · [旧赛季对照](statistics-c/legacy.md) · [原生验收与限制](statistics-c/validation.md)。iOS 和 Android 通过独立构建验证同一组统计，赛会成员及身份关联只保存在本机。

[试算接口与四场、C02 样例](scoring-ab/README.md) · [原生基线](scoring-ab/native-baseline.md) · [A＋B 验收](scoring-ab/validation.md)。KMP 实验使用独立输入，未变更备份格式、服务协议或默认记分路径。

## 原有冻结样例

- [既有对照样例](fixtures/android-parity/README.md)：从根 `test-fixtures/` 原样迁入 `contracts/fixtures/`；目录中的 android-parity 名称保留其来源语境。
- 样例 JSON、`.bmbackup`、`.bmteam` 和 manifest 的原始字节保持；manifest 的摘要与历史来源继续有效。
- 样例均为既有合成资料；不读取真实用户比赛、生产凭据或线上数据。
- 冻结样例对应当时的原生实现，现行共享计算见上方。`payloadVersion`、服务 `formatVersion` 与协议版本分别解释，不把测试驱动步骤当作线上协议。
- 原有工具入口仍在 `scripts/android/`，本轮只更新样例读取位置；Android Gradle 的单元测试及仪器测试资源引用同步调整。

在仓库根目录运行 `python3 scripts/validation/verify-docs-contracts.py` 可验证目录边界、冻结样例及现行导航。完整跨端互导是否完成仍以各平台版本计划为准。

以后补充正式 schema 时须从实际实现提取并验证两端兼容，同时核对共用计算和两端编解码。更改参考样例需单独说明业务差异和来源，不在目录整理中重新生成样例。
