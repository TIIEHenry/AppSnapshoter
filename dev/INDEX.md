# 开发入口

| 什么时候读 | 记录 |
|---|---|
| 看进行中的工作和已落地计划 | [实施计划总览](plans/overview.md) |
| 接架构加固 | [架构加固第二期](plans/2026-11-arch-hardening.md)（接替 [2026-08 架构加固](plans/2026-08-arch-hardening.md)，旧计划待归档） |
| 提交尚未分诊的事项 | [待办收件箱](inbox/README.md) |
| 看 2026-08 审查结论 | [架构审查](reviews/2026-08-architecture/README.md) |
| 看 2026-10-24 分路审查 | [审查索引](reviews/2026-10-24/review-2026-10-24.md) |
| 看 2026-11-06 架构重审（43 条已核对，待签收） | [架构审查](reviews/2026-11-06-architecture/README.md) |
| 看 2026-11-06 项目全量审查 | [项目全量审查](reviews/2026-11-06-project/README.md) |
| 查旧的决策编号 | [dev/decisions](decisions/INDEX.md)；新决定写在 [docs/decisions](../docs/decisions/document-system.md) |
| 查接入前的文档系统任务单 | `dev/roadmap/active/phase-doc-system.md` 已替代，不要按它新建文档。现行约定见 [文档系统决策](../docs/decisions/document-system.md) |

已结束的计划仍留在 `dev/plans/` 时，标题下应写「已完成」。归档用 `python3 scripts/wiki/wiki.py archive <路径> --root .`，目标是根 [archive/](../archive/INDEX.md)。不要把新文件移进 [dev/roadmap/archive/](roadmap/archive/README.md)。

`dev/reviews/2026-10-24/` 是接入前按路拆开的审查稿，约 30 个文件，目录预算因此写成 40。它没有按「一路一文件、问题一节」整理，所以没有 `README.md`。新审查不要再照这个密度拆文件。

状态以各计划标题下的第一行为准。总览表格与这一行不一致时，以标题下第一行为准。
