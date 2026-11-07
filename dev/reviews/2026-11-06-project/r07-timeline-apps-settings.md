# r07 主壳、时间线、应用页与设置关于页

通读了 `MainActivity.kt`、`main/timeline`（`TimelineFragment`、`TimelineViewModel`、`TimelineRepository`、`TimelineBatchOperator`、`TimelineAdapter`、`RestoreStrategyDialog`、`TimelineDateRanges`、`TimelineGrouping`、`TimelineHeatmapView`、`TimelineStickyHeaderDecoration`、`TimelineTextHighlight`、`TimelineListItem`、`TimelineModels`）、`main/apps`（`AppsFragment`、`BaseAppsFragment`、`AppsListComponent`、`AppsViewModel`、`AppsAdapter`、`AppListItemBinder`、`AppsItemPopupMenu`、`AppsPopupGroupAdapter`、`AppsCatalogUi`）、`main/selectapp`（`SelectAppFragment`、`SelectAppAdapter`）、`main/settings`（`SettingsActivity`、`IgnoreAppsFragment`、`IgnoreAppsConfig` 及 `about/` 下全部 8 个文件）、三份 `strings.xml`、相关 layout 资源以及 `app/src/test/java/tiiehenry/android/app/snapshot/main/{timeline,apps,settings}` 下的全部单元测试；对照了 `AGENTS.md`、`docs/guides/getting-started/ui-shell.md`、`docs/systems/timeline/INDEX.md`、`docs/systems/snapshot/APPS_TAB_ITEM_POPUP.md`、2026-11-06 架构审查（r01–r11）及架构加固第二期计划。

没有发现问题的部分：关于页（`AboutActivity`、`OpenSourceActivity`、`AboutValueDialog`、`AboutActions`、`AboutRows`、`AboutText`、`AboutContent`、`AboutChrome`）的状态保存、外链与剪贴板降级、无障碍描述和单测均完备；`AppsCatalogUi` 的加载态契约（`!catalogLoaded || isAppsLoading || isLocalProcessing`）与退避重试、`TimelineDateRanges` 的时区与夏令时换算、`TimelineRepository` 的左闭右开区间与快照拷贝、`IgnoreAppsConfig` 的三态加载保护、三份 `strings.xml` 的键值与格式化占位符对齐均无异常。已被架构审查或加固计划覆盖的既有项（如 `TimelineBatchOperator` 的 `isForceCancelled` 空操作、`AppsFragment` 卸载提示占用文案、`MainActivity` 主线程调 `Shell.getShell().isRoot`、导出未附带共享 APK）不再重复计入。剩余风险：`SelectAppFragment` 的 `onAppsSelected` 通过实例字段而非 `FragmentResultListener` 传回回调，若弹出期间发生进程重建则回调丢失；本路共发现 6 条问题。

## r07-1 「忽略应用」在应用页和分组选应用页均未启用过滤，且忽略页不观察目录加载、修改后不刷新应用列表

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/BaseAppsFragment.kt:38`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsFragment.kt:20`、`app/src/main/java/tiiehenry/android/app/snapshot/main/selectapp/SelectAppFragment.kt:42`、`app/src/main/java/tiiehenry/android/app/snapshot/main/selectapp/SelectAppFragment.kt:56`、`app/src/main/java/tiiehenry/android/app/snapshot/main/selectapp/SelectAppFragment.kt:72`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:138-140`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:180-199`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:64-67`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:107-143`、`app/src/main/res/values/strings.xml:28`
- 触发条件：用户在「设置 → 忽略应用」中添加任意应用后，返回主页查看「应用」Tab，或在存档页点击分组 `+` 打开 `SelectAppFragment` 选择应用；或冷启动后在后台应用目录尚未拉取完成时立即进入「设置 → 忽略应用」。
- 影响：
  1. `BaseAppsFragment.filterIgnoredApps` 默认为 `false`（`BaseAppsFragment.kt:38`），其唯一子类 `AppsFragment` 未覆写该属性；向分组添加应用的 `SelectAppFragment.newInstance` 也固定写入 `ARG_FILTER_IGNORED = false`（`SelectAppFragment.kt:56`）；`IgnoreAppsConfig.isIgnored` 在全仓无调用方。全仓唯一将 `filterIgnoredApps` 设为 `true` 的入口是 `IgnoreAppsFragment` 自身点 `+` 时调用的 `newInstanceForIgnoreApps`。结果是被忽略的应用在应用页和分组选应用弹窗中照常展示，设置页所写「被忽略的应用不会显示在应用列表中」完全失效。
  2. 即便开启 `filterIgnoredApps`，`AppsListComponent` 只在 `snapshotViewModel.appsList` 发射时才执行 `bindCatalog` 过滤忽略项（`AppsListComponent.kt:116-118`、`:180-199`）；从 `SettingsActivity` 修改忽略列表返回 `MainActivity` 时，`appsList` 不会重新发射，`onResume()` 在目录已加载时也不会重跑 `bindCatalog`。
  3. `IgnoreAppsFragment` 在 `onViewCreated` 中只同步读取一次 `snapshotViewModel.appsList.value`（`IgnoreAppsFragment.kt:64`、`:109-110`），不观察 `appsList` 变化，也不在目录未加载时触发 `loadApps()`。目录尚未加载完成时进入该页，`allApps` 为空，即使 `ignored_apps.json` 非空也一直显示「暂无忽略的应用」，后台加载完成后界面不会刷新。
