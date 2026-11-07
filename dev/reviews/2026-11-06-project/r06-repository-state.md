# r06 仓库状态、工具类与公共 UI

审查了 `app/.../snapshot/repository`（`AppDataRepository`、`PackageDirTransfer`、`InstalledCatalog`、`ArchiveListProjector`、`ArchiveSearchFilter`、`ArchiveNavigation`、`GroupRemoval`、`GroupSetDeletion`、`GroupSetDiscovery`、`GroupSetMembership`、`PathRegistrationResult`）、`app/.../snapshot/utils`（`AppStatusHelper`、`AppSuspendTracker`、`ArchiveRenameHelper`、`AppIconUtils`、`GroupPathPickerHelper`、`PathHelper`、`AppShell`、`JsonUtils`、`BitmapUtils`、`AppDetailsLauncher`、`ApksUtil`）、`app/.../snapshot/ui/widget`（`FloatingBottomNav`、`CollapsibleSearchController`、`TagsFilterLayout`、`MaxHeightRecyclerView`、`TextHighlight`、`SearchFieldExt`）、`SnapshotApp`、`SnapshotViewModel`、`SingletonViewModelFactory` 及 `repository` 与 `ui` 下的全部 9 个单测文件。

`ArchiveListProjector`、`ArchiveSearchFilter`、`ArchiveNavigation`、`InstalledCatalog`、`GroupRemoval`、`GroupSetDeletion`、`GroupSetMembership`、`FloatingBottomNav`、`CollapsibleSearchController`、`TagsFilterLayout`、`MaxHeightRecyclerView` 等未发现新的实现缺陷；架构审查 `r04-app-state.md` 已记录的 `SnapshotViewModel` 主线程解析 `fileSystem`（r04-2）、`isAppsLoading` 状态复位（r04-3）、`loadGroups` 1 秒去重窗口（r04-4）、`SnapGroup.apps` 原地改写（r04-5）、`AppInfo` 惰性 IPC（r04-6）与单例 `SnapshotViewModel` 生命周期（r04-7）不在本文重复。剩余风险主要在于 `AppDataRepository` 缺乏可注入的单测接缝（r04-8）。本路共发现 5 条新问题。

## r06-1 后台线程保存应用图标时在非主线程调用 `Glide.clearMemory()` 导致异常并判定添加失败

状态：收窄。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppIconUtils.kt:43-44`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1025-1035`、`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:130-137`
- 触发条件：用户在应用页或选择应用页将已安装且有图标的应用添加到分组（`AppDataRepository.addAppsToGroup` 在 `Dispatchers.IO` 协程中执行），或 `SnapGroup.loadApps` 在 IO 线程为缺失 `.png` 的已安装应用补写图标。
- 影响：`saveIconToFile` 写盘成功后，`AppIconUtils.loadAndSaveAppIcon` 依次调用 `Glide.get(context).clearDiskCache()` 和 `Glide.get(context).clearMemory()`。Glide 的 `Glide.clearMemory()` 内部强制執行 `Util.assertMainThread()`，在 `Dispatchers.IO` 线程调用必然抛出 `IllegalArgumentException("You must call this method on the main thread")`。在 `AppIconUtils.loadAndSaveAppIcon` 中该异常若被 `catch (e: Exception)` 捕获会返回 `false`，若未来改为不吞异常则会冒泡到 `addAppsToGroup`；同时在工作线程全量清空 Glide 磁盘与内存缓存会无差别擦除整个应用的图片缓存，拖慢列表滚动。
- 修复方向：删除 `AppIconUtils.loadAndSaveAppIcon` 中的 `clearDiskCache()` 与 `clearMemory()`；图标加载处若需感知文件更新，改在 Glide 请求侧使用文件修改时间或长度作为 `ObjectKey` 签名，或至少将 `clearMemory()` 切回主线程执行。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 收窄 | `app/src/main/java/tiiehenry/android/app/snapshot/utils/AppIconUtils.kt:39-45` 在 `saveIconToFile` 写盘成功后同线程顺次调用 `Glide.get(context).clearDiskCache()` 与 `Glide.get(context).clearMemory()`，两者分别要求后台线程与主线程（`Util.assertBackgroundThread()` 与 `Util.assertMainThread()`），在 `AppDataRepository.kt:1021-1028` 与 `SnapGroup.kt:130-137` 的 `Dispatchers.IO` 调用下会先全量清空 Glide 磁盘缓存，随后 `clearMemory()` 必抛 `IllegalArgumentException` 并被 `AppIconUtils.kt:53-56` 的 `catch (e: Exception)` 捕获返回 `false`；若从主线程触发 `SnapGroup.loadApps`（如 `GroupBatchRestorer.kt:195`）则在 `clearDiskCache()` 处抛同类异常。不成立的部分是标题所称「导致判定添加失败」：异常已在 `AppIconUtils.kt:53` 内部吞掉，且全仓仅有的两处调用点（`AppDataRepository.kt:1021-1030`、`SnapGroup.kt:130-137`）均忽略布尔返回值，图标文件已在 `:39` 落盘，`addAppsToGroup` 仍正常走入 `:1029` 的 `AddAppItemResult.Added`。建议级别改为 P2：图标已写入磁盘且不会使添加应用报错或丢数据，实际影响是每次写图标无差别清空全局磁盘缓存、内存缓存未失效及返回值恒为 `false`。 |

