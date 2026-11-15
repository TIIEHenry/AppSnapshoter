---
title: "app 模块"
type: module
status: active
updated: 2026-11-07
summary: "UI 层 — 含 Activities、Fragments、ViewModels、配置管理；中性灰分组卡片主界面壳层；中英双语 i18n"
---

# app 模块

模块入口：[app](../../../app/README.md)。本页是文件清单。

> 源码路径：`app/src/main/java/tiiehenry/android/app/snapshot/`

## 概述

主应用模块，包含全部 UI 逻辑、ViewModel、配置管理和业务编排，以及对外控制面（`external/`，依赖 `instance-sdk`）。文件数不在这里手写。

## 包结构与关键类

### 根包 `tiiehenry.android.app.snapshot`
| 类 | 职责 |
|---|------|
| `SnapshotApp` | Application 入口，初始化 MMKV → ProvidersImpl → Root 检查 → 绑定服务 |
| `SnapshotViewModel` | `SnapshotApp` 持有的进程级门面，不继承 androidx `ViewModel`，界面经 `SnapshotApp.getViewModel()` 取得；`groupList` / `appsList` / `isAppsLoading` / `isAppsCatalogLoaded` 来自 `AppDataRepository` LiveData；数据变更委托 repository 进程级协程 |
| `RootSession` | 后台判断 root、首次为 root 时请求绑定、连接后一次性解冻遗留挂起；结果不缓存，`MainActivity` 重试调 `check()` |

### `app` — 应用模型与过滤
| 类 | 职责 |
|---|------|
| `AppInfo` | 应用信息数据类（包名、图标、标签、版本） |
| `AppFilterHelper` | 多维过滤辅助（`setupFilterIconToggles` 系统/用户图标、`setupFilterChips` 文字 Chip、标签、用户 ID） |
| `AppFilterType` | 过滤类型枚举 |
| `AppPermission` | 应用权限数据类 |
| `tag/AppTag`, `AppTagHelper`, `TagType` | 标签分类系统；`getAllAvailableTags()` 从 `groupList` 取分组名 |

### `archive` — 存档模型与操作
| 包 | 关键类 | 职责 |
|---|--------|------|
| `archive` | `ArchiveItem`, `MetaInfoHelper`, `SnapshotManifests`, `PackageDirLayout`, `SharedApks` | 存档数据类、元数据读写；`SnapshotManifests` 是已提交清单的唯一改写入口（原子替换、`formatVersion`）；`PackageDirLayout` 定义包目录里的保留名、待提交目录名和 APK 路径 |
| `archive.bean` | `MetaDataItem`, `MetaInfo` | 存档元数据结构 |
| `archive.make` | `ArchiveMaker`, `SnapshotTasks`, `SnapshotCommitter`, `TaskSession` | 快照创建核心逻辑、异步任务；`SnapshotCommitter` 是普通存档与实例备份共用的提交协议；`TaskSession` 是批处理、存档与恢复的用户取消信号（普通/强制），`startAttached` 返回任务错误码；`LocalTaskRun` 是清单与卸载两步的 `ITaskHandler` 实现 |
| `archive.manage` | `ArchiveManager`, `RetentionPolicyExecutor`, `PackageDirSweeper` | 存档管理、保留策略；创建快照和执行保留策略前，`PackageDirOwnership` 要求包目录是分组根的直接子目录，对不上就拒绝（AS-42）；`PackageDirSweeper` 在包级锁内清扫包目录里的半成品 |
| `archive.restore` | `ArchiveRestorer`, `ApkInstaller`, `DataRestorer`, `PermissionRestorer`, `RestoreCancellation.kt`, `ExtractScratchSweeper` | 恢复流程（APK 安装 → 数据恢复 → 权限修复）；改写起点与不可取消区段、部分恢复见 AS-07；`ExtractScratchSweeper` 在恢复前清本应用、Root 连上后清全部应用中断恢复留下的 `.{包名}.extract-{uuid}`（AS-38） |

### `config` — 配置管理
| 类 | 职责 |
|---|------|
| `GlobalConfig` | Kotlin object 单例，MMKV 存储分组排序、时间线预设 |
| `AppConfig` | 每应用配置（ShotConfig、ExcludeConfig、ActionConfig、ExtraItemsConfig） |
| `AppConfigManager` | 单例管理器，缓存 AppConfig 实例 |
| `GroupConfig` | 每分组 MMKV 实例配置 |
| `GroupLocalStorage` | 分组移出登记表时清空该分组 MMKV，下次进程启动再删文件（AS-18.5） |
| `CompressItems` | 压缩项常量（DATA、USER、OBB、MEDIA 等） |

