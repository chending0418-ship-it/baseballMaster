# KMP 共用记分库

`ScoringProbe` 保留 [A＋B 的四场跨年杯与满垒第四坏球试算](../../contracts/scoring-ab/README.md)。`SeasonEngine` 提供 [C 阶段的球队与赛会统计](../../contracts/statistics-c/README.md)。KMP 也为独立测试宿主提供逐球判定、阵容、责任、历史和整场恢复。平台负责访问控制、写入、来源核验、本机关系、页面与文件。正式记分使用 [LiveScoring](src/commonMain/kotlin/cc/baseballmaster/scoring/rules/LiveScoring.kt)。普通构建不含独立练习台和试用文件写入器。

- `commonMain` 是共享规则源集。整场模式额外从 `src/seasonPlayMain` 引入场次记录、路由和历史接口。JVM 和 Kotlin/Native 共用规则。测试期望仅由 `embedPilot` 送进 `commonTest`。Android App 和 Apple App 的正式目标均不包含测试夹具。
- 项目使用现有 Gradle 9.6.0 Wrapper 独立构建，KMP 插件 2.5.0、序列化 JSON 1.9.0。语言和 API 级别固定 2.2，使旧版 Android Kotlin 2.2.10 直接读取 JVM 17 产物。2.5.0 编译器已提示 2.2 将淘汰。后续升级先验证消费方，不启用跳过元数据检查的选项。
- Apple Silicon 上产出静态 ScoringKit，含 iosArm64 和 iosSimulatorArm64 两个切片。Swift 只接收字符串和结构化结果。设备构建用 generic iOS、不签名。Android 的 `-PscoringProbe=enabled` 与 `-PstatisticsC=enabled` 分别用于 A＋B 和 C，使用独立输出目录。应用标识与发布签名没有改动。
- 初次构建会获取工具与依赖。默认使用 Android Studio JBR，或提供 JAVA_HOME。默认 Gradle 和 Native 缓存位于本工作树 output/cache 下。若预装了对应版本的 Kotlin/Native，可通过 KOTLIN_NATIVE_HOME 指定目录。日常记分开发无须手动准备实验 JAR 或运行整场测试。

## 正式统计与赛会管理

[普通构建说明及验收](../../contracts/statistics-c/live.md) · [统计输入契约](../../contracts/statistics-c/README.md)。iOS 静态框架和 Android 常规 `:core` 均包含 `SeasonEngine`、`PreparedSeason`。无需打开独立统计构建。相同授权范围内切换查询复用只读索引，宿主负责任何来源、权限和关联变化后的失效。旧 C 验证步骤记录当时的实验版本，普通应用的现行回归命令见正式接入说明。

## 正式现场记分

[接入和复验说明](../../contracts/season-play/live-desk.md) · [Swift 适配器](../../BaseballMaster/LiveScoring.swift) · [Android 入口](../../android/core/src/main/kotlin/cc/baseballmaster/core/MatchEngine.kt)

- 打开原有 Xcode 工程即可构建。编译 Swift 前由 [Build ScoringKit](../../scripts/kmp/build-live-ios.sh) 运行 Gradle 的 `-PliveScoring=enabled`，为当前配置生成 arm64 模拟器或设备静态框架。首次构建需安装 JDK、Xcode 及对应平台工具链，缓存可用后支持离线编译。默认构建不依赖手工复制的制品。
- Android 的常规 Gradle 任务从相同源码构建。保持既有命令、UUID、系统时钟、日期、赛程和 Room 数据模型。正式入口直接调用共用判定。试验构建另有独立命名空间，与参考 JAR 同时编译。
- 两端均在既有操作中调用，不更换记分页面、比赛标识或文件格式。独立练习和私有整场试用无需在普通构建中启用。

## D 至 H · 逐球、责任与整场恢复

从[全部验收结果](../../contracts/season-play/validation.md)进入。D 用 `scripts/kmp/build.sh pitches` 和 `scripts/kmp/run-native-tests.sh pitches`，输出到 `output/kmp-d`。整场验证将参数改为 `season-play`，输出到 `output/kmp-season-play`。只构建 JVM 可分别用 `pitches-jvm`、`season-play-jvm`。Apple 通过验证目录中的临时 Xcode 工程调用，Android 通过 `-PpitchesD=enabled`、`-PseasonPlay=enabled` 二选一，采用独立入口。短段和整场的示例仅供测试。

- [D 短段复验与截图](../../contracts/pitches-d/validation.md) 包括 19 组预期、原生调用、默认包隔离与实际原图。
- [整场验证](../../contracts/season-play/README.md) 包括九局逐步对照、冷启动恢复、跨语言重开与逐次保存。
- [Apple 导入和回传](../../contracts/season-play/apple-validation.md) 及 [Android 验证](../../android/docs/releases/KMP-EH-2026-12-20.md) 需使用原始合成材料。用户比赛不能作为测试输入。

