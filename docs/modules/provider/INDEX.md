---
title: "provider 模块"
type: module
status: active
updated: 2026-11-07
summary: "app 进程客户端与压缩器 + Root 进程的双 Root 服务实现"
---

# provider 模块

模块入口：[provider](../../../provider/README.md)。本页是文件清单。

> 源码路径：`provider/src/main/java/` 和 `provider/src/main/aidl/`

## 概述

本模块同时承载两种角色。app 进程里是客户端：`ProvidersImpl`、`AppManagerImpl`、`FileSystemProviderImpl`、`FileSystemImpl`、`FileCompressor` 和各压缩器，ZSTD 计算也在 app 进程。Root 进程里是**双 Root 服务**：主 AIDL 服务 + FileSystemManager 服务，以及四个 Handler。下面各包标了所在进程；连接与重绑见 [Root 服务架构 · 连接生命周期](../../architecture/root-service.md#连接生命周期)。

## 对 app 的公开面

`:app` 以 `implementation` 依赖本模块，界面只经 `api` 的 `Providers` 做 root 操作。本模块对 `:app` 的公开面只有 `appmanager.ProvidersImpl` 和 `filesystem.ExtraItemTargets`。其余 Kotlin 类、对象和顶层函数一律 `internal`，新增类默认也写 `internal`。

下面这些仍是 public，原因写在右列：

| 类 | 为什么不能 `internal` |
|---|---|
| `appmanager.ProvidersImpl` | `SnapshotApp` 构造它，是 root 操作的唯一入口 |
| `filesystem.ExtraItemTargets` | 额外项目路径允许域的纯函数，不做 I/O；app 的恢复预检、编辑框与 root 侧解包入口共用同一张表，见 [决策](../../decisions/extra-item-restore-target.md) |
| `service.SnapshotRootService`、`filesystem.root.fsm.FileSystemManagerRootService` | libsu `RootService` 子类，由 root 进程按类名启动，ProGuard 按名保留 |
| `service.bean.StatFsResult`、`RemoteAppInfo`、`AppDetail`、`AppStorage`、`AppStorageDetail` | `ISnapShotRootService` AIDL 签名里的 Parcelable，生成代码引用它们，public 的 `Impl` 覆写也暴露它们 |
| `nota.io.StreamParallelCopier`（Java） | `internal` 的 `FlowableStreamParallelCopier` 继承它，包私有会让 Kotlin 报父类暴露 |
| `nota.lang.reflect.ReflectionCache`（Java） | `service.handler` 跨包使用；`ClassInfo` 已改为包私有 |
| AIDL 生成的 `ISnapShotRootService` | 生成代码固定 public |

`internal` 拦不住 Java 调用方和反射，所以 `app/src/test/.../BoundaryImportTest.kt` 扫描 `app/src/main` 的全文（import 和内联全限定名都算）：

- `tiiehenry.android.snapshot.provider.` 开头的引用只放行上表前两行和 `api/src/main` 里声明在这个包名下的类（`Providers`、`IProvider`、`FileSystemProvider` 等，测试运行时读取）。通配符 import 和顶层函数一律拒绝。
- 本模块里不在这个命名空间下的包（目前是 `nota.io`、`nota.lang.reflect`，同样运行时读取）一律拒绝。
- libsu（`com.topjohnwu.superuser`）只允许 `utils/AppShell.kt`、`SnapshotApp.kt` import `Shell`。`AppShell` 只配置主 shell（`RootService.bind` 用它启动 root 进程，初始化里的 `newJob()` 是 `nsenter` 和 `set -o pipefail`）；`SnapshotApp` 只在交给 `RootSession` 的函数里读 `Shell.getShell().isRoot`，`MainActivity` 经 `rootSession.check()` 判断。`Shell.cmd(` 等其他调用、`ProcessBuilder(` 和 `Runtime.getRuntime().exec` 在 `app/src/main` 里一律拒绝。

## 双 Root 服务架构

```
App 进程                              Root 进程
─────────                            ─────────
ProvidersImpl ────── AIDL ─────────→ SnapshotRootService.Impl
  ├─ AppManagerImpl                    ├─ AppManagementHandler
  │    (IPackageManager,                 ├─ PackageManagerDelegate
  │     IPermissionManager)              ├─ ProcessManager
  │                                      └─ AppLauncher
  ├─ FileSystemProviderImpl            ├─ PermissionManagementHandler
  │    └─ FileSystemImpl              ├─ SsaidManagementHandler
  │         (IFileSystem)             └─ FileSystemHandler
  │         └─ FileCompressor
  │              (Zstd/Tar 压缩器)
  │
  └─ FileSystemProviderImpl ── libsu-nio ──→ FileSystemManagerRootService
       (FileSystemManager)                     (FileSystemManager binder)
```

## 包结构与关键类

### `service` — Root 服务入口
| 类 | 职责 |
|---|------|
| `SnapshotRootService` | 主 Root 服务，继承 `RootService`，`onBind()` 创建 `Impl` 并初始化 4 个 Handler；`Impl.onTransact` 经 `RootCallers` 拒绝本应用 uid 以外的调用方 |
| `RootServiceBinding` | app 进程里一个 Root 服务的连接（两个服务共用这个类）：一次只有一个未完成的绑定、代际号、DeathRecipient、主线程发起绑定 / 工作线程等待 / 主线程立即失败、15 秒作废重来。纯 JVM，可单测；规则见 [连接生命周期](../../architecture/root-service.md#连接生命周期) |
| `RootServiceBindings` | 把 `RootServiceBinding` 接到 libsu：`RootService.bind` / `unbind` 投递到主线程，回调在共用的 `root-service-callbacks` 线程 |
| `bean/StatFsResult` | 文件系统统计数据类（Parcelable） |
| `bean/RemoteAppInfo`、`AppDetail`、`AppStorage`、`AppStorageDetail` | `getInstalledAppInfos`、`getInstalledAppStorages` 的线格式 Parcelable；`RemoteAppInfo` 与 app 的领域 `AppInfo` 无关 |

**AIDL 接口 `ISnapShotRootService`**（方法清单以 `.aidl` 文件为准），覆盖：
- 连接测试：`testConnection()`
- 应用管理：`getInstalledPackageNames`（单用户包名）、`getInstalledAppInfos`、`installApk`、`uninstallApk`、`forceStopPackage` 等
- 权限管理：`grantRuntimePermission`、`revokeRuntimePermission`、`setOpsMode` 等
- SSAID 管理：`getPackageSsaidAsUser`、`setPackageSsaidAsUser`
- 文件系统：`readStatFs`、`callTarCli`、`stopTar`、`calculateTreeSize`、`extractTar` 等

### `service.handler` — 4 个领域 Handler（Root 进程）

| 类 | 职责 |
|---|------|
| `AppManagementHandler` | 门面，委托给 3 个子 Handler |
| `PackageManagerDelegate` | 包枚举、信息查询、安装/卸载（`getInstalledPackagesAsUser()`、`pm install` / session 安装的 argv） |
| `ProcessManager` | 进程管理（`am force-stop`、`pm clear`、`pm suspend`、`isRunning`） |
| `AppLauncher` | 应用启动（`am start --user` 加启动器 Intent） |
| `TarArgvValidator` | tar argv 白名单（打包 `-cpf -`、解包 `-xpf -`，规则见 [Root 服务架构 · 安全隔离](../../architecture/root-service.md#安全隔离)） |
| `TarIoPaths` | `callTarCli` 的 stdout / stderr / stdin 必须规范化后落在本应用缓存目录内，且不是符号链接 |
| `RootExtractTargets` | 解压入口的目标目录：原路径和解析符号链接后的路径都要过 `ExtraItemTargets.checkExtractionTarget`；`requireEntry` 给 `moveExtracted` 用，只解析父目录 |
| `RootArchiveSources` | 打包形状每个成员的源路径：`ArchiveSourceDomain` 是解压并集加已安装 APK，原路径和 tar 实际打开的路径都要通过 |
| `TarExtractResults` | 把 JNI 解压的退出码和 stderr 映射成 `TarExtractResult`（`ERR_TAR_FAILED` 带 stderr 前 512 字符、目标被拒为 `ERR_ARGV_REJECTED`） |
| `PermissionManagementHandler` | 权限操作（`PackageManagerHidden` + `AppOpsManagerHidden` 反射） |
| `SsaidManagementHandler` | SSAID 读写（直接操作 `settings_ssaid.xml`，API 26/31 双实现）。锁与落盘在 `SsaidStore`：每次调用在进程锁内重读文件，写入后同步落盘，失败返回 `false` |
| `FileSystemHandler` | 文件系统操作（`calculateTreeSize`、`callTarCli`（压缩侧，用 `ProcessBuilder` 启动 `libtar-cli.so`，argv 经 `TarArgvValidator`、打包成员经 `RootArchiveSources`、I/O 路径经 `TarIoPaths` 校验，被拒返回 -2；环境变量 `SNAPSHOT_TAR_PARENT` 让 tar 带上父进程死亡信号；运行中的 tar 按 stdout 路径登记在 `TarProcesses`，`stopTar` 结束它并让 `callTarCli` 返回 -3）、`chown`、`chownRecursive`（argv `chown -hR`，不可用时逐项 `Os.lchown`）、SELinux 上下文读写、`md5`、`extractTar`、`extractTarFromFd`（返回 `TarExtractResult`）、`moveExtracted`） |

### `appmanager` — 客户端应用管理（App 进程）
| 类 | 职责 |
|---|------|
| `ProvidersImpl` | 实现 `Providers` 接口，服务入口：持有两个 `RootServiceBinding`，懒创建 `AppManagerImpl` 和 `FileSystemProviderImpl`，合并两个连接的状态供 `isRootServiceConnected` 和连接监听 |
| `AppManagerImpl` | 同时实现 `IAppManager`、`IPackageManager`、`IPermissionManager`，`runBlocking` 桥接协程；每次调用经主服务连接的 `await()` 取服务，主服务断开后会重绑 |

### `filesystem` — 文件系统层（App 进程）
| 类 | 职责 |
|---|------|
| `FileSystemProviderImpl` | 发起文件服务绑定，`provide()` 等两个连接后返回 `FileSystemImpl` |
| `ExtraItemTargets` | 额外项目路径允许域（纯函数，app 与 Root 进程共用）：`check` 是按包、按分组用户的判断（制作、恢复预检、配置编辑），`checkExtractionTarget` 是 Root 解压入口用的并集判断。对 `app` 公开 |
| `FileSystemImpl` | 混合文件系统：libsu-nio `FileSystemManager`（普通操作）+ AIDL Binder（特权操作）。`createTarArchive()` 构建 `tar -cpf` 命令 |
| `FileCompressor` | 实现 `IFileCompressor.Stub()`，路由到 ZSTD/TAR 压缩器 |
| `IAlgorithmCompressor` | 压缩算法接口 |
| `MD5Utils` | MD5 计算 |

### `filesystem.compressors` — 压缩算法实现（App 进程，tar 本身由 Root 服务启动）
| 类 | 职责 |
|---|------|
| `tar/TarCompressor` | TAR 打包：创建 stderr FIFO → 并发执行 `createTarArchive()` + 读 stderr |
| `tar/TarDecompressor` | TAR 解压：匿名管道 + `extractTarFromFd`，先写入临时目录 |
| `zstd/ZstdCompressor` | 并行执行 tar 写入 stdout FIFO、读取 stderr FIFO，并用 `FlowableStreamParallelCopier` 把 stdout 写入 `ZstdOutputStream` |
| `zstd/ZstdDecompressor` | ZSTD 恢复：`ZstdInputStream` → 匿名管道 → `extractTarFromFd`；失败关闭管道并传播错误 |

### `filesystem.root.fsm` — 第二 Root 服务（Root 进程）
| 类 | 职责 |
|---|------|
| `FileSystemManagerRootService` | 独立 Root 服务，暴露 libsu-nio `FileSystemManager` binder |

### `root` — Root 进程命令工具
Root 进程执行的命令一律是显式 argv，用 `ProcessBuilder` 启动，不经 `sh` 解析。包名、APK 路径、tar 成员名和额外项目路径都来自快照，按不可信输入处理。

| 类 | 职责 |
|---|------|
| `RootArgv` | `pm` / `am` / `appops`（直接以 `/system/bin/cmd` 加 `package`、`activity`、`appops` 开头，绕过不 `exec` 的 sh 包装）/ `chcon` / `chown` / `ls -Zd` 的 argv 构造（install 版本适配、session 安装、uninstall），以及 `pm install-create`、`ls -Zd` 输出解析 |
| `RootCommand` | 在当前进程用 `ProcessBuilder` 执行 argv，合并输出，带超时；超时强杀后再等进程退出，返回 `code = -1` 和 “may still be running” 说明；返回 `CommandResult` |
| `ShellArgs` | 拒绝含换行或 NUL 的参数、要求绝对路径；仍需交给 `sh` 的字符串用 `quote` 单引号转义 |
| `PackageNames` / `SecurityContexts` | 包名与 SELinux 上下文格式校验，不合规抛 `IllegalArgumentException` |

### `appmanager.util` — 工具类
| 类 | 职责 |
|---|------|
| `LogHelper` | 日志封装（前缀 `AppSnapshoter_`） |
| `PathHelper` | 标准 Android 应用目录路径 |
| `NotificationHelper` | 通知渠道管理 |
| `ParcelableHelper` | Parcel 序列化扩展 |

### 第三方内嵌（`nota` 命名空间）
| 类 | 职责 |
|---|------|
| `nota.io.StreamParallelCopier` | 高速并行流拷贝（读/写线程 + ArrayBlockingQueue，128KB 缓冲） |
| `nota.io.FlowableStreamParallelCopier` | 添加 `StateFlow<Progress>` 进度追踪 |
| `nota.lang.reflect.ReflectionCache` | 反射缓存（Class/Method/Field 查找） |

## 统计

| 指标 | 数量 |
|------|------|
| Root 服务 | 2（SnapshotRootService + FileSystemManagerRootService） |
| Handler | 4 领域 7 个类 |
| 压缩器 | 4（TarCompressor + TarDecompressor + ZstdCompressor + ZstdDecompressor） |

## 相关系统

| 系统 | 关系 |
|------|------|
| [快照系统](../../systems/snapshot/INDEX.md) | 核心流程编排 |
| [压缩系统](../../systems/compression/INDEX.md) | 压缩管线执行 |
| [Root 服务架构](../../architecture/root-service.md) | 双 Root 服务设计 |
| [压缩管线](../../architecture/compression-pipeline.md) | ZSTD/TAR 管线细节 |
