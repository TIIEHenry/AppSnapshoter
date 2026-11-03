# provider

Root 进程里的服务实现：主 AIDL 服务和文件 I/O 服务。源码在 `provider/src/main/java/` 与 `provider/src/main/aidl/`，测试在 `provider/src/test/`。

界面通过 `Providers` 进来，不直接依赖这里的内部类型。破坏性操作的顺序见 [决策](../docs/decisions/snapshot-operation-safety.md)。文件清单见 [模块明细](../docs/modules/provider/INDEX.md)。
