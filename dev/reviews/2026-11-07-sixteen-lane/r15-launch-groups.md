# r15 分组配置、分组集与排序界面

审查了 `app/src/main/java/tiiehenry/android/app/snapshot/main/launch/` 下 `config/`（含 `fragments/`）、`group/`（含 `item/`）、`groupset/`、`groupsort/`、`addgroup/`、`app/` 六个前缀的全部 25 个源码文件和 `app/src/test/java/tiiehenry/android/app/snapshot/main/launch/groupsort/GroupSortListTest.kt`，对照了 `PendingUserSelectionTest`、`FilePickerPathsTest` 以及仓库、配置、Provider 侧的调用链。跳过的已登记问题：r05-2、r05-3、r08-1、r08-3、r08-6（活码已按方向改，未提交），2026-10-24 r15-4、r15-5，AS-06 额外项目路径允许域（第二期计划第 2 批），2026-10-24 r09-1、r09-5（额外项重名与逃逸已在打包侧拦截）。未单列：排序弹窗保存时整体写回打开时的 `archiveRoots` 快照，弹窗打开期间完成的分组集增删会被抹掉或写回（集登记就是 `archiveRoots` 的 `s:` 项），但只校验 `groups` 的检查在仓库 `saveArchiveRootsOrder` 里，根因不在本路；分组设置、分组集设置在弹窗关闭后的回调里调用 `requireContext()`，因仓库作用域带 `CoroutineExceptionHandler`，只会丢提示、不崩溃。本路共发现 5 条。

## r15-1 分组配置弹窗重建后保存到一份脱离仓库的 `GroupConfig`，快照仍按旧选项执行，之后的整份保存还会把刚存的选项写回旧值

状态：收窄。

**观察**（作者：agent:r15-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:39-50`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:63-65`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:101-105`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:206`、`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:20`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:261-265`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:146`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:44-48`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:837-838`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:350-354`
- 症状：分组「配置」弹窗打开期间 Activity 重建（`MainActivity` 只锁了竖屏，没有声明 `configChanges`；切换深色模式、改字号、分屏调整大小，或进程在后台被回收后回来都会重建），用户改了快照项、排除规则或动作（例如关掉「归档后卸载」、勾上 OBB）后点保存。磁盘上是新值，但之后的单次快照和分组批量存档仍按打开前的旧选项执行；之后只要重命名分组、切换共享模式或拖拽自定义排序，`items.json`、`excludes.json`、`action.json` 又被写回旧值，用户刚保存的设置静默丢失。保存后分组卡片也不刷新。
- 原因：`newInstance` 把 `group.config` 活引用和保存回调直接写进字段，重建时不会恢复；`onCreate` 发现字段未初始化就 `GroupConfig(groupId)` 新建一份，只从磁盘读。仓库里的 `SnapGroup.config` 是 `by lazy` 只读一次，重载分组时复用旧 `SnapGroup` 实例、不重读配置，所以两边是两个对象。`saveShotOptions()` 只更新了弹窗这份和磁盘；快照读的是 `group.config` 的内存值，`updateGroupPath`、`setMembershipMode` 和 `GroupsAdapter` 的排序保存调用整份 `save()`，用仓库实例里的旧三份配置覆盖磁盘。与 r05-2 是同一触发（重建后新建实例），方向相反：r05-2 是弹窗回退 `group.json`，已由 `saveShotOptions()` 修掉；这里是仓库实例回退弹窗刚写的三份文件，那次修复不覆盖。
- 方向：重建时按 `groupId` 从 `snapshotViewModel.resolveGroup(groupId)` 取仓库里的活实例（取不到就关闭弹窗），不另建脱离仓库的 `GroupConfig`，保存后按 `groupId` 刷新分组。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v15-verifier | 收窄 | 弹窗一侧按活码成立：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:39-50` 只在 `newInstance` 里把 `group.config` 和保存回调写进字段，重建时 Fragment 走无参构造，`:63-65` 发现字段未初始化就 `GroupConfig(groupId)` 从磁盘另建一份，`onConfigSavedListener` 为空；`app/src/main/AndroidManifest.xml:54-64` 的 `MainActivity` 没有声明 `configChanges`，切深色模式、改字号、分屏调整大小都会重建。仓库一侧 `app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:20` 的 `config` 是 `by lazy`，`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:263` 重载时复用实例，`GroupConfig.kt:134-141` 只在路径变化时重读，所以 `GroupConfigFragment.kt:206` 的 `saveShotOptions()` 只更新了弹窗那份和磁盘。快照读的是仓库实例的内存：单次快照经 `GroupItemAdapter.kt:419` 的 `resolveGroup` 取实例、`SnapshotCreator.kt:146` 取 `group.config`、`ArchiveMaker.kt:94-104` 用其中三份配置；批量存档 `GroupBatchArchiver.kt:44-48` 同样。不成立的部分：工作区正在进行的未提交改动已把 `updateGroupPath`（`AppDataRepository.kt:838`）、`setMembershipMode`（`:1086`）和 `GroupsAdapter` 的排序保存（`GroupsAdapter.kt:361-366`、`:466`）改成只写 `group.json` 的 `saveGroupData()`，症状里列的改名、切换共享模式、拖拽排序不再回退三份文件；仍会回退的是在两个独占分组之间移动应用，`finalizeMoveMetadata` 对 `loadedGroups` 里的源、目标实例整份 `save()`（`AppDataRepository.kt:1231`、`:1238`）。进程被回收后恢复这一触发，目前多半先撞上 r15-4 的主线程崩溃；卡片不刷新影响很小，回调只重排卡片，配置弹窗不改排序。不判已知：[r05-2](../2026-11-06-project/r05-config-group.md) 的观察提到重建后新建实例，但修的是弹窗回退 `group.json` 的方向，落地「未做」记的是 `refreshGroup` 换实例后旧实例的写入，没有登记快照继续用旧选项；本轮 r14-2（`refreshGroup` 换实例后长按仍绑旧实例）、r08-1（跨设备不重读）的根因位置都不在这个弹窗，不判重复。级别维持中。 |

