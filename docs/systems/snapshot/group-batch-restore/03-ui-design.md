---
title: "Group 批量恢复 — UI 设计"
type: system
status: draft
updated: 2026-06-18
summary: "组头布局重构、批量操作菜单与配置对话框"
---

# UI 设计

[← 返回索引](../GROUP_BATCH_RESTORE.md)

---

## 3.1 组头布局重构

### 设计目标

- 为批量恢复腾出入口，**不增加独立按钮数量**（`btn_archive_all` → `btn_batch` 菜单）
- 长组名可读（单行省略，不被图标挤没）
- 保持与现有 Material 图标风格一致

### 布局结构

保持 **单行**：标题与工具栏并列，标题 `layout_weight=1` 占据剩余宽度。

```text
┌─────────────────────────────────────────┐
│ 游戏组（较长名称…）  [↻] [+] [⇅] [⚙] [▾] │  ← 标题 + 工具栏（同行）
└─────────────────────────────────────────┘
│  （应用列表 / 折叠区，与现有一致）         │
└─────────────────────────────────────────┘
```

### 尺寸规范

| 元素 | 改版前 | 实施后 |
|------|--------|--------|
| 标题字号 | 18sp | **17sp** |
| 标题行 | 与按钮同行 | **与按钮同行**，`layout_weight=1`，`maxLines=1`，`ellipsize=end` |
| 图标按钮 | 40×40dp，margin 4dp，padding 8dp | **36×36dp**，margin **3dp**，padding **7dp** |
| 工具栏 | 与标题同一 `LinearLayout` | 同行 `horizontal`，`gravity=center_vertical` |

> 首版曾尝试双行 + 32dp 以缓解宽度压力；真机反馈标题与按钮分离、触控区偏小后，改回单行并取 17sp / 36dp 折中尺寸。

### 按钮映射

| id | 图标 | 功能 | 变更 |
|----|------|------|------|
| `group_title` | — | 点击折叠/展开；长按分组设置 | 保留，与按钮同行，`layout_weight=1` |
| `btn_confirm` | check | 确认自定义排序 | 保留，同行 |
| `btn_refresh` | refresh | 刷新组内应用 | 保留；长按统计 |
| `btn_add` | app_add | 添加应用 | 保留 |
| `btn_move` | group_sort | 排序 PopupMenu | 保留 |
| `btn_tune` | tune | 分组配置 | 保留 |
| ~~`btn_archive_all`~~ | briefcase_download_outline | — | **移除独立按钮**（收入菜单项） |
| **`btn_batch`** | **layers / ic_folder_open**（待选，勿复用 `briefcase_download_outline`） | **批量操作 PopupMenu** | **新增** |

### 批量操作菜单（`btn_batch`）

```text
┌──────────────────┐
│ 全部归档          │  → 现有 GroupBatchArchiver.archiveAllApps()
│ 批量恢复…         │  → 打开 GroupBatchRestoreDialog
└──────────────────┘
```

- 点击 **全部归档**：行为与现有一致（简单确认对话框）
- 点击 **批量恢复…**：打开配置对话框（见 3.2）

### 备选方案（若 36dp × 6 仍偏紧）

将 **排序**、**设置** 收入 `btn_more`（⋮）溢出菜单，工具栏仅保留 `[↻] [+] [批量] [⋮]`。当前单行 + 36dp 在常见屏宽下可接受；真机若仍拥挤再启用溢出。

### 批量进行中 UI 状态

- `SnapshotViewModel.isBatchRunning == true` 时（存档 Tab **与** 时间线 Tab 共用）：
  - 禁用 `btn_batch`、各应用恢复入口
  - 可选：组内 `GroupItemAdapter` 整体 `alpha=0.5`
- 后触发的批量操作 Toast 提示「已有批量任务进行中」

---

## 3.2 批量恢复配置对话框

新建 `dialog_group_batch_restore.xml`，**一次配齐** 范围与快照策略。

### 线框图

