# r12 主壳与时间线

审查了 `app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt`、`main/timeline/` 下 14 个源码文件和 `app/src/test/java/tiiehenry/android/app/snapshot/main/timeline/` 下 4 个测试，共 19 个文件，读的是含他人未提交改动的工作区版本。跳过的已登记问题：2026-11-06 项目审查 r07-3、r07-4、r07-6（工作区已按方案在改）；2026-11-06 架构审查 r02-5、r02-6、r02-7、r03-2、r04-1、r04-2、r04-5、r04-6、r05-7、r09-2、r09-3；2026-10-24 r14-2、r14-4。本路共发现 5 条。

## r12-1 热力图点某一天不会切到单日区间，点击回调永远走不到

状态：成立。

**观察**（作者：agent:r12-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineHeatmapView.kt:51-53`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineHeatmapView.kt:129-139`、`app/src/main/res/layout/fragment_timeline.xml:107-120`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:329-344`、`docs/timeline/03-ui-design.md:36`
- 症状：在时间线热力图上点任意一天，列表、「自定义」Chip 和持久化的区间都不变，`filterToSingleDay` 不会被调用。设计要求「点击某天 → 切到自定义单日范围」，这个入口实际不可用。
- 原因：`onTouchEvent` 只在 `ACTION_UP` 里换算格子并回调，`ACTION_DOWN` 交给 `View.onTouchEvent`。热力图没有设为可点击：`setOnDayClickListener` 只保存回调，布局里也没有 `android:clickable`。不可点击的 View 在按下时 `onTouchEvent` 返回 false，外层 `HorizontalScrollView`（`heatmap_scroll`）于是接管整次手势，之后的 `ACTION_UP` 不再分发给热力图，第 131 行的分支走不到。HEAD 与工作区版本都是这样；2026-11-06 r07-4 的触发条件里把「点击热力图单日」当成了可达路径。
- 方向：设置监听时同时 `isClickable = true`（或有监听时在 `ACTION_DOWN` 返回 true），抬起命中格子后调用 `performClick()`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v12-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineHeatmapView.kt:51-53` 只保存回调，不设可点击；`:129-139` 有回调时 `ACTION_DOWN` 仍交给 `super.onTouchEvent`。`app/src/main/res/layout/fragment_timeline.xml:107-120` 里热力图是 `heatmap_scroll` 的唯一子 View，没有 `android:clickable`，`res/values` 的主题和样式里也没有 `clickable`。对照 SDK android-36 源码：`android/view/View.java:18099-18101` 只按 CLICKABLE、LONG_CLICKABLE、CONTEXT_CLICKABLE 判定可点击，不可点击且无 TOOLTIP 时跳过 `:18119` 起的处理段，在 `:18299` 返回 false；`android/widget/HorizontalScrollView.java:699-721` 有子 View 时自己处理按下，并在 `:842` 返回 true；`android/view/ViewGroup.java:2686-2690` 没有触摸目标时后续事件一律由父容器拦截，`:2812-2815` 交给它自己处理。热力图因此收不到 `ACTION_UP`，`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:329-344` 的 `filterToSingleDay` 只有这一个入口，实际不可达。`git diff` 显示工作区对该 View 只改了日期格式。设计 `docs/timeline/03-ui-design.md:36` 要求点击某天切到自定义单日。已有审查、计划和 `dev/inbox` 里没有登记。级别中维持。 |

**方案**

- 问题类：嵌在横向滚动容器里的自定义 View 只在抬起时处理点击、按下时不消费事件，整次手势被父容器接管，点击入口不可达。
- 不变量：设置了日点击回调且有数据时，热力图消费按下事件；一次未越过 touch slop 的轻点在抬起时按抬起坐标回调，且只回调一次；横向拖动越过 touch slop 时 `heatmap_scroll` 照常滚动，热力图收到 `ACTION_CANCEL`，不回调；回调为 null 或没有数据时不消费事件；按压、长按等状态仍由 `View.onTouchEvent` 收尾，不残留。
- 改动：`TimelineHeatmapView`：`setOnDayClickListener` 按回调是否为空同步 `isClickable`（或在有回调且有数据时让 `ACTION_DOWN` 返回 true）；`onTouchEvent` 抬起时先记下命中的日期，事件仍交给父类处理按压与点击，日回调在 `performClick()` 里触发一次；可把「横坐标换算格子下标」抽成纯函数。
- 不改：`TimelineFragment.filterToSingleDay` 的区间计算、`GlobalConfig` 持久化与 Chip 联动；`fragment_timeline.xml` 里 `heatmap_scroll` 的结构；热力图的测量、绘制和配色。
- 验证：现有时间线单测都不覆盖该 View，app 单测也没有 Robolectric。若抽出换算纯函数，新增 JVM 断言：格子内的坐标得到对应下标，首格左侧和末格右侧越界得到空。真机（或在 `./gradlew connectedAndroidTest` 下用 Espresso 对 `heatmap_view` 做 `click()` 和 `swipeLeft()`）：选「最近 30 天」，轻点某一格，「自定义」Chip 变为该日、列表只剩该日快照；在热力图上横向拖动只滚动、不切区间，日回调次数为 0。

