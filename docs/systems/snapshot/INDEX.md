---
title: "快照系统"
type: system
status: active
updated: 2026-11-13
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

**成功边界**：压缩文件与必需元数据均落盘、校验通过后，才允许执行备份后卸载与保留策略。JSON 写入失败必须使快照失败，不能仅记录日志后继续。删除存档失败时保留共享 APK。清单、数据项描述和 `permissions.json` 与压缩包一样经 `IFileSystem` 读写，不依赖应用进程对分组目录的 POSIX 权限（AS-16）。快照目录和清单改名完成即算成功：之后不再检查取消，备份后卸载失败只在保存提示里告警，保留策略照常执行（AS-14）。新打包的共享 APK 先写在 pending 目录的 `.apk-staging/`，写清单前才移进 `apks/`；快照没发布时删掉 pending 目录，再按删除存档的引用检查回收已移入的 APK（AS-02.3）。描述文件记下的载荷即使扩展名不是当前算法也复用（AS-53）。额外项目的名称不得占用清单、权限和实例元数据的主名（AS-52）。以上顺序只在 `SnapshotCommitter` 里实现一次，普通存档（`SnapshotCreator`）和实例备份（`InstanceStore`）都经它提交，实例只换发布目标且不执行卸载；`ArchiveMaker.makeSnapshot` 在创建任务之前失败时抛带原因和文案的 `SnapshotPrepareException`（AS-28）。

**配置与数据项计划**：应用配置对分组配置的回退由 `resolveSnapshotConfig` 一处给出（压缩项、排除规则跟应用 `shotConfig.enabled`，动作跟 `actionConfig.enabled`，保留策略只跟应用自己的 `versionRetention.enabled`）；要打包哪些项由 `planSnapshotItems` 按 `CompressItems.all` 的顺序算出，恢复时是否装 APK、是否写回权限由 `planRestoreSelection` 算出，三者都是 `archive/DataItemPlan.kt` 里的纯函数。已安装 APK 的摘要按「路径、大小、修改时间」缓存在本机 MMKV；保留策略和时间线批删每个包目录只扫一次清单回收共享 APK（AS-28.3、AS-28.4）。

**关键类**：
- `SnapshotCreator` (`app/.../makearchive/SnapshotCreator.kt`) — 编排快照创建流程
- `ArchiveMaker` (`app/.../archive/make/ArchiveMaker.kt`) — 核心创建逻辑
- `SnapshotTasks` (`app/.../archive/make/SnapshotTasks.kt`) — 负载任务、清单任务和可选的卸载任务
- `SnapshotCommitter` (`app/.../archive/make/SnapshotCommitter.kt`) — 唯一的提交协议
- `DataItemPlan.kt` (`app/.../archive/DataItemPlan.kt`) — 有效配置解析与数据项计划（纯函数）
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

**恢复预检**：以 `meta-info.json` 声明的清单为准，恢复前核对数据项描述、压缩文件、大小、校验值和所需共享 APK。缺少声明项时拒绝恢复，不能把加载时跳过的文件视为未备份。权限和 SSAID 按清单里的 `permissionsState` / `ssaidState` 处理（AS-03）：写明已保存权限而 `permissions.json` 缺失或损坏时预检失败；没有 `permissionsState` 的旧快照缺文件或损坏只告警；备份时读取失败的项只告警。数据项全部恢复后先写恢复记录，再写回权限和 SSAID：SSAID 写回失败只告警，权限写回失败报恢复失败，但记录已写，「自上次恢复以来」不会再次覆盖。选择性恢复只替换选中目录，不因选择 OBB、media 或额外项目而整包清除内部数据。高级恢复只在选中项覆盖快照的全部数据项和额外项目时写恢复记录；没勾选 APK 也写。局部提取不让应用退出「自上次恢复以来」（AS-03.4）。取舍见 [恢复记录的范围](../../decisions/restore-record-scope.md)。数据目录的属组和 SELinux 标签在解压替换目标之前读取；外部 `data`/`obb`/`media` 目录尚不存在时取其父目录的，内部目录属组用应用 uid（AS-17）；内部目录下的 `cache`、`code_cache` 再改回系统给的缓存属组（`UserHandle.getCacheAppGid`），新建的缓存文件才计入缓存配额（AS-33）。

