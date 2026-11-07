# r11 复审：交叉点

通读了本次全部改动的 diff：多组重叠的 `SnapshotCreator`、`ArchiveRestorer`、`ArchiveManager`、`AppManagerImpl`、`PermissionManagementHandler`、`FileSystemHandler`、`FileSystemImpl` 和五个测试替身；全仓核对了 `IFileSystem`、`IPermissionManager`、`ISnapShotRootService` 的实现与代理（含 `provider/src/androidTest` 的动态代理、`GroupMetaTestSupport` 的委托），以及被删或改签名符号的调用点、三语文案、`MetaInfo` / `MetaPackageInfo` 的 fastjson2 读写，还有本次改过的现行文档。共 3 条。

没有发现问题的部分：重叠文件里没有哪一组的改动被另一组覆盖。`SnapshotCreator` 里存档域插入的早 return（`failAndAbort`、取消、警告）都在 `launchWithFinish` 的协程体内，`onFinish` 和内层 finally 的释放都能走到；单次恢复取不到锁时也会走 `updateCurrent`。`restoreArchiveSuspend` 的 `check(isBusy)` 对三个调用方都成立：分组批量、时间线批量持有全局锁，`InstanceStore.guarded` 持有同一个 `packageDir` 字符串的包级锁。三个新增的 `IFileSystem` 方法在全部 6 个实现里都已补上，`setPackageSsaidAsUser` 的两个替身也已改成返回 `true`。`instance-sdk` 没有改动。fastjson2 默认忽略未知字段、不写 null 字段，所以新版读旧清单、旧版读新清单的 JSON 解析都不会出错。`PmShell`、`SELinuxShell`、`ShellResult`、`finishAdvancedRestore` 在现行文档和代码里已没有残留引用，只剩 `dev/plans/2026-08-arch-hardening.md`，那是别人尚未提交的改动。新增的 9 个字符串三份齐全，占位符和 `getString` 的参数个数一致，英文里的撇号已转义。

已由其他路报告、本路不重复列出的交叉问题：旧版本应用读不到 `{size}-{摘要}` 命名的共享 APK，改写清单时还会丢掉 `apkDigest`，见 r10-2。r10-2 没提到的一点：旧版本删存档时只按 `substringBefore(".") == size` 匹配，新命名的 APK 会一直留在磁盘上，这只是泄漏。被单次操作挡住时提示「已有批量任务进行中」，见 r09-3。每次快照都对已安装 APK 整读算 md5，见 r10-5。

剩余风险：`ISnapShotRootService.aidl` 的三个新方法插在中间而不是末尾，后面所有方法的事务号都会后移。r08 已用 libsu 字节码确认 APK 更新时旧 root 进程会退出、绑定也不是 daemon 模式，所以本轮没有再查。

## r11-1 包级锁被单次恢复、锁定或重命名占用时，删除、清空和完全删除都报「删除失败」，与真正的文件系统失败分不开

状态：成立。

**观察**（作者：agent:r11-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:34`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:86`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:132`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:180`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:307`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:320`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:379`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:398`
- 触发条件：r05-1 之后，单次恢复会在整个恢复期间持有包级锁，锁定切换和重命名也会短暂持有。这时对同一个应用删除单份存档、清空存档或完全删除。例如恢复进行中关掉进度框再打开存档弹窗，或者在切换锁定的同时点删除。
- 影响：`ArchiveManager` 的三个入口都给 `withPackageOp` 传 `busy = false`，被占用和真正删不掉都返回 `false`。`GroupItemAdapter` 统一提示 `group_delete_failed`，用户会以为存储或 root 出了问题，可能去反复重试，或者手动去删目录。修复前单次恢复不拿锁，这种误报很少出现；这次修复让它变得常见。r09-3 只覆盖「已有批量任务进行中」那几处提示，不包括这里。
- 修复方向：让三个入口能区分「忙」和「失败」，比如返回三态结果，或者把 `busy` 值交给调用方决定；`GroupItemAdapter` 在忙时提示 `guard.busyMessageRes()`，不提示删除失败。补一条测试：包级锁被占用时，删除返回「忙」，不返回失败。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `ArchiveManager.kt:34`、`:86`、`:132` 三个入口都是 `withPackageOp(item.packageDir, packageOpHeld, false) { … }`，`busy` 固定为 `false`，与块内真正删不掉的 `false` 不可区分。`GroupItemAdapter.kt:307-321`、`:372-381`、`:392-399` 对 `false` 一律 Toast `group_delete_failed`。被占用的情形在本轮之后确实变多：单次恢复全程持目录锁（`ArchiveRestorer.kt:200`），锁定切换和重命名短暂持锁（`ArchiveItemAdapter.kt:369`、`:406`）；修复前这三者都不拿锁。另两个调用方 `RetentionPolicyExecutor.kt:75` 和 `TimelineBatchOperator.kt:210` 传 `packageOpHeld = true`，不受影响。级别 P3 维持。 |

