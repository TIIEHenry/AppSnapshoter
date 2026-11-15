# 文档审查（2026-11-12）

状态：执行中。范围：对照现行文档和工作区代码（HEAD `154e90d`，含未提交改动），查会把人或代理带去错误操作的陈述。负责：agent:docs-reviewer。

上一轮文档对照是 [2026-11-06 架构审查 r06](../2026-11-06-architecture/r06-docs-drift.md)，其中 7 条已有落地记录。本轮不重审那 7 条已经按当时代码改过的段落，也不把 [现行权威表](../../../docs/current-sources.md) 已声明为设计底稿的 `docs/timeline/` 和两份 `TIMELINE_FEATURE.md` 再列一遍。十六路审查明确不看 `docs/`。

抽查过、这次没有单列的：`security.md` 与 `root-service.md` 的重绑描述和 `AppManagerImpl` 经 `RootServiceBinding.await()` 取服务一致；压缩侧父进程死亡信号与 `tar-cli.c`、`TarCliLaunch.kt` 一致；时间线热力图点一天会切到该日；`systemapi` 源文件数是 21；存储布局树里的 `yyyyMMdd_HHmmss_SSS` 目录与 `ArchiveMaker`、`PackageDirLayout` 一致。批量恢复总览里的另一条例外「记住上次对话框选项」仍没有持久化。

## 分路

| 路 | 主题 | 范围 | 文件 |
|---|---|---|---|
| r01 | 现行文档与代码 | 用户指南、快照系统页、分组批量恢复权威页 | [r01-current-docs.md](r01-current-docs.md) |

三条都还是待核对。核对人不能是作者。方案已于 2026-11-13 落到文档，记录在各条的「落地」里。
