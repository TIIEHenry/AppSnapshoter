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
- AS-02.4 恢复带摘要的快照需要安装 APK、而同版本的 `{size}-{摘要}` 描述文件读不到时，退回同版本目录下的旧名 `{size}`（版本号和大小都与清单相同）：描述文件和载荷照常校验；解压后按已安装时的顺序（主 APK，再按分包名）算出内容摘要，与清单记录的摘要相同才安装，不同或算不出就失败、不安装，提示「旧安装包与快照记录的内容不一致」。两种名字都在时只用 `{size}-{摘要}`。新快照提交前的校验不走这条退路；快照时是否自动补存 APK 不在本条范围。

来源：[r05-3](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-2、r10-3、r10-4](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)、[项目审查 r06-3](../../dev/reviews/2026-11-06-project/r06-repository-state.md)、[项目审查 r03-6](../../dev/reviews/2026-11-06-project/r03-archive-core.md)。验收由 `SharedApksTest`（AS-02.1、AS-02.2，以及 AS-02.4 的待校验摘要与解压后摘要顺序）、`RestorePreflightTest`（AS-02.4 的退路与优先级）、`ApkVersionDirRemovableTest`（AS-02.2，删掉 APK 后版本目录何时一起删）和 `SharedApkStagingTest`（AS-02.3）覆盖；实例备份在 APK 已移入、实例发布失败时还不回收，这一小段窗口留下的 APK 等下次删除同版本快照时回收。AS-02.4 里 `ApkInstaller` 在 `pm install` 之前调 `SharedApks.digestToVerifyBeforeInstall` / `extractedDigest` 只经代码阅读；旧名 `{size}` 的回收仍只看无摘要清单（AS-02.2），旧快照都删掉后这条退路随之失效；卸载后用仅数据的新快照恢复、装上旧包，未经真机验证。

### AS-03 权限与 SSAID 的读写失败进入结果

状态：已实现。

- AS-03.1 备份时 SSAID 或权限读取失败，写进清单，不当成「没有」，并在备份结果里告诉用户：单应用快照在成功提示里列出告警；实例备份的返回文案逐行追加告警；分组批量存档不逐项弹提示，完成时进度框写明有告警的应用数，成功列表在对应条目下列出告警。
- AS-03.2 清单写明已保存权限时，`permissions.json` 缺失或损坏使恢复预检失败；没有这项记录的旧快照，缺文件或损坏都告警并跳过权限。
- AS-03.3 数据项全部恢复后先写恢复记录，再写回权限和 SSAID。SSAID 写回失败不阻止恢复记录，结果以告警提示用户；权限写回失败使恢复报失败，但恢复记录已写。SSAID 写回只有写进 `settings_ssaid.xml` 落盘后才算成功，落盘失败按写回失败处理。
- AS-03.4 高级恢复只在所选项覆盖快照的全部数据项和额外项目时写恢复记录。是否勾选 APK、已安装 APK 是否与快照一致，都不参与这个判断。只取了部分数据项或额外项目时不写，应用不因局部提取退出「自上次恢复以来」的范围。
- AS-03.5 `settings_ssaid.xml` 不存在或为空时按新编码初始化，写出的 `<settings version>` 不低于 121；值为空的 `tag` 不写成 `"null"`。
- AS-03.6 外部调用方创建或更新实例成功时，结果和 `getOperation` 的终态带 `warnings` 字符串数组，取值 `SSAID_READ_FAILED`、`PERMISSIONS_READ_FAILED`；没有告警时不出现这个字段，旧调用方不受影响。
- AS-03.7 SSAID 写回后，`settings_ssaid.xml` 的属主、属组、权限位和 SELinux 标签与写回前相同：先在同一目录建临时文件，设好这些属性再写入内容，然后原子改名替换。文件原先不存在，或属主是 root（system_server 只以 system 身份建这个文件，root 属主只可能是本应用早先的写回留下的）时，用 system:system（1000:1000）、0600；读不到标签时用父目录的标签。写回失败时不留临时文件，原文件不变。
- AS-03.8 SSAID 写回只改目标那一条 `<setting>`：值和默认值换成新值、包名换成目标包、`id` 取文件里最大值加一；没有这一条时追加在 `<settings>` 末尾。文件格式（ABX 或文本）、`<settings version>`、其他元素和其他条目的全部属性保持原样；值按原版本编码，版本低于 121 时空 `tag` 照旧写成 `"null"`，和 system_server 自己写出的一样。文件不是完整的 `<settings>` 文档（缺整数 `version`、元素没有闭合）时不写。
- AS-03.9 权限写回时，单条 `setOpsMode`、授予或撤销失败记入失败名单后继续其余权限；同一条在模式失败后仍尝试授予或撤销。`resetAppOps` 失败，或 uid、用户句柄取不到时，在写任何一条之前失败。权限、SSAID 和 `fixed_permissions.json` 都尝试之后，失败名单非空才使这次恢复报失败。

来源：[r05-4](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-1、r10-6](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)、[项目审查 r02-1](../../dev/reviews/2026-11-06-project/r02-provider.md)、[项目审查 r03-4](../../dev/reviews/2026-11-06-project/r03-archive-core.md)、[项目审查 r01-1](../../dev/reviews/2026-11-06-project/r01-contracts-native.md)、[r11-2](../../dev/reviews/2026-11-06-architecture/r11-fix-integration.md)。验收由 `SnapshotSideStateTest`、`RestorePreflightTest`、`PermissionRestoreTest`、`RestoreCompletionOrderTest`、`SsaidStoreTest`、`SsaidXmlTest`（AS-03.5、AS-03.8，文本与 ABX 两种格式的样例，含 `version="-1"` 和 `tag="null"`）、`SsaidFileOwnershipTest`（AS-03.7，属性推导、临时文件先设属性再替换、失败不留临时文件）、`ExternalAccessTest.backup_warnings_reach_the_finished_operation`（AS-03.6）覆盖；AS-03.1 的三处界面提示只经代码阅读，未在真机上制造读取失败验证；SSAID 写入后 system_server 内存里的表会不会在它下次写盘时盖掉这次写入，未经真机验证。恢复后 `settings_ssaid.xml` 立即落盘，2026-11-07 真机确认（agent:device-verifier）；同一轮发现写出的文件属主变成 `root:root`、权限 `0644`、版本从 -1 变成 121、`tag="null"` 被去掉，见[真机验收第二轮](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)，由 AS-03.7、AS-03.8 修正。`SystemSsaidFile` 里 `Os.stat`、`fchown`、`fchmod`、`setxattr` 的调用和 ABX 文件在真机上的往返只经代码阅读，未经真机验证。

### AS-04 不提交空的数据归档

状态：已实现。

- AS-04.1 压缩时 FIFO 读端只在 tar 退出后读到结束，不因读端先于 tar 打开写端而得到空输出。
- AS-04.2 tar 输出少于 1024 字节时，这一项压缩失败，不进入完成状态。

来源：[r03-1](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md)、[r07-1](../../dev/reviews/2026-11-06-architecture/r07-fix-fifo.md)。`TarFifoTransferTest` 用真实 FIFO 覆盖 `relayTarFifo` 的编排和 1024 字节下限；`openHeldFifo` 打开的占位写端、读端关闭能唤醒阻塞读（取消路径）依赖 Android 的 `Os` / `ParcelFileDescriptor`，由 `provider/src/androidTest` 的仪器化测试或真机验收，落地前只经代码阅读。

### AS-05 同一应用的改写操作互斥，批处理锁必然释放

状态：已实现。

- AS-05.1 单次恢复、锁定切换、重命名与同一存档目录的快照、删除互斥；读写应用数据的操作（单次恢复、快照、实例备份与恢复）还与同一应用（同一用户下的同一包名）在任何分组里的这类操作互斥。包级锁经 `PackageOpGuard` 同时以存档目录和 `userId:packageName` 登记，只改存档目录的操作（删除、锁定、重命名、移动）只取目录键。单次操作进行中不能开始全局批处理。取不到锁时提示用户，提示区分「批处理进行中」和「单应用操作占用」，删除类操作被占用时不报删除失败。卸载、加入分组和在分组间移动被占用时，仓库的 `Busy` 结果带上占用原因，界面按原因提示；卸载挡的是任意目录的占用，非批处理时提示「有备份、恢复或存档操作正在进行」，不说成是这个应用。
- AS-05.2 批处理的协程被取消、抛错、正常结束，或作用域在协程开始前已取消时，全局批处理锁和逐项取的包级锁都会释放。
- AS-05.3 快照和实例备份先解除对应用的挂起，再释放包级锁；解除挂起抛错时锁照样释放。挂起、解除挂起和包级锁都用应用自己的 `userId`。
- AS-05.4 带文件删除分组或分组集之前占住该目录的子树，与包级锁、全局批处理和其他子树互斥。比较前缀时带目录分隔符，`/a/b` 不挡住 `/a/bc`。取不到锁则不删、不改登记，结果为忙。只移除登记不占子树。锁在 `finally` 释放，删除抛错也释放。

