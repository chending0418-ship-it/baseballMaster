# 跨年杯 · 3D 操作演示

以 iOS 3.3.0 和 Android 1.0.0 的实测页面讲一届比赛。数据来自跨年杯合成样例。11 张原始界面、产品及母品牌两份标志的来源和 SHA-256 见 [inputs.json](inputs.json)，路径相对于记录大师 Git 根目录。标志按[品牌规范 1.5](../../../../../../../brand/specifications/1.5/README.md)使用。

## 交付

成片与校验文件保存在本机 `output/marketing/3.3.0-1.0.0/film/`。

| 文件 | 使用场景 |
| --- | --- |
| `跨年杯-小红书.mp4` | 小红书发布用，省略版本号、下载提示、网址和上架状态 |
| `跨年杯-3D操作.mp4` | 双版本展示，片尾出现 iOS 3.3.0 与 Android 1.0.0 |
| `跨年杯-封面.png` | 1080 × 1440，3:4 封面，iPhone 赛会与 iPad 落点 |
| `SHA256SUMS` | 两版成片与封面的文件摘要 |
| `*-检查.json`、`*-抽帧/` | 解码回执及每版 25 张成片关键帧 |

两版视频均为 32 秒，1080 × 1920，30 fps，H.264，AAC 48 kHz 立体声。片中文字配原创器乐、击球和操作音效，无口播。演示镜头由模拟器原图、设备模型和触点动画合成。交接镜头用两台设备展示同一球员的统计，说明需要手动导入备份。该镜头没有演示系统文件选择器。

## 分镜

| 时间 | 画面 |
| --- | --- |
| 0–4 秒 | 跨年杯共 3 场，海鹰打了几场？iPhone 和 iPad 一起入场。 |
| 4–8 秒 | 在 iPhone 的「统计」页点开「赛会管理」，查看跨年的三场对阵。 |
| 8–12 秒 | 点海鹰的「查看统计」，两场合计一胜一负。 |
| 12–16 秒 | 折叠屏从外屏转到内屏，继续选择海鹰两场并应用，得 7 分、失 6 分。 |
| 16–24 秒 | 在 iPad 上点 7 号林澈，展示 5 打数、2 支安打和两个安打落点。 |
| 24–28 秒 | 手机交换前后位置，提示换设备后要手动导入备份。 |
| 28–32 秒 | 三台设备以整届赛会和球员落点收尾。 |

## 重制

在配有 Apple Silicon、Metal、Xcode、Chrome、Node.js 和 Python 的 Mac 上，从记录大师 Git 根执行。脚本使用本机 Playwright，`CODEX_ARTIFACT_NODE_MODULES` 可指定其上层模块目录，`BRAND_CHROMIUM` 可指定浏览器路径。`FILM_PYTHON` 可指向安装了 NumPy 和 SciPy 的解释器。

```sh
film=docs/design/marketing/ios-3.3.0-android-1.0.0/film
"$film/render.sh"
"$film/render.sh" --check
```

- [assets.cjs](assets.cjs) 复制原始界面、栅格化官方 SVG 并排版字幕。打开 `source/sources.json` 可比对本轮输入。
- [Meshes.swift](Meshes.swift)、[Camera.swift](Camera.swift) 和 [Studio.metal](Studio.metal) 生成立体金属边框、玻璃、侧键与可开合的屏幕。外屏在左翼背面，内屏的两半共用一张展开图，均按原图宽高比显示。
- [Direction.swift](Direction.swift) 维护构图、镜头运动和原生界面触点。更换截图时，需重新核对控件和落点坐标。快速移动镜头每帧使用 5 个快门时刻取样。
- [score.py](score.py) 从振荡器、滤波噪声和乐谱生成音轨，未使用外部音频。
- [Movie.swift](Movie.swift) 编码双版本成片。[Inspect.swift](Inspect.swift) 全量解码 960 帧，检查每帧时间戳、亮度范围、音轨长度和音量，再由成片抽取关键帧。`--check` 仅执行解码验收。