### `group` — 分组模型
| 类 | 职责 |
|---|------|
| `SnapGroup` | 分组数据类（id、name、path、apps），`name` 可选，回退到目录 basename |
| `ArchivedApp` | 分组内已存档应用 |

### `main` — 主界面
| 包 | 关键类 | 职责 |
|---|--------|------|
| `main` | `MainActivity` | 主 Activity：竖屏锁定、紧凑顶栏、悬浮毛玻璃底栏、权限检查、`floatingNavContentPaddingBottom()` |
| `main.launch` | `LauncherFragment`, `LauncherViewModel`, `GroupsAdapter`, `GroupItemAdapter`, `GroupActionsController`, `GroupBatchArchiver` | 存档 Tab：分组列表、快照/恢复操作；格子的安装状态分已安装、未安装、未知（`AppStatusHelper.installState`），单击时在 IO 线程重查，确认未安装才恢复，状态未知时等 Root 服务连上再刷新格子（AS-34）；图标经 `loadAppIcon`，宿主 Activity 已销毁时不调用 Glide，格子回收池挂在 `GroupsAdapter` 实例上（AS-40） |
| `main.launch.batch` | `GroupBatchRestorer`, `GlobalBatchRunner`, `BatchProgress`, `BatchProgressHost` | 分组批量恢复；`BatchProgressCenter` 持有批处理的进程级作用域和进度状态（`BatchProgressStore`），`MainActivity` 的 `BatchProgressHost` 在前台时订阅并显示进度框，关闭结果框才消费结果（AS-39） |
| `main.launch.addgroup` | `AddGroupBottomSheet` | 创建分组 BottomSheet |
| `main.launch.app` | `AppConfigFragment` | 应用配置 BottomSheet |
| `main.launch.config` | `ActionConfigManager`, `ExcludePatternsManager`, `ExtraItemsManager`, `ShotOptionsManager`, `VersionRetentionManager` | 配置管理器集合。压缩等级滑块显示收敛值，没拖动时保留原值（AS-77） |
| `main.launch.config.fragments` | `ExcludePatternBottomSheet`, `ExtraExcludePatternBottomSheet`, `ExtraItemEditBottomSheet`, `FilePickerBottomSheet` | 配置编辑 BottomSheet |
| `main.launch.group` | `GroupConfigFragment`, `GroupSettingFragment`, `PackageStatus`, `PendingUserSelection` | 分组设置；`PendingUserSelection` 让异步用户列表和目录导入的 userId 谁后到都选中同一用户 |
| `main.launch.groupsort` | `GroupSortBottomSheet`, `GroupSortAdapter` | 拖拽排序分组 |
| `main.launch.makearchive` | `SnapshotCreator`, `SuccessSnapshotInfo` | 快照创建编排 |
| `main.launch.makearchive.progress` | `AbstractProgressDialog`, `GroupItemsProgressDialog`, `ItemProgressDialog` | 进度对话框 |
| `main.launch.popup` | `ArchiveItemAdapter`, `ArchiveItemPopupMenu`, `PopupPlacement` | 存档弹出菜单；下方放不下时向上弹出或压缩快照列表高度（`placePopup`，AS-35） |
| `main.launch.exception` | `ArchiveFailedException`, `RestoreFailedException` 等 | 异常类型 |

### `main.apps` — 应用列表 Tab
| 类 | 职责 |
|---|------|
| `AppsFragment`, `BaseAppsFragment` | 应用列表 Fragment；长按 `AppsItemPopupMenu` 见 [应用 Tab Item 长按 Popup](../../systems/snapshot/APPS_TAB_ITEM_POPUP.md) |
| `AppsAdapter`, `AppsListComponent`, `AppsItemPopupMenu`, `AppsPopupGroupAdapter` | 列表与 popup；`groupList` 变化重跑 membership 筛选并重建标签 Chip（保留仍存在的选中）；`IgnoredAppsMode` 决定是否隐藏忽略的应用，`onResume` 发现忽略列表变了就重绑 |
| `AppsViewModel` | 多维过滤 ViewModel（搜索、类型、标签、用户 ID）；过滤在 `Dispatchers.Default` 算，视图重建时搜索词与系统/用户筛选从这里回填。解析文件系统失败不擦掉已有引用（AS-76） |

### `main.selectapp` — 应用选择
| 类 | 职责 |
|---|------|
| `SelectAppFragment`, `SelectAppAdapter` | 添加应用到分组的选择界面；loading 与应用 Tab 同契约（`AppsListComponent` → ProgressBar） |

