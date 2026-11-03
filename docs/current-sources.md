# 现行权威表

同一主题有多篇文档时，只读「现行」列。这篇表会随旧文归档而变短；每个主题只剩一份正文之后，连这张表一起删掉。

| 主题 | 现行 | 不要当成现行规则 |
|---|---|---|
| 文档怎么写、怎么检查 | [开发规范](standards/development.md)，格式以 `scripts/wiki/formats.md` 为准 | [DOCS-SPEC.md](../archive/docs/DOCS-SPEC.md) 的 frontmatter 必填规则；`docs/templates/` 旧模板 |
| 文档系统为什么分成现在的目录 | [文档系统决策](decisions/document-system.md) | [ADR-001](../archive/dev/decisions/001-two-layer-doc-system.md)、`dev/roadmap/active/phase-doc-system.md` |
| 快照破坏性操作的顺序 | [snapshot-operation-safety.md](decisions/snapshot-operation-safety.md) | [旧编号稿](../archive/dev/decisions/002-snapshot-operation-safety.md) |
| 时间线的当前行为 | [时间线系统](systems/timeline/INDEX.md) | [docs/timeline/](timeline/01-overview.md) 与两份 `TIMELINE_FEATURE.md`（已实施的设计底稿；和系统页冲突时以系统页和代码为准） |
| 分组批量恢复 | [GROUP_BATCH_RESTORE.md](systems/snapshot/GROUP_BATCH_RESTORE.md) 及其章节目录 | 章节开头的「落地前」描述不是第二套现状；未做项只以总览里的两条例外为准 |
| 2026-08 架构审查 | [审查记录](../dev/reviews/2026-08-architecture/README.md) | 不要把它放回 `docs/architecture/` 当设计正文 |
| 模块说明 | 各模块 `README.md` | `docs/modules/*/INDEX.md` 是明细，不是第二套入口 |
| 旧架构长文的去向 | [架构总览](architecture/overview.md) | [STRUCTURE.md](STRUCTURE.md) |
