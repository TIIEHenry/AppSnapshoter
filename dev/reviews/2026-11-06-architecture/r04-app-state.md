# r04 应用层状态与生命周期

读了 `SnapshotApp`、`SnapshotViewModel`、`SingletonViewModelFactory`、`AppDataRepository`（含工作区未提交改动）、`AppsListComponent` / `AppsCatalogUi`、`SnapGroup` / `ArchivedApp` / `AppInfo` / `PackageOpGuard`、`ArchiveManager`，以及批量存档、批量恢复、时间线批量操作和单应用快照的调用链；对照了 2026-08 发现 5、6 与可测试性一节、加固计划 Phase E，和 2026-10-24 的 r13、r14、r16 落地记录。共 8 条。

## r04-1 批量与单应用写操作挂在界面作用域上，作用域取消后进程级批处理锁永远不释放

状态：收窄。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:81`，`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:70`、`:98-101`、`:170`、`:210-213`、`:305`、`:350-352`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:68`、`:100-103`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:38`、`:41`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:99`、`:302-321`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:159-187`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:306`、`:371`、`:391`、`:425`，`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotViewModel.kt:52-61`
- 现象：批量恢复、批量删除、批量导出、批量存档、单应用快照和存档删除都在界面提供的作用域里跑。时间线三种批量操作用 `TimelineFragment` 的 `viewLifecycleOwner.lifecycleScope`，`MainActivity` 只锁竖屏、没有声明 `configChanges`，深色模式、语言或字体变化都会销毁视图并取消这个作用域。分组批量存档、批量恢复和单应用快照用 `LauncherViewModel.viewModelScope`，`MainActivity` 结束而进程还在时同样会被取消。这些协程在开始时取得 `PackageOpGuard` 的全局批处理锁，释放写在 `finally { withContext(Dispatchers.Main) { endBatchOperation() } }` 里；协程已取消时 `withContext` 一进入就抛 `CancellationException`，`endBatchOperation()` 不执行。`SnapshotCreator` 的 `finally` 里 `onFinish` 也包在 `withContext(Dispatchers.Main)` 里，取消后 `GroupBatchArchiver` 收不到 `onFinish`，`finishBatch` 和 `endBatchOperation()` 一起丢掉。结果是 `PackageOpGuard.globalBatch` 在本进程剩余时间里一直为真，之后所有单应用快照、恢复、移动、实例对账和外部实例请求都被当成「批处理进行中」拒绝；同时正在进行的 `ArchiveRestorer.restoreArchiveSuspend` 在中途被取消，目标应用留下部分恢复的数据。问题的根源是写操作和进程级锁的生命周期归界面所有，而锁本身是进程级的。
- 复发机制：每个写路径都由界面类自己选作用域、自己在 `finally` 里切主线程释放锁，没有一个进程级的「写操作执行器」统一持有作用域和锁的释放。2026-10-24 的 r10-2 只把实例表恢复改到独立作用域，同类路径没有一起收口，新加的批量入口仍会照抄现有写法。
- 关联：新问题。同类问题在 2026-10-24 r10-2（实例表恢复挂在 `lifecycleScope`）修过一处。

推测：`LauncherViewModel` 是 `activityViewModels()`，配置变更时不会被清除，所以分组页这一侧主要在 Activity 真正结束（如开启「不保留活动」或从任务栈移除）时触发；时间线一侧在配置变更时就会触发。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 收窄 | `withContext` 进入时先执行 `newContext.ensureActive()`（kotlinx-coroutines-core 1.9.0 源码），释放处没有 `NonCancellable`（全仓库只有 `InstanceSheet.kt:496`、`InstanceStore.kt:111` 用到），`AndroidManifest.xml:52-56` 的 `MainActivity` 未声明 `configChanges`，`endBatchOperation` 只在 `TimelineBatchOperator.kt:100`、`:212`、`:352`、`GroupBatchRestorer.kt:102`、`GroupBatchArchiver.kt:187` 调用，`PackageOpGuard.kt:24-26` 也没有超时或其他复位入口，所以五条批量路径在作用域取消后确实永久占住全局锁；分组批量存档还会连带泄漏 `GroupBatchArchiver.kt:132` 占住的包目录（只在 `:159` 的 `onFinish` 里释放），若取消落在两项之间，`SnapshotCreator.kt:99` 在已取消的作用域上 launch，协程体根本不执行。不成立的部分：单应用快照不拿全局锁，它的包级锁在 `SnapshotCreator.kt:306` 先于任何挂起点同步释放，单条删除经 `ArchiveManager.kt:185-192` 也在 finally 里同步释放，单应用路径只丢界面回调；「中途取消留下部分恢复」来自 `ArchiveRestorer.kt:78` 按数据项设置的取消点，与用户强制取消的结果相同，属于 r05-7 的取消语义问题。与 r05-1（有的写路径根本不拿包级锁）互指，级别维持 P1。 |

**方案**

- 止血（可独立交付）：五处批量收尾把锁释放从 `withContext(Dispatchers.Main)` 里提出来，在 finally 开头同步调用 `packageOpGuard.endGlobalBatch()`，再用 `withContext(NonCancellable + Dispatchers.Main)` 更新 `isBatchRunning`、对话框和 `loadGroups()`，写法照 `InstanceSheet.kt:496`；`SnapshotCreator.kt:319-321` 投递 `onFinish` 也改成 `NonCancellable`。
- 分组批量存档：`GroupBatchArchiver.createSnapshotsSequentially` 发起下一项前检查 `coroutineScope.isActive`，不活跃时直接走 `finishBatch`；更稳的做法是把回调递归改成一个协程里的顺序循环，用一个 try/finally 同时管住全局锁和逐项包目录锁。
- 收口：把批量写操作的作用域从 `viewLifecycleOwner.lifecycleScope` 和 `LauncherViewModel.viewModelScope` 移到进程级（沿用 `AppDataRepository` 的 `SupervisorJob` 作用域，或新建一个写操作执行器），界面只观察进度；不得改用 `SnapshotViewModel` 的 `viewModelScope`。这个执行器同时负责 r05-1 的包级占用拿放。
- 不变量与验收：`tryBeginGlobalBatch` 成功后，无论正常结束、异常还是取消，`endGlobalBatch` 恰好执行一次。把收尾抽成可测函数后，用 `kotlinx-coroutines-test` 启动并取消作用域，断言 `isGlobalBatchRunning()` 为 false；手测在时间线批量恢复中切换深色模式，结束后单应用快照不再提示批处理进行中。
- 与计划的关系：[加固计划 Phase A](../../plans/2026-08-arch-hardening.md) 的 `TaskSession` 只统一取消标志，不管锁的生命周期；本条先独立交付，Phase A 落地时再把锁释放挂到 `TaskSession` 的终态上。

