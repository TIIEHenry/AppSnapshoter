# AppSnapshoter 开发约束

Root 权限下的 Android 备份/恢复应用：把 APK、数据目录、OBB、媒体打成压缩快照。界面是 MVVM，用 ViewBinding / DataBinding，不引入 Compose。Root 能力经 AIDL 与 libsu 提供，TAR / ZSTD 在 JNI 里完成。

构建：Gradle 9.2.1、AGP 9.0.0、Kotlin 2.3.0、Java 21、compileSdk 36、minSdk 28，NDK 25.2.9519653，CMake 3.22.1。

```bash
./gradlew assembleDebug
./gradlew assembleRelease
./gradlew :app:installDebug
./gradlew test
./gradlew connectedAndroidTest
./gradlew :provider:build
```

`connectedAndroidTest` 需要设备。文档和单元测试的统一入口是 `python3 scripts/wiki/wiki.py verify --root .`，命令只登记在 `docs/wiki.json` 的 `verify` 里。

## 必须直接遵守的规则

- 模块依赖：`app` 依赖 `api`、`instance-sdk`、`provider`；`provider` 依赖 `api`、`hiddenapi`、`systemapi`、`io-nativefs`、`io-tar`、`io-zstd`。改依赖边时同步本句和 `docs/architecture/overview.md` 的依赖图，`ModuleDependencyGraphTest` 拿两处和各模块 `build.gradle.kts` 比对。`instance-sdk` 只放对外 AIDL。`:app` 与 `:provider` 的新代码用 Kotlin；`api` 里的 Java 接口是为了 AIDL，保持接口和数据类，不写实现。现有的 `IServiceClient` 是待迁到 `provider` 的例外，不要照它再加实现。
- 界面不直接做 Root 操作，只通过 `Providers`；恢复后的属主和 SELinux 还原也走 `IFileSystem`。app 进程里的 libsu 主 shell 只用于 root 检测和启动 Root 服务，不用来执行业务命令。启动顺序：`SnapshotApp.onCreate()` 初始化 MMKV，调用 `AppShell.initMainShell` 设置 libsu 默认 shell，创建 `ProvidersImpl`，确认 `Shell.getShell().isRoot`，再 `bindRootService()`；`isRoot` 用的就是前面设置的 shell，两步不能拆开或颠倒。`isRoot` 由 `RootSession` 在后台线程判断（不在主线程等 su），`bindRootService()` 投递回主线程；界面要重新判断 root 时调 `rootSession.check()`，不要自己读 `Shell`。`IAppManager` 与 `IFileSystem` 是进程内普通接口；`IFileCompressor`、`ICompressCallback`、`ITaskHandler` 是 AIDL 类型，但压缩器在 app 进程构造、直接调用，不跨 Binder，`start()` 同步阻塞。Root 通道和安全不变量以 [安全策略](docs/architecture/cross-cutting/security.md) 为准。
- `SnapshotViewModel` 是 `SnapshotApp` 持有的进程级门面，不继承 androidx `ViewModel`，界面用 `SnapshotApp.getViewModel()` 取得；不要再把它放进 `activityViewModels()` / `ViewModelStore`，任一 Activity 结束都会清除它。它没有 `viewModelScope`；`loadGroups`、`addGroup`、`deleteGroup`、`addAppsToGroup` 跑在 `AppDataRepository` 的进程级 `CoroutineScope`（`SupervisorJob` + `Dispatchers.IO`）上，并用 `loadGroupsMutex` 串行重载。
- 应用目录是否在加载，只看 `AppDataRepository.isAppsLoading` 和 `isAppsCatalogLoaded`（经 `SnapshotViewModel` 暴露）。`isAppsLoading` 只由仓库里的 `LoadingCounter` 写，新入口用 `appsLoading.track { }` 包住，不在调用点手写真假。初始 `appsList` 是空 Map，这不是已加载。`AppsListComponent` 在 `!catalogLoaded || isAppsLoading || isLocalProcessing` 时显示进度，不要用 `appsList` 的发射去关进度条。页面可见时，若一次拉取后目录仍未加载，按 `AppsCatalogUi.MAX_VISIBLE_ATTEMPTS` 退避重试。`fileSystem` 和 `users` 在 IO 线程取得：`AppDataRepository` 的非挂起入口只收 `RootDeps`，在仓库协程的 try 内 `resolve()`，不要再给它传已解析的 `IFileSystem`；`ArchiveManager` 的改写与重载自己切到 IO，`RootDepsOffMainThreadTest` 守住这两处。`loadApps()` 只刷新已安装目录；`loadData()` 仍是先分组再应用。
- `MainActivity` 与 `SettingsActivity` 锁定竖屏。底栏顺序是「存档 | 时间线 | 应用」。改主界面尺寸、搜索行、标签 Chip 或底栏留白时读 [界面壳](docs/guides/getting-started/ui-shell.md)，不要把 dp 再抄进本文件。
- `:app` 里用户可见文案放 `res/values/strings.xml`（默认中文），并同步 `values-zh-rCN` 与 `values-en`。XML 用 `@string/`，Kotlin 用 `getString()`。`Log`、`tools:text` 和 `provider` 的技术异常不翻译。见 [国际化](docs/guides/getting-started/i18n.md)。
- `docs/` 是当前需求、原则和设计；`dev/` 是计划、审查和待处理项；`archive/` 是已结束的过程或整篇失效的文档。历史按任务检索，不把归档正文当成当前规则。日常搜索用 `.ignore` 排除这两个历史根；`grep -R` 不读 `.ignore`，常规查询加 `--exclude-dir=archive`。
- 同一主题若 [现行权威表](docs/current-sources.md) 有一行，只读权威列。
- 新建文档路径不得含空格、`#`、`%` 或括号。复制模板后改成具体主题名。状态写在标题下第一行，不写进文件名。新建前运行 `python3 scripts/wiki/wiki.py check-new <路径> --root .`。
- 整页归档用 `python3 scripts/wiki/wiki.py archive <路径> --root .` 预览，再加 `--apply --expect <plan_sha256>` 执行。不要手工搬文件改链接。新归档进入根 `archive/`，不要再放进 `dev/roadmap/archive/`。
- 状态行、核对行、需求条目、审查问题和待处理项的写法以 `scripts/wiki/formats.md` 为准。配置和规则名在 `scripts/wiki/reference.md` 里按名称搜索，不整篇读。
- 核对人、作者、负责人和签收人写成 `human:<名字>` 或 `agent:<名字>`。Agent 只能写 `agent:`。提交里新增 `human:` 会出现 `[user]` 提醒。
- 一次审查放在 `dev/reviews/<开始日期>-<主题>/`，一路一个文件，一条问题一个小节。核对、方案和签收写在问题小节里。能写进已有文件的一节，就不要新建文件。
- 技能或工具生成的计划、报告和草稿放进 `dev/`，不能留在 `docs/`。拿不准放哪、要不要做的事项，一条一个文件写进 `dev/inbox/<类型>/<主题>.md`，写明状态、观察和去向；处理完改为「已完成」再归档。
- 新功能和行为变化在同一次改动里写需求条目。设计写「对应需求：」，计划写「覆盖需求：」，测试说明里写验收编号。普通修复引用已有编号。推翻已采用的决定时，补决策记录，并改掉仍写旧结论的现行文档。
- 开始任务时运行 `python3 scripts/wiki/wiki.py remind --root .`。看到 `[agent]` 就更新对应文档，或在提交信息最后一段写 `Docs-Reviewed: <名称> <理由>`。看到 `[user]`，除非用户已经要求这项修改，否则先向用户确认。不得用 `--no-verify` 跳过钩子。每个 clone 需要一次 `git config core.hooksPath scripts/wiki/hooks`；仓库里有钩子脚本不等于当前副本已经启用。
- 只暂存本次相关文件，不还原其他人或其他 Agent 的未提交改动。占位实现要写明原因、影响和清理时机。

改某个模块前先读该模块的 `README.md`，再读它链到的契约和测试。知识入口是 [docs/INDEX.md](docs/INDEX.md)。开发流程细节见 [开发规范](docs/standards/development.md)。接续已有任务才读 [开发入口](dev/INDEX.md)。
