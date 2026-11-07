# r08 存档页、制作恢复编排与批处理

通读了 `app/src/main/java/tiiehenry/android/app/snapshot/main/launch` 下的全部 54 个源码文件与 `app/src/test/java/tiiehenry/android/app/snapshot/main/launch` 下的 7 个测试文件，涵盖存档页主列表与搜索投影（`LauncherFragment`、`LauncherViewModel`、`GroupsAdapter`、`GroupItemAdapter`、`GroupActionsController`、`ArchiveListItem`、`PathRegistrationUi`）、单次快照与进度弹窗（`SnapshotCreator`、`SuccessSnapshotInfo`、`progress/*`）、分组批量存档与批量恢复（`GroupBatchArchiver`、`GroupBatchRestorer`、`GroupBatchRestorePlanner`、`GroupBatchRestoreDialog`、`ArchiveResolver`、`RestoreRecordStore`、`RestoreRecordWriter`、`GlobalBatchRunner`）、存档长按弹窗（`ArchiveItemAdapter`、`ArchiveItemPopupMenu`）、配置与文件选择器（`ActionConfigManager`、`ShotOptionsManager`、`VersionRetentionManager`、`ExcludePatternsManager`、`ExtraItemsManager`、`ExtraItemAdapter`、`fragments/*`）以及分组、分组集、排序与新增弹窗（`group/*`、`groupset/*`、`groupsort/*`、`addgroup/*`、`app/*`、`exception/*`），并对照了 `AGENTS.md`、`docs/requirements/snapshot-safety.md`、架构审查 `r09`/`r11` 及第二期加固计划。

没有发现问题的部分：`LauncherFragment` 与 `LauncherViewModel` 的搜索过滤、折叠态投影（`archiveDisplayCollapsed`）、跳转消费门禁（`canConsumeNavigateAfterSubmit`）及粘性分组集头（`GroupSetStickyHeader`）计算一致；`GlobalBatchRunner`（`launchGlobalBatch`）与 `SnapshotCreator.launchWithFinish` 均以 `CoroutineStart.ATOMIC` 启动并在 `NonCancellable` 下完成收尾回调；`GroupBatchRestorePlanner`、`ArchiveResolver`、`RestoreRecordStore` 的范围计数、策略回退与 JSON 解析逻辑和单测吻合；`ArchiveItemAdapter` 的锁定切换与重命名均已接入 `PackageOpGuard.withPackageOp`。剩余风险：`SnapshotCreator.kt:339-352` 在 `finally` 中先释放 `PackageOpGuard` 再执行 `releasePackageAfterSnapshot` 和 `ArchiveManager.reloadArchives`（已在架构审查 r09 导言记录）；`GroupBatchArchiver.kt:78` 的强制取消只置 `isForceCancelled`，未对当前阻塞中的 `ITaskHandler` 调用 `cancel()`（属第二期加固计划第 1/5 批 `TaskSession` 范围）；`ArchiveItemPopupMenu.kt:223-228` 重命名存档后仅刷新弹窗内部列表，未同步更新 `RestoreRecordStore` 中的 `archiveName` 及外层分组卡片与 `SnapshotViewModel`。共发现 6 条问题。

## r08-1 `GroupSortBottomSheet` 在分组集展开时允许直接交换顶层项，导致集内成员行与所属分组集错位并在收起时越界崩溃或覆写其他项

