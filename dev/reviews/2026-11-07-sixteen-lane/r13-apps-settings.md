# r13 应用页、选应用与设置

审查了 `app/src/main/java/tiiehenry/android/app/snapshot/main/` 下 `apps/`（9 个）、`selectapp/`（2 个）、`settings/`（含 `about/`，11 个）共 22 个源码文件，以及 `app/src/test/java/tiiehenry/android/app/snapshot/main/` 下 `apps/`、`settings/` 的 4 个测试文件；这些前缀里实际有 9 个文件带未提交改动（方向是落地 r07-1、r07-2、r07-5），按改动后的活码判断。跳过已登记：2026-10-24 的 r14-1、r14-3、r14-5；2026-11-06 项目审查的 r07-1、r07-2、r07-5、r05-4，以及 r07 开头所记 `SelectAppFragment.onAppsSelected` 重建后丢失的剩余风险；2026-11-06 架构审查的 r04-3、r04-6、r04-7；加固计划里卸载 `Busy` 固定提示一项。跨用户添加按分组 `userId` 处理（`multi-user-adaptation.md` §4.3）、「未分组」只看独占归属（`GROUP_MEMBERSHIP.md` D5）、长按卸载允许尝试系统应用（`APPS_TAB_ITEM_POPUP.md` D11）是有意设计，未计入。本路共发现 4 条。

## r13-1 忽略列表以截断后整写的方式保存，写坏后忽略功能永久失效，页面却显示「暂无忽略的应用」

状态：成立。

**观察**（作者：agent:r13-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsConfig.kt:97-105`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsConfig.kt:50-62`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsConfig.kt:81-84`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsConfig.kt:117-120`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsConfig.kt:131-133`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:120-126`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:412-415`
- 症状：在「设置 → 忽略应用」里添加或移除应用时，进程恰好被杀、崩溃或设备断电，`Android/snapshot/ignored_apps.json` 会留下空文件或半截 JSON。此后每次读取都失败：忽略应用页显示「暂无忽略的应用」，点 + 打开的选应用页没有任何候选，既不能添加也无从移除；应用页按既定设计在读不到时显示全部应用，原来忽略的应用全部回来。界面上没有读失败提示，也没有重置入口，只能到文件管理器里手动删文件。
- 原因：`saveIgnoredAppKeys` 直接调用 `file.writeText(jsonString)`，先截断再写入，没有先写临时文件再改名。空文件经 `JSON.parseArray` 得到 `null`（fastjson2 2.0.61 对空串返回 `null`），半截 JSON 抛异常，两种情况 `loadFromFile` 都返回 `null`，状态进入 `FAILED`。2026-10-24 r14-1 落地后，`saveIgnoredAppKeys`、`addIgnoredApp`、`removeIgnoredApp` 在没有成功读到列表时直接返回，所以写坏的文件再也不会被应用覆盖修好。与此同时 `getIgnoredAppKeys()` 在失败时返回 `emptyList()`，`IgnoreAppsFragment.loadIgnoredApps` 把它当作「没有忽略项」显示空态，读失败被吞掉。这是 r14-1 的「读失败不写回」与非原子写入叠加出来的新缺陷。
- 方向：保存改为同目录临时文件写完后 `rename` 覆盖；忽略页区分「读失败」和「列表为空」，读失败时给出提示和显式的重置入口（重置前先备份坏文件）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v13-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsConfig.kt:104` 直接 `file.writeText` 写目标文件，Kotlin 用非追加的 `FileOutputStream` 打开，打开即截断，没有临时文件和改名。用仓库同版本 fastjson2 2.0.61.android8 核对：源码 `JSON.java:2816-2819` 对空串返回 null；在 `/tmp` 实测，空串得到 null，缺右括号的数组、在元素中间截断的数组和全 NUL 内容都抛 `JSONException`。于是 `IgnoreAppsConfig.kt:56`、`:59-62` 返回 null，`:65-75` 进入 `FAILED`，以后每次调用都重读、每次都失败。`:98`、`:119`、`:133` 在没有成功读到列表时直接返回；`clearCache` 在生产代码里没有调用方，也没有重置界面，所以坏文件永远不会被修好。`:81-84` 失败时返回空表，`IgnoreAppsFragment.kt:120-126` 据此显示 `@string/no_ignored_apps`（「暂无忽略的应用」）。`AppsListComponent.kt:420-421` 的 `PICK_FOR_IGNORE` 在读失败时不给候选（`SelectAppFragment.kt:69-80`），`:418-419` 的 `HIDE_IGNORED` 显示全部应用。另有一个作者没写的触发：磁盘写满时 `writeText` 已截断文件，写入抛出的错误被 `:107-109` 吞掉，同样留下空文件；进程内缓存仍是旧表，重启后进入 `FAILED`。不属已知：[r14-1 方案](../2026-10-24/review-2026-10-24-r14-timeline-apps-plan.md) 只处理读失败；[2026-10-24 r11-2](../2026-10-24/review-2026-10-24-r11-config.md) 的临时文件加替换只覆盖 `config/` 下的配置；本轮 r08-4 讲的是 `ConfigFileStore` 改名前缺 `sync`，而 `IgnoreAppsConfig` 没有用 `ConfigFileStore`。级别维持低。 |

