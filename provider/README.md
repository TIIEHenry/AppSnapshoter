# provider

本模块同时承载两种角色。Root 进程里是服务实现：主 AIDL 服务 `SnapshotRootService`（四个 Handler）和文件 I/O 服务 `FileSystemManagerRootService`。app 进程里是客户端：`ProvidersImpl`、`AppManagerImpl`、`FileSystemImpl`，以及 `FileCompressor` 和各压缩器，ZSTD 压缩和解压的计算在 app 进程。进程拓扑和连接生命周期见 [Root 服务](../docs/architecture/root-service.md)。源码在 `provider/src/main/java/` 与 `provider/src/main/aidl/`，测试在 `provider/src/test/`。

界面通过 `Providers` 进来，不直接依赖这里的内部类型。破坏性操作的顺序见 [决策](../docs/decisions/snapshot-operation-safety.md)。文件清单见 [模块明细](../docs/modules/provider/INDEX.md)。
