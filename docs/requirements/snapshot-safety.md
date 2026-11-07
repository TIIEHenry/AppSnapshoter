# 快照安全需求

这里只登记已经能用测试对照的行为。没有编号的现有功能不等于被取消；新行为再追加条目，不把整份产品说明改写成需求清单。

### AS-01 恢复预检失败时不改写应用数据

状态：已实现。

- AS-01.1 存档声明的描述项缺失时，预检失败，不产生空的成功结果。
- AS-01.2 压缩文件缺失或校验失败时，预检在改写目标数据之前失败。

设计见 [快照破坏性操作的安全顺序](../decisions/snapshot-operation-safety.md)。验收由 `RestorePreflightTest` 覆盖。

### AS-02 共享 APK 按内容识别，回收以磁盘为准

状态：已实现。

- AS-02.1 版本号和大小相同但内容摘要不同的 APK 不复用、不覆盖；没有摘要的旧清单恢复时只找 `apks/{versionCode}/{size}`。
- AS-02.2 删除存档后回收共享 APK 前，重新读取该包目录下的全部清单；任一清单缺失、读不到或解析失败时保留 APK。包目录用 `listDirOrNull` 列出，返回 null 即视为读不到；条目刚列出却读成不存在也按读不到处理；能读到的列表即使不含 `apks`，也按列出的清单判断。没有摘要的清单同时算作引用同版本的 `{size}` 和所有 `{size}-*`。清空全部存档时，重新列出的包目录必须仍含 `apks` 且只剩保留项，才删除 `apks/`。
- AS-02.3 制作快照时新打包的 APK 先写在待提交快照目录里，写待提交清单之前才移进 `apks/`（先载荷、后描述文件）；之前的任务失败或取消时，`apks/` 里不留新文件。APK 已移入、快照却没有发布时，若磁盘上没有已发布的快照或实例引用它，就把它删掉。

来源：[r05-3](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-2、r10-3](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)、[项目审查 r06-3](../../dev/reviews/2026-11-06-project/r06-repository-state.md)、[项目审查 r03-6](../../dev/reviews/2026-11-06-project/r03-archive-core.md)。验收由 `SharedApksTest`（AS-02.1、AS-02.2）和 `SharedApkStagingTest`（AS-02.3）覆盖；实例备份在 APK 已移入、实例发布失败时还不回收，这一小段窗口留下的 APK 等下次删除同版本快照时回收。

### AS-03 权限与 SSAID 的读写失败进入结果

状态：已实现。

- AS-03.1 备份时 SSAID 或权限读取失败，写进清单，不当成「没有」；单应用快照提示用户，实例备份与批量存档的提示见 [r11-2](../../dev/reviews/2026-11-06-architecture/r11-fix-integration.md)。
- AS-03.2 清单写明已保存权限时，`permissions.json` 缺失或损坏使恢复预检失败；没有这项记录的旧快照，缺文件或损坏都告警并跳过权限。
- AS-03.3 数据项全部恢复后先写恢复记录，再写回权限和 SSAID。SSAID 写回失败不阻止恢复记录，结果以告警提示用户；权限写回失败使恢复报失败，但恢复记录已写。SSAID 写回只有写进 `settings_ssaid.xml` 落盘后才算成功，落盘失败按写回失败处理。
- AS-03.4 高级恢复只在所选项覆盖快照的全部数据项和额外项目、且已安装 APK 与快照一致或本次也恢复了 APK 时写恢复记录；只取了部分项时不写，应用不因局部提取退出「自上次恢复以来」的范围。
- AS-03.5 `settings_ssaid.xml` 不存在或为空时按新编码初始化，写出的 `<settings version>` 不低于 121；值为空的 `tag` 不写成 `"null"`。