- 修复方向：根据产品定义在 `AppsFragment`（以及是否含 `SelectAppFragment.newInstance`）中启用 `filterIgnoredApps = true`；在 `AppsListComponent.onResume()` 中对比当前 `IgnoreAppsConfig.getIgnoredAppKeys()` 快照，变化时重新绑定或把忽略过滤放入 `AppsViewModel.applyFilter()`；`IgnoreAppsFragment` 改为观察 `snapshotViewModel.appsList` 并在目录未加载时调用 `snapshotViewModel.loadApps()`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | 逐处核实：`BaseAppsFragment.kt:38` 设 `override val filterIgnoredApps: Boolean = false` 且 `AppsFragment.kt:20` 未覆写，`SelectAppFragment.kt:56` 也固定传 `false`，只有 `SelectAppFragment.kt:72` 的 `newInstanceForIgnoreApps` 传 `true`；`AppsListComponent.kt:138-140` 的 `onResume()` 只调 `startCatalogEnsureLoop(resetAttempts = true)`，在目录已加载时直接返回不重跑 `bindCatalog`；`IgnoreAppsFragment.kt:64-67`、`:107-111` 只在 `onViewCreated` 同步读一次 `snapshotViewModel.appsList.value`。三点全部属实，级别 P2 维持。 |

**方案**

- `AppsFragment` 与 `SelectAppFragment.newInstance` 将 `filterIgnoredApps` 设为 `true`（或把忽略过滤下沉到 `AppsViewModel.applyFilter()` 中按 `filterIgnoredApps` 实时过滤）。
- `AppsListComponent.onResume()` 检查 `IgnoreAppsConfig.getIgnoredAppKeys()` 是否较上次绑定发生变化，变化时重新调用 `bindCatalog(snapshotViewModel.appsList.value.orEmpty())`。
- `IgnoreAppsFragment.onViewCreated` 改为 `snapshotViewModel.appsList.observe(viewLifecycleOwner)` 动态更新 `allApps` 并刷新列表；若 `isAppsCatalogLoaded.value != true && isAppsLoading.value != true` 则触发 `snapshotViewModel.loadApps()`。

**落地**（agent:ui-fixer，2026-11-07）：`AppsListComponent.Callbacks.filterIgnoredApps` 换成三态 `IgnoredAppsMode`：`AppsFragment` 与 `SelectAppFragment.newInstance`（向分组添加应用）用 `HIDE_IGNORED`，忽略列表读不到（`IgnoreAppsConfig` 的失败态）时照常显示全部应用，免得忽略文件损坏把应用页清空；`newInstanceForIgnoreApps` 用 `PICK_FOR_IGNORE`，读不到时不给候选（此时写入本来就会被丢弃，与原来一致）。`IgnoreAppsConfig` 新增 `ignoredKeySetOrNull()`（失败返回 null），`bindCatalog` 在后台取一次快照并记下；`onResume` 再取一次，与上次绑定时不同就用当前 `appsList` 重绑，从设置页返回即刷新。`IgnoreAppsFragment` 改为观察 `appsList`、`isAppsLoading`、`isAppsCatalogLoaded`，进入时目录未加载且不在加载就调 `loadApps()`；布局加 `progress_bar`，目录未加载（`AppsCatalogUi.shouldShowLoading`）且没有可显示的条目时显示进度，不再误报「暂无忽略的应用」。测试：新增 `AppsListFilterTest`（三种模式在列表可读/不可读时的结果）、`IgnoreAppsConfigKeySetTest`（文件缺失为空集、旧包名键归一到 user 0、读失败为 null、编辑后快照变化），`:app:testDebugUnitTest --tests 'tiiehenry.android.app.snapshot.main.*'` 全部通过。未做：真机验收（设置里加忽略后返回应用页立即消失、冷启动立刻进忽略页先转圈后出列表）。需求条目待补，建议文本见下一段。向分组添加应用的选择页也隐藏被忽略的应用，是按设置页文案「被忽略的应用不会显示在应用列表中」做的产品判断，需用户确认。

建议需求条目（由 agent:spec-writer 落位）：「被忽略的应用不出现在应用页和向分组添加应用的选择页；忽略列表读不到时这两处照常显示全部应用，挑选要忽略的应用的页面不给候选。设置里改了忽略列表，回到应用页即生效。忽略页在应用目录加载完成前显示进度，不显示为空。」需求已补：AS-23（.1 由 `AppsListFilterTest`、`IgnoreAppsConfigKeySetTest` 验收；.2 为人工验证，agent:spec-writer 以代码阅读核对）。选应用页也隐藏被忽略应用这一产品判断，需求正文里注明尚待用户确认（agent:spec-writer，2026-11-07）。

