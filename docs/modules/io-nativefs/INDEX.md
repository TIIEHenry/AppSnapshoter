---
title: "io-nativefs 模块"
type: module
status: active
updated: 2026-11-12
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
    @Throws(IOException::class)
    fun calculateTreeSize(path: String): Long  // 递归目录大小；失败抛 IOException
}
```

## 实现细节

- **目录遍历**：使用 POSIX `fts_open`/`fts_read`/`fts_close`（File Tree Walk），性能远超 Java `File.listFiles()` 递归
- **缺失的根目录**：`calculateTreeSize` 返回 0，不抛异常。存储扫描会问 obb、media 这些多数应用没有的路径
- **遍历途中消失的子项**：非根层级（`fts_level > 0`）且 `errno == ENOENT` 的 `FTS_NS`、`FTS_DNR` 跳过，不算失败，已累加的大小保留。`FTS_DNR` 的目录自身块数已在前序 `FTS_D` 计过，不再加。根层级 `ENOENT` 仍返回 0
- **其他失败**：`EACCES`、`ENAMETOOLONG`、`FTS_ERR`、遍历结束时 `errno != 0` 仍整次失败并抛 `IOException`，消息含路径和 errno，不提交部分和。直接调用本模块得到的是这个受检异常。经 Root 服务的 `calculateTreeSize` 时改抛 `IllegalStateException`，消息原样保留路径和 errno，才能跨 Binder 送到 app 进程，而不是变成 0（AS-43）
- **不可读的子项**：见上一条。调用方要自己接住，不能让一次失败停掉整次扫描或把压缩任务留在运行中
- **UID/GID 查询**：本模块不提供。属主查询走 `IFileSystem.getUid` / `getGid`（`FileSystemHandler`），原 JNI `getUid` / `getGid` 无调用方且跟随符号链接，已删除（[r01-3](../../../dev/reviews/2026-11-06-project/r01-contracts-native.md)）
- **构建**：NDK 25.2.9519653 + CMake 3.22.1。链接加 `-Wl,-z,max-page-size=16384`，LOAD 段按 16 KB 对齐。

## 依赖关系

- 被 `provider` 模块引用（`FileSystemHandler`、`PackageManagerDelegate` 用于计算目录大小）
