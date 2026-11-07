# r09 复审：锁

读了 r05-1、r04-1 的落地改动：`PackageOpGuard`、`GlobalBatchRunner`、`SnapshotViewModel`、`ArchiveRestorer`（`launchSingleRestore`、`restoreArchiveSuspend`）、`ArchiveManager`、`SnapshotCreator`（`launchWithFinish`）、`GroupBatchArchiver`、`GroupBatchRestorer`、`TimelineBatchOperator`、`ArchiveItemAdapter` / `ArchiveItemPopupMenu`、三份 `strings.xml`，新测试 `PackageOpGuardLockTest`、`GlobalBatchReleaseTest` 和改过的 `AdvancedRestoreRefreshTest`；逐条追了 `restoreArchiveSuspend` 的三个调用方（时间线批量、分组批量、`InstanceStore.restore` 及其取消补做）、`ArchiveManager` 的全部删除入口（单删、清空、整删、保留策略、时间线批删）、`InstanceConfirmActivity` / `InstanceGateway` / `InstanceSheet`、`AppDataRepository` 的对账与移动，以及 root 侧 `ITaskHandler.start()`（同步 AIDL，取消不会在 root 仍在写时提前放锁）。没有发现同一协程持锁再取锁的自拒绝，`check(guard.isBusy(packageDir))` 在三条合法路径上都成立，`packageDir` 在各取锁点都来自同一个 `Paths.get(group.path, pkg).absolutePathString()`，`onFinish` 在正常、异常、启动前取消、执行中取消四种情况下都恰好一次。共 4 条。剩余风险：单应用快照和 `InstanceStore.guarded` 都先放包级锁、再解除应用挂起（`SnapshotCreator.kt:337-341`、`InstanceStore.kt:380-381`），新加锁的单次恢复可能落进这个窗口，恢复期间应用被提前解除挂起；`AppDataRepository.reconcileInstances` 加载分组时会逐个短暂占用包目录，期间点恢复、锁定或重命名会提示占用；`isBatchRunning` 在工作线程结束批处理后改为异步刷新，界面会有一帧仍显示批处理中，没有发现错误终态。

## r09-1 包级锁以存档目录为键，同一应用在两个分组里时，恢复与快照、实例恢复仍可并发改写同一份应用数据

状态：成立。

**观察**（作者：agent:r09-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/group/PackageOpGuard.kt:31-38`、`app/src/main/java/tiiehenry/android/app/snapshot/group/PackageOpGuard.kt:90-91`、`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:118`、`app/src/main/java/tiiehenry/android/app/snapshot/group/GroupMembershipResolver.kt:66-88`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:200`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:115-119`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:363-367`、`docs/requirements/snapshot-safety.md:46`
- 触发条件：同一应用（同一 userId）同时在独占组 A 和共享组 B 里，这是 `GroupMembershipResolver` 支持的状态（列表摘要会显示「独占 · 共享」）。两个分组各有自己的 `{group.path}/{pkg}` 目录，`PackageOpGuard` 只按这个目录字符串登记。在 A 里点恢复后，以下两条路径都能拿到 B 目录的锁：一是切换深色模式或语言，`MainActivity` 重建，恢复进度框（普通 `AlertDialog`）随旧 Activity 消失，而 `LauncherViewModel` 还在、恢复继续进行；用户在新界面对 B 里的同一应用点快照，`tryBeginPackageOp(B/pkg)` 成功。二是外部应用经 `InstanceConfirmActivity` 对 B 的卡片切换实例，`InstanceStore.guarded` 取的也是 B 目录。
- 影响：快照挂起应用，在恢复往 `/data/data/{pkg}` 解压的同时打包，得到新旧混合的数据；而提交前的校验只比对写出的文件，照样提交成功。这正是 r05-1 要消除的场景。实例恢复和单次恢复交错写入同一数据目录也是同样的情况。AS-05.1 写的是「同一包的改写操作互斥」，当前实现只保证同一存档目录互斥。
- 修复方向：在 `PackageOpGuard` 里再加一个以目标应用为键（`userId:packageName`）的占用集合。改写或读取应用数据的操作（单次恢复、快照、实例备份和恢复）同时取目录键和应用键；只改存档目录的操作（删除、锁定、重命名、移动）仍只取目录键。`tryBeginGlobalBatch` 在两个集合任一非空时拒绝，`withPackageOp` 一次取两把、失败时回滚已取的那把。在 `PackageOpGuardLockTest` 加用例：两个不同目录、同包同用户，第二个取锁返回 busy；不同用户则互不影响。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `PackageOpGuard.kt:14`、`:31-38`、`:90-91` 只有一个 `packageOps: MutableSet<String>`，键是 `packageDir` 小写去尾斜杠，没有任何地方登记包名或 userId。同一应用进两个分组是支持的状态：`GroupMembershipResolver.kt:66-88` 分别返回独占组和共享组，各组 `{group.path}/{pkg}` 不同。三条取锁路径都只拿目录：`ArchiveRestorer.kt:200` `withPackageOp(archivedApp.packageDir)`、`SnapshotCreator.kt:115-119` `beginSnapshotPackageOp(packageDir, …)`、`InstanceStore.kt:366` `tryBeginPackageOp(dir)`。触发条件也成立：三条单次恢复入口的协程挂在 `LauncherViewModel.viewModelScope`（`LauncherViewModel.kt:81`、`:99`、`:111`），配置变更后 ViewModel 还在、恢复继续，进度框是普通对话框随旧 Activity 消失，新界面对 B 组同一应用的任何操作都拿得到 B 目录的锁；`InstanceConfirmActivity` 是独立入口，不需要配置变更。结果正是 r05-1 要消除的「快照与恢复并发改写同一数据目录」。`AppDataRepository.kt:155`、`:1177-1182` 的对账和移动只改存档目录，不受影响。级别 P2 维持（需要同一应用在两个分组 + 恢复中切到另一组操作）。 |

