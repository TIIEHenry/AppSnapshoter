# r03 压缩管线与任务契约

读了 `IFileCompressor` / `ICompressCallback` / `ITaskHandler` 契约、`provider/.../filesystem/` 下四个压缩器与 `TaskCancellation`、`TarFifoTransfer`、`BlockingFifo`、`ReliablePipeTransfer`、`StreamParallelCopier`、root 侧 `FileSystemHandler` 的 tar 启动、`io-tar` 的 `jni.cpp` 与工作区未提交的 `io-tar/build.gradle.kts`，以及 `SnapshotCreator`、`GroupBatchArchiver`、`GroupBatchRestorer`、`TimelineBatchOperator`、`DataRestorer`、`ApkInstaller`、`InstanceStore` 等调用方；zstd 编解码仍在 app 进程（`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:35` 在 app 进程构造 `FileSystemImpl`），tar 在 root 进程。共 6 条，其中 4 条延续 2026-08 发现；`io-zstd`、`io-nativefs` 的 JNI 封装本轮没有新的架构问题。

## r03-1 压缩时 FIFO 读端若先于 tar 打开写端去读，会立即得到 EOF，任务可能以空归档报成功，或在 tar 写满管道后永久挂起

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P1
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/BlockingFifo.kt:12-25`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TarFifoTransfer.kt:46-47`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TarFifoTransfer.kt:56-81`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TarFifoTransfer.kt:85-87`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:105-119`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:199-229`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:255-266`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/tar/TarCompressor.kt:237-251`
- 现象：为消除 2026-08 发现 8 的 open 永久阻塞，`openFifoReader` 先以 `O_NONBLOCK` 打开读端再清掉该标志；`transferTarFifo` 在 app 进程打开 stdout、stderr 两个读端后，并发启动三件事：经 Binder 让 root 启动 tar、读 stderr、读 stdout 做 zstd。root 侧直到 `callTarCli` 里的 `openPipeAnchor` 才第一次打开写端。POSIX 规定 FIFO 没有写者时 `read()` 返回 0（EOF），清掉 `O_NONBLOCK` 不会让读端等待写者。在本机 6.8 内核上实测：读端先读立即返回空；写者随后打开、读端不再读时，写满 64 KiB 即阻塞。tar 一侧打开写端之前要先经过 `fileType()`（libsu-nio 的几次 Binder）、`callTarCli`（Binder）、`resolveTarCli` 和 `bindExecutable`；stdout 消费端之前只有一次 `openOutputStream` Binder，stderr 消费端一次都没有，所以读端先读是常见时序。读端拿到 EOF 后，`compressTarStream` 写出一个空 zstd 帧并正常返回，stderr 读到空串；读端描述符要到 `finally` 才关闭，tar 随后写入的数据没人读。归档小于管道容量时（小目录的 tar 输出只有 10 KiB 级），tar 退出码为 0，`finishCompress` 判为 DONE，`onDone` 交回空归档的大小和 MD5，meta 与文件自洽，提交前的 `RestorePreflight` 校验也会通过，备份数据实际丢失。归档大于 64 KiB 时，tar 阻塞在 write，`callTarCli` 的 Binder 调用不返回，`awaitAll` 永久等待；app 侧又没有人调用 `cancel()`（见 r03-2），任务无法解除。架构上的问题是：管线把“open 成功”当成“对端就绪”，EOF 同时表示“tar 已写完”和“tar 还没来”，消费端无法区分两者。
- 复发机制：管线没有“写端已就绪”的握手，也不在 EOF 时交叉核对 tar 是否已退出、退出码是否为 0；`finishCompress` 只看目标文件存在与否。任何让消费端早于生产端启动的命名 FIFO 路径都会再碰到这个问题。现有测试只有 `TaskCancellationTest` 的纯标志用例，没有用真实 FIFO 构造“写端晚到”的场景。
- 关联：新问题，由 2026-08 发现 8 / 加固计划 I2、D3 的部分落地引入。D3 要求的“open 不再阻塞”和“删除 exists 假检查”已落地（`BlockingFifo.kt` 与 root 侧锚定描述符），`FifoGuard` 和三场景单测没有做。

推测：此结构自 `f4038c1`（2026-10-25）起存在，2026-10-24 索引写明设备上的打包与恢复未跑。真机上出现的频率取决于两侧 Binder 时延，本路未在设备复现。恢复侧用 `ReliablePipeTransfer` 的匿名管道，两端在任一阶段启动前都已打开，不受影响。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | `BlockingFifo.kt:16-19` 以 O_RDONLY 加 O_NONBLOCK 打开后清掉标志，app 侧不持有任何写端，也没有读写方式打开的兜底；写端最早出现在 `FileSystemHandler.kt:108-109` 的 O_RDWR 锚点，而 `TarFifoTransfer.kt:57-80` 三个任务并发启动，`StreamParallelCopier.java:75-78` 读到 -1 即结束且不关读端。本机 6.8 内核用 python 按同样的打开顺序实测：无写端时 read 立即返回空；写端晚到时写满 65536 字节后阻塞；10240 字节能写完并正常关闭。空归档链条也成立：退出码 0 时 `FileSystemImpl.kt:232` 不抛，`TaskCancellation.kt:11-15` 只看文件存在，`ArchiveMaker.kt:540-555` 把 onDone 的大小和 MD5 写进 meta，`SnapshotCreator.kt:244-248` 与 `RestorePreflight.kt:60-65` 只比对 meta 与文件，没有大小下限；补充两点：stderr 读端前面没有任何 Binder，几乎必然先读到 EOF，并在 `ZstdCompressor.kt:244` 的 use 里被关掉，tar 之后写告警会收到 EPIPE 并以非零码退出；本机 GNU tar 1.34 解空输入报“不像 tar 归档”并退出 2，所以丢失要到恢复时才暴露。 |

**方案**

