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
    Provider->>SRS: RootService.bind() → SnapShotRootServiceClient
    Provider->>FSR: RootService.bind() → FileSystemManager
    SRS->>SRS: onBind() → 初始化 4 个 Handler
    FSR->>FSR: onBind() → FileSystemManager.getService()
    SRS-->>Provider: 服务就绪
    FSR-->>Provider: 服务就绪
```

`SnapshotApp.onCreate()` 中：
1. MMKV 初始化
2. `AppShell.initMainShell` 设置 libsu 默认 shell（`su`、`FLAG_MOUNT_MASTER`、`nsenter` 进入全局挂载命名空间）。后面的 `isRoot` 判断和 libsu 启动 Root 服务进程都用这个 builder，所以它必须在第 4 步之前
3. 创建 `ProvidersImpl` 实例，读出上次进程遗留的挂起记录（`AppSuspendTracker.pendingEntries()`）
4. 构造 `RootSession` 并 `checkInBackground()`：在后台线程确认 `Shell.getShell().isRoot` 为真后，把 `bindRootService()` 投递回主线程（`fetchRemote` 要求主线程），同时绑定两个 Root 服务。`onCreate` 不再等 su 授权，冷启动的外部绑定不被这一步挡住
5. 连接成功后 `RootSession` 在后台执行一次性任务：占住全局批处理锁，解冻第 3 步读出的遗留挂起。连不上、锁被占或任务抛错时不算完成

root 判断的结果不缓存。启动时被拒绝后，`MainActivity` 检查弹窗的重试调 `rootSession.check()`（同样在 IO 线程），这时才补绑定、补跑第 5 步，不需要重启进程。同一进程里绑定只由 `RootSession` 请求一次；之后服务断开，仍由 `MainActivity` 校验失败时调 `bindRootService()` 或 `FileSystemProviderImpl` 的懒重连处理。`RootSessionTest` 覆盖这些分支和 `onCreate` 的顺序。对应需求：AS-31。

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
├── SsaidManagementHandler      (SSAID 读写，进程内一把锁、同步落盘)
└── FileSystemHandler           (文件操作、tar、chown、递归 chown、SELinux 上下文、md5)
```

四个 Handler 都在 Root 进程里创建。应用管理和权限 Handler 使用上面列出的隐藏 API。SSAID Handler 读写 `settings_ssaid.xml`：每次调用在同一把进程锁内重新读文件，写入后经 `persistSyncLocked()` 同步落盘，落盘成功才返回 `true`；整个进程只有一个 `ssaid_handler` 线程。文件系统 Handler 不调用这四个 Hidden 类。

Handler 需要执行 `pm`、`am`、`appops`、`chcon`、`chown` 等命令时，经 `provider/.../root/RootArgv` 构造显式 argv，再由 `RootCommand` 用 `ProcessBuilder` 在 Root 进程内启动，不经 `sh`，也不需要 `su`。`pm`、`am`、`appops` 在 Android 9 起是末行 `cmd <服务> "$@"` 且不 `exec` 的 sh 包装脚本，超时只能杀掉 sh，干活的 `cmd` 会留成孤儿，所以 argv 直接以 `/system/bin/cmd package|activity|appops` 开头。`RootCommand` 超时后强杀进程、再等它退出最多 2 秒，返回 `code = -1` 和含 “may still be running” 的说明：`cmd` 已交给 system_server 的工作（例如安装提交）不会因此撤销。安装类命令的超时是 1800 秒。`Impl` 在会进入命令的入口（`uninstallApk`、`forceStopPackage`、`clearAppData`、`suspendPackage`、`unsuspendPackage`、`launchApp`、`resetAppOps`）按 Android 包名规则校验 `packageName`，不合规抛 `IllegalArgumentException`。`launchApp` 只执行 `cmd activity start` 加启动器 Intent：`am` 没有 `moveTaskToFront` 子命令（API 36 上 `Unknown command`、退出 255）。

Root 侧 Handler 报错只抛 Binder 能编组的异常（`IllegalStateException`、`IllegalArgumentException`、`SecurityException` 等），不抛 `RemoteException`：后者在服务端抛出时不会传给调用方，调用方只读到空回复，看到的是 0、false、null 或空列表。`RootServiceExceptionsTest` 扫描 `service/`、`root/`、`filesystem/root/` 的源码守住这条。