**方案**

- 处置：本轮修，和 r09-3 一起做（同一类「被占用却报别的错」）。
- `ArchiveManager` 三个入口返回值改为 `sealed interface ArchiveMutation { data object Busy; data class Done(val success: Boolean) }`，`withPackageOp(..., busy = ArchiveMutation.Busy) { ArchiveMutation.Done(…) }`；`RetentionPolicyExecutor.kt:75`、`TimelineBatchOperator.kt:210` 改成 `(… as? Done)?.success == true`（它们已持锁，不会得到 `Busy`）。
- `GroupItemAdapter` 三处：`Busy` 时 Toast `AppDataRepository.getInstance().packageOpGuard.busyMessageRes()`，不刷新列表；`Done(true)`/`Done(false)` 沿用现有分支。`archiveMutationUi(success)` 改收 `ArchiveMutation`。
- 测试：`ArchiveManager` 依赖 `SnapshotApp` 单例，不直接测；把「三态映射」抽成 `internal fun archiveMutationUi(result: ArchiveMutation): ArchiveMutationUi`（已有同名函数可扩展）并在现有测试里加 `Busy` 用例：不刷新、提示 id 为 busy 消息。验收编号 AS-05.1。

**落地**（agent:r09-fixer，2026-11-06）：

- `ArchiveManager.kt` 新增 `sealed interface ArchiveMutation { data object Busy; data class Done(val success: Boolean) }` 和扩展属性 `ArchiveMutation.succeeded`。私有包装 `withPackageOp` 改名 `mutate`，内部 `withPackageOp(packageDir, busy = Busy, alreadyHeld, block = { Done(block()) })`；`deleteArchive`、`clearAllArchives`、`deleteAppCompletely` 只改返回类型和 `= mutate(item.packageDir, packageOpHeld) {` 这一行，函数体（包括 `clearAllArchives` 里 `apks/` 的判定）未动。
- `RetentionPolicyExecutor`、`TimelineBatchOperator` 的批量删除用 `.succeeded`，与方案的 `(… as? Done)?.success == true` 等价。
- `GroupItemAdapter`：`archiveMutationUi(result, successRes, busyRes)` 返回 `ArchiveMutationUi(refreshGrid, messageRes)`；`Busy` 只 Toast 占用提示（`snapshotViewModel.batchBusyMessageRes()`），不刷新网格；清空在 `Busy` 时也不 `reloadArchives`，`onComplete()` 照常调用；完全删除把 `ui.refreshGrid` 传给 `applyDeleteAppResult`。
- 与方案的差别：仓库里没有 `archiveMutationUi` 的现有测试，新建 `ArchiveMutationUiTest`（3 条：`Busy` 不刷新且提示占用、`Done(false)` 提示删除失败、`Done(true)` 刷新并提示成功，另断言 `succeeded`）。
## r11-2 实例备份读不到 SSAID 或权限时不提示，AS-03.1 的「提示用户」只在普通单次快照上成立

状态：成立。

**观察**（作者：agent:r11-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:147`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:198`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:304`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:675`、`docs/requirements/snapshot-safety.md:27`
- 触发条件：实例备份（应用内的实例面板或外部 SDK 请求）时，root 侧读 `settings_ssaid.xml` 或权限失败，或者取不到 uid。
- 影响：`ArchiveMaker` 会把 `ssaidState` / `permissionsState` 记成 `read_failed`，但只有 `SnapshotCreator` 调用了 `snapshotWarnings` 并弹提示。`InstanceStore.backup` 只返回「已更新」，外部调用方拿到的也是成功，看不出这个槽位缺了 SSAID。实例是按账号切换的，SSAID 正是区分设备标识的关键，用户要等到以后恢复这个实例时，才会在 Toast 里看到「备份时未能读取 SSAID」，那时已经无法重新备份当时的状态。推测：批量存档时每个应用各弹一次 LONG Toast，系统按每个应用限制排队的 Toast 数，后面的提示可能被丢弃，批量结束时的汇总对话框里也没有这些警告。批量这部分没有在设备上验证。
- 修复方向：`InstanceStore.backup` 在 `validate` 里读出待提交清单后调用 `snapshotWarnings`，把警告并进返回文案，并通过 `InstanceError` 或结果字段告诉外部调用方。批量存档把每项的警告收集到 `GroupBatchArchiver` 的结果里，在完成对话框中列出。AS-03.1 的验收补上实例备份这条路径。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | 全仓只有 `SnapshotCreator.kt:266` 调用 `snapshotWarnings`（`ArchiveMaker.kt:675-678`），并在 `:304-312` 弹 Toast；`InstanceStore.backup`（`:147-200`）经同一个 `ArchiveMaker.makeSnapshot` 制作，`validate` 里读出了 pending 清单（`:198-199`）却没有看 `ssaidState` / `permissionsState`，返回值只有 `instance_updated` 一类成功文案。批量存档走 `SnapshotCreator`，每个应用各弹一次 Toast，完成对话框（`GroupBatchArchiver.finishBatch`）不汇总警告；Toast 排队被丢弃这一点作者标了推测，我也没在设备上验，不计入判定。AS-03.1 写「提示用户」没有限定路径。级别 P3 维持。 |