**落地**（agent:timeline-fixer，2026-11-12）：`setOnDayClickListener` 在回调非空且已有日期格时把 `isClickable` 设为 true，空回调或没有数据时不消费事件。`ACTION_UP` 用 `heatmapDayIndex` 记下抬起坐标命中的日期，事件仍交给 `View.onTouchEvent`；父容器横向拖过 touch slop 时热力图收到 `ACTION_CANCEL`，不留下待回调日期。未形成点击（抬起时已不是按下态）也清掉。日回调在 `performClick()` 里触发一次。横坐标换算：格子内得到下标，首格左侧（含落到 0 的负小数）和末格槽位右侧得到空，格后空隙仍算这一格。`TimelineHeatmapHitTest` 覆盖换算。未跑单测，未做真机点击和滑动。建议需求 AS-71，未改 `snapshot-safety.md`。`filterToSingleDay`、持久化、Chip 和 `fragment_timeline.xml` 未改。

## r12-2 同一应用在多个分组各占一行时，批量恢复按行重复改写这个应用，最后留下的不是所选策略对应的快照

状态：成立。

**观察**（作者：agent:r12-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineRepository.kt:13-38`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:119-132`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:268-291`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:346-358`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:80-106`；对照 `docs/systems/snapshot/GROUP_MEMBERSHIP.md:66`、`docs/timeline/04-business-logic.md:118`
- 症状：同一应用（同一 userId 下的同一包名）同时是独占组 A 和共享组 B 的成员，两组在所选区间内都有快照，时间线显示两行。用户点「全选」再点「恢复」，选「新快照优先」：确认框写「确定为 2 个应用恢复快照？」，完成框显示「成功: 2」，但设备上最终是两行里最新快照较早的那一行的快照，比这个应用实际最新的快照旧。选「旧快照优先」时，最终留下的也不是最旧那份。
- 原因：`TimelineRepository.query` 每个 `(groupId, packageName, userId)` 出一行，并按各行最新快照降序排列；成员设计明确不对时间线去重。`selectAll` 和恢复按钮把这些行原样交给 `batchRestore`，循环按列表顺序对每一行各调用一次 `restoreArchiveSuspend`，没有按 `(packageName, userId)` 合并，同一个已安装应用被先后改写两次，后一次覆盖前一次。列表是降序的，后恢复的总是最新时间较早的那一行，设计里「每个应用恢复时间最新的那个快照」因此不成立。确认文案和策略对话框的计数也把行数当成应用数。
- 方向：恢复前按 `(packageName, userId)` 合并所选行，在合并后的全部匹配快照里按策略只挑一份恢复（或遇到重复时让用户指定分组），确认和完成计数按合并后的应用数。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v12-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineRepository.kt:13-38` 每个 `(groupId, packageName, userId)` 出一行，按各行最新快照降序；`TimelineViewModel.kt:119-132` 全选取全部行；`TimelineFragment.kt:274-275` 按 `entries` 原序过滤所选行，`:279-290` 的多快照计数和 `:354` 的确认文案（`app/src/main/res/values/strings.xml:103`）都按行数，`RestoreStrategyDialog.kt:22` 的标题同样按行数；`TimelineBatchOperator.kt:80-106` 逐行调用 `resolveEntry`、`resolveArchive` 和 `restoreArchiveSuspend`，没有按 `(packageName, userId)` 合并。`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:246-318` 是整包恢复（必要时装 APK，再恢复全部数据项、额外项和权限），后一次覆盖前一次。`docs/systems/snapshot/GROUP_MEMBERSHIP.md:30`、`:60-66` 写明共享组允许同一应用多组成员、各组各有存档树、时间线不去重，D7 的多独占存量也会出现同样的两行，所以这是合法状态。列表降序，最后恢复的是最新快照较早的那一行，新快照优先的结果比该应用在区间内实际最新的快照旧，与 `docs/timeline/04-business-logic.md:118` 不符。补充：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/RestoreRecordStore.kt:31` 按分组写恢复记录，两组都记成已恢复，与设备上留下的那份不一致。旧快照优先时留下的是末行的最旧快照，是否恰为全局最旧取决于数据，原文「也不是最旧那份」应读作「不保证是」。已有审查、计划和 `dev/inbox` 里没有登记。级别中维持。 |

**方案**

- 问题类：时间线批量恢复按列表行执行，同一 `(packageName, userId)` 的多行被先后恢复、互相覆盖，策略和计数按行而不是按应用。
- 不变量：一次批量恢复里同一 `(packageName, userId)` 至多调用一次 `restoreArchiveSuspend`；所选行里属于同一应用的，在这些行的全部匹配快照中按策略只挑一份（新快照优先取 `makeTime` 最大，旧快照优先取最小），用该快照所属分组的 `ArchivedApp` 恢复，恢复记录只写到这一组；只选了其中一行时只在该行的快照里挑；所选行全部解析失败才把该应用记为失效，部分失效时在其余行里挑；策略对话框的应用数和多快照应用数、确认文案、进度总数和完成框的成功失败数都按合并后的应用计数；不同 `userId` 的同包名仍是两个应用。
- 改动：在 `TimelineRepository`（或 `TimelineBatchOperator.kt` 里的 internal 纯函数）新增恢复规划：输入所选条目、`groups`、有效区间和策略，按 `(packageName, userId)` 合并后输出每个应用要恢复的 `ArchivedApp` 与快照，以及失效列表，挑选复用 `ArchiveResolver.pick`；`TimelineBatchOperator.batchRestore` 按规划结果循环；`TimelineFragment` 的恢复按钮先算合并后的应用数和多快照应用数，再交给 `RestoreStrategyDialog.show` 和 `confirmAndRestore`。
- 不改：`TimelineRepository.query` 一行一 `(groupId, packageName, userId)` 的投影和排序（`GROUP_MEMBERSHIP.md` 的非目标）；列表、多选和条目 id；批量删除与批量导出仍按行处理（各行快照是不同的物理文件，导出路径已含 `groupId`）；分组批量恢复；`ArchiveRestorer` 本身。
- 验证：`TimelineRepositoryTest` 已有的 `cross-group same package name produces separate entries`、`userId distinguishes entries` 和两条 `resolveArchive` 用例保持通过。新增 JVM 用例（复用该测试的 `createApp`、`addArchive`）：同一包名和 userId 在 g1、g2 各有快照时，新快照优先的规划只有一项，取两组中 `makeTime` 最大的那份及其所属组，旧快照优先取最小；userId 不同时得到两项；只传 g1 的行时只在 g1 里挑；每行各一份、合并后两份时计入多快照应用数；一行失效、一行有效时仍规划出有效那行的快照。真机：同一应用加入一个独占组和一个共享组并各做快照，时间线全选后恢复，确认框为 1 个应用、完成框成功 1，恢复后的数据对应最新那份，只有该份所在分组写了恢复记录。

**落地**（agent:timeline-fixer，2026-11-12）：`TimelineRepository.restoreSelection` 按 `(packageName, userId)` 合并所选行，候选快照只来自这些行在有效区间里解析成功的存档，挑选用 `ArchiveResolver.pick`。全部行解析失败的应用没有候选，部分失效时在其余行里挑。`batchRestore` 按合并后的应用循环，每个应用一次 `restoreArchiveSuspend`，进度和成功失败按应用计。恢复按钮先用合并后的应用数和多快照应用数（合并后快照数大于 1）打开策略对话框和确认框。查询投影、删除、导出未改。用例加在 `TimelineRepositoryTest`。未跑。建议需求 AS-72，未改 `snapshot-safety.md`。

## r12-3 「今天」「昨天」的区间在选中时就定死，跨过午夜后仍按前一天筛选

状态：成立。

**观察**（作者：agent:r12-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:18`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:98-107`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:149-166`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:192-197`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineRepository.kt:54-63`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:37`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:163`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineGrouping.kt:16-27`、`docs/timeline/03-ui-design.md:75-76`
- 症状：时间线停在「今天」，应用留在后台过了午夜（`MainActivity` 没有被销毁）。第二天回来，列表仍是前一天的快照，重新分组后它们挂在「昨天」标题下，Chip 却还是「今天」；当天新做的快照即使触发了分组刷新也不会进列表，要换一次 Chip 才恢复。「昨天」同样滞后一天。
- 原因：`timeRange` 只在 ViewModel 创建时由 `loadPersistedTimeRange()` 解析一次，之后只在点 Chip 时再解析；`TimelineViewModel` 是 `activityViewModels()`，和 `MainActivity` 同寿命。`effectiveQueryRange` 只给最近 7/30 天按当前时间重算（2026-10-24 r14-2 的修复），`TODAY`、`YESTERDAY` 直接返回保存的端点，`requery` 每次都用这份已经过期的区间。设计里「今天」是 `LocalDate.now()` 当天；`TimelineGrouping` 的「今天/昨天」标题按分组时的日期计算，所以和 Chip 对不上。热力图和批量操作用的是同一个过期区间，操作对象与列表一致，错的是筛选本身。
- 方向：`effectiveQueryRange` 对 `TODAY`、`YESTERDAY` 也按查询时的日期重算（同样不写回 `timeRange`），并在回到前台且日期已变时重查一次。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v12-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:18` 的 `timeRange` 只在创建时由 `loadPersistedTimeRange()`（`:149-166`）解析一次，之后只经 `setTimeRange`（`:109-112`）在点 Chip（`TimelineFragment.kt:163`）、自定义选择器和热力图单日时改写；`TimelineFragment.kt:37` 是 `activityViewModels()`，`MainActivity` 不销毁就一直沿用。`requery`（`TimelineViewModel.kt:98-107`）和 `effectiveTimeRange`（`:91`）都经 `effectiveQueryRange`（`:192-197`），它只对最近 7/30 天调用 `resolveTimeRange`，`TODAY`、`YESTERDAY` 原样返回保存值，而 `TimelineRepository.kt:54-63` 在解析当时按 `LocalDate.now()` 定死端点。`TimelineFragment` 没有 `onResume`，也不监听日期变化；分组刷新触发的重查仍用旧端点，新一天快照的 `makeTime` 不小于旧右端，被左闭右开过滤掉。`TimelineGrouping.kt:16-27` 每次分组按当时日期出标题，旧条目改挂「昨天」而 Chip 仍是「今天」。2026-10-24 r14-2 只修了 7/30 天，其方案让 `TODAY` 端点不随重算改动，但没有讨论跨午夜；没有测试固定 `effectiveQueryRange` 的行为。设计 `docs/timeline/03-ui-design.md:75-76` 的「今天」「昨天」按当前日期计算。已有审查、计划和 `dev/inbox` 里没有登记。级别低维持。 |