恢复后的属主与 SELinux 还原也在 Root 进程完成：`chownRecursive` 执行 argv 形式的 `chown -hR uid:gid path`（toybox 按原始字节遍历，非 UTF-8 文件名也能处理），不进入符号链接；只有 `chown` 无法启动时才退回逐项 `Os.lchown`，这条兜底路径经 Java 字符串拼路径，非 UTF-8 文件名会被记成 missing；`getFileSecurityContext` 读路径本身的 `security.selinux`（符号链接用 `ls -Zd`）；`setFileSecurityContext` 执行 argv 形式的 `chcon -h[R]`。这三个方法返回空串表示成功，否则返回失败原因，`DataRestorer` 把原因带进 `RestoreFailedException`。

### FileSystemManagerRootService（文件 I/O 服务）

**文件**：`provider/.../filesystem/root/fsm/FileSystemManagerRootService.kt`

独立 Root 服务，暴露 libsu-nio 的 `FileSystemManager` binder。提供高效的 Root 级文件读写（无需每字节走 AIDL）。

## 客户端架构

```
App 进程（客户端）
─────────────────
ProvidersImpl                    ← 实现 Providers 接口，服务入口
  ├─ SnapShotRootServiceClient   ← 继承 api 里的 IServiceClient
  ├─ AppManagerImpl              ← 实现 IPackageManager + IPermissionManager
  │     经 SnapShotRootServiceClient.awaitService 取服务（未连接先重绑，见「连接生命周期」），取不到抛 IllegalStateException；多数方法经 safeCall 把异常换成默认值（改状态的方法为 false），方法返回的 false 原样传出；
  │     isInstalled、getInstalledPackages、getPermissions、getPackageSsaidAsUser 不经 safeCall，失败时抛 IllegalStateException，返回空才表示「没有」
  │     （Handler 端也抛 IllegalStateException 而非 RemoteException，后者在服务端抛出时调用方只读到空回复）
  ├─ FileSystemProviderImpl      ← 绑定 FileSystemManagerRootService
  │     └─ FileSystemImpl        ← 实现 IFileSystem
  │           ├─ 普通操作 → libsu-nio FileSystemManager
  │           ├─ 特权操作 → SnapShotRootServiceClient (AIDL)
  │           └─ 压缩 → FileCompressor
  └─ FileCompressor              ← 实现 IFileCompressor.Stub
        ├─ ZstdCompressor / ZstdDecompressor
        └─ TarCompressor / TarDecompressor
```

`IServiceClient` 放在 `api` 模块，这是 `api`「只放接口和数据类」规则的已知例外，计划迁到 `provider`（[r01-3](../../dev/reviews/2026-11-06-architecture/r01-module-boundaries.md)）。`fetchRemote` 只能在主线程调用，返回 `CompletableFuture`。`waitFetch` 只能在工作线程调用，最多等待 `BIND_TIMEOUT`（15 秒）。每次新的绑定或 `unbindService` 都会增加 `bindGeneration`；晚到的连接、断开和 binder death 若代际不一致就丢弃，避免旧连接覆盖新客户端。`waitFetch` 超时后若缓存里的 binder 仍可用，仍返回该客户端。

## 连接生命周期

本节是 Root 服务断开与重绑行为的唯一归属，其他文档只链接这里。两个服务各自绑定，死亡后的处理不同：

| 服务 | 绑定 | 死亡后 | 何时重绑 |
|------|------|--------|----------|
| `SnapshotRootService` | `ProvidersImpl.bindRootService()` 调 `SnapShotRootServiceClient.fetchRemote` | `IServiceClient` 的 DeathRecipient 或断开回调把 `client` 置空，不主动重连 | 下一次经 `IAppManager`（含 `IPackageManager`、`IPermissionManager`）调用、经 `Providers.fileSystem` 取文件系统或调用 `FileSystemImpl` 的特权方法时，`SnapShotRootServiceClient.awaitService` 在主线程重新 `fetchRemote`，调用线程最多等 10 秒让绑定发起，再加 `waitFetch`（15 秒） |
| `FileSystemManagerRootService` | `FileSystemProviderImpl.onInstall()` | 自己挂的 DeathRecipient 清掉 binder 和 `FileSystemManager`，并在主线程 `unbind` | 下一次 `awaitManager` 时重新 `onInstall()`，最多等 10 秒 |