来源：[r05-1](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r04-1](../../dev/reviews/2026-11-06-architecture/r04-app-state.md)、[r09](../../dev/reviews/2026-11-06-architecture/r09-fix-locks.md)、[r11-1](../../dev/reviews/2026-11-06-architecture/r11-fix-integration.md)、[项目审查 r06-5](../../dev/reviews/2026-11-06-project/r06-repository-state.md)。`PackageStatusAndRenameTest` 覆盖 AS-05.3 的解冻与放锁顺序；`PackageOpGuardLockTest`、`GlobalBatchReleaseTest`、`SingleRestoreGuardTest`、`ArchiveMutationUiTest`、`AddAppsResultUiTest` 覆盖锁的取放、占用原因、单次恢复的占用分支、删除被占用时的提示和批处理启动；`BatchArchiveSequenceTest` 经 `archiveSequentially` 与 `launchWithFinish` 覆盖分组批量存档的逐项释放链（作用域已取消、执行中取消、停止请求、跳过被占用项、重复 `onFinish`）；`SnapshotViewModel.endBatchOperation()` 的线程分支只经代码阅读和真机。

### AS-06 额外项目的路径只能落在允许域内

状态：已实现。

- AS-06.1 额外项目的恢复目标必须位于当前用户的共享存储（排除根、`Android` 四个容器目录本身，以及其他包的 `Android/data`、`Android/obb`）或本应用的 `/data/user/{u}/{pkg}`、`/data/user_de/{u}/{pkg}` 之内，且不是当前存档目录的祖先；越界时预检失败，不改写任何目标。
- AS-06.2 制作快照时，配置里越界的额外项目路径使该应用的快照在压缩前失败，提示写出项目名和路径。
- AS-06.3 编辑额外项目时越界路径不能保存，输入框显示原因。
- AS-06.4 恢复进度里额外项目一行显示目标路径。（人工验证）
  验收核对：AS-06.4，agent:extra-target-fixer，2026-11-07。
- AS-06.5 额外项目的文件选择器只提供允许域内的浏览根（当前用户共享存储、本应用的 `user` 与 `user_de`），返回上级不越过所选根。
- AS-06.6 Root 进程的解压入口不信任 app 侧的判断，自己按允许域对所有用户和包取的并集校验目标目录，原路径和解析符号链接后的路径都要通过；越界时不建目录、不启动 tar。
- AS-06.7 Root 进程的打包入口（`tar -cpf -`）对 tar 要读的每个成员按 AS-06.6 的并集加已安装 APK（`/data/app`、`/mnt/expand/<uuid>/app` 与 `/system`、`/system_ext`、`/product`、`/vendor`、`/odm`、`/oem` 下的 `.apk` 文件）校验：成员按它前面最后一个 `-C` 拼成绝对路径，原路径和 tar 实际打开的路径（成员 `.` 解析整条路径，具名成员只解析父目录，因为 tar 只把末端符号链接存成链接）都要通过；成员名含 `.`、`..` 分量或以 `/` 结尾、相对成员前没有 `-C` 时拒绝。被拒时不启动 tar，压缩任务以 `ERR_ARGV_REJECTED` 失败。
- AS-06.8 解压后把临时目录或暂存文件换到目标位置（以及把原目标挪到备份位置）的改名经 Root 侧 `moveExtracted`，源和目标都要落在 AS-06.6 的并集内，原路径和解析父目录符号链接后的路径都要通过；越界时不改名，该项恢复失败。

设计见 [额外项目的路径允许域](../decisions/extra-item-restore-target.md)。判断写成同一个纯函数 `ExtraItemTargets`（`provider` 模块，app 与 Root 进程共用），路径里出现 `.` 或 `..` 分量直接拒绝，共享存储按大小写不敏感比较。验收：`ExtraItemTargetsTest`（AS-06.1 至 AS-06.3 的判断本身，含 `..`、别名 `/sdcard`、`/storage/self/primary`、`/data/media/{u}`、`/data/data`、大小写变体、其他用户、其他包、存档目录祖先）、`RestorePreflightTest`（AS-06.1，越界时 `verifyFile` 未被调用）、`ExtraItemSnapshotGateTest`（AS-06.2）、`FilePickerPathsTest`（AS-06.3、AS-06.5）、`RootExtractTargetsTest` 与 `TarArgvValidatorTest`（AS-06.6，含指向域外的符号链接）、`RootArchiveSourcesTest`（AS-06.7，现网全部打包形状、域外源、`..` 成员、绝对成员、符号链接绕过，并用本机 GNU tar 确认具名符号链接成员只存链接）、`RootExtractTargetsTest`（AS-06.8，解压器与额外项目恢复用到的改名路径、父目录符号链接绕过）。AS-06.4 只经代码阅读（`ArchiveRestorer.restoreItems` 的进度标签用 `archive_restore_extra_progress`）。篡改 meta 的恢复失败、配置页输入 `/data/system` 不能保存、Root 侧 `canonicalPath` 不误拒共享存储上的正常额外项目恢复，2026-11-07 真机确认（agent:device-verifier，仅一台设备）；未经真机验证：AS-06.7、AS-06.8 在真机上不误拒正常的存档（含系统应用 APK、二级用户、外置存储上的 APK）和恢复。

### AS-07 取消正在进行的恢复只有三种结束状态

状态：已实现。

- AS-07.1 改写起点（预检通过、强停之前）之前的任何取消使恢复中止，目标应用的 APK、数据、权限和 SSAID 不变，结果为「已取消，未改动」。
- AS-07.2 改写起点之后，协程取消不中断恢复，当前应用做完；普通取消只阻止下一个应用开始。
- AS-07.3 强制取消立即中断当前数据项。取消到达时若该项还没通过提交判断，目标目录保持原样；剩余项、权限、SSAID 不恢复，不写恢复记录；结果列出已替换与未替换的项，批处理把它计入失败名单。该项已经替换成功之后到达的取消不改完成：目标是新内容，调用方照常修属主和 SELinux；发布后的尺寸统计失败只记日志，报告的大小为 -1。全部数据项都已替换、没有可中断的项时，按完成处理：照常恢复权限与 SSAID 并写恢复记录，避免留下数据完整、权限缺失且落回「自上次恢复以来」范围的应用。
- AS-07.4 单次恢复、分组批量、时间线批量、实例恢复、外部切换实例的取消语义相同，都由 `ArchiveRestorer` 实现。
- AS-07.5 预检的载荷 md5 校验响应 AS-07.1 的取消（会话的普通或强制取消、协程取消）：两次 md5 之间不再开始下一次，正在算的 md5 在下一个 1 MiB 块之前停下；结果同 AS-07.1，为「已取消，未改动」，不报校验失败。

设计见 [取消正在进行的恢复](../decisions/restore-cancellation.md)。验收测试：`RestoreCancellationTest`（AS-07.1、AS-07.2、AS-07.3）、`TaskSessionTest`（AS-07.3）、`GroupRestoreLoopTest`（AS-07.2、AS-07.3，分组批量与时间线批量共用的循环）、`PreflightCancellationTest` 与 `FileMd5Test`（AS-07.5）。AS-07.4 由结构保证：五个入口都经 `ArchiveRestorer` 的 `rewriteFromStart` 与 `runRestoreSteps`。AS-07.5 里 `prepareRestore` 把会话与协程状态接到预检、把 `PreflightCancelledException` 换成 `RestoreCancelledException` 只经代码阅读。2026-11-07 真机确认（agent:device-verifier）：改写阶段强制取消立即停止，被中断项和未开始项的目标目录不变，结果列出已替换与未替换的项，之后再次恢复成功；预检阶段的取消要等正在进行的 md5 校验做完，约 2.9 秒才停（之后由 AS-07.5 修正，未经真机复验）；恢复中切深色模式两次里有一次应用崩溃、恢复中断，详见[真机验收第二轮](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)。

### AS-08 应用的包名以包目录名为准

状态：已实现。

- AS-08.1 加载分组时，清单（`meta-info.json`）里的包名为空或与包目录名不同的存档被跳过并记告警，不进入存档列表，也不改写该应用显示的包名。应用的包名始终取包目录名；已安装应用的版本等信息取系统，未安装时取最新存档。
- AS-08.2 单次、批量、时间线、实例和高级恢复，都在用户校验之后、改写任何目标之前要求清单包名与恢复目标包名都等于包目录名，否则拒绝并提示；恢复数据时，数据目录的属主 uid 按目标包查。

来源：[项目审查 r05-1](../../dev/reviews/2026-11-06-project/r05-config-group.md)。验收由 `ArchivedAppLoadTest`、`SnapGroupLoadTest`（AS-08.1）和 `RestorePreflightTest`（AS-08.2）覆盖；`ArchiveRestorer` 两个入口的接入点和 `DataRestorer` 按目标包查 uid 只经代码阅读。AS-08.1 2026-11-07 真机确认（agent:device-verifier）；被跳过的存档在界面上选不到，AS-08.2 无法从界面触发。

### AS-09 分组目录读不到时不丢成员，迁移不完整时不删源

状态：已实现。

- AS-09.1 刷新分组集、新建分组集或改分组集路径时，集目录不存在、不是目录、读类型抛错或 `listDirOrNull` 返回 null，整次扫描放弃，已登记的成员、它们的 MMKV 和顶层顺序保持不变；只有能读到的空目录才注销成员。
- AS-09.2 新建分组、新建分组集、改分组路径、改分组集路径，以及向分组添加应用时预建包目录，都先确认目录可用：已是目录直接通过；不存在时 `mkdirs` 后复核类型，仍不是目录则返回错误；原本是文件或其他类型时直接返回错误。前四种失败时不写配置、不扫描；添加应用时该包记为添加失败并跳过，不写图标。
- AS-09.3 跨独占分组迁移应用时，目标包目录只有含已提交快照（不以 `.` 开头、内有 `meta-info.json` 的子目录）或已提交实例（`instances/{id}/meta-info.json`）才视为已经迁移完成；只有 `apks/`、空 `instances/` 或只有待提交清单都不算。
- AS-09.4 迁移时源或目标遇到特殊文件、读不出类型或任一层列目录失败，判为不可比较：不复制、不删源，返回错误。复制后目标缺少源里的任何文件或目录（含深层空目录）时也不删源。
- AS-09.5 分组目录或包目录 `listDirOrNull` 返回 null，或刚列出的子项类型是 `TYPE_OTHER`、`TYPE_NONE` 时，不替换已发布的成员或存档，并把这次扫描记为失败。空目录仍发布空表并记为成功。同用户下任一独占分组尚未扫成功时，独占归属是未知。未知时拒绝加入、切换独占、在分组间移动，以及为独占分组新建包目录。只有最近一次扫描成功的空分组才能升级为分组集。