**方案**

- 修改 `app/src/main/java/tiiehenry/android/app/snapshot/utils/AppIconUtils.kt:28-57` 的 `loadAndSaveAppIcon`，删去 `:43-44` 的 `Glide.get(context).clearDiskCache()` 与 `Glide.get(context).clearMemory()`，让函数仅负责拉取并写出 PNG。
- 修改 `app/src/main/java/tiiehenry/android/app/snapshot/glide/AppInfoModelLoader.kt:19-22` 的 `buildLoadData`，在 `ObjectKey` 中加入 `model.userId`、`model.versionCode` 与 `model.archiveIconFile`，避免靠全量清空缓存感知新图标。
- 守住不变量：`loadAndSaveAppIcon` 在任意线程调用都不触发 Glide 线程断言异常，且返回值真实反映图标文件是否成功写出；新增单测验证 `saveIconToFile` 成功时返回 `true`。

**落地**（agent:config-fixer，2026-11-07）：`AppIconUtils.loadAndSaveAppIcon` 删去 `clearDiskCache()` / `clearMemory()` 和不再需要的 `context` 参数，只拉取并写 PNG，返回值即是否写成功；调用方 `SnapGroup.loadApps`、`AppDataRepository.addAppsToGroup` 同步去掉实参。新图标的可见性改由缓存键和「默认图标不进缓存」保证，见 [r05-4](r05-config-group.md) 的落地。未做：`saveIconToFile` 依赖 `Bitmap.compress`，JVM 单测无法覆盖，方案里「saveIconToFile 成功时返回 true」的单测没有写。