## C · 共用只读统计

在仓库根目录依次运行。首次获取依赖后可给构建命令加 `--offline`。只需要 JVM 时可用 `scripts/kmp/build.sh stats-jvm`。完整复验使用下方 A＋B 所列工具和系统镜像。

```sh
python3 scripts/validation/verify-season-reference.py
scripts/kmp/build.sh stats
scripts/kmp/run-native-tests.sh stats
python3 scripts/validation/kmp-apple-season.py
python3 scripts/validation/kmp-apple-season.py release
scripts/android/verify-season-statistics.sh --emulator
python3 scripts/kmp/compare-statistics.py
```

分工作树时，在 Android 工作树用 `BM_KMP_ROOT="$(cd ../baseball-scorekeeper && pwd)" scripts/android/verify-season-statistics.sh --emulator` 替换倒数第二条。最后在 iOS 工作树运行 `python3 scripts/kmp/compare-statistics.py --android-root ../baseball-scorekeeper-android`。Android 适配器与两个工作树的共用库须来自同一轮开发。

Apple 脚本只在 `output/kmp-c/apple/` 内的工程副本接入统计和完整比赛列表。Debug 的 UI 测试通过启动参数载入合成比赛。Release 不含预览数据。Android 由独立源集启用 Compose 页面，仪器测试在空白模拟器写入合成数据。两套脚本均在结束时清理专用模拟器。

检查每端测试回执、制品和样例摘要、六组查询、旧赛季字段及截图后，生成 `output/kmp-c/comparison.json` 和内嵌原图的 `output/kmp-c/screenshots.html`。原始截图留在各自工作树。可选的 `--before output/kmp-c/first` 将先前保留的三张 `*-cup.png` 加入调整前后对照。可在 Android 工作树执行下方命令，再向对照脚本加 `--check-default` 核对两套 APK 的引擎类与样例隔离。为普通包单独指定项目缓存，防止 Gradle 切换模式时清理另一套产物。

```sh
scripts/android/gradle.sh --project-cache-dir "$PWD/output/kmp-c/android/default-project-cache" :app:assembleDebug :app:assembleRelease
```

实测范围、性能命令和未覆盖项见 [C 阶段验收](../../contracts/statistics-c/validation.md)。

## A＋B · 试算复验

在记录大师仓库根目录运行。只有 JVM 工具链时可先执行前两条。完整验收需要 Apple Silicon、Xcode、iOS 26.2 模拟运行时、Android SDK 37 和 API 31 的 default ARM64 镜像。

```sh
python3 scripts/validation/verify-scoring-baseline.py
scripts/kmp/build.sh jvm
scripts/kmp/build.sh all
scripts/kmp/run-native-tests.sh
python3 scripts/validation/kmp-apple.py
python3 scripts/validation/kmp-apple-launch.py
scripts/android/verify-scoring-probe.sh --emulator
python3 scripts/kmp/compare.py
```

两端分别使用所属工作树时，先在 iOS 工作树执行共用库和 Apple 步骤。然后在 Android 工作树运行第一条，在 iOS 工作树运行第二条。

```sh
BM_KMP_ROOT="$(cd ../baseball-scorekeeper && pwd)" scripts/android/verify-scoring-probe.sh --emulator
python3 scripts/kmp/compare.py --android-root ../baseball-scorekeeper-android
```

- 缓存齐备后可给 build.sh 的目标追加 `--offline`。发布配置体积对照应在没有该轮产物的新输出目录执行，增量重跑的时长需另外记录。
- Apple 脚本在 output 下生成实际工程的临时副本，向 App 加一层试算封装，向测试目标加入独立用例。它会创建和清理专用模拟器。单独复验可选 base、baseline-launch、linked、phone 或 pad。默认不连接个人设备。Android 脚本不带 --emulator 时只执行构建和 JVM 验证。打开该选项会创建临时 AVD，完成后清理。
- 单独复测 iPhone 启动使用 kmp-apple-launch.py。先完成 phone，保持其模拟器构建产物不变。使用原生、接入、接入、原生的顺序在同一台专用模拟器运行。避免和其他构建、设备压力测试同时进行。各轮摘要与日志写入 output/kmp-ab/apple-pair/。
- `output/kmp-ab/all.sha256` 记录共用库源码、夹具和三件制品的摘要。平台适配器分别记录本轮输入和测试证据。比较脚本核对原生测试完成状态、输入摘要、每个查询的全部键值和 C02 每个状态的每一项。漏测、差异和指纹过期会失败。跨平台对照输出在 `output/kmp-ab/comparison.json`。
- 所有产物保留在各工作树的 output 下。不同构建使用的缓存、机器负载、部署目标及测试配置会影响性能，不能用模拟器结果代替真机和长比赛验收。
