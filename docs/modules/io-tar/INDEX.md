---
title: "io-tar 模块"
type: module
status: active
updated: 2026-11-07
summary: "JNI TAR 归档，内嵌 GNU tar，子进程 exec 已解压的 libtar-cli.so"
---

# io-tar 模块

模块入口：[io-tar](../../../io-tar/README.md)。本页是文件清单。

> 源码路径：`io-tar/src/main/kotlin/` 和 `io-tar/src/main/jni/`

## 概述

JNI 封装 GNU tar。父进程 `fork()` 之后，子进程把标准流 `dup2` 好，再 `execve` 旁边的 `libtar-cli.so`。这个文件必须由包管理器解到 `nativeLibraryDir`（见构建指南的原生库打包），APK 内的 `base.apk!/lib/...` 路径不能执行。

本模块的 fork 路径只用于解压（`extractTar`、`extractTarFromFd`）。压缩侧不经 `TarJNI`：`provider` 的 `FileSystemHandler.callTarCli` 用 Java `ProcessBuilder` 启动同一个 `libtar-cli.so`，下面的步骤对压缩不成立。压缩侧的父进程死亡信号由 `tar-cli.c` 里的构造函数在 `main` 之前设置：环境变量 `SNAPSHOT_TAR_PARENT` 是启动方 pid，读后删掉，`prctl(PR_SET_PDEATHSIG, SIGTERM)` 后 `getppid()` 对不上或变量不是正整数就以 127 退出；没有这个变量（解压路径）时什么也不做。见 [压缩管线](../../architecture/compression-pipeline.md)。

## 源文件

| 文件 | 语言 | 职责 |
|------|------|------|
| `TarJNI.kt` | Kotlin | JNI 接口 |
| `jni.cpp` | C++ | JNI：fork + dup2 + exec `libtar-cli.so` |
| `tar/gnu/` | C (~64,000行) | 内嵌 GNU tar 完整实现 |
| `tar-gnu-embedded/` | C | 内嵌系统/POSIX 头文件（交叉编译用） |
| `tar-config/config.h` | C | 构建配置 |

## API

```kotlin
object TarJNI {
    fun bindExecutable(path: String)
    fun callCli(pipeFile: String?, stdOut: String, stdErr: String, argv: Array<String>): Int
    fun callCliWithInputFd(inputFd: Int, stdOut: String, stdErr: String, argv: Array<String>): Int
}
```

## 实现细节

1. Java 把 `nativeLibraryDir/libtar-cli.so` 绑给 `TarJNI.bindExecutable`。这条路径必须是已解压且可执行的普通文件。
2. `fork()` 创建子进程
3. 子进程通过 `dup2()` 重定向 STDIN/STDOUT/STDERR 到文件描述符
4. STDIN 支持 FIFO（命名管道）或已打开的描述符
5. `prctl(PR_SET_PDEATHSIG)` 设置父进程死亡信号，随后用 `getppid()` 与 `fork()` 前记下的父 pid 比较，不等就退出；有 child subreaper（Magisk / KernelSU）时孤儿不会被 init 收养，不能用 `getppid() == 1` 判断。输出和错误路径为空或以 `/` 结尾时，在创建临时文件这一步就失败，不启动 tar
6. `execve("libtar-cli.so")`。`dladdr` 只在没有绑定路径时兜底，并且拒绝带 `!` 的 APK 内部路径
7. 父进程通过 `waitpid()` 捕获退出状态

## 构建

- NDK 25.2.9519653 + CMake 3.22.1。链接加 `-Wl,-z,max-page-size=16384`，`libtar-cli.so` 的 LOAD 段按 16 KB 对齐。
- CMakeLists.txt 位于 `src/main/jni/`

## 相关系统

- [压缩系统](../../systems/compression/INDEX.md) — TAR 打包是压缩管线第一阶段
- [压缩管线架构](../../architecture/compression-pipeline.md)
