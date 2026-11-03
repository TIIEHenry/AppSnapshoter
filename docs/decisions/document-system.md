# 决策：按 ProjectWiki 组织文档

状态：当前有效。范围：本仓库的文档布局、入口和检查。

## 问题与约束

仓库里已经有 `docs/` 与 `dev/`，但规范要求 frontmatter，决策放在 `dev/decisions/`，模块说明集中在 `docs/modules/`，审查和技能计划有的写在 `docs/` 里。人和 Agent 无法从文件位置判断一篇文档现在还算不算数。

[ADR-001](../../archive/dev/decisions/001-two-layer-doc-system.md) 把知识与行动分开，这个区分仍然成立。它没有规定归档根、状态行、模块入口和提交检查。

## 决定与理由

采用 ProjectWiki 的文档模型，而不是把 ProjectWiki 仓库的产品需求抄进本项目。

- `docs/` 继续放当前需求、原则、设计和仍约束行为的决策。`dev/` 放计划、审查和待处理项。已结束的过程和新的整篇归档进入根 `archive/`，用工具搬迁并改写链接。
- `dev/roadmap/archive/` 登记为旧的历史根，只保留接入前已经放在那里的路线图说明。新归档不再使用它。
- 仍约束行为的决定放在 `docs/decisions/`，文件名写主题，不申请 `001`、`002` 这种全局序号。快照破坏性操作的顺序见 [snapshot-operation-safety.md](snapshot-operation-safety.md)。
- 每个 Gradle 模块用自己的 `README.md` 做入口。`docs/modules/*/INDEX.md` 里的长清单先留在原地，由模块 README 链出去。不为了对齐目录而一次性搬家。
- 正文不要求 frontmatter。计划、决策和待处理项在一级标题下第一行写状态。需求用编号、状态和可检查的验收条件，下游只引用编号。
- 检查工具放在 `scripts/wiki/`。范围、预算和提醒登记在 `docs/wiki.json`。`dev/reviews/*` 的文件数上限写成 40，因为 2026-10-24 那次审查已经按路拆成约 30 个文件；新审查应一路一个文件、问题写在小节里，不要再按这个密度拆。那次审查没有 `README.md`，所以不会被审查格式检查当成一次新审查。下一次审查按 `scripts/wiki/formats.md` 建 `dev/reviews/<开始日期>-<主题>/README.md`。
- `AGENTS.md` 的字符预算是 12000。Root 隔离、`SnapshotViewModel` 的协程和作用域、应用目录加载这几条曾经反复写错，所以留在入口里；控件尺寸留在界面壳文档。

## 影响与退出条件

已有专题文档保持原路径，链接不断。新文档如果再写一套 frontmatter 必填规则，或把仍生效的决定放回 `dev/decisions/`，这项决定就被破坏。

整项文档模型被另一套系统替代时，新增决策并把本篇标为「被替代」。普通措辞修订直接改本篇，不另建文件。

## 现行约束与入口

- [AGENTS.md](../../AGENTS.md)
- [知识入口](../INDEX.md)
- [开发规范](../standards/development.md)
- [现行权威表](../current-sources.md)
- 被替代的记录：[ADR-001](../../archive/dev/decisions/001-two-layer-doc-system.md)
