# r07 复审：FIFO 修复

读了 `BlockingFifo.kt`、`TarFifoTransfer.kt` 的改动与新增的 `TarFifoTransferTest.kt`，以及调用方 `ZstdCompressor.kt`、`TarCompressor.kt`、`FileSystemImpl.kt` 的 `createTarArchive*`、root 侧 `FileSystemHandler.kt` 的 `callTarCli`、`StreamParallelCopier.java`、`FlowableStreamParallelCopier.kt`、`TaskCancellation.kt`，以及 `docs/architecture/compression-pipeline.md` 和 AS-04 需求条目。在 /tmp 做了两组实验：一是用本机 GNU tar 1.34 测空目录、只含空子目录、`--exclude` 排除全部内容、零字节文件和成员不存在时的输出，结果都是 10240 字节，所以 1024 字节下限不会误伤合法输出；二是用 python 按生产顺序在 6.8 内核上打开 FIFO，确认占位写端能让读端等到释放后才读到 EOF，并确认消费端提前断管后 root 的 O_RDWR 锚点加 O_WRONLY 写端仍会让 tar 收到 EPIPE。正常完成、tar 在打开写端前失败、消费端出错和取消这几条路径的编排都没有发现挂起或空归档，共 1 条问题。剩余风险：取消只在 tar 正在写时生效，tar 卡在读源文件（例如 FUSE 卡住）时 `callTarCli` 不返回，root 侧也不会主动结束 tar；这一点修复前就存在，而且 app 目前没有调用 `cancel()`（r03-2）。另外 `HeldFifo.close()` 可能被取消线程和工作线程同时调用，`ParcelFileDescriptor` 的 `mClosed` 检查不是原子的，理论上有极窄的重复关闭窗口。

## r07-1 测试绕过了 `openHeldFifo`，占位写端或可关闭读端被回退时测试仍会通过

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-06）