状态：成立。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/groupsort/GroupSortBottomSheet.kt:79-83`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/groupsort/GroupSortBottomSheet.kt:132-140`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/groupsort/GroupSortBottomSheet.kt:170-201`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/groupsort/GroupSortAdapter.kt:14`
- 触发条件：在存档页打开「排序分组」弹窗（`GroupSortBottomSheet`），点击展开任意一个含有成员分组的分组集（`SortableItem.Root` 的 `expanded = true`，其后插入若干 `SortableItem.Member`），随后按住该分组集向下拖动与其他顶层分组/分组集交换，或将其他顶层项跨过已展开的分组集拖动，再点击该分组集收起或点击保存。
- 影响：`canSwap(from, to)`（`132-140`）只判断两端均为 `SortableItem.Root` 即允许交换，而 `onItemMove`（`80`）仅执行 `Collections.swap(items, from, to)` 交换两个顶层元素，留在原下标的 `SortableItem.Member` 子项会与所属分组集分离并挂到其他顶层项下方。当用户点击被拖到下方的分组集收起时，`toggleExpand(position)`（`175-179`）先执行 `items.removeAll { it is SortableItem.Member && it.setId == setId }` 移除了排在 `position` 前面的子项，列表缩短后仍用旧 `position` 执行 `items[position] = item.copy(expanded = false)`：若 `position >= items.size` 直接抛 `IndexOutOfBoundsException` 崩溃；若列表末尾还有其他顶层项，则会把无辜的顶层项覆写成重复的分组集，点击保存后写坏 `GlobalConfig.archiveRoots`（或触发 `AppDataRepository.saveArchiveRootsOrder` 的 `check` 失败）。此外，`GroupSortAdapter` 继承自 `ListAdapter`，`onItemMove`（`80-81`）只改 `items` 并调 `notifyItemMoved` 而未更新 `currentList`，拖拽后 `ListAdapter` 内部快照与 `items` 失步。
- 修复方向：拖动顶层 `SortableItem.Root` 前自动收起已展开的分组集（或将分组集与其展开的 `Member` 视作连续块整体移动，禁止单个 `Root` 落入某个已展开分组集的 `Member` 区间内）；`toggleExpand` 收起时按移除子项后的实际下标（`items.indexOfFirst { it is SortableItem.Root && it.root == item.root }`）写回 `expanded = false`；`onItemMove` 同步通过 `submitList(items.toList())`（或改用普通 `RecyclerView.Adapter`）保持数据源一致。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v08-verifier | 成立 | `GroupSortBottomSheet.kt:132-140` 的 `canSwap` 对任意两个 `SortableItem.Root` 都返回 `true`，而 `:79-83` 的 `onItemMove` 仅调用 `Collections.swap(items, from, to)` 交换两个下标，既未连带移动已展开的 `SortableItem.Member`，又在跨越多行交换时与 `adapter.notifyItemMoved(from, to)` 的位移语义不一致。当已展开的分组集被换到其 `Member` 行下方再点击收起时，`:178` 的 `items.removeAll` 先删掉前面的 `Member` 行，`:179` 仍写 `items[position] = item.copy(expanded = false)`，会越界抛 `IndexOutOfBoundsException` 或覆盖后续顶层项，保存时 `:210-212` 调 `AppDataRepository.kt:770-773` 先写坏 `GlobalConfig.archiveRoots` 再触发 `check` 异常。此外 `GroupSortAdapter.kt:14`、`:30` 继承 `ListAdapter` 用 `getItem(position)` 取数据，拖拽时未 `submitList` 会使 `currentList` 与 `items` 失步。 |

**方案**

- 把 `GroupSortBottomSheet.kt` 的列表状态变换抽成纯函数（如 `moveSortItem`、`toggleSetExpand`）：当存在任意 `expanded == true` 的 `SortableItem.Root` 时，禁止顶层 `Root` 跨过或与展开集交换（或在开始拖动 `Root` 时先收起展开的分组集），只允许相邻同级项移动。
- 在 `GroupSortBottomSheet.kt:174-180` 收起分组集时，先执行 `removeAll` 移除该 `setId` 的 `SortableItem.Member`，再通过 `items.indexOfFirst { it is SortableItem.Root && it.root == item.root }` 定位当前下标写回 `expanded = false`。
- 将 `GroupSortAdapter` 改为持有列表或每次变更统一调 `submitList(items.toList())`，守住「每个展开集的所有 `Member` 行严格紧跟在该 `Root` 之后，且保存前后 `Root` 集合不变」的不变量；新增 `GroupSortListTest` 覆盖展开后拖拽、收起与提取保存顺序。

**落地**（agent:launch-fixer，2026-11-07）：按方案三条做。新增 `groupsort/GroupSortList.kt`，`canDrag`、`canMove`、`move`、`expand`、`collapse`、`memberOrder`、`roots` 都是纯函数：有任何分组集展开时顶层 `Root` 不可拖动（`ItemTouchHelper.getDragDirs` 返回 0，长按不会抬起），成员行只能与同集成员移动；`move` 改为取出再插入，与 `notifyItemMoved(from, to)` 同语义，不再交换两端；`expand`、`collapse` 都按分组集身份重新定位，不用旧下标。`GroupSortAdapter` 从 `ListAdapter` 改为持有列表的普通 `RecyclerView.Adapter`：拖动走 `submitMove`（只发 `notifyItemMoved`），展开收起走 `submit`（同步 `DiffUtil`），弹窗不再自己维护第二份 `items`，`saveSortOrder` 从适配器列表取 `roots` 与集内顺序。选了「展开时禁止拖顶层」而不是「开始拖动时自动收起」：拖动中途改列表会让 `ItemTouchHelper` 持有的位置失效。界面上没有提示「先收起才能拖顶层」，展开集的 ▾ 标记还在。`GroupSortListTest` 7 例覆盖：全部收起时顶层自由移动、取出插入语义、展开时顶层不可拖、成员只在本集内移动、展开收起往返不变、成员行在前时收起仍按身份定位、保存用的 `roots` 不受展开和成员移动影响。未做：真机验收（展开集后长按顶层项不应抬起；收起后再拖顶层并保存，重开弹窗顺序一致）。

## r08-2 分组卡片进入自定义拖拽排序模式后隐藏原排序按钮，而显示的完成按钮 `btnConfirm` 未绑定点击事件，导致无法正常退出排序模式