**方案**

- 处置：本轮修。AS-05.1 写的是「同一包的改写操作互斥」，现实现只做到同一存档目录；这是本轮修复声称已解决却没解决的部分，而且后果是数据混写。改动集中在 `PackageOpGuard` 和三个调用点。
- 采纳作者方案，具体化如下。`PackageOpGuard`：新增 `private val appOps = mutableSetOf<String>()`，键 `"$userId:$packageName"`；`tryBeginPackageOp(packageDir: String, appKey: String? = null)` 在同一个 `synchronized(lock)` 里先查全局锁、目录键、应用键三者任一占用即返回 false，否则同时登记两把；`tryBeginPackageOpWhileBatch` 同样加可选 `appKey`；`endPackageOp(packageDir, appKey = null)` 同时移除；`withPackageOp` 加 `appKey: String? = null` 透传；`isBusy(packageDir)` 语义不变，另加 `isAppBusy(appKey)` 备用。`tryBeginGlobalBatch` 不用改：应用键总是和目录键一起登记，`packageOps.isNotEmpty()` 已覆盖。伴生函数 `fun appOpKey(userId: Int, packageName: String) = "$userId:$packageName"` 放在同文件。
- 调用点：`ArchiveRestorer.launchSingleRestore` 传 `appKey = appOpKey(archivedApp.appInfo.userId, archivedApp.appInfo.packageName)`；`SnapshotCreator.beginSnapshotPackageOp` 加 `appKey` 参数，`SnapshotPackageOp.Taken` 带上它，`endSnapshotPackageOp` 一起释放；`InstanceStore.guarded` 取放都带 `appKey`；`GroupBatchArchiver.createSnapshotsSequentially` 的 `tryBeginPackageOpWhileBatch` 和 `onFinish` 的 `endPackageOp` 也带（全局锁期间没人能另取锁，这里只为对称）。`ArchiveManager`、`ArchiveItemAdapter`、`AppDataRepository` 仍只取目录键，不改。
- 测试（`PackageOpGuardLockTest`）：两个不同目录、同一 `appKey`，第二个 `tryBeginPackageOp` 返回 false，释放第一个后返回 true；同目录不同 `appKey` 返回 false（目录键仍互斥）；不同目录、不同用户同包名互不影响；`withPackageOp` 在应用键被占时返回 `busy` 且块不执行；目录键取到但应用键被占时不残留目录键（释放后 `isBusy(dir)` 为 false）。验收编号写 AS-05.1。
- `restoreArchiveSuspend` 的 `check(isBusy(packageDir))` 不变。AS-05.1 措辞补一句「包级锁同时以存档目录和 `userId:packageName` 登记」。

