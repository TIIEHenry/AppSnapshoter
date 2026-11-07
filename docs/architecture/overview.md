---
title: "系统架构总览"
type: architecture
status: active
updated: 2026-11-07
summary: "AppSnapshoter 模块关系、依赖图、按进程分层、技术栈和核心架构模式"
---

# 系统架构总览

本页只做导航和概览。进程拓扑与 Root 通道以 [Root 服务架构](root-service.md) 为准，安全不变量与对外控制面以 [安全策略](cross-cutting/security.md) 为准，存储布局以 [存储策略](cross-cutting/storage.md) 为准，压缩管线以 [压缩管线](compression-pipeline.md) 为准。

## 模块依赖图

```mermaid
graph TD
    app[":app<br/>UI 层 · 对外控制面"]
    instancesdk[":instance-sdk<br/>对外 AIDL"]
    api[":api<br/>进程内接口 + 压缩器 AIDL 类型"]
    provider[":provider<br/>app 进程客户端 + Root 服务"]
    hiddenapi[":hiddenapi<br/>隐藏 API"]
    systemapi[":systemapi<br/>系统桩"]
    ionativefs[":io-nativefs<br/>JNI 文件系统"]
    iotar[":io-tar<br/>JNI TAR · 内嵌 GNU tar"]
    iozstd[":io-zstd<br/>JNI ZSTD · 内嵌 zstd-jni"]

    app --> api
    app --> instancesdk
    app --> provider
    provider --> api
    provider --> hiddenapi
    provider --> systemapi
    provider --> ionativefs
    provider --> iotar
    provider --> iozstd
```

`app/src/test/.../ModuleDependencyGraphTest` 解析各模块 `build.gradle.kts` 里的 `project(":x")`，和上图及 AGENTS.md 的「模块依赖」一句比对，三处必须一致。`app` 不直接依赖 `hiddenapi`，它唯一要的常量 `OP_NONE` 在 `api` 的 `AppPermission`。同一测试还检查 `provider` 及其依赖（`api`、`systemapi`、`hiddenapi`、`io-*`）的源码不出现 app 的包名 `tiiehenry.android.app.snapshot`（`instance-sdk` 是给外部调用方的契约，不在此列）：下层要用 app 的身份时由上层传入，例如 `ProvidersImpl` 把 `context.packageName` 交给 `SnapShotRootServiceClient`，`SsaidManagementHandler` 用 `provider` 自己的 `BuildConfig.DEBUG` 决定 `SettingsState` 是否记录历史。

## 分层架构（按进程）

模块和进程不是一一对应：`provider` 一半在 app 进程，一半在 Root 进程。下图按进程画，以 [Root 服务架构](root-service.md) 的客户端图为准。

```
App 进程（UID: app）
├─ UI 层 (:app)
│   MainActivity · LauncherFragment · TimelineFragment
│   SnapshotViewModel · AppsViewModel · TimelineViewModel · LauncherViewModel
│   ViewBinding + DataBinding · Material3 · Navigation
├─ 对外控制面 (:app，契约在 :instance-sdk)
│   InstanceControlService · InstanceProvider · McpInstanceServer
├─ 契约 (:api)
│   IAppManager · IPackageManager · IPermissionManager · IFileSystem
│   IFileCompressor · ICompressCallback · ITaskHandler（AIDL 类型，进程内直接调用）
├─ 客户端 (:provider 的 app 进程部分)
│   ProvidersImpl · AppManagerImpl · FileSystemProviderImpl
│   FileSystemImpl（普通操作走 libsu-nio，特权操作走主服务）
│   FileCompressor → Zstd/Tar Compressor/Decompressor（ZSTD 计算在本进程，用 :io-zstd）
└─ libsu 主 shell（AppShell，只用于 root 检测和启动 Root 服务）
        │ ISnapShotRootService (AIDL)        │ FileSystemManager (libsu-nio)
        ▼                                    ▼
Root 进程（UID: root）
├─ SnapshotRootService.Impl (:provider)
│   ├─ AppManagementHandler（PackageManagerDelegate + ProcessManager + AppLauncher）
│   ├─ PermissionManagementHandler
│   ├─ SsaidManagementHandler（用 :systemapi 的 SettingsState 桩）
│   └─ FileSystemHandler
│        ├─ 压缩：ProcessBuilder 启动 libtar-cli.so
│        ├─ 解压：TarJNI（:io-tar）fork + execve
│        └─ 目录大小：NativeFileSystem（:io-nativefs）
├─ FileSystemManagerRootService (:provider，libsu-nio)
└─ 隐藏 API：:hiddenapi（@RefineAs 字节码精化）
```

