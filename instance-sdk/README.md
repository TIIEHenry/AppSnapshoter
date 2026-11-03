# instance-sdk

对外控制面的公开 AIDL：`instance-sdk/src/main/aidl/tiiehenry/android/snapshot/instance/IInstanceControl.aidl`，方法是 `String call(String requestJson)`。本模块没有实现，也没有客户端绑定帮助类。

授权、服务和本机 MCP 在 `:app` 里。行为以 [固定实例](../docs/systems/snapshot/INSTANCE.md) 为准。
