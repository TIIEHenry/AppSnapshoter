# r05 配置、分组模型与应用元数据

读了 `config/` 下全部 20 个文件（`GlobalConfig`、`GroupConfig`、`GroupSetConfig`、`AppConfig`、`AppConfigManager`、`ConfigFileStore`、`ConfigPrefs`、`ConfigEnvironment`、`GroupConfigState`、`CompressItems`、`ConfigFiles` 及 9 个 Java 配置 bean）、`group/` 下全部 12 个文件（`SnapGroup`、`SnapGroupSet`、`ArchivedApp`、`PackageOpGuard`、`GroupMembershipResolver`、`GroupMembershipMode`、`GroupMembershipResults`、`AddAppsResultUi`、`ArchiveRoot`、`GroupSetColors`、`GroupLog`、`UninstallAppResult`）、`app/` 下全部 6 个文件（`AppInfo`、`AppFilterHelper`、`AppFilterType`、`AppTagHelper`、`AppTag`、`TagType`）、`glide/` 下全部 3 个文件（`SnapShotGlideModule`、`AppInfoModelLoader`、`AppInfoDataFetcher`）及 `app/src/test/.../config` 与 `app/src/test/.../group` 下全部 14 个单测文件，并追查了它们在 `AppDataRepository`、分组配置弹窗和恢复/打包链路的接线。

`ConfigFileStore` 的临时文件原子替换与失败回滚、`GroupConfig` / `GroupSetConfig` / `AppConfig` 的 `readFailed` 防覆盖保护、`AppConfig` 的 user 0 旧目录迁移、`ArchiveRoot` 编解码与迁移、`GroupMembershipResolver` 的归属索引以及 `PackageOpGuard` 自身的同步块语义均工作正常且有单测覆盖。架构审查已记的旧结构债（`SnapGroup.apps` / `ArchivedApp.archives` 并发可变暴露、`AppInfo` 携带服务代理并在惰性属性发 IPC、`GlobalConfig.groups` 双写）不再重复。剩余风险是 `GroupConfig` 与 `AppConfig` 在四份配置文件写到第 N 份失败时前 N-1 份已落盘（非跨文件事务，但未造成已读配置丢失）。本路共发现 5 条具体问题。

## r05-1 损坏或篡改的 `meta-info.json` 会污染 `ArchivedApp.appInfo.packageName`，使 `PackageOpGuard` 的 `appOpKey` 跨组互斥失效并让分组锁定与备份查错包名

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:82-90`、`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:117-120`、`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:149-165`、`app/src/main/java/tiiehenry/android/app/snapshot/group/GroupMembershipResolver.kt:57-64`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:200-203`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:116-120`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:46-47`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:368`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:133-136`
- 触发条件：包目录 `{group.path}/{dirPkg}` 下制作时间最新的快照目录中，`meta-info.json` 的 `packageInfo.packageName` 与目录名 `dirPkg` 不一致（例如共享存储上的清单被同步对端或外部修改，或用户手工搬移/改名目录）。`SnapGroup.loadApps` 在第 152、154 行无论应用是否已安装，都优先取 `app.latestArchive?.appInfo` 赋给 `app.appInfo`；而 `ArchivedApp.loadArchives` 在第 83–90 行直接用 `metaInfo.packageInfo.packageName` 构造 `archiveAppInfo`。
- 影响：`GroupMembershipResolver.packageNameOf(archived)` 按目录名 `Paths.get(archived.packageDir).fileName` 判定归属，但 `archived.appInfo.packageName` 变成了清单里的 `evilPkg`。第一，今天刚加的 `appOpKey(userId, item.appInfo.packageName)` 在 A 组按 `"0:evilPkg"` 登记，而同一应用在 B 组（无存档或清单正常）按 `"0:dirPkg"` 登记，两边同时恢复或一边恢复一边快照时 `appOps` 键不碰撞，跨分组应用级锁被绕过，并发改写同一应用数据。第二，在卡片上点快照、实例备份、锁定切换或分组排序时，`SnapshotCreator`、`ArchiveMaker`、`InstanceStore`、`ArchiveItemPopupMenu` 全部读取 `item.appInfo.packageName`，导致点 `dirPkg` 卡片实际去备份/挂起/锁定 `evilPkg`，产物却写进 `dirPkg` 的包目录；而且 `SnapGroup.loadApps` 第 150–152 行在应用已安装时因优先复用 `latestArchive?.appInfo`，连 `appInfo.packageInfo` 都会保持为 `null`，使按安装时间排序（`GroupsAdapter.kt:459-460`）退化为全 0。
- 修复方向：`SnapGroup.loadApps` 构造 `ArchivedApp` 与 `ArchivedApp.loadArchives` 解析清单时，以包目录名 `Paths.get(packageDir).fileName.toString()` 为唯一权威包名：若 `metaInfo.packageInfo?.packageName != dirPkg`，记录告警并跳过该损坏存档（或将 `failed = true`）；已安装应用的 `app.appInfo` 由 `AppInfo.from(packageInfo)` 构造，仅从 `latestArchive` 继承 `archiveLabel` 回退值，不复用 `latestArchive.appInfo` 实例。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | `ArchivedApp.kt:82-90` 直接用 `metaInfo.packageInfo.packageName` 构造 `archiveAppInfo` 并在 `:117-120` 赋给 `appInfo`，`SnapGroup.kt:150-165` 无论应用是否安装都优先取 `app.latestArchive?.appInfo` 赋给 `app.appInfo`，而 `GroupMembershipResolver.kt:57-58` 按 `Paths.get(archived.packageDir).fileName` 解析包名。当最新存档 `meta-info.json` 的包名与目录名不一致时，`ArchiveRestorer.kt:202`、`SnapshotCreator.kt:119`、`InstanceStore.kt:46,368`、`GroupBatchArchiver.kt:134` 的 `appOpKey` 与 `ArchiveMaker.kt:109-114`、`ArchiveItemPopupMenu.kt:125-141` 全部读到被污染的包名；同时已安装且有存档的应用因复用 `latestArchive.appInfo` 而丢失 `SnapGroup.kt:150` 查到的 `packageInfo`（`AppInfo.kt:29,41`），使 `GroupsAdapter.kt:459-460` 按安装时间排序退化为 0L。[待处理项](../../../archive/dev/inbox/security/meta-package-name-mismatch.md) 仅记录了 `DataRestorer.restoreData` 恢复时按清单包名查 uid 的问题，未覆盖 `ArchivedApp.appInfo` 污染、跨组锁绕过、备份/锁定串包与 `packageInfo` 丢失，本条全量成立，维持 P1。 |

