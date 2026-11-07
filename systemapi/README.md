# systemapi

Android 框架内部类的编译期桩，供 `provider` 和 `hiddenapi` 引用。源码在 `systemapi/src/main/java/`。这些是实现桩，不是空壳。SSAID 用的 `SettingsStateApi26` / `SettingsStateApi31` 在锁内复制设置后再写盘；`persistSyncLocked()` 在调用线程同步写盘并返回是否成功。二进制 XML 和 `FastDataOutput` 拒绝长于 65535 字节的数组。`KXmlParser` 在标签尚未闭合时遇到文件尾会抛出 `XmlPullParserException`。

文件清单见 [模块明细](../docs/modules/systemapi/INDEX.md)。