**落地**（agent:main，2026-11-06）：新增 `main/launch/batch/GlobalBatchRunner.kt`：时间线三种批处理与分组批量恢复的收尾在第一个挂起点之前同步释放全局锁，界面更新放进 `withContext(NonCancellable + Main)`；`SnapshotViewModel.endBatchOperation()` 可在任意线程调用。分组批量存档在 `finishBatch` 首行释放全局锁，`SnapshotCreator` 保证 `onFinish`（释放逐项包级锁）在作用域取消时也恰好执行一次。未把批处理迁到进程级作用域：进度对话框与取消按钮持有 Activity，迁移需要进度状态外置，改动面大；配置变更仍会中断时间线批处理，但锁必然释放。`GlobalBatchReleaseTest` 覆盖。需求 AS-05。

## r04-2 `SnapshotViewModel` 在调用线程（多为主线程）取 `fileSystem`，Root 服务需要重连时主线程直接抛异常

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotViewModel.kt:70-82`、`:114-122`、`:234-244`，对照 `:84-112`；`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:106`、`:126`、`:136-140`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:365`、`:451`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:186`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/LauncherFragment.kt:227`、`:234-236`
- 现象：`appDeps()` 在调用方线程上立即读 `SnapshotApp.fileSystem`，也就是 `FileSystemProviderImpl.provide()`。`provide()` 在 Root 服务或 libsu-nio 文件服务需要重连时，用 `check(Looper.myLooper() != Looper.getMainLooper())` 明确拒绝主线程。`loadData`、`loadGroups`、`addGroup`、`deleteGroup` 等十几个方法都走 `appDeps()`，调用方大多是点击回调或对话框回调（锁定切换、快照完成、批量收尾、排序保存），一旦服务在后台被杀，下一次点击就在主线程抛 `IllegalStateException` 导致崩溃。与此同时 `refreshGroup`、`loadApps`、`uninstallApp` 已改成传 lambda、在 IO 线程里再取依赖，`LauncherFragment.onResume` 还特意把 `loadGroups()` 丢到 IO 线程调用来绕开这个问题。同一个门面里有两套依赖获取方式，AGENTS.md「`fileSystem` 和 `users` 在 IO 线程取得」这条规则只在一部分方法上成立。
- 复发机制：门面方法签名接收的是已经解析好的 `IFileSystem` 实例，新方法照现有多数写法抄 `appDeps()` 就会再把 Provider 解析放回主线程；规则没有落在类型或门面结构里。
- 关联：新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `SnapshotViewModel.kt:70-72` 的 `appDeps()` 在调用线程读 `fileSystem`，经 `ProvidersImpl.kt:48-50` 进入 `FileSystemProviderImpl.kt:136-140`，服务需要重连时 `:107` 与 `:127` 的 `check` 在主线程抛 `IllegalStateException`；`GroupItemAdapter.kt:365`、`:451`、`GroupBatchArchiver.kt:186`、`LauncherFragment.kt:227`、`MainActivity.kt:496` 都在主线程调用走 `appDeps()` 的门面方法，调用点没有捕获。兜底只有 `LauncherFragment.kt:234-236` 切 IO 和 `MainActivity.kt:270-276` 先在 IO 预热 `fileSystem` 两处，而 `refreshGroup`、`loadApps`、`uninstallApp`（`SnapshotViewModel.kt:84-112`）已改为传 lambda，作者说的两套写法属实。与 r02-6 的绑定线程约定相关，但本条在 app 门面侧，不算重复。 |

**方案**

- 把 `appDeps()` 改成只返回 provider 的 lambda，`AppDataRepository` 里 `loadData`、`scheduleLoadGroups`、`addGroup` 等方法的 `fileSystem: IFileSystem` 参数改为 `() -> IFileSystem`，在 `scope.launch` 的 try 内求值，与 `refreshGroup`（`AppDataRepository.kt:173-196`）一致；求值失败走各方法已有的 catch 和 `onComplete` 失败回调。
- 不变量：`SnapshotViewModel` 的公有方法在主线程调用时不解析任何 `Providers`；用一个源码扫描单测守住（`SnapshotViewModel.kt` 不出现对 `fileSystem` 的立即求值）。
- 修完后 `LauncherFragment.onResume` 的 IO 包装和 `MainActivity.ensureAppsCatalogLoaded` 的预热可以保留，也可以删去。
- 与计划的关系：[加固计划 Phase D](../../plans/2026-08-arch-hardening.md) 的重连（D7）让重连能成功，但不改变重连落在主线程时 `check` 直接失败，两者互补；本条可独立交付。验收：手测杀掉 root 服务进程后在存档页切换锁定、保存分组排序，不崩溃且列表刷新。