来源：[项目审查 r06-2、r06-3、r06-4](../../dev/reviews/2026-11-06-project/r06-repository-state.md)。验收由 `GroupSetDiscoveryTest`（AS-09.1）、`PrepareRegistrationDirectoryTest`（AS-09.2）和 `PackageDirTransferTest`（AS-09.3、AS-09.4）覆盖；`AppDataRepository` 里四个登记入口、`addAppsToGroup` 和 `moveAppBetweenGroupsLocked` 的接入没有单测接缝（[r04-8](../../dev/reviews/2026-11-06-architecture/r04-app-state.md)），只经代码阅读。

### AS-10 某个用户的已安装列表取不到时不显示为空

状态：已实现。

- AS-10.1 Root 服务未连接，或查询某个用户的已安装应用得不到回复时，这次查询抛错，不返回空列表。
- AS-10.2 任一用户的已安装列表获取失败，这一轮目录扫描不发布结果：应用页保留上一次的列表，目录不标记为已加载；页面可见时按 `AppsCatalogUi.MAX_VISIBLE_ATTEMPTS` 退避重试。
- AS-10.3 忽略应用页与应用页共用这一套可见重试：目录未加载且空闲时才发起下一次，等待和停止不增加次数，已经加载优先于正在加载。加载成功或页面再次可见时清零次数。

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
- AS-12.3 导出目录里每个应用是 `{目标}/{分组 id}/{userId}/{包名}/`，和分组里的包目录同构：快照目录之外，还复制所选快照的清单引用的共享 APK，放在其下 `apks/{versionCode}/`，每个清单取 `{size}-{摘要}` 的描述文件和载荷，只有旧名 `{size}` 时取旧名（AS-02.4 的退路）。重复导出时 APK 同样覆盖。源目录里没有对应 APK 时照常导出。
- AS-12.4 点导出时把待导出条目和当时的有效区间放进时间线的 `TimelineViewModel`。选择目录回来后取出一次；没有待导出条目就不导出、提示重新选择，多选保持不变。空条目在取得全局批处理锁之前返回。

来源：[项目审查 r07-3](../../dev/reviews/2026-11-06-project/r07-timeline-apps-settings.md)、[真机验收第二轮缺陷 7](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)（AS-12.3）。`TimelineBatchHelpersTest` 覆盖 AS-12.1，`TimelineExportApksTest` 覆盖 AS-12.3（选哪些文件、去重、旧名退路、导出后 `SharedApks.dir` 能找到、重复导出覆盖）；AS-12.2 的核对是代码阅读（`TimelineBatchOperator` 三个入口在 `tryBeginBatchOperation()` 成功后才调 `onStarted`，`TimelineFragment` 只在 `onStarted` 里 `clearSelection()`），未经真机验证。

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
- AS-17.3 额外项目替换成功后，目标落在本应用私有目录（含用户 0 的 `/data/data` 别名）时，把这次新建的最高一层或目标本身的属主改成应用 uid，并设置 SELinux 标签。共享存储上的额外项目只改标签。uid 取不到时在解压之前失败，与数据目录恢复相同。

来源：[项目审查 r03-3](../../dev/reviews/2026-11-06-project/r03-archive-core.md)。`RestoreOwnershipTest` 覆盖 AS-17.1；AS-17.2 的核对是代码阅读（`DataRestorer.restoreData` 在 `resolveRestoreOwnership` 之后、解压之前判断 `gid < 0` 并返回失败）。应用安装后从未启动、外部目录还不存在时，取父目录的标签是否与系统新建的一致（尤其 MLS 类别），未经真机验证。

### AS-18 分组配置的读写不互相覆盖

状态：已实现。

- AS-18.1 分组 JSON 配置里显式为 null 的字段和缺省字段一样读回默认值；快照项回到全部类型，不当成空集。
- AS-18.2 分组配置弹窗保存只写 `items.json`、`excludes.json`、`action.json`；锁定和解锁只写 `group.json`；读配置失败的实例拒绝写。
- AS-18.3 重读分组集时颜色以 `groupset.json` 为准：文件里的颜色能解析就采用，缺省、空白或非法时回到默认色；文件不存在时保留本机颜色。
- AS-18.4 分组和分组集的 ID 不能为空白或含逗号：构造和写进分组登记表时拒绝，解析顶层顺序时非法项返回空而不抛错。
- AS-18.5 分组离开登记表时（仅删除分组、连同分组集移除其下分组、扫描发现目录已不在、空分组升级为分组集），立刻清空该分组的 MMKV（`group:{id}`，里面有 `rootPath`、折叠状态和各应用的恢复记录），并把 id 记入待删除名单。mmap 文件不在当场删掉：别处的 `SnapGroup` 可能还握着这个实例的本地句柄。下次进程启动、创建任何分组对象之前，对仍未重新登记的 id 删除文件；删不掉的留到再下次；同一 id 又登记回来的保留文件。
- AS-18.6 拖拽排序、排序菜单和锁定经 `updateGroupData` 只写 `group.json`。写失败不替换内存：排序提示保存失败并退出排序模式，锁定提示保存失败且不换图标。计算显示顺序不写盘。
- AS-18.7 分组配置弹窗按分组 id 取仓库里当前的 `GroupConfig`，打开和保存前按内容重读。保存改在副本上，经 `saveContents` 落盘。读失败或写盘失败时弹窗不关闭。分组已不在仓库里时提示并关闭。

来源：[项目审查 r05-2、r05-5](../../dev/reviews/2026-11-06-project/r05-config-group.md)、[真机验收第二轮缺陷 9](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)（AS-18.5）。布局与写入分工见 [存储策略](../architecture/cross-cutting/storage.md)。验收由 `GroupConfigTest`（AS-18.1、AS-18.2）、`GroupSetConfigTest`（AS-18.3）、`ArchiveRootTest`（AS-18.4）和 `GroupLocalStorageTest`（AS-18.5）覆盖。排序类型菜单只写 `group.json` 只经代码阅读；`AppDataRepository.updateGroupPath`、`setMembershipMode` 和 `GroupsAdapter` 自定义排序仍从各自持有的实例写，旧实例锁定仍可能用旧名称或用户覆盖 `group.json`。AS-18.5 里四条取消登记的接线只经代码阅读。未经真机验证：仅删除分组后该分组 MMKV 里不再有 `rootPath` 和恢复记录，冷启动后 `files/mmkv` 下对应文件消失。

### AS-19 多用户分组以分组的 userId 为准

状态：已实现。

- AS-19.1 新建或编辑分组时，用户下拉框选中目标用户（编辑时为分组当前用户，选了已有分组目录时为其 `group.json` 里的用户），不论用户列表和目录导入谁先返回；保存时用户列表还不可用，就保存这个目标用户。目标用户不在本机列表里时，下拉框仍选中该用户，并标明本机不存在。
- AS-19.2 向分组添加应用和加载分组时补存缺失图标，都按分组的 userId 取图标。（人工验证）
  验收核对：AS-19.2，agent:spec-writer，2026-11-07。
- AS-19.3 把分组改成独占，或修改路径、用户后会与其他独占分组冲突时，按写入后的成员和用户检查。扫描未知或冲突时不写 `group.json`，也不把新路径写进 MMKV。

来源：[项目审查 r05-3](../../dev/reviews/2026-11-06-project/r05-config-group.md)、[r06-2](../../dev/reviews/2026-11-06-project/r06-repository-state.md)。`PendingUserSelectionTest` 覆盖 AS-19.1；AS-19.2 的核对是代码阅读（`AppDataRepository.addAppsToGroup` 传 `group.userId`，`SnapGroup.loadApps` 传分组的 `userId`）。多用户设备上未经真机验证。

### AS-20 外部切换实例的确认状态如实推进

状态：已实现。

- AS-20.1 确认通知不可用（应用通知或确认渠道关闭）且本应用不可见时，`switchInstance` 立即返回 `error` / `FAILED`；后台启动确认页不算可达入口。
- AS-20.2 待确认项超过 10 分钟没人确认，调用方下一次 `getOperation` 得到 `CANCELLED`，不必等别的请求触发过期；一个调用方的轮询不让另一个调用方的待确认项过期。
- AS-20.3 用户确认后到恢复结束前，`getOperation` 返回 `RUNNING`，不因确认有效期被取消。
- AS-20.4 确认页在恢复期间因配置变更重建时继续显示同一份进度，恢复结束后自动关闭，不遗留对话框窗口。（人工验证）
  验收核对：AS-20.4，agent:spec-writer，2026-11-07。
- AS-20.5 确认通知和直接打开确认页使用同一条带确认 id 的 data。不同 id 的 data 不同。确认页仍从 extra 里的 id 读请求。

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
- AS-24.3 「今天」和「昨天」在每次查询时按查询当天重算。时间线页再次可见且本地日期已变时重查。自定义区间保持用户选中的起止。