来源：[r05-4](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-1、r10-6](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)、[项目审查 r02-1](../../dev/reviews/2026-11-06-project/r02-provider.md)、[项目审查 r03-4](../../dev/reviews/2026-11-06-project/r03-archive-core.md)、[项目审查 r01-1](../../dev/reviews/2026-11-06-project/r01-contracts-native.md)。验收由 `SnapshotSideStateTest`、`RestorePreflightTest`、`PermissionRestoreTest`、`RestoreCompletionOrderTest`、`SsaidStoreTest`、`SettingsStateEncodingTest`（AS-03.5）覆盖；SSAID 写入后 system_server 内存里的表会不会在它下次写盘时盖掉这次写入，未经真机验证。AS-03.5 的「空文件写入后重读」需要 `Looper`、`AtomicFile`，JVM 上跑不了，`SettingsStateEncodingTest` 只覆盖写出版本和 `tag` 编码。

### AS-04 不提交空的数据归档

状态：已实现。

- AS-04.1 压缩时 FIFO 读端只在 tar 退出后读到结束，不因读端先于 tar 打开写端而得到空输出。
- AS-04.2 tar 输出少于 1024 字节时，这一项压缩失败，不进入完成状态。

来源：[r03-1](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md)、[r07-1](../../dev/reviews/2026-11-06-architecture/r07-fix-fifo.md)。`TarFifoTransferTest` 用真实 FIFO 覆盖 `relayTarFifo` 的编排和 1024 字节下限；`openHeldFifo` 打开的占位写端、读端关闭能唤醒阻塞读（取消路径）依赖 Android 的 `Os` / `ParcelFileDescriptor`，由 `provider/src/androidTest` 的仪器化测试或真机验收，落地前只经代码阅读。

### AS-05 同一应用的改写操作互斥，批处理锁必然释放

状态：已实现。

- AS-05.1 单次恢复、锁定切换、重命名与同一存档目录的快照、删除互斥；读写应用数据的操作（单次恢复、快照、实例备份与恢复）还与同一应用（同一用户下的同一包名）在任何分组里的这类操作互斥。包级锁经 `PackageOpGuard` 同时以存档目录和 `userId:packageName` 登记，只改存档目录的操作（删除、锁定、重命名、移动）只取目录键。单次操作进行中不能开始全局批处理。取不到锁时提示用户，提示区分「批处理进行中」和「单应用操作占用」，删除类操作被占用时不报删除失败。
- AS-05.2 批处理的协程被取消、抛错、正常结束，或作用域在协程开始前已取消时，全局批处理锁和逐项取的包级锁都会释放。
- AS-05.3 快照和实例备份先解除对应用的挂起，再释放包级锁；解除挂起抛错时锁照样释放。挂起、解除挂起和包级锁都用应用自己的 `userId`。

来源：[r05-1](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r04-1](../../dev/reviews/2026-11-06-architecture/r04-app-state.md)、[r09](../../dev/reviews/2026-11-06-architecture/r09-fix-locks.md)、[r11-1](../../dev/reviews/2026-11-06-architecture/r11-fix-integration.md)、[项目审查 r06-5](../../dev/reviews/2026-11-06-project/r06-repository-state.md)。`PackageStatusAndRenameTest` 覆盖 AS-05.3 的解冻与放锁顺序；`PackageOpGuardLockTest`、`GlobalBatchReleaseTest`、`SingleRestoreGuardTest`、`ArchiveMutationUiTest` 覆盖锁的取放、单次恢复的占用分支、删除被占用时的提示和批处理启动；分组批量存档的逐项释放链和 `SnapshotViewModel.endBatchOperation()` 的线程分支只经代码阅读和真机。

### AS-06 额外项目的路径只能落在允许域内

状态：已实现。