**方案**

- 问题类：配置弹窗重建后另建一份 `GroupConfig`，同一分组在进程里出现两个各自缓存、各自写盘的配置对象，保存只更新其中一份。
- 不变量：进程里一个分组只有仓库 `loadedGroups` 中当前实例的那份 `GroupConfig` 被弹窗读写；弹窗保存成功后，单次快照、批量存档和仓库之后的任何写入看到的都是刚保存的值；重建前后保存的效果一致，包括保存后刷新卡片。
- 改动：`GroupConfigFragment` 删去 `newInstance` 对 `groupConfig`、`onConfigSavedListener` 的字段注入和 `onCreate` 里的 `GroupConfig(groupId)` 回退，改为像 `GroupSettingFragment` 一样经 `activityViewModels` 拿 `SnapshotViewModel`，打开时和点保存时都按 `ARG_GROUP_ID` 用 `resolveGroup(groupId)` 取当前实例的 `config`（保存时再取一次，避免中途换了实例），取不到（分组已删、进程重建后分组还没加载）就提示并关闭；保存后的刷新改为按 groupId 回传（Fragment Result API，或由存档页观察分组列表），不再靠字段里的闭包；`GroupActionsController` 打开弹窗时只传 groupId。`AppDataRepository.finalizeMoveMetadata` 的两处 `save()` 改为 `saveGroupData()`（排序和锁定都在 `group.json`），堵住最后一条整份回写。
- 不改：`GroupConfig.saveShotOptions()`、`saveGroupData()` 的写入范围和 `readFailed` 拒写；`SnapGroup.config` 的 `by lazy` 与 `reloadGroupsLocked` 复用实例（跨设备重读归 r08-1）；`GroupSettingFragment`（只读 `groupConfig`，写入已按 groupId 走仓库）；工作区里已改成 `saveGroupData()` 的 `updateGroupPath`、`setMembershipMode` 和 `GroupsAdapter` 排序保存。
- 验证：`LaunchUiSourceGuardTest` 新增源码扫描：`GroupConfigFragment` 不出现 `GroupConfig(` 构造和 `fragment.groupConfig =` 注入，保存路径经 `resolveGroup(` 取实例；`AppDataRepository` 对 `loadedGroups` 里的实例只调 `saveGroupData()`，整份 `config.save()` 只留在 `discoverGroupsLocked` 新建实例处。真机：打开分组「配置」，切换深色模式（或改字号、分屏拖动）让 Activity 重建，关掉「归档后卸载」、勾上 OBB 后保存；对组内应用做一次单次快照，确认没有卸载且包含 OBB；再把一个应用从另一个独占分组移入该分组，确认 `items.json`、`action.json` 仍是新值。

**落地**（agent:launch-group-fixer，2026-11-12）：`GroupConfigFragment` 不再把 `group.config` 和保存回调写进字段。打开和保存都用 `SnapshotApp.getViewModel().resolveGroup(groupId)` 取当前实例的 `config`（方案里的 `activityViewModels()` 已过时），并调用 `reloadIfChanged()`；取不到就提示 `group_config_missing` 并关闭。保存成功后 `parentFragmentManager.setFragmentResult(REQUEST_KEY, RESULT_GROUP_ID)`。`newInstance(groupId)` 只收 id；另留一个只取 `SnapGroup.id`、不保存回调的重载。未改 `GroupActionsController`、`finalizeMoveMetadata`。源码扫描在 `LaunchUiSourceGuardTest`。未做：真机；仓库整份 `save()` 的扫描归另一路。