来源：[项目审查 r07-4](../../dev/reviews/2026-11-06-project/r07-timeline-apps-settings.md)。`LatestQueryRunnerTest` 覆盖 AS-24.1；AS-24.2 的核对是代码阅读（`TimelineFragment` 给 `chipCustom` 单独挂点击监听打开选择器，选中变化监听对 `chip_custom` 直接返回；选择器的取消和否定按钮都走 `revertToPreviousChip`，经 `checkTimeChip` 回到原 Chip，不触发选中监听重置区间）。快速切换 Chip、已选自定义再点、取消选择器，未经真机验证。

### AS-29 快照清单只经原子更新改写，旧版本不重写新格式清单

状态：已实现。

- AS-29.1 已提交的 `meta-info.json` 只经 `SnapshotManifests` 改写：先写同目录的临时文件并读回比对，再把原清单改名为备份、临时文件改名为清单、删除备份。任一步失败时原清单保持原样或从备份放回，不留临时文件。锁定切换只调 `ArchiveManager.setArchiveLocked`，在包级锁内执行。
- AS-29.2 新清单写 `formatVersion`（当前为 1，缺省视为 0）。改写只改目标字段，清单里的其他字段（包括本版本不认识的）原样保留；清单的 `formatVersion` 高于本版本时不改写，提示用户升级应用。
- AS-29.3 加载存档时，清单存在但解析失败，该应用的存档表标记为不完整；清单缺失而有更新中断留下的备份时，读备份并照常列出这份存档。

设计见 [快照清单的格式版本与原子更新](../decisions/snapshot-manifest-format-version.md)。来源：[r05-2](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-2](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)。验收由 `SnapshotManifestsTest`（AS-29.1、AS-29.2）和 `ArchivedAppManifestLoadTest`（AS-29.3）覆盖。锁定切换的界面接线只经代码阅读；在真机上锁定、解锁后清单字段完整，未验证。

### AS-30 包目录布局有单一定义，残留半成品由清扫入口收拾

状态：已实现。

- AS-30.1 包目录里的保留名（`apks`、`instances`）、待提交快照目录名、APK 暂存目录名和 APK 路径只在 `PackageDirLayout` 定义；存档加载、重命名、清空、迁移判断和共享 APK 引用扫描都按它判断，快照不能改名为保留名或以 `.` 开头的名字。
- AS-30.2 加载分组后对尚未对账的包目录，在包级锁内清扫：删除 24 小时内没有改动的 `.snapshot-*.pending`，它的待提交清单记录了新打包的共享 APK 时，把这份 APK 交给回收（是否仍被引用按 AS-02.2 判断）；目录已改名、清单还没改名的快照，超过 24 小时、清单包名与目录名一致且格式版本不高于本版本时补完清单改名；放回清单更新中断留下的备份；删除超过 24 小时的空目录。
- AS-30.3 清扫不动其他以 `.` 开头的条目、普通文件、保留目录、修改时间读不到或在未来的条目，以及非空且没有可用清单的目录；后者只记日志，并继续让该应用的共享 APK 保留。

来源：[r05-6](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-7](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)。验收由 `PackageDirLayoutTest`（AS-30.1）和 `PackageDirSweeperTest`（AS-30.2、AS-30.3）覆盖。清扫在 `AppDataRepository.reconcileInstances` 里的接线只经代码阅读；补完改名的快照要到下一次重载才出现在列表里。

### AS-25 存档的强制取消与压缩任务的失败如实交回调用方

状态：已实现。

- AS-25.1 分组批量存档时，强制取消立即中断当前应用正在运行的压缩任务，批处理不再开始下一个应用。快照目录改名之前任何阶段（计算摘要、压缩、写清单、校验）到达的强制取消，结果相同：该应用按未创建处理，未发布目录和本次新移入 `apks/` 的共享 APK 被清理，不计入成功或失败名单。快照目录和清单改名完成后到达的强制取消不再生效，按 AS-14 报告成功。普通取消仍只在应用之间生效。
- AS-25.2 压缩侧 tar 不再写输出时（例如阻塞在读源文件），取消或读端失败仍在有限时间内结束 Root 进程里的这个 tar（先 SIGTERM，2 秒后 SIGKILL）；取消在 tar 启动之前到达时，这次启动被拒绝。
- AS-25.3 压缩和解压的失败带分类错误码交回调用方：`ITaskHandler.start()` 的返回值与 `ICompressCallback.onError` 的错误码相同，返回时恰好已有一次终态回调；取消优先于它引起的其他失败；tar 自己失败时错误文本带 tar 的 stderr 摘要，Root 拒绝参数单列为 `ERR_ARGV_REJECTED`，MD5 取不到按失败处理，不交出空 MD5。
- AS-25.4 解压一侧同样如实交回：Root 侧 `extractTarFromFd` 返回错误码和原因，tar 自己失败（非零退出或被信号结束）是 `ERR_TAR_FAILED`，原因带退出码和 tar stderr 的前 512 个字符；目标不在允许域是 `ERR_ARGV_REJECTED`；读写管道或建目录失败是 `ERR_IO`。解压任务经 `onError` 交出同一个码和这段原因，取消仍然优先。
- AS-25.5 压缩侧 tar 在启动它的 Root 服务进程死亡时随之退出（父进程死亡信号 SIGTERM）；父进程在 tar 设置这个信号之前已经不在时，tar 不运行。
- AS-25.6 压缩任务结束后对载荷算 md5、提交器校验时逐个算载荷 md5、复用已有共享 APK 前算它的 md5，这三处都响应强制取消：正在算的 md5 在下一个 1 MiB 块之前停下，校验在两次 md5 之间不再开始下一次。压缩任务里停下按取消结束（`ERR_CANCELLED`，目标文件删除）；提交器和复用检查里停下按 AS-25.1 的「未创建」处理，不报失败。
- AS-25.7 分组批量存档只要用户点过取消，或推进在名单走完之前停下，结束语就是「已中止」，不再显示「全部归档完成」。进度框标题用「已中止」；提示写已完成几个、未完成几个。取消落在最后一个应用上、该项按 AS-25.1 不进任何名单时同样算已中止。没有人取消的一轮，即使有失败，仍按完成显示。

来源：[r03-2、r03-3、r03-5](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md)、[架构加固第二期](../../dev/plans/2026-11-arch-hardening.md) 第 5 批。契约写在 `ITaskHandler.aidl` 注释里，错误码表是 `api` 的 `CompressErrorCode`。验收：`ArchiveForceCancelTest`（AS-25.1，提交器在阻塞的载荷任务中、写清单时被强制取消）、`SnapshotCommitterTest`（AS-25.1，写清单后、校验后取消按未创建结束并回收新 APK）、`TarProcessesTest` 与 `TaskContractInvariantTest`（AS-25.2，真实进程与真实 FIFO）、`TaskRunTest`（AS-25.3）、`TarExtractResultsTest`（AS-25.4）、`TarCliParentDeathTest`（AS-25.5，用本机 C 编译器编出 `tar-cli.c` 的启动前检查，在真实进程上杀父进程）、`FileMd5Test`、`PreflightCancellationTest` 与 `SnapshotCommitterTest`（AS-25.6，md5 中途取消按未创建结束）。AS-25.6 里压缩任务与复用检查的接线只经代码阅读。2026-11-07 真机确认（agent:device-verifier）：压缩中杀掉 Root 服务进程，任务以失败结束、没有残留的 `libtar-cli.so`；批量存档在压缩阶段强制取消约 0.2 秒停止、没有残留进程和 `.snapshot-*.pending`。压缩完成后正在算整文件 md5 时取消，要等 md5 做完（1.2 GB 约 3 秒），之后由 AS-25.6 修正，未经真机复验。未经真机验证：人为让恢复时 tar 失败，错误提示里带 tar stderr；tar 阻塞在 FUSE 上的 media、obb 时 SIGKILL 是否生效取决于内核，处于不可中断睡眠的进程要等 I/O 返回。AS-25.7 由 `BatchArchiveOutcomeTest` 覆盖（只取消最后一个应用也算已中止、没人取消则不算）；`GroupBatchArchiver` 把这个结果接到进度框标题「已中止」和提示「已中止归档」，只经该测试里的源码核对。真机待复验：批量存档在压缩阶段取消后，进度框标题是「已中止」，提示不是「全部归档完成」。

### AS-28 普通存档与实例备份共用一条提交协议，准备失败给出原因

状态：已实现。

- AS-28.1 普通存档和实例备份经同一个提交器：负载任务全部成功后才写待提交清单，按清单预检（含 AS-03.2 的 `permissions.json`）通过才改名发布，发布后才执行备份后卸载（只有普通存档执行）。任一步失败或发布前取消，待提交目录被删除，已移入 `apks/` 的新 APK 按 AS-02.3 回收。
- AS-28.2 快照在创建任务之前失败时，提示写明原因：应用归属其他独占分组、额外项目名重复或无效、额外项目路径不在允许域、读不到应用信息，其他错误带原始错误文本；不再只显示「no task」或「备份实例失败」。（人工验证）
  验收核对：AS-28.2，agent:commit-fixer，2026-11-07。
