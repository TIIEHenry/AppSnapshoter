---
title: "快照系统"
type: system
status: active
updated: 2026-10-24
summary: "应用备份/恢复核心流程，包含快照创建、存档管理、APK 安装和恢复"
---

# 快照系统

## 概述

快照系统是 AppSnapshoter 的核心功能，负责将应用的 APK、数据目录、OBB、媒体文件打包为压缩快照，并支持一键恢复。

## 核心流程

### 快照创建

```mermaid
sequenceDiagram
    participant User as 用户
    participant UI as LauncherFragment
    participant SC as SnapshotCreator
    participant AM as ArchiveMaker
    participant FS as FileSystemImpl
    participant FC as FileCompressor

    User->>UI: 长按应用 → 快照
    UI->>SC: 创建快照
    SC->>AM: ArchiveMaker.make()
    AM->>FS: createTarArchive() → stdout FIFO
    FS->>FC: compress() (ZSTD)
    FC-->>UI: onProgress() 进度回调
    FC-->>UI: onComplete() 完成
```

**落盘目录**：`ArchiveMaker` 写入当前卡片的 `ArchivedApp.packageDir`，不用 `group.rootPath + packageName` 重算。同一包在 Shared / vias / System 等多组时，备份只进你点的那张卡。备份后弹层会强制 `reloadArchives`；网格 Diff 指纹含最新档名，避免「磁盘有档、列表不刷新」。

**成功边界**：压缩文件与必需元数据均落盘、校验通过后，才允许执行备份后卸载与保留策略。JSON 写入失败必须使快照失败，不能仅记录日志后继续。删除存档失败时保留共享 APK。

**关键类**：
- `SnapshotCreator` (`app/.../makearchive/SnapshotCreator.kt`) — 编排快照创建流程
- `ArchiveMaker` (`app/.../archive/make/ArchiveMaker.kt`) — 核心创建逻辑
- `SnapshotTasks` (`app/.../archive/make/SnapshotTasks.kt`) — 异步任务
- `FileSystemImpl.createTarArchive()` — 构建 `tar -cpf` 命令
- `ZstdCompressor` — 三阶段管线（TAR → FIFO → ZSTD）

### 快照恢复

```mermaid
sequenceDiagram
    participant User as 用户
    participant UI as LauncherFragment
    participant AR as ArchiveRestorer
    participant AI as ApkInstaller
    participant DR as DataRestorer
    participant PR as PermissionRestorer

    User->>UI: 长按应用 → 选择存档
    UI->>AR: ArchiveRestorer.restore()
    AR->>AI: installApk() (如需)
    AI-->>AR: 安装完成
    AR->>DR: restoreData()
    DR-->>AR: 数据恢复完成
    AR->>PR: restorePermissions()
    PR-->>AR: 权限修复完成
```

**关键类**：
- `ArchiveRestorer` (`app/.../archive/restore/ArchiveRestorer.kt`) — 恢复流程编排
- `ApkInstaller` (`app/.../archive/restore/ApkInstaller.kt`) — APK 安装（session 或 shell）
- `DataRestorer` (`app/.../archive/restore/DataRestorer.kt`) — 数据文件恢复
- `PermissionRestorer` (`app/.../archive/restore/PermissionRestorer.kt`) — 权限和 SSAID 恢复
- `ZstdDecompressor` — 两阶段管线（ZSTD 解压 → 匿名管道 → `extractTarFromFd`）

**恢复预检**：以 `meta-info.json` 声明的清单为准，恢复前核对数据项描述、压缩文件、大小、校验值和所需共享 APK。缺少声明项时拒绝恢复，不能把加载时跳过的文件视为未备份。选择性恢复只替换选中目录，不因选择 OBB、media 或额外项目而整包清除内部数据。

**额外普通文件**：数据项使用 `source_file` 标记文件来源，缺省为 `false` 以兼容已有目录快照。普通文件先解压到独立暂存目录，再移动到原目标文件；不得把目标父目录交给会清空目录的解压入口。

