# io-zstd

内嵌 zstd-jni，提供流式压缩和解压。源码在 `io-zstd/src/main/kotlin/` 与 `io-zstd/src/main/jni/`。

恢复侧使用匿名管道，失败时关闭描述符并传播错误，见 [安全顺序](../docs/decisions/snapshot-operation-safety.md)。管线见 [压缩管线](../docs/architecture/compression-pipeline.md)。文件清单见 [模块明细](../docs/modules/io-zstd/INDEX.md)。