- AS-28.3 已安装 APK 的 md5 按「路径、大小、修改时间」缓存在本机，未变的 APK 不再整读；缓存不进分组目录。计算摘要期间强制取消或页面关闭时，快照按未创建结束，不留下待提交目录。
- AS-28.4 保留策略和时间线批量删除在同一包目录删完全部快照后，只扫描一次清单回收共享 APK；保守规则同 AS-02.2。

来源：[r05-5、r05-8](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-5](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)。验收：`SnapshotCommitterTest`（AS-28.1）、`SharedApkDigestTest`（AS-28.3 的缓存与取消点、AS-28.4 的一次扫描）；AS-28.2 的核对是代码阅读（`ArchiveMaker.snapshotPrepareFailure` 按异常类型映射到 `snapshot_exclusive_conflict`、`snapshot_extra_item_name_invalid`、`extra_item_path_not_allowed`、`snapshot_app_info_unavailable`、`snapshot_prepare_failed`，`SnapshotCreator` 经外层 `catch` 显示其文案，`InstanceStore.backup` 把它转成同文案的 `InstanceException`）。保留策略与时间线批删接入 `SharedApkReclaim`、普通快照、第二次快照的摘要阶段缩短（150 MB APK 从 458 ms 降到 6 ms），2026-11-07 真机确认（agent:device-verifier）。未经真机验证：实例备份跑一次。

### AS-31 启动不在主线程等 root，授权晚到时不重启也能解冻遗留挂起

状态：已实现。

- AS-31.1 应用进程启动时，root 判断在后台线程进行，`Application.onCreate` 不等 su 授权或 shell 超时；判断仍在 `AppShell.initMainShell` 与创建 `ProvidersImpl` 之后，为真才在主线程绑定 Root 服务。
- AS-31.2 上次进程异常退出遗留的挂起记录，在本进程第一次连上 Root 服务后解冻一次；启动时拒绝 root、之后在检查弹窗里授权并重试，不重启进程也会解冻。解冻只处理启动时读到的记录，并占住全局批处理锁进行，锁被占、连接失败或解冻抛错时留到下一次 root 检查重试。

来源：[架构审查 r02-7](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)。设计见 [Root 服务架构](../architecture/root-service.md) 的启动流程。验收由 `RootSessionTest` 覆盖（判断与重试分支用注入的函数，`onCreate` 的顺序用源码扫描）。未经真机验证：首次启动拒绝 root、在弹窗里授权并重试后，遗留挂起的应用被解冻；冷启动时 StrictMode 不再报告主线程上的 `getShell` 等待。

### AS-32 应用目录的加载态总会结束

状态：已实现。

- AS-32.1 应用目录的「加载中」由一个计数决定：启动加载、重新拉取、卸载后的刷新都在进入时计入、结束时扣除，前置步骤失败（例如 Root 服务暂时取不到）或任务被取消时同样扣除；只有全部结束才显示为不在加载。排队等待的拉取期间保持「加载中」。

来源：[架构审查 r04-3](../../dev/reviews/2026-11-06-architecture/r04-app-state.md)。验收由 `LoadingCounterTest` 覆盖（计数行为，以及源码扫描：`AppDataRepository` 里 `isAppsLoading` 只由计数器写）。各入口用 `appsLoading.track` 包住只经代码阅读；仓库本身没有可注入的构造，未用抛错的 `RootDeps` 跑一遍真实入口。

### AS-33 恢复内部数据后缓存目录保留缓存属组

状态：已实现。

- AS-33.1 恢复 `user`、`user_de` 时，整棵树先改成应用 uid 与 AS-17 取得的属组，再把其直接子目录 `cache`、`code_cache`（存在且是目录时）递归改成应用 uid 与缓存属组。缓存属组按 `UserHandle.getCacheAppGid` 计算：appId 在 10000 至 19999 之间时为 `userId × 100000 + appId + 10000`，否则不改。外部 `data`、`obb`、`media` 不做这一步。改属组失败时这一项恢复失败。

