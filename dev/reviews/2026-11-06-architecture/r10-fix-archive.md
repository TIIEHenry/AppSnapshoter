# r10 复审：存档域

读了 r05-3、r05-4 的方案与落地记录，`SharedApks.kt`、`ArchiveMaker`、`ArchiveManager`、`MetaInfoHelper`、`MetaInfo` / `MetaPackageInfo`、`RestorePreflight`、`ArchiveRestorer`、`PermissionRestorer`、`SnapshotCreator`、`ApkInstaller`、`InstanceCatalog.referencesApk`、`InstanceStore.restore`、`GroupBatchRestorePlanner`、`AppManagerImpl`、`SsaidManagementHandler`、`PermissionManagementHandler`、`FileSystemImpl` / `FileSystemHandler.md5`、HEAD 版的锁定切换和预检，以及 `SharedApksTest`、`SnapshotSideStateTest`、`RestorePreflightTest`、`PermissionRestoreTest` 的新增用例，共 7 条。Binder 异常这一项没有发现问题：`getPermissions` / `getPackageSsaidAsUser` 去掉 `safeCall` 后，调用方只剩 `ArchiveMaker` 的元数据任务（在 `Dispatchers.Default` 上运行，异常被 `readPermissionsForSnapshot` / `readSsaidForSnapshot` 接住）；`IllegalStateException` 能经 Parcel 带回，断连时 `rootService()` 抛出的异常和 `DeadObjectException` 也被这两处接住，结果记为 `read_failed`，不会在主线程崩溃。

