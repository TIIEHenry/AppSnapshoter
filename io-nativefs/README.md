# io-nativefs

JNI 文件系统：用 POSIX FTS 遍历计算目录大小。源码在 `io-nativefs/src/main/kotlin/` 与 `io-nativefs/src/main/jni/`。

它不决定备份范围，只提供遍历。管线位置见 [压缩管线](../docs/architecture/compression-pipeline.md)。文件清单见 [模块明细](../docs/modules/io-nativefs/INDEX.md)。