**方案**

- 问题类：忽略列表以截断后整写的方式落盘；文件写坏后，界面把读失败当成空列表显示，也没有恢复入口。
- 不变量：磁盘上的 `ignored_apps.json` 任何时刻要么是上一份完整内容，要么是新的完整内容：同目录临时文件写完并 `sync` 后再原子改名，任一步失败就删掉临时文件，原文件字节和 `cachedIgnoredKeys` 都不变。r14-1 的三态保持不变：没有成功读到列表时，`saveIgnoredAppKeys`、`addIgnoredApp`、`removeIgnoredApp` 不写盘，`ignoredKeySetOrNull()` 返回 null，`HIDE_IGNORED` 照常显示全部，`PICK_FOR_IGNORE` 不给候选。读失败时忽略页不得显示「暂无忽略的应用」，要显示读失败状态。只有用户在读失败状态下明确确认重置，才允许替换坏文件，替换前先把坏文件改名，保留原字节。
- 改动：`IgnoreAppsConfig.saveIgnoredAppKeys` 改走 `ConfigFileStore.write`（同模块 `internal`，改名前补 `sync` 随本轮 r08-4 一起修）；写失败时缓存保持旧值，与现状一致。`IgnoreAppsConfig` 新增只在 `FAILED` 时生效的重置入口：把坏文件改名为带时间戳的备份名，`clearCache()` 后按「文件不存在」进入成功的空列表。`IgnoreAppsFragment.loadIgnoredApps` 改用 `ignoredKeySetOrNull()` 区分 null 和空集；null 时显示读失败文案和重置按钮（先弹确认框），+ 按钮也给出同样提示，不再打开空的选择页。新文案写进 `values/strings.xml`，同步 `values-zh-rCN`、`values-en`；`fragment_ignore_apps.xml` 加读失败状态视图。这是行为变化，落地时按 AGENTS.md 补需求条目。
- 不改：键格式 `packageName@userId`，`normalizeKey` 和旧包名键归一到 user 0，文件名 `ignored_apps.json`，`loadFromFile` 的三态判定（`parseArray` 得到 null 仍算失败），`visibleAfterIgnore` 三种模式在读失败时的行为，`AppsListComponent` 的忽略过滤和 `onResume` 重绑。
- 验证：已有的 `IgnoreAppsConfigKeySetTest` 四条，以及 `AppsListFilterTest` 里 `apps tab shows everything when the ignore list cannot be read`、`ignore picker offers nothing when the ignore list cannot be read` 保持通过。新增 JVM 测试，借 `ignoredAppsFileOverride` 和 `ConfigFileStore.afterTempOpened`、`replaceTemp` 钩子：写临时文件或改名时抛错，原文件字节和 `ignoredKeySetOrNull()` 都不变，目录里不留临时文件；文件是空串或截断的数组时 `ignoredKeySetOrNull()` 为 null，`addIgnoredApp`、`removeIgnoredApp` 之后文件字节不变；读失败后调用重置，坏文件以备份名保留原字节，`ignoredKeySetOrNull()` 变成空集，随后 `addIgnoredApp` 写出只含新键的列表；没有读失败时，重置不动文件。真机：把 `/sdcard/Android/snapshot/ignored_apps.json` 改成半截内容，强行停止本应用（进程内已加载的列表不会重读），再打开「设置 → 忽略应用」，应看到读失败提示和重置入口；重置后能添加，坏文件以备份名留在原目录。

