---
title: "压缩系统"
type: system
status: active
updated: 2026-11-07
summary: "TAR+ZSTD 压缩管线，双线程并行流拷贝，三阶段协程管线"
---

# 压缩系统

## 概述

压缩系统负责将应用数据打包并压缩为 `.tar.zst`。压缩侧用命名 FIFO 把 tar 的输出交给 ZSTD。恢复侧先打开源文件，经匿名管道把解压后的字节交给 `extractTarFromFd`，成功后才用临时目录替换目标目录。

## 技术方案

| 阶段 | 模块 | 实现类 | 技术 |
|------|------|--------|------|
| 文件遍历 | io-nativefs | `NativeFileSystem` | FTS + stat (C++) |
| TAR 打包 | provider | Root 进程 `FileSystemHandler.callTarCli` → `ProcessBuilder` 启动 `libtar-cli.so` | 标准流重定向到 FIFO；父进程死亡信号由 `tar-cli.c` 按环境变量 `SNAPSHOT_TAR_PARENT` 在 `main` 前设置，无超时（取消经 `stopTar`）；启动前 argv 过 `TarArgvValidator`、每个成员过 `RootArchiveSources`（解压允许域并集或已安装 APK）、三个 I/O 路径过 `TarIoPaths`（只在本应用缓存目录内），被拒返回 -2 |
| TAR 解包 | io-tar | `TarJNI` → exec `libtar-cli.so` | fork() + dup2() + execve，`PR_SET_PDEATHSIG`；argv 固定为 `tar -xpf - -C <目标>` 并同样过 `TarArgvValidator`；目标目录先经 `RootExtractTargets` 按额外项目允许域的并集判断（含解析符号链接后的路径）；失败以 `TarExtractResult` 返回错误码和 stderr 摘要；解压后替换目标的改名经 `moveExtracted`，同样限定在并集内 |

两条 tar 路径都只对本应用 uid 开放（`RootCallers`），参数规则见 [压缩管线 · tar 进程的两条启动路径](../../architecture/compression-pipeline.md#tar-进程的两条启动路径) 与 AS-13。
| ZSTD 压缩 | io-zstd | `ZstdOutputStream` | zstd-jni (C) |
| 流式传输 | provider | `FlowableStreamParallelCopier`、`ReliablePipeTransfer` | 压缩用 FIFO；恢复用匿名管道 |
| 管线编排 | provider | `FileCompressor` → `ZstdCompressor` | 协程三阶段 |

## 压缩算法

### ZSTD（默认）

用户级压缩级别 1-9 映射到 ZSTD 级别 1-19（非线性映射，`ZstdCompressor.mapToZstdLevel()`）。

### TAR（APK 专用）

`.apk` 文件路由到 `TarCompressor`，仅打包不压缩（APK 本身已压缩，再压缩无收益）。

## 解压流程

| 格式 | 实现类 | 流程 |
|------|--------|------|
| `.tar.zst` | `ZstdDecompressor` | 先打开源文件，`ZstdInputStream` 写入匿名管道，`extractTarFromFd` 解到临时目录，成功后再替换目标 |
| `.tar` | `TarDecompressor` | 同样经匿名管道调用 `extractTarFromFd`，不走命名 FIFO |

## 校验

`FileCompressor.checkFileValid()` 通过文件大小 + MD5 校验完整性。

## 涉及模块

| 模块 | 说明 |
|------|------|
| [`io-tar`](../../modules/io-tar/INDEX.md) | 内嵌 GNU tar；解压经 `TarJNI` fork，压缩侧由 `provider` 的 `ProcessBuilder` 启动同一个可执行文件 |
| [`io-zstd`](../../modules/io-zstd/INDEX.md) | 内嵌 zstd-jni，流式 API |
| [`io-nativefs`](../../modules/io-nativefs/INDEX.md) | FTS 遍历、stat 查询 |
| [`provider`](../../modules/provider/INDEX.md) | 管线编排、压缩器实现 |
| [`api`](../../modules/api/INDEX.md) | `IFileCompressor`、`ICompressCallback` |

## 相关文档

- [压缩管线架构](../../architecture/compression-pipeline.md) — 详细流程图和性能设计
