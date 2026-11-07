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
- AS-02.2 删除存档后回收共享 APK 前，重新读取该包目录下的全部清单；任一清单缺失、读不到或解析失败时保留 APK。包目录的列表里没有 `apks`（列目录失败时得到空表）、条目刚列出却读成不存在，都按读不到处理；没有摘要的清单同时算作引用同版本的 `{size}` 和所有 `{size}-*`。清空全部存档时，重新列出的包目录必须仍含 `apks` 且只剩保留项，才删除 `apks/`。

来源：[r05-3](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-2、r10-3](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)。验收由 `SharedApksTest` 覆盖。

### AS-03 权限与 SSAID 的读写失败进入结果

状态：已实现。

- AS-03.1 备份时 SSAID 或权限读取失败，写进清单，不当成「没有」；单应用快照提示用户，实例备份与批量存档的提示见 [r11-2](../../dev/reviews/2026-11-06-architecture/r11-fix-integration.md)。
- AS-03.2 清单写明已保存权限时，`permissions.json` 缺失或损坏使恢复预检失败；没有这项记录的旧快照，缺文件或损坏都告警并跳过权限。
- AS-03.3 数据项全部恢复后先写恢复记录，再写回权限和 SSAID。SSAID 写回失败不阻止恢复记录，结果以告警提示用户；权限写回失败使恢复报失败，但恢复记录已写。

来源：[r05-4](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r10-1、r10-6](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)。验收由 `SnapshotSideStateTest`、`RestorePreflightTest`、`PermissionRestoreTest`、`RestoreCompletionOrderTest` 覆盖。

### AS-04 不提交空的数据归档

状态：已实现。

- AS-04.1 压缩时 FIFO 读端只在 tar 退出后读到结束，不因读端先于 tar 打开写端而得到空输出。
- AS-04.2 tar 输出少于 1024 字节时，这一项压缩失败，不进入完成状态。

来源：[r03-1](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md)、[r07-1](../../dev/reviews/2026-11-06-architecture/r07-fix-fifo.md)。`TarFifoTransferTest` 用真实 FIFO 覆盖 `relayTarFifo` 的编排和 1024 字节下限；`openHeldFifo` 打开的占位写端、读端关闭能唤醒阻塞读（取消路径）依赖 Android 的 `Os` / `ParcelFileDescriptor`，由 `provider/src/androidTest` 的仪器化测试或真机验收，落地前只经代码阅读。

### AS-05 同一应用的改写操作互斥，批处理锁必然释放

状态：已实现。

- AS-05.1 单次恢复、锁定切换、重命名与同一存档目录的快照、删除互斥；读写应用数据的操作（单次恢复、快照、实例备份与恢复）还与同一应用（同一用户下的同一包名）在任何分组里的这类操作互斥。包级锁经 `PackageOpGuard` 同时以存档目录和 `userId:packageName` 登记，只改存档目录的操作（删除、锁定、重命名、移动）只取目录键。单次操作进行中不能开始全局批处理。取不到锁时提示用户，提示区分「批处理进行中」和「单应用操作占用」，删除类操作被占用时不报删除失败。
- AS-05.2 批处理的协程被取消、抛错、正常结束，或作用域在协程开始前已取消时，全局批处理锁和逐项取的包级锁都会释放。

来源：[r05-1](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r04-1](../../dev/reviews/2026-11-06-architecture/r04-app-state.md)、[r09](../../dev/reviews/2026-11-06-architecture/r09-fix-locks.md)、[r11-1](../../dev/reviews/2026-11-06-architecture/r11-fix-integration.md)。`PackageOpGuardLockTest`、`GlobalBatchReleaseTest`、`SingleRestoreGuardTest`、`ArchiveMutationUiTest` 覆盖锁的取放、单次恢复的占用分支、删除被占用时的提示和批处理启动；分组批量存档的逐项释放链和 `SnapshotViewModel.endBatchOperation()` 的线程分支只经代码阅读和真机。

### AS-06 额外项目的路径只能落在允许域内

状态：已接受。

- AS-06.1 额外项目的恢复目标必须位于当前用户的共享存储（排除根、`Android` 四个容器目录本身，以及其他包的 `Android/data`、`Android/obb`）或本应用的 `/data/user/{u}/{pkg}`、`/data/user_de/{u}/{pkg}` 之内，且不是当前存档目录的祖先；越界时预检失败，不改写任何目标。
- AS-06.2 制作快照时，配置里越界的额外项目路径使该应用的快照在压缩前失败，提示写出项目名和路径。
- AS-06.3 编辑额外项目时越界路径不能保存，输入框显示原因。
- AS-06.4 恢复进度里额外项目一行显示目标路径。

设计见 [额外项目的路径允许域](../decisions/extra-item-restore-target.md)。验收计划：`ExtraItemTargetsTest`、`RestorePreflightTest`、`ExtraItemSnapshotGateTest`。

### AS-07 取消正在进行的恢复只有三种结束状态

状态：已接受。

- AS-07.1 改写起点（预检通过、强停之前）之前的任何取消使恢复中止，目标应用的 APK、数据、权限和 SSAID 不变，结果为「已取消，未改动」。
- AS-07.2 改写起点之后，协程取消不中断恢复，当前应用做完；普通取消只阻止下一个应用开始。
- AS-07.3 强制取消立即中断当前数据项，该项目标目录保持原样；剩余项、权限、SSAID 不恢复，不写恢复记录；结果列出已替换与未替换的项，批处理把它计入失败名单。
- AS-07.4 单次恢复、分组批量、时间线批量、实例恢复、外部切换实例的取消语义相同，都由 `ArchiveRestorer` 实现。

设计见 [取消正在进行的恢复](../decisions/restore-cancellation.md)。验收计划：`RestoreCancellationTest` 与批处理循环测试。