## r06-2 `addAppsToGroup` 创建空包目录时不检查 `mkdirs` 返回值且固定以主用户 `userId = 0` 拉取图标

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1020-1034`
- 触发条件：1）向分组添加应用时底层 `fileSystem.mkdirs(packageDir)` 因权限、挂载或远端文件系统故障返回 `false`（`IFileSystem.mkdirs` 失败只返回 `false` 而不抛异常）；2）向非主用户分组（`group.userId != 0`，如工作资料或分身用户 10/999）添加仅在该用户下安装的应用。
- 影响：1）`fileSystem.mkdirs(packageDir)` 返回 `false` 时未被检查，`AppIconUtils.loadAndSaveAppIcon` 内部同样吞掉异常并返回 `false`，代码直接走到 `resultItems[packageName] = AddAppItemResult.Added` 并标记 `wrote = true`。界面提示「已添加」，但 `reloadGroupsLocked` 扫盘时因包目录不存在，应用根本不会出现在分组中（静默丢数据）。2）第 1030 行将 `userId` 硬编码为 `0`（而 `SnapGroup.kt:135` 传的是 `userId`），导致多用户分组在添加仅安装于子用户的应用时无法从系统获取图标。
- 修复方向：`!fileSystem.exists(packageDir)` 分支检查 `!fileSystem.mkdirs(packageDir) && !fileSystem.exists(packageDir)`，失败时记入 `AddAppItemResult.Error` 并 `continue`；将 `AppIconUtils.loadAndSaveAppIcon` 的第 5 个参数由硬编码 `0` 改为 `group.userId`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | `provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:60-67` 的 `mkdirs` 捕获异常并返回 `false`，而 `app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1016-1030`（原 `:1020-1034`）既不检查 `fileSystem.mkdirs(packageDir)` 返回值，也不校验已有同名路径是否为 `TYPE_DIR`，随后 `AppIconUtils.loadAndSaveAppIcon` 同样吞错返回 `false`，代码直接写入 `AddAppItemResult.Added` 并触发 `reloadGroupsLocked`，但 `SnapGroup.kt:118-120` 仅加载 `TYPE_DIR` 子目录，导致界面提示成功而分组内无此应用。同时 `AppDataRepository.kt:1026` 将 `userId` 硬编码为 `0`（对照 `SnapGroup.kt:135` 传入 `userId`），在多用户分组下会向主用户查图标（若主用户安装了同名应用还会把主用户图标存成子用户分组图标）。建议级别改为 P2：此处仅预建空包目录与缓存图标，不破坏已有快照或应用数据，后果是创建目录失败时向用户假报成功及多用户图标拉取错位。 |

**方案**

- 在 `app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1016-1030` 的 `addAppsToGroup` 中抽出纯辅助函数校验包目录准备结果：要求 `fileSystem.fileType(packageDir) == IFileType.TYPE_DIR`，否则执行 `fileSystem.mkdirs(packageDir)` 并复核 `fileType(packageDir) == IFileType.TYPE_DIR`，仍不满足则记入 `AddAppItemResult.Error("mkdirs failed: $packageDir")` 并跳过该包。
- 将 `AppDataRepository.kt:1026` 传给 `AppIconUtils.loadAndSaveAppIcon` 的 `userId` 参数由 `0` 改为 `group.userId`。
- 守住不变量：仅当 `{group.path}/{packageName}` 在磁盘上确认为 `TYPE_DIR` 时才返回 `AddAppItemResult.Added`；在 `AddAppsResultUiTest` 或新增仓库单测中用假 `IFileSystem` 覆盖 `mkdirs` 返回 `false` 与同名普通文件已存在两种失败情形。

**落地**（agent:config-fixer，2026-11-07）：`addAppsToGroup` 复用 `prepareRegistrationDirectory(packageDir, fileSystem::fileType, fileSystem::mkdirs)`：已是目录直接通过，不存在时 `mkdirs` 后复核为 `TYPE_DIR`，同名普通文件或复核失败返回原因，记 `AddAppItemResult.Error(原因)` 并跳过该包，不写图标、不计入 `wrote`。拉图标的 userId 由 `0` 改为 `group.userId`。测试：判定逻辑由已有 `PrepareRegistrationDirectoryTest`（AS-09.2）覆盖；`addAppsToGroup` 本身没有假 `IFileSystem` 的单测接缝（同 [r04-8](../2026-11-06-architecture/r04-app-state.md)），接入只经代码阅读。建议把 AS-09.2 的适用范围扩到「向分组添加应用时预建包目录」（需求条目由 agent:spec-writer 落）。需求已补：AS-09.2 扩到向分组添加应用；拉图标用分组 userId 见 AS-19.2（人工验证，agent:spec-writer 以代码阅读核对，2026-11-07）。

## r06-3 分组与分组集新建及换路径时未校验 `mkdirs` 结果，且当磁盘 `listDir` 静默返回空列表时会误注销集内已有成员

状态：收窄。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:488-490`、`:539-541`、`:575-605`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/GroupSetDiscovery.kt:55-60`、`:92-108`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:48-52`
- 触发条件：1）在 `addGroup` 或 `addGroupSet` 中，目标路径不存在且 `fileSystem.mkdirs(normalizedPath)` 返回 `false`；2）在 `addGroupSet`、`refreshGroupSet` 或 `updateGroupSetPath` 调用 `discoverGroupsLocked` 时，集目录不存在（如刚在 `updateGroupSetPath` 中改成尚不存在的新路径，或存储短暂未就绪）或底层 `FileSystemImpl.listDir` 因 `ExtendedFile.list()` 返回 `null` 而兜底返回空列表 `mutableListOf()`。
- 影响：`discoverGroupSetMembers` 设计的安全前提是「`listDir` 失败时抛异常或返回 `null`」，但实际实现 `FileSystemImpl.listDir` 永远返回非空 `MutableList<String>`（底层 `file.list() == null` 时返回空列表）。当集目录不可读或尚不存在时，`discoverGroupSetMembers` 收到空列表并判定 `committed = true`、`foundBaseSet = emptySet()`，随即将该集下所有已登记成员放入 `removedIds`。`discoverGroupsLocked` 接着从 `GlobalConfig.groups` 移除这些成员并对每个成员执行 `config.mmkv.clearAll()`，静默抹掉子分组登记和 MMKV 配置。此外 `addGroup` 在 `mkdirs` 返回 `false` 后直接调用 `group.config.registerPath(...)` 写配置文件，因父目录未建成而在 `ConfigFileStore.write` 抛异常，错误被笼统报为失败。
- 修复方向：在 `addGroup`、`addGroupSet`、`updateGroupSetPath` 中确保目标目录存在且为 `TYPE_DIR`（`mkdirs` 失败且目录仍不存在时直接返回 `PathRegistrationResult.Error`）；在进入 `discoverGroupSetMembers` 前先校验 `fileSystem.fileType(setPath) == IFileType.TYPE_DIR`，若非目录则中止扫描并保留原登记。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 收窄 | 核心缺陷成立：`app/src/main/java/tiiehenry/android/app/snapshot/repository/GroupSetDiscovery.kt:55-60` 依赖 `listDir` 抛异常或返回 `null` 中止扫描，但 `provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:48-52` 在 `file.list() == null`（目录不存在、非目录或远端 IO 失败）时兜底返回空列表 `mutableListOf()`，因此在 `refreshGroupSet`（`AppDataRepository.kt:614-636`）、未改路径的 `updateGroupSetPath`（`:881-918`）或对已有独立分组父目录执行 `addGroupSet`（`:535-550`）时，一旦集目录不可读或不存在，`discoverGroupsLocked`（`:565-601`）就会将该集路径下所有已登记成员归入 `removedIds`，从 `GlobalConfig.groups` 移除并执行 `SnapGroup(id).config.mmkv.clearAll()`；同时 `addGroup`（`:484-486`）与 `addGroupSet`（`:535-537`）忽略 `fileSystem.mkdirs` 返回值，仅靠 `ConfigFileStore.write`（`ConfigFileStore.kt:73`）的非 Root `File.mkdirs()` 兜底。不成立的部分是观察中「`updateGroupSetPath` 改成尚不存在的新路径会误注销原成员」：`updateGroupSetPath`（`:913`）在 `discoverGroupsLocked` 前先执行 `set.save()` 创建新目录（失败即抛异常中止），且 `GroupSetDiscovery.kt:92-97` 只匹配 `GroupSetMembership.isMemberOf(normalized, normalizedSet)` 为真的分组，原路径下的成员并不匹配新 `setPath`。与 [架构审查](../2026-11-06-architecture/README.md) 的 [r10-3](../2026-11-06-architecture/r10-fix-archive.md) 同源，但分组集发现路径未被覆盖，维持 P1。 |