- AS-06.1 额外项目的恢复目标必须位于当前用户的共享存储（排除根、`Android` 四个容器目录本身，以及其他包的 `Android/data`、`Android/obb`）或本应用的 `/data/user/{u}/{pkg}`、`/data/user_de/{u}/{pkg}` 之内，且不是当前存档目录的祖先；越界时预检失败，不改写任何目标。
- AS-06.2 制作快照时，配置里越界的额外项目路径使该应用的快照在压缩前失败，提示写出项目名和路径。
- AS-06.3 编辑额外项目时越界路径不能保存，输入框显示原因。
- AS-06.4 恢复进度里额外项目一行显示目标路径。（人工验证）
  验收核对：AS-06.4，agent:extra-target-fixer，2026-11-07。
- AS-06.5 额外项目的文件选择器只提供允许域内的浏览根（当前用户共享存储、本应用的 `user` 与 `user_de`），返回上级不越过所选根。
- AS-06.6 Root 进程的解压入口不信任 app 侧的判断，自己按允许域对所有用户和包取的并集校验目标目录，原路径和解析符号链接后的路径都要通过；越界时不建目录、不启动 tar。

设计见 [额外项目的路径允许域](../decisions/extra-item-restore-target.md)。判断写成同一个纯函数 `ExtraItemTargets`（`provider` 模块，app 与 Root 进程共用），路径里出现 `.` 或 `..` 分量直接拒绝，共享存储按大小写不敏感比较。验收：`ExtraItemTargetsTest`（AS-06.1 至 AS-06.3 的判断本身，含 `..`、别名 `/sdcard`、`/storage/self/primary`、`/data/media/{u}`、`/data/data`、大小写变体、其他用户、其他包、存档目录祖先）、`RestorePreflightTest`（AS-06.1，越界时 `verifyFile` 未被调用）、`ExtraItemSnapshotGateTest`（AS-06.2）、`FilePickerPathsTest`（AS-06.3、AS-06.5）、`RootExtractTargetsTest` 与 `TarArgvValidatorTest`（AS-06.6，含指向域外的符号链接）。AS-06.4 只经代码阅读（`ArchiveRestorer.restoreItems` 的进度标签用 `archive_restore_extra_progress`）。未经真机验证：篡改 meta 的恢复失败、配置页输入 `/data/system` 不能保存、Root 侧 `canonicalPath` 在各设备上的解析结果不误拒正常恢复。

### AS-07 取消正在进行的恢复只有三种结束状态

状态：已实现。

- AS-07.1 改写起点（预检通过、强停之前）之前的任何取消使恢复中止，目标应用的 APK、数据、权限和 SSAID 不变，结果为「已取消，未改动」。
- AS-07.2 改写起点之后，协程取消不中断恢复，当前应用做完；普通取消只阻止下一个应用开始。
- AS-07.3 强制取消立即中断当前数据项，该项目标目录保持原样；剩余项、权限、SSAID 不恢复，不写恢复记录；结果列出已替换与未替换的项，批处理把它计入失败名单。强制取消到达时若全部数据项都已替换，没有可中断的项，按完成处理：照常恢复权限与 SSAID 并写恢复记录，避免留下数据完整、权限缺失且落回「自上次恢复以来」范围的应用。
- AS-07.4 单次恢复、分组批量、时间线批量、实例恢复、外部切换实例的取消语义相同，都由 `ArchiveRestorer` 实现。

设计见 [取消正在进行的恢复](../decisions/restore-cancellation.md)。验收测试：`RestoreCancellationTest`（AS-07.1、AS-07.2、AS-07.3）、`TaskSessionTest`（AS-07.3）、`GroupRestoreLoopTest`（AS-07.2、AS-07.3，分组批量与时间线批量共用的循环）。AS-07.4 由结构保证：五个入口都经 `ArchiveRestorer` 的 `rewriteFromStart` 与 `runRestoreSteps`。真机验收（强制取消 2 秒内停止、目标目录不变、深色模式切换不中断）未做，步骤见决策「实施与验收」。

### AS-08 应用的包名以包目录名为准

状态：已实现。