**落地**（agent:r09-fixer，2026-11-06）：

- `PackageOpGuard` 加 `appOps` 集合；`tryBeginPackageOp`、`tryBeginPackageOpWhileBatch`、`endPackageOp`、`withPackageOp` 都加可选 `appKey`，在同一个 `synchronized(lock)` 里先查目录键和应用键、都空闲才一起登记，释放时一起移除，所以应用键被占时不会残留目录键；另加 `isAppBusy(appKey)` 和同文件的 `appOpKey(userId, packageName)`。`tryBeginGlobalBatch` 未改。
- 调用点：`ArchiveRestorer.launchSingleRestore`（经 r09-4 抽出的 `restoreUnderPackageOp`）、`SnapshotCreator`（`beginSnapshotPackageOp` 加 `appKey`，`SnapshotPackageOp.Acquired` 带上它，`endSnapshotPackageOp` 一起释放）、`InstanceStore.guarded`、`GroupBatchArchiver.createSnapshotsSequentially` 的逐项取锁与 `onFinish` 释放。用户号统一取 `appInfo.userId`（`SnapshotCreator` 解除挂起用的是 `group.userId`，取锁这里跟 `InstanceStore` 一致用 `item.appInfo.userId`）。`ArchiveItemAdapter`、`AppDataRepository` 未改。
- 与方案的差别：`withPackageOp` 的 `appKey` 放在 `block` 之前（尾随 lambda 必须是最后一个参数），`ArchiveManager` 私有包装原来按位置传 `block`，随 r11-1 改成具名参数。
- 测试：`PackageOpGuardLockTest` 新增 6 条（两个分组同一应用互斥、同目录不同应用键仍互斥、不同用户同包名互不影响、只占应用键时 `withPackageOp` 返回 busy 且不执行、应用键被拒不残留目录键、批处理内逐项取应用键互斥并随目录释放），另有 `SingleRestoreGuardTest` 的「另一分组占用同一应用」一条。文档：`docs/requirements/snapshot-safety.md` 的 AS-05 标题和 AS-05.1 改为同一应用互斥，`docs/systems/snapshot/INDEX.md` 的「并发」段同步。
## r09-2 四个批处理先同步取全局锁、再以默认方式启动协程，作用域在协程开始前取消时锁仍会永久泄漏

状态：成立。

**观察**（作者：agent:r09-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:46`、`:71-72`、`:154`、`:171-172`、`:287`、`:306-307`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:37`、`:68-69`；对照 `app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:403-421`
- 触发条件：`tryBeginBatchOperation()` 在主线程成功之后，`coroutineScope.launch(Dispatchers.IO)` 用的是默认启动方式。如果作用域在协程被 IO 线程取走之前就被取消（时间线是 `viewLifecycleOwner.lifecycleScope`，主线程一处理视图销毁就会取消它），协程体一行都不执行，`runGlobalBatch` 的 finally 根本不存在。窗口很窄：IO 线程池繁忙或主线程在点击回调之后紧接着处理配置变更时才会出现。
- 影响：一旦命中，就会出现 r04-1 的原始后果：`globalBatch` 在进程剩余时间里一直为真，之后所有快照、恢复、移动和外部实例请求都被拒绝。r04-1 方案写的不变量是「`tryBeginGlobalBatch` 成功后，`endGlobalBatch` 恰好执行一次」，修复只在 `launchWithFinish` 里用 `CoroutineStart.ATOMIC` 堵住了这个窗口（注释里写的正是这个理由），四个 `runGlobalBatch` 入口没有照做。
- 修复方向：让 `runGlobalBatch` 自己负责启动，签名改为接收 `scope`，内部用 `CoroutineStart.ATOMIC` 启动，并在 `if (isActive)` 下执行协程体，和 `launchWithFinish` 一致；也可以把取锁挪进协程体的第一行。`GlobalBatchReleaseTest` 加一个「作用域已取消后再启动」的用例。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | 四处都核了：`TimelineBatchOperator.kt:46` / `:71`、`:154` / `:171`、`:287` / `:306`，`GroupBatchRestorer.kt:37` / `:68`，模式一致：主线程 `snapshotViewModel.tryBeginBatchOperation()` 成功后 `coroutineScope.launch(Dispatchers.IO) { runGlobalBatch(...) }`，`launch` 用默认 `CoroutineStart.DEFAULT`。kotlinx.coroutines 的 DEFAULT 启动在作用域已取消时不会执行协程体，`runGlobalBatch`（`GlobalBatchRunner.kt:13-24`）的 `try/finally` 在协程体内，所以 `endBatch()` 不会运行。时间线三处的作用域是 `viewLifecycleOwner.lifecycleScope`（`TimelineFragment.kt:81`），视图销毁即取消；分组批量恢复是 `viewModel.viewModelScope`（`GroupActionsController.kt:41`）。对照 `SnapshotCreator.kt:402-421` 的 `launchWithFinish` 用了 `ATOMIC` 并在注释里写明就是为了这个窗口，说明 r04-1 的不变量只在一处落实。窗口确实窄（主线程在点击回调之后、IO 线程取走协程之前处理了视图销毁），但一旦命中就是 r04-1 的全部后果。级别 P3 维持。 |

