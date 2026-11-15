# r14 存档页、制作编排、批处理与弹出菜单

审查了本路前缀内全部 31 个源码文件（`main/launch/` 根下 8 个，`makearchive/` 含 `progress/` 共 6 个，`batch/` 10 个，`exception/` 5 个，`popup/` 2 个）和 7 个测试文件（根下 `ArchiveDisplayCollapsedTest.kt`、`ArchiveMutationUiTest.kt`，`batch/` 下 5 个），读的是含他人未提交改动的工作区版本。本路前缀里实际有 6 个文件带未提交改动：`GroupActionsController.kt`、`GroupsAdapter.kt` 按项目审查 r05-2、r08-2 的方向修；`GroupBatchArchiver.kt`、`ArchiveItemAdapter.kt` 随项目审查 r03-1 改为由调用方传 `IFileSystem`；`SnapshotCreator.kt` 按 r08-5 改提交后卸载，加了未发布共享 APK 的回收，并改成先解除挂起再释放包锁；`GroupItemAdapter.kt` 加了图标兜底。另外追了 `GroupConfig` / `ConfigFileStore` 的写入失败语义、`FileSystemProviderImpl.provide()` 的重连与抛错、`AppDataRepository.refreshGroup` 的实例替换，以及 `ArchiveManager`、`AppStatusHelper` 的收尾。跳过的已登记问题：项目审查 r05-2、r08-2～r08-5；架构审查 r03-2、r04-1、r04-5、r04-6、r05-7；2026-10-24 r15-1～r15-3、r16-1～r16-5。「删除全部」连带删掉固定实例已由本轮 r05-1 报告，根因在 `ArchiveManager`，本路不重复。本路共发现 3 条。

## r14-1 存档页写分组配置时不处理失败：配置文件读不出或写不进时，绑定自定义排序卡片、拖拽排序、切换排序方式和切换锁定都会在主线程抛异常崩溃

状态：成立。