**落地**（agent:mainthread-fixer，2026-11-07）：新增 `repository/RootDeps.kt`，只持有 `context` 和取 `fileSystem` / `appManager` 的函数，`resolve()` 才解析 Providers。`AppDataRepository` 的非挂起公开入口（`loadData`、`scheduleLoadGroups`、`refreshGroup`、`scheduleLoadApps`、`uninstallInstalledApp`、`addGroup`、`addGroupSet`、`refreshGroupSet`、`deleteGroupSet`、`saveArchiveRootsOrder`、`saveGroupSetOrder`、`updateGroupPath`、`updateGroupSetPath`、`upgradeEmptyGroupToSet`、`addAppsToGroup`、`setMembershipMode`、`moveAppBetweenGroups`、`deleteGroup`）的 `context` / `fileSystem` / `appManager` 三个参数统一换成 `deps: RootDeps`，在 `scope.launch` 的 try 内第一行 `resolve()`，解析失败走各方法已有的 catch 和失败回调；方法体仍用原来的局部名，没有改写。`moveAppBetweenGroups` 外加一层 try，失败回 `MoveAppResult.Error`；`uninstallInstalledApp` 解析失败回 `Failed`，不再在 `isAppsLoading` 置真之后抛出（r04-3 指出的卡住路径少一条，置真/置假成对的结构问题仍归 r04-3）。`SnapshotViewModel.appDeps()` 删除，改为 `rootDeps()` 只构造 `RootDeps`。`LauncherFragment.onResume` 去掉 `lifecycleScope.launch(Dispatchers.IO)` 包装；`MainActivity.ensureAppsCatalogLoaded` 的 IO 预热保留（它还负责失败时 `bindRootService()`）。`suspend fun loadGroups(context, fs, am)` 与 `loadApps` 仍收已解析实例，唯一的外部调用方 `InstanceGateway.cards` 已在 `Dispatchers.IO` 里调用。规则落在类型上：仓库公开非挂起入口拿不到 `IFileSystem`。`RootDepsOffMainThreadTest` 守住三条：`AppDataRepository` 非挂起公开 `fun` 的参数不含 `IFileSystem` / `IAppManager` / `Context`；收 `RootDeps` 的入口都在 `scope.launch {` 之后才 `deps.resolve()`；`SnapshotViewModel.kt` 里 `.fileSystem` / `.appManager` 只出现在 `{ SnapshotApp.getInstance().xxx }` 形式的 lambda 中。AGENTS.md 那句「`fileSystem` 和 `users` 在 IO 线程取得」补了 `RootDeps` 的写法，`docs/systems/snapshot/add-group-refresh.md` §4.2 示例同步。未做：真机验收（杀 root 服务进程后切换锁定、保存排序）。需求未补：主线程不解析 Provider 是实现约束，不立需求条目，规则只写在 `AGENTS.md` 已有的那句里（agent:spec-writer，2026-11-07）。

## r04-3 `isAppsLoading` 由五处入口各自写真写假，前置步骤失败时加载态卡在 true

