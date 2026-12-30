# 服务候选与发布回执核对

只使用本地 Git、离线清单和合成数据。每次发布前分别确认记录大师与官网的评审提交。以下脚本读取两棵工作树的 **HEAD**，不纳入工作区的未提交内容。官网仓库根目录传给 `SITE`，所有命令从记录大师仓库根目录执行。

## 本地回归

```sh
node --test collaboration/test/*.test.mjs live/test/*.test.mjs
python3 -B scripts/validation/test_service_bundle.py
node scripts/validation/smoke-service-bundle.mjs "$SITE"
```

最后一条命令在系统临时目录构建两套服务，从内存数据库启动回环服务，检查健康响应、两个开屏入口、后台资源、观众页、回看和 OBS 静态文件。完成后清理临时目录。输出 JSON 记录两仓库提交号、各运行路径校验值、网关模板、OBS 单独提供的资源及实测端点。

## 分发前检查

要保留本地候选，在忽略目录中为每次检查选择新的空路径。下面的 `CANDIDATE` 目录本身必须尚未创建。不要将它指向线上目录。用只读的 `--check` 验证临时组装后有没有被替换或遗漏的文件。

```sh
python3 scripts/validation/verify-service-bundle.py --website "$SITE" --prepare "$CANDIDATE"
python3 scripts/validation/verify-service-bundle.py --website "$SITE" --check "$CANDIDATE"
```

- 球队与独立直播从同一份 `live/server.mjs` 生成。两个调用方也须匹配同一提交。临时目录中仅包含服务运行文件和官网提供的四份回看资源，无生产库、密钥或运维配置。缺文件、多文件、符号链接或摘要不同会终止检查。
- 另按[开屏回归说明](2026-12-30-launch-screen-reconciliation.md)验收上传专用路由与两款 App 的隔离。网关模板摘要只对应仓库模板。独立网关的环境端口、日志选项与 OBS 映射须按实际配置另核。
- 官网独立使用 `website/scripts/verify-scorekeeper-release.cjs` 检查页面、版本与 Android 分发物。网页不能从球队包反向恢复。

## 正式上线后的例行核对

在获准上线后的回执流程中保留实际发布的两个提交号、服务清单、真实生效的网关与额外静态资源摘要。将 `RECEIPT` 设为本机保存的代码清单或已脱敏的生产核对 JSON，以发布提交再次核对。脚本不会联网、切换分支或操作服务。

```sh
python3 scripts/validation/verify-service-bundle.py --website "$SITE" --audit "$RECEIPT"
```

清单的 `files` 键为 `team/…`、`live/…`、`website/…` 相对路径，值为 SHA-256 或含 `production` 摘要的逐文件记录。OBS 独立托管时可用 `publicReads` 提供状态为 200 的对应文件摘要。历史 Android 包须提供实际摘要，不能只读校验文本就认定整包已验证。缺证据或摘要不符时返回非零，`observed` 为空表示尚无这份文件的证据。额外运行文件单列阻止通过。测试、部署文档及两个历史跳转页另列，跳转需实际回读。

候选文件校验不能替代服务器运行验证。上线后再检查应用进程实际路径、接口、重定向、旧版本兼容与网关规则。发现偏差应先定位文件的发布来源，保留旧证据和回退点。满七天后再复查相关临时工作树。
