---
title: "systemapi 模块"
type: module
status: active
updated: 2026-11-07
summary: "Android 框架内部类桩，21 个文件，XML/系统属性实现"
---

# systemapi 模块

模块入口：[systemapi](../../../systemapi/README.md)。本页是文件清单。

> 源码路径：`systemapi/src/main/java/`

## 概述

提供 Android Framework 内部类的完整实现桩（非空壳），使 `provider` 在编译时可以引用这些类。21 个源文件。本模块不引用 app 的包名或 `BuildConfig`。同名类在设备的启动类路径上存在时，运行时用的是系统那份，所以调用方只能用系统版本也有的方法（例如 `XmlUtils.makeTyped` 在 Android 12 以前的系统里没有）。

原来的 `SettingsState`、`SettingsStateApi26`、`SettingsStateApi31` 已删除（2026-11-07，agent:ssaid-fixer）：它们整份重写 `settings_ssaid.xml`，把版本 -1 抬成 121、去掉 `tag="null"`，root 进程新建的文件还是 `root:root 0644`。SSAID 现在由 `provider` 的 `SsaidXml` 逐条编辑，见 [provider 模块](../provider/INDEX.md) 与 AS-03.7、AS-03.8。读取时同目录的 `.bak` 是普通文件就只读它，否则只读主文件，不打开 `.new`（AS-45）。

## 关键类

### Android 核心
| 类 | 职责 |
|---|------|
| `android.os.SystemProperties` | 系统属性完整实现（native 方法、变更回调、摘要生成） |
| `android.util.TypedXmlSerializer` | 类型化 XML 序列化接口 |
| `android.util.TypedXmlPullParser` | 类型化 XML 解析接口 |
| `android.util.XmlApi30` | API 30+ XML 实现 |

### 内部工具（`com.android.internal.util`）
| 类 | 职责 |
|---|------|
| `BinaryXmlPullParser` / `BinaryXmlSerializer` | 二进制 XML 解析/序列化 |
| `FastDataInput` / `FastDataOutput` | 快速二进制 I/O；输出侧拒绝长于 65535 字节的数组 |
| `FastXmlSerializer` | 快速 XML 序列化 |
| `HexDump`、`ModifiedUtf8` | 编码工具 |
| `XmlUtils`、`XmlPullParserWrapper`、`XmlSerializerWrapper` | XML 工具 |

### 其他
| 类 | 职责 |
|---|------|
| `KXmlParser` / `KXMLSerializer` | KXML 解析器。副本在深度大于 0 时遇到文件尾会抛 `XmlPullParserException`。SSAID 文本是否完整由读取方检查：见到 `<settings>` 且该元素已经闭合才算读完；缺 `<settings>`，或还在元素内部就遇到文件尾，都拒绝 |
| `libcore.internal.StringPool` | 字符串池 |
| `libcore.io.IoUtils` | I/O 工具 |
| `libcore.util.HexEncoding`、`XmlObjectFactory` | 编码和工厂 |
| `DisplayControl` | 显示控制接口 |

## 依赖关系

- 只被 `provider` 模块引用（`SsaidXml` 用 `KXmlParser`、`FastXmlSerializer` 和二进制 XML 读写 `settings_ssaid.xml`，`SystemSsaidFile` 读 `XmlApi30.ENABLE_BINARY_DEFAULT`）
- 无模块依赖