- 在 `TarFifoTransfer.kt:46-47` 打开两个读端之后，由 app 侧对两个 FIFO 各再打开一个占位写端（O_WRONLY 加 O_NONBLOCK；此时已有读者，不会得到 ENXIO），让读端在 tar 到来前阻塞而不是读到 EOF。占位写端在 `tarJob` 的 finally 里关闭（`callTarCli` 返回或抛错之后），`breakPipes()` 和外层 finally 也要关。要守住的不变量是：消费端看到 EOF 时，tar 一定已经退出，退出码也已经拿到。
- 加一道不依赖时序的兜底：合法的 GNU tar 输出至少是一个 10240 字节的记录。`consumeRelay` 统计读到的字节数，为 0 时按失败处理，不进入 `finishCompress` 的 DONE 分支；`TarCompressor.kt:237-244` 同样处理。
- 验收：用真实 mkfifo 构造两个时序（仪器化测试，或把 open 抽成可注入后写 JVM 测试）。一是写端晚到 200 毫秒并写入 1 MiB，断言消费端字节数一致；二是 `startTar` 在打开写端前就抛错，断言 `transferTarFifo` 在有限时间内带错返回。真机上对一个小目录、一个大于 64 KiB 的目录各跑一次打包加恢复。
- 与计划的关系：属于 [加固计划 I2](../../plans/2026-08-arch-hardening.md) 的范围，但 [加固计划 D3](../../plans/2026-08-arch-hardening.md) 第 1 点“读端 `O_NONBLOCK` open 立即成功后等数据”是同一个错误假设，实施 `FifoGuard` 前要改掉这句。上面的修法不依赖 `FifoGuard`，可以先交付。更彻底的做法是改用恢复侧已有的匿名管道（`ReliablePipeTransfer` 把 fd 交给 root），与 r03-5 的统一启动路径一起评估。

**落地**（agent:main，2026-11-06）：`BlockingFifo.openHeldFifo` 在读端打开后由 app 持有占位写端，tar 任务结束才关闭；读端改用 `ParcelFileDescriptor.AutoCloseInputStream`，`close()` 能真正关掉并唤醒阻塞读（原 `FileInputStream(FileDescriptor)` 不拥有描述符，`breakPipes()` 实际无效）；tar stdout 少于 1024 字节按失败处理。编排拆成可在 JVM 上测的 `relayTarFifo`，`TarFifoTransferTest` 用真实 FIFO 覆盖写端晚到、tar 先失败、0 字节、消费端出错。需求 AS-04。真机验收未做：小目录与大于 64 KiB 目录的打包加恢复、打包中取消后无残留 tar 进程和 fifo 描述符。加固计划 D3 第 1 点的错误假设仍待改（计划文件另有他人未提交改动，本轮未动）。

## r03-2 provider 侧的 `ITaskHandler.cancel()` 已能中断任务，但 app 里没有任何调用方，各处“强制取消”都要等当前项跑完

状态：已知。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P1
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TaskCancellation.kt:37-41`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:103-105`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdDecompressor.kt:33-34`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdDecompressor.kt:116-119`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:83`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:185-188`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:202`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:70-75`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:143-144`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:53-56`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:228-240`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:86-87`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:180-181`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:52-58`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:160-166`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:293-299`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:399`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:457-459`
- 现象：2026-10-24 r02-5 之后，四个压缩器的 `cancel()` 会关闭阻塞中的 FIFO、管道和输出流（`TaskCancellation`；`ZstdDecompressor` 用自带的 `cancelled` 与 `activePipe`），provider 这一半已经落地。但 `app/src/main/java` 里没有一处调用 `ITaskHandler.cancel()`。各调用方的实际行为：`SnapshotCreator` 只在两个任务之间检查 `isCanceled`；`GroupBatchArchiver` 把 `isForceCancelled` 当作 `SnapshotCreator` 的 `isCanceled` 传入，强制取消与普通取消的粒度相同；`GroupBatchRestorer` 的强制取消调用协程 `Job.cancel()`，而 `DataRestorer`、`ApkInstaller` 在协程里同步调用阻塞的 `task.start()`，协程取消要到下一个挂起点才生效，那时解压结果已经替换了目标目录；`TimelineBatchOperator` 三处 `isForceCancelled` 只写不读，强制取消按钮没有任何效果。结果是用户点强制取消后，正在打包或解压的大文件仍会跑完，provider 侧的取消实现在生产路径上是死代码。
- 复发机制：取消的真相分散在三处：契约里的 `cancel()`（无人调用）、调用方私有的 `AtomicBoolean`（4 个类共 6 对），以及协程 `Job`；没有任何代码把协程取消或会话标志桥接到当前的 `ITaskHandler`。provider 内部也有两套实现（`TaskCancellation` 与 `ZstdDecompressor` 自带标志），app 侧 `ArchiveMaker` 手写的三个 `ITaskHandler` 的 `isCancel` 从不读取。每新增一个批量入口，都会再造一对标志。
- 关联：对应 2026-08 发现 1 / 加固计划 I1、D1（`TaskSession` 未建）。2026-10-24 索引决定“沿用现有取消，不重写契约”，本条说明沿用的这条线在调用方一侧没有接上。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 已知 | 事实全部核实：`app/src/main/java` 里唯一的 `.cancel()` 是 `GroupBatchRestorer.kt:55` 对协程 Job 的调用；`TimelineBatchOperator.kt:53`、`TimelineBatchOperator.kt:161`、`TimelineBatchOperator.kt:294` 的 `isForceCancelled` 只在按钮回调里置位，从不读取；`DataRestorer.kt:86-87` 在协程里同步调用阻塞的 `start()`，而 `ZstdDecompressor.kt:91-101` 在 `start()` 内部就完成了目录替换。会话级取消入口、force 级中断当前 `ITaskHandler`、替换各处成对的 AtomicBoolean、`ArchiveMaker` 任务适配，均已由 [加固计划 D1](../../plans/2026-08-arch-hardening.md) 及其 Phase A 的 `TaskSession` 任务覆盖。`dev/reviews/2026-10-24/review-2026-10-24.md:43` 只决定那一轮不重写契约，并写明 `TaskSession` 仍是独立计划，没有作废该步骤。 |