## r10-1 SSAID 写回失败时数据已覆盖却不写恢复记录，「自上次恢复以来」批量恢复会反复覆盖该应用的新数据

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:87-103`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:291-292`、`:403-406`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorePlanner.kt:100-104`；`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:117-124`；`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:30-58`
- 触发条件：快照清单里有非空 `ssaid`（新快照 `ssaidState=saved`，或旧快照本来就有值），恢复时 `setPackageSsaidAsUser` 返回 false。返回 false 的情况包括：Root 侧 `SettingsStateApi26/31` 的隐藏构造或 `insertSettingLocked` 在该 ROM 上抛异常（同一台设备上每次都会失败；跨 Android 版本把 A 机快照恢复到 B 机时更容易遇到），取不到 uid，Binder 断连。
- 影响：数据项和权限都已经写完，`PermissionRestorer` 才在最后抛出，所以 `RestoreRecordWriter.onRestoreSuccess` 两条路径都不执行。`needsRestoreSinceLast` 在没有记录或记录较旧时返回 true，这个应用就一直被算进「自上次恢复以来」范围。典型场景是新机迁移：首次恢复报 SSAID 失败，用户照常使用应用；之后 Syncthing 同步来别的应用的新快照，用户再跑一次「自上次恢复以来」，这个应用会被同一份旧快照再次整包覆盖，期间产生的数据丢失，并且每轮都会重复。修复前 SSAID 失败不报错、记录照写，没有这个问题。实例恢复把同一失败折成通用的 `RESTORE_FAILED` 返回给 SDK / MCP 调用方，调用方无法区分「没动数据」和「数据已覆盖、只差 SSAID」，可能据此重试或回退。单次恢复的提示是「恢复失败: 数据已恢复，但无法写回 SSAID」，文案自相矛盾。
- 修复方向：把「数据已恢复、SSAID 未写回」作为部分成功处理：照写恢复记录，结果里带一个错误级别的告警（单次恢复用长提示或对话框，批量恢复列进错误清单但不当成「未恢复」，实例接口用单独的错误码）。另一种做法是把 SSAID 写回挪到安装之后、覆盖第一个数据项之前，写失败时数据还没动，可以按预检失败处理。AS-03.3 的措辞要随所选方案改。验收：在 `GroupBatchRestorePlanner` 或恢复编排的单测里断言 SSAID 失败后这个应用不再命中 `SINCE_LAST_RESTORE`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | 顺序核对：`ArchiveRestorer.restoreArchive`（`:275-296`）先 `restoreItems` 写完全部数据项和额外项，再 `PermissionRestorer.restorePermissions`（`:291`），成功后才 `RestoreRecordWriter.onRestoreSuccess`（`:292`）；高级恢复同形（`:402-406`）。`PermissionRestorer.kt:87-103` 在权限写完后调用 `restoreSsaid`，`setPackageSsaidAsUser` 返回 false 就抛 `IllegalStateException(archive_ssaid_restore_failed)`，异常穿过 `restoreArchive`，两处 `onRestoreSuccess` 都不执行。root 侧 `SsaidManagementHandler.kt:36-58` 把 `getSettingsState` / `insertSettingLocked` 的任何异常都折成 false，`AppManagerImpl.kt:217-223` 取不到 uid 或 Binder 异常也是 false，所以同一台 ROM 上会稳定复现。`GroupBatchRestorePlanner.needsRestoreSinceLast`（`:100-104`）没有记录即返回 true，于是每次「自上次恢复以来」都把这个应用算进去并整包覆盖；`InstanceStore.restore`（`:117-124`）把所有异常折成 `RESTORE_FAILED`。HEAD 的 `setPackageSsaidAsUser` 不返回结果、恢复照写记录，确是本轮引入。顺带发现一个同类但修复前就存在的路径：`writeArchivedPermissions`（`PermissionRestorer.kt:143-168`）在 `resetAppOps`、`setOpsMode`、grant/revoke 失败时同样在数据写完后抛出，记录也不写；方案一并覆盖。级别 P1 维持。 |

**方案**

- 处置：本轮修，是本轮唯一会反复丢数据的回归，排第一。
- 采纳「部分成功」，否决「把 SSAID 写回挪到数据项之前」：后者要在 `restoreItems` 的 APK 项和第一个数据项之间插一步，`restoreArchiveWithSelectedTypes` 还要区分是否选了 `user`/`user_de`，改动面大；而且 SSAID 不在应用数据目录里，写回顺序对数据本身没有影响。
- 第一步，与 SSAID 无关、覆盖所有「数据写完以后才失败」的路径：`restoreArchive` 和 `restoreArchiveWithSelectedTypes` 把 `RestoreRecordWriter.onRestoreSuccess` 紧跟在 `restoreItems(...)` 返回 true 之后调用（`recordRestore` 仍生效），再做权限和 SSAID。恢复记录的语义改成「这份快照的数据已经应用到设备」，批量恢复的 `SINCE_LAST_RESTORE` 不再重复覆盖；权限或 app ops 失败照旧抛出、照旧算失败，只是不再丢数据。
- 第二步，SSAID 写回失败降为告警：`PermissionRestorer.restorePermissions` 不再抛 `IllegalStateException(archive_ssaid_restore_failed)`，改为返回 `List<RestoreWarning>`（成功空表，失败 `listOf(RestoreWarning.SSAID_RESTORE_FAILED)`）；`RestoreWarning` 枚举加 `SSAID_RESTORE_FAILED`，`showRestoreSuccess` 的 `when` 映射到已有的 `R.string.archive_ssaid_restore_failed`（文案「数据已恢复，但无法写回 SSAID」放在成功提示里不再自相矛盾）；两条恢复路径把它并进 `plan.warnings` 再显示。`restoreArchiveSuspend` 走同一函数，批量恢复里这个应用算成功并带 Toast（与现有权限缺失告警一致），实例恢复返回成功文案。权限写回失败仍抛出，不变。
- 需求：AS-03.3 改为「SSAID 写回失败不阻止恢复记录，结果以告警提示用户；权限写回失败使恢复报失败，但恢复记录已写」。
- 测试：`PermissionRestoreTest` 把 `restoreSsaid` 为 false 的用例改成断言返回告警而非抛出；新增 `RestoreCompletionOrderTest`（纯函数）：把两条恢复路径里「数据项完成 → 写记录 → 附属项」的顺序抽成 `internal suspend fun completeRestore(recordRestore: Boolean, writeRecord: () -> Unit, restoreSide: suspend () -> List<RestoreWarning>): List<RestoreWarning>`，断言 `restoreSide` 抛出时 `writeRecord` 已被调用一次、异常原样传出；再用 `GroupBatchRestorePlanner.needsRestoreSinceLast` 断言写了记录（`archiveMakeTime` 等于最新快照 `makeTime`）后返回 false。验收编号 AS-03.3。
- 真机验收：找一台 `setPackageSsaidAsUser` 失败的 ROM（或临时让 root 侧返回 false），恢复后看 `RestoreRecordStore` 有记录、提示为成功加告警，再跑一次「自上次恢复以来」不含该应用。

**落地**（agent:r10-fixer，2026-11-06）：`ArchiveRestorer.kt` 新增顶层 `internal suspend fun completeRestore(recordRestore, writeRecord, restoreSide)`，`restoreArchive`（`restoreArchiveSuspend` 的批量与实例路径也经它）和 `restoreArchiveWithSelectedTypes` 在 `restoreItems` 返回 true 后经它先写 `RestoreRecordWriter.onRestoreSuccess`，再写回权限和 SSAID，返回的告警并进 `plan.warnings` 再显示。`PermissionRestorer.restorePermissions` 改为 `internal` 并返回 `List<RestoreWarning>`；`restoreSsaid` 返回告警列表，`write` 返回 false 或抛异常都得到 `SSAID_RESTORE_FAILED`。`RestoreWarning` 加 `SSAID_RESTORE_FAILED`，`showRestoreSuccess` 映射到 `archive_ssaid_restore_failed`，三语文案改为「无法写回 SSAID，未恢复 SSAID」（原文案前半句「数据已恢复」与成功提示的「但：」叠在一起读不通）。`RestoreRecordWriter` 抽出 `recordOf(archiveItem, restoredAt)` 供测试构造真实记录。权限与 app ops 写回失败照旧抛出、算失败（方案第一步只保证记录已写）。批量恢复里带 SSAID 告警的应用算成功并弹 Toast，实例恢复返回成功文案，未加新错误码。测试：`PermissionRestoreTest` 的 `failed SSAID write-back is a warning, not a failure`；新增 `RestoreCompletionOrderTest`（4 条，含 `side state failure after the data items still leaves the restore record`，用 `GroupBatchRestorePlanner.needsRestoreSinceLast` 断言写记录后返回 false）。需求 AS-03.3 已改。未做：真机验收。
## r10-2 旧版本应用改写新清单会丢掉 `apkDigest`，快照改指旧名 `{size}`，内容键 APK 失去引用后被回收

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/SharedApks.kt:26-29`、`:94-97`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/MetaPackageInfo.java:33-35`；HEAD 版 `app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemAdapter.kt:396-397`（锁定切换用旧 `MetaInfo` 类整份重写 `meta-info.json`）；HEAD 版 `app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:77-78`
- 触发条件：多台设备经 Syncthing 共享同一目录，其中一台还在跑升级前的版本。旧版本在这台设备上锁定或解锁一份新快照（fastjson2 解析时丢弃未知字段，写回时只写旧类里的字段），新清单里的 `apkDigest`、`ssaidState`、`permissionsState` 被一起抹掉。
- 影响：这份快照的 `SharedApks.stem` 退回 `{size}`。（1）`sharedApkReferencedOnDisk` 不再把它算作 `{size}-{摘要}` 的引用，新版本删除最后一份显式引用该摘要的快照时，会把 APK 删掉，删除再经 Syncthing 传到所有设备；这份快照在应用被卸载后无法重装。（2）若同版本同大小的旧 `{size}` 包存在，新版本恢复时会校验通过并安装这份内容未知的 APK，正是 r05-3 要消除的错装。（3）`permissionsState` 丢失后按旧快照处理，保护变弱但不丢数据。另外，旧版本恢复新快照时只认 `apks/{versionCode}/{size}.json`：没有旧包时，即使已安装同版本，也因声明了 `apk.json` 而预检失败；有旧包时会装上内容不同的 APK。这部分无法在旧版本里修，但需要在升级说明里写明多设备要一起升级。
- 修复方向：回收时保守处理缺少摘要的清单：没有 `apkDigest` 且版本号、大小相同的清单，同时算作引用 `{size}` 和所有 `{size}-*`。更彻底的做法是把 APK 引用写进旧版本不会改写的位置（例如快照目录里单独的引用文件），或者给清单加格式版本，让读到新格式的旧逻辑不再整份重写。在多设备同步文档里注明各设备要同时升级。验收：`SharedApksTest` 增加「同大小、无摘要的清单保留 `{size}-aa`」的用例。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `git show HEAD:…/MetaPackageInfo.java` 只有 label、packageName、versionCode、versionName、firstInstallTime、flags、lastUpdateTime、size 八个字段，没有 `apkDigest`、`ssaidState`、`permissionsState`；HEAD 的 `ArchiveItemAdapter.toggleArchiveLock`（`:389-397`）用 `MetaInfoHelper.writeToArchive(item.metaInfo, …)` 整份重写 `meta-info.json`。fastjson2 默认丢弃未知字段、不保留原文，所以旧版本锁定一次就抹掉三个新字段。新版本随后读到的清单 `apkDigest` 为 null，`SharedApks.stem`（`:26-29`）退回 `{size}`，`sharedApkReferencedOnDisk`（`:94-97`）按 `stem == "{size}"` 匹配，不再给 `{size}-{摘要}` 计数；删除最后一份显式引用它的快照时 `cleanupArchivedApks`（`ArchiveManager.kt:69-74`）会删掉这份 APK，Syncthing 再把删除传开。恢复侧 `RestorePreflight.kt:95-104` 按退回的 `{size}` 查描述文件，若同版本旧包在，就会装上内容未经确认的 APK。都成立。前提是多设备混跑新旧版本，级别 P2 维持。 |

**方案**

- 处置：回收侧的保守匹配本轮修（一行判断加一个用例）；清单格式版本或独立引用文件后续（进入加固计划，和 r05-2「锁定切换原子重写」一起设计，因为两者都要动清单写入路径）；多设备升级说明本轮写进文档。
- 本轮：`sharedApkReferencedOnDisk` 的 `Read` 分支改为 `pkg.versionCode == versionCode && (SharedApks.stem(pkg) == stem || (pkg.apkDigest.isNullOrBlank() && stem.startsWith("${pkg.size}-")))`，即没有摘要的清单同时引用 `{size}` 和所有 `{size}-*`。代价是只要包目录里还有一份旧版本留下的同版本同大小清单，内容键 APK 就不回收；这比误删安全，且旧清单会随保留策略逐渐消失。`SharedApksTest` 加「同版本同大小、无摘要的清单保留 `123-aa`」和「不同大小的无摘要清单不保留 `123-aa`」两条，验收编号 AS-02.2。
- 本轮：`docs/systems/snapshot/INDEX.md` 多设备同步一节加一句「共享目录的所有设备要一起升级到带 `apkDigest` 的版本；旧版本锁定或改名新快照会抹掉清单里的 `apkDigest`、`ssaidState`、`permissionsState`」。
- 后续：清单加 `formatVersion`，旧逻辑读到更高版本时拒绝整份重写（这部分只能在下一个版本生效，所以越早进清单越好）；或把锁定状态挪出 `meta-info.json`（r05-2 的方向），让高频改写的字段不再碰共享清单。
- 不采纳：把 APK 引用写进快照目录里单独的引用文件。它解决的只是回收，恢复侧仍要靠清单里的摘要，多一份要同步的文件而问题没少。

**落地**（agent:r10-fixer，2026-11-06）：`SharedApks.kt` 的 `sharedApkReferencedOnDisk` 在 `Read` 分支按方案改为 `pkg.versionCode == versionCode && (stem(pkg) == stem || (pkg.apkDigest.isNullOrBlank() && stem.startsWith("${pkg.size}-")))`。`SharedApksTest` 原用例「legacy manifest references only the bare size name」改为 `manifest without digest of the same version and size keeps content-keyed APKs too`，新增 `manifest without digest of another size or version does not keep content-keyed APKs`。`docs/systems/snapshot/INDEX.md` 加「多设备共享目录要一起升级」一段（同时写了 r10-4 的「第一次勾 APK 的快照之前仅数据快照不能独立重装」）；AS-02.1 收窄为「恢复时只找 `{size}`」，AS-02.2 写明回收时的保守匹配。未做：清单 `formatVersion` 或把锁定状态挪出清单（后续，和 r05-2 一起）。

**落地（余项）**（agent:storage-fixer，2026-11-07）：和 r05-2 一起做，决策见 [快照清单的格式版本与原子更新](../../../docs/decisions/snapshot-manifest-format-version.md)。`MetaInfo` 加 `formatVersion`，`MetaInfoHelper.writePendingMetaInfo` 写 `SnapshotManifests.FORMAT_VERSION = 1`，旧清单缺省为 0。改写经 `SnapshotManifests.update`，直接改原始 JSON 对象里的目标键，其余键（包括本版本不认识的）原样写回，不再经 `MetaInfo` 整份序列化。读到 `formatVersion` 高于本版本的清单时只读不写，没有选「只改已知字段并保留未知字段」：保留未知字段只能保证字段不丢，不能保证新版本可能加的跨字段约束（例如整体校验值、`locked` 挪位）仍然成立，改坏的清单还会被同步到所有设备；拒绝写的代价只是落后的设备锁不了新快照，提示里说明了原因。锁定状态留在清单里，没有挪成标记文件：旧版本看不到标记文件，会按保留策略删掉新设备上锁定的快照。`docs/systems/snapshot/INDEX.md` 多设备一段补了从本版本起的行为，`storage.md` 新增「清单的格式版本与改写」。`SnapshotManifestsTest` 的 `locking patches only the flag and keeps fields this version does not model`、`manifest of a newer format is never rewritten`、`manifest without a format version stays version 0 after an update`、`new manifests carry the current format version` 覆盖，需求 AS-29.2。早于本版本的设备仍会整份重写，多设备仍要一起升级。
## r10-3 「列目录失败按引用处理」在真实文件系统上不生效：`listDir` 失败返回空表，`fileType` 失败返回不存在

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/SharedApks.kt:79-83`、`:104-107`；`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:30-35`、`:48-52`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:52-58`、`:107-114`；`app/src/test/java/tiiehenry/android/app/snapshot/archive/SharedApksTest.kt:99-101`
- 触发条件：回收时列 `{packageDir}` 失败，或逐项 `fileType` 失败。`FileSystemImpl.listDir` 在 `File.list()` 返回 null 时给出空表，不抛异常；`fileType` 依赖远端 `exists()`，远端出错时 libsu 的远程文件返回 false，于是得到 `TYPE_NONE`，`readSnapshotManifest` 把它当成 `NotSnapshot`。根服务短暂断连后重连、远端 IO 错误时都可能出现。清空全部存档时，第二次 `listDir(packageDir)` 失败同样会得到「没有剩余快照」。
- 影响：`sharedApkReferencedOnDisk` 的 `try/catch` 只防得住抛异常的 `entries`，真实实现从不抛异常，所以只要列目录或判类型失败，而随后对 `apks/{versionCode}` 的列目录和删除成功，仍被磁盘快照引用的 APK 就会被删掉；清空全部存档则会删除整个 `apks/`。`SharedApksTest` 的「listing failure keeps the APK」注入的是一个抛异常的 lambda，给了这项保护已生效的错觉。AS-02.2 和快照系统文档里「任一清单读不到都保留」的说法依赖这一点。
- 修复方向：回收前先校验列表本身：`{packageDir}` 的列表里必须含有 `apks`（马上要从它里面删文件，它肯定存在），否则按失败处理；逐项判类型得到 `TYPE_NONE` 时也按读不到处理（刚列出来的条目不该不存在）。长期做法是在 `IFileSystem` 里增加能区分「空目录」和「列目录失败」的接口。验收：用假文件系统模拟 `listDir` 返回空表、`fileType` 返回 `TYPE_NONE`，断言 APK 文件保留。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `FileSystemImpl.listDir`（`:48-52`）是 `file.list()?.toMutableList() ?: mutableListOf()`，libsu 的远程 `File.list()` 在 Binder 失败时返回 null，于是「列不到」和「空目录」都成空表，不抛异常；`fileType`（`:30-46`）先 `exists()`，远程失败返回 false 即 `TYPE_NONE`，只有本地异常才到 `TYPE_OTHER`。`readSnapshotManifest`（`SharedApks.kt:103-117`）把 `TYPE_NONE` 当 `NotSnapshot`（不引用），只把 `TYPE_OTHER` 当 `Unreadable`。`sharedApkReferencedOnDisk`（`:79-83`）的 try/catch 对这两种返回值无效，`SharedApksTest.kt:99-101` 注入的是抛异常的 lambda，所以用例通过不代表真实实现受保护。`clearAllArchives`（`ArchiveManager.kt:108-113`）第二次 `listDir(packageDir)` 空表时 `none { … }` 为 true，会接着删 `apks/`。唯一的缓和是 `listDir` 之前的 `manager()` 若服务未绑定会抛，但「已绑定、单次调用失败」正是作者说的场景。级别 P2 维持。 |

**方案**

- 处置：本轮修。它直接决定 AS-02.2「任一清单缺失、读不到或解析失败时保留 APK」是否成立，改动只在两个纯函数和一个条件里。
- `sharedApkReferencedOnDisk` 加参数 `mustContain: String = SharedApks.DIR_NAME`：`names` 不含它即返回 true（马上要从 `apks/` 里删文件，列表里却没有 `apks`，只能是列目录失败或目录结构异常，两者都该保留）。
- `readSnapshotManifest`：`IFileType.TYPE_NONE` 从 `NotSnapshot` 挪到 `Unreadable`（刚列出来的名字不该不存在；真被 Syncthing 同时删掉时多保留一次 APK 无害）；`TYPE_FILE` 仍是 `NotSnapshot`（图标文件）。
- `clearAllArchives`：删 `apks/` 的条件里把第二次 `fs.listDir(item.packageDir)` 的结果先存成 `remaining`，要求 `SharedApks.DIR_NAME in remaining` 且其余条目都是保留项；空表不再满足条件。
- 测试（`SharedApksTest`）：「列表为空保留 APK」「列表缺 `apks` 保留 APK」「条目类型为 `TYPE_NONE` 保留 APK」，后者用一个假 `IFileSystem`（已有 `BatchTestFixtures` 之类的替身可借）跑 `readSnapshotManifest`；`ArchiveManager` 的清空条件抽成 `internal fun sharedApksRemovable(remaining: List<String>, isKept: (String) -> Boolean): Boolean` 并加用例。验收编号 AS-02.2。
- 后续：`IFileSystem` 增加能区分失败和空的 `listDirOrNull`，`FileSystemImpl` 直接透传 libsu 的 null；本轮不动 `api`，避免再改六个实现。

**落地**（agent:r10-fixer，2026-11-06）：`sharedApkReferencedOnDisk` 加参数 `mustContain: String = SharedApks.DIR_NAME`，列表不含它即返回 true；`readSnapshotManifest` 把 `TYPE_NONE` 归为 `Unreadable`，只有 `TYPE_FILE` 是 `NotSnapshot`。`ArchiveManager.clearAllArchives` 删 `apks/` 的条件抽成 `internal fun sharedApksRemovable(remaining, isKept)`：重新列出的包目录必须含 `apks` 且全部是保留项。方案外多改一处同类问题：`cleanupArchivedApks` 末尾原来「`listDir(apkDir)` 为空就 `delete(apkDir)`」，而 `FileSystemImpl.delete` 递归删除，列目录失败时会删掉整个 `apks/{versionCode}`；改为只有第一次列表非空且只含本 stem 的文件、删完后再列为空，才删版本目录。测试（`SharedApksTest`）：`empty listing keeps the APK`、`listing without the apks directory keeps the APK`、`entry reported as missing right after listing keeps the APK`（借 `BatchTestStubFileSystem` 委托出 `fileType` 返回 `TYPE_NONE` 的替身）、`plain file next to snapshots is not a snapshot`、`clear-all removes apks only when the relisting shows apks and nothing else to keep out`；已有用例的默认列表补上 `apks`。`cleanupArchivedApks` 的版本目录条件没有抽纯函数、没有单测。未做：`listDirOrNull`（后续）。

## r10-4 不含 APK 的新快照只认 `{size}-{摘要}`，应用卸载后无法再借旧的 `{size}` 包重装，比升级前退步

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:126-133`、`:433`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:95-104`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:249-270`
- 触发条件：配置里没勾 APK（例如日常只备份数据），包目录里只有旧版本留下的 `apks/{versionCode}/{size}`，还没有任何一份勾了 APK 的新快照。升级后制作的数据快照会写入 `apkDigest`，应用被卸载或版本变化后恢复（`needInstallApk = true`）时，预检查找 `{size}-{摘要}.json`。
- 影响：升级前这种快照能借同包旧快照的 APK 重装，升级后预检报「存档不完整或校验失败」，用户往往要到换机或误卸载时才发现最近的快照都装不回应用。预检失败不改写数据，但能恢复的只剩旧快照。另外，算不出摘要时 `apkDigest` 为 null，这类快照又退回引用 `{size}`，和「新代码不复用旧名」的说法不一致。
- 修复方向：备份时若不含 APK，且 `{size}-{摘要}` 不存在，就提示用户这份快照无法独立重装应用（或者自动补存一份内容键 APK）。恢复时若内容键包缺失而旧包存在，询问用户是否用内容未经确认的旧包。验收：在 `RestorePreflightTest` 里固定所选行为。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `ArchiveMaker.kt:126-133` 对每次快照都算 `apkDigest` 并在 `:433` 写进清单，与是否勾 APK 无关（注释也写明是为了「不含 APK 的快照也能装同内容的共享 APK」）；`RestorePreflight.kt:95-104` 在 `needInstallApk` 时按 `SharedApks.descriptorName(packageInfo)` 即 `{size}-{摘要}.json` 读描述文件，找不到抛 `ArchiveValidationException`，没有退回 `{size}` 的分支；`ArchiveRestorer.kt:249-270` 在应用未安装或版本不同时 `needInstallApk = true`。所以升级后只做数据快照的用户，在卸载或换机后，新快照全部预检失败，只有旧快照能装回。退步属实，但有绕路：先恢复一份旧快照装上 APK，再恢复新快照的数据（已安装且版本相同时跳过安装）。「算不出摘要时退回引用 `{size}`」也属实（`stem` 对 null 返回 `{size}`），这是有意的兜底，和 AS-02.1 「没有摘要的清单只引用 `{size}`」一致，只是 r05-3 落地记录里「新代码不复用旧名」说得太满。级别 P2 维持。 |