**方案**

- 修改 `ArchivedApp.loadArchives`（`ArchivedApp.kt:71-106`）：以 `Paths.get(packageDir).fileName.toString()` 为权威包名校验 `metaInfo.packageInfo?.packageName`，为空或不一致时记录告警、置 `failed = true` 并跳过该存档，守住「同一 `packageDir` 下加载的 `ArchiveItem` 与 `ArchivedApp` 包名恒等于目录名」的不变量。
- 修改 `SnapGroup.loadApps`（`SnapGroup.kt:150-165`）：当 `packageInfo != null` 时始终用 `AppInfo.from(packageInfo)` 构造 `newAppInfo`（保留 `packageInfo` 与当前安装版本），仅从 `app.latestArchive?.appInfo?.archiveLabel` 回填 `archiveLabel`；未安装时固定用目录名 `pkgName` 构造 `AppInfo` 并回填 `archiveLabel`。
- 在 `ArchivedAppLoadTest` 与 `SnapGroupLoadTest` 新增单测：断言 `metaInfo.packageInfo.packageName` 与目录名不符的存档被跳过、不污染 `app.appInfo.packageName` 且 `archivesComplete` 为 `false`，同时验证已安装应用在存在存档时 `app.appInfo.packageInfo` 非空。

**落地**（agent:meta-pkg-fixer，2026-11-07）：`ArchivedApp` 伴生对象新增 `packageNameOfDir(packageDir)` 与 `manifestMatchesPackageDir(metaInfo, packageDir)`；`loadArchives` 在读到清单后先用它判断，清单包名为空或与目录名不同时记告警、置 `failed = true`、从 `archives` 和已完成集合中移除并跳过，`archiveAppInfo` 的包名改取目录名。`SnapGroup.loadApps` 在已安装时始终经 `installedAppInfo(packageInfo)`（默认 `AppInfo.from`，伴生对象里可替换以便 JVM 测试）构造新实例，不再复用 `latestArchive.appInfo`；未安装时用目录名 `pkgName` 构造，版本取最新存档；两种情况都只从最新存档回填 `archiveLabel`。并处理待处理项 [meta 包名与存档目录不一致时恢复没有校验](../../../archive/dev/inbox/security/meta-package-name-mismatch.md)：`RestorePreflight.requirePackageMatchesDir` 复用上述判断，要求清单包名和恢复目标包名都等于目录名，否则抛 `ArchivePackageMismatchException`；`ArchiveRestorer.restoreArchive`（单次、批量、时间线、实例恢复都经它）与 `restoreArchiveWithSelectedTypes` 在用户校验之后、改写之前调用，拒绝提示 `archive_package_mismatch`（三语）；`DataRestorer.restoreData` 查 uid 改用 `archiveItem.appInfo.packageName`。测试：`ArchivedAppLoadTest` 新增 `manifestNamingAnotherPackageIsSkippedAndDoesNotRenameTheApp`、`manifestWithoutPackageInfoIsSkipped`、`manifestMatchesOnlyItsOwnPackageDirectory`；`SnapGroupLoadTest` 新增 `forgedLatestManifestDoesNotRenameAnUninstalledApp`、`installedAppKeepsSystemPackageInfoWhenArchivesExist`；`RestorePreflightTest` 新增 4 条包名校验用例。行为变化：已安装应用的 `ArchivedApp.appInfo.versionName` / `versionCode` 改为已安装版本（原为最新存档版本，生产代码里未找到读取处）；被跳过的存档不在列表出现，`archivesComplete` 为 false，下次非强制加载会重读。未做：`GroupMembershipResolver.packageNameOf` 未改为复用 `packageNameOfDir`（不在本次文件范围）；快照安全需求条目未补；真机验收。需求已补：AS-08（包名以包目录名为准：加载跳过不一致清单，恢复前校验清单包名与目标包名，属主 uid 按目标包查），`ArchivedAppLoadTest`、`SnapGroupLoadTest`、`RestorePreflightTest` 已标验收（agent:spec-writer，2026-11-07）。

