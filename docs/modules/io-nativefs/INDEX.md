---
title: "io-nativefs 模块"
type: module
status: active
updated: 2026-11-07
summary: "JNI 原生文件系统操作，2 个文件，FTS 遍历计算目录大小"
---

# io-nativefs 模块

模块入口：[io-nativefs](../../../io-nativefs/README.md)。本页是文件清单。

> 源码路径：`io-nativefs/src/main/kotlin/` 和 `io-nativefs/src/main/jni/`

## 概述

通过 JNI + C++ 实现高性能文件系统操作。仅 2 个源文件（1 Kotlin + 1 C++）。

## 源文件

| 文件 | 语言 | 职责 |
|------|------|------|
| `NativeFileSystem.kt` | Kotlin | JNI 接口声明 |
| `native-filesystem.cpp` | C++ (76行) | JNI 实现 |

## API

```kotlin
object NativeFileSystem {
    fun calculateTreeSize(path: String): Long  // 递归目录大小
}
```

## 实现细节

- **目录遍历**：使用 POSIX `fts_open`/`fts_read`/`fts_close`（File Tree Walk），性能远超 Java `File.listFiles()` 递归
- **缺失的根目录**：`calculateTreeSize` 返回 0，不抛异常。存储扫描会问 obb、media 这些多数应用没有的路径
- **不可读的子项**：仍然失败并抛 `IOException`。调用方要自己接住，不能让一次失败停掉整次扫描或把压缩任务留在运行中
- **UID/GID 查询**：本模块不提供。属主查询走 `IFileSystem.getUid` / `getGid`（`FileSystemHandler`），原 JNI `getUid` / `getGid` 无调用方且跟随符号链接，已删除（[r01-3](../../../dev/reviews/2026-11-06-project/r01-contracts-native.md)）
- **构建**：NDK 25.2.9519653 + CMake 3.22.1

## 依赖关系

- 被 `provider` 模块引用（`FileSystemHandler`、`PackageManagerDelegate` 用于计算目录大小）
