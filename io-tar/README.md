# io-tar

JNI 封装 GNU tar。子进程在 `fork` 之后把标准流准备好，再执行包管理器解压到 `nativeLibraryDir` 的 `libtar-cli.so`。源码在 `io-tar/src/main/kotlin/` 与 `io-tar/src/main/jni/`。

APK 内的 `base.apk!/lib/...` 路径不能执行。打包方式见 [构建指南](../docs/guides/getting-started/build.md)。管线见 [压缩管线](../docs/architecture/compression-pipeline.md)。文件清单见 [模块明细](../docs/modules/io-tar/INDEX.md)。
