---
title: "api 模块"
type: module
status: active
updated: 2026-11-07
summary: "进程内接口、压缩器 AIDL 类型和数据类，不含实现"
---

# api 模块

模块入口：[api](../../../api/README.md)。本页是文件清单。

> 源码路径：`api/src/main/aidl/` 和 `api/src/main/java/`

## 概述

契约层，定义 app 侧使用的进程内接口、压缩器 AIDL 类型和数据类。主服务的 `ISnapShotRootService.aidl` 不在这里，在 `provider`；只被它使用的线格式 Parcelable（`RemoteAppInfo`、`AppDetail`、`AppStorage`、`AppStorageDetail`）也在 `provider` 的 `service/bean/`，和 `StatFsResult` 放在一起。`:app` 也要用的 `AppPermission` 留在这里。规则是只放接口和数据类、不写实现。

## AIDL 接口

| 文件 | 职责 |
|------|------|
| `IFileCompressor.aidl` | 压缩/解压入口，返回可取消的 `ITaskHandler`；实现在 app 进程，直接调用，不跨 Binder |
| `ICompressCallback.aidl` | 压缩进度回调（onProgress、onComplete、onError） |
| `ITaskHandler.aidl` | 任务控制（cancel、isCancelled） |
| `AppPermission.aidl` | 应用权限 Parcelable 声明（`ISnapShotRootService` 也用它，`:app` 经 `IPermissionManager` 用它） |

## 纯接口

| 文件 | 职责 |
|------|------|
| `IPackageManager.java` | 包查询、安装/卸载、生命周期控制、启动应用 |
| `IPermissionManager.java` | 权限查询/修改、AppOps、SSAID 管理 |
| `IAppManager.java` | **已弃用** — 合并的包+权限管理接口 |
| `IFileSystem.java` | 文件系统操作（类型、列表、大小计算、tar、压缩） |
| `IProvider.java` | 泛型 Provider 接口（install + provide） |
| `FileSystemProvider.java` | IFileSystem 的抽象 Provider |
| `Providers.java` | 集中 Provider 管理：发起 Root 服务绑定、取各接口、等待连接，以及 `isRootServiceConnected` 和连接监听的注册 |
| `RootConnectionListener.java` | 连接状态监听：两个 Root 服务是否都已连上的值变化时在主线程回调 |

## 数据类

| 文件 | 职责 |
|------|------|
| `AppPermission.java` | 应用权限（Parcelable，含授权状态、模式、操作码）；`OP_NONE`（-1，与 `AppOpsManager.OP_NONE` 相同）表示该权限没有对应的 AppOp，`:app` 用它而不依赖 `hiddenapi` |
| `UserInfoHide.kt` | 隐藏用户信息。不可变 `data class`，作 `appsList` 的 Map 键 |
| `IFileType.java` | 文件类型常量（NONE=-1, FILE=0, DIR=1, SYMLINK=2, OTHER=3） |
| `CompressorAlgorithms.java` | 压缩算法常量（TAR, ZSTD） |
| `CompressErrorCode.kt` | 任务错误码：`ITaskHandler.start()` 的返回值与 `ICompressCallback.onError` 的 `code`（`OK=0`，失败为负，`ERR_CANCELLED` 优先于其他失败） |

## 设计约束

- `IPackageManager`、`IPermissionManager`、`IFileSystem` 和 AIDL 只放接口与数据类，不写 Root 业务实现。
- Root 服务的绑定实现在 `provider` 的 `RootServiceBinding`（原 `IServiceClient` 于 [r01-3](../../../dev/reviews/2026-11-06-architecture/r01-module-boundaries.md) 迁出并合并），本模块不放实现。`Providers` 是接口，连接规则见 [Root 服务架构 · 连接生命周期](../../architecture/root-service.md#连接生命周期)。
- 会改系统状态的调用返回 `boolean`，失败不再用 `void` 吞掉。目前包括 `forceStopPackage`、`suspendPackage`、`unsuspendPackage`、`setAppPermission`、`setAppPermissions`、`setOpsMode`、`resetAppOps`、`setPackageSsaidAsUser`。
- `getPermissions`、`getPackageSsaidAsUser` 读不到时抛异常，不返回空列表或 null 冒充「没有」；返回空才表示确实没有。
- `IFileSystem.extractTarFromFd(ParcelFileDescriptor, String)` 从已经打开的描述符解压 tar。调用方保留自己的那份描述符。返回 `fs.TarExtractResult`（Parcelable，`CompressErrorCode` 加原因；声明在 `src/main/aidl/.../fs/TarExtractResult.aidl`，Root AIDL 也直接返回它）：tar 失败是 `ERR_TAR_FAILED` 并带 stderr 摘要，目标不在允许域是 `ERR_ARGV_REJECTED`。
- `IFileSystem.moveExtracted(source, target)` 只用于发布解压结果：Root 侧要求两条路径都在解压允许域内才改名。其他改名用 `move`。
- `IFileSystem.deleteExtractScratch(path)` 只删中断的恢复留下的 `.{包名}.extract-{uuid}`：Root 侧再按名字和同一个允许域判断，不跟随符号链接（AS-38.3）。
- 任务契约写在 `ITaskHandler.aidl` 的注释里：`int start()` 同步阻塞到终态并返回 `CompressErrorCode`，至多执行一次；返回时恰好已有一次终态回调（`onDone`，或带同一错误码的 `onError`），之后不再有 `onProgress`；`cancel()` 线程安全，正在运行的 `start()` 返回 `ERR_CANCELLED`。没有 `state()`，调用方只看返回值。
- `IFileSystem.stopTar(stdOut)` 结束以该 stdout 启动的 Root 侧 tar（tar 阻塞在读源、不再写输出时也能结束）；在 tar 启动之前调用则拒绝那次启动。
- `IFileSystem.listDir` 在路径不存在、不是目录或远端失败时也返回空表；要据列表删除或注销东西的调用方用 `listDirOrNull`，它只在可读的空目录返回空表，读不到返回 null。
- `IFileSystem.chownRecursive`、`getFileSecurityContext`、`setFileSecurityContext` 由 Root 进程执行；`chownRecursive` 用 argv `chown -hR`，不可用时逐项 `Os.lchown`，都不跟随符号链接。`chownRecursive` 和 `setFileSecurityContext` 返回空串表示成功，否则返回失败原因；`getFileSecurityContext` 读不到时返回空串。

## 混合 AIDL/纯接口设计

| 接口 | 类型 | 原因 |
|------|------|------|
| `IFileCompressor` | AIDL 类型，进程内调用 | 定义成 AIDL 是为了回调和可取消任务；目前实现在 app 进程，`ITaskHandler.start()` 同步阻塞 |
| `IPackageManager` | 纯 Java | 同步调用，进程内执行 |
| `IPermissionManager` | 纯 Java | 同步调用，进程内执行 |
| `IFileSystem` | 纯 Java | 同步调用，进程内执行 |

## 相关架构

- [Root 服务架构](../../architecture/root-service.md)
- [压缩管线](../../architecture/compression-pipeline.md)