状态：成立。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:105-121`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupActionsController.kt:207-216`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:291-304`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:436-441`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:85-89`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:147`、`app/src/main/res/layout/item_group.xml:52-63`
- 触发条件：在分组卡片上将排序方式切换为「自定义排序」（`SortConfig.SORT_TYPE_CUSTOM`），然后长按卡片右上角的排序按钮 `btnMove` 进入组内应用拖拽排序模式（`isSortMode = true`）。
- 影响：进入排序模式后，`toggleSortMode` 调用 `syncChromeVisibility()` -> `actionsController.updateButtonVisibility(show = false, ...)`（`GroupActionsController.kt:207-216`），将 `btnMove`、`btnAdd`、`btnTune`、`btnRefresh`、`btnBatch` 全部设为 `View.GONE`，并把右上角勾选按钮 `binding.btnConfirm`（`contentDescription="@string/desc_confirm_sort"`）设为 `View.VISIBLE`。但 `GroupActionsController` 与 `GroupsAdapter` 全程未给 `binding.btnConfirm` 设置 `OnClickListener`，点击勾选按钮没有任何反应；而原有的 `btnMove` 已隐藏，用户无法再次长按退出。卡片一直卡在 `isSortMode = true`，所有工具栏按钮消失，点击或长按组内应用只会触发拖拽而无法启动应用、恢复存档或弹出存档菜单，除非用户发起搜索或将卡片滚出屏幕触发回收重绑。
- 修复方向：在 `GroupActionsController.setupActions` 中为 `binding.btnConfirm` 绑定点击监听：当 `groupViewHolder.isSortMode` 为真时调用 `groupViewHolder.toggleSortMode(group, binding.groupRecyclerView.adapter as GroupItemAdapter)` 退出排序模式并恢复工具栏按钮。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v08-verifier | 成立 | 全仓检索 `btnConfirm` 确认 `item_group.xml:52-63` 的 `binding.btnConfirm` 只在 `GroupActionsController.kt:215` 切换可见性，在 `GroupActionsController.kt` 与 `GroupsAdapter.kt` 中均未设置 `setOnClickListener`。长按 `btnMove`（`GroupActionsController.kt:111-118`）调用 `GroupsAdapter.kt:291-304` 的 `toggleSortMode` 进入 `isSortMode = true` 后，`:436-441` 的 `syncChromeVisibility` 将 `btnMove` 等 5 个按钮全部隐藏并显示 `btnConfirm`，同时 `GroupItemAdapter.kt:85-89`、`:147`、`:191-194`、`:232-240` 在 `isSortMode` 下拦截触摸为拖拽并屏蔽点击和长按，导致卡片无法通过界面按钮退出排序模式。 |

**方案**

- 在 `GroupActionsController.kt` 的 `setupActions` 中为 `binding.btnConfirm` 设置 `setOnClickListener`，直接调用 `groupViewHolder.exitSortModeIfActive()`（`GroupsAdapter.kt:284-289`）。
- 在 `GroupActionsController.kt:218-225` 的 `setBatchRunning` 中同步设置 `binding.btnConfirm.isEnabled = !running`，守住「`isSortMode == true` 时右上角 `btnConfirm` 可见且点击必定退出拖拽排序、恢复工具栏按钮」的不变量。
- 验证：单测或手测在自定义排序分组上长按 `btnMove` 进入排序模式后点击 `btnConfirm`，断言 `isSortMode` 回到 `false`、工具栏按钮恢复显示、组内应用点击与长按恢复正常。

**落地**（agent:launch-fixer，2026-11-07）：`btnConfirm` 的点击监听放在 `GroupsAdapter.GroupViewHolder` 的 `init` 里，只调 `exitSortModeIfActive()`，没有写进 `GroupActionsController.setupActions`（该文件本轮由 agent:config-fixer 在改）。`exitSortModeIfActive` 读的是持有者当前的 `boundGroup` 和 `itemAdapter`，卡片复用到别的分组时也不会退到上一组，所以绑一次就够。方案第二条（`setBatchRunning` 里禁用 `btnConfirm`）有意没做：排序模式下工具栏其他按钮全部隐藏，`btnConfirm` 是唯一的退出入口，批量运行中禁用它会把卡片锁在排序模式；退出排序只是卸下 `ItemTouchHelper` 并刷新组内列表，和批处理不冲突。`LaunchUiSourceGuardTest` 的 `sort mode confirm button exits sort mode` 用源码扫描守住这条监听（项目单测没有 Android 运行时）。未做：真机验收（自定义排序分组长按 `btnMove` 进入排序，点右上角勾选退出，工具栏恢复、点击组内应用能启动）。

## r08-3 `ShotOptionsManager` 与 `ActionConfigManager` 在控件监听中直接原地修改共享配置对象，未点保存关闭弹窗后改动仍在内存生效并会被顺带写盘