## r07-2 应用页长按菜单「加入」只从 `archiveList` 的 `GroupCard` 取候选，折叠分组集内的分组无法被加入

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsItemPopupMenu.kt:100-113`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/ArchiveListProjector.kt:60-77`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:546`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:748-750`、`docs/systems/snapshot/APPS_TAB_ITEM_POPUP.md:222-233`、`docs/systems/snapshot/APPS_TAB_ITEM_POPUP.md:305`
- 触发条件：存在处于折叠状态的分组集（新建分组集默认 `isCollapsed = true`，或在存档页点击「一键折叠」/手动折叠分组集后），用户在「应用」Tab 长按某个已安装应用并点击上排「加入」按钮。
- 影响：`ArchiveListProjector.project` 在分组集 `set.isCollapsed == true` 时只向 `archiveList` 发射 `SetHeader`，不发射该集下的任何 `GroupCard`（`ArchiveListProjector.kt:66-77`）。而 `AppsItemPopupMenu.showJoinGroupPicker` 直接从 `snapshotViewModel.archiveList.value.orEmpty().filterIsInstance<ArchiveListItem.GroupCard>()` 构建候选列表（`AppsItemPopupMenu.kt:100-102`），导致所有折叠分组集内的分组都从「选择分组」弹窗中消失；若用户的分组全部位于折叠的分组集内，点击「加入」会直接提示「没有可加入的分组」（`apps_popup_add_empty`），违背 `APPS_TAB_ITEM_POPUP.md` 允许加入集内分组的设计。
- 修复方向：提取候选分组时不要只过滤 UI 折叠态下的 `archiveList` `GroupCard`，改为由 `AppDataRepository` 或 `ArchiveListProjector` 提供忽略 `set.isCollapsed` 的全量有序 `(SnapGroup, setId)` 投影供 `showJoinGroupPicker` 使用，并补一条包含折叠分组集的 `joinTargets` 单元测试。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `ArchiveListProjector.kt:60-77` 在 `expanded = !set.isCollapsed` 为 `false` 时只把成员 ID 加入 `emittedGroupIds` 而不发射 `DraftItem.GroupCard`；`AppsItemPopupMenu.kt:100-102` 只从 `snapshotViewModel.archiveList.value` 过滤 `ArchiveListItem.GroupCard`，折叠集下的分组确实全部丢失。级别 P2 维持。 |

**方案**

- 在 `ArchiveListProjector`（或 `SnapshotViewModel`）提供忽略折叠状态的全量有序分组卡片列表（所有 `SetSnap` 按 `isCollapsed = false` 投影 `GroupCard`），`AppsItemPopupMenu.showJoinGroupPicker` 改用该列表构造 `JoinTargetCard`。
- 在 `ArchiveListProjectorTest` 或 `GroupMembershipResolverTest` 增加折叠分组集下仍能列出集内候选分组的单测。

**落地**（agent:ui-fixer，2026-11-07）：没有改 repository，候选在界面侧算。`AppsItemPopupMenu.kt` 新增纯函数 `joinCandidateOrder(roots, sets, setPaths, groups)`：把所有 `SetSnap` 视为展开，复用 `ArchiveListProjector.deriveMembers` 与 `project`，只取 `GroupCard` 的 `(groupId, setId)`，顺序与存档 Tab 全部展开时一致。`showJoinGroupPicker` 用 `GlobalConfig.archiveRoots`、`groupSetList`、`groupList` 调它，再按 id 取 `SnapGroup` 交给 `GroupMembershipResolver.joinTargets`。`docs/systems/snapshot/APPS_TAB_ITEM_POPUP.md` 的候选定义与排除项表同步改写。测试：`AppsListFilterTest` 两条（折叠集内的组按 `groupOrder` 进候选且与独立组、展开集保持存档顺序；全是空集时候选为空），通过；`ArchiveListProjectorTest` 未改仍通过。未做：真机验收。属修复，引用 `APPS_TAB_ITEM_POPUP.md` 已有的「仅有集内组 → 集内组进候选」边界，不需要新需求条目。

## r07-3 时间线批量导出在主线程解析 `fileSystem`，且二次导出到同一目录因 `overwrite = false` 必败并报「暂无成功」

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:302`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:322`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:346-357`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:369-376`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:409-419`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:58-63`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:157-169`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:201-225`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/LinkSafeFiles.kt:122-158`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:107`
- 触发条件：
  1. 在时间线页多选条目点击「导出」，跳转到系统文件夹选择器（`ACTION_OPEN_DOCUMENT_TREE`）期间后台 Root/FileSystem 服务断开，选完目录返回主线程回调 `batchOperator.batchExport`。
  2. 对同一导出父目录再次导出已导出过的快照（或上次导出中途失败/取消后残留了半成品文件的快照）。
  3. 批量导出或批量删除完成后点击进度框上的「成功项」或「失败项」按钮，或在批量操作占用期间点恢复/删除确认。