## 核心架构模式

### 1. 双 Root 服务 IPC

```
App 进程                              Root 进程
─────────                            ─────────
ProvidersImpl ────── AIDL ─────────→ SnapshotRootService
  ├─ AppManagerImpl                    ├─ AppManagementHandler
  ├─ FileSystemImpl                    ├─ PermissionManagementHandler
  │    └─ FileCompressor              ├─ SsaidManagementHandler
  │         ├─ ZstdCompressor         └─ FileSystemHandler
  │         └─ TarCompressor
  └─ FileSystemProviderImpl ── AIDL ──→ FileSystemManagerRootService
       (libsu-nio FileSystemManager)       (高效文件 I/O)
```

- **SnapshotRootService**：主 AIDL 服务，4 个领域 Handler
- **FileSystemManagerRootService**：libsu-nio `FileSystemManager` binder，高效文件读写
- App 层通过 `Providers` 接口访问，不直接引用实现类

### 2. 压缩管线

```
应用数据 → NativeFileSystem.calculateTreeSize() (预估大小)
         → createTarArchive() → stdout FIFO
         → FlowableStreamParallelCopier (128KB 双线程)
         → ZstdOutputStream (级别 1-19)
         → ParcelFileDescriptor → .tar.zst
```

### 3. MVVM 模式

| ViewModel | 实例化方式 | 职责 |
|-----------|-----------|------|
| `SnapshotViewModel` | `SnapshotApp.onCreate()` 直接实例化，界面经 `SnapshotApp.getViewModel()` 取得；不继承 androidx `ViewModel`，不进任何 `ViewModelStore` | `AppDataRepository` 的转发层（分组和应用数据实际由 repository 持有），另承载导航事件和批处理门闩 |
| `LauncherViewModel` | ViewModelProvider | 恢复操作和分组导航 |
| `AppsViewModel` | ViewModelProvider | 多维过滤应用列表 |
| `TimelineViewModel` | ViewModelProvider | 时间范围查询和批量操作 |

### 4. 配置持久化

MMKV 只存本机状态（分组登记、存档 Tab 顺序、时间线预设、各分组和分组集的 `rootPath`、对外服务同意名单等），不随 Syncthing 同步。分组的快照项、排除和动作配置是分组目录里的 `items.json`、`excludes.json`、`action.json`，应用配置在快照根的 `app_configs/`，都随快照目录同步。实例和键的完整清单见 [存储策略](cross-cutting/storage.md)。

## 统计

文件数和方法数不在这里手写，需要时按源码现数。

| 指标 | 数量 |
|------|------|
| Gradle 模块 | 9 |
| Root 服务 | 2 |
| ViewModel | 4 |
| JNI 模块 | 3（nativefs + tar + zstd） |

## 技术栈

| 类别 | 技术 |
|------|------|
| 语言 | Kotlin（app, provider）、Java（api）、C/C++（io-*） |
| UI | ViewBinding + DataBinding、Material3、Navigation Component |
| 异步 | Kotlin Coroutines、Flow、StateFlow |
| 存储 | MMKV（本机状态）、JSON 文件（可同步的配置）、文件系统（快照） |
| 序列化 | FastJSON2（主）、Moshi、Gson（可用） |
| 图片 | Glide（kapt） |
| Root | libsu（Magisk/KernelSU/APatch） |
| 压缩 | ZSTD + TAR（JNI 原生） |
| 构建 | Gradle 9.2.1、AGP 9.0.0、Kotlin 2.3.0、Java 21 |
| Android | compileSdk 36、minSdk 28、NDK 25.2.9519653 |