状态：成立。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/ShotOptionsManager.kt:45-74`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/ActionConfigManager.kt:48-65`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:47`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:101-140`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/group/GroupConfigFragment.kt:193-207`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:64`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:102-145`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:198-217`
- 触发条件：打开分组配置弹窗（`GroupConfigFragment`）或应用单独配置弹窗（`AppConfigFragment`），切换任意备份数据项 Chip（`apk`/`data`/`user`/`user_de`/`obb`/`media`）、勾选或取消「跟随快速存档」（`cbAutoSnapshot`）或「归档后卸载」（`cbUninstallArchived`）、或拖动压缩等级滑块（`sliderCompressLevel`），随后不点击右上角保存按钮（`btnSave`），直接下滑、点击外部或按返回键关闭弹窗。
- 影响：`GroupConfigFragment` 直接传入 `group.config` 活引用，`AppConfigFragment` 直接传入 `AppConfigManager` 全局缓存中的 `AppConfig` 单例。虽然两个 Fragment 都设计在点击 `btnSave` 时才调 `saveConfig()`，但 `ShotOptionsManager.setupCompressItemListeners()`（`45-74`）和 `ActionConfigManager.setupListeners()`（`48-65`）在每次控件状态变化时已直接修改了底层 `shotConfig.items`、`actionConfig.isAutoSnapshot`、`actionConfig.isUninstallArchived` 和 `actionConfig.compressLevel`。用户取消弹窗后，未保存的改动仍留在内存缓存中：后续制作单次快照（`SnapshotCreator.kt:139-143`）或批量存档（`GroupBatchArchiver.kt:38-46`）会直接按被取消的选项执行（如漏备份数据项，或在备份完成后将应用卸载）；对分组配置而言，之后只要触发任意一次 `group.config.save()`（如切换应用锁定 `ArchiveItemPopupMenu.kt:136,140`、切换组内排序 `GroupActionsController.kt:181` 或拖拽应用排序 `GroupsAdapter.kt:350`），就会把这些未保存的改动一并写入 `shot.json` 和 `action.json`。
- 修复方向：去掉 `ShotOptionsManager.updateCompressItems` 与 `ActionConfigManager.setupListeners` 中对 `shotConfig`、`actionConfig` 字段的实时写回（滑块监听只调用 `updateCompressLevelLabel(level)` 更新预览文案），统一只在点击保存执行 `saveConfig()` 时通过 `getCompressItems()` 和 `saveToActionConfig()` 将界面状态写入配置对象并落盘。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v08-verifier | 成立 | `GroupConfigFragment.kt:47`、`:109-140` 与 `AppConfigFragment.kt:64`、`:109-145` 分别将内存中的 `group.config` 和 `AppConfigManager.getInstance().getConfig(...)` 活引用传给 `ShotOptionsManager` 与 `ActionConfigManager`。`ShotOptionsManager.kt:45-74` 在 6 个 Chip 监听中直接改写 `shotConfig.items`，`ActionConfigManager.kt:48-65` 在复选框与滑块监听中直接改写 `actionConfig.isAutoSnapshot`、`isUninstallArchived` 和 `setCompressLevel`，而两个 Fragment 在取消关闭时不会调用 `load()` 还原。未保存的改动既会被 `SnapshotCreator.kt:139-143` 与 `GroupBatchArchiver.kt:38-46` 直接读取生效，又会在后续 `GroupConfig.kt:113-124` 的 `save()`（如锁定切换或排序保存）时被一并写入 `shot.json` 和 `action.json`。 |

**方案**

- 删除 `ShotOptionsManager.kt:45-74` 的 `setupCompressItemListeners` 与 `updateCompressItems`（`getCompressItems()` 已在 `saveConfig` 时从各 Chip 的 `isChecked` 读取），并在 `GroupConfigFragment.saveConfig` 与 `AppConfigFragment.saveConfig` 中统一通过 `shotOptionsManager` 写回 `shotConfig`。
- 删除 `ActionConfigManager.kt:48-64` 中对 `actionConfig.isAutoSnapshot`、`actionConfig.isUninstallArchived` 和 `actionConfig.setCompressLevel(level)` 的即时赋值，滑块监听仅保留 `updateCompressLevelLabel(level)`，统一在 `saveToActionConfig`（`:112-118`）中写回。
- 守住「未点击 `btnSave` 关闭配置弹窗时，`GroupConfig` 与 `AppConfig` 内存字段和磁盘文件均保持打开前状态」的不变量；验证：打开配置弹窗改动各项后直接关闭，断言 `shotConfig.items` 与 `actionConfig` 各字段不变且重开弹窗显示原值。

**落地**（agent:launch-fixer，2026-11-07）：按方案前两条只改两个管理器。`ShotOptionsManager` 删掉 6 个 Chip 监听与 `updateCompressItems`，`ActionConfigManager` 删掉 `cbAutoSnapshot`、`cbUninstallArchived` 的即时赋值，滑块监听只调 `updateCompressLevelLabel`；两者的配置参数从 `private var` 改为 `private val`，类注释写明只在 `loadConfig` 读取。`GroupConfigFragment.saveConfig` 与 `AppConfigFragment.saveConfig` 本来就经 `getCompressItems()`、`saveToActionConfig()` 写回全部字段，没有改动，因此不需要 agent:config-fixer 配合；未点保存时控件状态只留在界面上，弹窗关闭即丢弃。同一弹窗里的 `VersionRetentionManager`（只在 `saveToConfig` 写）、`ExcludePatternsManager`（加载时复制成自己的映射）、`ExtraItemsManager`（自己的列表，启用切换先 `copy()`）核对过，都已经是保存时才提交。`LaunchUiSourceGuardTest` 两例用源码扫描守住：`ShotOptionsManager` 不出现 `shotConfig.x =`，`ActionConfigManager` 在 `saveToActionConfig` 之外不出现 `actionConfig.x =` 或 `actionConfig.setX(`。未做：真机验收（改 Chip、复选框和滑块后下滑关闭，重开显示原值；再切换一次应用锁定触发 `group.config.save()`，`shot.json`、`action.json` 不变）。需求已补：AS-22（配置弹窗不点保存就不生效），`LaunchUiSourceGuardTest` 已标验收（agent:spec-writer，2026-11-07）。