- 影响：
  1. `TimelineBatchOperator.batchExport` 在进入 `launchGlobalBatch` 切到 `Dispatchers.IO` 之前，先在主线程执行 `val fs = SnapshotApp.getInstance().fileSystem`（`TimelineBatchOperator.kt:302`，架构审查 r04-2 未覆盖此处）。若服务需重连，`FileSystemProviderImpl.provide()` 的主线程断言直接抛 `IllegalStateException` 导致崩溃；进入协程后 `fs.mkdirs(destinationPath)`（`:322`）也在 `try` 块之外，抛错会造成未捕获异常。
  2. 导出目录固定拼接为 `"$absolutePath/AppSnapshotExport"`（`TimelineFragment.kt:60`），`copyExportArchives` 传 `overwrite = false`（`TimelineBatchOperator.kt:416`）。`LinkSafeFiles.copyEntry` 遇到目标目录已存在同名子文件（如 `meta-info.json`）时抛 `FileAlreadyExistsException` 并返回 `false`，导致向同一目录重复导出或重试失败项时必然失败，且 `exportCopyFailure(false)`（`:369-376`）将单条目的失败原因写成文不对题的「暂无成功」（`timeline_batch_no_success`）。
  3. `batchExport` 全程未调用 `timelineViewModel.clearSelection()`，导出后时间线卡在多选模式且底栏保持隐藏；相反 `confirmAndRestore`（`TimelineFragment.kt:351-353`）和 `batchDelete`（`TimelineFragment.kt:300-302`、`TimelineBatchOperator.kt:145-146`）在 `tryBeginBatchOperation()` 失败被拒时仍无条件清空用户多选。此外，`executeBatchDelete`（`:157-169`）和 `batchExport`（`:289-300`）未像 `batchRestore` 那样注册 `loadingDialog.setOnSuccessListener` / `setOnFailListener`，完成框上的「成功项」「失败项」按钮点击无反应；`executeBatchDelete`（`:201-225`）把 `result.failed.add` 写在内存档循环内、把 `result.succeeded.add` 写在应用循环外，单应用多份存档删除失败时失败计数按存档数累加，与总进度（应用数）和成功数单位不一致。
- 修复方向：将 `SnapshotApp.getInstance().fileSystem` 和 `fs.mkdirs(destinationPath)` 移入 `launchGlobalBatch` 的 `try` 块内（IO 线程）；导出前清理或允许覆盖目标快照目录，并为复制失败提供专门的错误文案；仅在 `tryBeginBatchOperation()` 成功进入批处理时调用 `clearSelection()`（含导出）；为删除和导出的 `GroupItemsProgressDialog` 补齐成功/失败详情回调，并将 `executeBatchDelete` 的 `result.failed` 改为按应用条目汇总。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | 全部行号核实无误：`TimelineBatchOperator.kt:302` 在 `launchGlobalBatch` 外的主线程取 `fileSystem`；`copyExportArchives`（`:416`）传 `overwrite = false` 且 `:373` 用 `timeline_batch_no_success` 作单条失败消息；`TimelineFragment.kt:58-63` 导出后未清多选，而 `:301`、`:353` 在拿锁前就清空多选；`executeBatchDelete`（`:157-169`）与 `batchExport`（`:289-300`）均未注册 `setOnSuccessListener`/`setOnFailListener`，且 `:213-220` 在内层存档循环累加 `result.failed`。级别 P2 维持。 |

**方案**

- `TimelineBatchOperator.batchExport` 将 `val fs = SnapshotApp.getInstance().fileSystem` 与 `fs.mkdirs(destinationPath)` 移入 `launchGlobalBatch` 协程体内部（并用 `try/catch` 兜底）；`copyExportArchives` 改为 `overwrite = true`（或先删目标快照子目录），新增专门的导出复制失败文案替换 `:373` 的 `timeline_batch_no_success`。
- `batchRestore`、`executeBatchDelete`、`batchExport` 统一在 `tryBeginBatchOperation()` 成功后回调 `onStarted` 清空多选；为删除和导出的 `loadingDialog` 注册 `setOnSuccessListener` 与 `setOnFailListener`；`executeBatchDelete` 按应用条目记录一次失败。

**落地**（agent:mainthread-fixer，2026-11-07）：`TimelineBatchOperator.batchExport` 不再在主线程取 `fileSystem`，改在 `launchGlobalBatch` 的协程体里 `try { SnapshotApp.getInstance().fileSystem.also { it.mkdirs(destinationPath) } }`，解析或建目录抛错时把所有条目记为失败后返回，完成框照常收尾。`copyExportArchives` 改传 `overwrite = true`，同一目录再次导出、重试半成品都能成功（`LinkSafeFiles.copyEntry` 对已存在的目录合并、对文件替换，不跟随符号链接）；单条复制失败的原因改用新文案 `timeline_export_copy_failed`（三语）。`batchRestore`、`batchDelete`、`batchExport` 加 `onStarted` 参数，只在取得全局锁后调用；`TimelineFragment` 的恢复、删除、导出都改为在 `onStarted` 里 `clearSelection()`，被拒时保留多选，导出后退出多选。三个批处理的完成框统一经 `bindResultListeners` 绑「成功项」「失败项」。批删每个条目的删除循环抽成 `internal suspend fun deleteEntryArchives`，返回 `EntryDeleteOutcome(deletedAny, skippedLocked, failure)`，一个应用只记第一条失败、仍继续尝试其余存档；全部锁定的条目既不算成功也不算失败（与原来一致）。测试：新增 `TimelineBatchHelpersTest`（6 条：同一目录导出两次都成功、重试覆盖半成品、取消后不再复制、一个应用多份删不掉只记一次失败、抛错的删除记为失败且后续存档仍尝试、全锁定条目只计跳过）；`RootDepsOffMainThreadTest` 扫描 `batchExport` 在 `launchGlobalBatch(` 之前不出现 `fileSystem`。未做：真机验收；导出覆盖与「仅拿到锁才清多选」属行为变化，需求条目待补（本路不改 `docs/requirements/`）。需求已补：AS-12.1（批量导出覆盖已有目标），`TimelineBatchHelpersTest` 已标验收；AS-12.2（只有拿到全局批处理锁才清空多选）标为人工验证，agent:spec-writer 以代码阅读核对（2026-11-07）。

