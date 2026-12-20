# 棒球比赛记录大师 · 跨年杯

iOS 3.3.0 与 Android 1.0.0 宣传稿。基于同一个跨年杯示例制作，未发布。场次、球队、球员均为演示数据，App 界面来自普通构建的模拟器。版本号表示本轮开发目标。公开投放前另核对两端实际可用的版本与渠道。

## 选用素材

| 场景 | 画面 | 配文 |
| --- | --- | --- |
| 微信公众号 | 05 横版头图 2350 × 1000，06 方形分享图 1080 × 1080。按 01–04 顺序放入正文 | [公众号正文](微信公众号.md) |
| 微信群、朋友圈 | 01–04 为 1080 × 1440 竖图，分别讲跨年组赛、对手战绩、球员落点、换机交接 | [两段短文案](微信群与朋友圈.txt) |
| 小红书 | 跨年杯-小红书.mp4 和跨年杯-封面.png，封面为 1080 × 1440。按品牌规范省去版本号和站外引导 | [标题、正文与话题](小红书.md) |
| 双版本演示 | 跨年杯-3D操作.mp4，三台设备同框时列出两个目标版本 | [分镜、配乐与渲染说明](film/README.md) |

微信 01、05、06 各有两版，合计 9 张。建议采用「微信/双机版」的三张，02–04 使用上一层的共用图。双机版和短片均未使用棒球照片。实拍棒球版的三张图含摄影署名，使用时保留图片来源和许可信息。

两条视频为 32 秒、1080 × 1920、30 fps、H.264 与立体声 AAC。三维设备模型贴合原生截图，触点演示操作位置，折叠屏从外屏切换到内屏。换设备一段展示两端球员资料，手动备份流程以字幕说明，未录制系统文件选择器。片中未使用建模棒球。

两版视频的最后 52 帧只保留记录大师与 BM 的正式标志，产品标志在上，母品牌横标在下。

## 图像来源与署名

微信 01、05、06 的棒球为 [Baseball (crop) transparent.png](https://commons.wikimedia.org/wiki/File%3ABaseball_%28crop%29_transparent.png)，作者 Tage Olsin，原照片裁切版由 Knulclunk 制作，透明版由 TBloemink 制作。[CC BY-SA 2.0](https://creativecommons.org/licenses/by-sa/2.0/)。本次保留[透明原文件](assets/Tage-Olsin-baseball.png)，在版面中等比缩放，投影为排版效果。保留图上的摄影署名，转发时随附来源和许可链接。此项许可适用于所列照片。

其余素材为产品截图、工作区品牌 1.5 提供的标志及原创建模、排版和音轨。样例数字见[统计验收记录](../../../../contracts/statistics-c/live.md)。[图片输入清单](assets.json)与[影片输入清单](film/inputs.json)记录来源和摘要。

## 重制与检查

在工作区的记录大师仓库根目录使用 Chrome、Playwright 和简体中文系统字体。品牌目录按工作区相对路径读取。执行影片脚本还需要 Apple Silicon、Metal、Xcode 及带 NumPy、SciPy 的 Python 环境。详见影片说明。

```sh
campaign=docs/design/marketing/ios-3.3.0-android-1.0.0
node "$campaign/render.cjs"
node "$campaign/render.cjs" --devices
"$campaign/film/render.sh"
"$campaign/film/render.sh" --check
python3 -B "$campaign/package.py"
```

交付包及预览保存在本工作树的 `output/marketing/3.3.0-1.0.0/`。交付包仅包含发布素材、素材说明、预览页与文件校验清单。两端备份样本、测试结果和影片中间文件单独保留在受忽略的本地目录。
