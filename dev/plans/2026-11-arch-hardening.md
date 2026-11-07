# 架构加固第二期

状态：执行中。范围：2026-11-06 架构审查之后的加固批次。负责：agent:main。
覆盖需求：AS-06、AS-07、AS-25、AS-29、AS-30。

接替 [架构加固实施计划](2026-08-arch-hardening.md)。旧计划阻塞期间，D3 第 1 点、D4、D7 已经按别的方式落地或被替代，D1 的取消语义已有决策，行号全部漂移，所以另立本计划。旧计划 I1–I5 的不变量表仍是本计划的目标框架，读那张表即可，这里不再抄一遍。问题来源是 [2026-11-06 架构审查](../reviews/2026-11-06-architecture/README.md) 的 r01–r11。

## 承接与作废

| 旧计划项 | 去向 |
|---|---|
| D1 `TaskSession` 与两级取消 | 第 1 批，语义以 [恢复取消](../../docs/decisions/restore-cancellation.md) 为准 |
| D1 余项（`int start()`、删 `state()`、删三处死轮询、`ArchiveMaker` 手写 handler） | 第 5 批 |
| D2 错误码通道 | 第 5 批 |
| D3 FIFO 看门狗 | 作废。原设计基于 FIFO 打开会阻塞的错误假设，已由 r03-1 的占位写端替代 |
| D4 属主与 SELinux 下沉 root 服务 | 作废。r01-1 已改为返回错误文本的 `IFileSystem` 方法 |
| D5 `callTarCli` argv 白名单 | 第 3 批 |
| D6 边界机械检查 | 第 4 批 |
| D7 libsu-nio binder 重连 | 作废，已完成 |
| Phase E 结构清理 | 第 6 批之后 |
| Phase F 数据项表驱动 | 维持原触发条件：下次新增数据项类型时做 |

## 开工门槛

这些不算计划项，但下面各批要在它们之后开始：

- 2026-11-06 修复的 7 条 P1 与修复复审的本轮修完成真机验收，步骤见各问题的「落地」段。复审额外要验的：r07-1 的 `BlockingFifoTest` 仪器化用例；r08-1 的 `cmd package install`（含 split APK）在 Magisk、KernelSU、APatch 上各一台；root 服务里 `ProcessBuilder` 退出码是否可靠（卸载不存在的包应非零）；r08-2 的 GBK 文件名恢复后属主；r10-1 在 SSAID 写回失败的 ROM 上恢复后有记录、不再落入「自上次恢复以来」。
- r06 的六条文档漂移改掉。已处理（2026-11-07，agent:docs-fixer）：r06-1 至 r06-7 涉及的现行文档、`AGENTS.md` 和 `docs/wiki.json` 提醒已按代码现状改，见各条落地记录。未完成：`DESIGN.md` 第 2、3 条原则与「混合 AIDL/纯接口」三处在 `remind.ask_user` 里，建议文本写在 r06-1、r06-4、r06-5 的「待用户确认」段，等用户确认；r06-2 的代码部分（补 `INTERNET`、隐藏 MCP 开关）留待后续。
- r04-4、r03-6 涉及的他人未提交改动在提交前处理。已处理（2026-11-06），见两条的落地记录；`assembleRelease` 已于 2026-11-07 通过。
- r04-2（主线程取 `fileSystem`）单独先修。已修（2026-11-07，agent:mainthread-fixer）：仓库入口改收 `RootDeps`、在协程内解析，`RootDepsOffMainThreadTest` 守住；同类的项目审查 r08-4（`ArchiveManager`）、r07-3（时间线导出）一并修，见三条的落地记录。未完成：杀 root 服务进程后的真机验收。

## 任务清单

### 第 1 批：恢复取消语义（AS-07）

