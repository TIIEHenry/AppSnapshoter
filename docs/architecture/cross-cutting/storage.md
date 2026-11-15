---
title: "存储策略"
type: architecture
status: active
updated: 2026-11-07
summary: "快照与配置文件布局、group.json 格式、MMKV 本机状态和 Syncthing 同步设计"
---

# 存储策略

配置分两类：可同步的配置是快照目录里的 JSON 文件，本机状态放 MMKV。

## 文件布局

```
/storage/emulated/0/Android/snapshot/          # 快照根（全局根）
├── app_configs/
│   └── {packageName@userId}/                  # 应用配置：items.json、excludes.json、action.json、extra.json
├── group1/                                    # 分组目录（rootPath 可自定义）
│   ├── group.json                             # 分组配置
│   ├── items.json                             # 分组快照项（ShotConfig）
│   ├── excludes.json                          # 分组排除（ExcludeConfig）
│   ├── action.json                            # 快照后动作（ActionConfig）
│   ├── .nomedia
│   ├── com.example.app.png                    # 应用图标
│   └── com.example.app/                       # 包目录
│       ├── 20260101_120000_000/               # 一次快照
│       │   ├── meta-info.json                 # 清单
│       │   ├── permissions.json
│       │   └── {压缩项}.json + {压缩项}.tar.zst
│       ├── apks/{versionCode}/{stem}.json + 压缩包   # 同包快照共用的 APK
│       ├── instances/{id}/                    # 固定实例
│       └── .snapshot-{uuid}.pending/          # 制作中的快照，提交时改名
└── group2/
    └── ...
```

每个分组的 `rootPath` 可在分组设置中自定义（通过 SAF 路径选择器），存在该分组的 MMKV 里。共享 APK 的命名、回收规则和多设备升级要求见 [快照系统](../../systems/snapshot/INDEX.md)。

### 分组集

父目录组织多个分组，见 [分组集功能设计](../../systems/snapshot/GROUP_SET.md)。集目录含 `groupset.json`（`name` + basename `groupOrder`）；直接子目录仍是现有分组（各有 `group.json`）。

```
{setPath}/
├── groupset.json
├── work/
│   └── group.json
└── play/
    └── group.json
```

### .nomedia

- 分组全量加载应用时，由 `SnapGroup.ensureNoMedia` 在该分组目录创建 `.nomedia`；代码里没有别的地方创建它
- 告知 MediaScanner 跳过此目录，防止快照文件出现在图库中

### 存档文件命名

- 一次快照是包目录下名为 `yyyyMMdd_HHmmss_SSS` 的子目录
- 目录里有 `meta-info.json`、`permissions.json`，以及按压缩项命名的描述文件（`.json`）和压缩包（`.tar.zst`）；APK 项的压缩包放在包目录的 `apks/` 下共用
- 制作中的快照先写在 `.snapshot-{uuid}.pending/`，清单先写成 `meta-info.pending.json`，提交时改名。需要新打包的 APK 先写在其中的 `.apk-staging/`，写清单前才移进 `apks/{versionCode}/`
- 快照不能重命名为 `apks`、`instances`、以 `.` 开头或带首尾空白的名字
- 这些名字（保留名、待提交目录名、APK 暂存目录名、APK 路径）只在 `archive/PackageDirLayout.kt` 定义，新代码不要自己拼字符串（AS-30.1）

### 清单的格式版本与改写

- 新清单带 `formatVersion`（当前为 1，没有这个字段的旧清单视为 0）。提交后唯一会改的字段是 `locked`，只经 `SnapshotManifests` 改写：先写 `meta-info.json.tmp` 并读回比对，再把原清单改名为 `meta-info.json.bak`、临时文件改名为 `meta-info.json`，最后删除备份。只改目标键，其余键（包括本版本不认识的）原样保留（AS-29）
- 清单的 `formatVersion` 高于本版本时只读不写：照常加载和恢复，锁定切换提示升级。理由和拒绝的方案见 [快照清单的格式版本与原子更新](../../decisions/snapshot-manifest-format-version.md)
- 进程死在两次改名之间时只剩 `meta-info.json.bak`：加载时读备份照常列出，清扫或下一次改写把它放回