**落地**（agent:apps-settings-fixer，2026-11-12）：`IgnoreAppsConfig.saveIgnoredAppKeys` 改走 `ConfigFileStore.write`，写成功后才更新 `cachedIgnoredKeys`；临时文件或改名失败时原文件字节和缓存保持旧值。新增 `resetFailedIgnoredApps`，只在 `FAILED` 时把坏文件改名为 `ignored_apps.json.<毫秒>.bak`（同名备份已存在或改名失败则不动文件、不清缓存），然后 `clearCache()` 再按文件不存在进入空列表。`IgnoreAppsFragment` 用 `ignoredKeySetOrNull()`：null 时显示读失败文案和重置按钮，重置和 + 都先弹确认框，+ 不再打开选择页。文案在三份 `strings_r13.xml`，没有改现有 `strings.xml`。`fragment_ignore_apps.xml` 增加 `read_failure_group`。单测 `IgnoreAppsConfigWriteTest`（临时文件失败、改名失败、空文件和截断数组不写回、重置留备份再写入新键、未失败时重置不动文件、不覆盖已有备份）。未跑测试。没有改 `ConfigFileStore.kt`。建议需求 AS-74 未写入 `docs/requirements/snapshot-safety.md`（本路禁止改该文件）。

## r13-2 忽略应用页只发一次目录请求，失败后不按 `MAX_VISIBLE_ATTEMPTS` 退避重试，进度条一直转

状态：成立。

**观察**（作者：agent:r13-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:64-74`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:77-81`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:144-147`；对照 `app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:176-200`
- 症状：忽略列表非空、而应用目录还没加载成功时（例如冷启动的 `loadData` 失败，或打开页面时正有一次拉取、随后失败），打开「设置 → 忽略应用」只看到进度条一直转。这个页面自己不会再发起请求，只能关掉重开。
- 原因：r07-1 的修复让这个页面按 `AppsCatalogUi.shouldShowLoading` 显示进度，目录未加载就转圈；但只在 `onViewCreated` 里、且仅当那一刻 `isAppsLoading` 为假时调用一次 `snapshotViewModel.loadApps()`。之后三个观察者只刷新界面，不再发起请求；如果进入页面时已有拉取在进行，页面自己一次也不请求。AGENTS.md 要求页面可见时目录仍未加载就按 `AppsCatalogUi.MAX_VISIBLE_ATTEMPTS` 退避重试，`AppsListComponent.startCatalogEnsureLoop` 是这样做的，这个页面没有。问题由 r07-1 的修复引入。
- 方向：复用 `AppsCatalogUi.shouldRequestCatalog` 和 `retryDelayMs`，在 `viewLifecycleOwner` 作用域里加与 `AppsListComponent` 相同的退避重试，`onResume` 时重置次数。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v13-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:70-74` 只在 `onViewCreated`、目录未加载且不在加载时调一次 `loadApps()`；`:64-69` 三个观察者只调 `loadIgnoredApps()`，类里没有 `onResume`；`:77-81`、`:144-147` 在目录未加载且没有可显示的行时显示进度。拉取失败时既不发布 `appsList`，也不标记已加载：`InstalledCatalog.kt:64` 返回 null，`AppDataRepository.kt:423-438` 只在成功时 `postValue` 和 `markAppsCatalogLoaded`，`:200-203` 失败时只复位 `isAppsLoading`；而 `isAppsCatalogLoaded` 只会被置 true（`:455-458`）。所以进程内从未加载成功时，只要页面那一次请求失败，或进入时正在进行、页面因此没有自己请求的那次拉取失败，进度条就没有出口。AS-10.1 规定 Root 服务未连接时查询直接抛错，服务一失联就会出现这种失败。作者举的「冷启动 `loadData` 失败」还需要页面自己那一次也失败，这一点不改变判定。对照 `AppsListComponent.kt:177-201` 按 `AppsCatalogUi.shouldRequestCatalog` 和 `retryDelayMs` 重试，`:153-156` 在 `onResume` 清零。适用性：AS-10.2 的主语是应用页，但 AGENTS.md 那句「页面可见时……退避重试」没有限定页面，而忽略页自 r07-1 起就用 `AppsCatalogUi.shouldShowLoading` 显示目录进度，不补重试就只能一直转。MainActivity 里如果应用页视图还在，它的重试协程在后台也会继续跑（`lifecycleScope` 在停止时不取消），但只限它自己剩下的次数，不能当作保证。不是架构审查 r04-3（那条讲 `isAppsLoading` 卡在 true）。级别维持低。 |

