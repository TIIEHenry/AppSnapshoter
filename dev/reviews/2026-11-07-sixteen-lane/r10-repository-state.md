# r10 仓库状态与应用入口

审查了 `app/src/main/java/tiiehenry/android/app/snapshot/repository/` 下全部 13 个源码文件，根下的 `SnapshotApp.kt`、`SnapshotViewModel.kt`、`SingletonViewModelFactory.kt`，以及 `app/src/test/java/tiiehenry/android/app/snapshot/repository/` 下 11 个测试，共 27 个文件；为确认调用方和数据流，另读了 `group/`、`config/`、`FileSystemImpl`、相关界面入口、`GROUP_SET.md`、`GROUP_MEMBERSHIP.md` 和 AS-05。审查开始时本路前缀内其实有他人未提交改动（`AppDataRepository.addAppsToGroup` 改走 `prepareRegistrationDirectory` 并按 `group.userId` 存图标，四个测试只加验收编号），均按改动后的活码审，未发现新问题。跳过已登记的：2026-11-06 项目审查 r06-1 至 r06-5、r05-2、r05-5；架构审查 r02-7、r04-2 至 r04-8、r09-1 剩余风险；2026-10-24 r13-1 至 r13-5。本路共发现 5 条。

## r10-1 已删除的分组集或最后一个分组再被删一次时，路径回退成全局根，带文件删除会递归删掉整个快照根目录

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-07）