## r05-2 `GroupConfig.fromJson` 未守住嵌套字段空值且配置弹窗保存会丢失分组设置弹窗剛改的 `name`、`userId` 与 `membershipMode`

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfigData.java:33-45`、`app/src/main/java/tiiehenry/android/app/snapshot/config/ShotConfig.java:20-32`、`app/src/main/java/tiiehenry/android/app/snapshot/config/ExtraCompressItem.java:12-25`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:40-49`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:193-207`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:61-73`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:186-188`
- 触发条件：分两种场景。（1）`group.json` 含 `{"sortConfig":{"sortOrder":null}}`，或 `items.json` 含 `{"items":null}`，或 `extra.json` 某项含 `{"name":null,"path":null}`：fastjson2 反序列化会将显式 `null` 赋给字段，覆盖构造函数里的默认非空集合/空串。（2）用户在存档页对某分组先打开 `GroupSettingFragment` 修改分组名、用户或共享/独占模式（或触发 `refreshGroup`），`AppDataRepository.refreshGroup` / `reloadGroupsLocked` 创建了新的 `SnapGroup` 实例或更新了磁盘 `group.json`，随后用户在未重新绑定 Holder 的情况下打开 `GroupConfigFragment`（或 Fragment 因配置变更重建后走 `GroupConfig(groupId)` 新建实例）并点保存：`GroupConfig.save()`（`GroupConfig.kt:113-124`）会把 `shotConfig`、`excludeConfig`、`actionConfig` 和 `groupConfigData` 四份文件无条件全部重写。
- 影响：场景（1）中，`GroupsAdapter.applySorting`（`GroupsAdapter.kt:446`）调用 `sortConfig.sortOrder.toMutableList()`、`AppDataRepository.finalizeMoveMetadata`（`AppDataRepository.kt:1235`）调用 `sourceSort.remove(...)`、`ArchiveMaker.makeSnapshot`（`ArchiveMaker.kt:103`、`:148`、`:306`）遍历 `shotConfig.items` 或传 `extraItem.getName()` / `getPath()` 时直接抛出 `NullPointerException`。场景（2）中，`GroupConfigFragment` 只编辑快照项、排除规则、动作与保留策略，不碰 `group.json`，但调用 `groupConfig.save()` 时会用旧实例内存里的 `groupConfigData` 覆盖磁盘上的 `group.json`，把刚改好的分组名、`userId`、`membershipMode` 或应用锁定列表静默回退。
- 修复方向：在 `GroupConfigData.fromJson` 中补充 `if (data.sortConfig.sortOrder == null) data.sortConfig.sortOrder = new ArrayList<>()`；在 `ShotConfig.fromJson` 中补充 `items == null` 和 `versionRetention == null` 的默认回填；在 `ExtraCompressItem` 的 getter 或 `ExtraItemsConfig.fromJson` 中將 `null` 的 `name` / `path` 归一化为空串。为 `GroupConfig` 拆分按职责保存的方法（或在 `GroupConfigFragment` 保存前先重读最新 `group.json`，或只写 `items.json`、`excludes.json`、`action.json` 三份文件）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | 场景（1）中，`GroupConfigData.java:33-45` 只校验 `data.sortConfig == null` 而未校验 `data.sortConfig.sortOrder == null`，`ShotConfig.java:30-32` 未回填为 `null` 的 `items` 和 `versionRetention`，`ExtraCompressItem.java:30-63` 允许 JSON 显式 `null` 覆盖 `name` 与 `path`，会在 `GroupsAdapter.kt:446`、`AppDataRepository.kt:1235`、`ArchiveMaker.kt:103,148-153,179` 触发 `NullPointerException`。场景（2）中，`AppDataRepository.refreshGroup`（`AppDataRepository.kt:186-188`）替换 `SnapGroup` 实例后，若卡片指纹未变则 `GroupsAdapter.kt:536-546` 不重绑 ViewHolder，`GroupActionsController.kt:58,126` 闭包仍持有旧 `group` 实例；当 `GroupSettingFragment.saveConfig` 经 `AppDataRepository.kt:826-849,1069-1091` 修改新实例并写盘后，从旧闭包打开 `GroupConfigFragment` 保存时，`GroupConfig.save()`（`GroupConfig.kt:113-124`）会将旧内存中的 `groupConfigData` 全量写回 `group.json`。维持 P2。 |

**方案**

- 修改 `GroupConfigData.fromJson`（`GroupConfigData.java:33-45`）、`ShotConfig.fromJson`（`ShotConfig.java:30-32`）和 `ExtraCompressItem`（`ExtraCompressItem.java:30-63`）：反序列化或 getter 中对 `sortConfig.sortOrder`、`items`、`versionRetention`、`name`、`path` 做非空归一化，守住配置对象嵌套字段永不为 `null` 的不变量。
- 修改 `GroupConfig`（`GroupConfig.kt:113-124`）与 `GroupConfigFragment.saveConfig`（`GroupConfigFragment.kt:193-207`）：拆分出仅保存快照选项的方法（只写 `items.json`、`excludes.json`、`action.json`），同时在 `GroupActionsController.kt:58,126` 打开弹窗时传入 `resolveGroup(group)`。
- 在 `GroupConfigTest` 增加单测：验证含显式 `null` 嵌套字段的 JSON 反序列化后集合与字符串均非空，以及 `GroupConfigFragment` 保存路径不会覆盖磁盘上已被更新的 `group.json`。

**落地**（agent:config-fixer，2026-11-07）：场景（1）显式 `null` 与缺省字段同义、回到字段默认值：`GroupConfigData.fromJson` 补 `sortConfig.sortOrder`；`ShotConfig.fromJson` 补 `items`（回到 `CompressItems.all`，与字段初值一致，不当成空集）和 `versionRetention`；`ExtraCompressItem.getName/getPath` 对 `null` 返回空串；`ExtraItemsConfig.getItems` 丢掉列表里的 `null` 元素。场景（2）`GroupConfig` 拆出 `saveShotOptions()`（只写 `items.json`、`excludes.json`、`action.json`）和 `saveGroupData()`（只写 `group.json`），`save()` 仍写四份；`GroupConfigFragment` 改用 `saveShotOptions()`；`addToLockedList` / `removeFromLockedList` 只写 `group.json`，旧实例锁定应用不再回退快照选项；`GroupActionsController` 打开 `GroupSettingFragment`、`GroupConfigFragment` 时传 `resolveGroup(group)`，排序类型菜单也改为写当前实例的 `saveGroupData()`（并同步旧实例内存里的 `sortType`）。测试：`GroupConfigTest` 新增 `explicit null nested fields read back as their defaults`、`saveShotOptions from a stale instance keeps the group json written by the current one`、`lock list changes write only group json`、`saveShotOptions and saveGroupData refuse to write after a read failure`。未做：`AppDataRepository.updateGroupPath` / `setMembershipMode`、`GroupsAdapter` 自定义排序、`ArchiveItemPopupMenu` 锁定仍从各自持有的实例写，后两者现在只写 `group.json`（锁定）或四份（`GroupsAdapter.kt:350,453`），不在本次文件范围；旧实例锁定仍可能用旧 `name` / `userId` 覆盖 `group.json`。弹窗保存路径未经真机验证。需求已补：AS-18.1（null 字段读回默认值）、AS-18.2（配置弹窗只写三份快照选项文件，锁定只写 `group.json`），`GroupConfigTest` 已标验收（agent:spec-writer，2026-11-07）。

**落地（续）**（agent:followup-fixer，2026-11-07）：上一段未做的三处改完：`AppDataRepository.updateGroupPath` 与 `setMembershipMode` 改为 `saveGroupData()`，两处的分组本来就在 `loadGroupsMutex` 内取自 `loadedGroups`，是当前实例；`updateGroupPath` 换路径时 `rootPath` 的 setter 已先装入目标目录，缺少的快照选项文件读回默认值，与原来写出默认文件等价。`GroupsAdapter` 的拖动排序和自定义排序补齐新应用两处改为经新增的 `saveSortConfig(group, update)` 写：先用 `snapshotViewModel.resolveGroup` 取当前实例，改它的 `sortConfig` 后 `saveGroupData()`，持有的旧实例只同步内存。仍未改：`AppDataRepository.finalizeMoveMetadata` 移出应用时对源分组调 `config.save()`（只改了 `sortOrder`，可换成 `saveGroupData()`）；`ArchiveItemPopupMenu` 锁定仍从各自持有的实例写 `group.json`。测试：`GroupConfigTest` 已有 `saveGroupData` 的用例，本次 15 条通过；`GroupsAdapter` 的改动没有 JVM 用例，排序写回待真机。

## r05-3 非主用户分组在添加应用、保存缺失图标和选择已有分组目录时被硬编码回退到用户 0

状态：收窄。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1025-1032`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppIconUtils.kt:41-45`、`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:128-140`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/addgroup/AddGroupBottomSheet.kt:51-56`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/addgroup/AddGroupBottomSheet.kt:114-130`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:50-55`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:138-158`
- 触发条件：（1）在 `userId != 0`（如工作资料用户 10）的分组中通过「添加应用」或应用页长按菜单加入一个仅在用户 10 安装的应用，`AppDataRepository.addAppsToGroup` 第 1030 行调用 `AppIconUtils.loadAndSaveAppIcon` 时硬编码传入 `userId = 0`。（2）`SnapGroup.loadApps` 发现组内应用缺少 `$pkgName.png` 时调用 `AppIconUtils.loadAndSaveAppIcon`：若 `loadApps` 从主线程触发（如 `GroupBatchRestorer.kt:195`），保存成功后第 43 行在主线程调用 `Glide.get(context).clearDiskCache()`（Glide 强制要求后台线程，主线程直接抛 `IllegalArgumentException: You must call this method on a background thread`）；若从 IO 线程触发（正常 `reloadGroupsLocked`），第 44 行在后台线程调用 `Glide.get(context).clearMemory()`（Glide 强制要求主线程，后台线程直接抛 `IllegalArgumentException: You must call this method on the main thread`），异常被 catch 吞掉并使返回值变为 `false`。（3）在 `AddGroupBottomSheet` 或 `GroupSettingFragment` 中选择已有分组目录，且 `appManager.users` 的 IO 协程在选目录之后才返回，或用户先选目录后切换 `toggleAddKind`。
- 影响：（1）仅在非 0 用户安装的应用加入分组时，`loadAndSaveAppIcon` 去用户 0 查图标必然失败，分组目录始终生成不出图标。（2）`AppIconUtils.loadAndSaveAppIcon` 每次成功写出 PNG 后都会在 `clearDiskCache()` 或 `clearMemory()` 处抛异常，不仅缓存清理从未完整生效，而且在組内有 N 个缺图标应用时会在循环里连续触发 N 次全量磁盘缓存清空。（3）`AddGroupBottomSheet` 的 `userInfoList` 加载完后没有像 `GroupSettingFragment` 那样根据已选路径下的 `group.json` 同步 `userIdSpinner` 选中项；在 `GroupSettingFragment` 里若用户先选了新路径（更新了 Spinner），随后异步 `users` 列表才返回，第 155 行会用旧 `groupConfig.groupConfigData.userId` 把 Spinner 选中项覆盖回去，保存后把导入的多用户分组错绑到旧用户或用户 0。
- 修复方向：（1）`AppDataRepository.addAppsToGroup` 第 1030 行将 `0` 改为 `group.userId`。（2）删掉 `AppIconUtils.loadAndSaveAppIcon` 里的全量 `clearDiskCache()` / `clearMemory()`，改为在 `AppInfoModelLoader` 的缓存键中包含用户与图标文件信息（见 r05-4）。（3）在 `AddGroupBottomSheet` 与 `GroupSettingFragment` 中用字段记录「用户手动或通过目录导入选定的 `pendingUserId`」，`users` 列表加载完成时优先选中 `pendingUserId`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 收窄 | `AppDataRepository.kt:1025-1032` 在 `addAppsToGroup` 中硬编码 `userId = 0`，且 `AppIconUtils.kt:43-44` 在 IO 线程调用要求主线程的 `clearMemory()` 必然抛异常并被 `:53-55` 捕获返回 `false`，这两点属实（另由 [r06-1](r06-repository-state.md) 与 [r06-2](r06-repository-state.md) 报告，此处互指）。`AddGroupBottomSheet.kt:51-56,106-130` 与 `GroupSettingFragment.kt:50-55,138-158` 在异步加载 `appManager.users` 晚于目录选择返回或切换 `toggleAddKind` 时丢失 `group.json` 中的 `userId`，同样属实。不成立的部分：作者称 `SnapGroup.loadApps` 会从 `GroupBatchRestorer.kt:195` 在主线程触发，实查 `:195` 是 `showSuccessAppsDialog` 的对话框构建，全仓生产代码中 `SnapGroup.loadApps` 仅在 `AppDataRepository.kt:187,269` 的 `Dispatchers.IO` 协程中调用，不存在主线程调 `clearDiskCache()` 的路径。维持 P2。 |

**方案**

- 修改 `AddGroupBottomSheet`（`AddGroupBottomSheet.kt:40-61,106-130`）与 `GroupSettingFragment`（`GroupSettingFragment.kt:41-56,138-158`）：新增 `pendingUserId: Int?` 记录目录导入或用户手动选择的 `userId`（`AddGroupBottomSheet` 从添加分组集切回添加分组时若已选路径也重读一次 `group.json`），当 `appManager.users` 加载完成填充 `userIdSpinner.adapter` 后，优先按 `pendingUserId` 选中对应项。
- 配合 `r06-1`、`r06-2` 修改 `AppDataRepository.addAppsToGroup`（`AppDataRepository.kt:1030`）传入 `group.userId`，并移除 `AppIconUtils.loadAndSaveAppIcon`（`AppIconUtils.kt:43-44`）中的 `clearDiskCache()` 与 `clearMemory()`，守住多用户分组操作全程使用目标分组 `userId` 的不变量。
- 抽取用户列表返回与目录导入的 `userId` 选中决议纯函数并补 JVM 单测，覆盖「先选目录后返回 users」「先返回 users 后选目录」「从添加分组集切换为添加分组」三种顺序。

**落地**（agent:config-fixer，2026-11-07）：新增 `main/launch/group/PendingUserSelection`：记录目标 userId（`GroupSettingFragment` 初值取当前 `groupConfigData.userId`，`AddGroupBottomSheet` 初值为空），`onImported` 在目录导入读到 `group.json` 时更新，`onUsersLoaded` 在用户列表返回时按目标 userId 给出下标，谁后到都选中同一项；保存时 `resolve(selectedIndex)` 在列表可用时取下拉框，否则退回目标 userId（`AddGroupBottomSheet` 再退回 0）。`AddGroupBottomSheet` 在添加分组集模式下选目录也记下 `group.json` 的 userId，切回添加分组时下拉框已是该用户；`GroupSettingFragment` 删去 `loadConfig` 里列表未返回时无效的选中和列表返回时用旧 userId 覆盖的逻辑。`addAppsToGroup` 传 `group.userId` 与移除 `AppIconUtils` 的 Glide 清缓存见 [r06-1](r06-repository-state.md)、[r06-2](r06-repository-state.md) 的落地。测试：`PendingUserSelectionTest` 5 条，覆盖先选目录后返回用户、先返回用户后选目录、添加分组集时导入后切回、旧分组 userId 晚到、未知 userId 回退。真机未验证（多用户设备）。需求已补：AS-19.1（用户选择以目标用户为准），`PendingUserSelectionTest` 已标验收；图标按分组 userId 见 AS-19.2（agent:spec-writer，2026-11-07）。

## r05-4 `AppInfoModelLoader` 与 `AppTagHelper` 仅按 `packageName` 做缓存键且 `AppTagHelper` 存在未同步的 `MutableMap` 并发读写

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/glide/AppInfoModelLoader.kt:13-23`、`app/src/main/java/tiiehenry/android/app/snapshot/app/AppInfo.kt:47-67`、`app/src/main/java/tiiehenry/android/app/snapshot/app/tag/AppTagHelper.kt:16`、`app/src/main/java/tiiehenry/android/app/snapshot/app/tag/AppTagHelper.kt:42-47`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsViewModel.kt:60-63`
- 触发条件：（1）在存档页（`GroupItemAdapter.kt:130` 使用 `.load(appInfo)` 走 `AppInfoModelLoader`）存在两个不同 `userId` 或不同分组的同名包，或某应用从「未安装且无分组图标（回退系统默认机器人图标）」变为「已安装或同步进 `$pkgName.png`」；`AppInfoModelLoader.buildLoadData` 固定返回 `ObjectKey(model.packageName)`。（2）多用户下用户 0 与用户 10 安装了同一包名的不同版本（其中一个为 Xposed 模块、另一个不是），或用户升级某应用使其变为/不再是 Xposed 模块：`AppsViewModel.preloadAppTags` 在第 61 行按 `distinctBy { it.packageName }` 丢掉其他用户的 `AppInfo`，`AppTagHelper.getAppTags` 以 `appInfo.packageName` 为键写入进程级 `appTagsCache`，且生产代码没有任何地方调用 `AppTagHelper.clearCache()`；同时 `appTagsCache` 是普通 `LinkedHashMap`，可能被不同协程或主线程同时访问。
- 影响：（1）Glide 内存和磁盘缓存只认 `packageName`，不区分 `userId`、`versionCode` 和 `archiveIconFile` 是否存在；一旦某包在未安装且缺图标时被渲染过一次，默认图标就会以 `packageName` 为键写进 Glide 缓存，后续同步进图标或安装应用后存档网格仍一直显示默认图标。（2）`AppTagHelper` 永远沿用进程启动后第一次看到的该包名状态，应用安装升级后 Xposed 标签不更新，多用户同名包共享同一份标签缓存，并发读写 `appTagsCache` 时还存在 `ConcurrentModificationException` 或哈希表结构损坏风险。
- 修复方向：（1）`AppInfoModelLoader` 的 `ObjectKey` 改为包含 `model.packageName`、`model.userId`、`model.versionCode` 及 `model.archiveIconFile`（或图标文件长度/修改时间）；同时把 `AppsAdapter`、`SelectAppAdapter`、`IgnoreAppsFragment` 里阻塞主线程求值的 `.load(appInfo.icon)` 统一改为 `.load(appInfo)` 走后台 `AppInfoDataFetcher`。（2）`AppTagHelper.appTagsCache` 改为 `ConcurrentHashMap`，缓存键改为 `"${appInfo.packageName}:${appInfo.userId}:${appInfo.versionCode}"`，`AppsViewModel.preloadAppTags` 去掉 `distinctBy { it.packageName }`，并在 `AppDataRepository.loadApps` 刷新目录时调用 `AppTagHelper.clearCache()`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | `AppInfoModelLoader.kt:13-23` 固定以 `ObjectKey(model.packageName)` 作为 Glide 缓存键，存档网格 `GroupItemAdapter.kt:130` 调用 `.load(appInfo)` 时不区分 `userId`、`versionCode` 与 `archiveIconFile` 状态，未安装且缺图标时回退的默认图标（`AppInfo.kt:59-67`）会按包名缓存；同时 `AppsAdapter.kt:59-61`、`SelectAppAdapter.kt:105-107`、`IgnoreAppsFragment.kt:213-215` 均直接调用 `.load(appInfo.icon)` 在主线程同步求值 `AppInfo.icon`。`AppTagHelper.kt:16,42-47` 使用未同步的 `LinkedHashMap` 且仅以 `appInfo.packageName` 为键，`AppsListComponent.kt:189-199` 在 `Dispatchers.Default` 后台线程调用 `AppsViewModel.setAppsMap`（`AppsViewModel.kt:44-48,60-63`）按 `distinctBy { it.packageName }` 预热缓存，同时 `AppsViewModel.applyFilter`（`:123-132`）在主线程读取 `AppTagHelper.filterAppsByTags`，且全仓生产代码从未调用 `AppTagHelper.clearCache()`（仅 `AppTagFilterTest.kt:22,28` 调用）。维持 P2。 |

**方案**

- 修改 `AppInfoModelLoader.buildLoadData`（`AppInfoModelLoader.kt:13-23`）：将 `ObjectKey` 改为包含 `model.packageName`、`model.userId`、`model.versionCode` 与 `model.archiveIconFile` 的复合键；并将 `AppsAdapter.kt:60`、`SelectAppAdapter.kt:106`、`IgnoreAppsFragment.kt:214` 的 `.load(appInfo.icon)` 改为 `.load(appInfo)`。
- 修改 `AppTagHelper`（`AppTagHelper.kt:16,34-47`）、`AppsViewModel.preloadAppTags`（`AppsViewModel.kt:60-63`）与 `AppDataRepository.loadApps`（`AppDataRepository.kt:401`）：将 `appTagsCache` 换为 `ConcurrentHashMap`，缓存键改为 `"${appInfo.packageName}:${appInfo.userId}:${appInfo.versionCode}"`，`preloadAppTags` 按该复合键去重，并在 `loadApps` 刷新已安装目录时调用 `AppTagHelper.clearCache()`。
- 在 `AppTagFilterTest` 中补充多用户同名不同 `userId` 或 `versionCode` 应用的标签隔离单测，以及 `clearCache()` 后标签随新 `AppInfo` 更新的单测。

**落地**（agent:config-fixer，2026-11-07）：`AppInfoModelLoader` 的 `ObjectKey` 改为 `AppInfoModelLoader.cacheKey(model)`：`包名|userId|versionCode|archiveIconFile`。`archiveIconFile` 在 `SnapGroup.loadApps` 里无论文件在不在都会设，单靠它分不出「缺图标时的默认图标」与「补进图标后」，且 Glide 内存缓存按模型 `equals` 命中、与 `ObjectKey` 无关，所以另把默认图标移出缓存：`AppInfo` 新增 `loadIconOrNull()`（系统图标→分组目录图标，都没有返回 null），`icon` 惰性属性改为它加默认图标回退；`AppInfoDataFetcher` 改调 `loadIconOrNull()`，为 null 时 `onLoadFailed`，`GroupItemAdapter` 加 `.error(android.R.drawable.sym_def_app_icon)` 显示默认图标，失败结果不进 Glide 缓存。`AppTagHelper.appTagsCache` 换成 `ConcurrentHashMap`，键改为 `包名:userId:versionCode`（`AppTagHelper.cacheKey`）；升级会换 versionCode，因此不必在 `loadApps` 调 `clearCache()`。测试：`AppInfoModelLoaderTest`（键区分用户、版本、图标路径）；`AppTagFilterTest` 新增 `samePackageInAnotherUserGetsItsOwnTags`、`upgradedVersionIsRecomputedWithoutClearingTheCache`、`concurrentPreloadAndFilterDoNotCorruptTheCache`。未做（文件归 agent:ui-fixer 或不在本次范围）：`AppsAdapter`、`SelectAppAdapter`、`IgnoreAppsFragment` 的 `.load(appInfo.icon)` 改 `.load(appInfo)`；`AppsViewModel.preloadAppTags` 的 `distinctBy { it.packageName }`（现在只影响预热，其他用户的同名包在筛选时按自己的键现算）。存档网格图标刷新未经真机验证。

**落地（续）**（agent:followup-fixer，2026-11-07）：`AppsAdapter`、`SelectAppAdapter`、`IgnoreAppsFragment` 的 `.load(appInfo.icon)` 改为 `.load(appInfo)` 加 `.error(android.R.drawable.sym_def_app_icon)`，与 `GroupItemAdapter` 一致；图标不再在绑定时于主线程经惰性属性读取，改由 `AppInfoModelLoader` 在 Glide 后台线程取，缓存键带用户、版本和图标路径。`AppsViewModel.preloadAppTags` 改为 `distinctBy { AppTagHelper.cacheKey(it) }`，其他用户的同名包也会预热。测试：`AppTagFilterTest` 新增 `preloadWarmsTheSamePackageInEveryUser`。待真机：应用页、选择应用页、忽略列表的图标显示，以及系统和分组目录都没有图标时显示默认图标。

## r05-5 `ArchiveRoot` 与 `GlobalConfig.groups` 用无转义逗号拼接且 `GroupSetConfig` 写入非法颜色字符串后内存与重读结果不一致

状态：收窄。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchiveRoot.kt:10-33`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GlobalConfig.kt:23-35`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupSetConfig.kt:58-68`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupSetConfig.kt:90-94`
- 触发条件：（1）`GlobalConfig.groups` 或 `GlobalConfig.archiveRoots` 被传入空字符串 ID 或含逗号的 ID（`ArchiveRoot.encodeList` 与 `GlobalConfig.groups` 均直接用 `joinToString(",")` 和 `split(",")`）。（2）外部同步或手工编辑的 `groupset.json` 中 `accentColor` 为非空但非法的十六进制字符串（如 `"blue"`），首次 `GroupSetConfig.load()` 时 `parseAccentColor` 返回 `null`，不写 MMKV，`config.accentColor` 回退到按 `setId` 计算的默认色；但如果调用方曾对 `config.accentColor` 赋过值（写入了 MMKV），之后外部同步进来一份 `accentColor` 为 `null`（缺省）或非法值的 `groupset.json` 并调用 `config.load()`（路径未变，不经过 `rootPath` setter），第 90 行 `if (!prefs.containsKey(KEY_ACCENT_COLOR))` 为假，MMKV 里仍保留旧颜色，忽略了同步文件已清除强调色的事实。
- 影响：（1）含逗号的 ID 经一次保存再读取后会被拆成多个损坏的 ID 或被 `ArchiveRoot.decode` 静默丢弃，导致分组从顶层列表消失。（2）同一 `rootPath` 下 `groupset.json` 被外部同步修改了 `accentColor` 后，调用 `GroupSetConfig.load()` 不会把新颜色（或清除后的默认色）同步进 MMKV，`config.accentColor` 一直返回旧的 MMKV 缓存值，与新设备读同一份 `groupset.json` 看到的颜色不一致。
- 修复方向：（1）在 `ArchiveRoot.Set` / `ArchiveRoot.Group` 构造时 `require(id.isNotBlank() && ',' !in id)`（或改为 JSON 数组序列化）。（2）`GroupSetConfig.load()` 成功读取 `groupset.json` 后，若 `parseAccentColor(data.accentColor)` 非空则无条件更新 `prefs.encode(KEY_ACCENT_COLOR, parsed)`，若为空则 `prefs.removeValueForKey(KEY_ACCENT_COLOR)`，使 `load()` 真正以磁盘上的 `groupset.json` 为准。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 收窄 | 场景（2）属实：`GroupSetConfig.kt:82-95` 的 `load()` 在 `prefs.containsKey(KEY_ACCENT_COLOR)` 为真时直接跳过 `data.accentColor` 解析，而首次 `load()`（若文件含有效颜色）或 `accentColor` setter（`:65-68`）都会写入该 MMKV 键，导致同一 `rootPath` 下 `groupset.json` 的 `accentColor` 被外部同步修改或清空后再调 `load()` 时，`:59-61` 仍一直返回旧 MMKV 缓存值。场景（1）部分收窄：`ArchiveRoot.kt:10-33` 与 `GlobalConfig.kt:23-35` 确实使用未转义逗号拼接且未在构造时校验 ID，但全仓生产代码生成 `groupId` 与 `setId` 仅通过 `UUID.randomUUID().toString().substring(0, 7)`（`AppDataRepository.kt:483,542,950`、`GroupSetDiscovery.kt:42`），外部输入和目录名不会进入 ID，因此（1）仅是类型层缺少前置校验而非运行时可触发缺陷。维持 P3。 |

**方案**

- 修改 `GroupSetConfig.load`（`GroupSetConfig.kt:82-95`）：当 `result.value != null`（磁盘 `groupset.json` 存在且解析成功）时，若 `ConfigEnvironment.parseAccentColor(data.accentColor)` 非空则无条件执行 `prefs.encode(KEY_ACCENT_COLOR, parsed)`，若为空则执行 `prefs.removeValueForKey(KEY_ACCENT_COLOR)`，守住「同一路径重读 `groupset.json` 后强调色与磁盘文件内容一致」的不变量。
- 修改 `ArchiveRoot.Set` 与 `ArchiveRoot.Group`（`ArchiveRoot.kt:7-8`）：在 `init` 中增加 `require(id.isNotBlank() && ',' !in id)` 守住编码前置条件；在 `GroupSetConfigTest` 新增同一 `rootPath` 下修改和清除 `groupset.json` 中 `accentColor` 后调用 `load()` 的单测。

**落地**（agent:config-fixer，2026-11-07）：`GroupSetConfig.load()` 读到 `groupset.json`（未失败且文件存在）后以文件为准：`accentColor` 能解析就写入 MMKV，缺省、空白或非法就删掉 MMKV 键，回到按 `setId` 的默认色；文件不存在时保留本机 MMKV 颜色。`ArchiveRoot.Set` / `ArchiveRoot.Group` 在 `init` 里 `require(ArchiveRoot.isValidId(id))`（非空白、不含逗号）；`decode` 先校验，非法令牌返回 null 而不是抛异常；`GlobalConfig.groups` 的 setter 也用同一校验。测试：`GroupSetConfigTest` 新增 `reloading the same path follows a changed or cleared accent color in the file`、`missing groupset file keeps the local accent color`；新增 `ArchiveRootTest` 3 条。行为变化：曾在本机改过颜色、但同步进来的 `groupset.json` 没有 `accentColor` 时，重读后显示默认色（以前保留本机色）。需求已补：AS-18.3（分组集颜色以 `groupset.json` 为准）、AS-18.4（ID 不能为空白或含逗号），`GroupSetConfigTest`、`ArchiveRootTest` 已标验收（agent:spec-writer，2026-11-07）。
