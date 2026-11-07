---
title: "systemapi 模块"
type: module
status: active
updated: 2026-11-07
summary: "Android 框架内部类桩，25 个文件，XML/Settings/系统属性实现"
---

# systemapi 模块

模块入口：[systemapi](../../../systemapi/README.md)。本页是文件清单。

> 源码路径：`systemapi/src/main/java/`

## 概述

提供 Android Framework 内部类的完整实现桩（非空壳），使 `provider` 在编译时可以引用这些类。24 个源文件。本模块不引用 app 的包名或 `BuildConfig`：`SettingsStateApi26` 与 `SettingsStateApi31` 是否在内存里记录最近 20 次操作（`mHistoricalOperations`）由构造参数 `recordHistory` 决定，`SsaidManagementHandler` 传 `provider` 自己的 `BuildConfig.DEBUG`。两者写盘时先在锁内复制当前设置代际，再在锁外写入，避免序列化正在被修改的表。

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

### Settings Provider
| 类 | 职责 |
|---|------|
| `SettingsState` | 设置状态管理接口。`persistSyncLocked()` 撤掉待执行的延迟写，在调用线程写盘并返回是否成功，失败不重排 |
| `SettingsStateApi26` | API 26+ 实现（SSAID 读写）。写盘前在锁内按 `mWriteGeneration` 复制 `Setting`，再在锁外序列化 |
| `SettingsStateApi31` | API 31+ 实现（SSAID 读写），写盘顺序与 Api26 相同 |

两个实现在文件不存在、或文件为 0 字节（Api31 还要求没有 `.fallback`）时按新文件处理，版本记为 `SETTINGS_VERSION_NEW_ENCODING`（121）；写盘经 `versionForWrite` 兜底，版本不低于 121，`null` 属性不落成 `"null"`。单测：`systemapi/src/test/.../SettingsStateEncodingTest`。

### 其他
| 类 | 职责 |
|---|------|
| `KXmlParser` / `KXMLSerializer` | KXML 解析器。标签未闭合就遇到文件尾时抛错，不把它当成正常结束 |
| `libcore.internal.StringPool` | 字符串池 |
| `libcore.io.IoUtils` | I/O 工具 |
| `libcore.util.HexEncoding`、`XmlObjectFactory` | 编码和工厂 |
| `DisplayControl` | 显示控制接口 |

## 依赖关系

- 只被 `provider` 模块引用（SsaidManagementHandler 使用 SettingsState，FileSystemHandler 使用 XML 工具）
- 无模块依赖