## r08-4 `GroupItemAdapter` 与 `ArchiveItemPopupMenu` 在主线程协程上直接执行 `ArchiveManager` 删档与重载，阻塞主线程且在文件服务需重连时触发主线程检查崩溃

状态：成立。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:248-253`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:308-327`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:371-387`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:390-410`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemPopupMenu.kt:223-228`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemPopupMenu.kt:239-244`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:30-163`
- 触发条件：在存档页长按应用打开 `ArchiveItemPopupMenu`（触发 `reloadArchives`），或在弹窗中执行删除单份存档（`deleteArchive`）、清空全部存档（`clearAllArchives`）、彻底删除应用（`deleteAppCompletely`）、重命名存档后的刷新（`onRenameSuccess`）。
- 影响：`GroupItemAdapter` 与 `ArchiveItemPopupMenu` 均使用 `viewModel.viewModelScope.launch { ... }` 启动协程且未指定 `Dispatchers.IO`（默认运行在 `Dispatchers.Main.immediate`），而 `ArchiveManager.deleteArchive`、`clearAllArchives`、`deleteAppCompletely` 和 `reloadArchives` 虽然声明为 `suspend fun`，内部却没有 `withContext(Dispatchers.IO)`（调用方在 `GroupItemAdapter.kt:373, 393` 和 `ArchiveItemPopupMenu.kt:241` 后续还写了多余的 `withContext(Dispatchers.Main)`，误以为前面已在后台线程）。这导致：
  1. 全部 Root 文件系统 Binder IPC（`fs.listDir`、`fs.fileType`、`fs.openFile`、`fs.delete`）以及删除后回收共享 APK 时遍历读取该包全部快照清单与实例目录（`cleanupArchivedApks` -> `sharedApkReferencedOnDisk`）都在主线程同步执行，存档较多时直接卡顿主线程；
  2. 一旦后台 Root 服务或文件服务断开需要重连，`SnapshotApp.getInstance().fileSystem` 进入 `FileSystemProviderImpl.provide()`，在主线程触发 `check(Looper.myLooper() != Looper.getMainLooper())` 抛 `IllegalStateException`，且 `deleteArchive` 与 `reloadArchives` 外层未捕获，直接造成应用崩溃（架构审查 r04-2 只覆盖了 `SnapshotViewModel.appDeps()`，未覆盖这五处直接调 `ArchiveManager` 的入口）。
- 修复方向：在 `ArchiveManager.deleteArchive`、`clearAllArchives`、`deleteAppCompletely` 和 `reloadArchives` 内部统一用 `withContext(Dispatchers.IO)` 包裹文件系统与 `AppManager` 访问（或在 `GroupItemAdapter` 与 `ArchiveItemPopupMenu` 的五处 `launch` 中把 `ArchiveManager` 调用放进 `withContext(Dispatchers.IO)`，UI 更新留在主线程）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v08-verifier | 成立 | `GroupItemAdapter.kt:308`、`:371`、`:391` 与 `ArchiveItemPopupMenu.kt:224`、`:239` 都在 `LauncherViewModel.viewModelScope`（默认 `Dispatchers.Main.immediate`）上直接调用 `ArchiveManager`，而 `ArchiveManager.kt:30-163` 的 `deleteArchive`、`clearAllArchives`、`deleteAppCompletely`、`reloadArchives` 内部均未切 `Dispatchers.IO`。不仅全部 `fs` IPC 与 `sharedApkReferencedOnDisk` 清单扫描落在主线程，且四个方法都在 `try` 块之前求值 `val fs = SnapshotApp.getInstance().fileSystem`（`ArchiveManager.kt:35`、`:91`、`:137`、`:156`），一旦服务重连走入 `FileSystemProviderImpl.kt:107`、`:127` 的主线程 `check`，四个入口都会直接在主线程抛未捕获的 `IllegalStateException` 崩溃；架构审查 r04-2 仅覆盖 `SnapshotViewModel.appDeps()`，未包含此处。 |

**方案**

- 在 `ArchiveManager.kt` 的 `mutate`（`:179-188`，覆盖 `deleteArchive`、`clearAllArchives`、`deleteAppCompletely`）和 `reloadArchives`（`:155-163`）内部统一用 `withContext(Dispatchers.IO)` 包裹 `fileSystem` / `appManager` 获取及文件操作，并将 `val fs = SnapshotApp.getInstance().fileSystem` 移入 `try` 块内。
- 守住「`ArchiveManager` 的所有 `suspend` 入口无论从哪个调度器调用，均不在主线程解析 `Providers` 或执行文件系统 IPC」的不变量；顺手清理 `GroupItemAdapter.kt:373`、`:393` 和 `ArchiveItemPopupMenu.kt:241` 中冗余的 `withContext(Dispatchers.Main)`。
- 验证：新增源码扫描或调度器单测确认 `ArchiveManager` 入口在 `Dispatchers.IO` 下求值依赖，并在杀掉 root 服务进程后长按应用打开弹窗或删档验证不崩溃。

**落地**（agent:mainthread-fixer，2026-11-07）：按方案第一条在 `ArchiveManager` 内部收口。`mutate` 把 `block` 包进 `withContext(Dispatchers.IO)`（在 `withPackageOp` 取锁之后、finally 同步释放之前，取消时锁照常释放），`deleteArchive`、`clearAllArchives`、`deleteAppCompletely` 因此无论从哪个调度器调用都在 IO 上解析 `fileSystem` 并做文件操作；`reloadArchives` 整体改为 `withContext(Dispatchers.IO)`。`clearAllArchives`、`deleteAppCompletely` 的 `val fs = SnapshotApp.getInstance().fileSystem` 移进各自的 try，`deleteArchive` 改在 `deleteArchiveThenCleanup` 的 `delete` lambda 里取（那里已有 catch），解析失败得到 `Done(false)` 而不是抛到主线程协程。`GroupItemAdapter.clearAllArchives` / `deleteAppCompletely` 与 `ArchiveItemPopupMenu` 打开弹窗时的冗余 `withContext(Dispatchers.Main)` 删除，调用方仍在 `LauncherViewModel.viewModelScope`（主线程）上只做界面更新。时间线批删、保留策略、`SnapshotCreator` 本来就在 IO 上，多一次同调度器切换。`RootDepsOffMainThreadTest` 的 `ArchiveManager mutations and reload switch to the io dispatcher themselves` 用源码扫描守住两处 `withContext(Dispatchers.IO)`。未做：真机验收（杀 root 服务进程后长按应用、删档）。需求未补：「门面方法不在主线程解析 Provider」是实现约束，不是用户可见行为，不立需求条目；`AGENTS.md` 已有的那句（`fileSystem` 和 `users` 在 IO 线程取得）补上 `ArchiveManager` 的改写与重载，由 `RootDepsOffMainThreadTest` 守住（agent:spec-writer，2026-11-07）。

## r08-5 `SnapshotCreator` 在快照已发布后执行 `afterCommit` 取消检查与卸载，抛错时跳过保留策略并将已落盘的快照报告为失败

状态：成立。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:270-305`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:329-335`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:150-160`
- 触发条件：单次快照或分组批量存档中，`commitSnapshot` 的 `publish` 阶段已完成（临时目录已移动为 `snapshotTasks.finalDir`，且 `meta-info.pending.json` 已改名为正式 `meta-info.json`，`published = true`），随后进入 `afterCommit` 阶段（`SnapshotCreator.kt:283-291`）时：
  1. 用户在批量存档中刚好点下强制取消（`isCanceled.get() == true`），`afterCommit` 首行的 `checkCanceled()`（`284`）抛出 `ArchiveFailedException("批量存档已取消")`；或
  2. 开启了「归档后卸载」（`isUninstallArchived`），但卸载失败（如系统应用或包管理拒绝，`288-289`），抛出 `ArchiveFailedException("卸载应用失败")`。
