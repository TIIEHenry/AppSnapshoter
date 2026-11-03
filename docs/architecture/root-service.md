---
title: "Root 服务架构"
type: architecture
status: active
updated: 2026-06-17
summary: "双 Root 服务架构 — SnapshotRootService (AIDL) + FileSystemManagerRootService (libsu-nio)"
---

# Root 服务架构

## 概述

AppSnapshoter 采用**双 Root 服务架构**，将 Root 特权操作分为两个独立服务：

1. **SnapshotRootService** — 主 AIDL 服务，暴露 30+ RPC 方法
2. **FileSystemManagerRootService** — 文件 I/O 服务，暴露 libsu-nio `FileSystemManager` binder

## 启动流程

```mermaid
sequenceDiagram
    participant App as SnapshotApp
    participant MMKV as MMKV
    participant Provider as ProvidersImpl
    participant SRS as SnapshotRootService
    participant FSR as FileSystemManagerRootService

    App->>MMKV: 初始化
    App->>Provider: 创建 ProvidersImpl
    Provider->>SRS: RootService.bind() → SnapShotRootServiceClient
    Provider->>FSR: RootService.bind() → FileSystemManager
    SRS->>SRS: onBind() → 初始化 4 个 Handler
    FSR->>FSR: onBind() → FileSystemManager.getService()
    SRS-->>Provider: 服务就绪
    FSR-->>Provider: 服务就绪
```

`SnapshotApp.onCreate()` 中：
1. MMKV 初始化
2. 创建 `ProvidersImpl` 实例
3. 确认 `Shell.getShell().isRoot` 为真后，才调用 `bindRootService()`，同时绑定两个 Root 服务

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
├── SsaidManagementHandler      (SSAID 读写，独立 HandlerThread)
└── FileSystemHandler           (文件操作、tar、chown、md5)
```

四个 Handler 都在 Root 进程里创建。应用管理和权限 Handler 使用上面列出的隐藏 API。SSAID Handler 读写 `settings_ssaid.xml`。文件系统 Handler 不调用这四个 Hidden 类。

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
  │     未连接时抛 IllegalStateException；异常由 safeCall 换成默认值，方法返回的 false 原样传出
  ├─ FileSystemProviderImpl      ← 绑定 FileSystemManagerRootService
  │     └─ FileSystemImpl        ← 实现 IFileSystem
  │           ├─ 普通操作 → libsu-nio FileSystemManager
  │           ├─ 特权操作 → SnapShotRootServiceClient (AIDL)
  │           └─ 压缩 → FileCompressor
  └─ FileCompressor              ← 实现 IFileCompressor.Stub
        ├─ ZstdCompressor / ZstdDecompressor
        └─ TarCompressor / TarDecompressor
```

`IServiceClient` 放在 `api` 模块。`fetchRemote` 只能在主线程调用，返回 `CompletableFuture`。`waitFetch` 只能在工作线程调用，最多等待 `BIND_TIMEOUT`（15 秒）。每次新的绑定或 `unbindService` 都会增加 `bindGeneration`；晚到的连接、断开和 binder death 若代际不一致就丢弃，避免旧连接覆盖新客户端。`waitFetch` 超时后若缓存里的 binder 仍可用，仍返回该客户端。

## 接口设计

### AIDL 接口（跨进程，异步）

| 接口 | 方法数 | 域 |
|------|--------|-----|
| `ISnapShotRootService` | 30+ | 全部 Root 操作 |
| `IFileCompressor` | 7 | 压缩/解压（异步回调） |
| `ICompressCallback` | 4 | `onStart`、`onProgress`、`onDone`、`onError` |
| `ITaskHandler` | 4 | `id`、`state`、`start`、`cancel` |

### 纯 Java 接口（进程内，同步）

| 接口 | 实现类 | 域 |
|------|--------|-----|
| `IPackageManager` | `AppManagerImpl` | 包查询、安装、卸载 |
| `IPermissionManager` | `AppManagerImpl` | 权限、AppOps、SSAID |
| `IFileSystem` | `FileSystemImpl` | 文件操作、tar、压缩 |
| `Providers` | `ProvidersImpl` | 服务绑定和管理 |

### 混合设计决策

| 用 AIDL | 用纯接口 |
|---------|---------|
| 需要异步回调（压缩进度） | 同步调用（查询应用列表） |
| 需要可取消任务 | 性能敏感（避免 IPC 开销） |
| 跨进程安全 | 进程内执行即可 |

## 安全隔离

- Root 进程崩溃不影响 UI 进程
- AIDL 只暴露已声明的操作。`callTarCli` 把参数交给 `libtar-cli.so`
- 压缩和解压的字节流用 `ParcelFileDescriptor` 传递。仍有方法接收路径，见 [安全](cross-cutting/security.md)
- Handler 模式隔离各领域，互不影响

## 相关模块

| 模块 | 职责 |
|------|------|
| [`api`](../modules/api/INDEX.md) | 契约，以及 `IServiceClient` 绑定客户端 |
| [`provider`](../modules/provider/INDEX.md) | 双 Root 服务实现 |
| [`hiddenapi`](../modules/hiddenapi/INDEX.md) | 隐藏 API 访问 |
| [`systemapi`](../modules/systemapi/INDEX.md) | 系统类桩（SSAID SettingsState 等） |