**方案**

- 问题类：按自然日定义的预设在选中时算死端点，之后的查询不随当前日期滚动。
- 不变量：每次 `requery` 以及列表、热力图、批量操作所用的有效区间里，`TODAY`、`YESTERDAY` 都按查询时刻的本地日期重算；同一自然日内重算结果与保存的端点相同；`CUSTOM` 端点不变；重算不写回 `timeRange`、不清多选（沿用 2026-10-24 r14-2 的约束），已不在新列表里的选中行不参与批量操作；页面回到前台时若本地日期与上次查询时不同就重查一次，同一天内回到前台不额外查询。
- 改动：`TimelineViewModel.kt` 的 `effectiveQueryRange` 对 `TODAY`、`YESTERDAY` 也调用 `TimelineRepository.resolveTimeRange`；`resolveTimeRange` 与 `effectiveQueryRange` 增加可注入的当前时刻和时区参数（默认取系统值），便于单测；`TimelineViewModel` 记下上次查询的本地日期，新增「日期已变才重查」的入口，`TimelineFragment` 在 `onResume`（或视图生命周期的 `ON_START`）调用；`docs/systems/timeline/INDEX.md` 的时间筛选一条写明今天、昨天按查询当天滚动。
- 不改：`resolveTimeRange` 各预设的公式与左闭右开过滤；`GlobalConfig` 只存预设名和自定义起止；Chip 的选中逻辑；`LatestQueryRunner`；`TimelineGrouping` 的标题算法。
- 验证：新增 JVM 用例（如 `TimelineEffectiveRangeTest`）：时区 Asia/Shanghai，保存的 `TODAY` 区间为 2026-11-06，注入当前时刻 2026-11-07 00:30 时有效区间为 11-07 00:00 至 11-08 00:00，注入 11-06 23:59 时与保存值相同；`YESTERDAY` 同理；`CUSTOM` 原样返回；`LAST_7_DAYS` 右端等于注入时刻。真机：停在「今天」后切到后台，把系统时间改到次日 00:01（不杀进程）再回来，列表只含当天快照，日期标题与 Chip 一致；再做一份快照，刷新后出现在列表里。