**观察**（作者：agent:r14-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:241`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:358-363`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:447-458`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:315-324`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:344-355`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:178-183`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemPopupMenu.kt:131-140`；对照 `app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfig.kt:134-141`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfigState.kt:26-31`、`app/src/main/java/tiiehenry/android/app/snapshot/config/ConfigFileStore.kt:70-84`、`app/src/main/res/navigation/nav_graph.xml:5`
- 症状：分组目录里 `items.json`、`excludes.json`、`action.json` 任一份已存在但解析不出（`group.json` 正常且排序是自定义），或者写配置文件失败（存储空间不足、目录对应用进程不可写）时，只要组内成员和已保存的自定义顺序不一致（加入或删掉过应用），这张卡片一绑定应用就崩溃。存档页是导航起始页；重启后磁盘上的顺序仍没写进去，读失败也还在，所以每次启动只要这张卡片进入屏幕就再崩一次。同样的配置下，拖拽组内应用、在排序菜单里选任意一种排序、在应用弹窗里点锁定，也都会直接崩溃。
- 原因：2026-10-24 r11 之后，`GroupConfig.ensureWritable()` 在任一配置文件读失败（`readFailed`）时有意抛 `IllegalStateException` 拒绝保存（`GroupConfig.kt:134-141`、`GroupConfigState.kt:31`），`ConfigFileStore.write` 写失败时也把 `IOException` 抛给调用方（`ConfigFileStore.kt:70-84`）。本路四个调用点都没有接住，异常全部落在主线程回调里：`bind()` 经 `refresh()` 进入 `applySorting()`，发现顺序有变化就在 RecyclerView 绑定过程中直接 `group.config.save()`（`GroupsAdapter.kt:241`、`:361-363`、`:455-457`）；拖拽的 `onMove` 每移一格调 `saveSortOrderToConfig`，同样直接 `save()`（`:323`、`:354`）；排序菜单调 `saveGroupData()`（`GroupActionsController.kt:182`）；锁定按钮调 `removeFromLockedList` / `addToLockedList`（`ArchiveItemPopupMenu.kt:134`、`:138`）。
- 方向：存档页的配置写入统一接住失败（提示保存失败并回滚内存里的改动），并把 `applySorting` 里的写盘移出绑定路径，绑定只负责排序显示。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v14-verifier | 成立 | 四个调用点都在主线程，都没有接异常。`app/…/config/GroupConfig.kt:134-141` 的 `ensureWritable` 在 `readFailed` 时抛 `IllegalStateException`；`readFailed` 来自 `GroupConfigState.kt:26-31`，任一份已存在的文件解析失败都算（fastjson2 抛错在 `ConfigFileStore.kt:54-68` 记为失败）；`ConfigFileStore.kt:70-84` 写失败时把异常抛给调用方。核对时 `GroupsAdapter.kt` 有他人未提交的改动：两处排序写入改走新加的 `saveSortConfig`（`app/…/main/launch/GroupsAdapter.kt:361-366`），对 `resolveGroup` 取到的当前实例先改内存、再在 `:364` 调 `saveGroupData()`，只写 `group.json`，但同样不接异常，而 `saveGroupData()` 照样经 `ensureWritable` 拒写。`:241` 的 `bind` 经 `refresh`（`:371-373`）进入 `applySorting`，自定义排序且成员与已存顺序不一致时在 `:465-467` 写盘；拖拽 `onMove`（`:315-325`）每移一格经 `saveSortOrderToConfig`（`:344-356`）写盘；`GroupActionsController.kt:181-182` 先改 `sortType` 再 `saveGroupData()`；`popup/ArchiveItemPopupMenu.kt:134`、`:138` 直接调 `removeFromLockedList` / `addToLockedList`。作者引用的 `GroupsAdapter.kt:354`、`:457` 随这次改动移到了上面的位置，结论不变。`group.json` 读失败时排序退回默认，所以绑定和拖拽要求 `group.json` 正常，排序菜单和锁定在四份任一读失败时都会崩，与作者写的条件一致。`app/src/main/res/navigation/nav_graph.xml:5` 的起始页是 `launcherFragment`；进程重启后配置从磁盘重读，读失败和顺序不一致都还在，卡片一绑定就再崩。`app/src/main/java` 里没有设置默认的未捕获异常处理器。2026-10-24 r11-2 的方案只要求「失败要传出调用方」，没有登记界面调用方不接；本轮 r15-3、r08-2 讲的是配置弹窗的保存按钮，调用点不同，不算重复。 |

**方案**