**方案**

- 在 `app/src/main/java/tiiehenry/android/app/snapshot/repository/GroupSetDiscovery.kt:34-60` 的 `discoverGroupSetMembers` 开头先调用 `fileType(normalizedSet)`，若返回值不为 `IFileType.TYPE_DIR` 或抛异常则直接返回 `aborted("setPath is not a directory")`，并在 [架构加固第二期](../../plans/2026-11-arch-hardening.md) 第 3 批落地 `IFileSystem.listDirOrNull` 时将 `AppDataRepository.kt:576` 的 `listDir` 切换过去。
- 在 `AppDataRepository.kt` 的 `addGroup`（`:484-486`）、`addGroupSet`（`:535-537`）、`updateGroupPath`（`:846-849`）和 `updateGroupSetPath`（`:910-914`）中统一先经 `fileSystem` 确保目标路径存在且 `fileType == IFileType.TYPE_DIR`（不存在则 `fileSystem.mkdirs` 后复核），失败时直接返回 `PathRegistrationResult.Error` 而不写入配置或触发扫描。
- 守住不变量：集目录本身不存在、非目录或列目录失败时，`discoverGroupSetMembers` 的 `committed` 必为 `false` 且 `removedIds` 为空；在 `GroupSetDiscoveryTest.kt` 中新增「`setPath` 的 `fileType` 为 `TYPE_NONE` 或 `TYPE_OTHER` 时即使 `listDir` 返回空列表也不注销已有成员」的用例。