- 级别：高
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:652-657`、`:664`、`:670`、`:1282-1289`、`:1294`；`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotViewModel.kt:229`；`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupSetConfig.kt:32-35`
- 症状：在分组集设置里选任一删除档位后，面板立即关闭，没有进度也没有结果回调（`GroupSetSettingFragment.kt:200-218`）；集标题要等目录删除和全部分组重扫完才从列表消失，期间可以长按标题重开设置再删一次，因为 `GroupSetSettingFragment.kt:61-64` 只按 `groupSetList.value` 判断集是否还在。第二次请求排在 `loadGroupsMutex` 后面执行，这时第一次已经把集移出 `loadedSets` 并 `clearLocal()` 清空它的 MMKV，`SnapGroupSet(setId).path` 回退成全局根 `/storage/emulated/0/Android/snapshot`。第二次选「删除目录」时，`fileSystem.delete(set.path)` 递归删掉整个全局根；README 写明这个目录默认同时存放全局配置、应用配置和快照存档，并让用户把它整个交给 Syncthing，删除会同步到其他设备。第二次选「移除集和分组登记」时，全局根下的全部分组被注销并清空 MMKV。删除最后一个分组也一样：第一次删完 `loadedGroups` 为空，`ifEmpty { currentGroups }` 取到 `SnapshotViewModel.kt:229` 传进来的界面旧实例（`GroupSettingFragment.kt:240` 同样只看 `groupList.value`），它的 MMKV 已在 `:1294` 被清空，`group.path` 也是全局根，第二次「删除组配置及关联文件」会删整个全局根。
- 原因：按 ID 的写入口在锁内不确认 ID 是否仍然登记：集找不到就 `?: SnapGroupSet(setId)` 现建，分组在 `loadedGroups` 为空时退回调用方传来的 `currentGroups`。`GroupSetConfig.rootPath` 和 `GroupConfig.rootPath` 在 MMKV 没有路径时返回全局根（`GroupSetConfig.kt:32-35`、`GroupConfig.kt:32-36`），已注销 ID 的 MMKV 恰好已被清空，所以必然解析到全局根；`FileSystemImpl.delete` 是递归删除（`FileSystemImpl.kt:94-110`）。同样的回退还出现在 `refreshGroupSet`（`:620-622`，把全局根当集扫描并往里写 `groupset.json`）、`upgradeEmptyGroupToSet`（`:930-946`，设置页要等回调才关，升级按钮可再点，会在全局根建集）、`saveGroupSetOrder`（`:787-790`）、`updateGroupSetPath`（`:882-883`）和 `updateGroupPath`（`:813-814`）。
- 方向：按 ID 的入口在锁内先确认 ID 仍在 `GlobalConfig.groupSetIds` / `GlobalConfig.groups` 里且存有自己的 `rootPath`，否则直接返回失败，不现建实例，也不拿 `currentGroups` 兜底。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v10-verifier | 成立 | 活码与描述一致。集：`AppDataRepository.kt:652-653` 在 `loadedSets` 里找不到时 `?: SnapGroupSet(setId)` 现建，`:664` 传入的 `fileSystem.delete(set.path)` 在 `GroupSetDeletion.kt:25-26` 先于任何登记检查执行；第一次删除已在 `:667-670` 把 `s:` 移出 `archiveRoots` 并 `clearLocal()`（`ConfigPrefs.kt:44-45` 即 `mmkv.clearAll()`），新实例读不到 `rootPath`，`GroupSetConfig.kt:32-35` 回退到 `SnapshotApp.kt:40-41` 的 `/storage/emulated/0/Android/snapshot`，`FileSystemImpl.kt:94-110` 不设路径保护直接递归删除。分组：`:1282` 在 `loadedGroups` 为空时取 `SnapshotViewModel.kt:229` 传入的界面旧实例，它的 MMKV 已在 `:1294` 清空，`GroupConfig.kt:32-36` 同样回退全局根，`GroupRemoval.kt:10` 直接删除。触发条件成立：`GroupSetSettingFragment.kt:198-219` 三个档位都立即 `dismiss()` 且不传回调，`:61-64` 与 `GroupSettingFragment.kt:240` 只看 LiveData，而 `groupList`、`groupSetList` 只在 `reloadGroupsLocked` 末尾（`:287-291`）更新，删除和整轮重扫期间标题一直可长按重开；`loadGroupsMutex` 是公平锁，只把第二次请求排到第一次之后执行，恰好让它看到已注销的状态，挡不住；锁若正被 `onResume`（`LauncherFragment.kt:229-231`）触发的重载占着，窗口更长。`README.md:71`、`:77` 确认全局根同时放全局配置、应用配置和默认存档，并整目录交给 Syncthing。其余回退也都在：`:620-621`、`:787-788`、`:813-814`、`:882-883`、`:930-931`；升级按钮所在的分组设置要等回调才关（`GroupSettingFragment.kt:121-133`），可重复确认。已有记录没有覆盖：[2026-10-24 r11-3 的方案](../2026-10-24/review-2026-10-24-r11-config-plan.md) 只保证 `clearLocal` 后同一实例的 `save` 不写全局根，并明确保留缺键回退全局根的规则。级别维持高。 |

**方案**

- 问题类：按 ID 的仓库写入口不在锁内核实 ID 仍登记，失效 ID 经「MMKV 缺 `rootPath` 回退全局根」解析成全局根，删除、扫描和保存都落到全局根上。
- 不变量：`loadGroupsMutex` 内，按 `setId` / `groupId` 读写或删除磁盘的入口只作用于锁内仍在 `GlobalConfig.groupSetIds` / `GlobalConfig.groups` 里的 ID，实例只从 `loadedSets` / `loadedGroups` 取，分组集还须在 MMKV 里存有非空 `rootPath`；不满足时不碰文件、不改登记，向调用方返回失败，也不拿调用方传来的 `currentGroups` 兜底。任何递归删除的目标规范化后不得等于全局根，也不得是全局根的上级目录。
- 改动：`GroupSetConfig` 加只读的 `hasStoredRootPath`（`KEY_ROOT_PATH` 非空白）；`AppDataRepository` 加锁内私有解析（如 `registeredSetLocked(setId)`、`registeredGroupLocked(groupId)`），`deleteGroupSet`、`deleteGroup`、`refreshGroupSet`、`saveGroupSetOrder`、`updateGroupSetPath`、`updateGroupPath`、`upgradeEmptyGroupToSet`、`addAppsToGroup` 改用它，找不到时走各自已有的失败结果；删掉 `deleteGroup`、`addAppsToGroup` 的 `currentGroups` 参数，以及 `SnapshotViewModel` 里传 `groupList.value` 的两处；`removeRegisteredGroup` 和 `planGroupSetDeletion` 调用删除回调之前加纯函数检查（如 `isSafeDeletionTarget(path, globalRoot)`），拒绝全局根及其上级。
- 不改：`GroupConfig.rootPath`、`GroupSetConfig.rootPath` 缺键回退全局根的规则（2026-10-24 r11-3 明确保留，`GroupConfigTest`、`GroupSetConfigTest` 的 `blank rootPath reads and writes the global root like a missing key` 守着）；`FileSystemImpl.delete` 的递归语义；三个删除档位的登记语义和对话框文案；`DELETE_FILES` 先删目录、成功后才注销的顺序（2026-10-24 r13-3）。
- 验证：`GroupSetDeletionTest`、`GroupRemovalTest`、`GroupConfigTest`、`GroupSetConfigTest` 现有用例保持通过。新增纯函数用例：ID 不在登记表，或分组集在登记表但没有存储的 `rootPath` 时，解析返回空，删除回调调用次数为 0；`isSafeDeletionTarget` 对全局根、全局根的上级、带尾斜杠或 `..` 的同义路径返回 false，对全局根下的子目录返回 true；`removeRegisteredGroup` 遇到不安全路径时不调用删除、保留登记。真机：在全局根下放一个测试分组集和 `app_configs/`，对该集选「删除目录」后立刻长按标题再选一次，第二次无效果，全局根和 `app_configs/` 仍在；只剩一个分组时连做两次「删除组配置及关联文件」，只删掉该分组目录；在分组设置里连续确认两次「升级为分组集」，全局根下不出现 `groupset.json`。

**落地**（agent:repo-delete-fixer，2026-11-12）：锁内用 `registeredGroupLocked` / `registeredSetLocked`。分组要同时在 `GlobalConfig.groups` 和 `loadedGroups`；分组集还要 `GroupSetConfig.hasStoredRootPath`。找不到则走失败，不新建 `SnapGroup` / `SnapGroupSet`，也不用调用方传来的列表兜底。`deleteGroup`、`addAppsToGroup` 去掉 `currentGroups`。`SnapshotViewModel` 不再传 `groupList.value`；`deleteGroup` 增加可选 `DeleteOutcome` 回调，现有无回调调用仍能编过。删除回调之前 `isSafeDeletionTarget` 拒绝全局根、其上级、尾斜杠和 `..`。`refreshGroupSet`、`saveGroupSetOrder`、`updateGroupSetPath`、`updateGroupPath`、`upgradeEmptyGroupToSet` 同样先解析登记。`GroupRemovalTest`、`GroupSetDeletionTest` 补了不安全路径和登记解析，验收编号 AS-65，未跑。建议 AS-65：未登记或集没有存储的 `rootPath` 时，删除、刷新、改路径、排序和升级不得落到全局根；递归删除不得以全局根或其上级为目标。未写入 `snapshot-safety.md`。`isPathOccupiedByGroup` / `isPathOccupiedBySet` 仍会为占用检查构造 `SnapGroup(id)` / `SnapGroupSet(id)`，缺键时仍读到全局根回退，不用作删除目标。`GroupConfig.rootPath` 缺键回退未改。

## r10-2 仓库一直复用缓存的分组和分组集实例，同步进来的配置文件从不重读，刷新分组集等写路径会用旧内存覆盖其他设备的改动

状态：重复。

**观察**（作者：agent:r10-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:260-272`、`:595-596`、`:620-622`、`:838`、`:1085-1086`、`:1229-1238`；`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupSetConfig.kt:98-109`
- 症状：设备 B 改了分组集名称、集内顺序或颜色，或者改了某分组的快照项、排除规则、动作和锁定列表，经 Syncthing 同步到设备 A。A 的进程只要没重启，界面一直显示旧值；用户按 `GROUP_SET.md:634` 的说法在 A 上点该集的「刷新」，`refreshGroupSet` 用缓存实例算出 `groupOrder` 后 `set.save()`，把旧的 `name`、`accentColor` 和顺序整份写回 `groupset.json`，再同步回 B，B 的修改在两台设备上都丢了。分组同理：A 上移动应用、切换成员模式或保存分组设置时，`config.save()` 把四份配置整份写回。锁定列表被回退后，重新加载该分组的设备上 `ArchiveMaker.kt:400` 不再跳过「存档后卸载」，原本锁住的应用会在下次快照后被卸载。
- 原因：`reloadGroupsLocked` 复用 `loadedGroups` / `loadedSets` 里的实例（`:260-272`），它们的 `GroupConfig` / `GroupSetConfig` 只在构造和改路径时 `load()`（`GroupConfig.kt:76-78`、`:134-141`，`GroupSetConfig.kt:78-80`、`:102-104`）。仓库没有一条路径在读改写前重读文件：`refreshGroupSet` 经 `discoverGroupsLocked` 的 `:595-596`、`saveGroupSetOrder`（`:789-790`）、`updateGroupSetPath`（`:903`）、`appendBasenameToSetOrder`（`:1338`）、`updateGroupPath`（`:838`）、`setMembershipMode`（`:1085-1086`）、`finalizeMoveMetadata`（`:1229-1238`）都直接保存缓存里的对象。只有分组卡片的 `refreshGroup`（`:182-184`）会新建实例，分组集没有对应入口。`docs/guides/getting-started/syncthing.md:32` 写的是「之后的配置变更会通过 JSON 文件同步」。与 2026-11-06 架构审查 r04-5（复用实例导致并发遍历）和项目审查 r05-2（同一设备上被替换的旧实例写回）同源；这里是当前实例本身过期的跨设备情形，两条的方案和落地都没有覆盖。
- 方向：分组集刷新和仓库里所有读改写配置的路径，修改前先从磁盘重载对应配置（或像 `refreshGroup` 一样新建实例），再改再存。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v10-verifier | 重复 | 与本轮 r08-1 是同一个缺陷。活码确认复用和整份写回都在：`AppDataRepository.kt:260-272` 每轮复用 `loadedGroups`、`loadedSets` 里的实例；`GroupConfig.load()` 只在构造（`GroupConfig.kt:76-78`）、改路径（`:37-42`）和写前发现路径变了（`:134-137`）时调用，`GroupSetConfig.load()` 同样只在构造、改路径和 `save()` 发现路径变了时调用（`GroupSetConfig.kt:78-80`、`:37-43`、`:102-104`）；`refreshGroupSet`（`:620-622`）经 `discoverGroupsLocked` 以内存 `groupOrder` 为底并 `set.save()`（`:595-596`），把内存里的 `name`、`groupOrder`、`accentColor`（`GroupSetConfigData.java:13-18`）整份写回。r08-1 的观察已经写了这些（复用实例 `:260-272`、刷新集 `:620-622`、发现 `:595-596`、锁定列表回退与 `ArchiveMaker.kt:400`）。r10-2 多列的 `saveGroupSetOrder`（`:789-790`）、`updateGroupSetPath`（`:903`）、`appendBasenameToSetOrder`（`:1338`）、`updateGroupPath`（`:838`）、`setMembershipMode`（`:1086`）、`finalizeMoveMetadata`（`:1231`、`:1233`、`:1238`）只是 `GroupSetConfig.save()`、`GroupConfig.save()` 和 `removeFromLockedList()` 的另外几个调用方；r08-1 的原因正落在这几个函数不比对磁盘就整份写回（`GroupConfig.kt:134-151`、`:183-189`，`GroupSetConfig.kt:98-109`），它的方向在这些函数上落地就覆盖全部调用方，r08-1 还多覆盖 `AppConfig` 和快照读到旧配置。没有 r08-1 覆盖不到的写路径。 |