状态：收窄。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:99-120`、`:198-211`、`:213-234`、`:400`、`:450-455`；`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:154-177`
- 现象：`isAppsLoading` 是一个布尔 LiveData，`loadData`、`scheduleLoadApps`、`uninstallInstalledApp` 在进入 `loadApps` 之前各自 `postValue(true)`，`loadApps` 自己又在开头写 true、在 `finally` 写 false。真值和假值不在同一处成对出现。`uninstallInstalledApp` 在第 227 行置 true 后，第 228 行先求值 `fileSystem()` 再进入 `loadApps`；`provide()` 抛错时异常直接交给作用域的异常处理器，`isAppsLoading` 永远停在 true，`AppsListComponent` 的重试条件 `!isAppsLoading` 不再成立，应用页一直转圈，`onComplete` 也不回调。并发时也不一致：`scheduleLoadApps` 先写 true 再去等 `loadAppsMutex`，前一次 `loadApps` 的 `finally` 会把它覆盖成 false，界面在第二次拉取排队期间看到「未在加载」，重试循环可能再排一次。工作区未提交改动给 `loadData` 加了 `appsLoadFinished` 标志来补「提前失败时清加载态」，说明这个状态机已经第二次在调用点打补丁（第一次是 2026-10-24 r13-4）。
- 复发机制：加载态没有唯一所有者，也不是计数或作业句柄，每个新入口都要记得在所有失败路径上手写复位；漏一处就卡死，现有补丁也是逐个入口补。
- 关联：新问题。相关的前一次修复是 2026-10-24 r13-4。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 收窄 | 工作区改动后 `loadData`（`AppDataRepository.kt:99-120`）和 `scheduleLoadApps`（`:202-210`）在前置失败时都会复位，仍会卡住的只剩 `uninstallInstalledApp`：`:227` 置 true 后 `:228` 先求值 `fileSystem()`，抛错时没有 finally，只被 `:63-67` 的异常处理器记日志，这部分成立。不成立的部分：卸载入口只出现在已加载的应用列表里（`AppsFragment.kt:66-67`），此时 `AppsListComponent.kt:162` 已因目录加载完成退出重试循环，后果是 `AppsCatalogUi.kt:15` 的进度条一直显示，而不是重试条件失效，丢掉的 `Success` 回调本身也是空操作（`AppsFragment.kt:70`）。并发覆盖确实存在（`:203` 的 true 会被前一次 `loadApps` 在 `:454` 的 false 覆盖），但重试循环只在目录未加载时运行，最多多排一次拉取，并受 `MAX_VISIBLE_ATTEMPTS` 限制。 |

**方案**

- 最小修：删掉 `uninstallInstalledApp`（`AppDataRepository.kt:227`）和 `scheduleLoadApps`（`:203`）里预置的 `postValue(true)`，加载态只由 `loadApps` 在 `:400` 与 `:454` 成对写；`loadData` 需要在分组阶段也显示加载，保留现有的 `appsLoadFinished` 复位。
- 结构：把加载态改成计数（进入加一、finally 减一，`isAppsLoading` 取计数大于零），所有入口经同一个包装函数进出，不再由调用点手写复位。
- 验收：抽出的计数器做纯单测；JVM 测试注入抛错的 `fileSystem` lambda，断言 `isAppsLoading` 最终为 false（需要 r04-8 提出的注入点）。
- 与计划的关系：加固计划没有覆盖，属新增；与 2026-10-24 r13-4 是同一状态机。

**落地**（agent:app-state-fixer，2026-11-07）：按「结构」方案做成计数。新增 `repository/LoadingCounter.kt`：进入加一、离开减一，只在 0 与 1 之间跨越时发布，发布在锁内、顺序与计数一致；`track { }` 用 try/finally 包住入口。`AppDataRepository` 里 `isAppsLoading` 只剩一个写者 `LoadingCounter { isAppsLoading.postValue(it) }`：`loadData`（分组阶段也计入）、`scheduleLoadApps`（解析依赖前就计入，排队等 `loadAppsMutex` 期间保持为真）、`loadApps`（包住 `loadAppsMutex`）各用一次 `track`；`uninstallInstalledApp` 的预置 `postValue(true)` 和 `loadData` 的 `appsLoadFinished` 补丁删除。前置失败、取消和并发覆盖三种情形都由计数收尾。`SnapshotViewModel` 对外的 `isAppsLoading` / `isAppsCatalogLoaded` 改为只读 `LiveData`，界面写不进去。`LoadingCounterTest` 覆盖前置抛错、嵌套、排队期间不提前变假、取消、未进入就离开，并源码扫描 `AppDataRepository` 只有这一个写点。需求 AS-32。未做：仓库没有可注入的构造（r04-8 第二步），没有用抛错的 `RootDeps` 跑真实入口；真机上卸载后进度条按时消失未验证。

## r04-4 未提交改动给 `loadGroups` 加了 1 秒时间窗去重，写操作后的刷新会被静默丢掉

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:236-251`；调用方 `app/src/main/java/tiiehenry/android/app/snapshot/main/launch/LauncherFragment.kt:227`、`:234-236`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:365`、`:405`、`:451`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:186`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:103`，`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:101`、`:213`
- 现象：工作区里 `loadGroups` 新增了判断：上次加载距今不足 1 秒且已有分组时，直接返回 `loadedGroups`，不调用 `reloadGroupsLocked`，也就不 `postValue` 分组列表、不重投影存档列表。注释说目的是合并启动时 `loadData` 与 `scheduleLoadGroups` 的两次加载，但 `loadGroups` 也是所有写操作之后的刷新入口：锁定切换、单应用快照完成、删除应用、批量存档、批量恢复、时间线批量删除和恢复、分组排序保存都在写完磁盘后调用它。`LauncherFragment.onResume` 每次回到前台都会触发一次 `loadGroups`，之后 1 秒内完成的任何写操作，其刷新请求都会拿到写之前的缓存，界面停在旧状态，直到下一次触发。另外，直接调 `reloadGroupsLocked` 的变更路径（`addGroup`、`deleteGroup` 等）不更新 `lastGroupsLoadTime`，「1 秒内加载过」的含义在不同路径上并不一致。
- 复发机制：用时间窗来区分「重复请求」和「状态已变化后的新请求」，任何时间更短的写入都会落进窗口；这类去重放在共享入口上，新调用方无从得知自己的刷新可能被吞掉。
- 关联：新问题（来自工作区未提交改动）。

推测：启动时的重复加载更适合在启动编排一侧去掉其中一个触发点，或合并正在进行的同一请求，而不是按时间丢弃。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `AppDataRepository.kt:238-251` 的 `loadGroups` 没有 force 参数，`SnapshotViewModel.kt:79-82` 经 `scheduleLoadGroups`（`AppDataRepository.kt:122-133`）进入它，作者列的写后刷新调用方（`GroupItemAdapter.kt:365`、`:405`、`:451`、`GroupBatchArchiver.kt:186`、`GroupBatchRestorer.kt:103`、`TimelineBatchOperator.kt:101`、`:213`、`LauncherFragment.kt:227`）都没有绕过手段，只有 `refreshGroup`（`:173-196`）和直接调 `reloadGroupsLocked` 的写方法不受窗口影响，而它们都不更新 `lastGroupsLoadTime`。比作者描述更容易触发的情形是：时间戳在 `:248` 于重载结束后才写，若写操作完成时正有一轮重载在跑，刷新请求在 `loadGroupsMutex` 上排队，拿到锁时恰在窗口内，会直接返回那轮在写入前就读过盘的结果。建议级别改为 P2：后果是缺一次 `groupList` 发射，界面（时间线经 `TimelineViewModel.kt:62` 只在发射时重算）停在旧状态直到下一次刷新，不损坏数据，且单应用快照和删档已各自 `reloadArchives` 并本地 `refresh`。 |

**方案**

- 首选：撤掉时间窗，把启动去重放回启动编排，只保留 `MainActivity` 的 `loadData` 与 `LauncherFragment.onResume` 中的一个触发点，`loadGroups` 恢复为每次都重载。
- 若要保留合并：改为按请求代号合并，请求进入时记下代号，只有开始时间晚于本请求的那轮重载完成后才复用其结果，不能复用开始于本请求之前的重载。
- 不变量：写操作完成后发起的刷新，一定会触发一次在写入之后读盘的重载并发射 `groupList`。验收：JVM 测试构造「重载进行中、写入、请求刷新」的顺序，断言刷新触发了新一轮 `reloadGroupsLocked`。
- 与计划的关系：加固计划没有覆盖；这是未提交改动，最好在提交前修掉，不让它进入历史。

**落地**（agent:workspace-fixer，2026-11-06）：按第二种方案改为按请求代号合并，撤掉时间窗。新增 `repository/ReloadGenerations.kt`：请求进入时、等 `loadGroupsMutex` 之前取代号，拿到锁后只有开始于本请求之后的那轮重载已成功结束才复用其结果；`reloadGroupsLocked` 在读盘前取新代号、成功结束后登记，写操作直接调它的路径也算数，失败的重载不回答任何请求。启动时 `loadData` 与 `LauncherFragment.onResume` 的两次请求，只有在第一轮重载开始前都已进入才合并，否则各重载一次，与加时间窗之前相同。`ReloadGenerationsTest` 覆盖「重载进行中、写入、请求刷新」必须再重载，以及等锁的请求共享一轮、失败重载不被复用、顺序请求各自重载。

## r04-5 `SnapGroup.apps` 与 `ArchivedApp.archives` 被后台原地重写，多处读者不加锁直接遍历

状态：已知。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:71`、`:89-174`；`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:265-270`，对照 `:183-189`；`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:21`、`:26`、`:122`；不加锁的读者：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:34`、`:301-305`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorePlanner.kt:34`、`:56`、`:76`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestoreDialog.kt:21`，`app/src/main/java/tiiehenry/android/app/snapshot/repository/ArchiveSearchFilter.kt:103`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:255`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:402`，`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceSheet.kt:521`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:118`，`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:170-172`
- 现象：`apps` 仍是公开的 `MutableList`，`loadApps` 在 `synchronized(apps)` 里 `clear()` 后 `addAll()`，并把这个活列表本身返回。`refreshGroup` 已改成扫描一个新建的 `SnapGroup` 再整体替换，但 `reloadGroupsLocked` 仍复用已发布给界面的旧实例并原地重载，所以每次 `loadGroups` 和每个写操作后的重载都会改动界面正在持有的列表。约一半读者用 `synchronized(group.apps)` 复制快照，另一半直接遍历；其中 `GroupBatchRestorePlanner.resolveTaskAt` 在批量恢复的 IO 协程里遍历，`GroupBatchArchiver` 在主线程遍历并逐个发 IPC，这两处与后台重载并发时会抛 `ConcurrentModificationException` 或读到半旧列表。`ArchivedApp.archives` 同理：写入有锁，`getSortedArchives` 和批量存档统计不加锁，`archivesComplete` 也不是 `@Volatile`。`ArchiveListItem.kt:38` 的注释已经在提醒「原地改 `apps` 后禁止再读 live `group.apps`」，说明这是靠每个读者自觉维持的约定。
- 复发机制：集合类型允许任何人直接读写，锁纪律只能靠调用点自觉；同一仓库里「替换新实例」和「原地重载」两种做法并存，新读者无法从类型上判断哪种成立。
- 关联：对应 2026-08 发现 6；加固计划 Phase E 第 2、3 项（`apps` 改不可变快照、`ArchivedApp.archives` 快照化）仍未勾选。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 已知 | `SnapGroup.kt:71` 公开 `MutableList`，`:92-173` 在锁内 `clear()` 后 `addAll()` 并返回活列表，`AppDataRepository.kt:265-270` 原地重载已发布的旧实例而 `:183-189` 换新实例，`GroupBatchArchiver.kt:34`、`:301-305`、`GroupBatchRestorePlanner.kt:34`、`:56`、`:76` 等无锁遍历属实，这正是 2026-08 发现 6，已由 [加固计划 Phase E](../../plans/2026-08-arch-hardening.md) 的「`apps` 集合改返回不可变快照」和「`ArchivedApp.archives` 同样快照化」两项覆盖。读者列表里 `ArchiveSearchFilter.kt:103` 不成立，它遍历的是 `LauncherViewModel.kt:208-216` 在锁内复制出的 `SearchableGroup` 快照。另外 `ArchivedApp.kt:47-52` 重载时先在锁内清空再逐项加回，加锁的读者也可能读到半空表，同属快照化要解决的范围。 |