**落地**（agent:timeline-fixer，2026-11-12）：`effectiveQueryRange` 对 TODAY、YESTERDAY 也调用 `resolveTimeRange`，两者都可注入时刻和时区，CUSTOM 原样返回，不写回 `timeRange`、不清多选。`requery` 记下本次查询的本地日期，`requeryIfLocalDateChanged` 只在日期已变时重查，`TimelineFragment.onStart` 调用。`docs/systems/timeline/INDEX.md` 时间筛选一句写明今天、昨天按查询当天滚动。`TimelineEffectiveRangeTest` 覆盖方案里的时刻用例，并断言上次日期为空或同一天不重查。未跑，未做真机改时间。扩 AS-24，未改 `snapshot-safety.md`。

## r12-4 选导出目录期间 Activity 重建，回来后导出 0 项却提示「导出完成」，还清掉了保留下来的多选

状态：成立。

**观察**（作者：agent:r12-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:44-46`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:56-66`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:309-320`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:268-281`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:297-317`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/GroupPathPickerHelper.kt:37-47`
- 症状：多选后点「导出」，停在系统文件夹选择器期间 `MainActivity` 被重建（切换深色模式、字体或语言，或后台进程被回收）。选好目录返回后，进度框立刻结束，Toast 显示「导出完成: 0 成功, 0 失败」，目标处只多出一个空的 `AppSnapshotExport` 目录。配置变更时多选本来由 Activity 级 ViewModel 保留着，这时也被清空。
- 原因：待导出的条目、分组和区间只存在 Fragment 实例字段 `pendingExportEntries`、`pendingExportGroups`、`pendingExportTimeRange` 里，点「导出」时才赋值，不进 ViewModel，也不进保存状态。选择器结果经 Activity Result API 交给重建后的新 Fragment 实例，回调读到的是字段默认值（空列表和默认 7 天）。`batchExport` 不检查空列表，照常取全局锁、调用 `onStarted`（即 `clearSelection()`）、建目录，以 0 项收尾并提示完成。
- 方向：把待导出的条目键和区间放进 `TimelineViewModel`（进程被回收的情况放进 `SavedStateHandle`），回调时为空就提示重新选择，不启动批处理。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v12-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineFragment.kt:44-46` 的三个 `pendingExport*` 是 Fragment 实例字段，只在 `:315-318` 点「导出」时赋值，不进 `TimelineViewModel` 也不进保存状态；`:56-66` 的选择器回调直接拿它们调 `batchExport`。`app/src/main/AndroidManifest.xml:55-58` 的 `MainActivity` 没有声明 `configChanges`，深色模式、字体、语言变化都会重建（targetSdk 36 在 Android 16 大屏设备上还会忽略竖屏锁定，旋转也会重建）。`app/src/main/java/tiiehenry/android/app/snapshot/utils/GroupPathPickerHelper.kt:37-47` 在新 Fragment 的 `onCreate` 里重新注册；androidx.activity 源码（本机 Gradle 缓存 1.8.1 版）`ActivityResultRegistry.java:136-150` 在新实例 `ON_START` 时交付挂起的结果，这时 `onViewCreated` 已初始化 `batchOperator`，三个字段却是默认的空列表和 7 天。`TimelineBatchOperator.kt:268-281` 不检查空列表，照常取全局锁并调 `onStarted`（即 `clearSelection()`），`:312-317` 建出导出目录，循环不执行，`launchGlobalBatch` 的 `onFinished` 弹出「导出完成: 0 成功, 0 失败」（`app/src/main/res/values/strings.xml:100`）。配置变更时 `TimelineViewModel` 保留的多选因此被清掉；进程被回收时多选本来就丢，但同样会做一次空导出。2026-11-06 r07-3 只处理了主线程取 `fileSystem`、覆盖写和清多选时机，r07 开头记的重建剩余风险是 `SelectAppFragment`，都不覆盖这里。级别低维持。 |

**方案**

- 问题类：跨 Activity Result 的待处理请求只存在 Fragment 实例字段，重建后回调读到默认值仍照常启动批处理。
- 不变量：选择器回调导出的对象等于点「导出」时所选的条目和当时的有效区间；配置变更后返回仍导出这批条目；拿不到待导出请求（请求为空，或进程被回收后没有恢复）时不取全局锁、不 `clearSelection()`、不建 `AppSnapshotExport`，提示重新选择；`batchExport` 收到空条目时同样不启动批处理；请求在回调里只消费一次。
- 改动：`TimelineViewModel` 增加待导出请求（所选条目与点击时的有效区间），`TimelineFragment` 的导出按钮写入，`exportDirPicker` 回调取出并清空，分组在回调时取 `snapshotViewModel.groupList` 的当前值；删掉 `pendingExportEntries`、`pendingExportGroups`、`pendingExportTimeRange`；`TimelineBatchOperator.batchExport` 对空 `entries` 早退；「请重新选择」的提示文案进 `values`、`values-zh-rCN`、`values-en`。进程回收后续做导出（条目键和区间写进 `SavedStateHandle`，等分组加载后再解析）可选，不做时按上面的提示处理。
- 不改：`GroupPathPickerHelper` 的注册方式与 `ACTION_OPEN_DOCUMENT_TREE`；导出目标路径与 `copyExportArchives` 的覆盖语义（AS-12.1）；只在拿到全局锁后清多选（AS-12.2）；恢复和删除的流程。
- 验证：已有 `TimelineBatchHelpersTest` 保持通过。真机：多选 2 项点「导出」，在系统选择器里切换深色模式（或改字体大小）后选目录返回，导出 2 项，Toast 为「导出完成: 2 成功, 0 失败」；打开开发者选项「不保留活动」再做一遍，返回后提示重新选择，不出现「0 成功, 0 失败」，也不新建空的 `AppSnapshotExport`。若待导出请求做成 ViewModel 之外的纯持有类，可加 JVM 断言：取出一次后为空，空请求不触发开始回调。

**落地**（agent:timeline-fixer，2026-11-12）：待导出条目和点击时的有效区间放在 `TimelineViewModel` 的 `TimelineExportRequests` 里，导出按钮写入，选择器回调 `take` 后清空，分组用回调当时的 `groupList`。空请求不调用 `batchExport`，Toast「请重新选择」，不清多选。`batchExport` 对空 `entries` 在取全局锁之前返回，不建目录。文案在三份 `strings_r12.xml`，未改原 `strings.xml`。进程被回收后 ViewModel 不在，没有做 `SavedStateHandle`，按重新选择处理。`TimelineExportRequestTest` 覆盖取出一次后为空、空请求不触发开始。未跑，未做真机切换深色模式。扩 AS-12，未改 `snapshot-safety.md`。

## r12-5 未授予所有文件访问时直接 `startActivity` 打开系统授权页，系统没有这个页面时启动即崩溃

状态：收窄。

**观察**（作者：agent:r12-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:116-122`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:301-303`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:383-386`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:483-502`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:321-323`
- 症状：Android 11 及以上、尚未授予「所有文件访问」的设备上，如果系统没有能处理 `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` 的 Activity，`MainActivity.onCreate` 抛出 `ActivityNotFoundException`，每次启动都崩溃，连权限检查弹窗都看不到；在检查弹窗里点「文件访问」一项重试也会崩溃。
- 原因：`checkAllFilesAccess()` 的失败分支直接 `startActivity(intent)`，既不先 `resolveActivity`，也不捕获 `ActivityNotFoundException`；它在 `onCreate` 里经 `showProviderCheckDialog()` → `checkAll()` 同步调用。Android 的 `Settings` 文档对这个 Action 注明可能没有匹配的 Activity，需要调用方自行防护；仓库里关于页打开外链（`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/about/AboutActions.kt:127`）已经按这种方式捕获。
- 方向：捕获 `ActivityNotFoundException`，依次退到 `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION` 和应用详情页，都打不开时在检查弹窗里说明原因。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v12-verifier | 收窄 | 成立的部分：`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:114-122` 冷启动（无保存状态）走 `showProviderCheckDialog()`，`:301-303` 先同步调用 `checkAll()`，`:383-386` 再同步调用 `checkAllFilesAccess()`；`:483-502` 未授权且 API 30 及以上时直接 `startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION))`，既没有 `resolveActivity` 也没有 `try`。SDK android-36 源码 `android/provider/Settings.java:21857` 对该 Action 注明「In some cases, a matching Activity may not exist, so ensure you safeguard against this」；`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/about/AboutActions.kt:123-131` 同类调用捕获了 `ActivityNotFoundException` 和 `SecurityException`。异常从 `onCreate` 抛出时 `:306` 的延时弹框协程还没启动，所以每次冷启动都崩溃、看不到检查弹窗。不成立的部分：在检查弹窗里点「文件访问」重试（`:321-323`）不会单独崩溃。弹窗只在 `checkAll()` 正常返回后才可能出现，这时要么已有权限（`allFilesAccessOk` 为 true，点击不调用检查），要么授权页能打开；`onResume`（`:130-136`）只在已授权时复检，走不到 `startActivity`。工作区对 `MainActivity` 的改动（r07-6）没有碰这段。已有审查、计划和 `dev/inbox` 里没有登记。级别低维持。 |