**并发**：单次恢复（三个入口经 `ArchiveRestorer.launchSingleRestore` → `restoreUnderPackageOp`）、锁定切换和重命名取 `PackageOpGuard` 包级锁，与同一存档目录的快照、删除和实例操作互斥。同一应用可以同时在两个分组里，所以读写应用数据的操作（单次恢复、快照、实例备份与恢复、分组批量存档的逐项）除目录键外还取应用键 `appOpKey(userId, packageName)`，两把在同一次同步块里一起取、一起放；删除、锁定、重命名、移动只改存档目录，只取目录键。单次操作进行中不能开始全局批处理。快照与实例操作先解冻快照前挂起的应用，再释放包级锁，避免解掉下一任务刚做的挂起。`restoreArchiveSuspend` 不取锁，经 `requirePackageOpHeld` 确认调用方已在外层持锁（批量与实例恢复）。取消语义由 `ArchiveRestorer` 统一实现（AS-07）：改写起点（预检通过、强停之前）前的取消使恢复中止且不改动目标；起点之后到恢复记录写完整段在 `NonCancellable` 里，页面销毁不中断；用户取消只经 `TaskSession` 传入，普通取消做完当前应用，强制取消对当前 `ITaskHandler` 调 `cancel()` 并抛 `PartialRestoreException`，列出已替换和未替换项。分组批量与时间线批量恢复共用 `runGroupRestoreLoop`。批处理经 `GlobalBatchRunner.launchGlobalBatch` 以 ATOMIC 启动，作用域在启动前已取消也会走到收尾；收尾在挂起前同步释放全局锁。取锁失败的提示用 `busyMessageRes()` 区分批处理和单应用占用；`ArchiveManager` 的删除、清空、完全删除返回 `ArchiveMutation`，被占用（`Busy`）时提示占用而不报删除失败（AS-05）。

**额外普通文件**：数据项使用 `source_file` 标记文件来源，缺省为 `false` 以兼容已有目录快照。普通文件先解压到独立暂存目录，再移动到原目标文件；不得把目标父目录交给会清空目录的解压入口。

### APK 智能去重

多个应用共享同一 APK 时（如多用户场景），只压缩一次：
- `PackageManagerDelegate.getInstalledAppStorages()` 计算存储时识别共享 APK
- `createTarArchiveForMultiple()` 合并多个应用的打包

同一包的各次快照共用 `{packageDir}/apks/{versionCode}/{stem}` 下的 APK（描述文件 `{stem}.json` 加压缩包），命名与判断集中在 `SharedApks.kt`（AS-02）：
- 新快照的 `stem` 是 `{size}-{摘要}`，摘要由已安装 base 与各 split 的 md5 按顺序合成，写进清单的 `apkDigest`。版本号和大小相同但摘要不同的 APK 各存一份。
- 没有 `apkDigest` 的旧清单恢复时只找 `{size}`。新代码不复用、不覆盖这个名字。摘要算不出时，勾了 APK 的快照失败；不勾 APK 的快照清单不写 `apkDigest`，退回引用 `{size}`。
- 删除存档后，回收前重新列出包目录并读取全部清单（含 pending）；任一清单缺失、读不到或解析失败都保留 APK。包目录用 `IFileSystem.listDirOrNull` 列出，返回 null（列目录失败）时保留；刚列出的条目读成不存在也算读不到。没有 `apkDigest` 的清单在回收时同时算作引用同版本的 `{size}` 和所有 `{size}-*`。清空全部存档时 `apks/` 最后删，且只在其他目录全部删除成功、重新列出的包目录仍含 `apks` 并只剩保留项时才删。