- 级别：P2
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/BlockingFifo.kt:29`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/BlockingFifo.kt:45`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/BlockingFifo.kt:54`、`provider/src/test/java/tiiehenry/android/snapshot/provider/filesystem/TarFifoTransferTest.kt:177`、`docs/requirements/snapshot-safety.md:40`
- 触发条件：有人把 `openHeldFifo` 改回不打开占位写端（例如占位换成空的 `Closeable`），或把 `openFifoReader` 改回 `FileInputStream(descriptor)`。这类回退不会让任何测试失败。原因是 `TarFifoTransferTest` 的 `held()` 自己用 JVM 的 `FileInputStream(path)` 和 `FileOutputStream(path)` 拼出 `HeldFifo`，生产代码 `BlockingFifo.kt` 里的三个函数在单测中一行都没有执行。JVM 的 `FileInputStream(path)` 拥有描述符，`close()` 真的会关掉它；而 Android 的 `FileInputStream(FileDescriptor)` 不会。在本机上实测：普通 Linux 下从别的线程 `close()` 一个正在阻塞读的 FIFO 描述符，既不会唤醒读线程，写端也收不到 EPIPE，因为阻塞中的 read 仍然引用着这个文件。所以取消和消费端出错后能否解除阻塞，完全取决于 Android 的 `ParcelFileDescriptor.close()` 是否经 `IoBridge.closeAndSignalBlockedThreads` 唤醒阻塞读。单测的「consumer failure」用例能过，是因为 stderr 读端在占位写端关闭后读到了 EOF，并没有验证关闭能唤醒读。
- 影响：AS-04.1 的核心是生产环境确实打开了占位写端，这一点只有代码阅读作为依据。需求条目写「验收由 `TarFifoTransferTest` 覆盖」，只把读端关闭行为列为需真机验证，等于把占位写端的打开路径也算成已验收。日后回退或改坏，r03-1 的空归档和挂起会在没有任何测试报警的情况下复发。取消路径（`ITaskHandler.cancel()` 在读线程阻塞时关闭读端）在 JVM 和设备上都没有测试。
- 修复方向：在已有的 `provider/src/androidTest` 下加仪器化测试，直接调用 `openHeldFifo`：一是写端晚到 200 毫秒并写入 1 MiB，释放占位写端前读端不结束，字节数一致；二是读线程阻塞时从另一线程调用 `HeldFifo.close()`，断言读线程在限定时间内抛出 IOException，另一个写端随后的写得到 EPIPE。同时把 `docs/requirements/snapshot-safety.md:40` 改成如实说明单测只覆盖 `relayTarFifo` 的编排，`BlockingFifo` 的覆盖靠仪器化测试或真机。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | `TarFifoTransferTest.kt:177-181` 的 `held()` 用 JVM `FileInputStream(path)` 加 `FileOutputStream(path)` 直接构造 `HeldFifo`，七个用例没有一处调用 `openHeldFifo`、`openFifoReader`、`openFifoPlaceholder`（`BlockingFifo.kt:29-67`）；这三个函数依赖 `android.system.Os` 和 `ParcelFileDescriptor`，在 JVM 单测里本来也跑不起来，所以「占位写端确实被打开」「读端 `close()` 能唤醒阻塞读」在当前测试里只能靠代码阅读。生产路径 `transferTarFifo`（`TarFifoTransfer.kt:54-55`）是唯一调用点。`provider/src/androidTest/.../filesystem/` 已有 `ReliablePipeTransferTest` 和 `TarPipeTestService`，加仪器化用例有现成位置。`docs/requirements/snapshot-safety.md:40` 写「验收由 `TarFifoTransferTest` 覆盖；读端在设备上的关闭行为需真机验证」，没有说明占位写端打开路径同样未经测试。作者说的 JVM 上 `close()` 不唤醒阻塞读、Android 靠 `IoBridge.closeAndSignalBlockedThreads` 的区别我同意，但它只说明取消路径为何无法在 JVM 验证，不改变判定。级别 P2 维持：不是运行时缺陷，是回归防线缺口。 |

**方案**

- 处置：需求措辞本轮修；仪器化测试列入真机验收（后续，和 r03-1 落地记录里已登记的「小目录与大于 64 KiB 目录打包加恢复、取消后无残留」一起做）。
- 本轮：`docs/requirements/snapshot-safety.md` AS-04 的验收说明改成「`TarFifoTransferTest` 用真实 FIFO 覆盖 `relayTarFifo` 的编排；`openHeldFifo` 的占位写端和读端关闭唤醒阻塞读依赖 Android 的 `Os` / `ParcelFileDescriptor`，由 `provider/src/androidTest` 的仪器化测试覆盖，落地前只经代码阅读」。
- 后续（仪器化，放 `provider/src/androidTest/java/tiiehenry/android/snapshot/provider/filesystem/BlockingFifoTest.kt`，不需 root）：用 `Os.mkfifo` 在 `context.cacheDir` 建 FIFO；用例一，`openHeldFifo` 后读线程立刻 `read()`，另一线程 200 ms 后 `Os.open(O_WRONLY)` 写 1 MiB 再关闭，然后 `release()`，断言读到的字节数等于 1 MiB 且读线程在 `release()` 之前没有收到 EOF；用例二，`openHeldFifo` 后读线程阻塞在 `read()`，主线程 `HeldFifo.close()`，断言读线程在 2 s 内抛 `IOException`，随后另一个 `O_WRONLY | O_NONBLOCK` 打开应得 `ENXIO`（没有读端），或打开成功后 `write` 得 `EPIPE`。两条都在验收编号 AS-04.1 下写明。
- 不采纳的部分：不把 `BlockingFifo` 再抽一层接口给 JVM 测试打桩。打桩后测的还是替身，和现状一样证明不了 Android 行为。

**落地**（agent:r10-fixer，2026-11-06）：只改了需求措辞。`docs/requirements/snapshot-safety.md` AS-04 的验收说明改为「`TarFifoTransferTest` 用真实 FIFO 覆盖 `relayTarFifo` 的编排和 1024 字节下限；`openHeldFifo` 打开的占位写端、读端关闭能唤醒阻塞读（取消路径）依赖 Android 的 `Os` / `ParcelFileDescriptor`，由 `provider/src/androidTest` 的仪器化测试或真机验收，落地前只经代码阅读」，来源加 r07-1。未做：`BlockingFifoTest` 仪器化测试（后续，按方案和 r03-1 的真机验收一起做）。