**落地**（agent:repo-fixer，2026-11-07）：按方案并一起做了 [架构加固第二期](../../plans/2026-11-arch-hardening.md) 第 3 批的 r10-3 余项。`IFileSystem` 加 `listDirOrNull`（读不到返回 null，可读的空目录返回空表；没用 Java `default`，`api` 不写实现），`FileSystemImpl` 透传 libsu `list()` 的 null 并吞异常为 null，四个测试替身同步实现。`discoverGroupSetMembers` 先看 `fileType(setPath)`，不是 `TYPE_DIR` 或抛异常即 `aborted`；`discoverGroupsLocked` 的列目录换成 `listDirOrNull`，所以 `refreshGroupSet`、`addGroupSet`、`updateGroupSetPath` 在集目录读不到时都保留登记和 MMKV。新增纯函数 `prepareRegistrationDirectory`（`PathRegistrationResult.kt`）：已是目录直接通过，`TYPE_NONE` 时 `mkdirs` 后复核类型，其他类型或复核失败返回原因；`addGroup`、`addGroupSet`、`updateGroupPath`、`updateGroupSetPath` 在写配置和扫描前调用，失败返回 `PathRegistrationResult.Error`（界面沿用 `error_path_registration_failed`，未加文案）。`SharedApks.sharedApkReferencedOnDisk` 的 `entries` 改为 `List<String>?`，null 或抛异常保留 APK，去掉 `mustContain`；`ArchiveManager.cleanupArchivedApks` 传 `listDirOrNull`。测试：`GroupSetDiscoveryTest` 加 `set path that is missing or not a directory keeps members even with an empty listing`（`TYPE_NONE`、`TYPE_OTHER`、`TYPE_FILE`）、`set path stat throw keeps members`、`readable empty set directory unregisters its members`；新增 `PrepareRegistrationDirectoryTest` 五条；`SharedApksTest` 的 `empty listing keeps the APK` 与 `listing without the apks directory keeps the APK` 换成 `listing reported as failed keeps the APK` 和 `readable listing is trusted without the apks directory`。文档改了 `docs/modules/api/INDEX.md`、`docs/systems/snapshot/INDEX.md` 的回收段与 `GROUP_SET.md` 的扫描和边界表。未做：`ArchiveManager.clearAllArchives` 的 `sharedApksRemovable` 与版本目录清理仍用 `listDir` 加「须含 `apks`」判断；`AppDataRepository` 本身仍无单测接缝（r04-8），四处接入未经单测覆盖；`docs/requirements/snapshot-safety.md` AS-02.2 仍写「列表里没有 `apks` 按读不到处理」，需改成 `listDirOrNull` 返回 null。需求已补：AS-02.2 改为「`listDirOrNull` 返回 null 即视为读不到」；AS-09.1（集目录读不到时保留已登记成员）、AS-09.2（新建与换路径前目录必须可建出），`GroupSetDiscoveryTest`、`PrepareRegistrationDirectoryTest` 已标验收（agent:spec-writer，2026-11-07）。

## r06-4 跨独占分组移动应用时以「目录非空」代替「存在完整存档」且忽略隐藏项与特殊文件，导致残留空壳被当成已迁移或复制漏项后删源