- 问题类：存档页把会抛异常的 `GroupConfig` 写入（读失败拒写、写盘失败）直接放在主线程的界面回调里，其中自定义排序的写盘还在 RecyclerView 绑定路径上，一份配置坏了就会在起始页反复崩溃。
- 不变量：绑定和刷新分组卡片只计算显示顺序，不写盘、不抛异常。存档页由用户操作触发的分组配置写入（拖拽排序、排序方式、锁定）失败时不崩溃，提示保存失败；内存里的 `sortConfig`、`lockedList` 回到写入前，卡片顺序、排序勾选和锁图标与磁盘一致。成功路径的行为不变。
- 改动：`GroupsAdapter.GroupViewHolder.applySorting` 不再调用 `saveSortConfig`，把自定义顺序的计算（已存顺序去掉不在组内的包，末尾追加新包）抽成纯函数，绑定只用它排序。工作区里正在加的 `saveSortConfig` 已让拖拽写入改走当前实例的 `saveGroupData()`；在它里面接住失败：还原 `current` 写入前的 `sortConfig`（`update` 在写盘前已经改过），不再同步旧实例，并把失败返回给调用方。`saveSortOrderToConfig` 据此只提示一次、退出排序模式，按磁盘上的顺序重新提交列表。`GroupActionsController.showSortTypePopupMenu` 接住 `saveGroupData()` 的失败，还原 `current` 和旧实例的 `sortType`，不改长按绑定。`ArchiveItemPopupMenu` 的锁定按钮接住失败，提示已有的 `archive_lock_save_failed`，不换图标，也不回调 `onLockStateChanged`。`GroupConfig.addToLockedList` / `removeFromLockedList` 在 `writeGroupData()` 抛出时先撤销对 `lockedList` 的修改再抛出；也可以给 `GroupConfig` 加一个「改 `groupConfigData` 后写 `group.json`，失败即回滚」的入口，供这几处和 r15-3 的配置弹窗保存共用。排序保存失败的提示新增一条字符串，同步 `values`、`values-zh-rCN`、`values-en`。
- 不改：`GroupConfig.ensureWritable` 的拒写语义和 `ConfigFileStore.write` 的抛错语义（2026-10-24 r11-2 的决定），读失败时的默认值仍不落盘；排序经 `resolveGroup` 写当前实例、只写 `group.json` 的做法；`AppDataRepository` 里已在 try 内的写入；配置弹窗的保存（r15-3）；读失败后快照是否继续执行（r08-2）；自定义排序的显示规则。去掉绑定时的写盘后，唯一可见的差别是：移出后又加回的应用会回到已存顺序里的原位置，而不是追加到末尾。
- 验证：`GroupConfigTest` 新增：用 `ConfigFileStore.afterTempOpened` 注入写失败后，`addToLockedList` / `removeFromLockedList` 抛出，`isLocked` 的结果和四份文件字节都与调用前相同（沿用 `snapshotFiles` / `assertSnapshot`）；若加了带回滚的入口，读失败（`items.json` 为 `{`）和写失败各一例，断言 `groupConfigData` 回到调用前。抽出的排序纯函数加单测，覆盖已存顺序多包、缺包、为空三种情况。`LaunchUiSourceGuardTest` 加源码扫描：`applySorting` 体内不出现 `save(`、`saveGroupData(` 或 `saveSortConfig(`；`GroupsAdapter.kt`、`GroupActionsController.kt`、`popup/ArchiveItemPopupMenu.kt` 里的配置写入都在 try 或回滚入口内。真机：把一个自定义排序分组的 `items.json` 改成 `{`，往组里加一个应用后冷启动，存档页正常显示，该卡片顺序正确；拖拽、切换排序方式、锁定都提示保存失败且不崩溃，`group.json` 字节不变；改回 `items.json` 后三种操作都能正常保存。存储写满时再走一遍。

**落地**（agent:launch-core-fixer，2026-11-12）。`customSortOrder` 只计算显示顺序，`applySorting` 不再写盘。拖拽和排序菜单经 `updateGroupData` 写入；该入口改副本，写失败不替换内存，提示 `group_sort_save_failed`，拖拽失败退出排序模式并按内存里的顺序重新提交。锁定经 `updateGroupData`，失败提示 `archive_lock_save_failed`，不换图标、不回调。单测已写未跑。真机未做。AS-18 条文按任务未改 snapshot-safety.md。

## r14-2 点过「刷新」的分组卡片上，排序长按仍绑着旧 `SnapGroup`，拖拽排序用全量 `save()` 把旧实例里的快照项、排除和动作写回磁盘，配置弹窗刚保存的修改被静默回退

状态：不成立。