## r15-2 分组的用户不在本机用户列表时，下拉框停在第 0 项，分组设置的任何保存都会把 `group.json` 的 `userId` 改成第 0 个用户

状态：成立。

**观察**（作者：agent:r15-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/PendingUserSelection.kt:13-16`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/PendingUserSelection.kt:25-34`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:90`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:155`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:179`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:185-191`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/addgroup/AddGroupBottomSheet.kt:54-56`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/addgroup/AddGroupBottomSheet.kt:192`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:837-838`、`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:89-100`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:49-61`
- 症状：分组 `group.json` 里的 `userId` 是本机没有的用户（快照根经 Syncthing 从另一台有工作资料的设备同步过来，两台设备的资料用户号不同；或本机已删除该用户）。用户在分组设置里只改名称、路径或共享开关并保存，分组的用户被改成下拉框第 0 项（通常是用户 0），界面没有任何提示。之后该分组里原用户的旧快照恢复全部因「存档用户与目标用户不一致」被拒绝，快照会去备份用户 0 里的同名应用；改过的 `group.json` 同步回原设备后，那边重新加载分组时也改绑到用户 0。添加分组时导入这样的目录，也会用第 0 项重写目录里的 `group.json`。
- 原因：`onUsersLoaded` 在列表里找不到目标 `userId` 时返回 null，下拉框保持适配器默认的第 0 项；`resolve` 只要列表可用就以下拉框下标为准，把这个未经用户选择的默认项当成新用户返回。`GroupSettingFragment.saveConfig` 无条件把它作为 `userId` 交给 `updateGroupPath`，仓库执行 `group.userId = userId` 后整份 `save()`。存档条目的 `appInfo.userId` 取自分组 `userId`，恢复前 `validateRestoreUserId` 拿它和清单里的 `userId` 比较。这与该类注释「不能被……默认第 0 项覆盖」相反；`app/src/test/java/tiiehenry/android/app/snapshot/main/launch/group/PendingUserSelectionTest.kt:39-47` 目前把这一行为写成了断言，但决策记录和模块文档里没有这样的要求。与 r05-3（异步顺序导致选错用户）触发不同，r05-3 的修复未覆盖。
- 方向：目标 `userId` 不在列表里时，在下拉框补一项「用户 N（本机不存在）」并选中，只有用户主动改选才写新值，`resolve` 不把未经选择的默认项当作新用户。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v15-verifier | 成立 | 按活码成立。`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupSettingFragment.kt:90` 以分组当前 `userId` 建 `PendingUserSelection`；用户列表返回后 `:155` 调 `onUsersLoaded`，`PendingUserSelection.kt:31-34` 找不到目标就返回 null，下拉框停在 `setAdapter` 默认的第 0 项；`:179` 保存时 `resolve(selectedItemPosition)` 只要列表可用就返回 `ids[0]`（`PendingUserSelection.kt:25-29`），`:185-191` 无条件交给 `updateGroupPath`，`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:837-838` 执行 `group.userId = userId` 后写 `group.json`。添加分组时 `AddGroupBottomSheet.kt:54-56` 导入的 `userId` 不在列表时同样返回 null，`:192` 取第 0 项交给 `addGroup`，`AppDataRepository.kt:486` 的 `registerPath` 经 `GroupConfigState.forRegistration` 把它写进目录里的 `group.json`。下游：`ArchivedApp.kt:89-100` 用分组 `userId` 构造存档条目的 `appInfo`，`ArchiveRestorer.kt:49-61` 与清单 `userId` 不一致就拒绝恢复；`SnapGroup.kt:150` 按分组 `userId` 查包，之后的快照备份的是用户 0 的同名应用。新补的需求 AS-19.1（`docs/requirements/snapshot-safety.md:188`）要求编辑时下拉框选中分组当前用户、导入目录时选中其 `group.json` 里的用户，没有为本机不存在的用户留例外；`PendingUserSelectionTest.kt:40-48` 标着覆盖 AS-19.1，却把「未知用户保存成第 0 项」写成断言，也与该类注释（`PendingUserSelection.kt:3-6`）相反。r05-3 的落地只处理到达顺序，此前各次审查、计划和待处理项都没有登记这一回退。补充：原设备要到 `refreshGroup` 或重启才重读 `group.json`（复用实例不重读，见本轮 r08-1），作者说的「重新加载分组时」改绑按这个时机理解，不影响判定。级别维持中。 |