状态：收窄。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1191-1197`、`:1276-1279`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/PackageDirTransfer.kt:22-49`、`:52-65`、`:79-93`
- 触发条件：1）源分组包目录已被移除或尚无目录，而目标分组同名包目录下仅有一个空子目录（如空的 `apks/`、`instances/`）或单个残留文件；2）跨挂载点移动应用，`fileSystem.move` 返回 `false` 回退到 `copyRecursively`，源包目录下存在符号链接/特殊文件（`fileType` 为 `TYPE_OTHER`）或深层空目录。
- 影响：1）`isCompletePackageDir` 仅判断 `!isCompletelyEmptyDir(fileSystem, path)`（即顶层 `listDir` 含任意非 `.`/`..` 项），当 `!srcExists && dstExists` 时，哪怕目标目录里只有一个空 `apks/` 目录而没有任何有效快照或实例，也会进入 `AlreadyAtTarget` 分支提交元数据迁移。2）`collectRelativeTree` 只收集 `TYPE_DIR` 和 `TYPE_FILE`，完全忽略 `TYPE_OTHER`（如符号链接）；`isCompleteRelativeTo` 在 `src.files.isNotEmpty()` 时只比对 `src.files` 而不比对 `src.directories`，且在 `isStrictSubsetResidual` 中若目标含有 `TYPE_OTHER` 节点也不会被识别为外来文件，可能误删目标或漏拷后删源。
- 修复方向：`isCompletePackageDir` 应至少确认目标目录下含有可读的 `meta-info.json` 存档或有效实例槽（与 `SharedApks` / `InstanceCatalog` 的判定对齐）；`collectRelativeTree` 遇到 `TYPE_OTHER` 或未知类型时标记树不可比较（`listed = false`），拒绝走 `isStrictSubsetResidual` 自动删除目标，并在 `isCompleteRelativeTo` 中同时校验 `src.directories.all { it in dst.directories }`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 收窄 | `app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1187-1193` 与 `:1272-1275`（原 `:1191-1197`、`:1276-1279`）的 `isCompletePackageDir` 确实只判断 `!isCompletelyEmptyDir(fileSystem, path)`，目标目录仅有空 `apks/` 或 `.snapshot-*.pending` 时也会在 `!srcExists && dstExists` 下走 `AlreadyAtTarget`；`app/src/main/java/tiiehenry/android/app/snapshot/repository/PackageDirTransfer.kt:22-49` 的 `collectRelativeTree` 在 `when (fileSystem.fileType(child))` 中只处理 `TYPE_DIR` 与 `TYPE_FILE`，遇到 `TYPE_OTHER`（含 `FileSystemImpl.kt:42-45` 异常兜底返回的 `TYPE_OTHER`）或悬空符号链接的 `TYPE_NONE` 时静默忽略且保持 `listed = true`，会导致 `isStrictSubsetResidual`（`:79-93`）误删目标或 `isCompleteRelativeTo`（`:52-65`）在源子树漏检时删源，且 `isCompleteRelativeTo` 在 `src.files.isNotEmpty()` 时未比对 `src.directories`（而 `src.files.isEmpty()` 且含空子目录时 `:60` 要求 `dst.directories.isEmpty()` 反而恒为 `false`）。收窄的部分：小节标题所称「忽略隐藏项」不成立，`PackageDirTransfer.kt:32` 仅跳过 `.` 与 `..`，普通以 `.` 开头的隐藏文件或目录仍会被正常遍历。维持 P1。 |

**方案**

- 修改 `app/src/main/java/tiiehenry/android/app/snapshot/repository/PackageDirTransfer.kt:22-49` 的 `collectRelativeTree`：在 `when (fileSystem.fileType(child))` 的 `else` 分支（`TYPE_OTHER` 或 `TYPE_NONE`）将 `listed` 置为 `false` 并提前返回；在 `isCompleteRelativeTo`（`:52-65`）中改为统一校验 `src.files.all { (rel, size) -> dst.files[rel] == size } && src.directories.all { it in dst.directories }`。
- 修改 `app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1272-1275` 的 `isCompletePackageDir`（移入 `PackageDirTransfer.kt` 以便单测）：要求目标目录至少含有一个带 `meta-info.json` 的快照子目录或已提交的实例槽（不含 `.pending` 半成品时才算完整）。
- 守住不变量：存在未知节点类型或 stat 失败时，目录树比较一律视为不可比（不自动删目标、不判定复制完成删源）；在 `PackageDirTransferTest.kt` 中补充 `TYPE_OTHER` 节点、深层空目录与 `isCompletePackageDir` 的单测。