**方案**

- 处置：后续。不丢数据、不错装，有绕路；要在「自动补存一份 APK（多占空间、多花时间）」「备份时提示」「恢复时允许用户选用内容未确认的旧包」之间做产品决定。已登记为待处理项 [不含 APK 的新快照在应用卸载后装不回应用](../../inbox/product/apk-less-snapshot-reinstall.md)。
- 我的建议是自动补存：备份时若 APK 项未勾选、`apkDigest` 非空且 `apks/{versionCode}/{size}-{摘要}.json` 不存在，就把 APK 项加入本次 `realCompressItems`，日志写明原因；每个版本只会发生一次，用户无需理解「内容键」。恢复侧不提供用旧包的选项，保持 AS-02.1 的边界。
- 本轮：r05-3 落地记录里「新代码不复用旧名」补一句「摘要算不出时仍写 `{size}`，这类快照退回旧行为」，并在 `docs/systems/snapshot/INDEX.md` 的升级说明里写「升级后第一次勾 APK 的快照之前，仅数据快照不能独立重装应用」。
- 验收（落地时）：`RestorePreflightTest` 固定「无摘要清单找 `{size}`、有摘要清单只找 `{size}-{摘要}`」已有；新增 `ArchiveMaker` 侧的纯函数 `shouldStoreApkForDigest(apkSelected, digest, descriptorExists)` 用例。