- 影响：异常被 `293-297` 捕获后虽然因为 `published == true` 保留了已提交的快照目录，但随即 `throw e` 跳到了外层 `catch (e: Exception)`（`329-335`），跳过了 `300-321` 的全部提交后处理：
  1. `RetentionPolicyExecutor.applyPolicy(item, groupConfig, appConfig)`（`302`）被跳过，新快照已落盘却不执行版本保留策略清理；
  2. `backupWarnings`（SSAID 或权限读取失败提示，`306-320`）被吞掉；
  3. 触发 `callback?.onError(e)` 而非 `callback?.onSuccess()`，进度框停留报错状态，分组批量存档（`GroupBatchArchiver.kt:150-160`）将该应用记入失败列表 `erroredList` 而不计入 `succeedList`，用户看到快照失败但磁盘和列表里实际已生成该份快照。
- 修复方向：快照一旦 `published = true` 即不可因取消而回退，去掉 `afterCommit` 内的 `checkCanceled()`；将 `uninstallHandler` 的失败以及提交后的附加步骤与快照本身的成败解耦——`published = true` 后先执行 `ArchiveManager.reloadArchives` 与 `RetentionPolicyExecutor.applyPolicy`，若卸载失败则作为提交后告警（或单独提示卸载失败）处理，不再把已成功落盘的快照当成创建失败。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v08-verifier | 成立 | `SnapshotCreator.kt:270-282` 的 `publish` 完成两步 `fs.move` 后已将 `published = true`，快照在磁盘上正式生效；但紧随其后的 `afterCommit`（`:283-291`）仍在 `:284` 调 `checkCanceled()` 并在 `:288-289` 因卸载未完成抛 `ArchiveFailedException`。异常经 `:293-297` 重抛到 `:329-335` 后，直接跳过 `:300-321` 的 `RetentionPolicyExecutor.applyPolicy`、`callback?.onSuccess()`、`loadingDialog.dismissItem()` 和 `backupWarnings` 提示，反而调用 `callback?.onError(e)` 与 `reportError(e)`，使 `GroupBatchArchiver.kt:150-160` 将已生成快照的应用计入 `erroredList`。 |