- AS-08.1 加载分组时，清单（`meta-info.json`）里的包名为空或与包目录名不同的存档被跳过并记告警，不进入存档列表，也不改写该应用显示的包名。应用的包名始终取包目录名；已安装应用的版本等信息取系统，未安装时取最新存档。
- AS-08.2 单次、批量、时间线、实例和高级恢复，都在用户校验之后、改写任何目标之前要求清单包名与恢复目标包名都等于包目录名，否则拒绝并提示；恢复数据时，数据目录的属主 uid 按目标包查。

来源：[项目审查 r05-1](../../dev/reviews/2026-11-06-project/r05-config-group.md)。验收由 `ArchivedAppLoadTest`、`SnapGroupLoadTest`（AS-08.1）和 `RestorePreflightTest`（AS-08.2）覆盖；`ArchiveRestorer` 两个入口的接入点和 `DataRestorer` 按目标包查 uid 只经代码阅读，真机验收未做。

### AS-09 分组目录读不到时不丢成员，迁移不完整时不删源

状态：已实现。

- AS-09.1 刷新分组集、新建分组集或改分组集路径时，集目录不存在、不是目录、读类型抛错或 `listDirOrNull` 返回 null，整次扫描放弃，已登记的成员、它们的 MMKV 和顶层顺序保持不变；只有能读到的空目录才注销成员。
- AS-09.2 新建分组、新建分组集、改分组路径、改分组集路径，以及向分组添加应用时预建包目录，都先确认目录可用：已是目录直接通过；不存在时 `mkdirs` 后复核类型，仍不是目录则返回错误；原本是文件或其他类型时直接返回错误。前四种失败时不写配置、不扫描；添加应用时该包记为添加失败并跳过，不写图标。
- AS-09.3 跨独占分组迁移应用时，目标包目录只有含已提交快照（不以 `.` 开头、内有 `meta-info.json` 的子目录）或已提交实例（`instances/{id}/meta-info.json`）才视为已经迁移完成；只有 `apks/`、空 `instances/` 或只有待提交清单都不算。
- AS-09.4 迁移时源或目标遇到特殊文件、读不出类型或任一层列目录失败，判为不可比较：不复制、不删源，返回错误。复制后目标缺少源里的任何文件或目录（含深层空目录）时也不删源。

来源：[项目审查 r06-2、r06-3、r06-4](../../dev/reviews/2026-11-06-project/r06-repository-state.md)。验收由 `GroupSetDiscoveryTest`（AS-09.1）、`PrepareRegistrationDirectoryTest`（AS-09.2）和 `PackageDirTransferTest`（AS-09.3、AS-09.4）覆盖；`AppDataRepository` 里四个登记入口、`addAppsToGroup` 和 `moveAppBetweenGroupsLocked` 的接入没有单测接缝（[r04-8](../../dev/reviews/2026-11-06-architecture/r04-app-state.md)），只经代码阅读。

### AS-10 某个用户的已安装列表取不到时不显示为空

状态：已实现。

- AS-10.1 Root 服务未连接，或查询某个用户的已安装应用得不到回复时，这次查询抛错，不返回空列表。
- AS-10.2 任一用户的已安装列表获取失败，这一轮目录扫描不发布结果：应用页保留上一次的列表，目录不标记为已加载；页面可见时按 `AppsCatalogUi.MAX_VISIBLE_ATTEMPTS` 退避重试。

来源：[项目审查 r02-2](../../dev/reviews/2026-11-06-project/r02-provider.md)。验收由 `InstalledPackagesForUserTest`（AS-10.1）和 `InstalledCatalogScanTest`（AS-10.2）覆盖；重试节奏和进度条只经代码阅读，Root 服务被杀后应用页显示进度并重试未经真机验证。

### AS-11 外部调用方只能绑定和解绑属于自己的实例

状态：已实现。