**方案**

- 按 [加固计划 Phase E](../../plans/2026-08-arch-hardening.md) 第 2、3 项执行，现行位置是 `SnapGroup.kt:71`、`:171-173`、`AppDataRepository.kt:265-270`、`ArchivedApp.kt:21`、`:47-52`；可以先让 `reloadGroupsLocked` 像 `refreshGroup` 一样扫描新实例后整体替换，不改读者就能消除对已发布列表的原地重写。

**落地**（agent:app-state-fixer，2026-11-07）：按 Phase E 第 2、3 项的快照部分做，不加锁。`SnapGroup.apps` 改为 `List<ArchivedApp>`，背后是 `@Volatile` 引用，指向 `Collections.unmodifiableList` 包住的副本；`loadApps` 在私有写锁里扫完一轮后整体替换引用，返回值也是这份快照；删除成员的本地更新改走 `SnapGroup.removeApp`（`GroupItemAdapter.applyDeleteAppResult` 改收分组）。`ArchivedApp.archives` 同样改为只读 `Map`：`loadArchives` 在私有锁里对工作副本增删（非重载时从当前快照复制，保留原来「已完成的不重读、未列出的不删」的语义），读完一轮才发布，读者不再看到重载中途的半空表；`archivesComplete` 加 `@Volatile`，`latestArchive` 直接读快照。读者侧去掉全部 `synchronized(group.apps)` / `synchronized(app.archives)`（`GroupMembershipResolver`、`TimelineRepository`、`LauncherViewModel`、`GroupBatchRestorePlanner`、`GroupsAdapter`、`ArchiveListItem`、`GroupActionsController`、`AppsViewModel`、`InstanceGateway`、`AppDataRepository` 两处），`GroupBatchArchiver` 的确认框和统计改为先取一次局部快照再多次读。测试缝 `replaceApps` / `replaceArchives` 为 `internal`，原来直接 `add` / `[]=` 的 6 个测试改用它们。`SnapshotPublicationTest`：持有的旧快照在重载后不变、快照拒绝修改、`removeApp` 不动旧列表，以及一个写线程交替重载分组和单个应用存档 300 轮、两个读线程无锁遍历，断言没有异常且每次读到的成员数和档数都是完整的一轮。`SnapshotViewModelFacadeTest` 源码扫描禁止再对这两个集合加锁。`reloadGroupsLocked` 仍复用旧 `SnapGroup` 实例（DiffUtil 靠投影快照比较，见 `ArchiveListItem` 注释），扫描迁出 `SnapGroup` 未做；加固计划 Phase E 第 3 项已勾选，第 2 项注明只完成快照部分。