**落地**（agent:appinfo-fixer，2026-11-07）：只做恢复一侧的技术退路，快照时是否自动补存 APK 的产品决定未做（待处理项保持待分诊，补了一条观察）。`RestorePreflight.prepare` 新增 `allowLegacyApk`：带摘要的清单读不到 `apks/{versionCode}/{size}-{摘要}.json` 时，改读同版本目录下的 `{size}.json`（`SharedApks.legacyDescriptorName`），描述文件和载荷照常按大小和 md5 校验；两者都在时只用摘要形式。只有 `ArchiveRestorer.prepareRestore` 传 `true`，`SnapshotCommitter` 对新快照的提交前校验不走退路。内容核对放在安装前：`ApkInstaller` 解压后若载荷不是清单自己的 `{size}-{摘要}`（`SharedApks.digestToVerifyBeforeInstall`），就按已安装时的顺序（主 APK，再按分包名，`SharedApks.installedDigestOrder`）对解压出的文件逐个取 md5 算 `contentDigest`（`SharedApks.extractedDigest`），与清单的 `apkDigest` 不同或有文件取不到 md5 就以「同版本的旧安装包与这份快照记录的内容不一致，未安装」失败，不执行 `pm install`（新文案 `archive_legacy_apk_mismatch`，三份 `strings.xml` 同步）。所以 AS-02.1「摘要不同的 APK 不复用」仍成立：退路装上的一定是内容相同的包。需求 AS-02.4；测试 `RestorePreflightTest`（退回同版本 `{size}`、载荷校验失败仍失败、版本或大小不同不退、两者都在时用摘要形式；原有「提交校验不认旧名」用例保持）、`SharedApksTest`（只有非自身摘要形式的载荷需要核对、解压后摘要按分包名排序、空或抛错的 md5 使核对失败）。`docs/systems/snapshot/INDEX.md` 的升级说明同步。未做：旧名 `{size}` 的回收仍只看无摘要清单（AS-02.2），旧快照都删掉后旧包被回收，这条退路随之失效；解压出的文件名若不是 `base.apk` / `split_{名}.apk`，排序可能与安装时不同而误报不一致（只会拒装，不会错装）。真机待验：配置不勾 APK、包目录只有旧版 `{size}` 包时做一份新快照，卸载应用后用它恢复，能装回应用并恢复数据。
## r10-5 每次快照都整读一遍已安装 APK 算 md5，勾 APK 时同一份 APK 要读三遍；回收逐次扫全部清单

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:126-133`、`:194-209`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:253-262`；`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:299-311`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:52-58`
- 触发条件：任何快照，包括没勾 APK 的；大型游戏的 base 和 split 加起来可达数 GB；批量存档、批量删除或保留策略一次删除同包的多份快照。
- 影响：摘要在 `makeSnapshot` 里同步计算，经 Binder 让 Root 侧用 8 KB 缓冲整读每个 APK，这时还没有返回任务，进度框上没有进度，也无法取消，而应用在快照期间处于挂起状态，挂起时间随之拉长。勾 APK 时，复用判断还要算一遍压缩包的 md5，提交前预检再算一遍；不勾 APK 时，原来不读 APK，现在每次都整读一遍。回收在每删一份快照后都重新读全部清单（每份 2 到 3 次 `fileType` 加一次 `openFile`），批量删除同包 N 份快照时读取次数是 N 乘以 M。算摘要失败会让勾了 APK 的快照失败；Root 侧对同一批文件的压缩也会失败，所以这一点本身不算退步。
- 修复方向：按 `(路径, 大小, lastUpdateTime)` 缓存摘要（MMKV 即可），不勾 APK 时只读缓存、不现算；摘要计算放进可取消、有进度的任务。复用判断命中后，提交前预检可以不再重算 APK 压缩包的 md5。批量删除时同包只扫描一次清单。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `ArchiveMaker.kt:126-133` 在 `makeSnapshot` 同步阶段对 `publicSourceDir` 加全部 `splitPublicSourceDirs` 逐个 `fileSystem.md5`，不看 `compressItems` 是否含 APK；`FileSystemHandler.md5`（`:299-311`）是 8 KB 缓冲整读。勾 APK 时 `:194-209` 的 `payloadReusable` 再算一次压缩包 md5，提交前预检（`SnapshotCreator.kt:253-262` 一带）第三次。`cleanupArchivedApks`（`ArchiveManager.kt:47-77`）每次删除都重新 `listDir` 加逐项 `readSnapshotManifest`，`RetentionPolicyExecutor.kt:75` 和 `TimelineBatchOperator.kt:210` 逐份调用它，次数是 N×M。这是 r05-3 落地的直接代价，不是缺陷，但挂起时间变长是用户可感知的退步。级别 P3 维持。 |

**方案**

- 处置：后续，进入加固计划（性能项）。不影响正确性。
- 落地方向按作者建议：`SharedApks` 加 MMKV 缓存，键 `"$path|$size|$lastUpdateTime"`，值为 md5；`contentDigest` 先查缓存，未命中才经 root 读；不勾 APK 且缓存未命中时在后台任务里算，算完再写清单（清单已是 pending 阶段写，可以晚一点）。复用判断命中后，`SnapshotCreator` 的提交前预检对 APK 项只比对大小不重算 md5。`deleteArchive` 加一个「批量模式」重载，调用方传入已读好的清单表，`RetentionPolicyExecutor` 和时间线批删同包只扫一次。
- 验收：`SharedApksTest` 加缓存命中/失效用例；真机对一款数 GB 游戏比较勾与不勾 APK 的快照耗时。

**落地**（agent:commit-fixer，2026-11-07）：`SharedApks.installedDigest` 逐个 APK 先查 `ApkDigestCache`，键 `{路径}|{大小}|{修改时间}`（`apkFileKey`，大小或时间读不到时不缓存）；生产实现 `MmkvApkDigestCache` 放本机 MMKV（不进同步目录），超过 2000 条整份清空。与方案的差异：键用每个文件自己的大小和修改时间，不用包的 `lastUpdateTime`；不勾 APK 时缓存未命中照样现算，没有改成「只读缓存」，因为 r10-4 要求不含 APK 的快照也记下摘要。可取消：`makeSnapshot` 新增 `checkCancelled`，`installedDigest` 在每个需要现算的文件之前调用它；`SnapshotCreator` 传入「强制取消或协程已取消就抛 `SnapshotCancelledException`」，此时待提交目录已删、按未创建结束。单个文件的 md5 仍是一次阻塞的 root 调用，中途打断不了。批量删除：`ArchiveManager.deleteArchive` 增加可选的 `SharedApkReclaim`，传入时只记下被删快照的 APK 键，调用方删完后调 `reclaimSharedApks` 一次；`sharedApksReferencedOnDisk` 对多个键只列一次目录、每份清单最多读一次，全部键都已确认被引用就停止；`RetentionPolicyExecutor` 和时间线批量删除按包目录各用一个。保守规则不变（列目录失败或任一清单读不到时全部保留）。测试：`SharedApkDigestTest` 8 条（缓存命中、大小变化重算、键读不到不缓存、算失败不缓存、取消停在下一个需现算的文件前、批量检查各读一次、失败全保留、全部确认后停止）。需求 AS-28.3、AS-28.4。未做：复用命中后提交前预检跳过 APK 包的 md5；摘要计算的进度显示；真机对数 GB 游戏的耗时对比。
## r10-6 旧快照的 `permissions.json` 存在但解析失败时整份快照不能恢复，也没有跳过权限的入口

状态：收窄。

**观察**（作者：agent:r10-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:107-119`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:206-214`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:377-382`；`app/src/test/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflightTest.kt:127-132`
- 触发条件：清单没有 `permissionsState` 的旧快照，`permissions.json` 存在但内容截断、为空或是 `null`（`JSON.parseArray` 返回 null 时也抛出）。
- 影响：升级前这类快照照样恢复数据、跳过权限；现在整次恢复和勾了 `user` / `user_de` 的高级恢复都会预检失败，内部数据无法恢复，而数据项本身可能完好。AS-03.2 只写了旧快照「缺文件时告警并跳过」，没有写损坏时的处理，测试却把「旧快照损坏也失败」固定了下来。新快照写明 `saved` 时严格失败是合理的，但同样没有给用户「不恢复权限、只恢复数据」的选择。
- 修复方向：没有 `permissionsState` 的旧快照，文件损坏时和缺文件一样告警并跳过；或者在高级恢复里提供一个跳过权限的选项，让用户能绕过附属文件。在 AS-03.2 写明损坏时的行为。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 收窄 | 旧快照损坏即失败这部分成立：`RestorePreflight.kt:114-115` 对 `permissionsState == null` 调 `readPermissionsChecked`，它把 `readPermissions` 的任何异常包成 `ArchiveValidationException`（`:126-133`）；`MetaInfoHelper.readPermissions`（`:206-214`）在文件存在但 `openFile` 为 null、`parseArray` 返回 null 或抛错时都抛出。HEAD 版（`git show`）对任何失败返回空列表，所以旧快照「附属文件坏了也能恢复数据」是本轮拿掉的能力；`RestorePreflightTest.kt:127-132` 第二个断言 `permissionPlan(meta(), corrupt)` 正是把它固定下来。不成立的部分：「没有跳过权限的入口」不算缺陷——高级恢复只在勾 `user`/`user_de` 或需装 APK 时才校验权限（`ArchiveRestorer.kt:377-382`），只勾 `data`/`obb`/`media` 本来就绕过；而新快照写明 `saved` 后损坏即失败是 AS-03.2 的既定要求，作者也同意。级别 P3 维持。 |

