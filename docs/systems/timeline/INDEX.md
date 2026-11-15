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
- **时间筛选**：`TimePreset` 枚举（TODAY、YESTERDAY、LAST_7_DAYS、LAST_30_DAYS、CUSTOM）。Chip 选中态以 `TimelineViewModel.timeRange` 实际生效的预设为准；今天、昨天按查询当天滚动，选中时的端点不固定；「自定义」Chip 靠点击打开日期选择器，已选中时再点也能改区间，取消则回到打开前的 Chip 与区间
- **查询**：`TimelineViewModel` 经 `LatestQueryRunner` 查询，新查询取消旧查询，只有最后一次的结果写入 `entries`（AS-24）。「今天」「昨天」按查询当天重算（AS-24.3）
- **日期显示**：分组标题、热力图、自定义 Chip 由 `TimelineDateFormats` 按界面语言取格式（`DateFormat.getBestDateTimePattern`），不写死中文「年/月/日」
- **热力图**：`TimelineHeatmapView` 颜色深浅表示快照密度。点中某一格切到该日（AS-71）
- **搜索**：`CollapsibleSearchController` + `layout_search_field`；Chip 行右侧图标展开，`TimelineTextHighlight` 高亮匹配文本
- **粘性头部**：`TimelineStickyHeaderDecoration` 日期分组标题固定顶部
- **批量操作**：长按进入多选后，`TimelineBatchOperator` 执行恢复/删除/导出。删除在包级锁内以磁盘清单的 `locked` 为准，已锁定的不删（AS-41）。导出覆盖目标目录里已有的同名内容，只有拿到全局批处理锁才清空多选（AS-12）。恢复和导出跑在 `BatchProgressCenter.scope`，进度框由 `MainActivity` 的 `BatchProgressHost` 按进程级状态显示，离开时间线页或 Activity 重建都不中断（AS-39）
- **导出布局**：`{目标}/{分组 id}/{userId}/{包名}/` 与分组里的包目录同构，下面是快照目录和 `apks/{versionCode}/`；共享 APK 的描述文件与载荷随快照一起复制，只有旧名 `{size}` 时取旧名，拿到别处可以直接作为包目录恢复（AS-12.3）
- **恢复策略**：`RestoreStrategyDialog` 选择 NEWEST_FIRST 或 OLDEST_FIRST。同一应用在多个分组各占一行时，按包名和 userId 合并后只恢复一次（AS-72）。点导出时把待导出条目放进 ViewModel，选择目录回来后取出一次（AS-12.4）。没有所有文件访问页时换下一个入口，全部失败只在检查对话框里说明（AS-73）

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
    G -->|删除未锁定快照| I[ArchiveManager.deleteArchive]
    G -->|导出快照与共享 APK| J[copyRecursively]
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
