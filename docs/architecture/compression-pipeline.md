---
title: "压缩管线架构"
type: architecture
status: active
updated: 2026-11-07
summary: "TAR+ZSTD 流式压缩；压缩使用 FIFO，恢复使用带错误通道的匿名管道"
---

# 压缩管线架构

## 概述

压缩管线将应用数据打包压缩为 `.tar.zst` 格式。TAR 与 ZSTD 的核心算法使用 JNI；压缩经 FIFO 流式传输，恢复经匿名管道传输，均不生成中间 TAR 文件。

## ZSTD 压缩流程（主路径）

```mermaid
graph LR
    A[应用数据目录] -->|createTarArchive| B[TAR stdout FIFO]
    B -->|FlowableStreamParallelCopier| C[ZstdOutputStream]
    C -->|ParcelFileDescriptor| D[.tar.zst 输出]
    E[stderr FIFO] -->|并行读取| F[诊断日志]
```

### 三阶段管线（`ZstdCompressor`）

**文件**：`provider/.../filesystem/compressors/zstd/ZstdCompressor.kt`

```
协程 1: TAR 打包
  └─ FileSystemImpl.createTarArchive()
       └─ Root 服务 callTarCli()（ProcessBuilder 启动 libtar-cli.so）
            └─ GNU tar → stdout FIFO

协程 2: stderr 读取
  └─ 从 stderr FIFO 读取 tar 诊断输出

协程 3: ZSTD 压缩
  └─ FlowableStreamParallelCopier 从 stdout FIFO 读取
       └─ ZstdOutputStream 压缩（可配置级别 1-19）
            └─ 输出到 ParcelFileDescriptor
```

### ZSTD 解压流程（`ZstdDecompressor`）

```
阶段 1: 打开压缩源文件 → ZstdInputStream → 匿名管道写端
阶段 2: extractTarFromFd() 经 AIDL 传递读端 → JNI dup2 到 stdin → GNU tar
```

恢复不再依赖 FIFO 两端阻塞 `open()` 的配对时序。源文件在启动消费端前打开；任一阶段失败都关闭管道并向上层传播失败，避免错误被吞掉后无限等待另一阶段。描述符由各进程按所有权关闭，tar 子进程结束后必须回收。目标目录的 root 清理失败时中止恢复，不能继续混合新旧文件。

### TAR 打包流程（`TarCompressor`）

```
1. 创建 stderr FIFO
2. 并发执行：
   - createTarArchive() → stdout（文件或 FIFO）
   - 读取 stderr FIFO
3. 报告完成（原始大小、压缩大小、MD5）
```

## 核心组件

### 文件遍历

**文件**：`io-nativefs/.../NativeFileSystem.kt` + `native-filesystem.cpp`

- POSIX `fts_open`/`fts_read`/`fts_close` 遍历目录
- `stat()` 查询 UID/GID
- 性能远超 Java 递归

### tar 进程的两条启动路径

两条路径都在 Root 进程启动同一个已解压的 `libtar-cli.so`（`useLegacyPackaging`，见构建指南），但启动方式和保证不同：