**方案**

- 处置：本轮修（旧快照部分）。改一处分支加一条测试，去掉一个本轮引入的回归；新快照的严格行为不动；「跳过权限」选项不做。
- `RestorePreflight.prepare` 的 `null ->` 分支改为：`try { readPermissions(permissionsFile) } catch (e: Exception) { warnings += RestoreWarning.PERMISSIONS_UNREADABLE; null }`，然后 `null` 时照旧加 `PERMISSIONS_MISSING`。`RestoreWarning` 加 `PERMISSIONS_UNREADABLE`，`showRestoreSuccess` 映射到新字符串 `archive_warning_permissions_unreadable`（「旧快照的权限文件损坏，未恢复权限」），三语同步。
- `RestorePreflightTest`：`unparsable permissions file fails preflight instead of becoming an empty list` 只保留 `saved` 的断言；新增「旧快照权限文件损坏时告警并跳过」，断言 `permissions == null` 且 `warnings == [PERMISSIONS_UNREADABLE]`。验收编号 AS-03.2。
- 需求：AS-03.2 改为「清单写明已保存权限时，`permissions.json` 缺失或损坏使恢复预检失败；没有这项记录的旧快照，缺文件或损坏都告警并跳过权限」。

**落地**（agent:r10-fixer，2026-11-06）：按方案改 `RestorePreflight.prepare` 的 `null ->` 分支：直接调 `readPermissions`，抛出时加 `RestoreWarning.PERMISSIONS_UNREADABLE` 并返回 null，返回 null 时照旧加 `PERMISSIONS_MISSING`；`saved` 分支仍经 `readPermissionsChecked` 严格失败。`showRestoreSuccess` 映射到新字符串 `archive_warning_permissions_unreadable`（中文两份「旧快照的权限文件损坏，未恢复权限」，英文同义）。`RestorePreflightTest`：`unparsable permissions file fails preflight instead of becoming an empty list` 只留 `saved` 断言，新增 `legacy manifest with a corrupt permissions file restores with a warning`。AS-03.2 已改。
## r10-7 包目录里任何没有清单的目录都让该包的共享 APK 永远不回收

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/SharedApks.kt:92-93`、`:103-117`
- 触发条件：包目录里留有进程被杀后的 `.snapshot-*.pending`（压缩阶段还没写 `meta-info.pending.json`），或者两步改名之间被杀后留下的半成品，或者用户手放的其他目录。
- 影响：`readSnapshotManifest` 把它们判为 `Unreadable`，`sharedApkReferencedOnDisk` 对所有版本、所有摘要都返回 true，单个删除和保留策略再也回收不了这个包的任何 APK，只有「清空全部存档」会清掉它们。用户会看到旧快照被保留策略删掉，空间却没有释放（APK 可达数 GB），并且没有任何提示。这一点偏保守，不会丢数据。
- 修复方向：并入 r05-6 的清扫入口：在持包级锁时删除过期且没有清单的 `.snapshot-*.pending`；回收被未知目录挡住时打日志，或在存档详情里提示。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `readSnapshotManifest`（`SharedApks.kt:103-117`）对目录只认 `meta-info.json` 和 `meta-info.pending.json`，两者都没有即 `Unreadable`；`sharedApkReferencedOnDisk`（`:92-93`）对 `Unreadable` 直接返回 true，与版本号、stem 无关。所以一个被杀进程留下的 `.snapshot-*.pending`（压缩阶段尚未写 pending 清单）就让该包所有版本、所有摘要的 APK 都不回收，只有 `clearAllArchives` 还能清。设计上是故意保守（注释写明「treated as unreadable, not absent」），不丢数据、不误删，只是空间不释放且无提示。级别 P3 维持。 |

**方案**

- 处置：后续，并入 r05-6 的清扫入口，不单独修。
- 落地时：在持包级锁的清扫里删除 mtime 超过 24 小时、且没有任何清单的 `.snapshot-*.pending`；`cleanupArchivedApks` 在因 `Unreadable` 保留时打 `Log.w` 列出挡住回收的目录名；`SharedApksTest` 已有 `unparsable manifest keeps the APK`，补一条「空目录（无清单）保留」固定现状。

**落地**（agent:storage-fixer，2026-11-07）：并入 r05-6 的清扫入口 `PackageDirSweeper`，在 `reconcileInstances` 的包级锁内运行：删除目录本身和直接子项都超过 24 小时没有改动的 `.snapshot-*.pending`（不论有没有清单，修改时间读不到或在未来时不删），删除超过 24 小时的空目录，补完两步改名中断的快照。非空且没有可用清单的目录不删，清扫时记一条 `Log.w` 列出这些目录名，说明它们让该应用的共享 APK 保留；没有按方案在 `cleanupArchivedApks` 里打日志，因为 agent:commit-fixer 同时在把回收改成按包一次扫描（r10-5），日志放在清扫里不和那边交叉。「空目录保留」的现状用例写在 `PackageDirSweeperTest` 的 `manifest-less directory keeps shared APKs until the sweep removes it`（清扫前保留、清扫后可回收），没有改 `SharedApksTest`。需求 AS-30.2、AS-30.3。