- [x] 按 [恢复取消](../../docs/decisions/restore-cancellation.md) 的实施清单落地 `TaskSession`、改写起点和 `NonCancellable` 区段，覆盖 r05-7、r03-2。已完成（agent:cancel-fixer，2026-11-07）：`rewriteFromStart` 与 `runRestoreSteps` 在 `ArchiveRestorer` 统一实现，五个入口共用；时间线批量恢复改用 `runGroupRestoreLoop`；`InstanceStore` 重跑分支删除。验收 `RestoreCancellationTest`、`TaskSessionTest`、`GroupRestoreLoopTest`，与清单的差异见决策「实施记录」。未完成：决策里的两项真机验收；存档一侧的强制取消仍只在任务之间生效，归第 5 批。
- [x] 改掉决策里列出的仍写旧取消语义的文档。已完成（agent:cancel-fixer，2026-11-07）：`INSTANCE.md`、`group-batch-restore/` 的 03、06、07、快照系统 `INDEX.md` 并发段，以及现行权威表那一行。

### 第 2 批：额外项目允许域（AS-06）

- [x] 按 [额外项目的路径允许域](../../docs/decisions/extra-item-restore-target.md) 落地 `ExtraItemTargets` 与三处接入，覆盖 r02-2 余项。已完成（agent:extra-target-fixer，2026-11-07）：纯函数放在 `provider` 供 app 与 Root 进程共用；恢复预检、制作、配置编辑三处接入，恢复进度行显示目标路径，文件选择器的约束补为 AS-06.5；验收见 AS-06 与决策的实施记录。未完成：决策里列的真机两项。
- [x] `security.md` 威胁模型改为「快照内容与共享存储上的配置是不可信输入」。已完成（agent:extra-target-fixer，2026-11-07）。
- [x] 处理 [meta 包名与存档目录不一致](../../archive/dev/inbox/security/meta-package-name-mismatch.md) 的分诊结论。2026-11-07 随项目审查 r05-1 落地：加载时以包目录名为权威包名，恢复前校验清单包名与目标包名，见 [r05-1](../reviews/2026-11-06-project/r05-config-group.md) 落地记录。

### 第 3 批：Root 表面收窄

- [x] D5：`TarArgvValidator`，`callTarCli` 只接受白名单 argv。已完成（agent:root-surface-fixer，2026-11-07）：只收打包 `tar -cpf -` 与解包 `tar -xpf -` 两种形状，其余选项一律拒绝并返回 -2，盘点到的三处现网 argv 全部通过，见 [r02-3](../reviews/2026-11-06-architecture/r02-root-ipc.md) 落地记录。
- [x] r02-3：`stdOut`、`stdErr`、`pipeFile` 限定在缓存目录；`onTransact` 校验调用方 uid。已完成（agent:root-surface-fixer，2026-11-07）：`TarIoPaths` 规范化后要求在 Root 上下文的 `cacheDir` 内且不是符号链接，`RootCallers` 拒绝非本应用 uid；未做真机验收。
- [x] r02-1：11 处 `RemoteException` 换成能过 Binder 的异常，加源码扫描测试。已完成（agent:root-surface-fixer，2026-11-07）：余下 10 处（SSAID 一处此前已改）全部改为 `IllegalStateException`，`RootServiceExceptionsTest` 扫描 root 侧源码守住；`AppManagerImpl` 对元数据三项的处理不在本项。
- [x] 第 2 批的目标允许域下沉到 root 解压入口。已完成（agent:extra-target-fixer，2026-11-07）：`TarArgvValidator` 的解包形状必须带 `-C` 且目录在允许域的并集内；`FileSystemHandler` 的 `extractTar`、`extractTarFromFd` 和 `callTarCli` 的解包形状经 `RootExtractTargets`，原路径与解析符号链接后的路径都要通过（AS-06.6）。Root 侧不知道被恢复的包，挡不住写进别的包的私有目录；解压后的 `move` 不在校验内。未做真机验收（确认 `canonicalPath` 不误拒正常恢复）。
- [x] 打包入口的源路径与解压后的改名按同一允许域校验。已完成（agent:tar-fixer，2026-11-07）：先盘点现网全部打包源（`ArchiveMaker` 的数据项目录、额外项目、已安装 APK）和解压后的改名（两个解压器的 `publishExtractedDirectory`、额外项目单文件恢复的 `replaceRestoredFile`）；`callTarCli` 的打包形状逐个成员经 `RootArchiveSources`（解压并集加安装根下的 `.apk`，原路径与 tar 实际打开的路径都要通过，AS-06.7）；解压后的改名改经 Root 侧 `moveExtracted`，源和目标经 `RootExtractTargets.requireEntry`（AS-06.8）。验收 `RootArchiveSourcesTest`、`RootExtractTargetsTest`，见 [r02-3](../reviews/2026-11-06-architecture/r02-root-ipc.md) 落地记录。未做真机：系统应用、二级用户各存档和恢复一次确认不误拒。
- [x] r06-2 代码部分：给 `app` 补 `android.permission.INTERNET` 并在真机确认 MCP 能监听；补上之前在设置页隐藏 MCP 开关，并在 `INSTANCE.md` 写清现状。已完成（agent:external-fixer，2026-11-07）：`AndroidManifest.xml` 声明 `INTERNET`，`McpInstanceServer` 仍只绑 `127.0.0.1`；不再需要隐藏开关，改为 `ExternalRuntime` 记下监听结果，设置页 MCP 开关下方显示「正在监听」或错误色的「无法监听」及原因；`INSTANCE.md` MCP 小节与 `security.md` 残余风险已改。未完成：真机确认 MCP 能监听，见 r06-2 落地记录。
- [x] `AppLauncher` 的 `am moveTaskToFront` 在 Android 16 上是未知命令（退出 255），每次都靠回退到 `am start`；换成可用的调用或删掉这一步。已完成（agent:root-surface-fixer，2026-11-07）：删掉 `dumpsys` 找任务和 `moveTaskToFront`，只执行原本每次都会走到的 `am start`，真机上的启动行为不变。
- [x] r10-3 余项：`IFileSystem.listDirOrNull`，让列目录失败和空目录可区分；之后去掉 `SharedApks` 里「列表须含 `apks`」的间接判断。已完成（agent:repo-fixer，2026-11-07，随项目审查 r06-3 落地）：`FileSystemImpl` 透传 libsu 的 null；`sharedApkReferencedOnDisk` 收 `List<String>?`，null 保留 APK，去掉 `mustContain`；分组集发现与 `PackageDirTransfer` 也改用它。`ArchiveManager.clearAllArchives` 的 `sharedApksRemovable`（重列须含 `apks`）和 `cleanupArchivedApks` 的版本目录判断仍用 `listDir`，未改。