### 包目录清扫

加载分组后，`AppDataRepository.reconcileInstances` 对尚未对账的包目录在包级锁内先对账实例，再调 `PackageDirSweeper.sweep`（AS-30）：

- 删除 24 小时内没有改动的 `.snapshot-*.pending`；它的待提交清单记录了新打包的 APK 时，把那份共享 APK 交给回收，是否仍被引用按 AS-02.2 判断
- 目录已改名、清单还没改名（只有 `meta-info.pending.json`）的快照，超过 24 小时、包名与目录名一致、格式版本不高于本版本时补完清单改名
- 放回清单更新中断留下的备份，删掉多余的临时文件
- 删除超过 24 小时的空目录
- 其他以 `.` 开头的条目（如 Syncthing 的 `.stfolder`、`.stversions`）、文件、保留目录、修改时间读不到或在未来的条目，以及非空且没有可用清单的目录都不动；后者记日志，并继续让该应用的共享 APK 保留

24 小时的门槛是因为包目录会被同步：另一台设备正在写的半成品也会出现在这里，在这台设备上删掉，删除会传回去。实例目录里的 `.committing`、`.previous` 由 `InstanceCatalog.reconcileAll` 处理，清扫不碰 `instances/`。

## group.json 格式

```json
{
  "name": "分组名称",
  "userId": 0,
  "sortConfig": {},
  "lockedList": [],
  "membershipMode": "exclusive"
}
```

- 成员不是这份 JSON 里的 `apps` 列表，而是分组目录下的包名子目录
- `name` 字段**可选** — 缺省时 `SnapGroup.name` 回退逻辑：
  1. `group.json` 中的 `name`
  2. 分组目录的 basename
  3. 分组 `id`（目录名）

## 分组与应用配置文件

| 配置 | 位置 | 内容 |
|------|------|------|
| `ShotConfig` | 分组目录 `items.json`；应用 `app_configs/{packageName@userId}/items.json` | 快照启用状态、包含项（DATA/OBB/MEDIA/APK） |
| `ExcludeConfig` | `excludes.json`，位置同上 | 按压缩类型的排除模式列表 |
| `ActionConfig` | `action.json`，位置同上 | 快照后动作 |
| `ExtraItemsConfig` | 只在应用配置目录，`extra.json` | 额外压缩目录列表 |

`GroupConfig` 按分组的 `rootPath` 读写前三份文件和 `group.json`。版本是文件字节的 SHA-256，变了才重读，写成功后才换内存（AS-59）。已存在但读不出的文件拒绝写入（AS-60）。`compressAlgorithm` 的 null 读成空串，排除规则丢掉 null（AS-61）。临时文件在替换前同步，同步失败则原文件不动（AS-62）。分组配置弹窗只写快照选项那三份，锁定和排序只经 `updateGroupData` 写 `group.json`（AS-18.6）。字段显式写 `null` 与缺省同义，读回字段默认值（AS-18）；`AppConfigManager` 只做内存缓存，应用配置写在快照根下 `app_configs/`。文件名常量在 `ConfigFiles.java`。这些文件在共享存储上，随 Syncthing 同步，也可能被其他应用改写，读取时按不可信输入处理（见 [安全策略](security.md)）。

## MMKV 存储

MMKV 只存本机状态，位于 `{filesDir}/mmkv/`（应用私有目录），不同步，也不进入系统备份与设备迁移（AS-68）。待解除挂起的读改写在进程锁内（AS-67）。共有四类实例：