- AS-11.1 `bindInstance` 的 `externalId` 去掉首尾空白后为空时返回 `FAILED`，不写入。
- AS-11.2 已绑定给其他 `externalId` 的实例，绑定按 `INSTANCE_NOT_FOUND` 处理；`unbindInstance` 只清除与请求里 `externalId` 相同的绑定，对未绑定实例、空 `externalId` 或别人的绑定都返回 `INSTANCE_NOT_FOUND`。
- AS-11.3 绑定和解绑在同一应用的包级锁内重读实例、判断归属，并只改 `externalId` 与更新时间；应用内「编辑资料」只改名称、账号和备注，保留锁内读到的 `externalId`。（人工验证）
  验收核对：AS-11.3，agent:spec-writer，2026-11-07。

来源：[项目审查 r04-3](../../dev/reviews/2026-11-06-project/r04-instance-external.md)。行为细节见 [固定实例](../systems/snapshot/INSTANCE.md)。`ExternalAccessTest` 覆盖 AS-11.1、AS-11.2 的归属判断；AS-11.3 的核对是代码阅读（`InstanceStore.bind`、`unbind`、`edit` 都在取 `PackageOpGuard` 的 `guarded` 内读写），两个调用方并发绑定同一实例只有一方成功，未经真机验证。

### AS-12 时间线批量导出可重复，批处理被拒时保留多选

状态：已实现。

- AS-12.1 时间线批量导出到已有内容的目录时覆盖已有目标（目录合并、文件替换，不跟随符号链接），同一目录再次导出或重试半成品都能成功。
- AS-12.2 时间线批量恢复、删除、导出只在拿到全局批处理锁之后清空多选；拿不到锁时提示占用，多选保持不变。（人工验证）
  验收核对：AS-12.2，agent:spec-writer，2026-11-07。

来源：[项目审查 r07-3](../../dev/reviews/2026-11-06-project/r07-timeline-apps-settings.md)。`TimelineBatchHelpersTest` 覆盖 AS-12.1；AS-12.2 的核对是代码阅读（`TimelineBatchOperator` 三个入口在 `tryBeginBatchOperation()` 成功后才调 `onStarted`，`TimelineFragment` 只在 `onStarted` 里 `clearSelection()`），未经真机验证。

### AS-13 Root 服务只为本应用执行受限的 tar

状态：已实现。

- AS-13.1 `callTarCli` 和恢复解包交给 tar 的 argv 只接受两种形状：打包 `tar -cpf - …`，解包 `tar -xpf - -C <绝对路径>`。归档只能是 `-`，`-C`、`-X` 的值必须是绝对路径，`--` 之前不收裸操作数；能执行外部程序或从文件读参数的选项（`-I`、`--use-compress-program`、`--to-command`、`--checkpoint-action`、`-T` 等）和长选项缩写一律拒绝。被拒时不启动 tar，`callTarCli` 返回 -2。
- AS-13.2 `callTarCli` 的 stdout、stderr、stdin 路径必须是绝对路径，规范化后严格位于 Root 进程上下文的缓存目录之内，路径本身不是符号链接；stdout、stderr 只能是 FIFO 或尚不存在，stdin 只能是 FIFO 或普通文件。
- AS-13.3 主 Root 服务的 AIDL 调用只接受本应用 uid，其他 uid 得到 `SecurityException`。
- AS-13.4 Root 侧方法失败时抛 Binder 能传给调用方的异常（`IllegalStateException`、`IllegalArgumentException`、`SecurityException` 等），不抛 `RemoteException`，调用方不会把失败读成 0、false、null 或空列表。

来源：[r02-3、r02-1](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)。规则全文见 [Root 服务架构](../architecture/root-service.md) 的「安全隔离」，tar 的两条启动路径见 [压缩管线](../architecture/compression-pipeline.md)。验收由 `TarArgvValidatorTest`（AS-13.1）、`TarIoPathsTest`（AS-13.2）、`RootCallersTest`（AS-13.3）和 `RootServiceExceptionsTest`（AS-13.4，源码扫描）覆盖。已知残余：路径校验与 `ProcessBuilder` 按路径打开之间有竞态窗口；libsu 若退回用户 0 的上下文，次用户下的调用会被 AS-13.3 全部拒绝；压缩、恢复各跑一次确认不误拒，未经真机验证。