### APK 智能去重

多个应用共享同一 APK 时（如多用户场景），只压缩一次：
- `PackageManagerDelegate.getInstalledAppStorages()` 计算存储时识别共享 APK
- `createTarArchiveForMultiple()` 合并多个应用的打包

### 保留策略

`RetentionPolicyExecutor` (`app/.../archive/manage/RetentionPolicyExecutor.kt`) 按配置自动清理旧存档。

## 存档元数据

| 字段 | 来源 |
|------|------|
| 时间戳 | 文件名（`2026-01-01_120000.tar.zst`） |
| 包名 | 目录名 |
| 文件大小 | 文件系统 |
| 内容项 | `MetaInfo`（JSON，嵌入存档或独立文件） |

## 异常类型

| 异常 | 场景 |
|------|------|
| `ArchiveFailedException` | 快照创建失败 |
| `RestoreFailedException` | 恢复失败 |
| `InstallFailedException` | APK 安装失败 |
| `MissingDataFileException` | 数据文件缺失 |
| `MissingUidException` | UID 获取失败 |

## 涉及模块

| 模块 | 职责 |
|------|------|
| [`provider`](../../modules/provider/INDEX.md) | 快照流程编排、Root 服务调用 |
| [`api`](../../modules/api/INDEX.md) | `IPackageManager`、`IFileSystem`、`IFileCompressor` |
| [`io-tar`](../../modules/io-tar/INDEX.md) | TAR 打包（内嵌 GNU tar） |
| [`io-zstd`](../../modules/io-zstd/INDEX.md) | ZSTD 压缩/解压 |
| [`io-nativefs`](../../modules/io-nativefs/INDEX.md) | 文件遍历（FTS） |
| [`app`](../../modules/app/INDEX.md) | UI、ViewModel、快照/恢复编排 |

## 相关架构

- [压缩管线](../../architecture/compression-pipeline.md)
- [Root 服务架构](../../architecture/root-service.md)
- [快照安全操作顺序](../../decisions/snapshot-operation-safety.md)

## 相关文档

- [分组集](GROUP_SET.md) — 父目录组织多个分组；存档 Tab `archiveList` 连续成块、默认折叠；底栏长按快跳
- [分组集折展性能](group-set-expand-perf.md) — 折展/一键折叠只内存再投影；mutex 内 `loaded*` 唯一读源（Phase A 已落地）
- [分组应用归属与移动](GROUP_MEMBERSHIP.md) — 独占/共享成员模式；冲突提示与存档目录移动（Phase 1 已落地）
- [应用 Tab Item 长按 Popup](APPS_TAB_ITEM_POPUP.md) — 复用存档 popup 壳；归属组作列表项；加入独立组或集内组 / 详情 / 卸载（已落地）
- [存档 Tab 搜索](ARCHIVE_SEARCH.md) — 主页按分组集/分组/应用过滤（v1.1 · 已落地）
- [Group 批量恢复](GROUP_BATCH_RESTORE.md) — 存档 Tab 分组级批量恢复已落地；恢复前 `forceStopPackage` 和记住对话框选项还没有做
- [多用户适配分析](multi-user-adaptation.md) — Android 多用户场景下的适配现状、压缩/恢复链路与已知问题
- [添加分组后列表不刷新](add-group-refresh.md) — Application 单例 `viewModelScope` 失效导致 `addGroup` 后 UI 不更新；已改走 `AppDataRepository.scope`
- [添加应用后刷新不及时](add-app-refresh-stale-group.md) — SnapGroup stale 引用与 DiffUtil；已于 6f21f95 完成修复
- [分组 body 三态可见性](group-body-visibility.md) — expand/empty/content 互斥投影；折叠×空组不再双图标
- [固定实例](INSTANCE.md) — `{packageDir}/instances/{id}/` 一份备份；对外 SDK 需应用内同意，管控范围为全部或白名单，本机 MCP 走同一门禁（AppFunction 未实现）
