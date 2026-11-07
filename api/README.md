# api

app 侧用的契约：进程内门面接口（`Providers`、`IAppManager`、`IFileSystem` 等）、压缩管线的 AIDL 类型和共享数据类。Root 服务的主 AIDL `ISnapShotRootService` 及只有它用的 Parcelable 在 `provider`。源码在 `api/src/main/aidl/` 和 `api/src/main/java/`。这里不写实现。

`IAppManager` 与 `IFileSystem` 是进程内接口；压缩管线的 `IFileCompressor` 是 AIDL 类型，但实现在 app 进程，直接调用、不跨 Binder。`IServiceClient` 是绑定客户端基类，带绑定实现，是「这里不写实现」的已知例外，计划迁到 `provider`，不要照它再往这里加实现。会改系统状态的包管理、权限和 AppOps 方法返回 `boolean`。恢复解压使用 `IFileSystem.extractTarFromFd`。调用关系见 [Root 服务](../docs/architecture/root-service.md)。文件清单见 [模块明细](../docs/modules/api/INDEX.md)。