**方案**

- 问题类：目标用户不在本机用户列表时，下拉框留在适配器默认的第 0 项，保存把这个没人选过的默认项当成新 `userId` 写回 `group.json`。
- 不变量：AS-19.1 在目标用户不在本机列表时同样成立：下拉框显示并选中目标用户；用户没有主动改选时，保存的 `userId` 等于分组当前值或导入目录 `group.json` 里的值；只有用户显式选择才改变 `userId`。
- 改动：`PendingUserSelection` 的 `onUsersLoaded`、`onImported` 在目标 `userId` 不在列表时把它作为补项追加到候选列表并返回补项下标，对外给出含补项的候选 id 列表；`resolve` 按含补项的列表解析，补项解析回目标 `userId`；目标换成列表里已有的用户时去掉补项。`GroupSettingFragment`、`AddGroupBottomSheet` 的适配器标签按含补项的列表生成，列表加载后再导入目录使补项变化时重建适配器；补项文案「用户 %d（本机不存在）」作为新字符串放 `res/values/strings.xml`，同步 `values-zh-rCN`、`values-en`。
- 不改：r05-3 的到达顺序语义（列表和导入谁后到都选中同一项）；列表不可用时保存目标 `userId`；`AddGroupBottomSheet` 没有任何来源时退回 0；用户主动选本机用户的行为；`updateGroupPath` 的写入与独占校验（后者归 r10-4）。
- 验证：改写 `PendingUserSelectionTest` 的 `unknown user keeps the adapter default and save falls back to the pending id without a list`：目标 42 不在 `[0, 10, 999]` 时 `onUsersLoaded` 返回补项下标 3，`resolve(3)` 为 42，`resolve(0)` 为 0（用户改选）；新增「列表加载后导入本机不存在的用户得到补项」「导入换成已知用户后补项消失」两条，仍标 AS-19.1。真机：把某分组 `group.json` 的 `userId` 改成本机没有的值（如 42）并重启，打开分组设置，下拉框显示「用户 42（本机不存在）」；只改名称保存，`group.json` 的 `userId` 仍为 42；添加分组时导入这个目录并确认，`group.json` 不被改成 0。

**落地**（agent:launch-group-fixer，2026-11-12）：`PendingUserSelection` 在目标不在列表时把该 `userId` 追加为最后一项并选中，`candidateIds` 含补项，`resolve` 把补项解回原 `userId`；列表未到时仍返回待定 id。`GroupSettingFragment` 与 `AddGroupBottomSheet` 用 `spinnerLabels` 生成「用户 %1$d（本机不存在）」/ `User %1$d (not on this device)`，补项变化时重建适配器。文案在三份 `strings_r15.xml`，未改现有 `strings.xml`。`PendingUserSelectionTest` 已按上面改写并加两条，仍标 AS-19.1。同一次：两个设置弹窗的删除回调按 `DeleteOutcome` 提示成功、失败、正在使用；`MembershipConflict` 用新标题 `group_membership_conflict_title`，正文复用 `group_membership_switch_blocked_message`；`PathRegistrationUi.userMessage` 补了同一分支；`GroupSetHeaderBinder` 在 `isBatchRunning` 时长按和调节按钮不打开设置。未做：真机。

## r15-3 两个配置弹窗的保存按钮不处理配置层的拒写异常，配置文件读失败或写盘失败时点保存直接崩溃

状态：成立。