**方案**

- 去掉 `SnapshotCreator.kt:284` `afterCommit` 内的 `checkCanceled()`（最后一次取消门禁停在 `:271` `publish` 移动目录之前）；将卸载失败改为记录 `SnapshotWarning`（或提交后独立错误提示）而不抛异常中断提交流程。
- 保证 `publish` 成功后必然执行 `ArchiveManager.reloadArchives`、`RetentionPolicyExecutor.applyPolicy`、`callback?.onSuccess()`、`loadingDialog.dismissItem()` 及告警展示，守住「快照一旦发布落盘，必计为快照成功并执行保留策略」的不变量。
- 在 `SnapshotCommitTest.kt` 中补充测试：验证 `publish` 完成后即使取消标志置位或提交后附加动作报错，也不会将已发布快照回滚或报告为快照创建失败。

**落地**（agent:archive-fixer，2026-11-07）：`afterCommit` 去掉 `checkCanceled()`，最后一道取消门禁停在 `publish` 移动目录之前。卸载交给新增的纯函数 `afterSnapshotPublished(uninstall)`：卸载返回失败或抛异常时，只返回 `SnapshotWarning.UNINSTALL_FAILED`，并入 `backupWarnings`。之后照常 `reloadArchives`、执行保留策略、`onSuccess`，并在「快照已保存，但：…」提示里显示「未能卸载应用」（新增 `snapshot_warning_uninstall_failed`，三语；不再使用的 `snapshot_uninstall_failed` 已删除）。分组批量存档因此把这类应用计入成功。测试：`SnapshotCommitTest` 新增 `after publication a failed uninstall is a warning, not a failure`（卸载返回假、抛异常、成功、未开启四种）。取消标志在发布后已不再被读取，所以这条没有单独写测试。未做：批量存档的结果页不会单列「已保存但未卸载」的应用，只在单项的提示里出现。需求已补：AS-14（已发布的快照报告为成功），`SnapshotCommitTest` 已标验收（agent:spec-writer，2026-11-07）。

## r08-6 `ExtraItemsManager` 将文件选择器根路径写死为 `Download` 目录且 `FilePickerBottomSheet` 限制向上导航，导致额外项目无法浏览应用数据目录或其他存储目录

状态：收窄。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/ExtraItemsManager.kt:80-88`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/fragments/ExtraItemEditBottomSheet.kt:59`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/fragments/ExtraItemEditBottomSheet.kt:149-162`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/fragments/ExtraItemEditBottomSheet.kt:178-184`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/fragments/FilePickerBottomSheet.kt:180-200`
- 触发条件：
  1. 在应用配置页点击「添加额外项目」或编辑已有额外项目，点击路径输入框右侧的文件夹图标打开 `FilePickerBottomSheet`；
  2. 或在路径输入框中填入末尾带 `/` 的目录路径（如 `/sdcard/MyFolder/`），再点击「添加排除规则」->「浏览文件」进入子目录后点返回上级（`btnBack`）。
- 影响：
  1. `ExtraItemsManager.showEditBottomSheet`（`80-88`）注释写着「获取应用数据目录作为根路径」，实际却把 `rootPath` 硬编码为 `Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath`（如 `/storage/emulated/0/Download`）；`ExtraItemEditBottomSheet.showFilePicker`（`150-152`）中的 `rootPath.ifEmpty { "/data/user/$userId/$packageName" }` 因此永远不会生效，而 `FilePickerBottomSheet.navigateUp`（`191-199`）在 `currentPath == rootPath` 或 `parentPath.length < rootPath.length` 时拒绝向上返回，导致用户通过文件选择器只能浏览 `Download` 子目录，无法选择共享存储根目录下的其他目录或 `/data/user/{u}/{pkg}`；
  2. 当用户在 `etPath` 手动输入带尾斜杠的路径（如 `/sdcard/foo/`，长度 12）并打开 `ExtraExcludePatternBottomSheet` 浏览子目录 `bar` 后，`getParentPath` 返回规范化后的 `/sdcard/foo`（长度 11），`parentPath.length >= rootPath.length`（`11 >= 12`）为假，导致点返回按钮无法退回根路径，且选中项的 `getRelativePath`（`181-185`）因前缀不匹配会退化为绝对路径。
- 修复方向：`FilePickerBottomSheet.onCreate` 对传入的 `rootPath` 做规范化去尾斜杠（根 `/` 除外），`navigateUp` 与 `getRelativePath` 基于规范化路径判断父子关系而非字符串长度；`ExtraItemsManager` / `ExtraItemEditBottomSheet` 将默认浏览根改为外部存储根目录（`Environment.getExternalStorageDirectory().absolutePath`）或提供外部存储与应用私有目录的切换入口。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v08-verifier | 收窄 | 第 1 点完全成立：`ExtraItemsManager.kt:81` 与 `ExtraItemEditBottomSheet.kt:59` 均将 `rootPath` 硬编码为 `DIRECTORY_DOWNLOADS`，使 `ExtraItemEditBottomSheet.kt:150-152` 的 `ifEmpty` 分支成为死代码，配合 `FilePickerBottomSheet.kt:191-199` 的 `navigateUp` 限制，文件选择器被锁死在 `Download` 下；第 2 点中 `rootPath` 带尾斜杠（如 `/sdcard/foo/`）进入子目录后，`FileSystemImpl.kt:113-116` 的 `file.parent` 返回去尾斜杠的 `/sdcard/foo`（长度 11 小于 12），导致 `FilePickerBottomSheet.kt:196` 的 `parentPath.length >= rootPath.length` 为假而无法退回根路径，这也成立。不成立的是第 2 点末尾：当 `rootPath` 仅为尾斜杠 `/sdcard/foo/` 时，`loadFilesInternal`（`FilePickerBottomSheet.kt:262`）拼出的子项路径如 `/sdcard/foo//bar` 或二级返回后的 `/sdcard/foo/bar/baz` 仍以 `/sdcard/foo/` 开头，`getRelativePath`（`:181-185`）经过 `removePrefix(rootPath).removePrefix("/")` 仍返回相对路径，只有在 `etPath` 含未 `.trim()` 的空白（`ExtraItemEditBottomSheet.kt:181`）或中间含 `//` 被 `getParentPath` 规范化后才会因前缀不匹配退化为绝对路径。 |