| | 压缩（打包） | 解压（恢复） |
|---|---|---|
| 入口 | `FileSystemImpl` 调 `rootService.callTarCli` | `FileSystemImpl` 调 `extractTarFromFd` / `extractTar` |
| 启动方式 | `FileSystemHandler.callTarCli` 用 Java `ProcessBuilder(tarCliCommand(...))`，标准流用 `Redirect.to(File)` 接到调用方给的路径（FIFO） | `TarJNI.callCliWithInputFd` / `callCli`（`io-tar/.../jni.cpp`）：`fork()`，子进程 `dup2()` 好 STDIN/STDOUT/STDERR 后 `execve` |
| 父进程死亡信号 | 有（AS-25.5）。`ProcessBuilder` 在 fork 与 exec 之间不能执行代码，所以 `callTarCli` 在环境变量 `SNAPSHOT_TAR_PARENT` 里写上 Root 进程 pid，`tar-cli.c` 在 `main` 之前读它、删掉它、`prctl(PR_SET_PDEATHSIG, SIGTERM)`，再比较 `getppid()`，对不上（父进程已死、变量不是正整数）就以 127 退出。这个信号在启动 tar 的线程退出时发出，`callTarCli` 在同一个 Binder 线程上 `waitFor()`，tar 结束前这个线程不会退出 | 子进程在 `fork` 后、`execve` 前 `prctl(PR_SET_PDEATHSIG, SIGTERM)` |
| 超时 | 没有。取消或读端失败时，app 关掉 FIFO 读端并调用 `stopTar(stdOut)`：Root 侧 `TarProcesses` 按 stdout 路径找到这个 tar，先 SIGTERM，2 秒后 SIGKILL，`callTarCli` 返回 `TAR_STOPPED`（-3）；`stopTar` 早于启动到达时拒绝那次启动（AS-25.2） | 没有 |
| 输入 | `pipeFile` 为空时是 `/dev/null` | 已打开的描述符（匿名管道）或文件路径 |
| 参数校验 | 启动前先过 `TarArgvValidator`（只收 `tar -cpf - …` 形状）、`RootArchiveSources`（每个成员按前面最后一个 `-C` 拼成绝对路径，原路径和 tar 实际打开的路径都要在解压允许域的并集或已安装 APK 之内，AS-06.7）和 `TarIoPaths`（`stdOut`、`stdErr` 只能是 FIFO 或尚不存在，`pipeFile` 只能是 FIFO 或普通文件，三者规范化后都在 Root 进程上下文的 `cacheDir` 内、本身不是符号链接）；被拒时不启动 tar，返回 `TAR_REJECTED`（-2），无法启动仍返回 -1 | `extractTarArgv` 固定为 `tar -xpf - -C <目标>`，同样过 `TarArgvValidator`；目标目录在建目录前后各经 `RootExtractTargets` 判断一次。解压完成后把临时目录换到目标位置的改名经 Root 侧 `moveExtracted`，源和目标同样要在允许域内（AS-06.8） |
| 调用方 | `SnapshotRootService.Impl.onTransact` 经 `RootCallers` 只接受本应用 uid，其他 uid 得到 `SecurityException` | 同左（`extractTar*` 也是 `ISnapShotRootService` 方法） |