**方案**

- 处置：本轮修。四处机械替换，把 r04-1 的不变量补齐。
- 采纳「`runGlobalBatch` 自己启动」。`GlobalBatchRunner.kt` 改为 `internal fun launchGlobalBatch(scope: CoroutineScope, dispatcher: CoroutineDispatcher = Dispatchers.IO, endBatch: () -> Unit, onFinished: () -> Unit, mainDispatcher: CoroutineDispatcher = Dispatchers.Main, body: suspend CoroutineScope.() -> Unit): Job = scope.launch(dispatcher, start = CoroutineStart.ATOMIC) { try { if (isActive) body() } finally { endBatch(); withContext(NonCancellable + mainDispatcher) { onFinished() } } }`；现有 `runGlobalBatch` 删除（只有这四处调用方和测试用它）。四个调用点改成 `launchGlobalBatch(coroutineScope, endBatch = …, onFinished = …) { … }`，取锁位置不动。
- 实施时核一下 `onFinished` 在「协程体没跑」时的行为：它会调用 `loadGroups()` 和 `updateDialogFinishState(loadingDialog, …)`，而 `loadingDialog.show()` 在协程体里（`TimelineBatchOperator.kt:113`、`:231`、`:369`，`GroupBatchRestorer.kt:115`），所以是对一个从未显示的对话框设终态，`GroupItemsProgressDialog` 的 setter 不依赖窗口，应当无害；若其中有 `dismiss()` 之类依赖窗口的调用，用 `if (loadingDialog.isShowing)` 包住。
- 测试（`GlobalBatchReleaseTest`）：把现有两条 `runGlobalBatch` 用例改成 `launchGlobalBatch`；新增「作用域在启动前已取消」：`guard.tryBeginGlobalBatch()` 后 `scope.cancel()`，再 `launchGlobalBatch(scope, …) { bodyRan = true }`，`job.join()`，断言 `bodyRan` 为 false、`isGlobalBatchRunning()` 为 false、`onFinished` 恰好一次且在 fake-main 线程。验收编号 AS-05.2。

**落地**（agent:r09-fixer，2026-11-06）：

- `GlobalBatchRunner.kt` 改为 `launchGlobalBatch(scope, dispatcher = IO, endBatch, onFinished, mainDispatcher = Main, body)`，`CoroutineStart.ATOMIC` 启动，`if (isActive) body()`，finally 里先同步 `endBatch()` 再 `withContext(NonCancellable + mainDispatcher) { onFinished() }`；`runGlobalBatch` 已删除。`TimelineBatchOperator` 的批量恢复、批量删除、批量导出和 `GroupBatchRestorer.execute` 四处改成 `launchGlobalBatch(coroutineScope, …) { … }`，取锁位置和协程体不变。
- `onFinished` 在协程体没跑时的行为已核：`updateDialogFinishState` 只调 `GroupItemsProgressDialog` / `AbstractProgressDialog` 的文本 setter 和 `setFinishButtonAsClose`（改按钮图标、监听器和 `setCancelable`），都不依赖窗口，对未显示的对话框无害，没有加 `isShowing` 判断；`loadGroups()`、`onRefresh(group)` 无害。会多出的可见效果只有批量删除、批量导出的「完成 0 / 0」Toast，保留它，让用户知道这次批处理已经结束。
- 测试：`GlobalBatchReleaseTest` 原两条改用 `launchGlobalBatch`（抛错用例改为经 `CoroutineExceptionHandler` 收异常，因为 `launch` 不把异常抛给调用方），新增「作用域在启动前已取消」：协程体不执行、全局锁释放、`onFinished` 恰好一次且在 fake-main 线程。
## r09-3 被单次操作挡住时，多处仍提示「已有批量任务进行中」