**方案**

- 问题类：启动系统设置页的隐式 Intent 没有防护目标 Activity 缺失，而且在 `onCreate` 的同步路径上调用。
- 不变量：任何设备上 `MainActivity.onCreate` 和检查弹窗的重试都不因打不开授权页而抛出；能打开时仍直接进入本应用的「所有文件访问」授权页；打不开时依次尝试 `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION` 和 `ACTION_APPLICATION_DETAILS_SETTINGS`；全部失败时检查弹窗照常出现，文件访问一项显示失败，并说明需要到系统设置里手动授予；从设置页授权返回后由 `onResume` 自动复检的行为不变。
- 改动：`MainActivity.checkAllFilesAccess` 的失败分支改调一个新的私有函数，按上面的顺序尝试启动，捕获 `ActivityNotFoundException` 和 `SecurityException`（与 `AboutActions.launch` 一致），返回是否成功；全部失败时把 `filesAccessCheckState` 的失败信息换成新文案，新文案进 `values`、`values-zh-rCN`、`values-en`。可把「依次尝试、返回首个启动成功的项」写成接收启动函数的纯函数。
- 不改：`hasAllFilesAccess()`；`onResume` 复检；`STATE_PROVIDER_CHECK_PASSED` 的重建跳过；Root 检查与绑定服务的顺序；清单里的 `MANAGE_EXTERNAL_STORAGE` 声明。不经 Root 给自己授予 appop（app 进程的 libsu 主 shell 只用于 Root 检测和启动 Root 服务）。
- 验证：没有现成测试。若抽出纯函数，新增 JVM 断言：第一项启动成功时只尝试一次；第一项抛 `ActivityNotFoundException` 时退到第二项；全部抛出时返回失败且不向外抛。真机：在 Android 11 及以上、未授权的设备上冷启动，仍直接打开本应用的授权页，授权返回后自动通过；在缺少该页面的系统镜像上（先用 `adb shell am start -a android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION -d package:<包名>` 确认无法解析）冷启动不崩溃，检查弹窗里能看到说明。

**落地**（agent:timeline-fixer，2026-11-12）：`checkAllFilesAccess` 未授权时按应用授权页、全部文件访问列表、应用详情的顺序调用 `firstSuccessfulLaunch`，捕获 `ActivityNotFoundException` 和 `SecurityException`。全部失败把 `filesAccessCheckState` 的失败信息换成 `provider_check_all_files_access_manual`。`setItemFailed` 不显示这条信息，说明写在检查对话框的 `tvErrorMessage`：失败分支经 `checkAllDone` 刷新；冷启动时对话框晚于检查出现，`updateDialogUI` 在 Root 尚未失败时补上同一句。文案在三份 `strings_r12.xml`，未改原 `strings.xml`。`AllFilesAccessLaunchTest` 覆盖首项成功、`ActivityNotFoundException` 退到下一项、全部失败返回空且不向外抛。单测 classpath 上该异常的构造函数会抛 Stub!，测试用 `Unsafe.allocateInstance` 分配实例。未跑，未做真机。建议需求 AS-73，未改 `snapshot-safety.md`。