**方案**

- 在 `FilePickerBottomSheet.kt` 中抽取出纯函数正规化 `rootPath` 与 `currentPath`（`trim()` 后用 `Paths.get(path).normalize().toString()` 去掉尾斜杠与冗余分隔符），`navigateUp` 与 `getRelativePath` 均基于正规化后的 `Path.startsWith` / `relativize` 计算，不再用字符串长度比较，`loadFilesInternal`（`:262`）改用 `Paths.get(path, fileName).toString()` 拼接。
- 在 `ExtraItemsManager.kt:80-88` 与 `ExtraItemEditBottomSheet.kt:59`、`:150-155` 中，将默认浏览根改为当前用户外部存储根目录（如 `/storage/emulated/$userId` 或 `Environment.getExternalStorageDirectory().absolutePath`），并在 `ExtraItemEditBottomSheet.kt:181` 传入 `binding.etPath.text.toString().trim()`。
- 新增单测覆盖 `FilePickerBottomSheet` 的路径正规化、带尾斜杠或空白 `rootPath` 下的 `navigateUp` 与 `getRelativePath` 计算。

**落地**（agent:launch-fixer，2026-11-07）：按方案做，浏览根按 [额外项目路径允许域](../../../docs/decisions/extra-item-restore-target.md) 收窄。`FilePickerBottomSheet.kt` 新增纯函数 `filePickerNormalize`、`filePickerChild`、`filePickerParentWithin`、`filePickerRelativePath`、`filePickerResolve`，都基于 `java.nio.file.Path` 的分量比较：`onCreate` 先规范化根（去空白、尾斜杠、`//`、`.`），`navigateUp` 只在父目录仍在根内时上移，不再经 `fileSystem.getParent` 在主线程做 IPC；子项路径用 `Paths.get(dir, name)` 拼接；`/sdcard/foobar` 不再被当成 `/sdcard/foo` 的子路径。`loadFiles` 里 `SnapshotApp.getInstance().fileSystem` 顺手移进 `withContext(Dispatchers.IO)`。`ExtraItemEditBottomSheet` 去掉 `rootPath` 参数和 `Download` 默认值，点路径框的文件夹图标先弹跟手菜单选浏览根：共享存储 `/storage/emulated/{userId}`、本应用 `/data/user/{userId}/{pkg}`、`/data/user_de/{userId}/{pkg}`（`ExtraItemBrowseRoot`，标签复用 `archive_data_type_user`、`archive_data_type_user_de`，新增 `extra_item_browse_shared_storage` 三语言），三处都在决策允许域之内，没有放开到 `/data/data` 全目录或其他用户；包名为空时只给共享存储。选中项经 `filePickerResolve` 拼回绝对路径，打开排除规则弹窗时传 `etPath` 的 `trim()` 值。`ExtraItemsManager` 不再传根。`FilePickerPathsTest` 7 例覆盖：规范化、带尾斜杠根下子目录返回根、上移不越过根且不把 `foobar` 当成 `foo` 的子路径、相对路径按分量计算、相对路径拼回绝对路径、三个浏览根的路径、无包名时只有共享存储。未做：根内仍能选到 `Android`、`Android/data/<其他包>` 这类决策禁止的子路径，拦截由下一轮 `ExtraItemTargets` 在 `confirmEdit` 落地（AS-06.3）；真机验收（`/storage/emulated/{u}` 对非 0 用户在 root 服务的挂载命名空间里是否可列出，三个根各选一次并保存，带尾斜杠的路径打开排除规则浏览后能退回根）。