状态：成立。

**观察**（作者：agent:r09-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:120-124`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:366-367`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:63-64`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:46-47`、`:154-155`、`:287-288`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:37-38`；对照 `app/src/main/java/tiiehenry/android/app/snapshot/group/PackageOpGuard.kt:94-97`
- 触发条件：修复后，单次恢复、锁定和重命名都会占包级锁，`tryBeginGlobalBatch` 在有包级占用时拒绝，所以上述入口被单次操作挡住的情况比以前多。例如：单次恢复进行中经配置变更回到界面，点时间线批量恢复或分组批量存档；单次恢复进行中，外部应用请求同目录的实例切换；锁定或重命名写盘时点单应用快照。
- 影响：用户和外部调用方都看到「已有批量任务进行中」，而实际上没有批处理在跑，会去找一个不存在的批处理，或以为批处理锁又泄漏了（r04-1 的症状）。修复专门新增了 `busyMessageRes()` 和 `package_operation_busy`，但只用在了新加锁的三个入口。
- 修复方向：`SnapshotCreator` 的拒绝分支和 `InstanceStore.guarded` 改用 `guard.busyMessageRes()`。四个批处理入口在 `tryBeginBatchOperation()` 失败时按 `isGlobalBatchRunning()` 区分两种提示。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | 逐处核对：`SnapshotCreator.kt:120-124` 被拒时固定用 `R.string.batch_operation_in_progress`；`InstanceStore.kt:366-367` 同；`GroupBatchArchiver.kt:63-64`、`:133-135`，`TimelineBatchOperator.kt:46-47`、`:154-155`、`:287-288`，`GroupBatchRestorer.kt:37-38` 都是 `tryBeginBatchOperation()` 失败后固定提示批处理进行中。`busyMessageRes()`（`PackageOpGuard.kt:94-97`）只在 `ArchiveRestorer.kt:207` 和 `ArchiveItemAdapter` 两处使用。`tryBeginGlobalBatch`（`:17-25`）在 `packageOps` 非空时拒绝，而本轮新加的单次恢复、锁定、重命名都会进入 `packageOps`，所以「没有批处理却提示批处理进行中」比修复前常见。`InstanceError.BUSY` 的错误码本身是对的，只是文案不对。级别 P3 维持。 |

**方案**

- 处置：本轮修。只换字符串资源，和 r11-1 一起做。
- `SnapshotCreator.kt:120-124`、`InstanceStore.kt:366-367`、`GroupBatchArchiver.kt:133-135`：`R.string.batch_operation_in_progress` 换成 `guard.busyMessageRes()`（后者在批处理内的逐项分支永远是批处理进行中，换成统一调用只为一致）。
- 四个批处理入口：`tryBeginBatchOperation()` 失败后用 `AppDataRepository.getInstance().packageOpGuard.busyMessageRes()` 取提示；为避免四处重复，在 `SnapshotViewModel` 加 `fun batchBusyMessageRes() = repository.packageOpGuard.busyMessageRes()`。
- 测试：`PackageOpGuardLockTest` 已有 `busy message distinguishes batch from a single app op`，不新增；文案无改动，三语无需同步。

**落地**（agent:r09-fixer，2026-11-06）：

- `SnapshotViewModel` 加 `batchBusyMessageRes()`（委托 `packageOpGuard.busyMessageRes()`）。改用占用提示的共 8 处：`SnapshotCreator` 取锁被拒、`InstanceStore.guarded`、`GroupBatchArchiver` 逐项取锁被拒用 `guard.busyMessageRes()`；`GroupBatchArchiver.archiveAllApps`、`TimelineBatchOperator` 三个入口、`GroupBatchRestorer.execute` 在 `tryBeginBatchOperation()` 失败时用 `batchBusyMessageRes()`。方案说七处，观察里列的 `GroupBatchArchiver.kt:63-64` 入口也是同类，一起改了。
- 未改：`GroupActionsController.kt:134` 以 `isBatchRunning` 为条件，固定提示批处理是对的；`AppsFragment` 卸载和 `AddAppsResultUi` 的两处 `Busy` 来自 `AppDataRepository` 的返回值（可能是单应用占用），属于别人正在改的文件的结果语义，不在本条范围，留待后续。
- 无新增文案、无新增测试。

**落地**（agent:batch-result-fixer，2026-11-07）：上面留待后续的三处。

- `PackageOpGuard.kt` 新增 `enum class BusyReason(messageRes)`：`BATCH`、`PACKAGE`、`ANY_PACKAGE`，以及 `busyReason(packageScoped = true)`；`busyMessageRes()` 改为委托它，行为不变。
- `UninstallAppResult.Busy`、`AddAppItemResult.Busy`、`MoveAppResult.Busy` 改为带 `reason` 的数据类。`AppDataRepository` 在被拒的地方填原因：加入分组和移动按目录判断，用 `busyReason()`；卸载挡的是任意目录的占用（`isBusy()` 不带目录），用 `busyReason(packageScoped = false)`，非批处理时是新文案 `package_operation_busy_any`「有备份、恢复或存档操作正在进行，请稍后再试」，三语已加。
- `AppsFragment` 卸载、`AddAppsResultUi` 的加入提示（`Notice.Busy` 也带原因）和移动失败提示都改用 `reason.messageRes`。
- 顺带：`GroupBatchArchiver` 逐项取锁被拒时原来用 `guard.busyMessageRes()`，但批处理期间它总返回「批处理进行中」；改为固定 `BusyReason.PACKAGE`，因为挡住这一项的是该应用的占用，不是批处理本身。
- 测试：`PackageOpGuardLockTest` 新增 `busy reason names batch, this app, or any app`；`AddAppsResultUiTest` 改用带原因的 `Busy` 并断言 `Notice.Busy(reason)`。
## r09-4 新测试只覆盖拆出来的辅助函数，AS-05 声称的接线行为没有测试

状态：收窄。

**观察**（作者：agent:r09-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/test/java/tiiehenry/android/app/snapshot/main/launch/batch/GlobalBatchReleaseTest.kt:86-132`、`app/src/test/java/tiiehenry/android/app/snapshot/group/PackageOpGuardLockTest.kt:30-110`、`app/src/test/java/tiiehenry/android/app/snapshot/archive/restore/AdvancedRestoreRefreshTest.kt:45-58`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:112-118`、`:160-172`、`:187`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotViewModel.kt:64-73`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:71-73`、`docs/requirements/snapshot-safety.md:49`
- 触发条件：以下回退都不会让任何测试失败：
  - 把 `GroupBatchArchiver.onFinish` 里的 `endPackageOp`，或 `finishBatch` 首行的 `endBatchOperation()` 删掉或挪回 UI 调用之后；
  - 删掉 `createSnapshotsSequentially` 的 `!coroutineScope.isActive` 判断；
  - 在 `SnapshotCreator` 某个分支里重新加回一次 `callback?.onFinish()`，造成两次回调；
  - 时间线或分组批量恢复改回 `finally { withContext(Main) { endBatchOperation() } }`；
  - 去掉 `restoreArchiveSuspend` 的 `check`；
  - `ArchiveItemAdapter` 不再取锁。

  原因是 `GlobalBatchReleaseTest` 的批量存档用例直接调用 `launchWithFinish`，传入一个自己写的 `onFinish { endPackageOp }`，并没有执行 `GroupBatchArchiver` 的回调链；`runGlobalBatch` 的用例同样不经过任何真实调用方；`SnapshotViewModel.endBatchOperation()` 的非主线程分支没有用例；`AdvancedRestoreRefreshTest` 只在源码文本里查找 `withPackageOp(archivedApp.packageDir`，不证明取不到锁时恢复不执行、会提示用户。
- 影响：AS-05 写着「验收由 `PackageOpGuardLockTest`、`GlobalBatchReleaseTest` 覆盖」，但 AS-05.2 里「逐项取的包级锁」和「全局锁」在分组批量存档上的释放链，以及 AS-05.1 里「取不到锁时提示用户」，都只有代码阅读作为依据。这些正是 r04-1 和 r05-1 当初出错的位置。
- 修复方向：把 `GroupBatchArchiver` 的逐项推进抽成一个不依赖 Android 的函数，参数是 guard、「启动一项快照」的函数和取消标志，再用已取消和执行中取消的作用域断言 `isGlobalBatchRunning()` 与 `isBusy(dir)` 都回到 false；把 `launchSingleRestore` 的取锁和提示部分抽成可注入 guard 与提示回调的函数，断言 busy 时不调用恢复、会调用提示；`restoreArchiveSuspend` 的前置检查抽成纯函数测试。做不到的部分，在需求条目里如实写明仅靠代码阅读。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 收窄 | 覆盖缺口属实：`GlobalBatchReleaseTest.kt:86-132` 两条存档用例直接调 `launchWithFinish` 并自带 `onFinish { endPackageOp }`，没有经过 `GroupBatchArchiver.kt:133-172` 的回调链；`:42-83` 两条 `runGlobalBatch` 用例没有真实调用方；`AdvancedRestoreRefreshTest.kt:45-57` 是源码文本匹配，只证明 `launchSingleRestore` 里出现了 `withPackageOp(archivedApp.packageDir` 字样；`SnapshotViewModel.endBatchOperation()`（`:64-73`）的非主线程分支无用例；`restoreArchiveSuspend` 的 `check`（`ArchiveRestorer.kt:71-73`）无用例。作者列的六种回退我逐一对照，确实都不会让现有测试失败。收窄的部分：（1）「ArchiveItemAdapter 不再取锁」这类界面层回退，在不引入 Robolectric 的前提下本来就只能靠源码匹配或人工，不算这次修复的缺口；（2）`SnapshotViewModel.endBatchOperation()` 依赖 `Looper`，JVM 上测不了，归到真机。其余四项是可以抽成纯函数测的。级别 P3 维持。 |

**方案**

- 处置：和 r09-1、r09-2 一起落的部分本轮修（三项）；`GroupBatchArchiver` 逐项推进的抽取后续；需求措辞本轮改。
- 本轮一：r09-2 改成 `launchGlobalBatch(scope, …)` 后，四个批处理入口的协程启动就由被测函数负责，`GlobalBatchReleaseTest` 新增的「启动前已取消」用例即覆盖它们共同的释放链；不再需要单独为每个调用方写测试。
- 本轮二：`ArchiveRestorer.launchSingleRestore` 的协程体抽成 `internal suspend fun restoreUnderPackageOp(guard: PackageOpGuard, packageDir: String, appKey: String, restore: suspend () -> Unit, onBusy: suspend (Int) -> Unit)`：取到锁执行 `restore`，取不到调用 `onBusy(guard.busyMessageRes())`；`launchSingleRestore` 只负责建对话框和把 `onBusy` 映射到 `dismissItem` + Toast。新测试 `SingleRestoreGuardTest`：目录或应用键被占时 `restore` 不执行、`onBusy` 收到对应的字符串 id；执行中抛异常后 `isBusy(dir)` 为 false。`AdvancedRestoreRefreshTest` 的源码匹配改为匹配 `restoreUnderPackageOp(`。
- 本轮三：`restoreArchiveSuspend` 开头的 `check` 抽成 `internal fun requirePackageOpHeld(guard: PackageOpGuard, packageDir: String)`，在 `PackageOpGuardLockTest` 里断言未持锁抛 `IllegalStateException`、持目录锁或全局锁都通过。
- 后续（列入加固计划的测试项）：`GroupBatchArchiver.createSnapshotsSequentially` 抽成不依赖 Android 的推进函数（参数：guard、`startSnapshot: (ArchivedApp, onFinish) -> Unit`、取消标志、`finishBatch`），用已取消和执行中取消的作用域断言全局锁和逐项锁都释放、`finishBatch` 恰好一次。
- 需求：AS-05 的验收说明改成「`PackageOpGuardLockTest`、`GlobalBatchReleaseTest`、`SingleRestoreGuardTest` 覆盖锁的取放与批处理启动；分组批量存档的逐项释放链和 `endBatchOperation()` 的线程分支只经代码阅读和真机」。

**落地**（agent:r09-fixer，2026-11-06）：本轮三项已做，`GroupBatchArchiver` 的抽取未做。

- 本轮一：随 r09-2 落地，`GlobalBatchReleaseTest` 的「启动前已取消」覆盖四个批处理入口共用的 `launchGlobalBatch`。
- 本轮二：`ArchiveRestorer.kt` 新增 `internal suspend fun restoreUnderPackageOp(guard, packageDir, appKey, restore, onBusy)`，`launchSingleRestore` 只负责建对话框、记耗时，并把 `onBusy` 映射为 `dismissItem` + Toast。新测试 `SingleRestoreGuardTest`（5 条）：空闲时执行并释放两把键、目录被占时不执行且收到 `package_operation_busy`、另一分组占用同一应用时不执行、全局批处理时收到 `batch_operation_in_progress`、恢复抛错时异常传出且两把键都释放。`AdvancedRestoreRefreshTest` 的源码匹配改为 `restoreUnderPackageOp(`、`archivedApp.packageDir` 和 `appOpKey(archivedApp.appInfo.userId, archivedApp.appInfo.packageName)`。
- 本轮三：`restoreArchiveSuspend` 开头改调 `internal fun requirePackageOpHeld(guard, packageDir)`；`PackageOpGuardLockTest` 新增一条：未持锁、持另一目录锁都抛 `IllegalStateException`，持该目录锁或全局锁通过。
- 需求：AS-05 的验收说明已按方案改写，并加上 r11-1 的 `ArchiveMutationUiTest`。
- 后续未做：`GroupBatchArchiver.createSnapshotsSequentially` 的抽取和测试；本轮没有写进加固计划（计划由 agent:main 维护），请汇总时登记。

**落地**（agent:batch-result-fixer，2026-11-07）：`GroupBatchArchiver` 的抽取与测试。

- 新增 `main/launch/batch/BatchArchiveSequence.kt`：`internal fun <T> archiveSequentially(items, guard, packageOp, isCancelled, onItem, onBusy, startSnapshot, endBatch, onFinished)`，不依赖 Android。每项先查取消再取包级锁；取不到记 `onBusy` 并跳过；取到后交给 `startSnapshot`，锁只在它的 `onFinish` 里释放；同一次启动的重复 `onFinish` 被忽略；结束或取消时先 `endBatch` 再 `onFinished(cancelled)`，恰好一次。
- `GroupBatchArchiver.createSnapshotsSequentially` 只做接线：`isCancelled` 是 `isCancelled.get() || !coroutineScope.isActive`，`startSnapshot` 建 `SnapshotCreator` 并把 `Callback.onFinish` 交回，`endBatch` 是 `snapshotViewModel::endBatchOperation`，`finishBatch` 不再自己调 `endBatchOperation()`。
- 与原实现的差别：全部项做完后才收到的停止请求，现在报「完成」而不是「已中止」，因为确实没有项被跳过；重复 `onFinish` 原来会开出第二条推进链，现在被忽略。
- 测试 `BatchArchiveSequenceTest`（7 条，`startSnapshot` 用真实的 `launchWithFinish`）：正常跑完逐项持锁且全局锁先于 `onFinished` 释放；作用域在第一项前已取消；作用域已取消但仍逐项启动（`launchWithFinish` 跳过主体仍回调）；执行中取消；停止请求在当前项结束后生效；被占用项跳过且不释放占用者的锁；重复 `onFinish` 不开第二条链。每条都断言全局锁、目录锁和应用键全部释放、`onFinished` 恰好一次。
- 方案列的回退里，「删掉 `onFinish` 里的 `endPackageOp`」「`endBatchOperation()` 挪到 UI 之后」「删掉作用域检查」「两次 `onFinish`」现在都会让测试失败，前提是改动发生在 `archiveSequentially` 里；`GroupBatchArchiver` 自己的接线（比如不把 `Callback.onFinish` 交回）仍只靠代码阅读。`SnapshotViewModel.endBatchOperation()` 的线程分支仍归真机。
- 需求：AS-05 的验收说明改为由 `BatchArchiveSequenceTest` 覆盖逐项释放链。
