# AppSnapshoter 设计哲学

> 本文档描述项目的核心设计理念和取舍原则，供开发者理解"为什么这样做"。

## 核心原则

### 1. 原生性能优先

快照/恢复是性能敏感操作，用户期望"秒级完成"。为此：
- TAR 打包用 C 实现（内嵌 GNU tar），非 Java 归档库
- ZSTD 压缩用 C 实现（内嵌 zstd-jni），非 Java 压缩流
- 文件遍历用 POSIX FTS API，非 Java `File.listFiles()`
- FIFO 管道流式传输，零中间文件

### 2. Root 操作安全隔离

Root 权限是双刃剑。设计目标：
- 界面代码不直接执行 Root 命令，只经 `Providers` 进入 Root 服务
- Root 服务只暴露预定义方法，不提供任意命令执行
- 双 Root 服务分离：主服务（业务逻辑）和文件 I/O 服务（libsu-nio）
- Handler 模式隔离各领域（应用管理、权限、SSAID、文件系统）

这些是目标，不是对现状的陈述。现状，包括 app 进程的 libsu 主 shell、`callTarCli` 的 argv 白名单与 I/O 路径限制、按路径工作的 Root 文件方法仍接受任意路径、模块边界尚无机械检查和对外控制面，见 [安全策略](docs/architecture/cross-cutting/security.md)。

### 3. 配置简单，存储透明

- MMKV 只存本机状态（快、简单、可靠）；需要随快照同步的配置（分组的快照项、排除、动作，以及应用配置）用快照目录里的 JSON 文件，布局见 [存储策略](docs/architecture/cross-cutting/storage.md)。取舍见 [配置持久化分工](docs/decisions/config-persistence-split.md)
- 快照文件平铺在文件系统上，用户可直接访问和同步
- 不使用数据库（SQLite/Room），快照元数据从文件系统直接读取
- 支持 Syncthing 透明同步，无需额外适配

## 设计取舍

### ViewBinding + DataBinding 而非 Compose

- 项目启动时 Compose 尚未成熟
- ViewBinding 零运行时开销，DataBinding 减少样板代码
- 不引入 Compose 避免增大 APK 体积和最低版本要求

### Kotlin 单例 ViewModel 而非 ViewModelProvider

`SnapshotViewModel` 在 `SnapshotApp.onCreate()` 直接实例化为顶层属性，而非通过 `ViewModelProvider`。
原因：它是全局状态管理器，生命周期等同于 Application，不需要 Activity 级别的生命周期管理。

### 混合 AIDL/纯接口

- 需要进入 Root 进程的调用走 AIDL（`ISnapShotRootService`）和 libsu-nio 的 `FileSystemManager`
- 应用列表、文件系统等用纯 Java 接口，进程内执行，实现再经上面两个 binder 进入 Root 进程
- 压缩器接口（`IFileCompressor`、`ICompressCallback`、`ITaskHandler`）定义成 AIDL 类型，但压缩器在 app 进程构造、直接调用，`start()` 同步阻塞；现状见 [Root 服务架构](docs/architecture/root-service.md)，为什么仍沿用 AIDL 类型见 [进程内压缩沿用 AIDL 类型](docs/decisions/in-process-compressor-aidl-types.md)

### 内嵌 GNU tar 和 zstd-jni

- 不依赖系统 `tar` 命令（不同设备版本不一致）
- 不使用 Java 归档/压缩库（性能差距数倍）
- 内嵌源码确保跨设备一致性和可控性

## 相关文档

- [系统架构总览](docs/architecture/overview.md)
- [压缩管线](docs/architecture/compression-pipeline.md)
- [Root 服务架构](docs/architecture/root-service.md)
- [文档系统](docs/README.md)
