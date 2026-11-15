---
title: "Root 服务架构"
type: architecture
status: active
updated: 2026-11-07
summary: "进程拓扑与 Root 通道：SnapshotRootService (AIDL) + FileSystemManagerRootService (libsu-nio)、app 进程客户端、连接生命周期"
---

# Root 服务架构

## 概述

AppSnapshoter 采用**双 Root 服务架构**，将 Root 特权操作分为两个独立服务：

1. **SnapshotRootService** — 主 AIDL 服务，承载应用管理、权限、SSAID 和特权文件操作，方法清单以 `ISnapShotRootService.aidl` 为准
2. **FileSystemManagerRootService** — 文件 I/O 服务，暴露 libsu-nio `FileSystemManager` binder

`provider` 模块同时承载两种角色：Root 进程里的这两个服务，以及 app 进程里的客户端（`ProvidersImpl`、`AppManagerImpl`、`FileSystemImpl`、`FileCompressor` 和各压缩器）。压缩与解压的 ZSTD 计算在 app 进程，只有 tar 进程和特权文件操作在 Root 侧。

## 启动流程

```mermaid
sequenceDiagram
    participant App as SnapshotApp
    participant MMKV as MMKV
    participant Provider as ProvidersImpl
    participant SRS as SnapshotRootService
    participant FSR as FileSystemManagerRootService

    App->>MMKV: 初始化
    App->>App: AppShell.initMainShell()
    App->>Provider: 创建 ProvidersImpl
    App->>App: RootSession 后台线程判断 isRoot
    App->>Provider: 主线程 bindRootService()
    Provider->>SRS: RootService.bindOrTask() → RootServiceBinding<ISnapShotRootService>
    Provider->>FSR: RootService.bindOrTask() → RootServiceBinding<FileSystemManager>
    SRS->>SRS: onBind() → 初始化 4 个 Handler
    FSR->>FSR: onBind() → FileSystemManager.getService()
    SRS-->>Provider: 服务就绪
    FSR-->>Provider: 服务就绪
```

`SnapshotApp.onCreate()` 中：
1. MMKV 初始化
2. `AppShell.initMainShell` 设置 libsu 默认 shell（`su`、`FLAG_MOUNT_MASTER`、`nsenter` 进入全局挂载命名空间）。后面的 `isRoot` 判断和 libsu 启动 Root 服务进程都用这个 builder，所以它必须在第 4 步之前
3. 创建 `ProvidersImpl` 实例，读出上次进程遗留的挂起记录（`AppSuspendTracker.pendingEntries()`）
4. 构造 `RootSession` 并 `checkInBackground()`：在后台线程确认 `Shell.getShell().isRoot` 为真后，把 `bindRootService()` 投递回主线程，同时发起两个 Root 服务的绑定（libsu 的绑定调用本身总是被投递到主线程执行，见「连接生命周期」）。`onCreate` 不再等 su 授权，冷启动的外部绑定不被这一步挡住
5. 连接成功后 `RootSession` 在后台执行一次性任务：占住全局批处理锁，解冻第 3 步读出的遗留挂起，再清掉中断的恢复在各用户数据目录旁留下的 `.{包名}.extract-{uuid}`（AS-38.2，删不掉只记日志）。连不上、锁被占或解冻抛错时不算完成

root 判断的结果不缓存。启动时被拒绝后，`MainActivity` 检查弹窗的重试调 `rootSession.check()`（同样在 IO 线程），这时才补绑定、补跑第 5 步，不需要重启进程。同一进程里绑定只由 `RootSession` 请求一次；之后服务断开，由下一次调用时的懒重连处理，`MainActivity` 校验失败时调的 `bindRootService()` 在绑定进行中不会重来。`RootSessionTest` 覆盖这些分支和 `onCreate` 的顺序。对应需求：AS-31、AS-38。

## 双 Root 服务设计

### SnapshotRootService（主服务）

**文件**：`provider/.../service/SnapshotRootService.kt`

继承 `RootService`，`onBind()` 创建 `Impl`（继承 `ISnapShotRootService.Stub`），初始化 4 个 Handler：

```
SnapshotRootService.Impl
├── AppManagementHandler      ← PackageManagerHidden, UserManagerHidden, ActivityManagerHidden
│   ├── PackageManagerDelegate  (包枚举、安装/卸载)
│   ├── ProcessManager          (force-stop、clear、suspend)
│   └── AppLauncher             (启动应用)
├── PermissionManagementHandler ← PackageManagerHidden, AppOpsManagerHidden
├── SsaidManagementHandler      (SSAID 读写，进程内一把锁、逐条编辑、保留属主与标签)
└── FileSystemHandler           (文件操作、tar、chown、递归 chown、SELinux 上下文、md5)
```