**落地**（agent:repo-fixer，2026-11-07）：`isCompletePackageDir` 从 `AppDataRepository` 移到 `PackageDirTransfer.kt` 改为 `internal`：目标须是目录且可列出，并至少有一个不以 `.` 开头、含 `meta-info.json`（`TYPE_FILE`）的快照子目录，或 `instances/{id}/meta-info.json`（`id` 过 `InstanceNames.isSlotId`，`.committing`、`.previous` 不算）；只有 `apks/`、空 `instances/` 或只带 pending 清单都不算，于是「源无、目标残缺」走 `source packageDir missing` 错误而不补元数据。`collectRelativeTree` 的 `listed` 改名 `comparable`：根不是目录、任一层 `listDirOrNull` 为 null、子项类型为 `TYPE_OTHER` 或 `TYPE_NONE` 都立即判为不可比较；`isCompleteRelativeTo` 统一校验源文件同长度到达和 `src.directories` 全在目标（修掉原来「源只有空目录时要求目标完全为空」的反向判断）；`isCompletelyEmptyDir` 也改用 `listDirOrNull`。方案外加一处：`move` 失败后先确认源树可比较再复制，否则直接 `Error` 不复制、不删源。测试（`PackageDirTransferTest`，原 4 条加 6 条）：`special entry in the target is not a residual and keeps both sides`、`source with a special entry is not copied when move fails`、`copy that drops a deep empty directory keeps the source`、`copy whose target cannot be listed keeps the source`、`copy with deep empty directories completes and deletes the source`、`complete package dir needs a committed snapshot or instance`；替身加了特殊节点、不可列目录和复制后钩子。`GROUP_MEMBERSHIP.md` 的幂等表补「源无、目标有但不完整」一行和「完整」「不可比较」的定义。未做：含符号链接的包目录跨挂载点移动现在一律失败，需真机确认是否有正常快照会带符号链接；`moveAppBetweenGroupsLocked` 本身无单测。需求已补：AS-09.3（目标有已提交快照或实例才算迁移完成）、AS-09.4（特殊文件、列目录失败或复制不完整时不删源），`PackageDirTransferTest` 已标验收（agent:spec-writer，2026-11-07）。

## r06-5 `AppStatusHelper.getPackageStatus` 与重命名、挂起恢复存在版本降级误判、重命名允许前导点号及包级锁外解冻竞态