### `main.timeline` — 时间线 Tab
| 类 | 职责 |
|---|------|
| `TimelineFragment` | 时间线主 Fragment，日期范围筛选、搜索、热力图 |
| `TimelineAdapter` | 列表适配器，搜索高亮 |
| `TimelineViewModel` | 时间线 ViewModel，多选、批量操作 |
| `TimelineRepository` | 数据查询，从 groupList 内存过滤 |
| `TimelineModels` | 数据模型（TimelineEntry、TimeRange、TimePreset） |
| `TimelineGrouping` | 时间段分组逻辑 |
| `TimelineDateFormats` | 按界面语言取日期格式 |
| `TimelineBatchOperator` | 批量恢复/删除/导出；删除以磁盘 `locked` 为准（AS-41）；导出带上快照引用的共享 APK（AS-12.3） |
| `TimelineHeatmapView` | 热力图自定义 View |
| `TimelineStickyHeaderDecoration` | RecyclerView 粘性头部 |
| `TimelineListItem`, `TimelineTextHighlight` | 列表项模型、搜索高亮 |
| `RestoreStrategyDialog` | 恢复策略选择（新/旧快照优先） |

### `main.settings` — 设置
| 类 | 职责 |
|---|------|
| `SettingsActivity`, `SettingsAdapter` | 设置界面（独立 Activity，竖屏锁定，顶栏 + RecyclerView） |
| `IgnoreAppsFragment`, `IgnoreAppsConfig` | 忽略应用管理；应用 Tab 与向分组添加应用的选择页隐藏被忽略的应用（忽略列表读不到时照常显示，AS-23）。忽略页与应用页共用 `AppsCatalogEnsureLoop`，目录未加载时按 `AppsCatalogUi` 退避重试，加载成功或回到页面时清零（AS-10.3）。已忽略但未安装的键仍列出，可长按移除（AS-75）。读失败时显示失败状态和重置，不显示成空列表（AS-74） |
| `AboutActivity` | 关于页（竖屏 Activity） |
| `OpenSourceActivity` | 引用开源 |

### `repository` — 数据仓库
| 类 | 职责 |
|---|------|
| `AppDataRepository` | 单例仓库；`scope`（`SupervisorJob + IO`）执行 `loadGroups` / `addGroup` / `deleteGroup`；`loadGroupsMutex` 防并发 stale；`groupList` / `appsList` / `isAppsLoading` / `isAppsCatalogLoaded` LiveData。`isAppsLoading` 为拉取中；`isAppsCatalogLoaded` 为已成功拿到用户列表（与 `appsList` 初值 `emptyMap()` 区分「尚未加载」）。`isAppsLoading` 只由 `LoadingCounter` 写：`loadData`、`scheduleLoadApps`、`loadApps` 经 `appsLoading.track` 进出，计数归零才写 false，前置失败或取消不会卡在 true（AS-32）；`loadData` 在 `loadGroups` 前即计入加载；`loadApps` 在用户列表为空时不标记 loaded（Root 未就绪/IPC 失败），UI 保持 loading 并可 `scheduleLoadApps` 重试。UI 禁止用 `appsList` 排放驱动 loading |

### `glide` — 图片加载
| 类 | 职责 |
|---|------|
| `SnapShotGlideModule` | Glide 模块注册 |
| `AppInfoDataFetcher`, `AppInfoModelLoader` | 应用图标加载器；缓存键为包名、userId、versionCode 与分组图标路径，取不到真实图标时加载失败、由请求的 `error` 显示默认图标，不把默认图标写进缓存 |

### `ui.widget` — 自定义组件
| 类 | 职责 |
|---|------|
| `TagsFilterLayout` | 标签筛选：单行横向滚动 + 同行展开/收起；reparent 使用 `FrameLayout.LayoutParams`；样式 `Widget.AppSnapshot.Chip.Tag`（22dp，11sp） |
| `SearchFieldExt` | 搜索框扩展函数 |
| `CollapsibleSearchController` | 筛选行 `ImageView` 图标 ↔ `layout_search_field` 展开/收起（时间线、应用 Tab、选应用、忽略应用） |
| `TextHighlight` | 搜索高亮按原文下标，区间不越过原文末尾（AS-69） |
| `FloatingBottomNav` | 悬浮底栏毛玻璃：`RenderEffectBlur` / `RenderScriptBlur`、采样根、82% 不透明玻璃叠色 |