app 进程在自己的缓存目录用 `createTempFile` 建 FIFO；libsu 按客户端用户建 Root 进程的包上下文，所以两边的 `cacheDir` 是同一个目录。参数规则的全文见 [Root 服务架构 · 安全隔离](root-service.md#安全隔离)，需求见 AS-13。校验与 `ProcessBuilder` 按路径打开之间有竞态窗口（缓存目录归 app uid 所有），这是已知残余。

改压缩侧的取消、退出码或标准流处理，要改 `FileSystemHandler.callTarCli` 与 `TarCliLaunch.kt`，改 `jni.cpp` 对压缩没有作用；父进程死亡信号在 `tar-cli.c`，环境变量名两边要一致。两条启动路径仍未收敛（压缩侧被信号结束时返回 `128+信号号`，JNI 路径返回 -1），原因见 [r03-5](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md) 落地记录。

### 任务契约与错误码

四个压缩器都经 `TaskRun`（`provider/.../filesystem/TaskRun.kt`）实现 `ITaskHandler`，`ArchiveMaker` 的清单与卸载两步经 app 侧的 `LocalTaskRun`。契约以 `ITaskHandler.aidl` 注释为准：`int start()` 阻塞到终态，返回 `CompressErrorCode`，至多执行一次；返回时恰好已有一次终态回调，`onError` 的错误码与返回值相同，终态之后不再有 `onProgress`；`cancel()` 让正在运行的 `start()` 返回 `ERR_CANCELLED`，取消优先于它引起的其他失败（tar 被 SIGPIPE 或 SIGTERM 结束的非零退出码不会盖过取消）。结果已经发布（压缩写完并交出 MD5、解压已替换目标）之后到达的取消不推翻结果。

压缩失败的归因：tar 自己失败时，错误码是 `ERR_TAR_FAILED`（Root 拒绝参数是 `ERR_ARGV_REJECTED`），错误文本带 tar stderr 的前 512 个字符；被 `stopTar` 结束的 tar 不算原因，这时报读端的错误（zstd 写失败是 `ERR_ZSTD_FAILED`）。解压一侧 Root 的 `extractTarFromFd` 返回 `TarExtractResult`（`api` 的 Parcelable，错误码加原因）：tar 非零退出或被信号结束是 `ERR_TAR_FAILED`，原因带退出码和 stderr 的前 512 个字符；目标不在允许域是 `ERR_ARGV_REJECTED`；管道读写、建目录等失败是 `ERR_IO`。两个解压器经 `requireExtracted` 把它变成任务的失败，`onError` 拿到同一个码和原因（AS-25.4）。调用方只看返回值；`state()` 已删除，调用方也不再轮询。

### ZSTD 压缩

**文件**：`io-zstd` 内嵌 zstd-jni

- `ZstdOutputStream` 流式压缩
- `ZstdInputStream` 流式解压
- 支持字典压缩（`ZstdDictCompress`）
- 压缩级别映射：用户级 1-9 → ZSTD 级 1-19（非线性）

### 高速流拷贝

**文件**：`provider/.../nota/io/StreamParallelCopier.java` + `FlowableStreamParallelCopier.kt`

- 读线程 + 写线程 + `ArrayBlockingQueue<DataItem>`
- 128KB 缓冲区
- 两线程均 `Thread.MAX_PRIORITY`
- `StateFlow<Progress>` 追踪字节数和速度（每秒更新）

## 压缩算法路由

**文件**：`provider/.../filesystem/FileCompressor.kt`

```
FileCompressor (IFileCompressor.Stub)
├─ compress() → 检测算法
│   ├─ .apk 文件 → TarCompressor（仅打包不压缩）
│   └─ 其他 → ZstdCompressor（TAR + ZSTD）
├─ compressMultiple() → 多源合并压缩
├─ decompress()
│   ├─ .zst → ZstdDecompressor
│   └─ .tar → TarDecompressor
└─ checkFileValid() → 大小 + MD5 校验
```

单源 TAR 打包区分源类型：目录使用 `-C <目录> .`；普通文件使用 `-C <父目录> -- <文件名>`。普通文件的目标替换与暂存目录由 app 恢复层管理。

## FIFO 管道使用

```kotlin
// 创建 FIFO
Os.mkfifo(path, 438 /* 0666 */)

// TAR 写入 stdout FIFO → ZSTD 从 stdout FIFO 读取
// TAR 写入 stderr FIFO → 并行读取诊断信息
```

FIFO 在没有写端时读取会立即返回 EOF，而 tar 打开写端的时刻晚于 app 打开读端。所以 `TarFifoTransfer` 打开两个读端后，app 自己再对每个 FIFO 打开一个占位写端（`BlockingFifo.openHeldFifo`），直到 tar 任务结束才关闭。这样消费端读到 EOF 时，tar 一定已经退出、退出码已经拿到。tar 打开写端前失败、消费端出错或任务被取消时，占位写端同样关闭，读端随之结束，不会挂起。

读端要用能真正关闭描述符的流（`ParcelFileDescriptor.AutoCloseInputStream`）：Android 上 `FileInputStream(FileDescriptor)` 的 `close()` 不关闭也不唤醒阻塞中的读。tar 的 stdout 少于 1024 字节时按失败处理，不交出空归档（AS-04）。

- **零中间文件**：TAR 输出直接流入 ZSTD 输入
- **内存效率**：流式处理，内存占用与文件大小无关
- **内核级传输**：管道传输，用户态零拷贝

## 性能设计

| 设计 | 收益 |
|------|------|
| JNI 原生 TAR/ZSTD | 避免 Java 字节操作开销 |
| FIFO 流式管线 | 零中间文件、低内存占用 |
| 并行流拷贝（双线程） | 充分利用 I/O 带宽 |
| 128KB 缓冲区 | 平衡内存和吞吐 |
| `Thread.MAX_PRIORITY` | 减少线程调度延迟 |
| FTS 遍历 | 比 Java 递归快数倍 |

## 相关模块

| 模块 | 职责 |
|------|------|
| [`io-tar`](../modules/io-tar/INDEX.md) | TAR 归档（内嵌 GNU tar） |
| [`io-zstd`](../modules/io-zstd/INDEX.md) | ZSTD 压缩（内嵌 zstd-jni） |
| [`io-nativefs`](../modules/io-nativefs/INDEX.md) | 文件遍历（FTS + stat） |
| [`provider`](../modules/provider/INDEX.md) | 管线编排、压缩器实现 |
| [`api`](../modules/api/INDEX.md) | `IFileCompressor`、`ICompressCallback` |