状态：收窄。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:47-59`、`:134-153`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/ArchiveRenameHelper.kt:188-195`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:339-344`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:383-384`
- 触发条件：1）已安装应用升级后版本高于最新存档（`installedVersion > latestArchiveVersion`），或 `getPackageInfo` 偶发异常返回 `0L`；2）用户在重命名存档时输入 `apks`、`instances` 或以 `.` 开头（如 `.hidden`）、含首尾空白的名称；3）单应用快照或实例操作刚在 `finally` 中调用 `endPackageOp` 释放包级锁，紧接着另一协程启动同一应用的快照并调用 `preparePackageForSnapshot` 挂起应用，而前一协程随后执行 `releasePackageAfterSnapshot`。
- 影响：1）`AppStatusHelper.getPackageStatus` 注释写「存档版本高于已安装版本表示可更新」，代码却写 `latestArchiveVersion != installedVersion`，导致应用常规升级后全被标为 `CAN_UPDATE`。2）`ArchiveRenameHelper.isValidArchiveName` 未拦截保留目录名 `apks`、`instances` 及以 `.` 开头的名称（`SnapshotCreator` 临时目录以 `.snapshot-` 开头），重命名为 `apks` 或 `instances` 后该存档在 `ArchivedApp.loadArchives`（第 40–42 行显式过滤 `"apks"` 和 `InstancePaths.ROOT_DIR`）中会直接从列表消失。3）`SnapshotCreator` 与 `InstanceStore` 均在释放 `PackageOpGuard` 之后才调用 `releasePackageAfterSnapshot`，因 `AppSuspendTracker` 是全局集合而非引用计数，前一任务会解除后一任务刚挂起的应用并清除追踪记录。
- 修复方向：1）版本比较按语义改为 `installedVersion in 1 until latestArchiveVersion`（或明确区分版本不一致状态）；2）`ArchiveRenameHelper.isValidArchiveName` 要求 `name == name.trim()`、禁止以 `.` 开头，并拒绝 `SharedApks.DIR_NAME`（`"apks"`）与 `InstancePaths.ROOT_DIR`（`"instances"`）；3）将 `AppStatusHelper.releasePackageAfterSnapshot` 移到 `endSnapshotPackageOp` / `guard.endPackageOp` 之前，使挂起与解冻完整受包级应用锁 `appKey` 保护。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 收窄 | 第 1 点与第 3 点成立：`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:47-59` 注释写「存档版本高于已安装版本表示可更新」，但 `:55` 写成 `latestArchiveVersion != installedVersion`，将 `installedVersion > latestArchiveVersion` 的常规升级与 `getPackageInfo` 失败返回的 `0L` 均误标为 `PackageStatus.CAN_UPDATE`（全新发现）；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:339-344` 与 `app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:383-384` 都先释放 `PackageOpGuard` 再调用 `AppStatusHelper.releasePackageAfterSnapshot`，而 `AppSuspendTracker.kt:24-38` 用无引用计数的 MMKV 集合记录挂起状态（另 `SnapshotCreator.kt:119` 以 `item.appInfo.userId` 取 `appKey` 却在 `:145`、`:342` 以 `group.userId` 挂起和解冻），该窗口在 [架构审查](../2026-11-06-architecture/README.md) 的 [r09 复审前言](../2026-11-06-architecture/r09-fix-locks.md) 仅作为剩余风险顺带提及、未立项也未进计划，本条正式立项成立。收窄的部分：第 2 点中 `ArchiveRenameHelper.kt:188-195` 未拦截保留名 `apks`、`instances` 与前导 `.` 已由 [架构审查 r05-6](../2026-11-06-architecture/r05-snapshot-domain.md) 及 [架构加固第二期](../../plans/2026-11-arch-hardening.md) 第 6 批覆盖，仅首尾空白校验（`name == name.trim()`）为本条新增细节。维持 P2。 |

**方案**

- 在 `app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:47-59` 中抽出纯函数 `resolvePackageStatus(isInstalled: Boolean, installedVersion: Long?, latestArchiveVersion: Long?): PackageStatus`，仅当 `installedVersion != null && latestArchiveVersion != null && latestArchiveVersion > installedVersion` 时返回 `CAN_UPDATE`（`getPackageInfo` 失败或返回 `null` 时 `installedVersion` 记为 `null` 并返回 `INSTALLED`）。
- 在 `SnapshotCreator.kt:335-355` 与 `InstanceStore.kt:382-385` 的 `finally` 中，用内层 `try { withContext(NonCancellable) { AppStatusHelper.releasePackageAfterSnapshot(...) } } finally { endPackageOp(...) }` 保证先解冻再放锁，并统一 `SnapshotCreator` 中挂起、解冻与 `appOpKey` 使用同一个 `userId`。
- `ArchiveRenameHelper.isValidArchiveName`（`ArchiveRenameHelper.kt:188-195`）随 [架构审查 r05-6](../2026-11-06-architecture/r05-snapshot-domain.md) 接入包目录布局保留名与前导 `.` 检查时，一并加上 `name == name.trim()`。
- 守住不变量：包的挂起与解冻全程处于 `PackageOpGuard` 的同一 `(packageDir, appKey)` 锁保护内，且仅当存档版本严格高于已安装版本时提示 `CAN_UPDATE`；新增单测覆盖 `resolvePackageStatus`（含 `installedVersion > latestArchiveVersion` 与 `installedVersion == null`）及 `isValidArchiveName`。

**落地**（agent:archive-fixer，2026-11-07）：三点都做了。第一，`AppStatusHelper` 抽出 `resolvePackageStatus(isInstalled, installedVersion, latestArchiveVersion)`：只有存档版本严格高于已安装版本才返回 `CAN_UPDATE`；`getPackageInfo` 失败或返回 null 时已安装版本记为 null，返回 `INSTALLED`。第二，`ArchiveRenameHelper.isValidArchiveName` 改为 `internal`，拒绝首尾空白、以 `.` 开头（含 `.`、`..`、`.snapshot-*`），以及 `SharedApks.DIR_NAME`、`InstancePaths.ROOT_DIR`。这部分与[架构审查 r05-6](../2026-11-06-architecture/r05-snapshot-domain.md) 的重叠项一起在这里落地，包目录布局类（`isReserved` / `isPendingSnapshot`）没有建。第三，新增 `releaseSuspensionThenEndOp(release, endOp)`：先解冻，`finally` 里再释放包级锁。`SnapshotCreator` 的 `finally`（放在 `NonCancellable` 里）和 `InstanceStore.guarded` 都改用它；`SnapshotCreator` 的挂起、解冻、取配置和 `appOpKey` 统一用 `item.appInfo.userId`，不再混用 `group.userId`。测试：新增 `PackageStatusAndRenameTest` 4 条（版本比较含已安装更高和读不到版本、重命名的保留名与空白、先解冻后放锁、解冻抛异常时仍放锁）。未做：`AppSuspendTracker` 仍是无计数的集合，同一应用的挂起依赖包级锁串行化，没有改成引用计数。需求已补：AS-05.3（先解除挂起再释放包级锁），`PackageStatusAndRenameTest` 已标验收；版本比较和重命名保留名属修复，未立需求条目（agent:spec-writer，2026-11-07）。