**多设备共享目录要一起升级**：共享目录（如 Syncthing）的所有设备要同时升级到带 `apkDigest` 的版本。旧版本锁定或改名新快照时会整份重写 `meta-info.json`，抹掉 `apkDigest`、`ssaidState`、`permissionsState`；旧版本恢复新快照时只认 `{size}`，可能预检失败或装上内容不同的 APK。升级后、第一次勾 APK 的快照之前，仅数据快照找不到 `{size}-{摘要}`；应用卸载后恢复时退回同版本的旧包 `{size}`，解压后内容摘要与清单相同才安装（AS-02.4），旧包内容不同或已被回收时仍不能独立重装（见 [r10-2、r10-4](../../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)）。

从带 `formatVersion` 的版本起（AS-29），锁定切换只改清单里的 `locked`，其余字段原样保留；清单的 `formatVersion` 高于本机版本时，本机只读不写，锁定会提示升级。所以之后的版本再往清单里加字段，落后一个版本的设备不会再抹掉它们，但它锁不了新格式的快照。比这个版本更早的设备不认识 `formatVersion`，仍会整份重写，上面「一起升级」的要求不变。规则和取舍见 [快照清单的格式版本与原子更新](../../decisions/snapshot-manifest-format-version.md)。

### 保留策略

`RetentionPolicyExecutor` (`app/.../archive/manage/RetentionPolicyExecutor.kt`) 按配置自动清理旧存档。未锁定快照先按 `versionCode` 分组，组的先后按各组最新快照时间。「最大保留版本数」M 保留最近 M 个版本，更早版本的未锁定快照全删；保留下来的每个版本再按「同版本最低保留」K 加「额外保留」E 截断，超出 K 的部分过了额外保留天数也删。锁定快照不删，也不占版本数和每版本配额（AS-15）。

## 存档元数据

| 字段 | 来源 |
|------|------|
| 时间戳 | 目录名 `yyyyMMdd_HHmmss_SSS` 是制作时的本地时间；清单字段 `makeTime` 是毫秒时间戳，界面和保留策略读清单 |
| 包名 | 包目录名；清单包名与目录名不同的存档加载时跳过，恢复前拒绝（AS-08） |
| 文件大小 | 文件系统 |
| 内容项 | 快照目录里的 `meta-info.json` |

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
| [`provider`](../../modules/provider/INDEX.md) | Root 服务调用 |
| [`api`](../../modules/api/INDEX.md) | `IPackageManager`、`IFileSystem`、`IFileCompressor` |
| [`io-tar`](../../modules/io-tar/INDEX.md) | TAR 打包（内嵌 GNU tar） |
| [`io-zstd`](../../modules/io-zstd/INDEX.md) | ZSTD 压缩/解压 |
| [`io-nativefs`](../../modules/io-nativefs/INDEX.md) | 文件遍历（FTS） |
| [`app`](../../modules/app/INDEX.md) | UI、ViewModel、快照与恢复编排 |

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
- [Group 批量恢复](GROUP_BATCH_RESTORE.md) — 存档 Tab 分组级批量恢复已落地。已安装且本次包含数据项或额外项目时，恢复前会 `forceStopPackage`。还没做的是记住对话框选项
- [多用户适配分析](multi-user-adaptation.md) — Android 多用户场景下的适配现状、压缩/恢复链路与已知问题
- [添加分组后列表不刷新](add-group-refresh.md) — Application 单例 `viewModelScope` 失效导致 `addGroup` 后 UI 不更新；已改走 `AppDataRepository.scope`
- [添加应用后刷新不及时](add-app-refresh-stale-group.md) — SnapGroup stale 引用与 DiffUtil；已于 6f21f95 完成修复
- [分组 body 三态可见性](group-body-visibility.md) — expand/empty/content 互斥投影；折叠×空组不再双图标
- [固定实例](INSTANCE.md) — `{packageDir}/instances/{id}/` 一份备份；对外 SDK 需应用内同意，管控范围为全部或白名单，本机 MCP 走同一门禁（AppFunction 未实现）