**方案**

按 [加固计划 D1](../../plans/2026-08-arch-hardening.md) Phase A 的 `TaskSession` 任务实施。现行接线点是 `GroupBatchArchiver.kt:75`、`GroupBatchRestorer.kt:53-56`、`TimelineBatchOperator.kt:58`、`TimelineBatchOperator.kt:166`、`TimelineBatchOperator.kt:299`、`SnapshotCreator.kt:202`、`DataRestorer.kt:86` 和 `DataRestorer.kt:180`。`TaskSession` 只需持有当前 `ITaskHandler`，并在 force 时调用它的 `cancel()`；这一步可以先于 `int start()` 的契约改写单独交付。

**落地**（agent:cancel-fixer，2026-11-07）：恢复一侧接上了。新增 `app/.../archive/make/TaskSession.kt`（普通/强制两级标志加当前 handler，强制时对已附着的 handler 调 `cancel()`，附着时已是强制取消则立即中断）；`DataRestorer.restoreData`、`restoreExtraItem` 与 `ApkInstaller.installApks` 经 `session.startAttached(task)` 启动解压，`GroupBatchRestorer` 与 `TimelineBatchOperator` 的强制取消按钮改为 `session.cancel(force = true)`，不再用协程 `Job.cancel()`。解压被中断时 provider 不发布结果，该项目标保持原样，恢复以 `PartialRestoreException` 结束，语义见 [取消正在进行的恢复](../../../docs/decisions/restore-cancellation.md)。验收：`TaskSessionTest`、`RestoreCancellationTest`「force cancel interrupts the running item and leaves its target unchanged」（阻塞的假 `ITaskHandler`）。未完成：存档一侧 `GroupBatchArchiver.kt:75` 与 `SnapshotCreator.kt:202` 仍把强制取消当普通取消、只在任务之间生效，`ArchiveMaker` 手写 handler 也未接，随第 5 批 D1 余项处理；恢复侧真机验收（强制取消 2 秒内停止、目标目录内容和修改时间不变）未做。

**落地**（agent:task-contract-fixer，2026-11-07）：存档一侧接上了。`GroupBatchArchiver` 的 `isCancelled`、`isForceCancelled` 两个 `AtomicBoolean` 换成一个 `TaskSession`；`SnapshotCreator` 收 `session`，把 `session::startAttached` 交给 `SnapshotCommitter` 运行载荷任务，强制取消时当前压缩任务的 `cancel()` 被调用，provider 关 FIFO 并经 `stopTar` 结束 Root 侧 tar（见 r03-5 落地）。被中断的任务返回 `ERR_CANCELLED`，提交器在已强制取消时按 `Cancelled` 结束：未发布目录与暂存的共享 APK 清理，该应用不进成功或失败名单，`SnapshotCreator` 的压缩回调对 `ERR_CANCELLED` 不报错；写清单到发布之间到达的强制取消仍由提交器报「已取消」；发布之后不再检查（AS-14）。需求 AS-25.1，验收 `ArchiveForceCancelTest`（阻塞的假载荷任务被强制取消后 2 秒内返回 `Cancelled`，清单任务未运行，目录不留）、`CancelFlagSourceGuardTest`（app 主源码里名字含 cancel 的原子标志只在 `TaskSession` 与 `LocalTaskRun`）。`ArchiveMaker` 手写的两个 handler 改为 `LocalTaskRun`，见 r03-3 落地。未做真机验收：批量存档大应用时强制取消 2 秒内停止、Root 下没有残留 tar。

**落地**（agent:appinfo-fixer，2026-11-07）：强制取消的结果统一。`SnapshotCommitter` 在写清单、校验、发布三步之前检查取消时，不再抛 `SnapshotCommitException(CANCELLED)`，改抛私有的 `CancelledBeforePublish`，由 `commit` 接住返回 `SnapshotCommitOutcome.Cancelled`；`finally` 里照旧删待发布目录、回收本次移入 `apks/` 的新共享 APK。于是快照目录改名之前任何阶段（摘要、压缩、写清单、校验）到达的强制取消都按未创建处理，`SnapshotCreator` 对 `Cancelled` 不回调成功或失败，批量存档不计入任何名单；目录和清单改名之后不再检查，仍按 AS-14 算成功。`SnapshotCommitStage.CANCELLED` 和 `snapshotCommitFailureMessage` 里对应的分支删除。实例备份不传 `isCancelled`，不受影响。需求 AS-25.1 改写；测试 `SnapshotCommitterTest`「写清单后、校验后取消按未创建结束并回收新 APK」（替换原来断言 `CANCELLED` 阶段的用例）、「写清单任务结束时取消」，`ArchiveForceCancelTest`「写清单时强制取消与压缩时一样按未创建」。真机待验：批量存档时在某个应用压缩刚结束的瞬间点强制取消，该应用不出现在失败列表、包目录不留 `.snapshot-*.pending`。

