# instance-sdk

对外控制面的公开 AIDL：`instance-sdk/src/main/aidl/tiiehenry/android/snapshot/instance/IInstanceControl.aidl`，方法是 `String call(String requestJson)`。本模块没有实现，也没有客户端绑定帮助类，也没有 Parcelable：请求和结果都是 JSON 字符串。

扩展契约时只往 JSON 里加可选字段，旧调用方忽略不认识的字段；不要在 AIDL 里插入方法，必须加方法时只追加在末尾，保持已有事务号。创建、更新实例的结果可带 `warnings` 数组，取值见 [固定实例 · 对外 SDK](../docs/systems/snapshot/INSTANCE.md#service-与-provider)。

授权、服务和本机 MCP 在 `:app` 里。行为以 [固定实例](../docs/systems/snapshot/INSTANCE.md) 为准。