四个 Handler 都在 Root 进程里创建。应用管理和权限 Handler 使用上面列出的隐藏 API。SSAID Handler 读写 `settings_ssaid.xml`：每次调用在同一把进程锁内重新读文件，由 `SsaidXml` 只改目标那一条（文件格式、`version`、其他条目原样保留，AS-03.8），再经同目录的临时文件原子替换，临时文件先设好写回前的属主、权限位和 SELinux 标签（AS-03.7）；落盘成功才返回 `true`。不再使用 `SettingsState` 和它的 `ssaid_handler` 线程。文件系统 Handler 不调用这四个 Hidden 类。

Handler 需要执行 `pm`、`am`、`appops`、`chcon`、`chown` 等命令时，经 `provider/.../root/RootArgv` 构造显式 argv，再由 `RootCommand` 用 `ProcessBuilder` 在 Root 进程内启动，不经 `sh`，也不需要 `su`。`pm`、`am`、`appops` 在 Android 9 起是末行 `cmd <服务> "$@"` 且不 `exec` 的 sh 包装脚本，超时只能杀掉 sh，干活的 `cmd` 会留成孤儿，所以 argv 直接以 `/system/bin/cmd package|activity|appops` 开头。`RootCommand` 超时后强杀进程、再等它退出最多 2 秒，返回 `code = -1` 和含 “may still be running” 的说明：`cmd` 已交给 system_server 的工作（例如安装提交）不会因此撤销。安装类命令的超时是 1800 秒。`Impl` 在会进入命令的入口（`uninstallApk`、`forceStopPackage`、`clearAppData`、`suspendPackage`、`unsuspendPackage`、`launchApp`、`resetAppOps`）按 Android 包名规则校验 `packageName`，不合规抛 `IllegalArgumentException`。`launchApp` 先按用户用 `ACTION_MAIN`、`CATEGORY_LAUNCHER` 和包名查出启动组件（flags 不含 `MATCH_DEFAULT_ONLY`，查不到返回 false），再执行 `cmd activity start -n 包名/类名`，退出码为 0 且输出没有以 `Error` 开头的行才返回 true（AS-49）。`suspendPackage` 还要在输出里看到该包的 `new suspended state: true`（AS-50）。读取 AppOps 先找 `String[]` 重载，没有再找 `int[]`（AS-48）。`am` 没有 `moveTaskToFront` 子命令（API 36 上 `Unknown command`、退出 255）。

Root 侧 Handler 报错只抛 Binder 能编组的异常（`IllegalStateException`、`IllegalArgumentException`、`SecurityException` 等），不抛 `RemoteException`：后者在服务端抛出时不会传给调用方，调用方只读到空回复，看到的是 0、false、null 或空列表。`RootServiceExceptionsTest` 扫描 `service/`、`root/`、`filesystem/root/` 的源码守住这条。

恢复后的属主与 SELinux 还原也在 Root 进程完成：`chownRecursive` 执行 argv 形式的 `chown -hR uid:gid path`（toybox 按原始字节遍历，非 UTF-8 文件名也能处理），不进入符号链接；只有 `chown` 无法启动时才退回逐项 `Os.lchown`，这条兜底路径经 Java 字符串拼路径，非 UTF-8 文件名会被记成 missing；`getFileSecurityContext` 读路径本身的 `security.selinux`（符号链接用 `ls -Zd`）；`setFileSecurityContext` 执行 argv 形式的 `chcon -h[R]`。这三个方法返回空串表示成功，否则返回失败原因，`DataRestorer` 把原因带进 `RestoreFailedException`。

### FileSystemManagerRootService（文件 I/O 服务）

**文件**：`provider/.../filesystem/root/fsm/FileSystemManagerRootService.kt`

独立 Root 服务，暴露 libsu-nio 的 `FileSystemManager` binder。提供高效的 Root 级文件读写（无需每字节走 AIDL）。

## 客户端架构