## r07-4 时间线并发查询无代际保护、已选中的「自定义」Chip 无法重开日期选择器，且退出多选后展开态失步

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:56-69`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:93-103`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:145-162`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:142-224`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:331-340`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineAdapter.kt:42-53`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineAdapter.kt:105-124`
- 触发条件：
  1. 进入时间线页触发 `bindGroupList`，或快速切换时间范围 Chip / 点击热力图单日。
  2. 已经选中「自定义」Chip（含点击热力图某一天自动切到自定义后，或冷启动恢复自定义预设后），再次点击「自定义」Chip 想修改日期区间；或在已恢复自定义区间时打开选择器并点取消。
  3. 在时间线普通模式下点击某条目展开快照详情，随后长按进入多选模式再点击取消退出多选。
- 影响：
  1. `bindGroupList` 对已有初值的 `groupList` 和 `timeRange` 注册 `observeForever` 时立即同步触发两次 `requery`，第 68 行又显式调第三次；`requery`（`TimelineViewModel.kt:93-103`）每次在多线程 `Dispatchers.Default` 上启动新协程，不取消旧 `Job` 也无代际号。当范围较大的前一次查询晚于新查询完成时，旧 `entries.postValue` 会覆盖新列表，导致列表展示旧范围条目而 `activeQueryRange` 与热力图为新范围；此时多选执行批量操作会因 `resolveEntry` 按新区间过滤而报「应用数据已失效」。
  2. `chipGroupTime` 启用了 `singleSelection="true"` 与 `selectionRequired="true"`，且只监听 `OnCheckedStateChangeListener`（`TimelineFragment.kt:144`）。一旦 `chip_custom` 已处于选中态，再次点击不会改变选中 ID，监听器不触发，用户无法再次打开 `MaterialDatePicker`。同时，`restorePersistedChip()`（`:176`）在恢复 `CUSTOM` 时把 `previousChipId` 设为 `R.id.chip_7days`，而 `revertToPreviousChip()`（`:219-224`）未置 `updatingTimeChip = true` 就调用 `chipGroupTime.check(previousChipId)`，取消选择器会把原自定义区间重置为 7 天；若 `GlobalConfig.timelinePreset` 为 `"CUSTOM"` 但起止时间戳无效，`loadPersistedTimeRange()` 回退到 7 天而 `restorePersistedChip()` 仍勾选 `chip_custom`。
  3. `TimelineAdapter.setMultiSelectMode(false)`（`TimelineAdapter.kt:45-51`）将 `expandedIds = emptySet()` 清空，但只派发 `notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)`；`onBindViewHolder` 处理 `PAYLOAD_SELECTION` 时只调用 `bindSelection`、不调用 `bindExpand`（且只取 `payloads[0]`），界面上原展开项的 `snapshotDetails` 仍保持展开、箭头仍为 180°，用户随后第一次点击该条目反而会重新加入 `expandedIds` 保持展开，需要点第二次才能收起。
- 修复方向：`TimelineViewModel.requery` 保存上一次 `Job` 并在新查询前取消（或加原子代际号校验），`bindGroupList` 去掉重复触发；为 `binding.chipCustom` 单独设置点击监听（或以 `timelineViewModel.timeRange.value` 为唯一真源同步 Chip 选中态与 `previousChipId`），`revertToPreviousChip` 改调 `checkTimeChip`；`TimelineAdapter.setMultiSelectMode(false)` 同时刷新展开态（或遍历全部 `payloads` 并在退出多选时执行 `bindExpand`）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `TimelineViewModel.kt:64-68` 与 `:93-103` 无 Job 取消或代际号；`TimelineFragment.kt:144-164` 只监听 `OnCheckedStateChangeListener`，`chip_custom` 已选中时再次点击不触发，且 `:176` 与 `:219-224` 在取消自定义选择器时会触发监听器回退到 7 天；`TimelineAdapter.kt:45-51` 清空 `expandedIds` 但 `:117-121` 在 `PAYLOAD_SELECTION` 下不调用 `bindExpand`。三点全部属实，级别 P2 维持。 |

**方案**

- `TimelineViewModel` 增加 `private var queryJob: Job? = null` 与递增代际号，`requery` 先 `queryJob?.cancel()`，在主线程比对代际号后再更新 `entries` 和 `isQuerying`。
- `TimelineFragment` 以 `timelineViewModel.timeRange.value?.preset` 驱动初始 Chip 选中态与 `previousChipId`，给 `binding.chipCustom` 增加点击监听以支持已选中时重开选择器，`revertToPreviousChip` 使用 `checkTimeChip(previousChipId)` 避免误触发监听器。
- `TimelineAdapter` 在 `PAYLOAD_SELECTION` 处理分支中同时调用 `holder.bindExpand(item.entry)`，并遍历 `payloads` 列表而非只取 `payloads[0]`。

**落地**（agent:ui-fixer，2026-11-07）：`TimelineViewModel.kt` 新增 `internal class LatestQueryRunner`（递增代际号 + 取消上一个 `Job`，查询在 `Dispatchers.Default`，结果回到 `viewModelScope` 的主线程再比对代际号），`requery` 经它写 `entries` 和 `isQuerying`，不再用 `postValue`；`bindGroupList` 去掉注册观察者后的第三次显式 `requery`（`timeRange` 恒有值，注册即触发）。`TimelineFragment`：`chipCustom` 单独挂点击监听打开日期选择器，选中变化监听对 `chip_custom` 直接返回，已选中时再点也能重开；`restorePersistedChip` 改以 `timelineViewModel.timeRange.value?.preset` 为准，持久化的自定义区间无效时勾 7 天，`previousChipId` 取当前 Chip（自定义时就是自定义）；`revertToPreviousChip` 改调 `checkTimeChip`，取消选择器不再触发选中监听把区间重置为 7 天。`TimelineAdapter.onBindViewHolder` 遍历去重后的全部 payload，`PAYLOAD_SELECTION` 同时 `bindExpand`，退出多选后原展开项立即收起。测试：新增 `LatestQueryRunnerTest`（旧查询在新查询之后算完也不覆盖新结果；先后两次查询都送达），通过。未做：真机验收（快速切 Chip、已选自定义再点、取消选择器、展开后多选再退出）。自定义 Chip 可重开、取消保留原区间属行为修正，建议需求条目：「时间线的时间范围以最后一次选择为准；已选中的『自定义』可再次点击修改区间，取消选择时保持打开前的范围。」需求已补：AS-24（.1 由 `LatestQueryRunnerTest` 验收；.2 为人工验证，agent:spec-writer 以代码阅读核对，2026-11-07）。

## r07-5 应用页重建或切回时筛选控件与 `AppsViewModel` 失步，标签预加载跨线程并发写非线程安全缓存，且选应用页多选下长按会清空已选

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/BaseAppsFragment.kt:29`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:83-85`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:96-98`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:129-135`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:189-206`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:290-297`、`app/src/main/java/tiiehenry/android/app/snapshot/app/AppFilterHelper.kt:73-98`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsViewModel.kt:44-48`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsViewModel.kt:60-63`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsViewModel.kt:123-133`、`app/src/main/java/tiiehenry/android/app/snapshot/app/tag/AppTagHelper.kt:16`、`app/src/main/java/tiiehenry/android/app/snapshot/app/tag/AppTagHelper.kt:42-47`、`app/src/main/java/tiiehenry/android/app/snapshot/app/tag/AppTagHelper.kt:69-77`、`app/src/main/java/tiiehenry/android/app/snapshot/main/selectapp/SelectAppAdapter.kt:33-38`、`app/src/main/java/tiiehenry/android/app/snapshot/main/selectapp/SelectAppAdapter.kt:134-137`、`app/src/main/java/tiiehenry/android/app/snapshot/main/selectapp/SelectAppAdapter.kt:163-168`
- 触发条件：
  1. 在「应用」Tab 输入搜索词或取消勾选「系统应用 / 用户应用」筛选图标后，切到其它 Tab（或点长按菜单跳到存档页）再切回「应用」Tab。
  2. `AppsListComponent.bindCatalog` 在 `Dispatchers.Default` 执行期间被新发射取消重入，或同时打开 `SelectAppFragment`；或用户在应用页勾选分组标签 Chip。
  3. 在 `SelectAppFragment` 长按进入多选并勾选若干应用后，再次长按任意一行。
