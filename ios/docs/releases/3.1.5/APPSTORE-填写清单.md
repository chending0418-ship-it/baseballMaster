# 棒球比赛记录大师 3.1.5 送审材料

2026-12-02 暂缓发布，恢复日期待定。12 月 3 日已将球队赛程的阵容入口修复补入更新说明。Bundle ID 为 `com.jasonchen.baseballmaster`。已上传的 Build 1、2 留作历史试测，新提交使用整合后的归档与构建号。

- 本版使用现有商店语言。日语商店文案和截图随独立日语候选另行安排。
- 「此版本的新增内容」取 [简体中文更新说明](whats-new-zh-Hans.txt)。
- 「App 审核信息 → 备注」取 [中文审核备注](review-notes-zh-Hans.txt) 或 [英文审核备注](review-notes-en.txt)。
- 12 月 2 日已更新并从公网核对单场报告的保存与队内访问说明。恢复送审后仍需核对 App Store Connect 隐私问卷。[中文隐私政策](https://baseballmaster.cc/scorekeeper/privacy.html#game-analysis) · [英文隐私政策](https://baseballmaster.cc/scorekeeper/privacy-en.html#game-analysis)
- 「截屏」使用与新候选可见界面一致的素材。以下为 11 月候选包制作的原始清单。

| 目录 | 分辨率 | 图片数 |
| --- | --- | ---: |
| `iphone-6.3` | 1206 × 2622 | 3 |
| `ipad-13` | 2064 × 2752 | 2 |
| `duo-outer` | 1398 × 2034 | 1 |
| `duo-inner` | 2853 × 2007 | 1 |

所有商店图为无透明通道 RGB PNG。尺寸对应 [Apple 截屏规格](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/)。取实际候选 App 模拟器截图，使用合成球队与比赛，UI 等比显示。单产品标志直接取品牌 1.3 官方横版 SVG，浅底深绿字、深底反白，图标与完整中文名一并保留。输出 `manifest.json` 记录素材和成图的 SHA-256。总览、源截图与生成器分别保留。

可编辑源稿为 [图文内容](artwork.json) 和 [渲染器](../../../../scripts/release/render-appstore-3.1.5.cjs)。运行时将 `BASEBALLMASTER_BRAND_ROOT` 指向工作区的 `brand/specifications/1.3`，将素材放到本工作树的 `output/releases/3.1.5/app-store/source`。

## 提交前

1. 核对最终归档的版本、Build、签名和界面；按版本计划完成回归并核对截图。
2. 按既定批次上线球队服务的单场报告接口，使用已授权的两个球队成员核对同一份报告；测试通过后再分发客户端。
3. 归档、上传、审核和上架分别记录实际回执。