**观察**（作者：agent:r14-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:73-76`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:106-121`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:124-129`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:184-189`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:295-302`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:315-324`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:344-355`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:540-550`；对照 `app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:182-185`、`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:20`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfig.kt:113-132`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:206`
- 症状：在自定义排序的分组卡片上点「刷新」，再点「配置」改快照项、排除规则、压缩或保留设置并保存，然后长按排序按钮拖动组内应用。刚保存的配置在磁盘上被改回刷新前的值。本次会话内存里仍是新值，界面看不出异常；下次刷新这个分组或重启应用后，快照按旧配置执行，例如又漏掉刚勾上的数据项。如果中间还在分组设置里改过用户或成员模式且没有改名，`group.json` 也会被同样写回。
- 原因：`refreshGroup` 新建一个 `SnapGroup` 替换仓库里的实例（`AppDataRepository.kt:182-185`），每个实例懒加载自己的 `GroupConfig`（`SnapGroup.kt:20`）。卡片内容指纹不变时 DiffUtil 不重绑（`GroupsAdapter.kt:540-550`），而排序长按只在 `setupActions` 里绑定，闭包仍捕获旧实例（`GroupActionsController.kt:106-121`；排序菜单切到自定义时 `:184-189` 也捕获旧的 `group`）。项目审查 r05-2 的修复让配置弹窗经 `resolveGroup` 拿到新实例，只写三份快照选项（`GroupActionsController.kt:126`、`GroupConfigFragment.kt:206`）；这样新实例和磁盘是新的，旧实例反而成了过期的一方。长按后 `toggleSortMode` 把 `boundGroup` 换回旧实例（`GroupsAdapter.kt:300-302`），`saveSortOrderToConfig` 只比较分组 id，新旧实例 id 相同，于是对旧实例调全量 `save()`（`:354`），一次写入快照项、排除、动作和 `group.json` 四份文件（`GroupConfig.kt:113-117`）。r05-2 的方案只覆盖了配置弹窗和排序菜单两处入口，没有覆盖这里；这也不同于项目审查 r08-3（弹窗里未保存的改动被任意一次 `save()` 带上盘），这里写回的是过期实例里的旧值。
- 方向：排序写入只写 `group.json`（`saveGroupData()`），写入时用 `resolveGroup` 取当前实例，长按和排序菜单不再捕获绑定时的 `SnapGroup`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v14-verifier | 不成立 | 核对时磁盘上的代码已经不是这个行为。他人未提交的 `GroupsAdapter.kt` 改动让 `saveSortOrderToConfig`（`app/…/main/launch/GroupsAdapter.kt:344-356`）和 `applySorting`（`:465-467`）都改走新加的 `saveSortConfig`（`:361-366`）：先用 `snapshotViewModel.resolveGroup(group.id, group)` 取仓库里的当前实例，改它的 `sortConfig` 后只调 `saveGroupData()` 写 `group.json`，再把同样的排序同步到传入的旧实例内存。排序长按（`GroupActionsController.kt:106-121`）和排序菜单切到自定义时重绑的长按（`:184-189`）仍捕获绑定时的 `group`，`toggleSortMode` 也仍把 `boundGroup` 换回它（`GroupsAdapter.kt:300`），但旧实例现在只提供 id 并接收内存同步，不再写盘，弹窗刚写的三份快照选项和当前实例的 `group.json` 都不会被回退。改动前（`ec486b5`）作者描述的回退成立：`refreshGroup` 在 `AppDataRepository.kt:182-184` 换实例、`GroupsAdapter.kt:540-550` 指纹不变不重绑，`saveSortOrderToConfig` 对旧实例调全量 `save()`（`GroupConfig.kt:113-117`）。那正是 [r05-2](../2026-11-06-project/r05-config-group.md) 落地「未做」里登记的「`GroupsAdapter` 自定义排序仍从持有的实例写四份」，这次未提交改动就是在补它；若改动被撤回，以 r05-2 的未做项为准。与本轮 r15-1 共用写入点，但触发不同，不判重复。 |

**落地**（agent:launch-core-fixer，2026-11-12）：未改：核对判不成立。

## r14-3 未提交改动把 `fileSystem` 的解析挪到本路调用点、放在异常处理之外：看分组统计在主线程解析，Root 服务需要重连时直接崩溃；快照收尾和高级恢复在重连失败时崩溃，快照收尾还跳过解除挂起和释放包锁

状态：成立。