- 影响：
  1. `BaseAppsFragment` 的 `AppsViewModel` 为 `activityViewModels()`（`BaseAppsFragment.kt:29`），切 Tab 返回重建视图时保留了 `currentQuery` 和 `currentFilterType`。但 `AppsListComponent.onViewCreated` 中 `setupFilterIconToggles` 把系统/用户两个按钮无条件重置为 `isSelected = true`（`AppFilterHelper.kt:81-83`），`CollapsibleSearchController` 也未传入 `initialQuery`（`AppsListComponent.kt:129-135`），而 `bindCatalog` 只调 `clearTagFilter()`，导致界面上搜索框收起且为空、系统与用户图标全亮，列表却仍按旧搜索词和旧系统/用户条件过滤。
  2. `bindCatalog`（`AppsListComponent.kt:189-206`）在 `Dispatchers.Default` 后台线程未检查 `generation == bindGeneration` 就直接调用 `viewModel.setAppsMap(filteredAppsMap)`；`setAppsMap` 在后台线程改写 `appsMap` 并调用 `preloadAppTags()` 遍历全量应用读写非线程安全的 `AppTagHelper.appTagsCache`（`mutableMapOf`，`AppTagHelper.kt:16`），并发重入时可触发 `ConcurrentModificationException` 或旧代际覆盖。此外，`AppsViewModel.applyFilter()` 在主线程（`viewModelScope.launch`）对每个应用逐个调用 `fs.fileType("${group.path}/${appInfo.packageName}")` 跨进程 IPC 判断分组标签（`AppTagHelper.kt:69-77`），且 `snapshotViewModel.groupList` 更新时（`AppsListComponent.kt:83-85`）未调用 `updateTagsFilter()`，分组晚于应用目录加载完成或增删改名后标签栏不更新。
  3. `SelectAppAdapter` 的长按监听直接绑定 `toggleMultiSelectMode()`（`SelectAppAdapter.kt:68`、`:134-137`）：首次长按进入多选时不会自动选中被长按项；已在多选模式下再次长按任意条目会直接翻转退出多选并 `selectedApps.clear()`，丢失全部已选应用。