## r03-3 任务契约的语义仍只靠约定：`start()` 阻塞且内部 `runBlocking`，终态经回调包装器间接写入，调用方用三种信号判断成败

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P2
- 代码：`api/src/main/aidl/tiiehenry/android/snapshot/task/ITaskHandler.aidl:3-8`、`api/src/main/java/tiiehenry/android/snapshot/fs/CompressState.kt:7-8`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:40-63`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:77`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:88-101`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:129-133`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:304-314`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdDecompressor.kt:40`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:54-58`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:143-146`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:87-94`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:72-80`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:99`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:202-205`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:271-272`
- 现象：2026-08 发现 2 的急性部分已修：压缩器用 `wrapStatefulCallback` 在 `onDone` / `onError` 时写终态，`SnapshotCreator` 的 `state()` 检查现在有效。但契约仍没有写明下面三条不变量，各实现和调用方各自理解。
  - `start()` 是否阻塞：四个实现都同步阻塞，并在内部 `runBlocking`；`DataRestorer`、`ApkInstaller` 仍按异步写了 `delay(100)` 轮询，循环体永远不会执行；`SnapshotCreator` 在 `Dispatchers.Default` 上调用它，一次压缩会占住一个 CPU 池线程几分钟。`FileSystemImpl` 的 `calculateSize`、`md5` 等仍用 `runBlocking` 包着本来就是同步的 AIDL 调用。
  - `start()` 返回时状态是否必为终态：压缩器的终态只在回调里写。第一次 `onError` 之前抛出的异常会让状态停在 `RUNNING` 并逃出 `start()`，例如 `ZstdCompressor.kt:129` 的 `getParent()` 在 libsu-nio 重连超时时会抛 `IllegalStateException`。`state` 是没有 `@Volatile` 的普通字段。取消没有独立的结果：`COMPRESS_STATE_CANCELED` 已定义，但没有任何实现设置它，取消与失败只能靠 “Compression cancelled” 这段文本区分。
  - 能否重入、回调顺序：只有 `ZstdDecompressor` 用 CAS 拒绝第二次 `start()`；`onProgress` 由每个任务新建的游离 `CoroutineScope(Dispatchers.Default)` 发出，取消是协作式的，可能在 `onDone` / `onError` 之后才到达调用方。
  调用方因此各自组合信号：`SnapshotCreator` 与 `InstanceStore` 看回调设置的 `failed` 标志加 `state()`，`DataRestorer` 轮询 `state()`，错误文本再走回调。
- 复发机制：AIDL 只有方法签名，没有文档化语义，也没有单测或 ADR 冻结。每个新实现（包括 app 侧 `ArchiveMaker` 手写的三个 `ITaskHandler`）和每个新调用方都会按自己的理解再写一遍。
- 关联：对应 2026-08 发现 2，以及杂项里的“阻塞压缩跑在 Dispatchers.Default”和“FileSystemImpl 同步方法内 runBlocking” / 加固计划 D1（`int start()`、删除 `state()`、ADR 002 均未做）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | `ITaskHandler.aidl:3-8` 没有任何语义说明；`ZstdCompressor.kt:77` 的 state 是普通字段，只经 `ZstdCompressor.kt:40-63` 的回调包装写终态；`COMPRESS_STATE_CANCELED` 全仓没有设置点；`DataRestorer.kt:89-93` 与 `ApkInstaller.kt:74-78` 的轮询排在同步 `start()` 之后，循环体进不去。一处小出入：`ZstdCompressor.kt:129` 的 `getParent` 经 `FileSystemProviderImpl.kt:119-131` 的 `awaitManager`，等待超时抛的是 TimeoutException，连接中断开才抛 IllegalStateException，“异常逃出 `start()`、状态停在 RUNNING”的结论不变。同步语义、删除 `state()`、至多调用一次和 ADR 已在 [加固计划 D1](../../plans/2026-08-arch-hardening.md)，`Dispatchers.Default` 改 IO 在 Phase E；`ZstdCompressor.kt:304-314` 只协作式取消游离的进度协程，`onProgress` 可能晚于终态到达，这一点以及 `FileSystemImpl.kt:54-58`、`FileSystemImpl.kt:143-146` 的 `runBlocking` 计划都没有覆盖，所以判成立。 |

**方案**

- 已在计划：[加固计划 D1](../../plans/2026-08-arch-hardening.md) 的 `int start()`、删除 `state()`、至多调用一次、ADR 002，以及删除 `DataRestorer`、`ApkInstaller` 的死轮询；Phase E 把 `SnapshotCreator` 改到 `Dispatchers.IO`。这些不重复立项。
- 新增小步一：`compressTarStream` 返回前先等进度协程结束（例如在 finally 里改用 `cancelAndJoin`，或改由 copier 线程同步上报进度），保证 `onDone` 和 `onError` 之后不再有 `onProgress`；把这条回调顺序写进 ADR 002。
- 新增小步二：在 D1 落地之前，四个压缩器的 `start()` 外层加 catch，任何逃逸异常都先写 ERROR、再回调一次 `onError`，state 加 `@Volatile`。D1 落地后，这层并入返回码。
- `FileSystemImpl` 里包着同步 AIDL 调用的 `runBlocking` 只是噪声，随上述改动顺手删除，不单列任务。
- 验收：provider 单测用假 `IFileSystem` 让 `getParent` 抛异常，断言 state 为 ERROR，且 `onError` 只调用一次；再用计数回调断言终态之后没有进度回调。

**落地**（agent:task-contract-fixer，2026-11-07）：随加固第二期第 5 批 D1 余项一起落地，契约写进 `ITaskHandler.aidl` 注释：`int start()` 阻塞到终态并返回 `CompressErrorCode`，至多执行一次（第二次返回 `ERR_ALREADY_STARTED`、无回调）；返回时恰好已有一次终态回调，`onError(code, msg)` 的码与返回值相同；`onDone` 抛错时任务失败、随后回调一次 `onError`；`cancel()` 让运行中的 `start()` 返回 `ERR_CANCELLED`，取消优先于它引起的失败，结果已发布后的取消不推翻结果。`state()` 删除，`CompressState` 删除。四个压缩器都经 provider 的 `TaskRun`，小步二（逃逸异常写终态、只回调一次）因此不再需要单独的 catch；小步一两边都做了：`TaskRun` 在终态之后丢弃 `onStart`/`onProgress`，`compressTarStream` 返回前 `cancelAndJoin` 进度协程。`ZstdDecompressor` 的私有取消标志与 `activePipe` 换成 `TaskCancellation`。`DataRestorer` 两处、`ApkInstaller` 的死轮询删除，`InstanceStore` 与 `SnapshotCommitter` 只看返回码。`FileSystemImpl` 里的 `runBlocking` 未动。验收 `TaskRunTest`（逃逸异常只得到一次 `ERR_IO` 的 `onError`、终态后无进度、重复启动、取消优先、`onDone` 抛错）。

## r03-4 压缩管线的失败原因在跨层时丢失：root 侧失败折成 `-1` 或 `false`，tar stderr 只进日志，错误文本经异步回调与同步结果赛跑

状态：收窄。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P1
- 代码：`api/src/main/aidl/tiiehenry/android/snapshot/file/ICompressCallback.aidl:6-7`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:105`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:123-125`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:261-284`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:296-300`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:229-236`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:273-280`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:53`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:242-249`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdCompressor.kt:262-266`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdDecompressor.kt:79-81`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/tar/TarDecompressor.kt:156-160`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:164-178`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:203-209`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:361-367`
- 现象：
  - root 侧 `callTarCli` 在“找不到可执行的 `libtar-cli.so`”和“启动或等待时抛异常”两种情况下都返回 `-1`，和 tar 自己的退出码共用一个 `int`；app 侧只把它拼成 “Tar command failed with exit code: -1”。
  - 压缩时 app 侧读到了 stderr FIFO 的内容，却只用 `Log.i` 打出，不进错误消息；解压时 root 把 stderr 写进 root 进程日志后只返回 `false`，app 侧只剩 “Tar extraction failed”。
  - `fileSystem.md5()` 失败返回 `null`，被直接传给 `onDone`；包装器的 Kotlin 覆写把 `md5` 声明为非空，参数断言抛出 NPE，再被 `catch` 转成 `onError`，用户看到的是 Kotlin 参数断言文本，而不是“MD5 计算失败”（app 的 release 未开启混淆，断言不会被去掉）。
  - `SnapshotCreator` 的回调 `onError` 只同步设置 `failed`，错误文本经 `viewModelScope.launch(Dispatchers.Main)` 异步写入 `errorMessage`。`start()` 返回后，`failAndAbort` 立即在后台线程读 `errorMessage`，常常还是 `null`，于是交给 `GroupBatchArchiver` 失败列表的是 “task data failed (state=-1)” 这类通用文本。
- 复发机制：契约层没有错误类别通道（`onError(String)`、`void start()`、`int state()`），每层只能把原因降级成布尔值、`-1`、`null` 或字符串，同步结果与错误文本还走两条线程路径。新增任何失败点都只能在这几种降级里选一种。
- 关联：对应 2026-08 发现 7 / 加固计划 I3、D2（`CompressErrorCode`、`onError(int, String)`、tar stderr 透传均未做）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 收窄 | 前三点属实：`FileSystemHandler.kt:105` 与 `FileSystemHandler.kt:123-125` 两种失败都返回 -1；`ZstdCompressor.kt:242-249` 的 stderr 只进 `Log.i`；`FileSystemHandler.kt:296-300` 解压失败只返回 false；`FileSystemImpl.kt:143-146` 的 md5 可能为 null，而 `ZstdCompressor.kt:53` 的覆写把它声明为非空，`app/build.gradle.kts:26` 也未开混淆。第四点不成立：`SnapshotCreator.kt:164-170` 的 `failAndAbort` 在 `withContext(Dispatchers.Main)` 里重新读取 `errorMessage`，而 `SnapshotCreator.kt:361-367` 的 `onError` 在 `start()` 返回前就把写入投递到同一主线程队列，会按投递顺序先执行，所以对话框和交给 `GroupBatchArchiver` 的异常拿到的是真实错误文本，通用文本只出现在 `SnapshotCreator.kt:165` 的日志里。建议级别改为 P2：剩下的是诊断信息丢失，失败仍会判为失败；与 r02-1、r05-5 部分重叠。 |

**方案**

- 已在计划：[加固计划 D2](../../plans/2026-08-arch-hardening.md) 的 `CompressErrorCode`、`onError(int, String)`、`callTarCli` 与 `extractTar` 带出 stderr、`FileSystemHandler` 失败必打日志，覆盖 -1 折叠和 stderr 丢失两点，验收沿用计划的 I3。
- 新增小步：md5 为 null 时，在 `ZstdCompressor.kt:265` 和 `TarCompressor.kt:250` 显式回调 `onError("MD5 calculation failed")`，并把包装器和各回调覆写里的 `md5` 参数改为 `String?`。D2 落地后映射为 `ERR_IO`；这一步可以独立交付。
- D2 落地前的过渡：`callTarCli` 对“找不到可执行文件”和“启动异常”分别使用不同的负值并记录原因，避免与 tar 退出码混淆。
- 验收：provider 单测让假 `IFileSystem.md5` 返回 null，断言 `onError` 文本提到 MD5，且没有 Kotlin 参数断言文本。

**落地**（agent:task-contract-fixer，2026-11-07）：随 D2 部分落地。压缩侧 -1 不再与退出码混用：`callTarCli` 的 -1、-2、-3 与非零退出码分别映射为 `ERR_TAR_FAILED`（「tar could not run」）、`ERR_ARGV_REJECTED`、「tar 被停止」和 `ERR_TAR_FAILED`（带退出码）；tar 自己失败时错误文本附 stderr 前 512 个字符（读到多少带多少）。md5 为 null 时报 `ERR_IO`「MD5 calculation failed」，不再进入 `onDone`。解压侧未改：`extractTarFromFd` 仍只回布尔，失败统一是 `ERR_TAR_FAILED`「Tar extraction failed」，stderr 只在 Root 日志里；`FileSystemHandler` 其余失败路径的日志未逐条补。需求 AS-25.3，验收 `TaskRunTest` 的两条 `tarCompressFailure` 用例。

**落地**（agent:tar-fixer，2026-11-07）：解压一侧补齐（旧计划 I3 的单元层面）。`api` 新增 Parcelable `TarExtractResult(code, message)`；`ISnapShotRootService.extractTarFromFd` 与 `IFileSystem.extractTarFromFd` 改为返回它。Root 侧 `extractTarCommand` 读出 tar 的 stderr 后经 `tarExtractResult` 映射：非零退出是 `ERR_TAR_FAILED`「tar exited with code N: <stderr 前 512 字符>」，JNI 的 -1（没能启动、被信号结束或输出改名失败）是 `ERR_TAR_FAILED`「tar could not run or was killed」；目标不在允许域（`RootExtractTargets`、`extractTarArgv` 抛 `IllegalArgumentException`）是 `ERR_ARGV_REJECTED`；建目录、读尾部填充等其他异常是 `ERR_IO`。两个解压器经 `requireExtracted` 抛出同码同文的 `CompressFailure`，`TaskRun` 交给 `onError`，取消仍优先。`extractTar(tarFifo, …)` 现网无调用，仍回布尔。需求 AS-25.4，验收 `TarExtractResultsTest`（8 条：退出码与 stderr 摘要、512 字符截断、-1、目标被拒、三种结果经 `TaskRun` 原样到 `onError`、成功不失败、取消优先）。未做真机：人为让恢复时 tar 失败（例如目标分区写满），确认提示里有 stderr。

## r03-5 压缩侧 tar 由 root 进程的 `ProcessBuilder` 启动，绕开了 JNI fork 路径的保证，也没有超时或从 app 侧结束 tar 的通道

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P2
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:99-131`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:133-145`、`io-tar/src/main/jni/jni.cpp:204-233`、`io-tar/src/main/jni/jni.cpp:313-322`、`io-tar/src/main/jni/jni.cpp:351-360`、`io-tar/src/main/jni/jni.cpp:374-385`、`io-tar/src/main/kotlin/tiiehenry/android/compress/zstd/TarJNI.kt:15-18`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TarFifoTransfer.kt:16-21`、`docs/architecture/compression-pipeline.md:30-33`、`docs/architecture/compression-pipeline.md:76-81`
- 现象：同一个 `libtar-cli.so` 现在有两条启动路径。解压走 `TarJNI.callCliWithInputFd`：JNI `fork` 加 `execve`，子进程设置 `PR_SET_PDEATHSIG`，关闭 3 以上的描述符，被信号结束时返回 `-1`，输出先写临时文件、零退出后再 rename。压缩走 `FileSystemHandler.callTarCli` 里的 Java `ProcessBuilder`，原因是 JNI 路径会在 stdout 所在目录建临时文件再 rename 到该路径，对 FIFO 来说等于把它换成普通文件。两条路径的语义因此分叉：`ProcessBuilder` 子进程没有父进程死亡信号；被信号结束时返回 `128+信号号`（取消引发 SIGPIPE 时是 141），JNI 路径返回 `-1`；`process.waitFor()` 没有超时，`destroy()` 只在异常分支执行。取消只靠“关闭 FIFO 读端，让 tar 下一次 write 失败”，`TarFifoTransfer.kt:16-21` 的注释写明了这个前提。如果 tar 正阻塞在读源文件上（例如 `/storage/emulated` 下 FUSE 上的 media、obb 停顿）而不写输出，它收不到 EPIPE，`callTarCli` 的 Binder 调用不返回，`awaitAll` 等待的 `tarJob` 无法取消，`start()` 也就不返回；app 侧没有 pid、任务 id 或终止接口能结束 root 里的 tar。`callTarCli` 还调用 `TarJNI.bindExecutable`，只为设置一个这条路径用不到的全局变量。文档仍写压缩经 `TarJNI.callCli()` fork 子进程。
- 复发机制：“在 root 里运行 tar”没有单一实现和单一契约。2026-10-24 r06-1 到 r06-4 对 JNI 路径的加固（描述符卫生、子进程只做异步信号安全操作、输出原子替换）不会自动作用到 `ProcessBuilder` 路径，反过来也一样。I2 要求的“有限时间内退出”只在 tar 会继续写输出时成立。
- 关联：对应 2026-08 发现 8 / 加固计划 I2、D3 的剩余部分（没有超时，没有终止通道）；两条启动路径分叉是新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | `FileSystemHandler.kt:113-120` 用 `ProcessBuilder` 启动 tar，`waitFor()` 没有超时，`FileSystemHandler.kt:126-129` 的 `destroy()` 只在没有正常结束时执行；`PR_SET_PDEATHSIG` 和描述符清理只在 JNI 路径 `jni.cpp:351-360` 里，那条路径被信号结束时按 `jni.cpp:374-385` 返回 -1。`TarFifoTransfer.kt:16-21` 写明取消依赖 tar 的下一次 write，tar 阻塞在读源上时，app 没有任何结束它的通道；`docs/architecture/compression-pipeline.md:30-33` 仍写压缩走 `TarJNI.callCli()`，`FileSystemHandler.kt:143` 的 `bindExecutable` 在这条路径上用不到。[加固计划 I2](../../plans/2026-08-arch-hardening.md) 的不变量在 D3 里只落成 open 超时和 unblock，不覆盖读源阻塞和终止通道，两条启动路径分叉也是新问题；文档侧见 r06-3。 |

