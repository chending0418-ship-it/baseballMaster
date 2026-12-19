# KMP 共用记分库 · A＋B

只处理[四场跨年杯与满垒第四坏球](../../contracts/scoring-ab/README.md)两组完整合成输入。输出为只读试算。实际记分、统计页面、数据库、备份、直播和服务不依赖此库。

- `commonMain` 是唯一规则源码，JVM 和 Kotlin/Native 共用。测试期望仅由 `embedPilot` 送进 `commonTest`。Android App 和 Apple App 的正式目标均不包含测试夹具。
- 项目使用现有 Gradle 9.6.0 Wrapper 独立构建，KMP 插件 2.5.0、序列化 JSON 1.9.0。语言和 API 级别固定 2.2，使旧版 Android Kotlin 2.2.10 直接读取 JVM 17 产物。2.5.0 编译器已提示 2.2 将淘汰。后续升级先验证消费方，不启用跳过元数据检查的选项。
- Apple Silicon 上产出静态 ScoringKit，含 iosArm64 和 iosSimulatorArm64 两个切片。Swift 只接收字符串和结构化结果。设备构建用 generic iOS、不签名。Android 仅在显式传入 `-PscoringProbe=enabled` 时把 JAR 和测试适配器带入独立构建。应用标识与发布签名没有改动。
- 初次构建会获取工具与依赖。默认使用 Android Studio JBR，或提供 JAVA_HOME。默认 Gradle 和 Native 缓存位于本工作树 output/cache 下。若预装了对应版本的 Kotlin/Native，可通过 KOTLIN_NATIVE_HOME 指定目录。日常原生开发不需要执行本实验。

## 复验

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
