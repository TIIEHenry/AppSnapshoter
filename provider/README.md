# provider

本模块同时承载两种角色。Root 进程里是服务实现：主 AIDL 服务 `SnapshotRootService`（四个 Handler）和文件 I/O 服务 `FileSystemManagerRootService`。app 进程里是客户端：`ProvidersImpl`、`AppManagerImpl`、`FileSystemImpl`，以及 `FileCompressor` 和各压缩器，ZSTD 压缩和解压的计算在 app 进程。进程拓扑和连接生命周期见 [Root 服务](../docs/architecture/root-service.md)。源码在 `provider/src/main/java/` 与 `provider/src/main/aidl/`，测试在 `provider/src/test/`。

界面通过 `Providers` 进来，不直接依赖这里的内部类型。对 `:app` 的公开面只有 `appmanager.ProvidersImpl`（在 `SnapshotApp` 里构造）和纯路径校验 `filesystem.ExtraItemTargets`（两个进程共用一张允许域表），其余 Kotlin 类都是 `internal`；新增类默认也写 `internal`。仍为 public 的只有框架或 Java 需要的：两个 `RootService` 子类、AIDL 里的 Parcelable（`service/bean/`）、Java 的 `SnapShotRootServiceClient`、`nota.io.StreamParallelCopier`、`nota.lang.reflect.ReflectionCache`。`app` 的 `BoundaryImportTest` 扫描 `app/src/main`，拦住对这些类型和 libsu 的直接引用，清单见 [模块明细 · 公开面](../docs/modules/provider/INDEX.md#对-app-的公开面)。破坏性操作的顺序见 [决策](../docs/decisions/snapshot-operation-safety.md)。文件清单见 [模块明细](../docs/modules/provider/INDEX.md)。
