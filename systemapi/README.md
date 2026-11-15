# systemapi

Android 框架内部类的编译期桩，供 `provider` 引用。本模块不引用 app 的包名或 `BuildConfig`，需要的构建信息由 `provider` 经构造参数传入。源码在 `systemapi/src/main/java/`。这些是实现桩，不是空壳。设备启动类路径上有同名类时运行的是系统那份，只能调用系统版本也有的方法。`provider` 的 `SsaidXml` 用这里的 XML 解析和序列化类逐条编辑 `settings_ssaid.xml`；原来的 `SettingsState` 系列已删除。二进制 XML 和 `FastDataOutput` 拒绝长于 65535 字节的数组。截断的 `settings_ssaid.xml` 由读取方检查：见到 `<settings>` 且该元素已经闭合才算读完；缺 `<settings>`，或还在元素内部就遇到文件尾，都拒绝。本模块的 `KXmlParser` 副本在深度大于 0 时遇到文件尾会抛出 `XmlPullParserException`。

文件清单见 [模块明细](../docs/modules/systemapi/INDEX.md)。
