# api

Root 服务的契约：AIDL 与进程内 Java 接口、数据类。源码在 `api/src/main/aidl/` 和 `api/src/main/java/`。这里不写实现。

`IAppManager` 与 `IFileSystem` 是进程内接口；压缩管线的 `IFileCompressor` 是 AIDL。`IServiceClient` 是绑定客户端基类，不是业务接口。会改系统状态的包管理、权限和 AppOps 方法返回 `boolean`。恢复解压使用 `IFileSystem.extractTarFromFd`。调用关系见 [Root 服务](../docs/architecture/root-service.md)。文件清单见 [模块明细](../docs/modules/api/INDEX.md)。