**方案**

- 最小一步：root 侧给每次 `callTarCli` 分配一个令牌，登记 `Process`；`ISnapShotRootService` 新增按令牌结束 tar 的方法（先 `destroy`，超时再 `destroyForcibly`）。app 侧在 `TaskCancellation.track` 里调用它，这样即使 tar 不再写输出，取消也能在有限时间内生效。
- 退出码对齐：两条启动路径被信号结束时统一成同一种结果。随 [加固计划 D2](../../plans/2026-08-arch-hardening.md) 映射为 `ERR_CANCELLED` 或 `ERR_TAR_FAILED`，取消优先于退出码，与计划风险表一致。
- 收敛启动路径：JNI 增加“stdout 和 stderr 直接用调用方给的 fd、不建临时文件”的入口，压缩侧改传匿名管道 fd，`ProcessBuilder` 路径随之删除，一次拿回 `PR_SET_PDEATHSIG` 和描述符卫生。这一步与 r03-1 的匿名管道替代修法合并评估，删除多余的 `bindExecutable` 调用，并同步 `docs/architecture/compression-pipeline.md`（r06-3）。
- 验收：仪器化测试发起一次大目录压缩，中途取消，断言 `start()` 在 2 秒内返回，且 root 进程下没有残留的 `libtar-cli.so` 子进程。

