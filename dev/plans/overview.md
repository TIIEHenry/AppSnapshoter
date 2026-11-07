---
title: "实施计划总览"
type: plan
status: active
updated: 2026-11-07
summary: "所有实施阶段概览、里程碑和当前焦点"
---

# 实施计划总览

状态：当前有效。
覆盖需求：无（总览本身不实现需求）。

## 阶段列表

| 阶段 | 状态 | 计划文件 | 说明 |
|------|------|---------|------|
| 核心功能 | completed | — | 快照/恢复、压缩管线、分组管理 |
| 时间线 v1.0 | completed | — | 时间线 Tab MVP |
| 时间线 v1.1 | completed | — | 批量操作、热力图 |
| 时间线 v1.2 | completed | — | 恢复策略、UI 优化 |
| 文档系统 | 已替代 | `dev/roadmap/active/phase-doc-system.md` | 2026-06 的任务单；现行约定见 [文档系统决策](../../docs/decisions/document-system.md) |
| 架构加固 | 阻塞 | [2026-08-arch-hardening](2026-08-arch-hardening.md) | 任务契约重写、FIFO 看门狗、root 边界收口（源于[架构审查 2026-08](../reviews/2026-08-architecture/README.md)）；已由第二期接替，待归档 |
| 架构加固第二期 | 执行中 | [架构加固第二期](2026-11-arch-hardening.md) | 恢复取消、额外项目允许域、Root 表面收窄、边界机械检查、任务契约（源于[架构审查 2026-11-06](../reviews/2026-11-06-architecture/README.md)） |
| 分组集 | 已归档 | [2026-08-group-set](../../archive/dev/plans/2026-08-group-set.md) | 父目录组织多个分组；存档 Tab 连续成块（[设计](../../docs/systems/snapshot/GROUP_SET.md)） |
| 分组集折展性能 | 已归档 | [2026-08-group-set-expand-perf](../../archive/dev/plans/2026-08-group-set-expand-perf.md) | 折展/一键折叠改走内存再投影（[方案](../../docs/systems/snapshot/group-set-expand-perf.md)） |
| 分组应用归属 | 已归档 | [2026-08-group-membership](../../archive/dev/plans/2026-08-group-membership.md) | Phase 1 已落地；Phase 2 体验可选（[设计](../../docs/systems/snapshot/GROUP_MEMBERSHIP.md)） |
| 应用 Tab Item Popup | 已归档 | [2026-08-23-apps-tab-item-popup](../../archive/dev/plans/2026-08-23-apps-tab-item-popup.md) | 长按 popup：归属组 + 加入独立组 / 详情 / 卸载（[方案](../../docs/systems/snapshot/APPS_TAB_ITEM_POPUP.md)） |
| 应用 Tab 加入集内组 | 已归档 | [简报](../../archive/dev/plans/2026-08-23-apps-tab-join-set-groups-brief.md) | `joinTargets` 含集内组，显示为「集名 / 组名」 |

## 当前焦点

架构加固以 [架构加固第二期](2026-11-arch-hardening.md) 为准，状态执行中。它接替阻塞的 [2026-08-arch-hardening](2026-08-arch-hardening.md)：旧计划的 D3、D4、D7 已作废或完成，其余项分进第二期的六批。各批开工前要先过「开工门槛」：2026-11-06 修复的真机验收、r06 文档漂移（除 `DESIGN.md` 待用户确认的部分外已改，2026-11-07）、r04-2 先修。应用 Tab 加入集内组已经落地，简报在历史索引里。

分组应用归属 Phase 1 已落地（implemented）；可选 Phase 2 体验项见设计。

分组集已落地（implemented）；可选：时间线「集名 / 分组名」。折展性能 Phase A 已落地（implemented）：[2026-08-group-set-expand-perf](../../archive/dev/plans/2026-08-group-set-expand-perf.md)。

## 历史计划

已经做完、且结论写回 `docs/` 的计划，用 `python3 scripts/wiki/wiki.py archive <路径> --root .` 收到根 `archive/`。不要再移进 `dev/roadmap/archive/`。