主服务的两条客户端路径（`AppManagerImpl` 与 `FileSystemImpl`）连接语义相同，都经 `SnapShotRootServiceClient.awaitService`：binder 活着就直接返回（只看 `isBinderAlive`，不额外 ping）；否则把一次 `fetchRemote` 投到主线程，并发调用方共用这一次投递，再在调用线程等待。主线程上调用时同样投递重绑，但立即抛 `IllegalStateException`，不阻塞界面；所以 `IAppManager` 现在也会重绑，调用方仍须在工作线程才能拿到重连后的结果。重绑失败或超时抛 `IllegalStateException`，`AppManagerImpl` 多数方法再经 `safeCall` 换成默认值，`isInstalled`、`getInstalledPackages`、`getPermissions`、`getPackageUid`、`getPackageSsaidAsUser` 原样抛出（`isInstalled` 见 AS-34）。等待逻辑在 `service/RootServiceAwait.kt`，`RootServiceAwaitTest` 覆盖。`IServiceClient.addConnectionObserver` 在仓库里没有调用方，已显示的列表不会因重连自动刷新。对应需求：AS-36。来由见 [r02-5](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)。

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
- `callTarCli` 先经 `TarArgvValidator` 校验 argv，只接受两种形状：打包 `tar -cpf - [-C <绝对路径>] [--exclude=<模式>] [-X <绝对路径>] [--add-file=<名字>] [-- <名字>...]`，解包 `tar -xpf - -C <绝对路径>`（`-C` 必填，目录须过 `ExtraItemTargets.checkExtractionTarget`）。归档只能是 `-`；模式簇只能由 `c`/`x`、`p`、`f` 组成且 `f` 在末尾；`--` 之前不收裸操作数；其余选项（含 `-I`、`--use-compress-program`、`--to-command`、`--checkpoint-action`、`-F`/`--info-script`、`--rsh-command`、`-T`）一律拒绝。`stdOut`、`stdErr` 必须是本应用缓存目录内的 FIFO 或尚不存在的路径，`pipeFile` 必须是缓存目录内的 FIFO 或普通文件；路径规范化后判断归属，路径本身是符号链接也拒绝（`TarIoPaths`）。被拒时返回 `FileSystemHandler.TAR_REJECTED`（-2），tar 无法启动返回 -1，被 `stopTar(stdOut)` 结束或在启动前已被要求结束时返回 `TAR_STOPPED`（-3）。校验与打开之间仍有竞态窗口，缓存目录归 app uid 所有
- 恢复解包的 argv（`extractTarArgv`）同样经 `TarArgvValidator`
- 解压入口 `extractTar`、`extractTarFromFd`（以及 `callTarCli` 收到的解包形状）在建目录前后各用 `RootExtractTargets` 判断一次目标：原路径和 `canonicalPath` 解析符号链接后的路径都要落在额外项目允许域对所有用户和包取的并集内，即任一用户的共享存储（不含根和 `Android`、`Android/data|obb|media` 四个容器本身）或 `/data/user/{u}/<x>/…`、`/data/user_de/{u}/<x>/…`（别名 `/sdcard`、`/storage/self/primary`、`/data/media/{u}`、`/data/data`），路径含 `.` 或 `..` 分量一律拒绝。Root 侧不知道正在恢复的包和分组用户，按包的判断由 app 侧的 `ExtraItemTargets.check` 做，见 [额外项目的路径允许域](../decisions/extra-item-restore-target.md)。解压后把临时目录换到目标位置用的 `move` 不在这层校验之内
- 压缩和解压的字节流用 `ParcelFileDescriptor` 传递。仍有方法接收路径，见 [安全](cross-cutting/security.md)
- Handler 模式隔离各领域，互不影响

## 相关模块

| 模块 | 职责 |
|------|------|
| [`api`](../modules/api/INDEX.md) | 契约，以及待迁出的 `IServiceClient` 绑定客户端 |
| [`provider`](../modules/provider/INDEX.md) | 双 Root 服务实现，以及 app 进程里的客户端与压缩器 |
| [`hiddenapi`](../modules/hiddenapi/INDEX.md) | 隐藏 API 访问 |
| [`systemapi`](../modules/systemapi/INDEX.md) | 系统类桩（SSAID SettingsState 等） |
