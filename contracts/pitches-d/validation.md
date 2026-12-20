# D · 逐球验收

2026-12-20 · [引擎输入输出](README.md) · [判定逐项对照](parity.md) · [Apple 验证](../season-play/apple-validation.md) · [全部 56 项](../season-play/validation.md)

## 记分员可以怎样核对

使用独立练习入口，装入合成局面。练习不读取、覆盖或上传当前比赛。普通好坏球保留一步记入，需要补判或结束时才让记分员选择。iPhone 在场地下方操作，iPad 将判定与原局面并排，Android 用原生 Compose 控件。保留原有导航和系统控件，试用页收小卡片及按钮的圆角。界面验收来自原生自动化操作和截图，未组织初次使用者盲测。

| 操作 | 结果 |
| --- | --- |
| 满垒三坏一好，点坏球 | 同时给出普通保送、暴投和捕逸。取消后仍是原球数、原垒位和 1 比 2。 |
| 二垒跑者因暴投额外回本垒 | 3 比 2，1 球、1 保送、1 打点、1 暴投。一二垒有人，轮到第 5 棒。 |
| 更正为普通保送 | 确认前保留当前的 3 比 2，列出改判后的 2 比 2。取消不改记录。确认后满垒，仍是 1 球、1 打点，暴投清零。撤回、再改、再记好球，累计 2 球。 |
| 两出局，触杀前后有人依次回本垒 | 先确认谁先到。只有三垒跑者先到时计 1 分。没人先到、两人先到和封杀分别有独立预期。 |
| 平分时再见安打 | 先记有效得分，再请记分员确认终场。结束后可重新开启，保留原球。越墙本垒打按全部合法得分另算。 |

## D01–D07

| 条目 | 验证边界 |
| --- | --- |
| D01 确定性 | 规则不取系统时间、随机 ID、Java 日期、网络或数据库。操作 ID、毫秒、动作版本和原始顺序随输入走。拒绝重复 ID、倒退时间、错误版本和等待判定时的新球。 |
| D02 初态 | 棒球、教练投球、慢投垒球，核对起始球数、棒次、三出局、垒位、九人和十人防守。 |
| D03 投球 | 四坏、强迫和额外推进、暴投、捕逸、三振、未接住、触身及界外第三好。 |
| D04 打击 | 安打后失误、野选、牺牲、双杀、妨碍及出界。核对原选择、裁定、实际安打垒数及责任。 |
| D05 跑垒 | 盗垒和双盗、牵制、夹杀、传杀及多段路线。C06b 牵制传偏不添加盗垒。 |
| D06 局末 | 第三出局、逐人先后、申诉、打点、限分、延长、再见、终场、重新开启。缺答案与明确无人得分分开。 |
| D07 逐步核对 | 两个运行时分别核对 598 个旧状态、27 个逐球状态、20 个同球前后态，共 645 个。另有 47 项规则与边界，不重复计入快照。差异和缺口见 [parity.md](parity.md)。 |

短段版本在 JVM 和 Kotlin/Native 各 97 项，含 A 至 C 的测试。整场构建复用同一套 D 规则，测试数相互包含。三端各核对 [19 组期望](cases.json)，测试从输入计算后逐字段比较。界面流程覆盖上表的一部分，其余为程序调用。试用页没有把全部高级命令做成可选控件。

| 环境 | 运行范围 | 原生 PNG |
| --- | --- | ---: |
| iPhone 17 Pro · iOS 26.2 模拟器 | 48 项原 Swift、4 项接入、1 条 UI 流程 | 10 |
| iPad Pro 11 英寸 M5 · iOS 26.2 模拟器 | 4 项接入、1 条 UI 流程 | 10 |
| Android API 31 · ARM64 模拟器 | 主机 JVM 53 项原核心、6 项适配器，模拟器 1 条仪器流程 | 12 |

## 复验

在 [构建说明](../../shared/scoring-engine/README.md) 所列环境中运行。下方假设 iOS 和 Android 工作树相邻，依赖已缓存。若只用同一检出，去掉目录切换和根目录参数。Apple 归档样例需另备本地 Build 38 合成资料，缺失跳过时不可计入完整结果。

```sh
scripts/kmp/build.sh pitches --offline
scripts/kmp/run-native-tests.sh pitches
python3 scripts/validation/kmp-apple-pitches.py
python3 scripts/validation/kmp-apple-pitches.py release
(
  cd ../baseball-scorekeeper-android || exit 1
  out="$PWD/output/kmp-d/android"
  mkdir -p "$out/default-tests"
  scripts/android/gradle.sh --offline --project-cache-dir "$out/default-project-cache" \
    :core:test --tests '*ScoringParityTest' --tests '*PitchParityTest' \
    --tests '*SamePlayActionTest' --tests '*Build38PlayDecisionTest' --tests '*RunAdjudicationTest' \
    :app:assembleDebug :app:assembleRelease &&
  cp output/cache/android/build/core/test-results/test/TEST-*.xml "$out/default-tests/" &&
  BM_KMP_ROOT="$(cd ../baseball-scorekeeper && pwd)" scripts/android/verify-pitches.sh --offline --emulator
)
python3 scripts/kmp/compare-pitches.py --android-root ../baseball-scorekeeper-android
```

对照脚本核验代码与制品摘要、默认和启用两种 APK、单测、Apple 未签名设备 Release 链接和三端截图。输出到本机 `output/kmp-d/`，包括 `comparison.json`、`parity.json`、`screenshots.html`、`screenshots.zip`。图集内嵌原图，可离线放大和保存。ZIP 保留模拟器导出的原始字节。普通工程不启用练习入口，未分发。