**落地**（agent:repo-delete-fixer，2026-11-12）：未单独改：与 r08-1 同一缺陷，写入路径按 r08-1 的入口一起改。

## r10-3 带文件删除分组或分组集时绕过 PackageOpGuard，能删掉正在恢复、快照或切换实例的包目录

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:1281-1289`、`:651-665`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:207-216`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/groupset/GroupSetHeaderBinder.kt:50-56`
- 症状：单次恢复或单应用快照进行中，进度框随深色模式、语言切换重建 Activity 而消失（与 2026-11-06 r09-1 相同的触发），或者外部调用方经 `InstanceGateway` 正在切换某分组里的实例，这时用户在存档页删除该分组（「删除组配置及关联文件」）或它所在的分组集（「删除目录」）。递归删除立刻删掉恢复还没读到的数据项归档或实例槽，恢复在改写起点之后中途失败，目标应用停在部分恢复的状态；进行中的快照和实例备份也随之失败。分组集设置入口连 `isBatchRunning` 都不看（`GroupSetHeaderBinder.kt:50-56`），分组设置也只在全局批处理时禁用（`GroupActionsController.kt:56-61`）。
- 原因：AS-05.1 要求删除类操作与同一存档目录的快照、恢复互斥（`docs/requirements/snapshot-safety.md:46`），`ArchiveManager` 的删除入口都经 `withPackageOp`（`ArchiveManager.kt:207-216`）。`deleteGroup`（`:1281-1289`）和 `deleteGroupSet`（`:651-665`）删除的是包含多个包目录的整棵目录，却既不查 `isGlobalBatchRunning()`，也不查或占用其下任何包目录，`PackageOpGuard` 对这两条路径不起作用。
- 方向：带文件删除前在锁内检查全局批处理和该目录下各包目录的占用，有占用就返回忙，删除期间占住这些目录。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v10-verifier | 成立 | 活码与描述一致。`deleteGroup`（`AppDataRepository.kt:1271-1310`）和 `deleteGroupSet`（`:642-680`）全程不碰 `packageOpGuard`：不查全局批处理，也不查、不占其下任何包目录；同文件的 `uninstallInstalledApp`（`:214`）、`addAppsToGroup`（`:983`）和 `moveAppBetweenGroupsLocked`（`:1172-1181`）都查或取锁，`ArchiveManager` 的三个删除入口都经 `mutate` 进 `withPackageOp`（`ArchiveManager.kt:207-216`）。`docs/requirements/snapshot-safety.md:46`（AS-05.1）要求单次恢复与同一存档目录的删除互斥、删除类操作取目录键。界面也没有补上：`GroupSetHeaderBinder.kt:50-56` 的长按和调节按钮不看批处理状态（`GroupsAdapter.kt:160-167` 只传 `collapseEnabled`），`GroupActionsController.kt:56-61` 只在 `isBatchRunning` 时拦分组设置；单次恢复、单应用快照和 `InstanceStore.guarded`（`InstanceStore.kt:411-415`）只占包级锁，不置全局标志。进度框随 Activity 重建消失这一触发已由 [r09-1](../2026-11-06-architecture/r09-fix-locks.md) 核实；外部切换实例不需要重建。另有更直接的触发：分组批处理进行中 Activity 重建后 `isBatchRunning` 仍为真，集标题照样能打开设置选「删除目录」。已打开的归档流在 unlink 后还能读完，但后续数据项、共享 APK 和实例槽的文件会消失，结果与描述相同。2026-11-06 架构审查 r05-1、r09-1 的落地只覆盖 `ArchiveManager` 的删除入口、单次恢复、锁定和重命名，没有涉及分组和分组集删除，不算已知。级别维持中。 |

**方案**

- 问题类：删除整棵分组目录或分组集目录的仓库入口不经 `PackageOpGuard`，与目录内各包的快照、恢复、实例操作和批处理不互斥。
- 不变量：带文件删除分组或分组集时，全局批处理不在进行，被删目录下没有任何包目录被占用，并且删除期间这棵目录下不能再取到包级锁；任一条件不满足就整次不删、不改登记，返回「忙」并按 `busyMessageRes()` 提示，不报删除失败（AS-05.1）。只移除登记的档位不受影响。
- 改动：`PackageOpGuard` 加子树占用：`tryBeginTree(rootDir)` 在同一个 `synchronized` 里，全局批进行中、已有目录键落在 `rootDir` 之下或已有子树与之重叠时返回 false，否则登记；`tryBeginPackageOp`、`tryBeginPackageOpWhileBatch` 遇到目录落在已登记子树下也返回 false；`tryBeginGlobalBatch` 在有子树占用时拒绝；`endTree(rootDir)` 释放。前缀按规范化路径加分隔符比较。`AppDataRepository.deleteGroup`（`deleteFiles = true`）和 `deleteGroupSet`（`DELETE_FILES`）删除前取子树，删除和注销完成后在 `finally` 里同步释放。`deleteGroup` 的回调改成带结果（成功、失败、忙），`deleteGroupSet` 的 `Boolean` 回调同样扩成三态，`GroupSettingFragment`、`GroupSetSettingFragment` 按结果提示。`GroupSetHeaderBinder` 的长按和调节按钮在批处理进行中与分组卡片一样不响应，作为界面兜底。
- 不改：没有子树占用时，目录键、应用键的取放语义和 `withPackageOp` 签名不变；`ArchiveManager` 的三个删除入口；只移除登记的档位（`deleteFiles = false`、`SET_ONLY`、`SET_AND_GROUPS`）；`DELETE_FILES` 先删目录、成功后才注销的顺序。
- 验证：`PackageOpGuardLockTest` 现有用例保持通过，新增子树用例：子树被占时其下目录 `tryBeginPackageOp` 返回 false，前缀相同的兄弟目录（`/a/b` 与 `/a/bc`）不受影响；其下已有包目录被占或全局批进行中时 `tryBeginTree` 返回 false 且不残留登记；子树被占时 `tryBeginGlobalBatch` 返回 false；`endTree` 后全部恢复。把删除前的取锁和释放抽成纯函数，在 `GroupRemovalTest`、`GroupSetDeletionTest` 补用例：子树取不到时删除回调不执行、登记不变、结果为忙；删除抛异常后子树已释放。验收编号写 AS-05.1。真机：单次恢复一个多数据项的应用时切换深色模式让进度框消失，再对该分组选「删除组配置及关联文件」，应提示占用且目录仍在；分组批量存档进行中长按所在集的标题，设置不打开。

**落地**（agent:repo-delete-fixer，2026-11-12）：`PackageOpGuard` 增加 `tryBeginTree` / `endTree` / `isBlockedByTree`。子树与包锁、全局批互斥；前缀加分隔符，`/a/b` 不挡 `/a/bc`。`deleteGroup(deleteFiles = true)` 与 `deleteGroupSet(DELETE_FILES)` 经 `guardedTreeDeletion` 在删除前占子树，`finally` 里 `endTree`。取不到返回 `DeleteOutcome.Busy`，不删、不改登记。只移除登记的档位不占子树。`DELETE_FILES` 仍先删目录、成功后才注销。回调改为 `DeleteOutcome`。`PackageOpGuardLockTest`、`GroupRemovalTest`、`GroupSetDeletionTest` 补了子树用例，验收编号 AS-05.1，未跑。建议扩写 AS-05：带文件删除分组或分组集与包锁、全局批、已有子树互斥；忙时不改登记，释放在 finally。未写入 `snapshot-safety.md`。`GroupSettingFragment`、`GroupSetSettingFragment`、`GroupSetHeaderBinder` 本路未改；前两处工作区里已按 `DeleteOutcome` 提示。`addAppsToGroup` 在包目录落在子树下时记为 Busy。

## r10-4 改分组的用户号或路径时不做独占冲突检查，同一次保存还能绕过 setMembershipMode 的校验

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:835-838`、`:1069-1084`、`:293-296`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:185-191`、`:205-213`
- 症状：独占分组 A（用户 0）和分组 B 都有 `com.foo`，B 原属用户 10。用户在 B 的设置里把用户改成 0 后保存，或把 B 从共享改成独占的同时改用户；把独占分组的路径改到含有别的独占组成员的目录也一样。保存成功，之后 `(com.foo, 0)` 有两个独占 owner：向这两组添加该应用返回 `CorruptMultiOwner`，跨组移动被拒，只能按 `GROUP_MEMBERSHIP.md` 的损坏态流程手工处理。
- 原因：`GROUP_MEMBERSHIP.md:31` 要求同一 `(packageName, userId)` 至多属于一个独占组。`setMembershipMode` 只在切回独占时按当时的 `group.userId` 和当前成员查冲突（`:1069-1084`），`updateGroupPath` 改 `userId`、换路径都直接 `config.save()`（`:835-838`），重载后 `corruptKeys` 只打日志（`:293-296`）。`GroupSettingFragment` 先调 `setMembershipMode`（按旧用户号校验）再调 `updateGroupPath`（写新用户号），所以同一次保存同时改模式和用户号也能绕过。
- 方向：`updateGroupPath` 在锁内按新的用户号和新路径下的包目录做与 `setMembershipMode` 相同的独占冲突检查，冲突就拒绝写入。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v10-verifier | 成立 | 活码与描述一致。`updateGroupPath`（`AppDataRepository.kt:801-868`）只查新路径是否已被集或其他分组占用（`:820-831`），随后给 `group.path`、`group.userId` 赋值并 `group.config.save()`（`:835-838`），不按新用户号或新路径下的成员查独占归属；`setMembershipMode` 只在切回独占时按当时的 `group.userId` 和内存成员查冲突（`:1069-1084`）；`reloadGroupsLocked` 对多 owner 只 `Log.w`（`:293-296`）。`GroupSettingFragment.saveConfig` 在模式不变时直接 `updateGroupPath`（`:206-208`），模式变化时先 `setMembershipMode`，在 `Ok` 回调里才 `updateGroupPath`（`:211-213`、`:185-203`），所以同时改模式和用户号会按旧用户号校验、再写入新用户号。改路径时 `rootPath` setter 从新目录 `load()`（`GroupConfig.kt:37-42`），成员换成新目录下的包，同样不查。`GROUP_MEMBERSHIP.md:31` 要求同一 `(packageName, userId)` 至多属于一个独占组，D9（`:112`）要求不变量由仓库强制、防新入口绕过；损坏后 `addAppsToGroup`（`:996-998`）和 `moveAppBetweenGroupsLocked`（`:1151-1153`）对该包返回 `CorruptMultiOwner`。本轮 r15-2（下拉框停在第 0 项）会让只改名称的保存也改掉 `userId`，使本条更容易触发，但那是界面选用户的缺陷，与这里缺少仓库校验不是同一处。既有审查和计划里没有登记。级别维持低。 |

**方案**

- 问题类：改分组用户号、路径或成员模式的仓库入口不按写入后的状态校验独占归属，能写出同一 `(packageName, userId)` 的第二个独占 owner。
- 不变量：在 `loadGroupsMutex` 内写分组的 `userId`、`path` 或 `membershipMode` 之前，按写入后的用户号、成员模式和路径下的包目录检查；结果为独占时，其中每个包在该用户下不得已有其他独占 owner。有冲突就不写任何配置（含 MMKV 的 `rootPath`），返回冲突包名。分两步保存（先模式、后路径和用户号）时，第二步也按最终状态校验。
- 改动：`GroupMembershipResolver` 加纯函数（如 `exclusiveConflicts(groups, selfId, packageNames, userId)`），`setMembershipMode` 改用它；`updateGroupPath` 在 `prepareRegistrationDirectory` 之后、给 `group.path` 和 `userId` 赋值之前推算最终状态：路径变了就用 `GroupConfigState.load(normalized)` 读目标目录的 `userId`、`membershipMode` 作底（与 `rootPath` setter 随后的 `load()` 一致），再套用本次传入的 `userId`；包列表在路径不变时取内存 `apps`，路径变了用 `listDirOrNull` 过滤出像包名的子目录。冲突时返回新增的 `PathRegistrationResult.MembershipConflict(packageNames)`，`GroupSettingFragment.saveConfig` 对它弹冲突对话框，正文复用 `group_membership_switch_blocked_message`，另加一个不限于「改为独占」的标题，三种语言同步。
- 不改：`corruptKeys` 只记日志和 D7 的损坏态修复路径；共享组不参与冲突、跨用户同包名不冲突的规则；`updateGroupPath` 现有的路径占用检查和 `prepareRegistrationDirectory`；r15-2 的下拉框默认项问题另按那一条处理。
- 验证：`GroupMembershipResolverTest` 新增用例：目标为独占、新用户号下另一独占组已有同包时返回该包；目标为共享、或另一组为共享时为空；跨用户不冲突；自身不算冲突。`ExclusiveOwnerIndexTest` 现有用例保持通过。真机：独占组 A（用户 0）和独占组 B（用户 10）都含同一应用，把 B 的用户改成 0 保存，应弹冲突且 B 的 `group.json` 和 MMKV 不变；把共享组改成独占的同时改用户号，同样被拒。

**落地**（agent:repo-delete-fixer，2026-11-12）：`GroupMembershipResolver.exclusiveConflicts` 去掉自身、非独占和其它用户。`setMembershipMode` 切到独占时先看 `queryExclusiveOwners`，未知则 `Error`，否则用 `exclusiveConflicts` 返回 `Conflict`，写入走 `updateGroupData`。`updateGroupPath` 在 `prepareRegistrationDirectory` 之后、给 `path` / `userId` 赋值之前调用 `exclusiveConflictIfAny`：路径变了用 `GroupConfigState.load` 作底再套用本次 `userId`；成员未知或目录读不到返回已有 `Error`，不建目录；冲突返回 `PathRegistrationResult.MembershipConflict`。`GroupSettingFragment` 本路未改；工作区里它和 `PathRegistrationUi` 已处理该结果，标题用已有的 `group_membership_conflict_title`。该键已在三份 `strings_r15.xml`，本路不再写同名的 `strings_r10.xml`，避免资源重名。r09-3 复用 `group_move_conflict_title`，没有新文案。`GroupMembershipResolverTest` 验收编号 AS-19，未跑。建议扩写 AS-19：写 `userId`、路径或成员模式前按写入后的状态查独占；冲突不写 MMKV `rootPath`。未写入 `snapshot-safety.md`。

## r10-5 排序保存把面板打开时读到的整张 archiveRoots 原样写回，期间新增的分组集会被注销、被删的分组集会复活

状态：成立。

**观察**（作者：agent:r10-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:760-767`、`:268-272`、`:277-282`；`app/src/main/java/tiiehenry/android/app/snapshot/config/GlobalConfig.kt:55-57`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/groupsort/GroupSortBottomSheet.kt:136`、`:194-196`
- 症状：添加分组集的面板提交后立刻关闭（`AddGroupBottomSheet.kt:178`、`:200`），若 `addGroupSet` 还在等 `loadGroupsMutex`（启动时的 `loadData` 或上一次重载仍在扫盘），用户这时打开排序面板，读到的 `archiveRoots` 里没有新集；排好保存后新集的 `s:` 被覆盖，集从列表消失，成员变成独立分组。反过来，以「删除目录」档删除分组集还没删完时打开排序面板，保存会把已删集的 `s:` 写回，下一次重载用 `SnapGroupSet(setId)` 让它复活；它的 MMKV 已清空，路径解析成全局根，默认位置下的全部分组都被归进这个凭空出现的集，用户再删它就落到 r10-1 的后果。
- 原因：集登记就是 `archiveRoots` 里的 `s:` 项（`GlobalConfig.kt:40`、`:55-57`），`reconcileRoots` 的 `setIds` 也来自同一张表（`:268-272`、`:277-282`），纠正不了。注释和 `GROUP_SET.md:523` 都写「ID 集合不变：只重排」，但 `saveArchiveRootsOrder` 只比较写入前后的 `GlobalConfig.groups`（`:762-766`）；写 `archiveRoots` 从不改 `groups`，这条 `check` 恒成立，`s:` / `g:` 集合实际没有校验。排序面板在打开时读整表（`GroupSortBottomSheet.kt:136`），保存时整表交回（`:194-196`）。
- 方向：在锁内比较传入 `roots` 与当前 `archiveRoots` 的 ID 集合，不一致就拒绝，或只按传入顺序重排当前已有的项。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v10-verifier | 成立 | 活码与描述一致。`GroupSortBottomSheet.kt:132-158` 打开时直接读 MMKV 里的 `GlobalConfig.archiveRoots` 建表，保存时把 `GroupSortList.roots(items)` 整表交给 `saveArchiveRootsOrder`（`:189-202`）；仓库在锁内直接 `GlobalConfig.archiveRoots = roots`（`AppDataRepository.kt:760-767`），前后比较的是 `GlobalConfig.groups`，而 `archiveRoots` 的 setter 只写 `KEY_ARCHIVE_ROOTS`（`GlobalConfig.kt:51-53`），这条 `check` 恒成立。集登记就是 `s:` 项（`GlobalConfig.kt:40`、`:55-57`），`reconcileRoots`（`ArchiveListProjector.kt:185-223`）的 `setIds` 来自同一张表，只会去掉入集分组的 `g:`、给游离分组补 `g:`，纠正不了缺失或多出的 `s:`。两条时序都成立：`AddGroupBottomSheet.kt:178`、`:200` 提交后立即关闭，`addGroupSet` 若排在重载后面（从系统路径选择器返回就会经 `LauncherFragment.kt:229-231` 触发 `loadGroups()`），这时打开的面板里没有新集，保存请求又排在 `addGroupSet` 之后执行，覆盖掉新 `s:`，其成员被补成独立 `g:`；`DELETE_FILES` 在 `GroupSetDeletion.kt:25-26` 删目录期间还没改 `archiveRoots`，此时打开并保存会把 `s:` 写回，`reloadGroupsLocked`（`:270-272`）为它现建 `SnapGroupSet`，MMKV 已清，路径回退到全局根，`deriveMembers`（`ArchiveListProjector.kt:154-179`）按父目录把全局根下的分组全归进它。复活的集要再被用户选「删除目录」才会删全局根，那一步由 r10-1 的方案挡住。小处更正：文档行号现在是 `GROUP_SET.md:525`，该行的「ID 集合不变」写在「对 `groups`」一栏，字面只要求 `groups` 不变；「只重排」来自 `:761` 的注释和 `GroupSortBottomSheet.kt:23-27` 的类注释，不影响结论。本轮 r15 前言把这一现象写成「未单列」，没有立条；既有审查和计划没有登记。级别维持低。 |

**方案**

- 问题类：排序保存用面板打开时的整张 `archiveRoots` 覆盖锁内的当前表，期间别的写路径对 `s:`、`g:` 的增删被回退。
- 不变量：排序保存只改变 `archiveRoots` 中已有项的相对顺序，保存前后（以锁内读到的当前值为准）`s:` 集合与 `g:` 集合完全相同；面板打开后新加的项保留，已被移除的项不会因保存回来。
- 改动：`AppDataRepository.saveArchiveRootsOrder` 在锁内读当前 `GlobalConfig.archiveRoots`，交给新纯函数（如 `ArchiveListProjector.applyRootOrder(current, requested)`）：按 `requested` 的相对顺序重排两边都有的项，`requested` 里已不在 `current` 的项丢弃，`current` 里不在 `requested` 的项留在原相对位置；写回后再 `reloadGroupsLocked`。去掉恒成立的 `groups` 检查，改为确认重排前后 ID 集合不变。`saveGroupSetOrder` 只在集仍登记时写，与 r10-1 的登记校验共用。
- 不改：`GroupSortBottomSheet` 的两级拖动规则和 `GroupSortList`；`reconcileRoots` 的纠偏规则；`GlobalConfig.archiveRoots` 的编码与迁移。
- 验证：`ArchiveListProjectorTest` 新增 `applyRootOrder` 用例：`requested` 少一个当前已有的 `s:` 时它仍在结果里；`requested` 多一个当前已没有的 `s:` 时结果里没有它；ID 集合一致时结果等于 `requested`；现有 `reconcileRoots drops member g and appends missing independents` 保持通过。真机：对一个大分组集选「删除目录」后立刻打开排序面板拖动并保存，删除完成后该集不再出现，全局根下的分组不被归进新集；启动扫盘期间添加分组集并马上排序保存，新集仍在。

**落地**（agent:repo-delete-fixer，2026-11-12）：`ArchiveListProjector.applyRootOrder` 把两边都有的项按 `requested` 的相对顺序填回它们在 `current` 中的下标；`requested` 里已不在 `current` 的丢弃；`current` 里不在 `requested` 的留在原下标。`saveArchiveRootsOrder` 在锁内读当前 `archiveRoots`，交给该函数，确认重排前后 ID 集合不变再写回并 `reloadGroupsLocked`。`saveGroupSetOrder` 只在 `registeredSetLocked` 仍有该集时 `update`。`ArchiveListProjectorTest` 三条用例，验收编号 AS-66，未跑。建议 AS-66：排序只重排锁内当前项，ID 集合不变；未登记的集不写顺序。未写入 `snapshot-safety.md`。另外，`finalizeMoveMetadata` 的两处整份 `save()` 改为先 `reloadIfChanged()` 再改排序、然后 `saveGroupData()`。其余读改写走 `updateGroupData` / `GroupSetConfig.update`。没有 `group.json` 的新建分组仍保留 `config.save()`。若 `saveGroupData` 被实现成空编辑的 `updateGroupData`，移动后的排序修改会丢，应把增删放进 `updateGroupData`。