```
App 进程（客户端）
─────────────────
ProvidersImpl                    ← 实现 Providers 接口，服务入口，合并两个连接的状态
  ├─ RootServiceBinding<ISnapShotRootService>   ← 主服务连接
  ├─ RootServiceBinding<FileSystemManager>      ← 文件服务连接（同一个类，见「连接生命周期」）
  ├─ AppManagerImpl              ← 实现 IPackageManager + IPermissionManager
  │     经主服务连接的 await() 取服务（未连接先重绑），取不到抛 IllegalStateException；多数方法经 safeCall 把异常换成默认值（改状态的方法为 false），方法返回的 false 原样传出；
  │     isInstalled、getInstalledPackages、getPermissions、getPackageSsaidAsUser 不经 safeCall，失败时抛 IllegalStateException，返回空才表示「没有」
  │     （Handler 端也抛 IllegalStateException 而非 RemoteException，后者在服务端抛出时调用方只读到空回复）
  ├─ FileSystemProviderImpl      ← 发起文件服务绑定，provide() 等两个连接
  │     └─ FileSystemImpl        ← 实现 IFileSystem，每次调用经两个连接的 await() 取服务
  │           ├─ 普通操作 → libsu-nio FileSystemManager
  │           ├─ 特权操作 → ISnapShotRootService (AIDL)
  │           └─ 压缩 → FileCompressor
  └─ FileCompressor              ← 实现 IFileCompressor.Stub
        ├─ ZstdCompressor / ZstdDecompressor
        └─ TarCompressor / TarDecompressor
```

绑定客户端只有 `provider/.../service/RootServiceBinding.kt` 一个类，两个服务各用一个实例，由 `RootServiceBindings` 接上 libsu（`RootService.bindOrTask` / `unbind` 投递到主线程，`bindOrTask` 返回的拉起任务由 `RootProcessLauncher` 留住并在 `Shell.EXECUTOR` 上执行，连接回调在一个共用的后台线程 `root-service-callbacks` 上）。`api` 里不再有绑定实现，原来的 `IServiceClient`、`IServiceRemoteObserver`、`AppManagerProvider` 已删除（[r01-3](../../dev/reviews/2026-11-06-architecture/r01-module-boundaries.md)）。

## 连接生命周期

本节是 Root 服务断开与重绑行为的唯一归属，其他文档只链接这里。两个服务的连接都是一个 `RootServiceBinding`，规则相同：

| 环节 | 行为 |
|------|------|
| 发起绑定 | `ProvidersImpl.bindRootService()`（任意线程）或任一次 `await()` 发现未连接时。每次绑定是一次尝试，带递增的代际号，`bind` 被投递到主线程执行 |
| 绑定进行中再请求 | 加入当前这次尝试，不递增代际号、不解绑重来。同一服务同一时刻最多一次未完成的绑定 |
| 等待 | `await()` 在工作线程等到这次尝试连上或到期；在主线程上发起绑定后立即抛 `IllegalStateException`，不阻塞界面。已连接时任何线程都直接返回 |
| 超时 | 一次尝试从发起起 15 秒（`RootServiceBinding.BIND_TIMEOUT_MILLIS`）没连上就作废：等待方抛错，并解绑这次尝试；下一次调用重新绑定。没有人等待的尝试（只在主线程请求过）到期后，下一次请求先作废它再重绑 |
| 超时且没有任何回调 | 这次尝试的 `bind` 已在主线程执行过、却到期都没有回调时，解绑之后、下一次 `bind` 之前在主线程调一次 `recover`：`RootProcessLauncher.restart()` 先 `kill -9` 名为 `<包名>:root:<用户>` 的进程，再重跑 libsu 上一次的拉起任务。两个服务共用一个 launcher，距上次重启不到 10 秒（`RESTART_INTERVAL_MILLIS`，短于绑定超时）的请求跳过。`bind` 还没执行就到期（主线程忙）或 `bind` 抛错，不恢复 |
| 连接成功 | `asInterface` 与 `linkToDeath` 都成功、binder 仍存活、且这次尝试仍是当前尝试，才发布服务；作废尝试晚到的回调只记日志，晚到的连接再在主线程解绑一次 |
| 断开 | DeathRecipient、`onServiceDisconnected`、`onBindingDied`、`onNullBinding`，或 `await()` 时发现 binder 已死（`isBinderAlive`，不 ping），都丢弃这次连接并在主线程解绑，不主动重连。被替换的旧连接晚到的断开不影响新连接 |
| 何时重绑 | 下一次调用：经 `IAppManager`（含 `IPackageManager`、`IPermissionManager`）、经 `Providers.fileSystem` 取文件系统、调用 `FileSystemImpl` 的任一方法，或 `waitForConnection()` |

等待者超时不替换共享的 future，而是作废整次尝试并解绑，所以不会出现「连接已成功、等待者却等着另一个 future 到超时」的情况（`IServiceClient` 曾有这个竞态）。