## 主界面布局（`activity_main.xml`）

```
ConstraintLayout (@id/coordinator)
├── LinearLayout toolbar_header — MaterialToolbar (48dp，无分隔线)
├── FragmentContainerView — NavHost，顶部约束到顶栏，底部延伸到屏底
└── BlurView bottom_navigation_container — 固定宽 176dp、水平居中，底部 44dp + 导航栏 inset
    └── LinearLayout bottom_navigation (58dp) — 3× 等宽 ImageButton（26dp 图标，无文字）
```

顶栏固定不随列表滚动；内容延伸到屏底，列表通过 `floatingNavContentPaddingBottom()`（导航栏 inset + 44 + 58 + 12）留出底部空白，最后一项不被悬浮底栏遮挡。底栏玻璃是 82% 不透明 surface 叠色 + 50dp 模糊 + 细描边，不是全透。选中 Tab 只把图标 tint 切到强调色，没有灰胶囊和文字。Tab 导航由 `MainActivity.setupBottomNavigation()` 绑定 `NavController`。

## 设置页布局（`activity_settings.xml`）

```
LinearLayout (@id/settings_root)
├── LinearLayout toolbar_header — MaterialToolbar (48dp)，标题「设置」，返回主界面
└── RecyclerView — 设置项卡片（16dp 圆角、12dp 间距）；忽略应用以 BottomSheet 打开，关于页进入竖屏 AboutActivity
```

Insets 与主界面一致：`toolbar_header` 顶栏避让状态栏，`settings_root` 避让导航栏。详见 [`ui-shell.md`](../../guides/getting-started/ui-shell.md#设置页壳层)。

### `utils` — 工具类
| 类 | 职责 |
|---|------|
| `AppIconUtils` | 应用图标加载和缓存 |
| `AppShell` | Shell 命令执行 |
| `AppStatusHelper` | 应用状态检查 |
| `ApksUtil` | APK 相关工具 |
| `ArchiveRenameHelper` | 存档重命名 |
| `BitmapUtils` | `drawableToBitmap`，默认图标转位图 |
| `GroupPathPickerHelper` | SAF 路径选择器 |
| `JsonUtils` | JSON 序列化 |
| `PathHelper` | 路径操作 |
| `AppSuspendTracker` | 待解除挂起的读改写在进程锁内（AS-67） |
| `AppDetailsLauncher` | 应用详情只打开当前用户或同组资料（AS-70） |

## 统计

| 指标 | 数量 |
|------|------|
| Activity | 2（MainActivity、SettingsActivity） |
| Fragment | 8+ |
| BottomSheetDialogFragment | 10 |
| ViewModel | 4（Snapshot、Launcher、Apps、Timeline） |
| Adapter | 11 |
| 自定义 View | 2（TagsFilterLayout、TimelineHeatmapView） |
| UI 控制器 | 2（CollapsibleSearchController、FloatingBottomNav） |

## 国际化

| 文件 | 说明 |
|------|------|
| `res/values/strings.xml` | 默认文案（简体中文，fallback） |
| `res/values-zh-rCN/strings.xml` | 显式简体中文 |
| `res/values-en/strings.xml` | 英文 |

约覆盖存档、恢复、分组、时间线、应用 Tab、设置和关于页行标题。三份 `strings.xml` 的 key 必须对应。不随语言变化的关于页渠道值写在 `AboutContent.kt`。详见 [`i18n 指南`](../../guides/getting-started/i18n.md)。

## 技术栈

- Kotlin + ViewBinding + DataBinding
- Material3 + Navigation Component
- Coroutines + Flow（`AppDataRepository.scope` 管全局分组/应用数据；各 Tab ViewModel 用 `viewModelScope`）
- Glide（kapt 注解处理器）
- FastJSON2（主）、Moshi、Gson（可用）

## 相关系统

| 系统 | 关系 |
|------|------|
| [快照系统](../../systems/snapshot/INDEX.md) | UI 入口、快照创建/恢复编排 |
| [分组集](../../systems/snapshot/GROUP_SET.md) | 存档 Tab 组织层：`SnapGroupSet` / `ArchiveListItem` / `archiveList` |
| [分组集折展性能](../../systems/snapshot/group-set-expand-perf.md) | Header 折展只内存再投影，禁止 `reloadGroupsLocked` |
| [时间线系统](../../systems/timeline/INDEX.md) | TimelineFragment 及全套时间线组件 |
| [配置系统](../../systems/config/INDEX.md) | GlobalConfig、AppConfig、ExcludePatternsManager |