| 实例 id | 使用方 | 键 |
|---|---|---|
| 默认实例 | `GlobalConfig`、`AppSuspendTracker` | 见下表；另有 `pending_unsuspend_packages`（恢复时挂起、尚待解除的应用）、`pending_removed_group_storage`（待删除的分组 MMKV，AS-18.5） |
| `group:{groupId}` | `GroupConfig`、`SnapGroup`、`RestoreRecordStore` | `rootPath`、`isCollapsed`、各应用的恢复记录 |
| `groupset:{setId}` | `GroupSetConfig` | `rootPath`、`isCollapsed`、`accentColor`（读到 `groupset.json` 时以文件为准刷新，文件缺省或非法则删键回到默认色） |
| `external_instance_access` | `ExternalAccessStore` | `state`：对外服务开关、同意名单、MCP 令牌哈希等（JSON 字符串，见 [固定实例](../../systems/snapshot/INSTANCE.md)） |

分组离开登记表时，`GroupLocalStorage.discard` 立刻清空 `group:{id}`。mmap 文件留到下次进程启动、任何分组对象创建之前再删；同一 id 重新登记则保留（AS-18.5）。

### 默认实例（GlobalConfig）

| 键 | 类型 | 说明 |
|---|------|------|
| `groups` / `groups_order` | `List<String>` | 本机全部 SnapGroup ID **登记表**（顺序无 UI 语义） |
| `archive_roots` | `String`（`s:{setId}` / `g:{groupId}` 逗号串） | 存档 Tab 顶层块顺序；本机集登记 == 其中的 `s:` |
| `timeline_preset` | `String` | 时间线筛选预设：`today`/`yesterday`/`7d`/`30d`/`custom` |
| `timeline_custom_start` | `Long` | 自定义起始时间戳（毫秒） |
| `timeline_custom_end` | `Long` | 自定义结束时间戳（毫秒） |

`archive_roots` **仅键不存在**时由 `groups` 迁成全 `g:`；已写出的空串不得再 flatten。两者都用无转义逗号拼接，ID 不得为空白或含逗号（`ArchiveRoot.isValidId`，构造和写 `groups` 时校验）。

**文件**：`app/.../config/GlobalConfig.kt`

## MMKV 特性与限制

- **格式**：MMKV 使用 mmap 内存映射，写入即持久化，无需显式 flush
- **进程安全**：支持多进程模式，但 AppSnapshoter 仅在单进程使用
- **升级兼容**：MMKV 内置版本迁移机制，库升级时自动处理
- **数据丢失风险**：极罕见（mmap + CRC 校验），但 MMKV 不适合存储关键业务数据（快照文件本身在文件系统上）

## 存储限制

| 限制 | 说明 |
|------|------|
| 分组数量 | 无硬限制，受 MMKV 内存和文件系统约束 |
| 每组存档数 | 无硬限制，受存储空间约束 |
| 存档大小 | 取决于应用数据量和压缩率 |
| 外部存储 | 依赖 `/storage/emulated/0` 可用，SD 卡需 SAF 授权 |

### 外部存储不可用

- 如果外部存储不可用或只读，快照创建/恢复会失败
- `FileSystemHandler.readStatFs()` 可检查可用空间
- 分组路径可通过 SAF 选择 SD 卡等其他位置

## Syncthing 同步

| 内容 | 路径 | 可同步 |
|------|------|--------|
| 快照 | `{rootPath}/{pkg}/{yyyyMMdd_HHmmss_SSS}/` 与 `{rootPath}/{pkg}/apks/` | 是 |
| 分组配置 | `{rootPath}/group.json`、`items.json`、`excludes.json`、`action.json` | 是 |
| 分组集配置 | `{setPath}/groupset.json` | 是 |
| 应用配置 | `{快照根}/app_configs/` | 是 |
| MMKV 数据 | `{filesDir}/mmkv/` | **否**（应用私有目录） |

### 同步注意事项

- MMKV 数据不在同步范围内，新设备首次需重建本机登记（添加一次分组集即可发现子分组，见 [分组集](../../systems/snapshot/GROUP_SET.md)）；分组和分组集的自定义 `rootPath`、分组集折叠状态和对外服务同意名单也要在新设备重新设置
- 分组创建后，后续配置变更通过分组目录里的 JSON 文件同步
- 快照文件直接同步，另一台设备可直接恢复
- 详见 [Syncthing 同步指南](../../guides/getting-started/syncthing.md)