**方案**

- 处置：后续。实例结果要经 `instance-sdk` 契约告诉外部调用方，批量存档要改完成对话框，两者都是接口或界面改动；本轮只把 AS-03.1 的措辞收窄到事实。
- 本轮：AS-03.1 改为「备份时 SSAID 或权限读取失败，写进清单，不当成「没有」；单应用快照提示用户，实例备份与批量存档的提示见 r11-2」。
- 后续落地：`InstanceStore.backup` 的 `validate` 里对读出的 `metadata` 调 `snapshotWarnings`，非空时返回文案追加一行警告，并在 `InstanceResult`（或等价返回结构）加 `warnings: List<String>` 字段，`instance-sdk` 的 AIDL 对应加字段（追加在末尾，不动已有事务号）；`GroupBatchArchiver.Callback.onSuccess` 带上 `List<SnapshotWarning>`，`SuccessSnapshotInfo` 加字段，`showSuccessAppsDialog` 对有警告的条目加后缀。测试：`InstanceStore` 的纯函数部分补「清单带 `read_failed` 时返回文案含警告」。

**落地**（agent:batch-result-fixer，2026-11-07）：

- 告警的来源：`SnapshotWarning` 改为公开枚举；新增 `archive/make/SnapshotWarningText.kt`（`messageRes()`、`snapshotWarningsText()`、`withWarningLines()`），三处提示共用同一套文案。
- 实例备份：`InstanceStore.backup` 返回待提交清单的 `snapshotWarnings`；`create`、`update` 返回 `InstanceBackupResult(message, warnings)`，`message` 已逐行追加告警，应用内实例面板照常 Toast 这段文字。agent:commit-fixer 同时把提交流程收进 `SnapshotCommitter`，它的 `Published(warnings)` 已沿用这个返回值。
- 外部调用方：与方案的差别是 AIDL 没有改。`IInstanceControl` 只有 `String call(String)`，没有 Parcelable，结果本来就是 JSON；在 JSON 里加可选字段对旧调用方兼容，加 AIDL 方法反而多一个事务号。`InstanceProtocol.okMessage`、`operation` 加 `warnings` 参数，只在非空时写字段；`warningCodes` 把枚举显式映射成对外码 `SSAID_READ_FAILED`、`PERMISSIONS_READ_FAILED`（实例备份不卸载，`UNINSTALL_FAILED` 不对外）；网关的 `resultOperation` 挪成 `InstanceProtocol.completedOperation`，把 `warnings` 带进 `getOperation` 的终态。MCP 原样转发网关结果，无需另改。`INSTANCE.md` 与 `instance-sdk/README.md` 已写明字段和「只加 JSON 可选字段」的扩展规则。
- 批量存档：`SnapshotCreator.Callback.onSuccess` 改为 `onSuccess(warnings)`，`SnapshotCreator` 不再自己弹告警 Toast。单应用快照（`GroupItemAdapter`）没有告警时提示成功，有告警时改弹原来的「快照已保存，但：…」，不再两条 Toast 叠在一起；批量存档把告警存进 `SuccessSnapshotInfo.warnings`，完成时进度框的包名行写「N 个有告警，见成功列表」（这一行单行、从开头省略，所以文案压短；新文案 `group_batch_archive_warning_summary`，三语），成功列表条目下用错误色列出告警（`item_success_app.xml` 新增 `warningInfo`，默认隐藏，时间线批量复用该布局不受影响）。
- 测试：`ExternalAccessTest.backup_warnings_reach_the_finished_operation`（对外码映射、`completedOperation` 带出 `warnings`、无告警或失败时没有该字段）；`SnapshotSideStateTest` 新增 `instance backup message carries warning lines only when present`。
- 需求：AS-03.1 改写为三条路径各自如何提示；新增 AS-03.6（外部结果的 `warnings` 字段）。
- 未验证：三处界面提示都没有在真机上制造 SSAID 或权限读取失败来看效果；批量完成时进度框包名行在窄屏或英文下是否仍被截断，未看。
## r11-3 现行文档仍说 `AppManagerImpl` 的异常一律由 `safeCall` 换成默认值，`api` 的布尔返回清单也没有 `setPackageSsaidAsUser`