**观察**（作者：agent:r14-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:312-317`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:77-81`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:339-361`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:425-430`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemAdapter.kt:447-450`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemAdapter.kt:496-497`；对照 `provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/ProvidersImpl.kt:48-50`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:92-140`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:62`
- 症状：一是 Root 服务或文件服务在后台断开后，长按分组卡片的「刷新」查看统计，应用立即崩溃。二是快照在发布前失败或被取消，而 Root 服务这时 10 秒内重连不上（服务进程被杀后起不来、root 授权被收回），收尾抛异常使应用崩溃；被挂起的应用不会解除挂起，要等下次启动应用时由孤儿挂起兜底（`SnapshotApp.kt:62`）解除。三是同样的服务状态下，长按存档图标打开高级恢复会崩溃。改动前这三处都不会因为服务不可用而崩溃。
- 原因：项目审查 r03-1 正在把 `MetaInfoHelper` 改成经 `IFileSystem` 读写、由调用方传入 `fs`，本路调用点直接在原地写 `SnapshotApp.getInstance().fileSystem`。这个属性每次都走 `FileSystemProviderImpl.provide()`（`ProvidersImpl.kt:48-50`）：服务未连接时，在主线程由 `check` 直接抛 `IllegalStateException`（`FileSystemProviderImpl.kt:107`、`:127`），在后台线程等最多 10 秒后抛超时或 `IllegalStateException`。`showGroupStatistics` 在主线程的长按回调里解析（`GroupBatchArchiver.kt:312`，由 `GroupActionsController.kt:79` 调用），改动前这里是 try 包住的 `getTotalSize`。`SnapshotCreator` 的 `finally` 把解析从原来的 `runCatching { SnapshotApp.getInstance().fileSystem.delete(pending) }` 里挪了出来（`SnapshotCreator.kt:341`），抛出后跳过 `:345-360` 的 `releaseSuspensionThenEndOp` 和 `reloadArchives`，单次快照占的包级锁也不释放；异常经 `launchWithFinish`（`:425-430`）进入没有异常处理器的 `LauncherViewModel.viewModelScope`。`buildRestoreOptions` 在 `withContext(Dispatchers.IO)` 里解析（`ArchiveItemAdapter.kt:449-450`、`:496-497`），异常抛进 `lifecycleScope`。这和已落地的架构审查 r04-2、项目审查 r08-4 是同一类问题，但这几处是新加的调用点，`RootDepsOffMainThreadTest` 也不扫描这几个文件。
- 方向：三处都把 `fileSystem` 的解析放进各自已有的 try 或 `runCatching` 里，`showGroupStatistics` 改到 IO 线程算完再弹框。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v14-verifier | 成立 | 三处都按描述成立；这些改动在核对期间已随 `ec486b5` 提交，代码没有变。`app/…/main/launch/GroupBatchArchiver.kt:312` 在主线程的长按回调（`GroupActionsController.kt:77-81`）里解析 `fileSystem`，不在 try 内，服务需要重连时 `provider/…/filesystem/FileSystemProviderImpl.kt:107`、`:127` 对主线程直接 `check` 失败。基线 `97aec58` 的旧代码在 try 里调用走 `java.io.File` 的 `getTotalSize`，`AppStatusHelper.kt:62-71` 的 `isAppInstalled` 自带 catch，所以以前不会崩。`makearchive/SnapshotCreator.kt:341` 把解析从原来的 `runCatching` 里挪了出来；后台线程上 `provide()` 等待超时后抛 `TimeoutException`、`ExecutionException` 或 `IllegalStateException`，都不是取消异常，于是跳过 `:345-361` 的 `releaseSuspensionThenEndOp`（`endSnapshotPackageOp` 已挪进它的 `endOp`）和 `reloadArchives`。`launchWithFinish`（`:419-431`）只有 finally，异常落到 `GroupItemAdapter.kt:420`、`GroupBatchArchiver.kt:148` 传入的 `LauncherViewModel.viewModelScope`；全仓唯一的 `CoroutineExceptionHandler` 在 `AppDataRepository.kt:64`，不覆盖这里。`popup/ArchiveItemAdapter.kt:497` 在 `withContext(Dispatchers.IO)`（`:448-450`）里解析，`MetaInfoHelper.kt:44-52` 的 try 包不住参数求值，异常抛进 `lifecycleScope`。`RootDepsOffMainThreadTest` 只扫 `AppDataRepository.kt`、`SnapshotViewModel.kt`、`ArchiveManager.kt`、`TimelineBatchOperator.kt`。两处措辞修正，不改结论：后台等待由 `started.get(10 s)`、`waitFetch` 的 `BIND_TIMEOUT`（15 s）和文件服务的 `pending.get(10 s)` 叠加，可能超过 10 秒；统计和快照收尾的改动来自项目审查 r03-6 的落地（`storedSize`、共享 APK 回收），由调用方传 `fs` 来自 r03-1。[架构审查 r04-6](../2026-11-06-architecture/r04-app-state.md) 的方案提出把 `showGroupStatistics` 的安装状态过滤移到 IO，针对的是主线程 IPC，没有覆盖解析失败，不算已知。 |