来源：[项目审查真机验收（2026-11-07）](../../dev/reviews/2026-11-06-project/README.md#真机验收2026-11-07)。验收由 `RestoreOwnershipTest` 覆盖缓存属组的计算和哪些目录要改；`DataRestorer.restoreData` 的调用顺序只经代码阅读。恢复后 `ls -ln /data/user/0/<pkg>` 里 `cache`、`code_cache` 回到 `u0_aNNN_cache`，2026-11-07 真机确认（agent:device-verifier）。

### AS-34 查不到安装状态时不当成未安装

状态：已实现。

- AS-34.1 Root 服务未连接或查询失败时，`IAppManager.isInstalled` 抛错，不返回 false。界面把这种情况记为「状态未知」：存档页格子显示未知角标，不显示「未安装」；分组批量恢复的「未安装」范围不计入状态未知的应用；快照后解冻挂起时状态未知照常尝试解冻，解冻失败保留挂起记录。
- AS-34.2 单击存档页的应用格子时，在后台线程重新查询安装状态（必要时等 Root 服务连上）：已安装就启动应用，确认未安装才用最新快照恢复，查不到就提示「无法确认是否已安装」，不恢复。
- AS-34.3 格子显示状态未知时，分组列表在后台等 Root 服务再查一次，查到后刷新这个分组的格子；点分组的刷新按钮也立即重取格子状态。应用名称在查不到时显示存档里的名称或包名，查到后改回系统名称。（人工验证）
  验收核对：AS-34.3，agent:device-defect-fixer，2026-11-07。
- AS-34.4 存档页格子的角标、运行标记和名称，长按菜单「信息」「快照」按钮的启用，分组批量存档的「已安装」筛选，分组批量恢复的范围统计，分组统计里的已安装数，都取后台线程查到后发布的状态；界面读取时不向 Root 服务查询。分组加载时随扫描一起查；还没查过的应用按「状态未知」显示（同 AS-34.1）。长按菜单先按已发布的状态显示，弹出后在后台重查一次再更新按钮；分组批量存档、批量恢复和分组统计在弹框前先在后台重查组内应用；恢复结束后在后台重查该应用再刷新格子。已安装应用列表的名称和「系统应用」标记在扫描已安装应用时一并取得。

来源：[项目审查真机验收（2026-11-07）](../../dev/reviews/2026-11-06-project/README.md#真机验收2026-11-07)、[架构审查 r04-6](../../dev/reviews/2026-11-06-architecture/r04-app-state.md)。验收：`InstallStateTest`（AS-34.1 的状态归类与批量恢复范围、AS-34.2 的单击决策）、`MetadataReadsPropagateTest`（AS-34.1，源码扫描：`AppManagerImpl.isInstalled` 不经吞异常的 `safeCall`）、`AppRuntimeStateTest`（AS-34.1 未解析即未知、AS-34.4 读取已发布状态不发 IPC、查询失败与重连后的名称）、`UiRootQueriesSourceTest`（AS-34.4，源码扫描：`main/`、`ui/` 不直接调 `isInstalled`、`isPackageRunning`、`loadLabel`、`loadIcon`，刷新运行状态只写在 `withContext(Dispatchers.IO)` 里）。AS-34.3 的核对是代码阅读（`GroupItemAdapter.submitApps` 发现未知角标时 `scheduleStatusRecheck` 在 IO 线程最多查 3 次，查到就 `refreshStatuses`；`GroupActionsController` 的刷新按钮先调 `refreshItemStatuses`；`AppInfo.label` 只缓存查到的结果，`AppCellSnapshot` 带上名称让改名的格子重新 bind）；`kill` 掉 Root 进程后回到存档页，格子显示未知角标、单击不恢复、重连后自动刷新，2026-11-07 真机确认（agent:device-verifier）；Root 长时间连不上、自动复查用完后点分组刷新能否恢复，因另一缺陷（Root 进程在启动握手中被杀后不再重连）没能单独验证。

### AS-35 应用格子的长按菜单在屏幕内完整显示

状态：已实现。

- AS-35.1 长按菜单在锚点下方放得下时向下弹出；放不下时朝上下两侧中空间较大的一侧弹出；那一侧也放不下时，压缩快照列表的高度让菜单留在屏幕内，列表在菜单里滚动。快照列表异步重载后重新计算位置。（人工验证）
  验收核对：AS-35.1，agent:device-defect-fixer，2026-11-07。

来源：[项目审查真机验收（2026-11-07）](../../dev/reviews/2026-11-06-project/README.md#真机验收2026-11-07)。验收由 `PopupPlacementTest` 覆盖位置和高度的计算；接线的核对是代码阅读（`ArchiveItemPopupMenu.measurePlacement` 按锚点在可见区域里的上下空间量出内容高度后调 `placePopup`，向上时用负的 `yoff` 调 `showAsDropDown`，重载回调里 `reposition` 用 `PopupWindow.update`）；菜单在屏幕底部的格子上向上弹出、最早的快照能点到，2026-11-07 真机确认（agent:device-verifier）。

### AS-36 应用管理与文件系统在 Root 服务断开后同样重连

状态：已实现。

- AS-36.1 `IAppManager` 与 `IFileSystem` 取 Root 主服务都经同一个等待入口：binder 存活就直接用；否则在主线程发起一次重绑，调用线程等待绑定与连接，超时、绑定失败或中断时抛错，不折成默认值。并发调用只发起一次重绑。
- AS-36.2 在主线程上调用时同样发起重绑，但立即抛错，不阻塞界面。
- AS-36.3 分组统计、快照收尾、高级恢复和分组、应用两个配置弹窗，在 IO 线程的 try 里解析文件系统。快照收尾复用开始时拿到的实例删除未发布目录；删除抛错仍解除挂起并释放包锁。

来源：[架构审查 r02-5](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)。验收由 `RootServiceBindingTest` 覆盖等待入口的各分支（原 `RootServiceAwaitTest`，随 AS-37 并入）；`AppManagerImpl.rootService()` 与 `FileSystemProviderImpl` 改调它只经代码阅读。杀掉 Root 服务进程后不经文件系统直接在应用页查安装状态、日志出现一次重绑，2026-11-07 真机确认（agent:device-verifier）。

### AS-37 两个 Root 服务按同一套规则绑定、超时和重连，连接状态可读可订阅

状态：已实现。

- AS-37.1 同一个 Root 服务同一时刻最多一次未完成的绑定。绑定进行中再次请求（包括启动、检查弹窗和应用页三处 `bindRootService`）加入这一次，不解绑重来。一次绑定从发起起 15 秒内没连上就作废并解绑，等待方抛错，下一次调用重新绑定；作废的绑定晚到的连接回调不生效。
- AS-37.2 文件服务与主服务的断开处理相同：binder 死亡、断开回调或调用时发现 binder 已死，都丢弃这次连接并解绑，下一次调用重绑；工作线程上等待，主线程上发起绑定后立即抛错（AS-36 对主服务的规则扩展到文件服务）。
- AS-37.3 `Providers.isRootServiceConnected()` 返回两个服务的 binder 是否都存活，不发起绑定；`addRootConnectionListener` 注册的监听在这个值变化时于主线程回调。
- AS-37.4 一次绑定已经交给 libsu、到期仍没有任何回调时，在解绑这次绑定之后、下一次绑定之前做一次 Root 进程恢复：结束仍在启动、没有回连的 Root 进程，再重跑 libsu 上一次的拉起命令。每一次这样的超时都恢复并在下一次调用时重新绑定；两个服务前后不到 10 秒超时只恢复一次。绑定还没交给 libsu 就到期，或绑定调用本身抛错，不做恢复。
- AS-37.5 Root 进程在启动握手中（已拉起、还没回连）被杀后，不需要强停应用：下一次查询最多等一个绑定超时（15 秒）就重新拉起 Root 进程并连上。（人工验证）
  验收核对：AS-37.5，agent:rebind-fixer，2026-11-07。

来源：[架构审查 r02-6](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)、[r01-3](../../dev/reviews/2026-11-06-architecture/r01-module-boundaries.md)、[真机验收第二轮缺陷 1](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)（AS-37.4、AS-37.5）。设计见 [Root 服务架构 · 连接生命周期](../architecture/root-service.md#连接生命周期)。验收由 `RootServiceBindingTest` 覆盖绑定状态机（注入的绑定、解绑和主线程，AS-37.4 的恢复时机与连续超时）、`RootProcessLauncherTest` 覆盖 AS-37.4 的重跑与 10 秒去抖；`ProvidersImpl` 把两个服务接到它、合并连接状态只经代码阅读。AS-37.5 的核对是代码阅读（`RootServiceBindings` 用 `RootService.bindOrTask` 取得 libsu 的拉起任务并自己执行，`recover` 经 `RootProcessLauncher.restart` 在 `Shell.EXECUTOR` 上先 `kill -9` 名为 `<包名>:root:<用户>` 的进程再 `execTask` 重跑；libsu 的「进程在途」标记只在收到回连广播时清除，见审查记录）。冷启动后连续触发三个绑定调用点、日志里每个服务只出现一次 `bind #1`；杀掉 Root 服务进程后，经应用管理和经文件系统的下一次调用都能重连；`addRootConnectionListener` 在 app 层还没有接线，未经真机验证。AS-37.5 待真机复验：`kill -9` 掉 `:root:0`，轮询 `pidof <包名>:root:0` 到新进程出现立即 `kill -9` 一次，然后切 Tab 触发查询；约 15 秒内日志出现 `got no callback, recovering` 与 `restarting root process`，新的 `:root:0` 出现并连上，格子恢复绿勾。

### AS-38 中断的恢复留下的解压暂存目录会被清掉

状态：已实现。

- AS-38.1 恢复某个应用前（单次、批量、时间线、实例、高级恢复，已持有该应用的包级锁或全局批处理锁），删除该应用在本用户 `/data/user/{u}`、`/data/user_de/{u}`、`/data/media/{u}/Android/data`、`obb`、`media` 下名为 `.{包名}.extract-{uuid}` 的目录。删不掉只记日志，不影响恢复。
- AS-38.2 进程第一次连上 Root 服务后，占住全局批处理锁，对 `/data/user`、`/data/user_de` 下每个用户的上述目录做一次同样的清扫，不限包名；锁被占时和遗留挂起的解冻一起留到下一次 root 检查。
- AS-38.3 只删严格匹配 `.{包名}.extract-{小写 uuid}` 的目录：包名至少两段、每段字母开头；`.backup-` 目录（发布时原目录的备份，两次改名之间是唯一副本）、额外项目的暂存目录和其他名字都不动。Root 侧的删除入口 `deleteExtractScratch` 自己再按名字和 AS-06.8 的允许域（原路径与解析父目录符号链接后的路径）校验，不跟随符号链接。

来源：[真机验收第二轮缺陷 4](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)。验收：`ExtractScratchNamesTest`（AS-38.1 的命名对应、AS-38.3 不该匹配的名字与 Root 侧校验）、`ExtractScratchSweeperTest`（AS-38.1 只删本包、目录覆盖全部数据项的父目录，AS-38.2 全量清扫、列不出的目录跳过、删除失败不中断）。`ArchiveRestorer` 两个入口和 `SnapshotApp` 连上后的接线只经代码阅读。未经真机验证：恢复中强停应用后留下的 `/data/user/0/.<包名>.extract-<uuid>` 在重启应用或再次恢复后消失。

### AS-39 批处理的进度与结果不随界面重建丢失

状态：已实现。

- AS-39.1 分组批量恢复、时间线批量恢复和时间线批量导出跑在进程级协程作用域里，Activity 重建、离开时间线页或退出主界面都不中断；进度（当前项、计数、成功与失败名单、是否已请求停止）放在进程级状态里，新的 Activity 进入前台时重新显示同一个进度框。
- AS-39.2 任务结束时界面不在前台，回到前台时补显示结果框；用户关闭结果框后这份结果被消费，之后不再显示。Activity 重建时没关的结果框照样再显示。

来源：[真机验收第二轮缺陷 4](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)。验收由 `BatchProgressStoreTest` 覆盖状态机（结束前不能消费、只消费一次、结束或被替换后忽略迟到的更新、停止与强制停止）；`BatchProgressHost` 在 `STARTED` 时订阅、关闭结果框才消费、`onDestroy` 不消费，只经代码阅读。分组批量存档、时间线批量删除、单应用快照与恢复的进度框仍挂在界面上，不在本条范围。未经真机验证：批量恢复中切深色模式后进度框重新出现、恢复做完显示结果框；恢复中切到后台、做完后回到前台补显示结果框。

### AS-40 图标加载不向已销毁的 Activity 发起

状态：已实现。

- AS-40.1 应用图标只经 `ImageView.loadAppIcon` / `clearAppIcon` 加载。宿主 Activity 已经销毁时不调用 Glide；加载跟随这个 View 所在的 Fragment 或 Activity 生命周期。
- AS-40.2 各分组卡片共用的格子回收池挂在 `GroupsAdapter` 实例上，不放进 companion。Activity 重建后不会把仍指向旧 Activity 的格子拿出来加载图标。

来源：[真机验收第二轮缺陷 4](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)（仅 Glide 崩溃；进度框丢失见 AS-39，解压暂存目录见 AS-38）。验收：`AppIconLoadingSourceTest`（AS-40.1）、`PackageDirOwnershipTest` 里回收池不在 companion 的断言（AS-40.2）。未经真机验证：恢复进行中切换深色模式，不再出现 `You cannot start a load for a destroyed activity`。

### AS-41 删除快照以磁盘上的锁定为准

状态：已实现。

- AS-41.1 单份删除、时间线批量删除和保留策略的删除，都在包级锁内用 `SnapshotManifests.lockedOnDisk` 读当前清单；清单不在时读中断更新留下的备份。读到已锁定就不删（`ArchiveMutation.Locked`），时间线把这次计为跳过，不记成功也不记失败。清单读不出来就不删，并记为删除失败。调用方内存里的 `isLocked` 不参与这个判断。清空该应用全部存档、删除整个应用目录不在本条：那两条删的是目录，不按单份清单跳过。
- AS-41.2 锁定经清单写盘成功后，`groupList` 里同一快照路径的每份内存副本都改成磁盘上的值。从菜单删除时若磁盘已锁定，重载该应用的存档列表，不把这一项从菜单拿掉，并提示存档已锁定、未删除。

来源：[真机验收第二轮缺陷 2](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)。验收：`DeleteLockedOnDiskTest`（AS-41.1 的四种磁盘结果、AS-41.2 的副本更新）、`TimelineBatchHelpersTest` 的「磁盘已锁定则跳过」（AS-41.1）、`ArchiveMutationUiTest` 的锁定提示（AS-41.2）。菜单发现已锁定后重载列表只经代码阅读。确认框里的「将跳过几份」仍按当时内存副本计数，真正删不删在包锁内重读磁盘。未经真机验证：存档页把 A 锁上、B 解锁，再到时间线批量删除，A 还在、B 被删。

### AS-42 快照与保留策略只作用于该应用所属分组

状态：已实现。

- AS-42.1 包目录必须是分组根目录的直接子目录：两者都是绝对路径，规范化之后父目录相等。空白、相对路径、只是前缀、更深一层或根目录自身都不算。
- AS-42.2 创建快照和执行保留策略在取得包级锁、选出待删快照之前做这个检查。目录不属于传入的分组就拒绝：快照失败并提示，保留策略不删任何快照。格子上的快照、恢复和删除用该应用自己的分组（按 `item.group.id` 从 `groupList` 取当前实例），不用外层卡片当前绑定的分组。

来源：[真机验收第二轮缺陷 3](../../dev/reviews/2026-11-06-project/README.md#第二轮d1318b1)。验收由 `PackageDirOwnershipTest` 覆盖。未经真机验证：长按「快照」的日志里 `group=` 与目录所属分组一致；把别的分组配成最多保留 1 个版本，不会因此删掉这个分组里的旧快照。目录对不上时日志有 `createSnapshot refused`。

### AS-43 目录大小遇到中途消失的子项时跳过，其余失败不变成 0

状态：已实现。

- AS-43.1 统计目录大小时，非根层级且 errno 为 ENOENT 的 `FTS_NS`、`FTS_DNR` 跳过，不累加、不算失败。其余失败离开 Root 服务时是带路径和 errno 的 `IllegalStateException`，不得变成 0。发布后的尺寸统计失败只记日志，目标大小为 -1，不把已替换的目录改判失败。

来源：[r01-1](../../dev/reviews/2026-11-07-sixteen-lane/r01-contracts-native.md)。验收由 `RootTreeSizeTest`、`MeasuredTreeBytesTest` 覆盖异常形状；原生遍历的跳过只经代码阅读。未经真机验证：缓存目录在统计中途被删时，快照仍完成且大小为 -1。

### AS-44 删除目录时一个子项失败不停下其余子项

状态：已实现。

- AS-44.1 删除一个目录时，先尝试删除每一个直接子项，某个子项删不掉或抛错也不跳过其余子项，然后再删自身，并汇总是否全部成功。

来源：[r04-3](../../dev/reviews/2026-11-07-sixteen-lane/r04-provider-filesystem.md)。验收由 `DeleteEntryTest` 覆盖。解压暂存目录的按名清扫仍是 AS-38，不扫 `.backup-`。

### AS-45 读取 SSAID 时只读已提交的那一份

状态：已实现。

- AS-45.1 读取 `settings_ssaid.xml` 时，同目录的「主文件名.bak」是普通文件就只读它，否则只读主文件。两份都不是普通文件则按文件不存在。不打开、不删除、不改名 `.new`。

来源：[r02-2](../../dev/reviews/2026-11-07-sixteen-lane/r02-system-shims.md)。验收由 `SsaidCommittedReadTest` 覆盖。API 30 以上在 `settings_ssaid.xml.new` 旁边读一次 SSAID、确认 `.new` 仍在，未经真机验证。

### AS-46 截断的 SSAID 文档不另立需求

状态：已废止。

不是完整 `<settings>` 文档时不写回，已由 AS-03.8 覆盖。2026-11-12 核对现行解析已拒绝缺版本、未闭合和根元素不对的文件，不再单列。

### AS-47 SSAID 落盘失败不另立需求

状态：已废止。

写回只有落盘后才算成功、失败不留临时文件且原文件不变，已由 AS-03.3、AS-03.7 覆盖。不把 system_server 的 `.new` 当成这次提交失败。

### AS-48 读取 AppOps 兼容两种重载

状态：已实现。

- AS-48.1 读取某个包的 AppOps 时，先找 `(int, String, String[])`，没有再找 `(int, String, int[])`。两种都没有就抛 `IllegalStateException`，不返回空。快照仍按 AS-03.1 把读失败记进结果。

来源：[r03-1](../../dev/reviews/2026-11-07-sixteen-lane/r03-provider-service.md)。验收由 `GetOpsForPackageMethodTest` 覆盖方法选择。Android 9 与 10 上的真机读取未做。

### AS-49 启动应用按启动组件，并认输出里的 Error

状态：已实现。

- AS-49.1 Root 侧启动应用时，用 `ACTION_MAIN` 和 `CATEGORY_LAUNCHER` 查出组件，再以 `-n 包名/类名` 启动。退出码为 0 且输出没有以 `Error` 开头的行才返回 true。查不到组件或输出含 `Error` 时返回 false。

来源：[r03-2](../../dev/reviews/2026-11-07-sixteen-lane/r03-provider-service.md)。验收由 `RootArgvTest` 覆盖命令形状和输出判定。没有 `CATEGORY_DEFAULT` 的启动 Activity 在 Android 9 至 16 上的真机启动未做。

### AS-50 挂起成功要看到该包的新状态

状态：已实现。

- AS-50.1 `suspendPackage` 返回 true 当且仅当命令退出码为 0，且输出里有该包的 `Package <包名> new suspended state: true`。缺行、状态为 false 或其他包的行都返回 false。解除挂起仍只看退出码。

来源：[r03-3](../../dev/reviews/2026-11-07-sixteen-lane/r03-provider-service.md)。验收由 `RootArgvTest` 覆盖输出判定。真机未做。

### AS-51 该组还有实例时不能删除全部

状态：已实现。

- AS-51.1 删除该应用的全部存档和目录之前，若实例槽存在，或 `instances/` 列不出来，则不删除目录、共享 APK、快照和图标，并提示先删实例或改为 shared。目录不存在仍视为没有实例。

来源：[r05-1](../../dev/reviews/2026-11-07-sixteen-lane/r05-archive-make.md)。验收由 `ArchiveDeletionTest`、`ArchiveMutationUiTest` 覆盖。真机未做。

### AS-52 额外项目不能占用快照保留名

状态：已实现。

- AS-52.1 额外项目的名称不得与清单、待提交清单、权限文件和实例元数据去掉 `.json` 后的主名相同。编辑时命中就停在名称输入框，不保存。已经写在配置里的同名项不自动改名。

来源：[r05-2](../../dev/reviews/2026-11-07-sixteen-lane/r05-archive-make.md)。验收由 `ExtraItemSnapshotGateTest` 覆盖保留名冲突。真机未做。

### AS-53 共享 APK 按描述文件里的载荷复用

状态：已实现。

- AS-53.1 描述文件记录的载荷文件名通过目录内检查时，即使扩展名不是当前算法，也复用该载荷，不另打新包。发布新的一对之后，删掉同一主名下不再被新描述指向的其他载荷。逃出目录或属于别的主名的路径不复用。

来源：[r05-3](../../dev/reviews/2026-11-07-sixteen-lane/r05-archive-make.md)。验收由 `SharedApksTest`、`SharedApkStagingTest` 覆盖。描述文件只剩 `.bak` 时的读取窗口未做。

### AS-54 外部调用方逐项同意和撤销

状态：已实现。

- AS-54.1 同意、拒绝和撤销只改被点的那一个调用方。撤销某一行不关掉本机 MCP，也不动其他调用方。名单回到前台时按存储重画。

来源：[r07-1](../../dev/reviews/2026-11-07-sixteen-lane/r07-instance-external.md)。验收由 `ExternalAccessTest` 覆盖。真机未做。

### AS-55 外部编号允许路径分隔符

状态：已实现。

- AS-55.1 `externalId` 去掉首尾空白。空串表示未绑定。超过 80 或含 ISO 控制字符则无效。允许 `/` 和反斜杠。

来源：[r07-2](../../dev/reviews/2026-11-07-sixteen-lane/r07-instance-external.md)。验收由 `InstanceInfoTest`、`ExternalAccessTest` 覆盖。真机未做。

### AS-56 本机 MCP 握手和连接时限按规范完成

状态：已实现。

- AS-56.1 `initialize` 返回 `capabilities.tools` 和 `serverInfo`。不带 id 的通知返回 202 且没有正文。
- AS-56.2 从接受连接起计算 10 秒。每次读取之前把剩余时间设为读超时，剩余时间用尽就不再读。排队时已经过期的连接直接关闭。请求头读完就校验 `Authorization`，失败时不读请求体。

来源：[r07-3、r07-4](../../dev/reviews/2026-11-07-sixteen-lane/r07-instance-external.md)。验收由 `McpInstanceServerTest` 覆盖。真机未做。

### AS-59 配置按文件内容重读，写成功后才换内存

状态：已实现。

- AS-59.1 分组、应用和分组集配置用文件字节的 SHA-256 当版本，不比较修改时间。`reloadIfChanged()` 只重读摘要变了的文件；路径变了则整份重载。`updateGroupData`、`updateShotOptions` 和 `GroupSetConfig.update` 先重读再改副本，写成功后才换内存，失败则恢复写入前的对象。实例备份在挂起应用之前重读并拒绝读失败。保留策略在删除之前同样拒绝，失败则不删。

来源：[r08-1](../../dev/reviews/2026-11-07-sixteen-lane/r08-config-meta.md)。验收由 `ConfigReadSyncTest` 覆盖内容版本、外部改写和写失败回滚。两台设备经 Syncthing 改同一字段，未经真机验证。

### AS-60 已存在但读不出的配置拒绝后续写入

状态：已实现。

- AS-60.1 已存在且为 0 字节，或解析失败的配置文件算读失败。文件不存在仍用默认值。制作快照、保存、实例备份和保留策略删除在任一份相关配置读失败时拒绝，提示里带失败文件名。

来源：[r08-2](../../dev/reviews/2026-11-07-sixteen-lane/r08-config-meta.md)。验收由 `ConfigReadSyncTest` 覆盖空文件和拒绝写入。把 `group.json` 改坏后确认不挂起、不卸载，未经真机验证。

### AS-61 压缩算法和排除规则不保留 null

状态：已实现。

- AS-61.1 `compressAlgorithm` 的 null 与缺省一样，读成空串。`compressLevel` 保持原值，包括 12。排除规则丢掉 null 键，null 值表示该项没有规则，列表里的 null 元素丢掉。按项读取时不返回 null。

来源：[r08-3](../../dev/reviews/2026-11-07-sixteen-lane/r08-config-meta.md)。验收由 `ConfigReadSyncTest` 覆盖。界面上把等级收到奇数档是 AS-77。

### AS-62 配置文件在替换前同步到存储

状态：已实现。

- AS-62.1 配置写入先写同目录临时文件，关闭前 `flush` 并 `sync`，然后原子替换。同步失败时删掉临时文件，原文件字节不变，并抛出原来的异常。

来源：[r08-4](../../dev/reviews/2026-11-07-sixteen-lane/r08-config-meta.md)。验收由 `ConfigReadSyncTest` 覆盖同步失败和写入顺序。掉电核对未做。

### AS-63 加载分组时不锁住已发布的成员表

状态：已实现。

- AS-63.1 加载分组的整轮扫描用只给加载方的锁串行。列目录和读存档期间，读者仍能看到替换前的成员表。扫完后一次替换已发布的表。

来源：[r09-2](../../dev/reviews/2026-11-07-sixteen-lane/r09-group.md)。验收由 `SnapGroupLoadTest` 覆盖。真机未做。

### AS-64 宿主已结束时不弹出移动确认框

状态：已实现。

- AS-64.1 加入应用产生独占冲突时，宿主 Activity 已结束或已销毁则不 `show()` 移动确认框，仍给出冲突提示。找不到 Activity 时仍按宿主还在处理。

来源：[r09-3](../../dev/reviews/2026-11-07-sixteen-lane/r09-group.md)。验收由 `AddAppsResultUiTest` 覆盖。真机未做。

### AS-65 未登记的分组和分组集不能删到全局根

状态：已实现。

- AS-65.1 删除、刷新、改路径、排序和升级只使用已经登记、并且分组集存过根路径的对象。找不到就不新建对象，也不用调用方传来的列表兜底。递归删除不得以全局根、它的上级、尾斜杠或 `..` 为目标。

来源：[r10-1](../../dev/reviews/2026-11-07-sixteen-lane/r10-repository-state.md)。验收由 `GroupRemovalTest`、`GroupSetDeletionTest` 覆盖。占用检查仍可能为了判断而构造缺省对象，那个对象不用作删除目标。

### AS-66 排序只重排当前仍在的项

状态：已实现。

- AS-66.1 保存顶层或分组集顺序时，只重排锁内当前仍在的 id：请求里多出来的丢掉，当前有而请求里没有的留在原位置。重排前后 id 集合必须相同。未登记的分组集不写顺序。

来源：[r10-4](../../dev/reviews/2026-11-07-sixteen-lane/r10-repository-state.md)。验收由 `ArchiveListProjectorTest` 覆盖。真机未做。

### AS-67 挂起记录的读改写互不丢失

状态：已实现。

- AS-67.1 登记挂起、解除挂起和读取待解除名单都在同一进程锁内完成。集合没有变化时不写回。未登记的解除不写入。

来源：[r11-1](../../dev/reviews/2026-11-07-sixteen-lane/r11-utils-widgets-res.md)。验收由 `AppSuspendTrackerConcurrencyTest` 覆盖。真机未做。

### AS-68 本机 MMKV 不进入系统备份和换机

状态：已实现。

- AS-68.1 云备份、设备迁移和旧版全量备份都排除 `file/mmkv/` 与 `sharedpref/external_instance_access.xml`。

来源：[r11-2](../../dev/reviews/2026-11-07-sixteen-lane/r11-utils-widgets-res.md)。验收由 `R11ResourceGuardTest` 覆盖规则文件。`bmgr` 未做。

### AS-69 搜索高亮按原文下标

状态：已实现。

- AS-69.1 高亮区间在原文上按忽略大小写查找，长度等于查询串的长度，区间不越过原文末尾。

来源：[r11-3](../../dev/reviews/2026-11-07-sixteen-lane/r11-utils-widgets-res.md)。验收由 `TextHighlightTest` 覆盖。

### AS-70 应用详情只打开当前用户或同组资料

状态：已实现。

- AS-70.1 打开应用详情时，目标用户是当前用户则走系统详情页；是本进程 `LauncherApps` 资料里能对上的用户则打开该资料的详情。对不上时提示不可达，不打开当前用户的同名应用。

来源：[r11-4](../../dev/reviews/2026-11-07-sixteen-lane/r11-utils-widgets-res.md)。验收由 `AppDetailsRouteTest` 覆盖路由。存档菜单在不可达时禁用信息按钮。多用户真机未做。

### AS-71 热力图点中的日期能成为单日筛选

状态：已实现。

- AS-71.1 热力图在有日期格且回调非空时可点击。抬起落在某一格时，点击回调报告该日一次。拖出滑动阈值或没有形成点击时不报告。首格左侧和末格右侧不算命中。

来源：[r12-1](../../dev/reviews/2026-11-07-sixteen-lane/r12-shell-timeline.md)。验收由 `TimelineHeatmapHitTest` 覆盖坐标换算。真机点击和滑动未做。

### AS-72 时间线批量恢复按应用合并

状态：已实现。

- AS-72.1 同一应用在多个分组各占一行时，批量恢复按包名和 userId 合并。候选快照只来自这些行里解析成功的存档，每个应用只恢复一次。一个应用的全部行都解析失败时，该应用没有候选。

来源：[r12-2](../../dev/reviews/2026-11-07-sixteen-lane/r12-shell-timeline.md)。验收由 `TimelineRepositoryTest` 覆盖合并和挑选。另一分组「自上次恢复以来」仍可能按所选快照所属分组的记录恢复，这一条未改。

### AS-73 没有所有文件访问页时不因启动失败崩溃

状态：已实现。

- AS-73.1 未授予所有文件访问时，按应用授权页、全部文件访问列表、应用详情的顺序尝试打开。`ActivityNotFoundException` 和 `SecurityException` 换下一项。全部失败时在检查对话框里说明需要手动授权，不把异常抛出进程。

来源：[r12-5](../../dev/reviews/2026-11-07-sixteen-lane/r12-shell-timeline.md)。验收由 `AllFilesAccessLaunchTest` 覆盖。真机未做。

### AS-74 忽略列表写坏后可以看出来并重置

状态：已实现。

- AS-74.1 忽略列表经配置写入：写成功后才换内存缓存。临时文件或改名失败时，原文件和缓存保持旧值。读失败时忽略页显示失败和重置，不显示成空列表。重置只在读失败时把坏文件改名为带时间的备份，然后按没有文件进入空列表；备份改名失败则不动文件。

来源：[r13-1](../../dev/reviews/2026-11-07-sixteen-lane/r13-apps-settings.md)。验收由 `IgnoreAppsConfigWriteTest` 覆盖。真机未做。

### AS-75 已忽略但未安装的应用仍可移除

状态：已实现。

- AS-75.1 目录已加载时，忽略页列出已忽略的键。已安装的显示应用信息；未安装的显示包名、用户号和未安装，可长按移除。键为空才显示「暂无忽略的应用」。没有自动删掉未安装的键。

来源：[r13-3](../../dev/reviews/2026-11-07-sixteen-lane/r13-apps-settings.md)。验收由 `IgnoredAppsPageTest` 覆盖。真机未做。

### AS-76 解析文件系统失败不擦掉已有引用

状态：已实现。

- AS-76.1 应用页只在解析得到非空文件系统、且原先没有引用时写入 `AppsViewModel.fileSystem`。解析抛错、结果为空或这次解析已经过期时，不把已有引用写成 null。没选分组标签时不发起解析。

来源：[r13-4](../../dev/reviews/2026-11-07-sixteen-lane/r13-apps-settings.md)。验收由 `AppsFileSystemResolveTest` 覆盖。真机未做。

### AS-77 压缩等级滑块显示收敛值，未拖动时保留原值

状态：已实现。

- AS-77.1 动作页的压缩等级滑块显示 1 到 9 的最近奇数；等距时取较小者。标签仍显示原值，不在这五档时显示未知。用户没拖动时保存原值，拖动之后保存滑块值。

来源：[r15-5](../../dev/reviews/2026-11-07-sixteen-lane/r15-launch-groups.md)。验收由 `CompressLevelTest` 覆盖。真机未做。

### AS-78 发布包不用调试密钥签名

状态：已实现。

- AS-78.1 四个发布签名值缺任何一个时，release 构建不签名，也不改用调试密钥。（人工验证）
  验收核对：AS-78.1，agent:main，2026-11-12。

来源：[r16-1](../../dev/reviews/2026-11-07-sixteen-lane/r16-build-tooling.md)。核对是阅读 `app/build.gradle.kts`：release 只在 `SNAPSHOT_RELEASE_STORE_FILE`、`SNAPSHOT_RELEASE_STORE_PASSWORD`、`SNAPSHOT_RELEASE_KEY_ALIAS`、`SNAPSHOT_RELEASE_KEY_PASSWORD` 都有值时使用 `release` 签名配置。证书指纹仍是占位说明，正式发布在登记真实 SHA-256 之前会在证书核对处失败。Gradle 未跑。