### AS-14 已发布的快照报告为成功

状态：已实现。

- AS-14.1 快照目录和清单改名完成后不再检查取消。快照后卸载应用失败或抛错只作为告警（「快照已保存，但：未能卸载应用」），照常重载存档、执行保留策略并报告成功；分组批量存档把它计入成功。

来源：[项目审查 r08-5](../../dev/reviews/2026-11-06-project/r08-launch-batch.md)。验收由 `SnapshotCommitTest` 覆盖卸载的四种结果；发布后不再读取取消标志只经代码阅读。批量存档的结果页不单列「已保存但未卸载」的应用。

### AS-15 保留策略按版本分组

状态：已实现。

- AS-15.1 「最大保留版本数」M 按 `versionCode` 分组，保留最新的 M 个版本（组的先后按组内最新快照时间），其余版本的未锁定快照全部删除；同一版本的多份快照不被它截断。
- AS-15.2 同版本保留数和过期删除只在保留下来的版本组内执行；已锁定和没有包信息的快照不删，也不占版本数和每版本配额。

来源：[项目审查 r03-5](../../dev/reviews/2026-11-06-project/r03-archive-core.md)。验收由 `RetentionPolicyExecutorTest` 覆盖。行为变化：「最大保留版本数」以前是「最多保留 M 份未锁定快照」。

### AS-16 快照元数据只经 `IFileSystem` 读写

状态：已实现。

- AS-16.1 制作快照、恢复预检和实例备份读写清单、`permissions.json` 和数据项描述文件时只经 `IFileSystem`，不经 `java.io.File`；分组目录只有 Root 能访问时这几条路径照常工作。`permissions.json` 写入失败使快照失败。

来源：[项目审查 r03-1](../../dev/reviews/2026-11-06-project/r03-archive-core.md)。验收由 `MetadataWriteTest` 覆盖（路径只存在于假文件系统里）。不在本条范围：存档列表加载时 `ArchivedApp` 读数据项描述和额外项目仍走 `java.io.File`，应用进程读不到分组目录时列表里的描述为空，由 `group` 模块后续改。

### AS-17 恢复时的属组与 SELinux 标签在覆盖前取得

状态：已实现。

- AS-17.1 恢复数据目录前、解压替换之前取属组和 SELinux 标签：外部 `data`、`obb`、`media` 的目标已存在时取目标自己的，不存在时取父目录 `/data/media/{u}/Android/{data,obb,media}` 的；内部 `user`、`user_de` 的属组用应用 uid，目标不存在时不拿父目录的系统标签重标。
- AS-17.2 读不到属组时在解压之前报失败，不先覆盖数据再报错。（人工验证）
  验收核对：AS-17.2，agent:spec-writer，2026-11-07。

来源：[项目审查 r03-3](../../dev/reviews/2026-11-06-project/r03-archive-core.md)。`RestoreOwnershipTest` 覆盖 AS-17.1；AS-17.2 的核对是代码阅读（`DataRestorer.restoreData` 在 `resolveRestoreOwnership` 之后、解压之前判断 `gid < 0` 并返回失败）。应用安装后从未启动、外部目录还不存在时，取父目录的标签是否与系统新建的一致（尤其 MLS 类别），未经真机验证。

### AS-18 分组配置的读写不互相覆盖

状态：已实现。

- AS-18.1 分组 JSON 配置里显式为 null 的字段和缺省字段一样读回默认值；快照项回到全部类型，不当成空集。
- AS-18.2 分组配置弹窗保存只写 `items.json`、`excludes.json`、`action.json`；锁定和解锁只写 `group.json`；读配置失败的实例拒绝写。
- AS-18.3 重读分组集时颜色以 `groupset.json` 为准：文件里的颜色能解析就采用，缺省、空白或非法时回到默认色；文件不存在时保留本机颜色。
- AS-18.4 分组和分组集的 ID 不能为空白或含逗号：构造和写进分组登记表时拒绝，解析顶层顺序时非法项返回空而不抛错。