**方案**

- 问题类：忽略页在目录未加载时显示进度，却只发一次目录请求，失败后不重试，进度没有出口。
- 不变量：忽略页可见、目录未加载且不在加载时，按 `AppsCatalogUi.shouldRequestCatalog` 发请求，最多 `MAX_VISIBLE_ATTEMPTS` 次，间隔取 `retryDelayMs`。进入时已有拉取在进行，它失败后也要接着请求。目录加载成功就停止并把次数清零，`onResume` 时清零重来。协程只活在 `viewLifecycleOwner` 里。进度判断仍只用 `AppsCatalogUi.shouldShowLoading`，不看 `appsList` 的发射。次数用完后和应用页一样保留进度态。
- 改动：把 `AppsListComponent.startCatalogEnsureLoop` 的循环和 `ensureAttempts` 计数抽成 `main/apps/` 下一个可复用的小类，入参是视图生命周期作用域和 `SnapshotViewModel`；每一步是请求、等待还是停止，抽成 `AppsCatalogUi` 里的纯函数。`AppsListComponent` 和 `IgnoreAppsFragment` 共用这个类。`IgnoreAppsFragment.onViewCreated` 去掉 `:70-74` 的一次性请求，改为启动循环；新增 `onResume`，以清零方式重启；`isAppsCatalogLoaded` 变为 true 时清零。
- 不改：`AppsCatalogUi.MAX_VISIBLE_ATTEMPTS`、`retryDelayMs`、`shouldShowLoading` 的取值；`AppDataRepository.scheduleLoadApps`、`loadApps` 对加载态的写法；忽略键为空时直接显示空态；`AppsListComponent` 现有的重试节奏和 `onResume` 行为。
- 验证：已有 `AppsCatalogUiTest` 的 `visible retry requests only when unloaded and not in flight`、`retry delay increases with completed attempts` 保持通过。单测依赖只有 JUnit，所以新增纯函数用例：未加载且不在加载时，前 `MAX_VISIBLE_ATTEMPTS` 步都是请求，之后是停止；在加载时是等待，且不消耗次数；已加载时是停止；清零后重新计数。协程外壳和界面在真机上用本地调试构建验证（只为验证，不提交）：临时让 `AppDataRepository.loadApps` 的前两次扫描抛错，忽略列表非空时冷启动，停在默认的存档页（避免应用页的重试掺进来），立刻打开「设置 → 忽略应用」，应先看到进度，几秒内自动出列表，logcat 里能看到按 `retryDelayMs` 间隔的多次 `loadApps`。再把失败次数调到超过 `MAX_VISIBLE_ATTEMPTS`，次数用完后切到后台再回来，应重新计数再试一轮。

**落地**（agent:apps-settings-fixer，2026-11-12）：`AppsCatalogUi.nextCatalogEnsure` 把一步收成请求、等待或停止，等待和停止不增加次数，已加载优先于正在加载。`AppsCatalogEnsureLoop` 持有次数和协程，入参是视图生命周期作用域和 `SnapshotViewModel`。`AppsListComponent` 与 `IgnoreAppsFragment` 共用；忽略页去掉 `onViewCreated` 里的一次性 `loadApps()`，`onResume` 清零重启，`isAppsCatalogLoaded == true` 时清零。`MAX_VISIBLE_ATTEMPTS`、`retryDelayMs`、`shouldShowLoading` 的取值未改。单测补在 `AppsCatalogUiTest`：未加载且空闲时前 `MAX_VISIBLE_ATTEMPTS` 步是请求、之后停止；加载中是等待且不消耗次数；已加载是停止；次数清零后重新请求。未跑测试。建议把「页面可见时按该步重试」写进需求，未写入 `snapshot-safety.md`。`docs/modules/app/INDEX.md` 里忽略页「未加载时触发 `loadApps()`」这句因此过时，该文件不在本路允许路径里，未改。