```text
┌─ 批量恢复 ──────────────────────────────┐
│                                          │
│ 恢复范围                                  │
│  ○ 未安装的应用 (3)                       │
│  ● 全部有快照的应用 (8)                   │
│  ○ 自上次恢复以来 (2)                     │
│                                          │
│ ─────────────────────────────────────    │
│                                          │
│ 快照选择                                  │
│  ● 最新快照                               │
│  ○ 最旧快照                               │
│  ○ 与上次恢复相同                         │
│                                          │
│ ─────────────────────────────────────    │
│                                          │
│ 预览：将恢复 8 个应用                     │
│ ⚠ 已安装的应用将被清除数据并覆盖为存档状态  │
│                                          │
│              [取消]    [开始恢复]         │
└──────────────────────────────────────────┘
```

### 交互规则

| 规则 | 说明 |
|------|------|
| 实时预览 | 切换任一 Radio 时调用 `GroupBatchRestorePlanner.preview()` 更新括号内数字与底部预览文案 |
| 零命中 | 「开始恢复」按钮 **disabled**；预览区说明原因（如「没有符合范围的应用」） |
| 默认值 | 范围 = **全部**；快照 = **最新** |
| 破坏性警告 | 始终显示；不再额外弹二次确认（若评审要求更保守，可加最终确认） |
| 「与上次相同」 | 无记录的应用在预览脚注中标注「N 个应用将回退为最新快照」 |

### 字符串资源

新文案统一进 `strings.xml`（`GroupBatchArchiver` 等批量操作文案已迁移，见 `group_batch_*` 键）：

- `group_batch_restore_title`
- `group_batch_menu_archive` / `group_batch_menu_restore`
- `group_batch_restore_scope_*`
- `group_batch_restore_strategy_*`
- `group_batch_restore_preview`
- `group_batch_restore_warning`

---

## 3.3 执行进度对话框

复用 `GroupItemsProgressDialog`，字段映射：

| 对话框字段 | 批量恢复展示内容 |
|------------|------------------|
| 总进度 | 计划内应用数 |
| 当前序号 | 第几个应用 |
| `setLabel` | 应用 label |
| `setPackageName` | 包名 |
| `setCurrentItem` | 正在恢复的快照名（如 `2026-06-17_120000`） |

### 结束状态

与 `GroupBatchArchiver.updateDialogFinishState` 对齐：

- 总耗时
- 成功 / 失败数量
- 失败按钮 → 错误列表（带 icon、label、异常详情）
- 成功按钮 → 成功列表

### 取消行为

与时间线批量恢复相同，两者共用 `runGroupRestoreLoop`，语义以 [取消正在进行的恢复](../../../decisions/restore-cancellation.md)（AS-07）为准：

- 点取消 → `TaskSession.cancel()`；**当前应用**做完（含权限、SSAID 和恢复记录），不启动下一项
- 取消后完成按钮变为「强制取消」（`setFinishButtonAsForceCancel`）→ `TaskSession.cancel(force = true)`：立即对当前解压任务调用 `ITaskHandler.cancel()`，该项目标目录保持原样，剩余项、权限、SSAID 不做，不写恢复记录；该应用以「已强制取消，应用处于部分恢复状态。已替换：…；未替换：…」进失败名单。`pm install` 已发起时等它返回再生效
- 改写起点（预检通过、强停之前）前被取消的应用不进成功或失败名单，也没有改动
- 页面销毁等协程取消不中断已开始改写的应用，循环在下一个应用之前停下

---

## 3.4 用户操作流程

```mermaid
flowchart TD
    A[点击组头 btn_batch] --> B{选择菜单项}
    B -->|全部归档| C[现有归档确认对话框]
    B -->|批量恢复…| D[GroupBatchRestoreDialog]
    D --> E{预览数量 > 0?}
    E -->|否| F[开始恢复 disabled]
    E -->|是| G[用户点击开始恢复]
    G --> H[GroupBatchRestorer 串行执行]
    H --> I[GroupItemsProgressDialog]
    I --> J{完成}
    J --> K[成功/失败汇总]
    J --> L[loadGroups + RestoreRecord 写入]
```