- 修复方向：`AppsViewModel` 暴露 `currentQuery` 与 `currentFilterType`，`AppsListComponent` 初始化搜索框和系统/用户图标时同步现有状态；`setAppsMap` 只在主线程校验 `generation == bindGeneration` 后更新 `appsMap`，`AppTagHelper.appTagsCache` 改为 `ConcurrentHashMap`，分组标签过滤改用内存中的 `GroupMembershipResolver` 或移至后台线程，并在 `groupList` 观察者中调用 `updateTagsFilter()`；`SelectAppAdapter` 长按改为与 `TimelineAdapter.enterMultiSelectWithItem` 一致（未进入多选时进入并勾选当前项，已在多选时不退出）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `BaseAppsFragment.kt:29` 使用 `activityViewModels()`，而 `AppsListComponent.kt:129-135` 未传 `initialQuery = viewModel.getCurrentQuery()`、`setupFilterIconToggles`（`:290-297`）未传入初始 `filterType`；`AppsListComponent.kt:198-205` 在 `withContext(Dispatchers.Main)` 之前于后台线程调用 `viewModel.setAppsMap`（与 r05-4 的 `AppTagHelper` 非线程安全缓存互指）；`SelectAppAdapter.kt:68`、`:134-137`、`:163-168` 长按直接调 `toggleMultiSelectMode()` 会在已多选时退出并清空 `selectedApps`。级别 P2 维持。 |

**方案**

- `AppsViewModel` 公开 `currentQuery` 与 `currentFilterType` 读取方法；`AppsListComponent` 初始化 `CollapsibleSearchController` 时传入 `initialQuery`，初始化系统/用户按钮时按 `currentFilterType` 设置 `isSelected`，并在 `groupList` 观察者中同步调用 `updateTagsFilter()`。
- `bindCatalog` 先在后台计算好排序列表与标签预热（配合 r05-4 将 `AppTagHelper.appTagsCache` 改为 `ConcurrentHashMap`），切回主线程校验 `generation == bindGeneration` 后再更新 `viewModel.setAppsMap`；`AppsViewModel.applyFilter` 的分组标签过滤改用内存中的 `SnapGroup.apps` 快照或切 `Dispatchers.Default`。
- `SelectAppAdapter` 长按改为仅在 `!selection.isMultiSelectMode` 时进入多选并勾选当前长按的 `appInfo`。

**落地**（agent:ui-fixer，2026-11-07）：`AppsViewModel` 公开 `getCurrentQuery()`、`getFilterType()`；`AppsListComponent` 建 `CollapsibleSearchController` 时传 `initialQuery`，`AppFilterHelper.setupFilterIconToggles` 新增 `initial` 参数并按 `getFilterType()` 设系统/用户图标，切 Tab 重建后控件与列表一致。`bindCatalog` 在后台只做忽略过滤、排序和 `AppsViewModel.preloadAppTags`（改为伴生函数），切回主线程比对 `generation == bindGeneration` 后才 `clearTagFilter()` + `setAppsMap()`，旧代际不再写 `appsMap`。`AppsViewModel.applyFilter` 在主线程取输入快照，标签（含逐应用 `fileType` IPC）、分组归属与搜索过滤都在 `Dispatchers.Default` 算，代际号不变。`groupList` 观察者追加 `refreshTagsKeepingSelection()`：标签 id 与名称都没变就跳过（`setTags` 会收起已展开的标签行），否则重建 Chip 并保留仍存在的选中标签、丢掉已删分组的标签。`SelectAppAdapter` 长按改调 `enterMultiSelectWith(appInfo)`（`SelectAppSelection.enterMultiSelectWith`）：未在多选时进入并勾选该项，已在多选时什么也不做。`AppTagHelper.appTagsCache` 并发安全不在本路，由 agent:config-fixer 处理；本路的后台预热与后台过滤都依赖那项修复。测试：`SelectAppSelectionTest`（首次长按勾选、多选中再长按不清空）；`AppsListFilterTest` 的 `keptTagSelection` 一条，均通过。未做：真机验收（输入搜索词、关掉系统图标后切 Tab 再回来；分组改名后标签行更新）。属修复，不需要新需求条目。

**落地**（agent:config-fixer，2026-11-07，仅标签缓存部分）：`AppTagHelper.appTagsCache` 换成 `ConcurrentHashMap`，键改为 `包名:userId:versionCode`，后台预热与主线程筛选可并发读写；详见 [r05-4](r05-config-group.md) 的落地与 `AppTagFilterTest.concurrentPreloadAndFilterDoNotCorruptTheCache`。筛选控件同步、`bindCatalog` 代际校验、分组标签过滤移出主线程和 `SelectAppAdapter` 长按由 agent:ui-fixer 负责。

## r07-6 `MainActivity` 权限检查存在作用域泄漏与返回后不复检，且时间线多处日期与分组信息硬编码中文或内部 ID

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:56`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:116-120`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:289-311`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:442-490`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:549-552`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineGrouping.kt:12`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineHeatmapView.kt:49`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:390`
- 触发条件：
  1. 首次启动未授予「所有文件访问权限」，`MainActivity` 自动跳转到系统授权页，用户授权后按返回键回到 `MainActivity`；或启动 1 秒内权限未就绪时发生 Activity 销毁/配置变更重建。
  2. 系统语言设为英文（`values-en`）浏览时间线列表与热力图，或在时间线批量恢复完成后点击「成功项」查看详情对话框。
