---
title: "Group 批量恢复 — 边界、测试与实施计划"
type: system
status: draft
updated: 2026-06-17
summary: "边界情况、性能与测试范围、Phase 划分与验收标准"
---

# 边界 / 测试 / 实施计划

[← 返回索引](../GROUP_BATCH_RESTORE.md)

---

## 6.1 边界情况

| 场景 | 预期行为 |
|------|----------|
| 组内无快照 | 预览 0；Toast「没有可恢复的存档」 |
| 范围「未安装」但全部已安装 | 预览 0；开始恢复 disabled |
| 「自上次恢复以来」全部已恢复且无新快照 | 预览 0 |
| `LAST_RESTORED` 但无历史记录 | 回退最新；预览脚注说明 |
| 记录中的 `archiveName` 已被删除 | 回退最新；若恢复仍失败则进 failed 列表 |
| 应用正在运行 | 已安装且本次包含数据项或额外项目时，替换前 `forceStopPackage`，失败则该项失败。不调用 `clearAppData` |
| 磁盘空间不足 | 该项失败，继续下一项 |
| 批量进行中用户触发单应用恢复 | `SnapshotViewModel.isBatchRunning` 阻止 |
| 批量归档与批量恢复 / 时间线批量同时触发 | `tryBeginBatchOperation()` 互斥，后触发 Toast |
| 多用户 / 工作配置文件 | `userId` 来自 `SnapGroup.userId`，与 `AppRestoreKey` 一致 |
| 锁定快照 | 不阻止恢复 |
| 取消批量 | 当前 app 完成后停止；未执行项不写 `RestoreRecord`。强制取消立即中断当前项，该 app 进失败名单并列出已替换、未替换项，不写记录（AS-07，`GroupRestoreLoopTest`） |
| 执行中 `loadGroups()` | 循环内 `resolveTaskAt` 重查；stale 项进 failed 列表 |

---

## 6.2 性能

| 项 | 方案 |
|----|------|
| 执行模型 | **串行**恢复；root 解压 + chown 不宜并行 |
| 计划构建 | 纯内存过滤，`O(组内应用数 × 快照数)`，对话框内实时计算可接受 |
| MMKV 读取 | 打开对话框时 `loadAll` 一次；不必逐项读 |
| UI 线程 | 计划构建在 Main；执行在 `Dispatchers.IO` |
| 组头布局 | 36dp 按钮 + 17sp 标题；单行 `layout_weight` 省略长组名 |

---

## 6.3 测试范围

### 单元测试

| 模块 | 用例 |
|------|------|
| `GroupBatchRestorePlanner` | 见下表 |
| `ArchiveResolver` | `NEWEST` / `OLDEST` / `LAST_RESTORED` + 回退 |
| `RestoreRecordStore` | MMKV round-trip（Robolectric 或 instrumented） |

**Planner 用例：**

| 用例 | 断言 |
|------|------|
| `ALL` + `NEWEST` | 返回全部有快照 app；archive 为 makeTime 最大 |
| `NOT_INSTALLED` | 仅未安装且有快照的 app |
| `SINCE_LAST_RESTORE` + 无 record | 纳入该 app |
| `SINCE_LAST_RESTORE` + 有新快照 | 纳入 |
| `SINCE_LAST_RESTORE` + 无新快照 | 排除 |
| `LAST_RESTORED` + 有 record 且 archive 存在 | 选中同名 archive |
| `LAST_RESTORED` + archive 已删 | 回退 NEWEST，`fallbackCount++` |

### 仪器测试 / 手工

| 用例 | 步骤 |
|------|------|
| 组头布局 | 长组名省略；320dp / 360dp / 412dp 宽度无按钮溢出 |
| 批量菜单 | 归档路径不变；恢复打开配置框 |
| 预览联动 | 切换 Radio 后数量正确 |
| 未安装恢复 | 范围选未安装 → APK 安装 + 数据恢复 |
| 增量范围 | 批量恢复后新归档 → 「自上次恢复以来」仅命中新备份 app |
| 取消 | 中途取消后已完成项有 record，未完成项无 record；强制取消的 app 在失败列表显示部分恢复原因 |
| 失败继续 | 故意损坏某 archive → 其余仍执行；失败列表可查 |

---

## 6.4 实施计划

### Phase 0：全局批量互斥（约 0.5 天）

- [x] `SnapshotViewModel.isBatchRunning` + `tryBeginBatchOperation` / `endBatchOperation`
- [x] `TimelineBatchOperator` / `TimelineFragment` 迁移至 `SnapshotViewModel`
- [x] `GroupBatchArchiver` 接入互斥（归档也纳入，避免与时间线并行）

### Phase 1：基础设施（约 1 天）

- [x] `RestoreRecord` + `RestoreRecordStore` + `RestoreRecordWriter`
- [x] `ArchiveResolver` + `TimelineRepository` 薄包装
- [x] `GroupBatchRestorePlanner` + `resolveTaskAt` + 单元测试
- [x] `ArchiveRestorer` 成功路径写 record（含 `restoreLatest`）

### Phase 2：UI（约 1 天）

- [x] `item_group.xml` 单行布局 + `btn_batch`
- [x] `GroupActionsController` 批量菜单
- [x] `dialog_group_batch_restore.xml` + `GroupBatchRestoreDialog`
- [x] `strings.xml` 文案

### Phase 3：执行与集成（约 1 天）

- [x] `GroupBatchRestorer`（对照 [附录 §A.1](07-appendix.md#a1-与-timelinebatchoperator-的对照)）
- [x] `LauncherFragment` 观察 `isBatchRunning`
- [x] 恢复前 `forceStopPackage`（已安装且本次包含数据项或额外项目时，`stopBeforeRestore` 调用；没有这两类项时不强停，不调用 `clearAppData`）

### Phase 4：v2 增强（可选）

- [ ] 记住上次对话框选项（group MMKV）
- [ ] 提取 `BatchProgressDialogs` 共用组件
- [ ] 溢出菜单 `btn_more`（若真机验证仍拥挤）
- [x] `GroupBatchArchiver` 硬编码文案迁移

---

## 验收标准

- [ ] 组头在常见屏宽下标题与按钮均正常显示，无重叠溢出
- [ ] 「全部归档」功能与改版前行为一致
- [ ] 批量恢复对话框可配置 **三种范围 × 三种快照策略**
- [ ] 预览数量与实执行数量一致
- [ ] 串行进度、取消、成功/失败汇总可用
- [ ] 存档 Tab 与时间线 Tab 批量任务 **互斥**（同一时刻仅一项）
- [ ] 单应用 `restoreLatest` 成功后写入 `RestoreRecord`
- [ ] 「自上次恢复以来」仅命中从未恢复或有新快照的应用
- [ ] 「与上次相同」在无记录或快照缺失时回退最新且不崩溃
- [ ] 批量进行中无法重复触发归档/恢复

---

## 6.5 风险与缓解

| 风险 | 缓解 |
|------|------|
| 恢复中应用未 force stop 导致失败 | Phase 3 增加 force stop |
| 组头改版影响排序模式 | `updateButtonVisibility` 一并测试自定义排序 |
| `RestoreRecord` 与跨设备同步 | 存 group MMKV / 组目录均可被 Syncthing 同步；需在文档注明「恢复记录会随组目录同步」 |
| 与时间线 `RestoreStrategy` 命名混淆 | Group 专用 `ArchivePickStrategy`；共享逻辑在 `ArchiveResolver` |
| Phase 0 迁移 Timeline 互斥引入回归 | 先手工验证时间线批量恢复 / 删除 / 导出仍正常 |