## r04-6 `AppInfo` 携带服务引用并在惰性属性里发 IPC，IPC 落在哪个线程由第一个读者决定

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/app/AppInfo.kt:12`、`:20-27`、`:32-43`、`:46-72`、`:116-128`；`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:83-90`、`:142-149`；`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:430-437`；`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:67-72`；主线程读者：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:34`、`:127`、`:220-221`、`:262-263`、`:302`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:344`
- 现象：`AppInfo` 仍是以 `fs: IFileSystem`、`appManager: IAppManager` 为构造参数的 data class，相等性包含服务代理；`AppInfo.from` 直接从 `SnapshotApp` 单例取服务，`AppInfo.kt:12` 还引用 `provider.utils.drawableToBitmap`。更具体的生命周期后果是 `icon`、`label`、`isSystemApp`、`isXposedModule` 都是 `by lazy`，第一次读取时经 `appManager` 向 Root 服务发 Binder 调用或读文件，这次 IPC 发生在哪个线程完全取决于谁先读。应用页在 `Dispatchers.Default` 排序时先读到 `label`，而分组页批量存档的确认、进度标签、成功和失败列表的 `getView` 都在主线程第一次读 `label` / `icon`；`AppStatusHelper.isAppInstalled` 通过 `item.appInfo.appManager` 在主线程对组内每个应用逐个发 IPC。`ArchivedApp.isRunning` 同样经 `appInfo.appManager` 发调用。域对象把 IPC 藏在属性访问后面，界面层无从判断哪一次读取会跨进程。
- 复发机制：只要域对象持有服务引用，新增的派生属性很自然地写成 `by lazy { appManager.xxx }`，新的界面读者也不会意识到它在主线程发 IPC。
- 关联：对应 2026-08 发现 5；加固计划 Phase E 第 1 项（`AppInfo` 去 `fs` / `appManager`）未勾选。`provider.utils` 引用属于 r01 模块边界的范围，这里只作为同一对象的佐证。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `AppInfo.kt:20-27` 的构造参数含 `fs` 与 `appManager`，`:47-72`、`:116-128` 的 `icon`、`label`、`isSystemApp`、`isXposedModule` 都是 `by lazy` 并经 `appManager` 发 IPC，`GroupBatchArchiver.kt:34`、`:127`、`:220-221`、`:262-263`、`:302` 和 `GroupItemAdapter.kt:344` 在主线程首次读取或经 `AppStatusHelper.kt:67-72` 逐个发调用，均属实。去服务引用已在 [加固计划 Phase E](../../plans/2026-08-arch-hardening.md) 的「`AppInfo` 去 `fs`/`appManager`」和 Phase C 的「`AppInfo` 去 `provider.utils` import」里，但计划没有约束改成 helper 注入后这些查询落在哪个线程，`GroupBatchArchiver.kt:34` 这种主线程逐个 `isInstalled` 的循环在计划落地后仍会存在，这部分是新增。与 r01-4（`AppInfo` 一名两义）互指。 |

**方案**

- 已在计划：按 Phase E 第 1 项去掉 `AppInfo` 的服务引用、按 Phase C 去掉 `provider.utils` import，lazy IPC 随之消失。
- 新增的小步（可先于 Phase E）：在 `AppDataRepository.loadApps` 和 `SnapGroup.loadApps` 的 IO 扫描里预取 `label`、`icon`、`isSystemApp`，让发布给界面的对象读属性不再跨进程。
- 新增：`GroupBatchArchiver.archiveAllApps` 与 `showGroupStatistics` 的安装状态过滤改在 IO 协程里算好再弹框；`GroupItemAdapter.kt:344` 的预检可以移进快照协程，`AppStatusHelper.preparePackageForSnapshot` 本身已会再查安装状态。
- 验收：调试构建在 `AppManagerImpl` 的调用入口加主线程断言（或开 StrictMode 自定义检查），跑一遍批量存档和应用页，主线程不出现 Binder 调用。

**落地**（agent:appinfo-fixer，2026-11-07）：按「新增的小步」做，先把界面的主线程 IPC 清掉；`AppInfo` 去掉 `fs` / `appManager`（Phase E 第 1 项）未做。新增不可变的 `group/AppRuntimeState`（安装状态、已安装版本、是否运行），`ArchivedApp.runtime` 是 `@Volatile` 的已发布值，初值 `UNRESOLVED` 按「状态未知」显示（AS-34.1）；`ArchivedApp.refreshRuntime()` 经 `AppStatusHelper.resolveRuntime` 在调用线程查 Root 并发布，同时 `AppInfo.refreshLabel(state)` 刷新系统名称。原来在属性读取里发 IPC 的 `ArchivedApp.isRunning`、`AppInfo.icon`（lazy）删除，`AppInfo.label` 改成只读已发布的名称（`resolvedLabel ?: archiveLabel ?: packageName`），`AppInfo.isSystemApp` 改成构造方设好的值；`AppStatusHelper.getPackageStatus` / `isAppInstalled` / `isAppRunning` / `installState(item)` 删除，角标改由纯函数 `packageStatusOf(item)` 从 `runtime` 和最新存档算。谁来查：`SnapGroup.loadApps` 的 IO 扫描里每个成员 `refreshRuntime()`（原来 `archiveAppsFingerprint` 投影时每次都发的 IPC 随之消失，搜索时主线程 `rebuildDisplayed` 也不再发）；已安装目录在 `AppDataRepository.loadApps` 的 IO 扫描里随包信息一起取名称和系统标记（`CatalogPackage.label` / `systemApp`）。界面：`captureAppCellSnapshot` 只读已发布值；`GroupItemAdapter.ViewHolder.bind` 改收 `GroupAppRow`，角标、运行标记、名称都取提交时的 `AppCellSnapshot`；单击、未知角标重查、长按菜单「快照」前的预检都在 `withContext(Dispatchers.IO)` 里 `refreshRuntime()`；恢复结束后的 `updateCurrent(item)` 改为 `refreshStatuses(listOf(item))`（IO 重查再 `resubmit()`），也不再写可能已被复用的 ViewHolder；长按菜单先按已发布状态启用按钮，弹出后在 IO 重查一次再更新；分组批量恢复对话框只读 `runtime`，`GroupActionsController` 弹框前在 IO `refreshRuntimes`；`GroupBatchArchiver.archiveAllApps` 与 `showGroupStatistics` 改成先在 IO 重查（统计连 `fileSystem` 和共享 APK 描述文件一起移到 IO）再弹框；批量存档、批量恢复、时间线批量操作结果列表的图标改用 Glide 加载 `AppInfo`（`AppInfoDataFetcher` 在 Glide 后台线程取图）。格子指纹加上名称，Root 重连后名称改回系统名称时外层卡片也会重新 bind。需求 AS-34.4；测试 `AppRuntimeStateTest`（未解析即未知、读已发布状态零 IPC、查询失败保留存档名称、重连后取回系统名称、确认未安装不再查运行状态）、`UiRootQueriesSourceTest`（`main/`、`ui/` 不出现 `.isInstalled(`、`.isPackageRunning(`、`.loadLabel(`、`.loadIcon(`、`.refreshLabel(`、`appInfo.appManager`、`AppStatusHelper.installState(`；`refreshRuntime(s)` 只写在含 `withContext(Dispatchers.IO)` 的行；`ArchivedApp` 不再有 `val isRunning`、`AppInfo` 不再有 `val icon`）。行为差异：运行标记来自上次加载或重查，不再在每次投影时现查，应用在后台启动或退出后要等下一次分组加载或点刷新才更新；批量存档、批量恢复、分组统计点击后多一次后台查询才弹框。未做：`AppInfo` 去服务引用与 `provider.utils` import（Phase E 第 1 项、Phase C），`isXposedModule` 仍是 lazy（只在 `AppsViewModel` 的后台过滤里读）；应用页、实例页、设置页其它主线程 Root 调用没有逐一排查，源码扫描只覆盖上面列的调用名；调试构建主线程 Binder 断言未加。真机待验：分组加载后格子角标与名称正确；`kill` 掉 `:root:0` 后回到存档页显示未知角标、单击提示无法确认、重连后自动恢复；长按菜单在已安装应用上按钮可用；批量存档确认框的已安装数、分组统计、批量恢复范围统计与实际一致；恢复一个未安装应用后格子角标变为已安装。

## r04-7 进程单例 `SnapshotViewModel` 被放进多个 Activity 的 `ViewModelStore`，任一 Activity 结束都会清除它

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:48-49`；`app/src/main/java/tiiehenry/android/app/snapshot/SingletonViewModelFactory.kt:10-21`；`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:36-37`，`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/SettingsActivity.kt:92`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/LauncherFragment.kt:37-38`；`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotViewModel.kt:15-19`、`:39-61`；`docs/systems/snapshot/add-group-refresh.md`
- 现象：`SnapshotApp` 直接 new 出 `SnapshotViewModel`，`SingletonViewModelFactory` 把同一个实例交给每个 `activityViewModels()`。除 `MainActivity` 外，`SettingsActivity` 里的 `IgnoreAppsFragment` 也用这个工厂，于是同一实例进了两个 Activity 的 `ViewModelStore`；用户打开再关掉设置页，`SettingsActivity` 的 store 清理就会对这个单例调用 `clear()`，它的 `viewModelScope` 和其他可关闭资源从此失效，而 `MainActivity` 和进程里的其他代码仍在用这个实例。这个陷阱已经造成过一次真实缺陷（`docs/systems/snapshot/add-group-refresh.md`：添加分组后列表不刷新），当时的修法是把数据操作搬到 `AppDataRepository.scope`，并在 AGENTS.md 和至少四份设计文档里重复写「禁止 `viewModelScope`」。现在的类型仍然是 `ViewModel`，任何人写 `snapshotViewModel.viewModelScope.launch` 都能编译通过、在某些操作顺序下静默不执行。这个单例同时还持有 `isBatchRunning`、`navigateToGroup`、`pendingNavigatePackage` 这类界面事件状态，它们的寿命是进程级而不是页面级。
- 复发机制：不变量只写在文档里，没有类型或检查兜底；一个看起来是普通 ViewModel 的类，开发者会按 ViewModel 的习惯使用它。
- 关联：新问题（结构层面）。直接原因的修复见 `docs/systems/snapshot/add-group-refresh.md`。

推测：按 lifecycle 2.10 的实现，`ViewModel` 被清除后再取 `viewModelScope` 会得到已取消的作用域，`addCloseable` 会立即关闭传入的资源；这里没有在设备上复现，只按依赖版本推断。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `SingletonViewModelFactory.kt:14-21` 对任何 store 都返回同一实例，`IgnoreAppsFragment.kt:36-38` 用这个工厂并在 `:109` 实际取值，实例因此进入 `SettingsActivity` 的 store，`MainActivity` 结束时同样会清除它；lifecycle-viewmodel 2.10.0 的 `ViewModelImpl.clear()` 置 `isCleared` 并关闭所有 closeable，此后 `addCloseable` 会立即关闭传入对象，作者的推测成立。`SnapshotViewModel.kt` 没有覆写 `onCleared`，全仓库也没有对这个实例取 `viewModelScope` 或调 `addCloseable`（`GroupActionsController.kt:38`、`GroupItemAdapter.kt:306` 等处的 `viewModelScope` 属于 `LauncherViewModel`），所以清除目前没有可观察的后果，只是潜在陷阱。建议级别改为 P3：现在没有活跃缺陷，约束已写进 AGENTS.md，风险在于以后误用。 |

**方案**

- 最小修：`SnapshotViewModel` 不再继承 `ViewModel`，改成 `SnapshotApp` 持有的普通门面类；各 Fragment 把 `by activityViewModels { SingletonViewModelFactory(...) }` 换成直接取 `SnapshotApp.getViewModel()`，删除 `SingletonViewModelFactory`。这样 `viewModelScope` 无法编译，不变量由类型守住。
- 若暂不改类型：覆写 `onCleared()` 在 debug 构建记错误日志，并加源码扫描单测，禁止对这个实例取 `viewModelScope`。
- `isBatchRunning`、`navigateToGroup`、`pendingNavigatePackage` 的进程级寿命另行评估，不放进最小修。
- 与计划的关系：加固计划没有覆盖，属新增；改类型后按 AGENTS.md 的文档规则同步 AGENTS.md 和 `docs/systems/snapshot/add-group-refresh.md` 里禁止 `viewModelScope` 的表述。

**落地**（agent:app-state-fixer，2026-11-07）：按「最小修」做。`SnapshotViewModel` 不再继承 `ViewModel`（类名保留，免得牵动几十处调用），仍由 `SnapshotApp.onCreate` 创建；`SingletonViewModelFactory` 删除，10 个 Fragment / BottomSheet 的 `by activityViewModels { SingletonViewModelFactory(...) }` 换成 `get() = SnapshotApp.getViewModel()`，只为它导入的 `activityViewModels` 一并删掉。单例不再进入 `MainActivity` 或 `SettingsActivity` 的 `ViewModelStore`，`viewModelScope` 写不出来。`SnapshotViewModelFacadeTest` 守住：类声明不含 `ViewModel()`，`app/src/main` 里没有 `SingletonViewModelFactory`，也没有 `SnapshotViewModel by activityViewModels/viewModels`。文档：AGENTS.md 那条规则改写为「进程级门面，不继承 `ViewModel`，经 `SnapshotApp.getViewModel()` 取得」；`docs/modules/app/INDEX.md`、`docs/architecture/overview.md`、时间线 02/05/08 的示例、`add-group-refresh.md`（状态行补一句，第 3 节保留当时结构）同步。`isBatchRunning`、`navigateToGroup`、`pendingNavigatePackage` 的进程级寿命未动，按方案另行评估。

## r04-8 应用层状态机和批处理收尾因结构原因无法单测，修复只能靠人工核对

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:48-67`、`:236-251`、`:256-263`；`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:19-20`、`:38-41`；`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:151-168`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:100-175`；`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:39-113`
- 现象：`AppDataRepository` 是私有构造的单例，作用域写死 `Dispatchers.IO`，直接读写 `GlobalConfig`（MMKV）、直接调 `SystemClock`、直接 `postValue` 到 LiveData，`SnapGroup(id)` 一构造就懒加载 `GroupConfig` 打开 MMKV。r04-3、r04-4 涉及的加载态、去重和「写完即重载」这些编排逻辑都在这个类里，测试目录 45 个文件里没有一个覆盖 `loadData` / `loadApps` / `loadGroups` 的状态变化。已有的测试缝是全局可变静态：`ArchivedApp` 的 `metaReader` 等三个 `companion internal var`、`SnapGroup` 的 `detachedPath` 等字段，测试改的是进程级状态。批处理侧，`GroupBatchArchiver` 用回调递归串起锁获取、快照、对话框更新和收尾，`TimelineBatchOperator` 把锁、作用域、IO 循环和对话框写在同一个方法里，r04-1 涉及的「锁一定释放」这条不变量无处可测；2026-10-24 r15、r16 的方案稿都写着「没有现成测试」。
- 复发机制：可测试的部分（`ArchiveListProjector`、`GroupBatchRestorePlanner`、`AppsCatalogUi`）都是事后抽出来的纯函数；编排层本身没有注入点，每次修编排都只能人工核对，前面几条的同类问题会在下次改动时再次出现。
- 关联：对应 2026-08「可测试性」一节；加固计划 Phase E 没有覆盖编排层的注入点。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `AppDataRepository.kt:48-67` 私有构造并写死 `Dispatchers.IO`，`:243` 直接调 `SystemClock`，`:262-264` 直读 `GlobalConfig`，`SnapGroup.kt:19-20` 懒开 MMKV，`ArchivedApp.kt:151-168` 与 `SnapGroup.kt:38-41` 是进程级静态测试缝，均属实。`app/src/test` 共 45 个文件，涉及加载的只有 `SnapGroupLoadTest` 与 `ArchivedAppLoadTest`，测的是 `SnapGroup.loadApps`，仓库层 `loadData`、`loadApps`、`loadGroups` 的状态变化没有覆盖，`GroupMembershipModeTest.kt:38` 的 `PackageOpGuardTest` 只测锁本身，不测批处理收尾。加固计划 Phase A 与 Phase E 的单测只涉及 `TaskSession` 和错误码，没有编排层注入点，所以判成立而不是已知。 |

**方案**

- 第一步：把 r04-1 的「批处理收尾一定释放锁」抽成小函数（接收 `PackageOpGuard` 和挂起块，内部 try/finally 加 `NonCancellable`），用 `kotlinx-coroutines-test` 覆盖正常、异常、取消三种结束方式。
- 第二步：`AppDataRepository` 增加 `internal` 构造参数（作用域或 dispatcher、时钟、`GlobalConfig` 读写接口），`getInstance()` 仍用默认值，测试构造独立实例验证 r04-3 的加载态和 r04-4 的刷新合并。
- 第三步：加载态计数和刷新合并抽成无 Android 依赖的类，像 `AppsCatalogUi` 一样做纯单测。
- 新测试随 `./gradlew test` 运行，已登记在 `docs/wiki.json` 的 `verify` 里，统一用 `python3 scripts/wiki/wiki.py verify --root .` 跑；与加固计划的关系：Phase E 未覆盖，属新增，可以与 Phase E 同批排期。

**落地**（agent:app-state-fixer，2026-11-07）：随 r04-3、r04-5、r04-7、r02-7 做了能抽的部分，第一步此前已由 r04-1 的 `GlobalBatchRunner` / `GlobalBatchReleaseTest` 完成。新抽出的可测单元：`LoadingCounter`（目录加载态，纯 JVM，`LoadingCounterTest`）；`RootSession`（root 判断、绑定、连接后一次性任务，判断、绑定、等待连接、后台执行和错误上报都由构造参数注入，`RootSessionTest` 用同步队列跑全部分支）；`SnapGroup` / `ArchivedApp` 的快照发布（`SnapshotPublicationTest`，真实多线程）。源码扫描补了三条：`isAppsLoading` 只有计数器一个写点，`SnapshotViewModel` 不是 `ViewModel`，`onCreate` 里 MMKV → `initMainShell` → `ProvidersImpl` → `RootSession` → `isRoot` → `checkInBackground` 的顺序。第二步（`AppDataRepository` 的 `internal` 构造注入作用域、时钟、`GlobalConfig`）未做：仓库正被三路同时修改，这一步要动构造和所有 `GlobalConfig` 读写，留给单独一轮。仍只能人工核对的：各入口确实经 `appsLoading.track` 进出（只有源码扫描兜底写点，不保证每个入口都包了）；`MainActivity` 检查弹窗的重试路径和 `SnapshotApp` 里 `RootSession` 的接线（主线程投递 `bindRootService`、占全局批处理锁后解冻）；`GroupBatchArchiver` 回调递归式的批处理收尾。