## r13-3 已忽略但未安装的应用在忽略应用页看不到、无法移除，页面还会显示「暂无忽略的应用」

状态：成立。

**观察**（作者：agent:r13-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:64-66`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:133-147`、`app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:211`；对照 `app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:402-407`
- 症状：某应用被加入忽略后又在系统里卸载（或它属于后来被删除的副用户），这条 `包名@用户` 仍留在忽略列表里，但忽略应用页永远不列出它，用户无法长按移除；如果剩下的忽略项都是这种情况，页面显示「暂无忽略的应用」。以后重装该应用时，它会直接从应用页和分组选应用页消失，而用户此前在忽略页里看不到这条记录。
- 原因：页面列表是 `allApps.filter { appKey in ignoredSet }`，`allApps` 只来自 `snapshotViewModel.appsList`，也就是按用户扫描出的已安装目录；忽略键里不在目录中的那部分没有任何展示路径。`IgnoredAppsAdapter` 里「如果未安装，label 会返回 packageName」的注释说明原意是让未安装项也能列出。空态只看 `filteredApps.isEmpty()`，把「有忽略项但都未安装」当成没有忽略项。
- 方向：以忽略键为主列表，目录里查不到的键也生成一行（显示包名和用户），允许移除；空态按忽略键是否为空判断。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v13-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/settings/IgnoreAppsFragment.kt:64-66` 的 `allApps` 只来自已安装目录，`:136-138` 只给目录里对得上忽略键的应用生成行。目录由 `AppDataRepository.kt:402-407` 用 `getInstalledPackages(0, user.id)` 扫出，已卸载的包和已删除用户下的键都没有行。`:123` 只在忽略键为空时走空态分支，`:145-147` 在目录已加载、没有行时显示 `no_ignored_apps`（「暂无忽略的应用」）。生产代码里读忽略列表的只有这个页面和 `AppsListComponent`（`ignoredKeySetOrNull`），也没有清空入口，这些键无处查看、无法移除。重装后，`AppsListComponent.kt:418-419` 的 `HIDE_IGNORED` 会在应用页和向分组添加应用的选择页（`SelectAppFragment.kt:53-63`）把它隐藏。`AppInfo.kt:72-74` 的 `label` 对未安装应用回退到 `archiveLabel` 或包名，和 `IgnoreAppsFragment.kt:211` 的注释一致。补充：从忽略页首个版本 `ebb46ba` 起，列表就只取已安装目录，作者说的「原意」只是推断；这是一直存在的缺口，不是回退，不影响判定。级别维持低。 |

**方案**

- 问题类：忽略页只展示在已安装目录里对得上的忽略键，其余键既看不到也删不掉，空态还把它们当成没有忽略项。
- 不变量：忽略列表读成功时，页面的行覆盖全部忽略键：目录里对得上的键显示该应用，对不上的键也有一行（包名加用户号），同样能长按移除。目录未加载时不把键判为未安装，维持 r07-1 的进度态。「暂无忽略的应用」只在忽略键为空时显示；键非空、但被搜索或系统/用户芯片筛空时，不显示这句。读失败时走 r13-1 的读失败状态。渲染未安装行不在主线程发 IPC。
- 改动：`IgnoreAppsFragment.filterApps` 以 `IgnoreAppsConfig.ignoredKeySetOrNull()` 为主列表，按 `IgnoreAppsConfig.appKey` 与目录对齐。`IgnoredAppsAdapter` 改为接收行模型：已安装行带 `AppInfo`，未安装行只带包名和 userId，不构造会触发 IPC 的 `AppInfo`。未安装行显示包名、用户号、默认图标和「未安装」标注；长按两种行都调 `IgnoreAppsConfig.removeIgnoredApp(packageName, userId)`。未安装行按包名参与搜索，系统/用户芯片只作用于已安装行。空态改为看忽略键是否为空。新文案写进三份 strings。
- 不改：`IgnoreAppsConfig` 的键格式、读写和三态；`AppsListComponent` 的 `HIDE_IGNORED`、`PICK_FOR_IGNORE` 行为；目录加载和 `AppDataRepository.loadApps`。不自动清理未安装的键：要不要清理是产品决定，本条只要求能看到、能删。
- 验证：已有 `IgnoreAppsConfigKeySetTest`、`AppsListFilterTest` 保持通过。把「忽略键加目录得到行列表和空态」抽成纯函数，放在 `visibleAfterIgnore` 旁边，新增断言：键为 `a@0`、`b@0`、`a@10`，目录只有 `a@0` 时，得到一条已安装行和两条未安装行；目录未加载时不产出未安装行；键为空时给出空态；键非空、但搜索把行全部筛掉时，不给出「暂无忽略的应用」。真机：忽略某个应用后用 `adb shell pm uninstall` 卸载它（应用页隐藏了它，无法在本应用里长按卸载），强行停止本应用后重新打开（已加载的目录不会因系统卸载而刷新），进入忽略页应看到它的包名一行，并能长按移除；移除后重装，应用页能看到它。

**落地**（agent:apps-settings-fixer，2026-11-12）：`ignoredAppsPage` 放在 `visibleAfterIgnore` 旁边，以忽略键为主、按 `appKey` 和目录对齐。目录未加载不产出未安装行。已安装行带 `AppInfo`；未安装行是 `IgnoredAppRow.Missing`，只有包名和 userId。适配器对未安装行显示包名、`ignore_apps_not_installed_detail`（用户号和「未安装」）和 `clearAppIcon()` 的默认图标，不构造 `AppInfo`。长按两种行都 `removeIgnoredApp(packageName, userId)`。未安装行只按包名搜索；系统/用户芯片只过滤已安装行。`noIgnoredKeys` 只在键为空时为真，筛空不显示「暂无忽略的应用」；读失败仍走 r13-1。没有自动删除未安装键。单测 `IgnoredAppsPageTest`。未跑测试。建议需求 AS-75 未写入 `snapshot-safety.md`。

## r13-4 进入应用页时解析 `fileSystem` 失败会把 `AppsViewModel.fileSystem` 覆盖成 null，此后勾选分组标签总是空列表

状态：成立。

**观察**（作者：agent:r13-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:164-173`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/BaseAppsFragment.kt:29`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsViewModel.kt:38`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsViewModel.kt:129-132`、`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsViewModel.kt:181-188`；对照 `provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:33-35`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:136-140`
- 症状：应用页（或选应用页）视图创建时，Root 服务或文件服务恰好断开且重连失败。之后服务恢复、列表也照常显示，但勾选任何分组标签都只得到空列表，看起来像这个分组里没有已安装的应用，没有任何提示。要切到别的 Tab 再切回来（选应用页要关掉重开）才恢复。
- 原因：`resolveRuntimeDeps` 在 IO 线程执行 `runCatching { SnapshotApp.getInstance().fileSystem }.getOrNull()`，失败时把 `null` 写进 `viewModel.fileSystem`，本视图之后不再重新解析。应用页的 `AppsViewModel` 是 `activityViewModels()`，这一写还会覆盖之前已经拿到的实例；而 `FileSystemProviderImpl.provide()` 每次返回的是同一个会在 Binder 死亡后自行重连的 `FileSystemImpl`，原来的实例本可以继续用。`filterAppsByTagsWithCache` 在 `fs == null` 时把每个路径都当作 `TYPE_NONE`，`AppTagHelper.isAppInGroup` 因此全部判否，选中的分组标签把所有应用滤掉。
- 方向：解析失败时保留已有的 `fileSystem`，并在后台过滤时按需再解析；或者分组标签改用内存里的分组成员判断，不再依赖逐个 `fileType`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v13-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsListComponent.kt:165-175` 用 `runCatching { SnapshotApp.getInstance().fileSystem }.getOrNull()` 取依赖，然后无条件 `viewModel.fileSystem = fs`；唯一调用点是 `:134` 的 `onViewCreated`，`:153-156` 的 `onResume` 不重新解析。`BaseAppsFragment.kt:29` 是 `activityViewModels()`，这一写会盖掉之前拿到的实例；`SelectAppFragment.kt:31` 用的是本页的 `viewModels()`。`ProvidersImpl.kt:48-50` 调到 `FileSystemProviderImpl.kt:136-140`：先 `awaitRootService()`、`awaitManager()`，重连失败时由 `:115-116` 的 `check`，或 `:109`、`:129` 的 10 秒等待抛错；成功时返回同一个惰性 `FileSystemImpl`（`:33-35`），它每次调用都重新取服务，旧实例本可以继续用。`AppsViewModel.kt:129` 取引用快照，`:184-186` 在 `fs == null` 时一律给 `TYPE_NONE`；`AppTagHelper.kt:78-80` 只认 `TYPE_DIR`，`:153-159` 让选了分组标签的结果为空。列表本身来自全局 `appsList`，不依赖这个字段，照常显示。底栏导航用 `popUpTo` 加 `saveState = true`（`MainActivity.kt:201-209`），切走会销毁应用页视图，切回才重新解析并恢复，与描述一致。本轮 r14-3、r15-4 讲的是别处在异常处理之外解析 `fileSystem` 导致崩溃，不是同一缺陷。级别维持低。 |

**方案**

- 问题类：视图创建时一次性解析 `fileSystem`，失败就把视图模型里的引用写成 null，并一直沿用到视图销毁，分组标签因此总是空。
- 不变量：解析失败不得覆盖已有的非空 `fileSystem`。引用为空且选了分组标签时，要在 IO 线程重新解析，成功后存下并重跑过滤；同一时间只保留一次在途解析。`fileType` 判定语义不变：只认 `TYPE_DIR`，用户不一致或标签解析不到时仍不留下应用（2026-10-24 r12 的两条不变量）。不在主线程解析，也不在主线程发 IPC。
- 改动：`AppsListComponent.resolveRuntimeDeps` 只在解析成功时写 `viewModel.fileSystem`，写入后调一次 `viewModel.refreshMembershipFilter()` 重跑过滤。`AppsViewModel` 增加一个可注入的解析函数，由 `AppsListComponent` 设为在 IO 线程取 `SnapshotApp.getInstance().fileSystem`；`applyFilter` 在 `fs == null` 且 `tagIds` 含分组标签时先调它，成功就回写字段，回写前做代际检查。可选：`onResume` 时字段仍为空，再解析一次。
- 不改：`AppTagHelper.isAppInGroup`、`filterAppsByTags` 的判定；`FileSystemProviderImpl` 的重连逻辑；不把分组标签改成内存里的成员判断（那是另一项设计取舍）；`applyUserTabs` 的用户 Tab 行为。
- 验证：已有 `AppTagFilterTest` 全部保持通过。把「保留已有引用」和「为空时按需解析」抽成可注入解析函数的小函数，新增 JVM 断言：已有实例、解析抛错时，结果仍是原实例；引用为空、解析先抛错后成功时，第二次过滤得到 `ScriptedFileSystem`（或委托 `BatchTestStubFileSystem` 的替身）里报 `TYPE_DIR` 的应用；引用为空、没选分组标签时不触发解析。真机上用本地调试构建验证（只为验证，不提交）：临时让 `SnapshotApp.fileSystem` 在某次取用时抛错一次，先进应用页，切到别的 Tab，在下一次取用会失败时切回应用页（视图重建，解析失败）；再勾选一个有成员的分组标签，应列出该分组里已安装的应用，而不是空列表。

**落地**（agent:apps-settings-fixer，2026-11-12）：`AppsListComponent.resolveRuntimeDeps` 只在 `ensureFileSystem()` 返回非空且原先为空时写入 `viewModel.fileSystem`，写入后 `refreshMembershipFilter()`。解析函数由该组件注入，内部 `withContext(Dispatchers.IO)` 取 `SnapshotApp.fileSystem`。`applyFilter` 在引用为空且 `tagIds` 含 `group_` 时才解析；同一时间只保留一个在途 `Deferred`；回写前用 `storeFileSystemIfCurrent` 对代际，代际不符或结果为空就不写。已有引用时 `fileSystemAfterResolve` 直接返回，不调用解析。`onResume` 时字段仍为空会再解析一次，进行中的那次不会再开一轮。`AppTagHelper.isAppInGroup` 与 `FileSystemProviderImpl` 未改。单测 `AppsFileSystemResolveTest`：已有实例、解析抛错时过滤仍用原实例；空引用先抛错后成功时第二次得到 `ScriptedFileSystem` 报 `TYPE_DIR` 的应用；没选分组标签（含只选 Xposed）不触发解析；代际不符不保存。未跑测试。建议需求 AS-76 未写入 `snapshot-safety.md`。真机「解析失败后勾选分组标签应列出成员」未做。
