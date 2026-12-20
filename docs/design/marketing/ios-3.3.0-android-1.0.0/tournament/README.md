# 三场比赛，一届赛会

2026 年 12 月 20 日 · 棒球比赛记录大师 · iOS 3.3.0 与 Android 1.0.0 五入口功能预览。

一届跨年杯有三支队、三场比赛。海鹰打了前两场，1 胜 1 负，得 7 分、失 6 分。7 号林澈两场共 5 打数、2 安打。用这条线把整届对阵、单队统计和球员击球落点连起来。片中球队、比分、球员全部来自合成样例。

个人赛会可以离线建，添加不同日期和对手的比赛。球队赛会限单支共享球队，仍在本地联调。微信材料以预览措辞介绍权限，小红书讲个人赛会、预排赛程和报告。当前没有跨球队共同管理同一赛事的功能。正式分发前检查实际构建、服务与权限，再决定投放时间。

## 成品与选用

所有路径都相对 iOS 工作树根目录。传播材料放在 `output/marketing/tournament-330/`。

- 打开 `publish/index.html`，可离线观看两支影片、放大 16 张宣传图和复制 5 份文案。压缩包 `三场一届-微信与小红书.zip` 完整解压后保留同一份预览。分渠道包只含投放用文件。
- [公众号文章](copy/微信公众号.md)配 07 横版头图（2350 × 1000）或 08 方图（1080 × 1080），正文依次用 01 至 06。另备[微信群与朋友圈](copy/微信群与朋友圈.txt)、[视频号说明](copy/视频号.txt)。
- [小红书图文](copy/小红书图文.txt)依次用 01 至 06，[小红书视频](copy/小红书视频.txt)与竖版封面配套。小红书素材无版本号、下载引导、外链和二维码。
- 两套组图均为 1080 × 1440，视频封面均为 1080 × 1920。母品牌与产品标志取自工作区规范 1.5 指定的 SVG。手机、平板、折叠屏界面来自原生模拟器。片中演示使用实体设备模型的屏幕贴图和点击提示，操作有剪辑。
- App Store 另见 [3.3.0 五入口填写清单](../../../../../ios/docs/releases/3.3.0/tournament/APPSTORE-填写清单.md)。`output/releases/3.3.0/tournament/index.html` 可预览 18 张设备图、5 张编辑素材、文字和审核附件。社交渠道视频含三维演示，请勿用于商店的 App 预览位置。

## 两版短片

| 时间 | 镜头 |
| --- | --- |
| 0 至 5 秒 | 三张独立的金属记分卡带着日期、队名和比分进入夜场，依次转向本垒，三条色带在本垒汇合。 |
| 5 至 8 秒 | 奖杯在本垒升起，显示「跨年杯 · 3 支球队 / 3 场比赛」。 |
| 8 至 15 秒 | 切到 iPhone 的个人赛会，拉近对阵，点开海鹰的统计。 |
| 15 至 19 秒 | 安卓折叠屏打开，延续同一支队、同一届的数据。 |
| 19 至 23 秒 | 回到球员详情，查看林澈的五个击球落点。 |
| 23 至 27.5 秒 | 微信版展示球队赛会权限和两场选中、一场计入。小红书版展示另一届个人赛会的预排对阵。 |
| 27.5 至 32 秒 | iPad、iPhone 与 Android 同框。最后 52 帧只保留产品与 BM 标志。 |

[记分卡和轨迹](Flight.swift)、[奖杯网格](Cup.swift)、[镜头与分版](Sequence.swift)用 Swift 和 Metal 渲染。原生截屏保留原界面，立体模型和相机独立运动。内置 ImageGen 只用于[静态夜场底图](night.png)。[配乐与音效](music.py)为本次合成的 120 BPM 乐器、鼓点、掠过和触发音，两版移调并分别混音，无外部音乐采样或口播。

## 复核与重出

需要 macOS、Metal、Xcode、Chrome、Node、Playwright、Sharp、Python 3、NumPy 和 SciPy。可用 `CODEX_ARTIFACT_NODE_MODULES` 指向模块目录，用 `FILM_PYTHON` 指定可导入 NumPy 和 SciPy 的解释器。除正式品牌素材外，还需要本机保留的验证产物。仓库不包含模拟器原图、审批样例或成品。

1. 从[五入口验证记录](../../../../../contracts/statistics-c/team-cups.md#复验)恢复带散列的 `五入口实测` 原图和 `proof.json`。三种 iOS 设备分别执行 `scripts/validation/kmp-apple-statistics-live.py` 的完整浅色用例，保留同一二进制的测试回执、原图和旧版核准记分台。不得用等比放大的手机截图替代其他设备。
2. 下列命令在 iOS 工作树根目录执行。商店打包器保留既有归档，若目标已存在，请先另存上次结果。旧（4）和 Android（42）均不包含五入口改动。

```sh
campaign=docs/design/marketing/ios-3.3.0-android-1.0.0/tournament
python3 -B scripts/release/collect-tournament-shots.py
node scripts/release/render-appstore-3.3.0.cjs --tournament
python3 -B scripts/release/package-appstore-3.3.0.py --tournament
"$campaign/render.sh" all
node "$campaign/posters.cjs"
python3 -B "$campaign/package.py"
```

3. 检查 `sources.json`、`posters.json` 和两份 `-检查.json`。两支 MP4 均应为 1080 × 1920、32 秒、30 fps、H.264 与 48 kHz 双声道 AAC。逐帧检查时间戳、亮度范围和片尾双标，音频解码 1,536,000 个立体声采样。分渠道包、合包和商店包逐文件回读核验。对照原图检查比分、队名、按钮位置、折叠动作和安全区。
4. 本次只准备物料。没有新建签名归档、上传、提交审核、投放或变更生产服务。正式发布与审核状态分别在两端 CURRENT 维护。

## 夜场底图生成提示词

内置 ImageGen 的最终提示词如下。原图为 [night.png](night.png)，无品牌和文案。文字、记分卡、原生界面和标志在排版与三维渲染阶段加入。

```text
Create a vertical 9:16 premium cinematic sports photography background plate for a professional baseball scorekeeping app campaign. Night game, ultra wide 20mm lens from high in the seats directly behind home plate on the center line, looking down across a beautifully kept, UNBRANDED professional baseball stadium. Symmetric real baseball diamond, a single realistic small white pentagonal home plate exactly on the central vertical axis around 78 percent of the way down the image, two white batter's boxes, chalk foul lines converging there, tan rust clay, correct first second and third bases and raised pitcher's mound on lush, impeccably striped dark emerald grass. Moody wet highlights from two bright, slightly out-of-focus banks of floodlights up on opposite edges, gently glowing in the humid air. Low dark grandstands, subtle pinpoints of warm light on the stands. The top 38 percent is intentionally deep, nearly empty dark petrol sky for a headline to be added later. Rich near-black greens and muted ochre. Authentically photographed, a sense of cinematic breadth and anticipation, subtle film grain, high end print campaign. No people, no player, no ball, no trophy, no phone, no illustration, no graphic overlays, no text, no numbers, no signage or ads, no logos, no watermark, no borders. Full bleed single image.
```