来源：[项目审查 r05-2、r05-5](../../dev/reviews/2026-11-06-project/r05-config-group.md)。布局与写入分工见 [存储策略](../architecture/cross-cutting/storage.md)。验收由 `GroupConfigTest`（AS-18.1、AS-18.2）、`GroupSetConfigTest`（AS-18.3）和 `ArchiveRootTest`（AS-18.4）覆盖。排序类型菜单只写 `group.json` 只经代码阅读；`AppDataRepository.updateGroupPath`、`setMembershipMode` 和 `GroupsAdapter` 自定义排序仍从各自持有的实例写，旧实例锁定仍可能用旧名称或用户覆盖 `group.json`。

### AS-19 多用户分组以分组的 userId 为准

状态：已实现。

- AS-19.1 新建或编辑分组时，用户下拉框选中目标用户（编辑时为分组当前用户，选了已有分组目录时为其 `group.json` 里的用户），不论用户列表和目录导入谁先返回；保存时用户列表还不可用，就保存这个目标用户。
- AS-19.2 向分组添加应用和加载分组时补存缺失图标，都按分组的 userId 取图标。（人工验证）
  验收核对：AS-19.2，agent:spec-writer，2026-11-07。

来源：[项目审查 r05-3](../../dev/reviews/2026-11-06-project/r05-config-group.md)、[r06-2](../../dev/reviews/2026-11-06-project/r06-repository-state.md)。`PendingUserSelectionTest` 覆盖 AS-19.1；AS-19.2 的核对是代码阅读（`AppDataRepository.addAppsToGroup` 传 `group.userId`，`SnapGroup.loadApps` 传分组的 `userId`）。多用户设备上未经真机验证。

### AS-20 外部切换实例的确认状态如实推进

状态：已实现。

- AS-20.1 确认通知不可用（应用通知或确认渠道关闭）且本应用不可见时，`switchInstance` 立即返回 `error` / `FAILED`；后台启动确认页不算可达入口。
- AS-20.2 待确认项超过 10 分钟没人确认，调用方下一次 `getOperation` 得到 `CANCELLED`，不必等别的请求触发过期；一个调用方的轮询不让另一个调用方的待确认项过期。
- AS-20.3 用户确认后到恢复结束前，`getOperation` 返回 `RUNNING`，不因确认有效期被取消。
- AS-20.4 确认页在恢复期间因配置变更重建时继续显示同一份进度，恢复结束后自动关闭，不遗留对话框窗口。（人工验证）
  验收核对：AS-20.4，agent:spec-writer，2026-11-07。

来源：[项目审查 r04-2、r04-6](../../dev/reviews/2026-11-06-project/r04-instance-external.md)。行为细节见 [固定实例](../systems/snapshot/INSTANCE.md)。`ExternalAccessTest` 覆盖 AS-20.1 至 AS-20.3；AS-20.4 的核对是代码阅读（`InstanceConfirmActivity.onCreate` 先查 `InstanceConfirmations.restoring(id)`，在进行就禁用按钮并重新挂上进度，结束回调里 `finish()`；`onDestroy` 先 `detach` 再关闭进度框）。Android 13 以上拒绝通知权限、恢复期间切换深色模式，未经真机验证。

### AS-21 本机 MCP 的开关状态反映实际监听

状态：已实现。

- AS-21.1 MCP 的状态分为关闭、总开关关闭、正在监听和失败；应当监听却启动失败时状态为失败并带原因，不报告为已开启。
- AS-21.2 `app` 声明 `INTERNET`，MCP 只绑 `127.0.0.1`；设置页在 MCP 开关下方显示状态，失败时用错误色写出原因。（人工验证）
  验收核对：AS-21.2，agent:spec-writer，2026-11-07。

