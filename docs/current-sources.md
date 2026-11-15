# 现行权威表

同一主题有多篇文档时，只读「现行」列。这篇表会随旧文归档而变短；每个主题只剩一份正文之后，连这张表一起删掉。

| 主题 | 现行 | 不要当成现行规则 |
|---|---|---|
| 文档怎么写、怎么检查 | [开发规范](standards/development.md)，格式以 `scripts/wiki/formats.md` 为准 | [DOCS-SPEC.md](../archive/docs/DOCS-SPEC.md) 的 frontmatter 必填规则；`docs/templates/` 旧模板 |
| 文档系统为什么分成现在的目录 | [文档系统决策](decisions/document-system.md) | [ADR-001](../archive/dev/decisions/001-two-layer-doc-system.md)、`dev/roadmap/active/phase-doc-system.md` |
| 快照破坏性操作的顺序 | [snapshot-operation-safety.md](decisions/snapshot-operation-safety.md) | [旧编号稿](../archive/dev/decisions/002-snapshot-operation-safety.md) |
| 取消正在进行的恢复 | [restore-cancellation.md](decisions/restore-cancellation.md) | 2026-10-24 审查 r10-2、r15-2 的取消结论（2026-11-07 实施后，[INSTANCE.md](systems/snapshot/INSTANCE.md) 与 `group-batch-restore/` 已改为本篇语义） |
| 额外项目的路径允许域 | [extra-item-restore-target.md](decisions/extra-item-restore-target.md) | [安全策略](architecture/cross-cutting/security.md) 里「快照文件被篡改为低风险」的评级 |
| 时间线的当前行为 | [时间线系统](systems/timeline/INDEX.md) | [docs/timeline/](timeline/01-overview.md) 与两份 `TIMELINE_FEATURE.md`（已实施的设计底稿；和系统页冲突时以系统页和代码为准） |
| 分组批量恢复 | [GROUP_BATCH_RESTORE.md](systems/snapshot/GROUP_BATCH_RESTORE.md) 及其章节目录 | 章节开头的「落地前」描述不是第二套现状；未做项只以总览里「记住上次对话框选项」为准 |
| 2026-08 架构审查 | [审查记录](../dev/reviews/2026-08-architecture/README.md) | 不要把它放回 `docs/architecture/` 当设计正文 |
| 模块说明 | 各模块 `README.md` | `docs/modules/*/INDEX.md` 是明细，不是第二套入口 |
| 进程拓扑、Root 通道、Root 连接与重连 | [Root 服务架构](architecture/root-service.md)，连接与重连看其中「连接生命周期」 | [架构总览](architecture/overview.md) 的分层图只是概览；[安全策略](architecture/cross-cutting/security.md) 只链接重连行为，不另写 |
| 安全不变量与对外控制面 | [安全策略](architecture/cross-cutting/security.md) | `DESIGN.md`「Root 操作安全隔离」写的是设计目标，不是现状依据 |
| 存储布局与配置持久化 | [存储策略](architecture/cross-cutting/storage.md)；MMKV 与 JSON 怎么分工见 [配置持久化分工](decisions/config-persistence-split.md)；已提交清单怎样改写、`formatVersion` 的含义见 [快照清单的格式版本与原子更新](decisions/snapshot-manifest-format-version.md) | 2026-11-07 之前 `DESIGN.md` 的「MMKV 作为唯一配置持久化」已被该决策推翻 |
| 压缩管线与 tar 启动方式 | [压缩管线](architecture/compression-pipeline.md)；压缩器为什么留在 app 进程且仍用 AIDL 类型见 [进程内压缩沿用 AIDL 类型](decisions/in-process-compressor-aidl-types.md) | [io-tar 模块页](modules/io-tar/INDEX.md) 只描述 `TarJNI` 的解压路径，不代表压缩侧 |
| 旧架构长文的去向 | [架构总览](architecture/overview.md) | [STRUCTURE.md](STRUCTURE.md) |