需要「超时且没有任何回调」这一行，是因为 libsu 6.0.0 的 `RootServiceManager` 拉起 Root 进程时置一个「进程在途」标记，只在收到该进程的回连广播后才清除并处理排队的绑定。进程在回连前死掉（或回连时 `connect` 失败），标记永远留着：之后每次 `bind` 只把请求排进队列，不再拉起进程；`unbind` 不清队列，`RootService.stop` 对没有回连的非守护进程什么也不做，libsu 也没有清这个标记的公开 API。所以 `RootServiceBindings` 不调 `RootService.bind`，而是调 `bindOrTask` 留住拉起任务，卡住时自己重跑；新进程回连后清掉标记、处理全部排队请求，其中已作废尝试的连接按上表「作废尝试晚到的回调」再解绑一次。在 libsu 已有存活 Root 进程时 `bind` 是同步完成的，到期没有回调只会发生在进程在途时，所以重启前杀掉的只是还没回连的进程。真机复现见 AS-37.5。

主服务的两条客户端路径（`AppManagerImpl` 与 `FileSystemImpl`）都经同一个主服务连接，文件服务只被 `FileSystemImpl` 使用。重绑失败或超时抛 `IllegalStateException`，`AppManagerImpl` 多数方法再经 `safeCall` 换成默认值，`isInstalled`、`getInstalledPackages`、`getPermissions`、`getPackageUid`、`getPackageSsaidAsUser` 原样抛出（`isInstalled` 见 AS-34）。`RootServiceBindingTest` 用注入的绑定、解绑和主线程覆盖上表各行。对应需求：AS-36、AS-37。来由见 [r02-5](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)、[r02-6](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)。

### 连接状态

`Providers.isRootServiceConnected()` 返回两个服务的 binder 是否都存活，任意线程可调，不发起绑定。`Providers.addRootConnectionListener(RootConnectionListener)` 注册的监听在这个值变化时于主线程回调（两个服务先后连上只回调一次 `true`，任一断开回调 `false`），回调里不得阻塞，要取服务就切到工作线程。目前 app 层没有注册监听，已显示的列表不会因重连自动刷新。对应需求：AS-37.3。

## 接口设计

### AIDL 接口（跨进程）

| 接口 | 域 |
|------|-----|
| `ISnapShotRootService` | 全部 Root 操作，方法清单以 `provider/src/main/aidl/.../ISnapShotRootService.aidl` 为准 |

### AIDL 类型、进程内调用

`IFileCompressor`、`ICompressCallback`、`ITaskHandler` 在 `api/src/main/aidl` 里定义为 AIDL，但 `ISnapShotRootService` 没有任何方法收发它们。`FileSystemImpl` 与 `FileCompressor` 都在 app 进程构造，调用方直接调用这些 Stub，不经 Binder。`ITaskHandler.start()` 同步阻塞，直到整个压缩或解压结束才返回；`ICompressCallback` 在调用 `start()` 的线程或压缩器内部线程回调，不在 Binder 线程（任务契约见 [r03-3](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md)）。

| 接口 | 域 |
|------|-----|
| `IFileCompressor` | 压缩/解压入口，返回 `ITaskHandler` |
| `ICompressCallback` | `onStart`、`onProgress`、`onDone`、`onError` |
| `ITaskHandler` | `id`、`state`、`start`、`cancel` |

### 纯 Java 接口（进程内，同步）

| 接口 | 实现类 | 域 |
|------|--------|-----|
| `IPackageManager` | `AppManagerImpl` | 包查询、安装、卸载 |
| `IPermissionManager` | `AppManagerImpl` | 权限、AppOps、SSAID |
| `IFileSystem` | `FileSystemImpl` | 文件操作、tar、压缩 |
| `Providers` | `ProvidersImpl` | 服务绑定和管理 |

### 混合设计的现状

真正跨进程的只有 `ISnapShotRootService` 与 libsu-nio 的 `FileSystemManager`。`IPackageManager`、`IPermissionManager`、`IFileSystem` 是进程内接口，实现再经这两个 binder 进入 Root 进程。压缩器沿用 AIDL 类型，但目前在 app 进程内直接调用，不提供异步或跨进程隔离；[架构加固实施计划](../../dev/plans/2026-08-arch-hardening.md)「非目标」明确不做 `IFileCompressor` 真跨进程化。

## 安全隔离

