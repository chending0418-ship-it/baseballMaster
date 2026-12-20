# 记录大师工作规则

先读[工作区规则](../../AGENTS.md)与[总导航](../../management/AGENT-GUIDE.md)，核对真实 Git 根、分支和未提交内容，再进入对应平台 CURRENT。

- 本分支采用阶段一目录约定：iOS 唯一入口为 `ios/docs/CURRENT.md`，Android 为 `android/docs/CURRENT.md`。根 `docs/README.md` 只导航。本分支中这些平台路径替代上层规则的旧 `docs/CURRENT.md` 和根 `docs/plans/` 约定；尚未同步本 PR 的旧分支仍使用自己的旧入口。
- iOS 的每个开发、维护和发布版本在 `ios/docs/plans/<版本> 发布功能计划.md` 维护单份计划；Android 使用 `android/docs/plans/`。3.1.0 同样归入 iOS 的计划目录，按用户 2026-11-05 更正取消根目录例外。开发日志不替代计划。
- iOS／服务入口保持 `apps/baseball-scorekeeper/`，Android 保持 `apps/baseball-scorekeeper-android/`；分别在所属工作树修改。隔离的迁移评审 worktree 只承担本次跨目录整理。
- 新任务从最新 `main` 建立分支；平台、服务及契约改动通过 PR 合回共同 `main`。可使用 `codex/ios/`、`codex/android/`、`codex/services/`、`codex/contracts/`、`codex/repo/` 前缀。只有用户明确授权才合并，不直接推 main、不强推、不改写历史。
- 本阶段 iOS 工程、Swift／Kotlin 业务源码、包名、版本与签名保持原状；服务仍由 iOS／服务入口维护 `live/` 和 `collaboration/`，不移动、不部署。
- `contracts/fixtures/` 保存既有合成样例及原 manifest。跨平台记分判定和统计口径先改 [KMP 共用源码与回归用例](shared/scoring-engine/README.md#change-scoring)，再核对 iOS 和 Android 正式路径。两端分别维护适配、原生交互、存储、权限、文件兼容和未迁移的历史重放。不要编辑生成代码或在两端复制新规则。样例测试不替代实际互导验收。
- 功能、验证与交付变化后同步所属版本计划和平台 CURRENT。发布状态以用户确认或实际回执为准，实施、打包、分发、服务部署、上传、审核与上架分别记录。
- 每个工作树的产物保留在其真实 `output/`；归档、签名、私有原件及测试证据继续被忽略。可编辑源稿纳入 Git，不建立旧路径软链接或目录替身，不覆盖其他聊天的改动。
- 旧 CURRENT 的新增状态必须按平台／服务内容分流到新入口；归位清单中的快照路径不能作为更新目标。合入旧 PR 前用 `verify-docs-contracts.py --archive-tree <候选树>` 核对 94 份受保护归档；恢复原有业务工作后用 `--layout-only` 检查，步骤见 `docs/maintenance/2026-11-05-stage1-adoption.md`。
- 历史原文与冻结产物保留日期及内容；迁移映射见 `docs/maintenance/2026-11-05-stage1-path-map.json`。品牌与宣传沿用工作区品牌规范。
- 本次只整理文档、契约及必要的工具路径，创建独立 PR；不合并、不部署、不上传、不触发长时性能或 soak 测试。

## App Store 交付核对

- 复用最近一次用户认可的设备图设计和发布脚本。3.3.0 以 3.1.4 品牌设备图、3.0 标题及搜索结果为准，源稿见 `scripts/release/render-appstore-3.3.0.cjs`。真实界面按设备独立取图，原始截图留在 proof。
- 交付前以当次后台和 Apple 规格核对像素、设备、方向与编辑推荐安全区。当前 iPhone 6.3 英寸 1206 × 2622、iPad 13 英寸 2064 × 2752、iPhone 6.9 英寸 1320 × 2868 分目录核验。标题和搜索结果各自验收。检查总览、文字、双标志与场地画面，校验压缩包和归档构建号后交付。