**落地**（agent:task-contract-fixer，2026-11-07）：只做了最小一步和退出码对齐。令牌用压缩侧 stdout 的 FIFO 路径（每个任务唯一，app 调 `createTarArchive` 前就知道，不必改 `callTarCli` 签名）；Root 侧 `TarProcesses` 按它登记 `Process`，新增的 `ISnapShotRootService.stopTar(stdOut)` 先 `destroy`，2 秒后在守护线程上 `destroyForcibly`，调用本身立即返回；stop 早于启动到达时记下（最多 64 条），随后的 `callTarCli` 不再等待 tar 而返回 `TAR_STOPPED`（-3）。app 侧 `IFileSystem.stopTar` 转发；`relayTarFifo` 在取消和读端（stdout 消费或 stderr 读取）失败时都关 FIFO 并调用它，所以 tar 阻塞在读源、不再写输出时，`start()` 也会在有限时间内返回。退出码：`requireTarSucceeded` 把 -2 映射为 `ERR_ARGV_REJECTED`、-1 与非零退出码为 `ERR_TAR_FAILED`、-3 为「tar 被停止」，后者不当作失败原因，取消时一律 `ERR_CANCELLED`。需求 AS-25.2，验收 `TarProcessesTest`（真实子进程：stop 结束不写输出的进程、忽略 SIGTERM 的进程在宽限期后被杀、早到的 stop 拒绝启动、正常结束不算被停止）、`TaskContractInvariantTest`（真实 FIFO：取消运行中的任务 2 秒内 `ERR_CANCELLED` 且调用了 stop，读端失败时不写输出的 tar 被 stop）。未做：收敛启动路径（JNI 直接用 fd、删 `ProcessBuilder`、去掉多余的 `bindExecutable`），压缩侧仍没有 `PR_SET_PDEATHSIG`；方案里的仪器化验收（大目录压缩中途取消、2 秒内返回、Root 下无残留 `libtar-cli.so`）未做。