- Root 进程崩溃不影响 UI 进程
- AIDL 只暴露已声明的操作。`Impl.onTransact` 对每个 AIDL 方法校验 `Binder.getCallingUid()` 等于本应用 uid（Root 进程上下文的 `applicationInfo.uid`），否则抛 `SecurityException`；libsu 自己不校验绑定方
- `callTarCli` 先经 `TarArgvValidator` 校验 argv，只接受两种形状：打包 `tar -cpf - [-C <绝对路径>] [--exclude=<模式>] [-X <绝对路径>] [--add-file=<名字>] [-- <名字>...]`，解包 `tar -xpf - -C <绝对路径>`（`-C` 必填，目录须过 `ExtraItemTargets.checkExtractionTarget`）。归档只能是 `-`；模式簇只能由 `c`/`x`、`p`、`f` 组成且 `f` 在末尾；`--` 之前不收裸操作数；其余选项（含 `-I`、`--use-compress-program`、`--to-command`、`--checkpoint-action`、`-F`/`--info-script`、`--rsh-command`、`-T`）一律拒绝。`stdOut`、`stdErr` 必须是本应用缓存目录内的 FIFO 或尚不存在的路径，`pipeFile` 必须是缓存目录内的 FIFO 或普通文件；路径规范化后判断归属，路径本身是符号链接也拒绝（`TarIoPaths`）。打包形状再经 `TarArgvValidator.createMembers` 把每个成员按它前面最后一个 `-C` 拼成绝对路径（成员名含 `.`、`..` 分量或以 `/` 结尾、相对成员前没有 `-C` 都拒绝），由 `RootArchiveSources` 判断：原路径和 tar 实际打开的路径（成员 `.` 解析整条路径，具名成员只解析父目录）都要落在下一条的解压并集内，或是 `/data/app`、`/mnt/expand/<uuid>/app`、`/system`、`/system_ext`、`/product`、`/vendor`、`/odm`、`/oem` 下的 `.apk` 文件（AS-06.7）；`-X` 文件只用来读排除模式，不在这层校验之内。被拒时返回 `FileSystemHandler.TAR_REJECTED`（-2），tar 无法启动返回 -1，被 `stopTar(stdOut)` 结束或在启动前已被要求结束时返回 `TAR_STOPPED`（-3）。校验与打开之间仍有竞态窗口，缓存目录归 app uid 所有
- 恢复解包的 argv（`extractTarArgv`）同样经 `TarArgvValidator`
- 解压入口 `extractTar`、`extractTarFromFd`（以及 `callTarCli` 收到的解包形状）在建目录前后各用 `RootExtractTargets` 判断一次目标：原路径和 `canonicalPath` 解析符号链接后的路径都要落在额外项目允许域对所有用户和包取的并集内，即任一用户的共享存储（不含根和 `Android`、`Android/data|obb|media` 四个容器本身）或 `/data/user/{u}/<x>/…`、`/data/user_de/{u}/<x>/…`（别名 `/sdcard`、`/storage/self/primary`、`/data/media/{u}`、`/data/data`），路径含 `.` 或 `..` 分量一律拒绝。Root 侧不知道正在恢复的包和分组用户，按包的判断由 app 侧的 `ExtraItemTargets.check` 做，见 [额外项目的路径允许域](../decisions/extra-item-restore-target.md)。`extractTarFromFd` 返回 `TarExtractResult`：目标被拒是 `ERR_ARGV_REJECTED`，tar 失败是 `ERR_TAR_FAILED` 并带 stderr 摘要（AS-25.4）。解压后把临时目录或暂存文件换到目标位置（以及把原目标挪到备份位置）经 `moveExtracted`：源和目标都经 `RootExtractTargets.requireEntry` 判断，原路径和解析父目录符号链接后的路径都要落在同一个并集内，末端是符号链接时按链接本身改名（AS-06.8）。中断的恢复留下的 `.{包名}.extract-{uuid}` 经 `deleteExtractScratch` 删除：名字必须严格匹配，路径按 `requireEntry` 同样判断，删除不跟随符号链接；app 侧在恢复前和连上后的一次性任务里调用它（AS-38）。其他调用方的 `IFileSystem.move` 仍走 libsu-nio 文件系统，不经这层校验
- 压缩和解压的字节流用 `ParcelFileDescriptor` 传递。仍有方法接收路径，见 [安全](cross-cutting/security.md)
- Handler 模式隔离各领域，互不影响

## 相关模块

| 模块 | 职责 |
|------|------|
| [`api`](../modules/api/INDEX.md) | 契约：进程内接口、`Providers` 与连接状态监听接口 |
| [`provider`](../modules/provider/INDEX.md) | 双 Root 服务实现，以及 app 进程里的客户端与压缩器 |
| [`hiddenapi`](../modules/hiddenapi/INDEX.md) | 隐藏 API 访问 |
| [`systemapi`](../modules/systemapi/INDEX.md) | 系统类桩（XML 解析与序列化、系统属性等） |