**方案**

- 问题类：项目审查 r03-1、r03-6 的落地让三个调用点在原地解析 `SnapshotApp.getInstance().fileSystem`，解析放在异常处理之外，统计还在主线程；Root 或文件服务需要重连而没连上时应用崩溃，快照收尾还跳过解除挂起和释放包锁。
- 不变量：存档页、存档弹出菜单和快照编排不在主线程解析 `Providers`（AGENTS.md「`fileSystem` 和 `users` 在 IO 线程取得」）。解析失败只让依赖文件服务的那一步降级，不抛到界面作用域。`SnapshotCreator` 收尾里无论哪一步失败，`releaseSuspensionThenEndOp` 和 `reloadArchives` 都照常执行。
- 改动：`GroupBatchArchiver.showGroupStatistics` 改为在 `coroutineScope` 上启动，在 `withContext(Dispatchers.IO)` 的 try 内解析 `fileSystem` 并算完全部统计，安装数也一起算（即架构审查 r04-6 方案里的那一步）；解析或读取失败时提示已有的 `provider_check_service_connect_failed`，回主线程弹框前确认 `context` 仍可用。`SnapshotCreator.createSnapshot` 把 try 开头已解析的 `fs` 提到 try 外的变量，finally 复用它做 pending 删除和 `discardUnpublishedSharedApk`，不再重新解析；`FileSystemImpl` 每次调用按需重连，失败已被 `runCatching` 和 `discardUnpublishedSharedApk` 自带的 catch 接住。`ArchiveItemAdapter.buildRestoreOptions` 把解析放进 try，失败时按「没有共享 APK」处理，与 `readSharedApkDataItem` 读失败返回 null 的语义一致。`RootDepsOffMainThreadTest` 补扫这三个文件。
- 不改：`MetaInfoHelper` 由调用方传 `fs` 的接口（r03-1）；`FileSystemProviderImpl.provide()` 的主线程检查和等待超时；共享 APK 的暂存与回收规则（r03-6）；`releaseSuspensionThenEndOp` 先解冻后放锁的顺序；`ArchiveManager` 已有的 IO 切换。本轮 r15-4 的两个配置弹窗属于同类，修法可以照搬，但另行处理。
- 验证：`RootDepsOffMainThreadTest` 新增源码扫描：`GroupBatchArchiver.kt`、`popup/ArchiveItemAdapter.kt` 里的 `SnapshotApp.getInstance().fileSystem` 只出现在 `withContext(Dispatchers.IO)` 块内的 try 或 `runCatching` 里，`SnapshotCreator.kt` 的 finally 里不再出现 `SnapshotApp.getInstance().fileSystem`。把快照收尾抽成接收 `fs` 的可测函数，在 `PackageStatusAndRenameTest` 现有两例旁新增一例：`fs.delete` 抛错时 `release` 和 `endOp` 都执行，异常不外抛。真机：快照进行中杀掉 root 服务进程并在 root 管理器里撤销授权，快照报失败后应用不崩溃；再对同一应用发起快照，进度框报的是服务未连接的错误，而不是 `busyMessageRes()` 的占用提示（说明包锁已释放）。随后长按分组的刷新按钮看统计、长按存档图标打开高级恢复，都只提示失败、不崩溃。恢复授权后三处功能正常。

**落地**（agent:launch-core-fixer，2026-11-12）。分组统计在 Dispatchers.IO 的 try 里解析 fileSystem 并计算安装数；失败提示 provider_check_service_connect_failed，回主线程弹框前确认 context 仍可用。SnapshotCreator 把已解析 fs 留在 try 外，finishSnapshotAttempt 在 finally 复用它删除 pending 并丢弃未发布共享 APK，不再解析；fs.delete 抛错时仍 release 和 endOp。高级恢复解析失败按没有共享 APK。交给 ArchiveMaker 之前和批量确认框之前 reloadIfChanged 再 ConfigReadGate.rejectIfUnreadable，ConfigReadFailedException 失败提示且不继续、不卸载。RootDepsOffMainThreadTest 补扫这三个文件和两个配置弹窗。单测已写未跑。真机未做。AS-36 条文按任务未改。