**落地**（agent:tar-fixer，2026-11-07）：压缩侧补上父进程死亡信号，启动路径仍未收敛。

- 做法：`ProcessBuilder` 在 fork 与 exec 之间不能执行代码，所以把检查放进 tar 自己。`FileSystemHandler.callTarCli` 在环境变量 `SNAPSHOT_TAR_PARENT`（`TarCliLaunch.kt` 的 `TAR_PARENT_ENV`）里写上 Root 进程 pid；`io-tar/src/main/jni/tar-cli.c` 加一个 `__attribute__((constructor))`，在 GNU tar 的 `main` 之前读出并 `unsetenv`，`prctl(PR_SET_PDEATHSIG, SIGTERM)`，再比较 `getppid()`，与记下的 pid 不同（父进程已死，被 init 或 Magisk、KernelSU 的 subreaper 收养）或变量不是正整数时 `_exit(127)`。解压路径不设这个变量，行为不变。父进程死亡信号在 fork 它的线程退出时发出；`callTarCli` 在同一个 Binder 线程上 `waitFor()` 到 tar 结束，这个线程不会先退出。需求 AS-25.5。
- 测试：`TarCliParentDeathTest`（4 条，用本机 `cc` 把 `tar-cli.c` 和一个替身 `main` 编成可执行文件：带变量启动后用 SIGKILL 杀掉父 shell，子进程 3 秒内退出；不带变量时子进程存活，作为对照；以测试 JVM 为父进程正常运行且看不到变量；变量是 `1`、`0`、`-5`、`abc`、`12x`、空串时以 127 退出且 `main` 没有运行）。没有 `cc` 或不是 Linux 时跳过。`:app:assembleDebug` 用 NDK 25.2.9519653 编译通过。
- 未做：JNI 直接用调用方给的 fd 启动 tar、删掉 `ProcessBuilder` 与多余的 `bindExecutable`。原因：`TarProcesses` 的 stop 令牌和 SIGTERM/SIGKILL 宽限都建立在 `java.lang.Process` 上，JNI 的 `runTar` 在同一次调用里阻塞 `waitpid`、不交出 pid，换路径要新增「启动返回 pid、单独等待、按 pid 结束」三个 native 入口，并重写 `TarProcessesTest` 的真实进程用例和退出码映射（JNI 被信号结束是 -1，`ProcessBuilder` 是 `128+信号号`）。本轮父进程死亡信号已经由 `tar-cli.c` 补上，剩下的差异是两套启动实现和被信号结束时的退出码不同，收益不抵改动量，留到 r03-1 的匿名管道替代方案一起评估。
- 未做真机：杀掉 Root 服务进程（`kill -9` 其 pid）时正在压缩的 `libtar-cli.so` 随之退出、压缩任务以失败返回。

## r03-6 未提交的 `stageTarCli` 从 CMake 中间目录把 tar 可执行文件拷进源码树，但任务图不依赖 CMake 构建，干净构建会打出缺失或过期的 `libtar-cli.so`