### 第 4 批：边界机械检查

- [x] D6：`:provider` 内部类 `internal` 化，加 `BoundaryImportTest`（r01-2 的 allow-list 版），防止 r01-1 回归。2026-11-07 落地（agent:boundary-fixer），公开面清单见 [provider 模块 · 对 app 的公开面](../../docs/modules/provider/INDEX.md#对-app-的公开面)，记录见 [r01-2](../reviews/2026-11-06-architecture/r01-module-boundaries.md)。

### 第 5 批：任务契约与错误通道

- [x] D1 余项与 D2，见旧计划对应小节。已完成（agent:task-contract-fixer，2026-11-07）：`ITaskHandler` 改为 `int start()`、删 `state()`，契约写在 AIDL 注释里；`DataRestorer` 两处与 `ApkInstaller` 的死轮询删除，`SnapshotCommitter` 的三处 `state()` 判断改为看返回码；四个压缩器统一经 `TaskRun`，`ArchiveMaker` 的清单与卸载两步统一经 `LocalTaskRun`。D2：`api` 新增 `CompressErrorCode`，`onError(int, String)` 与返回值同码，取消优先；tar 自己失败带 stderr 摘要，Root 拒绝参数单列，被 stop 的 tar 不算原因。`CompressState` 删除。验收 `TaskRunTest`、`ArchiveForceCancelTest`（AS-25.3）。未做：解压侧 tar 的 stderr 仍只在 Root 日志（`extractTarFromFd` 只回布尔），旧计划 I3 的「UI 错误信息含 stderr」只对压缩成立。2026-11-07（agent:tar-fixer）补上解压侧：`extractTarFromFd` 返回 `TarExtractResult`，tar 失败是 `ERR_TAR_FAILED` 带 stderr 摘要，目标被拒是 `ERR_ARGV_REJECTED`，经 `onError` 交回（AS-25.4，`TarExtractResultsTest`），见 [r03-4](../reviews/2026-11-06-architecture/r03-compression-pipeline.md) 落地记录。
- [x] r03-3 小步、r03-5 tar 终止令牌。已完成（agent:task-contract-fixer，2026-11-07）：r03-3 两个小步由 `TaskRun` 统一（逃逸异常只回调一次 `onError`、终态后丢弃进度，`compressTarStream` 返回前 `cancelAndJoin` 进度协程）；r03-5 用压缩侧 stdout 的 FIFO 路径作令牌，`ISnapShotRootService.stopTar` 经 Root 侧 `TarProcesses` 结束 tar（SIGTERM，2 秒后 SIGKILL），取消和读端失败都会调用，早到的 stop 拒绝随后的启动（AS-25.2）。未做：r03-5 的启动路径收敛（JNI 直接用 fd、删 `ProcessBuilder`），压缩侧仍没有父进程死亡信号。2026-11-07（agent:tar-fixer）补上父进程死亡信号：`callTarCli` 经环境变量把 Root 进程 pid 交给 tar，`tar-cli.c` 在 `main` 之前设置 `PR_SET_PDEATHSIG` 并核对父进程（AS-25.5，`TarCliParentDeathTest`）；启动路径收敛仍未做，原因见落地记录。见 [r03-3、r03-5](../reviews/2026-11-06-architecture/r03-compression-pipeline.md) 落地记录。
- [x] r03-2 余项：分组批量存档的强制取消中断当前应用的压缩任务。已完成（agent:task-contract-fixer，2026-11-07）：`GroupBatchArchiver` 的两个 `AtomicBoolean` 换成 `TaskSession`，`SnapshotCreator` 把 `session::startAttached` 交给 `SnapshotCommitter`，被中断的载荷任务（`ERR_CANCELLED` 且已强制取消）按 `Cancelled` 结束、不进任何名单；发布后仍按 AS-14 算成功（AS-25.1）。验收 `ArchiveForceCancelTest`。未做真机验收。
- [x] 按现状重写 I1、I2 的联合验收。已完成（agent:task-contract-fixer，2026-11-07），见下面「I1、I2 联合验收（按现状）」。

#### I1、I2 联合验收（按现状）

旧计划的 I1、I2 以 `FifoGuard` 和 open 超时为前提，D3 作废后改写为下面四条，每条对应可运行的测试（`./gradlew test` 内）：

| 不变量 | 内容 | 测试 |
|---|---|---|
| I1-a | `start()` 阻塞到终态并返回 `CompressErrorCode`；返回时恰好一次终态回调、码与返回值相同、之后无进度；至多执行一次 | `TaskRunTest` |
| I1-b | `cancel()` 中断正在运行的 `start()`，包括 tar 不写输出（阻塞在读源）的阶段：2 秒内返回 `ERR_CANCELLED`，Root 侧 tar 经 `stopTar` 结束；启动前取消不碰 tar | `TaskContractInvariantTest`（I1 两条，真实 FIFO）、`TarProcessesTest`（真实进程） |
| I1-c | 用户取消只有 `TaskSession` 一个来源；存档、批量存档、恢复的强制取消都经它中断当前任务 | `CancelFlagSourceGuardTest`（源码扫描）、`ArchiveForceCancelTest`、`RestoreCancellationTest`、`TaskSessionTest` |
| I2 | 管线任一侧失败，另一侧在有限时间内退出：tar 打开写端前失败、读端出错时 tar 仍在写、读端出错时 tar 不写输出 | `TarFifoTransferTest`（前两种）、`TaskContractInvariantTest`（I2，第三种） |

仍要真机确认的只有 Root 进程上的行为：批量存档大应用时强制取消 2 秒内停止、Root 进程下没有残留 `libtar-cli.so`；杀掉 Root 服务进程时压缩任务以失败返回。
- [x] r09-4 余项：`GroupBatchArchiver` 逐项推进链抽成可测函数并补测试。已完成（agent:batch-result-fixer，2026-11-07）：推进链抽成不依赖 Android 的 `archiveSequentially`，`GroupBatchArchiver` 只做接线；`BatchArchiveSequenceTest` 用真实 `launchWithFinish` 覆盖各种取消下全局锁与逐项锁都释放、结束回调恰好一次，见 [r09-4](../reviews/2026-11-06-architecture/r09-fix-locks.md) 落地记录。
- [x] r11-2：实例备份的读取告警进结果（`instance-sdk` AIDL 末尾追加警告字段），批量存档完成对话框汇总告警，替代逐项 Toast。已完成（agent:batch-result-fixer，2026-11-07）：AIDL 只有 `call(String)`、结果是 JSON，所以改为在结果 JSON 里加可选 `warnings` 字段（AS-03.6），不动 AIDL；实例返回文案逐行带告警；批量存档改由完成进度框汇总、成功列表逐项列出，单应用快照合并成一条提示。未在真机制造读取失败验证，见 [r11-2](../reviews/2026-11-06-architecture/r11-fix-integration.md) 落地记录。
- [x] 剩余三处固定「已有批量任务进行中」提示（`AppsFragment` 卸载、`AddAppsResultUi` 两处）：要先让 `AppDataRepository` 的 `Busy` 带上占用原因。已完成（agent:batch-result-fixer，2026-11-07）：三种 `Busy` 带 `BusyReason`，三处按原因提示；卸载挡的是任意目录的占用，非批处理时用新文案，见 [r09-3](../reviews/2026-11-06-architecture/r09-fix-locks.md) 落地记录。

### 第 6 批：快照域结构债

- [x] r05-2 清单原子更新、r05-5 提交器、r05-6 布局类与清扫、r05-8 有效配置解析。
  - [x] r05-2 清单原子更新。已完成（agent:storage-fixer，2026-11-07）：`archive/SnapshotManifests.kt` 是已提交清单的唯一改写入口（临时文件读回比对、改名为备份、换入、删备份，失败放回），锁定切换改调 `ArchiveManager.setArchiveLocked`，`MetaInfoHelper.writeToArchive` 删除；加载时清单解析失败置 `archivesComplete = false`。需求 AS-29，决策 [快照清单的格式版本与原子更新](../../docs/decisions/snapshot-manifest-format-version.md)，`SnapshotManifestsTest`、`ArchivedAppManifestLoadTest` 覆盖，见 [r05-2](../reviews/2026-11-06-architecture/r05-snapshot-domain.md) 落地记录。
  - [x] r05-6 布局类与清扫。已完成（agent:storage-fixer，2026-11-07）：`archive/PackageDirLayout.kt` 定义保留名、待提交目录名、APK 暂存目录名和 APK 路径，`SharedApks.DIR_NAME`、`InstancePaths.ROOT_DIR`/`COMMITTING_SUFFIX`、`APK_STAGING_DIR` 改为它的别名；`archive/manage/PackageDirSweeper.kt` 在 `reconcileInstances` 的包级锁内清扫。需求 AS-30，`PackageDirLayoutTest`、`PackageDirSweeperTest` 覆盖，见 [r05-6](../reviews/2026-11-06-architecture/r05-snapshot-domain.md) 落地记录。未做：时间线导出带上共享 APK。
  - [x] r05-5 提交器。已完成（agent:commit-fixer，2026-11-07）：`SnapshotCommitter` 供 `SnapshotCreator` 与 `InstanceStore` 共用，`ArchiveMaker.makeSnapshot` 失败抛 `SnapshotPrepareException`（带原因和文案），需求 AS-28.1、AS-28.2，见 [r05-5](../reviews/2026-11-06-architecture/r05-snapshot-domain.md) 落地记录。
  - [x] r05-8 有效配置解析与计划构建。已完成（agent:commit-fixer，2026-11-07）：`archive/DataItemPlan.kt` 的 `resolveSnapshotConfig`、`planSnapshotItems`、`planRestoreSelection` 为纯函数，制作、恢复、保留策略、批量存档筛选共用，`DataItemPlanTest` 覆盖，见 [r05-8](../reviews/2026-11-06-architecture/r05-snapshot-domain.md) 落地记录。
- [x] r10-2 余项：清单 `formatVersion`，与 r05-2 一起设计，让旧版本不再整份重写新格式清单。已完成（agent:storage-fixer，2026-11-07）：新清单写 `formatVersion = 1`（缺省为 0）；改写只改目标键并保留其余键；读到更高版本只读不写（理由见决策）。需求 AS-29.2，`SnapshotManifestsTest` 覆盖，见 [r10-2](../reviews/2026-11-06-architecture/r10-fix-archive.md) 落地记录。早于本版本的设备仍会整份重写，多设备仍要一起升级。
- [x] r10-5：APK 摘要缓存、可取消的摘要计算、批量删除只扫一次清单。已完成（agent:commit-fixer，2026-11-07）：摘要按「路径、大小、修改时间」缓存在本机 MMKV，制作前的摘要计算在每个未命中缓存的文件前检查强制取消；保留策略和时间线批删经 `SharedApkReclaim` 每个包目录只扫一次清单；需求 AS-28.3、AS-28.4，`SharedApkDigestTest` 覆盖，见 [r10-5](../reviews/2026-11-06-architecture/r10-fix-archive.md) 落地记录。未做：复用命中后提交前预检跳过 APK 包的 md5、摘要计算的进度显示。
- [x] r10-7：并入 r05-6 的清扫入口，清掉残留的无清单目录。已完成（agent:storage-fixer，2026-11-07）：清扫删除超过 24 小时的 `.snapshot-*.pending` 和空目录，补完两步改名中断的快照，非空且无清单的目录只记日志不删。AS-30.2、AS-30.3，见 [r10-7](../reviews/2026-11-06-architecture/r10-fix-archive.md) 落地记录。
- [x] `ArchiveManager.cleanupArchivedApks` 删版本目录的条件抽成纯函数并补单测。已完成（agent:storage-fixer，2026-11-07）：`apkVersionDirRemovable(firstListing, stem, relist)`，两次列目录都改用 `listDirOrNull`，重列返回 null 不算空；`ApkVersionDirRemovableTest` 覆盖（AS-02.2）。
- [ ] 之后再排旧计划 Phase E 与 r02-5、r02-6、r02-7。r02-5（agent:module-fixer）、r02-7（agent:app-state-fixer）已完成。r02-6 与 Phase E 的「`IServiceClient` 迁出 `:api`」（r01-3）已完成（agent:rootconn-fixer，2026-11-07）：两个 Root 服务共用 `provider` 的 `RootServiceBinding`，`api` 里的绑定实现、`IServiceRemoteObserver`、`AppManagerProvider` 删除，`Providers` 提供连接状态读取与监听；需求 AS-37，见 [r02-6](../reviews/2026-11-06-architecture/r02-root-ipc.md)、[r01-3](../reviews/2026-11-06-architecture/r01-module-boundaries.md) 落地记录。Phase E 其余项（app `AppInfo` 去服务引用、`SnapGroup.loadApps` 扫描迁移、顺带三项）未做；r02-6 的真机验收未做。

## 验收标准

- [ ] 每批的验收写在对应决策记录或审查问题的「方案」里，该批完成时逐项打勾并引用测试名。
- [ ] 旧计划 I1–I5 在第 5 批结束时全部成立。2026-11-07（agent:task-contract-fixer）：I1、I2 按上面改写后的四条由测试守住；I3 只在压缩侧成立（解压失败没有 tar stderr）；I4、I5 见第 3、4 批。真机项未做，所以不打勾。2026-11-07（agent:tar-fixer）：I3 在单元层面对压缩和解压都成立，失败带错误码和 tar stderr 摘要经 `onError` 交回（`TaskRunTest`、`TarExtractResultsTest`，AS-25.3、AS-25.4）；旧计划 I3 的真机项（人为制造 tar 失败，界面错误信息含 stderr 摘要与错误码）未做，仍不打勾。

## 风险与依赖

| 风险或依赖 | 缓解 |
|---|---|
| 第 1 批改动 `ArchiveRestorer` 与四个批处理入口，和 r09 的锁修复交叠 | 先合入本轮修复复审的结论再开工 |
| 旧计划文件有他人未提交的一行改动 | 那行提交后，再把旧计划状态改为「被替代」并用 `wiki.py archive` 归档 |
