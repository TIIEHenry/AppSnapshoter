---
title: "时间线系统"
type: system
status: active
updated: 2026-06-18
summary: "按时间区域跨分组浏览快照，热力图、搜索、多选批量操作"
---

# 时间线系统

## 概述

时间线是首页底部导航的第二个 Tab（顺序：`存档 | 时间线 | 应用`），按时间区域跨分组展示有快照的应用，支持多选批量恢复、删除和导出。2026-06 的设计底稿在 [时间线功能设计](TIMELINE_FEATURE.md)；和本页冲突时以本页和代码为准。

## 文件结构

> 源码路径：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/`

| 文件 | 职责 |
|------|------|
| `TimelineFragment.kt` | 主 Fragment，日期 Chip、可折叠搜索、热力图、多选 |
| `TimelineAdapter.kt` | RecyclerView 适配器，多选、搜索高亮；长按与单击同绑 `item_content` |
| `TimelineViewModel.kt` | ViewModel，多选状态、时间范围、批量操作 |
| `TimelineRepository.kt` | 数据查询，从 `SnapshotViewModel.groupList` 内存过滤 |
| `TimelineModels.kt` | 数据模型：`TimelineEntry`、`TimelineEntryKey`、`TimeRange`、`TimePreset` |
| `TimelineGrouping.kt` | 时间段分组逻辑 |
| `TimelineDateFormats.kt` | 按界面语言取日期格式 |
| `TimelineListItem.kt` | 列表项模型 |
| `TimelineBatchOperator.kt` | 批量恢复/删除/导出操作 |
| `TimelineHeatmapView.kt` | 热力图自定义 View |
| `TimelineStickyHeaderDecoration.kt` | RecyclerView 粘性头部装饰 |
| `TimelineTextHighlight.kt` | 搜索文本高亮 |
| `RestoreStrategyDialog.kt` | 恢复策略选择对话框 |

## 核心特性

- **数据源**：内存过滤 `SnapshotViewModel.groupList`，不额外扫盘
- **列表粒度**：`(groupId, packageName, userId)` 一行
- **时间筛选**：`TimePreset` 枚举（TODAY、YESTERDAY、LAST_7_DAYS、LAST_30_DAYS、CUSTOM）。Chip 选中态以 `TimelineViewModel.timeRange` 实际生效的预设为准；「自定义」Chip 靠点击打开日期选择器，已选中时再点也能改区间，取消则回到打开前的 Chip 与区间
- **查询**：`TimelineViewModel` 经 `LatestQueryRunner` 查询，新查询取消旧查询，只有最后一次的结果写入 `entries`（AS-24）
- **日期显示**：分组标题、热力图、自定义 Chip 由 `TimelineDateFormats` 按界面语言取格式（`DateFormat.getBestDateTimePattern`），不写死中文「年/月/日」
- **热力图**：`TimelineHeatmapView` 颜色深浅表示快照密度
- **搜索**：`CollapsibleSearchController` + `layout_search_field`；Chip 行右侧图标展开，`TimelineTextHighlight` 高亮匹配文本
- **粘性头部**：`TimelineStickyHeaderDecoration` 日期分组标题固定顶部
- **批量操作**：长按进入多选后，`TimelineBatchOperator` 执行恢复/删除/导出；导出覆盖目标目录里已有的同名内容，只有拿到全局批处理锁才清空多选（AS-12）
- **恢复策略**：`RestoreStrategyDialog` 选择 NEWEST_FIRST 或 OLDEST_FIRST

## 数据流

```mermaid
graph TD
    A[SnapshotViewModel.groupList] -->|内存过滤| B[TimelineRepository]
    B -->|TimeRange 筛选| C[TimelineViewModel]
    C -->|分组| D[TimelineGrouping]
    D -->|列表项| E[TimelineAdapter]
    E --> F[TimelineFragment]
    F -->|多选| G[TimelineBatchOperator]
    G -->|恢复| H[ArchiveRestorer]
    G -->|删除| I[deleteRecursively]
    G -->|导出| J[copyRecursively]
```

## 设计文档

完整设计文档见 [时间线功能设计](TIMELINE_FEATURE.md)，原始子文档在 `docs/timeline/`（8 篇）。

## 涉及模块

| 模块 | 职责 |
|------|------|
| [`app`](../../modules/app/INDEX.md) | 全部 UI 组件和 ViewModel |
| [`provider`](../../modules/provider/INDEX.md) | 批量恢复/删除/导出的 Root 服务调用 |

## 相关文档

- [存储策略](../../architecture/cross-cutting/storage.md) — 快照文件布局
- [时间线功能设计](TIMELINE_FEATURE.md) — 详细设计文档