- 影响：
  1. `MainActivity` 的 `scope = CoroutineScope(Dispatchers.Main + Job())`（`MainActivity.kt:56`）在 `onDestroy()` 中从未 `cancel()`，1 秒内销毁 Activity 会使 `showProviderCheckDialog()` 的延时协程在已销毁实例上调用 `checkDialog?.show()`（`:298`）抛 `WindowManager.BadTokenException`；从系统设置页授权 `MANAGE_EXTERNAL_STORAGE` 返回时，因没有 `onResume()` 复检，弹窗仍停在「未授权所有文件访问权限，请授权后点击重试」；而若在权限未通过时发生配置变更重建（`savedInstanceState != null`），`onCreate`（`:116-120`）会跳过 `showProviderCheckDialog()` 直接调用 `ensureAppsCatalogLoaded()`。
  2. `TimelineGrouping.kt:12` 硬编码 `"yyyy年M月d日"`、`TimelineHeatmapView.kt:49` 硬编码 `"M月"`（且在对象/视图初始化时缓存 `Locale.getDefault()`），违反 `AGENTS.md` 的三语国际化规则，英文界面下时间线日期标题与热力图月份仍显示中文「年/月/日」；`TimelineBatchOperator.showSuccessAppsDialog`（`TimelineBatchOperator.kt:390`）将 `itemBinding.successInfo.text` 设为 7 位随机 UUID `key.groupId`，而非用户可读的分组名称 `archivedApp.group.name`。
- 修复方向：`MainActivity` 改用 `lifecycleScope`（或在 `onDestroy` 中取消 `scope`），在 `onResume()` 中当检查未完成或失败时自动复检文件访问权限，且不能仅凭 `savedInstanceState != null` 跳过权限检查；时间线日期和月份格式串移入三份 `strings.xml` 并按当前 `resources.configuration.locales` 格式化；`showSuccessAppsDialog` 改为显示 `archivedApp.group.name`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `MainActivity.kt:56` 的 `scope` 在 `:549-552` 的 `onDestroy()` 中未取消，`:116-120` 仅凭 `savedInstanceState == null` 决定是否检查权限，且无 `onResume()` 复检 `allFilesAccessOk`；`TimelineGrouping.kt:12` 与 `TimelineHeatmapView.kt:49` 硬编码 `"yyyy年M月d日"` 与 `"M月"`；`TimelineBatchOperator.kt:390` 显示 `key.groupId` 而非 `archivedApp.group.name`。全部属实，级别 P3 维持。 |

**方案**

- `MainActivity` 删去自建 `scope` 改用 `lifecycleScope`；`onResume()` 中若 `checkDialog?.isShowing == true && !allFilesAccessOk && Environment.isExternalStorageManager()` 则自动调用 `checkAllFilesAccess()`；`onCreate` 在未通过权限检查时不论 `savedInstanceState` 是否为空均执行检查。
- 在 `values/strings.xml`、`values-zh-rCN/strings.xml`、`values-en/strings.xml` 新增日期与月份格式字符串，`TimelineGrouping` 与 `TimelineHeatmapView` 按当前 `context.resources.configuration.locales[0]` 格式化；`TimelineBatchOperator.kt:390` 改为 `archivedApp.group.name`。

**落地**（agent:ui-fixer，2026-11-07）：`MainActivity` 删去自建 `scope`，延时弹框、Root 检查和 `ensureAppsCatalogLoaded` 都改用 `lifecycleScope`，Activity 销毁即取消；三处 `catch (e: Exception)` 前加 `catch (e: CancellationException) { throw e }`，取消不再被当成检查失败去重绑服务。`onSaveInstanceState` 记下「两项检查都已通过」；`onCreate` 只有在重建前已通过且当前仍有所有文件访问权限时才跳过检查直接 `ensureAppsCatalogLoaded()`，否则（含重建前未通过、进程被杀期间撤销了权限）都走 `showProviderCheckDialog()`。新增 `onResume()`：文件访问检查处于失败态而系统已授权时自动 `checkAllFilesAccess()`，从系统授权页返回即通过（弹框是否已显示都适用）；判断抽成 `hasAllFilesAccess()`。日期没有走字符串资源，改用 `TimelineDateFormats`（`DateFormat.getBestDateTimePattern` + `context.resources.configuration.locales[0]`）：分组标题 `yMMMd`、热力图月初 `MMM`、热力图日期与自定义 Chip `Md`，中文仍是「2026年11月7日 / 11月 / 11/7」，英文变为「Nov 7, 2026 / Nov / 11/7」，不必在三份 `strings.xml` 里各写一份格式串。`showSuccessAppsDialog` 改显示 `archivedApp.group.name`。测试：这些都依赖 Android 框架，本路没有新增 JVM 单测，只经编译与代码阅读。未做：真机验收（首次启动授权后返回自动通过、1 秒内旋转/切暗色不崩、英文界面的时间线日期与热力图标签宽度）。属修复，不需要新需求条目。