**观察**（作者：agent:r15-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:101-105`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:193-207`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:102-105`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:198-217`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/ExtraItemsManager.kt:63-65`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfig.kt:123-141`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfigState.kt:14-32`、`app/src/main/java/tiiehenry/android/app/snapshot/config/AppConfig.kt:143-151`、`app/src/main/java/tiiehenry/android/app/snapshot/config/AppConfig.kt:166-174`、`app/src/main/java/tiiehenry/android/app/snapshot/config/ConfigFileStore.kt:70-83`
- 症状：分组目录里的 `items.json`、`excludes.json`、`action.json`、`group.json` 任一份存在但解析不了（手工编辑写错、同步来的字段类型不对，例如 `"compressLevel":"high"`），或应用配置目录里四份文件任一份如此。打开分组配置或应用单独配置时界面显示的是默认值；用户改完点保存，应用崩溃，改动全部丢失。建不出目录或写临时文件失败（存储满、目录不可写）时同样崩溃。
- 原因：2026-10-24 r11-2 把读失败改成「保存时抛出、交给调用方」：`GroupConfig.ensureWritable()`、`AppConfig.save()`、`AppConfig.saveExtraItems()` 在 `readFailed` 时抛 `IllegalStateException`，`ConfigFileStore.write` 失败时抛 `IOException`。仓库里的调用方都包在 try 里，两个弹窗的保存按钮却在主线程直接调用、没有捕获，异常从点击回调抛出。抛出之前 `saveConfig()` 已经把界面值写进了活引用（`group.config` 或 `AppConfigManager` 缓存）。
- 方向：保存按钮捕获这两类异常，提示读失败或写失败并保留弹窗，写盘成功之前不要先改活引用。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v15-verifier | 成立 | 按活码成立。`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:101-105` 与 `app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:102-105` 的保存回调在主线程直接调 `saveConfig()`，没有 try。`GroupConfigFragment.kt:193-207` 先把界面值写进 `group.config` 的 `shotConfig`、`excludeConfig`、`actionConfig`，最后 `saveShotOptions()`，`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfig.kt:123-141` 在 `readFailed` 时抛 `IllegalStateException`；`AppConfigFragment.kt:198-217` 同样先改 `AppConfigManager` 缓存里的对象，再经 `ExtraItemsManager.kt:63-65` 调 `AppConfig.saveExtraItems`（`AppConfig.kt:166-174`）和 `AppConfig.save`（`:143-151`），读失败都抛。`GroupConfigState.kt:14-32`、`AppConfig.kt:118-137` 把任一份已存在但解析不出的文件记为读失败，界面只看到该份的默认值。写盘侧 `ConfigFileStore.kt:70-83` 建目录失败抛 `IOException`，写临时文件或替换失败原样抛出，`AppConfig.kt:154-156` 也抛 `IOException`。`app/src/main/java` 没有设置默认的未捕获异常处理器，只有仓库作用域的 `CoroutineExceptionHandler`（`AppDataRepository.kt:64`），所以点击回调里的异常让进程崩溃，界面改动随之丢失；仓库里的写入点都在 `scope.launch` 的 try 或这个处理器之下。相邻条目：本轮 r08-2 的症状提到读失败时点保存闪退，但它的原因和方向针对快照照用默认配置，不覆盖弹窗接异常、写盘失败和应用配置弹窗；r14-1 是存档页另外四个写入点，调用点不同；2026-10-24 [r11-2 的方案](../2026-10-24/review-2026-10-24-r11-config-plan.md) 只要求把失败传给调用方，没有登记界面不接。均不判重复或已知。级别维持中。 |

**方案**

- 问题类：配置弹窗的保存按钮在主线程直接调用会抛异常的配置层写入，读失败拒写和写盘失败都没人接，而且抛出前已经把界面值写进了活引用。
- 不变量：点保存不会因配置层拒写或写盘失败而崩溃；失败时弹窗保持打开，按读失败、写失败分别提示，`group.config` 与 `AppConfigManager` 缓存里的对象保持保存前的值；成功时的行为与现在相同。
- 改动：`GroupConfig`、`AppConfig` 把读失败拒写改为专用异常类型（继承 `IllegalStateException`，仓库现有的 catch 不受影响）；`GroupConfig` 增加接收三份新配置对象的保存入口，`AppConfig` 增加接收快照项、排除、动作和额外项目的整份保存入口，两者都先做拒写检查、写盘全部成功后才替换内存字段。`GroupConfigFragment.saveConfig`、`AppConfigFragment.saveConfig` 改为在副本上组装（各配置对象经 `fromJson(toJson())` 或新增 `copy()` 复制），调用上述入口；`ExtraItemsManager.saveToConfig` 只交出列表，不再先单独写 `extra.json`。两个 `btnSave` 回调用 try 包住保存，捕获专用读失败异常和 `IOException` 后弹出对应提示（新增文案放三份 `strings.xml`），不 `dismiss()`、不调用保存回调。
- 不改：`readFailed` 拒写本身和 `ConfigFileStore` 的临时文件替换（2026-10-24 r11-2）；读失败的配置能否交给快照（归 r08-2）；存档页其他写入点（归 r14-1）；配置文件读写仍在主线程同步执行。
- 验证：`GroupConfigTest` 新增两条：读失败时新保存入口抛专用异常，内存三份配置仍是原对象、磁盘字节不变；`ConfigFileStore.replaceTemp` 注入失败时抛 `IOException`，内存不替换。`AppConfigTest` 同样两条（含额外项目）。`LaunchUiSourceGuardTest` 新增扫描：两个弹窗的保存回调在 try 内调用、捕获专用读失败异常和 `IOException`，`saveConfig` 不直接给活引用的字段赋值。真机：把某分组的 `action.json` 写成不完整的 JSON（如 `{`）后重启，打开分组配置改一项点保存，提示读失败、应用不崩、弹窗不关；对某应用单独配置的 `items.json` 做同样操作；目录不可写或存储写满时保存，提示写入失败。

**落地**（agent:launch-group-fixer，2026-11-12）：两个弹窗在 `fromJson(toJson())` 或 `copy()` 的副本上组装，版本保留也交给副本，再调 `saveContents`。保存按钮捕获 `ConfigReadFailedException` 和 `IOException` 后提示，不 `dismiss()`、不发 Fragment Result。读失败文案用 `config_save_read_failed`，避免占用 `ConfigReadGate` 的 `config_read_failed`。`ExtraItemsManager.saveToConfig` 只返回列表副本。`LaunchUiSourceGuardTest` 已加扫描。未改 `GroupConfig.kt`、`AppConfig.kt`，也未写 `GroupConfigTest` / `AppConfigTest`（归配置一路）。未做：真机。

## r15-4 分组配置与应用单独配置弹窗在主线程解析 `fileSystem`，Root 服务需要重连时一打开就崩溃

状态：成立。

**观察**（作者：agent:r15-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:29`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:77-81`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:143`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:33`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:76-80`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:148`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:31`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/ProvidersImpl.kt:47-50`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:107`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:127`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:136-140`
- 症状：Root 服务或 libsu 文件服务进程在后台被杀（系统回收、root 管理器重启）而界面进程还在时，点存档页分组卡片的「配置」按钮，或从应用页打开应用单独配置，弹窗创建视图时抛 `IllegalStateException("Root service reconnecting")` 或 `"File service reconnecting"`，应用崩溃。
- 原因：两个弹窗把 `fileSystem` 写成每次求值 `SnapshotApp.getInstance().fileSystem` 的属性，并在 `onViewCreated` → `initViews()` 里读 `fileSystem.compressor.supportedAlgorithms()` 填压缩算法 Chip。这一读经 `ProvidersImpl.getFileSystem()` 进入 `FileSystemProviderImpl.provide()`，后者在需要重连时用 `check(Looper.myLooper() != Looper.getMainLooper())` 拒绝主线程。2026-11-06 架构审查 r04-2 与项目审查 r08-4、r07-3、r04-4 已把仓库入口、`ArchiveManager`、时间线导出和实例弹窗改为在后台解析，这两个弹窗不在那些修复的范围里，`RootDepsOffMainThreadTest` 也没有扫描它们。
- 方向：在后台协程里取支持的算法列表再填 Chip（取不到时提示并禁用算法选择），弹窗创建路径上不在主线程解析 `fileSystem`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v15-verifier | 成立 | 按活码成立。`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:29`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:33` 的 `fileSystem` 是每次求值 `SnapshotApp.getInstance().fileSystem` 的属性，`onViewCreated` 里 `initViews()` 在主线程读 `fileSystem.compressor.supportedAlgorithms()`（`GroupConfigFragment.kt:143`、`AppConfigFragment.kt:148`）。`SnapshotApp.kt:31` 经 `provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/ProvidersImpl.kt:47-50` 进入 `provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:136-140`：Root 服务未连接时 `awaitRootService` 在 `:107` 用 `check` 拒绝主线程，文件服务 Binder 已死时 `awaitManager` 在 `:127` 同样拒绝；断开后要到下一次访问才重连（`:86-89`），所以服务在后台被杀后第一次点「配置」或打开应用配置就崩。另有一个作者没写的触发：弹窗开着时进程被回收，`MainActivity.kt:85` 用 `savedInstanceState` 恢复 Fragment，而 `SnapshotApp.kt:58` 的绑定是异步的（`SnapShotRootServiceClient.java:47` 的 `RootService.bind`），恢复的弹窗走到 `onViewCreated` 时多半还没连上，同样在主线程抛出。工作区对 `FileSystemProviderImpl.kt` 的未提交改动只把类改成 `internal`，不影响这两处检查。`app/src/test/java/tiiehenry/android/app/snapshot/repository/RootDepsOffMainThreadTest.kt` 只扫描 `AppDataRepository`、`SnapshotViewModel`、`ArchiveManager` 和时间线导出；架构审查 [r04-2](../2026-11-06-architecture/r04-app-state.md) 的修复范围是仓库入口，[第二期计划](../../plans/2026-11-arch-hardening.md) 也只记了那几处。本轮 r14-3 是存档页另外三个新调用点，不判重复。级别维持中。 |

**方案**

- 问题类：两个配置弹窗在创建视图时于主线程解析 `SnapshotApp.fileSystem`，而 `FileSystemProviderImpl.provide()` 在服务需要重连时拒绝主线程。
- 不变量：两个弹窗的创建、恢复和保存路径都不在主线程解析 `Providers`；Root 服务断开、正在重连或进程刚重建时打开（或恢复）弹窗不崩溃；取不到算法列表时界面明确提示，保存不把空串写进 `compressAlgorithm`。
- 改动：`GroupConfigFragment`、`AppConfigFragment` 删去 `fileSystem` 属性；`initViews()` 里取算法改为 `viewLifecycleOwner.lifecycleScope` 上的协程，在 `Dispatchers.IO` 里用 `runCatching` 解析 `fileSystem` 并取 `supportedAlgorithms()`，回到主线程后 `setCompressAlgorithmOptions`，再按配置补选当前算法（`loadConfig()` 先于 Chip 生成，当时的 `setCompressAlgorithm` 选不中）；失败时提示（新增三语文案）并禁用算法 Chip 组，`saveToActionConfig` 在没有 Chip 选中时保留配置里原来的 `compressAlgorithm`。
- 不改：`FileSystemProviderImpl.provide()` 的主线程检查和 10 秒等待；`FileCompressor.supportedAlgorithms()`；`ActionConfigManager` 的其余接口，只调整调用时机；存档页其他调用点（归 r14-3）。
- 验证：`RootDepsOffMainThreadTest` 新增两条源码扫描：两个弹窗不再声明取 `SnapshotApp.getInstance().fileSystem` 的属性，`supportedAlgorithms` 只出现在 `Dispatchers.IO` 块内。真机：应用开着时结束 Root 服务进程，马上点分组卡片「配置」和应用页的应用配置，弹窗正常打开、重连后出现算法 Chip；撤销 root 授权后再打开，提示取不到压缩算法、不崩溃；弹窗开着时把应用切到后台，用 `adb shell am kill` 回收进程再回到应用，恢复的弹窗不崩溃。

**落地**（agent:launch-group-fixer，2026-11-12）：两个弹窗删掉了 `fileSystem` 属性。`supportedAlgorithms()` 只在 `viewLifecycleOwner.lifecycleScope` + `Dispatchers.IO` 的 `runCatching` 里调用，回到主线程再 `setCompressAlgorithmOptions` 并补选当前算法。失败提示 `config_algorithms_unavailable` 并 `setCompressAlgorithmsUnavailable()`。`saveToActionConfig` 在没有选中 Chip 时不改 `compressAlgorithm`。扫描写在 `LaunchUiSourceGuardTest`，未改 `RootDepsOffMainThreadTest`。未做：真机。

## r15-5 压缩等级原样写进滑块，`action.json` 里的等级不是 1 到 9 的奇数时，切到「动作」页就崩溃

状态：收窄。

**观察**（作者：agent:r15-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/ActionConfigManager.kt:37-43`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/ActionConfigManager.kt:127-130`、`app/src/main/res/layout/include_action_config.xml:74-82`、`app/src/main/java/tiiehenry/android/app/snapshot/config/ActionConfig.java:15`、`app/src/main/java/tiiehenry/android/app/snapshot/config/ActionConfig.java:26-28`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:190`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:195`、`app/src/main/res/layout/fragment_group_config.xml:80-86`、`app/src/main/res/layout/fragment_app_config.xml:79-85`
- 症状：分组目录或应用配置目录的 `action.json` 中 `compressLevel` 为 0、偶数或大于 9（例如按 zstd 习惯手改成 19，或同步对端写入的值；`GroupConfigTest`、`AppConfigTest` 的样例就用了 12）。打开分组配置或应用单独配置后切到「动作」页，应用崩溃；每次都如此，界面里改不回来，只能手改 JSON。
- 原因：`ActionConfig.fromJson` 原样接受任意整数，`loadConfig()` 直接执行 `sliderCompressLevel.value = level.toFloat()`。布局里的 Material `Slider` 是 `valueFrom=1`、`valueTo=9`、`stepSize=2`；Material 1.14 的 `setValue` 不钳制，只置脏标记，绘制时 `validateValues()` 对越界或不在刻度上的值抛 `IllegalStateException`。「动作」页初始为 `gone`，所以崩溃发生在切页那一刻。决策记录 `docs/decisions/config-persistence-split.md` 要求把快照目录里的 JSON 当不可信输入处理越界值。
- 方向：载入时把等级就近归到滑块能表示的 1、3、5、7、9 之一并更新标签，不把原值直接交给 `Slider`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v15-verifier | 收窄 | 描述的行为按活码成立：`app/src/main/java/tiiehenry/android/app/snapshot/config/ActionConfig.java:26-28` 原样解析，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/ActionConfigManager.kt:37-43` 载入时把 `getCompressLevel()` 交给 `:127-130`，直接 `sliderCompressLevel.value = level.toFloat()`；滑块是 `valueFrom=1`、`valueTo=9`、`stepSize=2`（`app/src/main/res/layout/include_action_config.xml:74-82`）。用 `javap` 查 Material 1.14.0 的 `BaseSlider`：`setValuesInternal` 只置 `dirtyConfig` 并 `postInvalidate()`，`validateValues` 要经 `onDraw` 或 `updateTicksCoordinates` 才执行，对越界值和不在 `valueFrom` 加步长整数倍上的值抛 `IllegalStateException`；「动作」页初始 `gone`（`fragment_group_config.xml:86`、`fragment_app_config.xml:85`），所以在切到该页时崩溃。界面也改不回来：不拖滑块时 `saveToActionConfig`（`ActionConfigManager.kt:107`）把滑块里的原值写回，`AppConfigFragment.kt:219` 的 `resetConfig()` 没有调用方。不成立的部分与调级：应用自己写不出这种值，`compressLevel` 只经 `ActionConfigManager.kt:107` 从滑块写入，滑块自引入起一直是 1 到 9、步长 2（`git log` 查 `include_action_config.xml`），默认值为 3，所以「同步对端写入」只能是把对端的手工改动同步过来；快照不受影响，`ZstdCompressor.kt:345-352` 把未知等级映射为 zstd 2 级；影响限于该分组或应用的「动作」页，与本轮 r08-3 按低处理的同族空值崩溃一致。级别：中→低。与 r08-3 的 `compressLevel` 部分是同一缺陷，但 r08-3 的核对已把这部分收窄出去、写明按本条处理，它的方案也把收敛交给本条，所以本条不判重复，方案写在这里。 |

**方案**

- 问题类：从不可信 JSON 读到的压缩等级不经收敛就交给离散滑块，越界或不在刻度上的值在绘制时抛异常。
- 不变量：任何整数 `compressLevel` 都不会让配置弹窗崩溃；滑块只接收 1、3、5、7、9；用户没拖滑块时保存写回文件里的原值，快照效果不因保存别的选项而改变（未知等级在快照侧仍按 zstd 2 级），标签如实把原值显示为「未知」；用户拖动后才写滑块值。
- 改动：`ActionConfigManager.setCompressLevel` 用新纯函数（例如 `snapCompressLevel`：先限制在 1 到 9，再取最近的奇数，等距取较小者）得到滑块值再赋给 `sliderCompressLevel`，同时记下载入的原值，标签用原值调 `updateCompressLevelLabel`（不在 1、3、5、7、9 时显示已有的「未知」）；`getCompressLevel()` 在滑块没被用户拖动时（`addOnChangeListener` 的 `fromUser` 置标记）返回原值，拖动后返回滑块值。
- 不改：`ActionConfig.fromJson` 保留 `compressLevel` 原值（与 r08-3 的方案一致，`GroupConfigTest`、`AppConfigTest`、`GroupConfigStateTest` 用 12 作往返标记）；`ZstdCompressor.mapToZstdLevel`；滑块的范围和步长；r08-3 负责的 `compressAlgorithm` 与 `ExcludeConfig` 空值归一。
- 验证：新增 JVM 单测覆盖收敛函数：0、-5 得 1，2 得 1，4 得 3，8 得 7，10、12、19 得 9，1、3、5、7、9 不变；若把「未拖动时返回原值」抽成小类，再断言未拖动时取回 12、拖到 5 后取回 5。真机：把某分组和某应用配置的 `action.json` 改成 `"compressLevel":12` 后重启，打开配置切到「动作」页不崩，标签显示「压缩级别：12 (未知)」；只改别的选项保存，文件里仍是 12；拖到 5 保存后为 5。

**落地**（agent:launch-group-fixer，2026-11-12）：新增 `snapCompressLevel`（先限制在 1 到 9，再取最近奇数，等距取较小者）和 `CompressLevelSelection`。滑块用收敛值，标签用原值，不在 1/3/5/7/9 时仍显示已有的「未知」。用户没拖动时 `getCompressLevel()` 返回原值，`fromUser` 之后返回滑块值。`CompressLevelTest` 覆盖收敛表，以及原值 12 未拖动仍为 12、拖到 5 后为 5。未改 `ActionConfig.fromJson` 和滑块范围。未做：跑测试、真机。