状态：收窄。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P1
- 代码：`io-tar/build.gradle.kts:51-55`、`io-tar/build.gradle.kts:61-75`、`io-tar/build.gradle.kts:77-81`、`io-tar/src/main/jni/CMakeLists.txt:331-342`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:105`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:133-145`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TarCliLaunch.kt:22-26`
- 现象：工作区里别人未提交的改动注册了 `stageTarCli`：在执行阶段遍历 `build/intermediates/cxx`，把名为 `tar-cli` 的文件拷成 `src/main/jniLibs/<abi>/libtar-cli.so`，并让所有 `merge*JniLibFolders` 依赖它。这里有三处结构问题。
  - 顺序：`stageTarCli` 没有声明依赖任何 CMake 任务。`./gradlew :io-tar:mergeDebugJniLibFolders :io-tar:mergeReleaseJniLibFolders --dry-run --offline` 的任务图里只有 `preBuild`、`stageTarCli` 和两个 merge 任务，没有 `buildCMake*` 或 `externalNativeBuild*`。干净构建时它在 CMake 产出之前运行，什么也拷不到；有旧产物时拷的是上一次构建的二进制。
  - 变体：它遍历 `cxx/` 下所有子目录，`Debug` 与 `RelWithDebInfo` 的 `tar-cli` 会写进同一个 `jniLibs/<abi>/`，后写的覆盖先写的，debug 与 release APK 都可能装进另一个变体的二进制。
  - 产物进源码树：`io-tar/src/main/jniLibs/` 没有被 `.gitignore` 忽略，现在作为未跟踪目录存在；一旦提交，仓库就带着可能与源码不一致的预编译 root 可执行文件。任务没有声明输入输出，又写了 `upToDateWhen { false }`，每次构建都会执行。
  这个二进制是 root 进程打包与解压唯一执行的程序。缺失时 `resolveTarCli()` 返回 `null`，`callTarCli` 返回 `-1`，用户只看到 “exit code: -1”（见 r03-4），故障从构建期推迟到了设备运行期。
- 复发机制：按改动里的注释，AGP 只收集 `add_library(SHARED)` 的产物，可执行文件要进 APK 只能靠 Gradle 侧另写胶水；构建里没有“APK 中必须有可执行的 `libtar-cli.so`”这样的检查，回归只能在设备上发现。`docs/guides/getting-started/build.md` 只写了 `useLegacyPackaging`，没有写可执行文件如何进入 APK。
- 关联：新问题（工作区未提交改动引入的结构变化）。

推测：作者可能会在提交前补上依赖。CMake 已有一条 `POST_BUILD` 把 `tar-cli` 拷成 `tar-jni` 同目录下的 `libtar-cli.so`，但当前 `io-tar/build/intermediates/cxx/` 下只找到 `tar-cli`、没有这份拷贝，这条规则是否生效、是否会被 AGP 收集，本路没有核实。当前只有 `Debug` 目录下有 `tar-cli`，变体覆盖要等两种变体都构建过才会出现。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 收窄 | 以下几点属实：`io-tar/build.gradle.kts:61-75` 的 `stageTarCli` 没有依赖任何 CMake 任务，单跑 `./gradlew :io-tar:mergeDebugJniLibFolders :io-tar:mergeReleaseJniLibFolders --dry-run --offline` 时计划里只有 preBuild、stageTarCli 和两个 merge 任务；`io-tar/build.gradle.kts:66-73` 把各变体的 `tar-cli` 写进同一个 `jniLibs/<abi>/`；`upToDateWhen { false }` 和未被忽略的 `io-tar/src/main/jniLibs/` 也属实；`io-tar/build/intermediates/cxx/` 下确实没有 POST_BUILD 应产出的 `libtar-cli.so`。“干净构建会打出缺失的二进制”在常规入口上不成立：`:app:assembleDebug` 与 `:app:assembleRelease` 的 dry-run 里，`buildCMakeDebug` 和 `buildCMakeRelWithDebInfo` 都排在 `stageTarCli` 之前（`mergeNativeLibs` 同时依赖两者），所以干净的完整构建会拷到本次产物。缺失只在单跑 merge 任务时、或这一未声明的顺序变化时出现，过期主要来自另一变体的残留覆盖；建议级别改为 P2，因为改动尚未提交，常规完整构建目前能拿到新产物。 |

**方案**

- 产物不再写进源码树：按变体注册 staging 任务（例如在 `androidComponents.onVariants` 里注册），每个变体只从自己的 `buildCMake<变体>` 产物取 `tar-cli`。对应的 CMake 任务要声明为 `dependsOn`，输入输出也要声明，输出放 `build/` 下，经变体的 jniLibs 生成目录接入，同时去掉 `upToDateWhen { false }` 和按任务名匹配的 `afterEvaluate`。
- 提交前删除未跟踪的 `io-tar/src/main/jniLibs/`，或至少把它加入忽略列表，避免把可能与源码不一致的 root 可执行文件提交进仓库。
- 构建期守护：在 app 打包后加一个校验任务，确认 APK 里每个 ABI 都有非空的 `lib/<abi>/libtar-cli.so`，缺失即构建失败，不把问题推迟到设备上的 “exit code: -1”。
- `docs/guides/getting-started/build.md` 补写可执行文件进入 APK 的方式。加固计划里没有对应条目，属新增。

**落地**（agent:workspace-fixer，2026-11-06）：没有按方案注册逐变体的 staging 任务，改为从根上去掉 Gradle 胶水。核对 `.cxx/*/android_gradle_build.json` 发现，当前配置下 AGP 的原生构建模型已经列出 `tar-cli` 并会构建它，只因产物名不以 `.so` 结尾而不打包（`RelWithDebInfo` 目录里没有 `tar-cli`，是添加该目标之前留下的旧配置）。`CMakeLists.txt` 把 `tar-cli` 的 `OUTPUT_NAME` 设为 `libtar-cli.so`，删掉 POST_BUILD 拷贝；`io-tar/build.gradle.kts` 去掉 `stageTarCli`、`afterEvaluate` 和 `jniLibs.srcDir`，回到与 `HEAD` 相同；删除未跟踪的 `io-tar/src/main/jniLibs/`。验证：删掉 `io-tar/build` 与 `io-tar/.cxx` 后 `:app:assembleDebug` 通过，两个 ABI 的 debug APK 里都有 `lib/<abi>/libtar-cli.so`（`file` 显示 PIE executable）；release 侧的 `RelWithDebInfo` 产物（与 debug 大小不同）进入了 `:app` 的 `mergeReleaseNativeLibs` 和 `stripReleaseDebugSymbols` 输出。2026-11-07 补跑 `:app:assembleRelease` 通过，两个 ABI 的 release APK 里都有 `lib/<abi>/libtar-cli.so`（PIE executable），与 debug 产物的 md5 不同。构建期 APK 校验任务没有加：顺序和变体串用这两个失败方式已随拷贝任务一起消失，剩下的风险只有将来改目标名，已写进构建指南。