来源：[r06-2](../../dev/reviews/2026-11-06-architecture/r06-docs-drift.md)。行为细节见 [固定实例](../systems/snapshot/INSTANCE.md) 的 MCP 小节。`ExternalAccessTest` 的 `mcp_status_reports_listen_failure` 覆盖 AS-21.1；AS-21.2 的核对是代码阅读（`AndroidManifest.xml` 声明 `INTERNET`，`McpInstanceServer` 以 `127.0.0.1` 建 `ServerSocket`，`ExternalAccessFragment.renderMcpStatus` 按状态写文案和颜色）。真机上 MCP 能否监听并用带令牌的请求拿到工具列表，未验证。

### AS-22 配置弹窗不点保存就不生效

状态：已实现。

- AS-22.1 分组和应用的配置弹窗里，快照项 Chip、快照后动作复选框和压缩级别滑块的改动只留在界面上，点保存时才写回配置对象并落盘；不保存就关闭，内存和磁盘里的配置都保持打开前的值。

来源：[项目审查 r08-3](../../dev/reviews/2026-11-06-project/r08-launch-batch.md)。设计见 [配置系统](../systems/config/INDEX.md)。验收由 `LaunchUiSourceGuardTest`（源码扫描：两个管理器在保存方法之外不给配置对象赋值）覆盖；改控件后关闭再重开、之后触发一次 `group.config.save()` 不带出未保存的改动，未经真机验证。

### AS-23 被忽略的应用在应用页和选应用页都不显示

状态：已实现。

- AS-23.1 被忽略的应用不出现在应用页和向分组添加应用的选择页；忽略列表读不到时这两处照常显示全部应用；挑选要忽略的应用的页面在忽略列表读不到时不给候选。
- AS-23.2 在设置里改了忽略列表，回到应用页或选择页即生效；忽略页在应用目录加载完成之前显示进度，不显示为「暂无忽略的应用」。（人工验证）
  验收核对：AS-23.2，agent:spec-writer，2026-11-07。

来源：[项目审查 r07-1](../../dev/reviews/2026-11-06-project/r07-timeline-apps-settings.md)。验收由 `AppsListFilterTest`、`IgnoreAppsConfigKeySetTest` 覆盖 AS-23.1；AS-23.2 的核对是代码阅读（`AppsListComponent.onResume` 在忽略列表快照变化时重绑，应用页和选择页的 `onResume` 都调用它；`IgnoreAppsFragment` 按 `AppsCatalogUi.shouldShowLoading` 显示进度，目录未加载且不在加载时调 `loadApps()`）。向分组添加应用的选择页也隐藏被忽略的应用，是按设置页文案「被忽略的应用不会显示在应用列表中」做的产品判断，尚待用户确认。

### AS-24 时间线的时间范围以最后一次选择为准

状态：已实现。

- AS-24.1 连续切换时间范围时，列表只显示最后一次选择的查询结果；较早的查询晚算完也不覆盖。
- AS-24.2 已选中的「自定义」可以再次点击，重开日期选择器修改区间；取消选择器时，Chip 和区间都保持打开前的样子。（人工验证）
  验收核对：AS-24.2，agent:spec-writer，2026-11-07。

来源：[项目审查 r07-4](../../dev/reviews/2026-11-06-project/r07-timeline-apps-settings.md)。`LatestQueryRunnerTest` 覆盖 AS-24.1；AS-24.2 的核对是代码阅读（`TimelineFragment` 给 `chipCustom` 单独挂点击监听打开选择器，选中变化监听对 `chip_custom` 直接返回；选择器的取消和否定按钮都走 `revertToPreviousChip`，经 `checkTimeChip` 回到原 Chip，不触发选中监听重置区间）。快速切换 Chip、已选自定义再点、取消选择器，未经真机验证。