状态：成立。

**观察**（作者：agent:r11-reviewer，2026-11-06）

- 级别：P3
- 代码：`docs/architecture/root-service.md:82`、`docs/modules/api/INDEX.md:63`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:131`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:217`、`api/src/main/java/tiiehenry/android/snapshot/app/IPermissionManager.java:42`
- 触发条件：开发者按文档新写一个 `getPermissions` 或 `getPackageSsaidAsUser` 的调用方。
- 影响：r05-4 把这两个方法改成失败时抛异常，并把 root 侧的 `RemoteException` 换成能跨 Binder 的 `IllegalStateException`，因为前者在服务端抛出时调用方读到的是空回复。`root-service.md` 还写着「异常由 safeCall 换成默认值」，照这句写调用方的人会以为调用不会抛，读不到时得到空列表或 null，正好回到 r05-4 要修的「失败当成没有」。`api/INDEX.md` 的「会改系统状态的调用返回 boolean」清单也没有补上已改成 `boolean` 的 `setPackageSsaidAsUser`。
- 修复方向：`root-service.md:82` 改为写明 `getPermissions` 和 `getPackageSsaidAsUser` 失败会抛异常、不经 `safeCall`，并写出 Handler 端用 `IllegalStateException` 的原因。`api/INDEX.md:63` 的清单补上 `setPackageSsaidAsUser`，另起一句说明读取类方法失败时抛异常，返回空才表示「没有」。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `docs/architecture/root-service.md:82` 现文「未连接时抛 IllegalStateException；异常由 safeCall 换成默认值，方法返回的 false 原样传出」；`docs/modules/api/INDEX.md:63` 的布尔清单到 `resetAppOps` 为止。代码：`AppManagerImpl.kt:131-133` `getPermissions` 为 null 时抛 `IllegalStateException`，`:217-219` `getPackageSsaidAsUser` 直接 `rootService()` 调用不经 `safeCall`；`IPermissionManager.java:40-45` 两个方法的注释已写「read failure throws」「False when…」，与文档矛盾；root 侧 `SsaidManagementHandler.kt:25-27` 抛 `IllegalStateException`。两份文档都在本轮改过（`git status` 里 M），说明是改漏，不是别人的改动。级别 P3 维持。 |

**方案**

- 处置：本轮修，纯文档。
- `docs/architecture/root-service.md:82` 改为「未连接时抛 `IllegalStateException`；改状态的方法经 `safeCall` 把异常换成 `false`；读取类方法 `getPermissions`、`getPackageSsaidAsUser` 失败时抛 `IllegalStateException`（Handler 端也抛它而不是 `RemoteException`，后者在服务端抛出时调用方只读到空回复），返回空才表示「没有」」。
- `docs/modules/api/INDEX.md:63` 的清单补 `setPackageSsaidAsUser`，并加一句「`getPermissions`、`getPackageSsaidAsUser` 读不到时抛异常，不返回空列表或 null 冒充「没有」」。
- 顺手核对 `docs/modules/provider/INDEX.md` 里是否还有「safeCall 兜底全部」的说法，有就一起改。

**落地**（agent:r08-fixer，2026-11-06）：

- `docs/architecture/root-service.md` 客户端架构图里 `AppManagerImpl` 下的说明改为：未连接时抛 `IllegalStateException`；多数方法经 `safeCall` 把异常换成默认值（改状态的方法为 `false`），返回的 `false` 原样传出；`getPermissions`、`getPackageSsaidAsUser` 不经 `safeCall`，失败抛 `IllegalStateException`，返回空才表示「没有」；Handler 端抛 `IllegalStateException` 而非 `RemoteException` 的原因一并写上。与方案的差别：方案写「改状态的方法经 `safeCall` 换成 `false`」，但 `AppManagerImpl` 里 `getUsers`、`getPackageInfo`、`loadLabel`、`getPackageUid` 等读取方法也走 `safeCall`（默认空列表、null 或 -1），只写改状态的方法会让人以为其余读取都抛，所以改成「多数方法」并单独点出两个例外。
- `docs/modules/api/INDEX.md` 布尔返回清单补 `setPackageSsaidAsUser`，另加一条「`getPermissions`、`getPackageSsaidAsUser` 读不到时抛异常，不返回空列表或 null 冒充「没有」」。
- `docs/modules/provider/INDEX.md` 搜过 `safeCall`，没有「兜底全部」的说法，未改。
- 纯文档，无测试；不需要真机确认。