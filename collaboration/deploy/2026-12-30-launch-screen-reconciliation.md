# 记录大师与训练助手开屏维护

后台与公开读取能力已随[记录大师配套服务](verify-service-bundle.md#production-20261230)上线。已复核两套公开读取入口，未在生产后台发布或更换开屏内容。记录大师沿用原入口和原表，训练助手使用独立的配置、图片和修订号。两套配置都在图片与配置完整下载并通过客户端校验后供后续启动使用。

| 功能 | 记录大师 | 棒球训练助手 Drill Buddy |
| --- | --- | --- |
| 后台 | `/admin/#launch` | `/admin/#launch/drill-buddy` |
| 后台读取和发布 | `/admin/api/launch-screen` | `/admin/api/launch-screen?app=drill-buddy` |
| 后台上传 | `/admin/api/launch-screen/image` | `/admin/api/launch-screen/image?app=drill-buddy` |
| 公开读取 | `/api/v3/app/launch-screen` | `/api/v3/app/drill-buddy/launch-screen` |
| 公开图片 | `/api/v3/app/launch-assets/` | `/api/v3/app/drill-buddy/launch-assets/` |

后台沿用训练助手原有书签，也兼容 `/admin/#launch?app=drill-buddy`。两者均使用训练助手的读写接口。未知产品路径、未知或重复的 app 参数会显示错误，不加载任一开屏编辑器。

配置禁止缓存。图片 URL 由产品目录、内容 SHA-256 和扩展名组成，支持 ETag 与不可变缓存。每款产品保留当前发布图与最近八张候选图。暂停、恢复默认、上传和修订冲突均限于当前选择的产品。后台登录和来源校验仍适用于所有开屏写操作。

## 资产来源

服务代码按 12 月 20 日球队赛会的本地候选包核对，上传专用网关和异常处理参考 PR #47。后台导航与预览按两端接口和原生开屏重建。以下三件固定预览素材来自教练口袋工作区 `CoachInsights/Assets.xcassets/`，与 12 月 30 日生产比对清单一致。源文件当时尚未被教练口袋仓库跟踪，运行时只使用本仓库 `collaboration/admin/public/` 内的副本。

| 输出 | 原件 | SHA-256 |
| --- | --- | --- |
| drill-buddy-launch-background.svg | LaunchField.imageset/LaunchField.svg | `a7aac3c9dc55a3a280b84fb31af185e1b728843e21fa6f2529780df33072fe6b` |
| drill-buddy-launch-identity.png | LaunchIdentityLight.imageset/IdentityLight.png | `5c7511742300adb6ab0abebe6cdb5c6cbefa1a3cf588830c41e47d16d149953f` |
| drill-buddy-launch-identity-reverse.png | LaunchIdentity.imageset/LaunchIdentity.png | `ef9bba2b017ed5dab7da6b9595ab9c3b1115bd580466f667e7fa5efe7d0d7503` |

## 本地验证

从记录大师仓库根目录执行。浏览器需要 Playwright 和相应内核，使用本地依赖或通过 `CODEX_ARTIFACT_NODE_MODULES` 指向已安装 Playwright 的 node_modules。截图与 JSON 默认写入 output/validation/launch-screen 下，也可通过 `BM_LAUNCH_VALIDATION_OUTPUT` 指定单独目录。验证全用合成数据与本机回环地址。

```sh
node --test collaboration/test/launch-screen.test.mjs collaboration/test/admin.test.mjs
node scripts/validation/validate-launch-editor.cjs
BM_LAUNCH_BROWSER=webkit node scripts/validation/validate-launch-editor.cjs
python3 scripts/validation/validate-launch-upload-gateway.py < collaboration/deploy/nginx-v3.conf
```

网关测试需本机 Nginx，上传专用路径限 3 MiB，其余后台请求限 4 KiB，应用 API 限 18 MiB。测试以本地合成上游替代模板端口。真实环境的端口与日志设置须另行核对。以上命令不验证真实设备的离线冷启动，也不执行线上上传或发布。
