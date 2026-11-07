# 进程内压缩沿用 AIDL 类型

状态：当前有效。范围：`IFileCompressor`、`ICompressCallback`、`ITaskHandler` 的定义方式和压缩器所在进程。决策：用户 2026-11-07 在对话中同意；记录：agent:spec-writer，2026-11-07。

对应需求：无。本篇记录现状为什么保持，不改变行为。

来源：[r06-4](../../dev/reviews/2026-11-06-architecture/r06-docs-drift.md)、[r03-3](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md)、[2026-08 架构审查](../../dev/reviews/2026-08-architecture/README.md)「非目标」。

## 背景

三个压缩器接口在 `api/src/main/aidl` 里定义为 AIDL。`DESIGN.md`「混合 AIDL/纯接口」原来写「异步加回调场景（压缩进度）用 AIDL」，读者据此以为压缩跨进程、在 Root 进程运行、`start()` 异步返回、回调在 Binder 线程。

实际：`FileSystemProviderImpl` 在 app 进程构造 `FileSystemImpl`，后者再构造 `FileCompressor`，zstd 的压缩和解压都在 app 进程；`IFileSystem.getCompressor()` 是进程内接口方法，`ISnapShotRootService` 没有任何方法收发这三个类型，它们的 Stub 从不跨 Binder。`ITaskHandler.start()` 同步阻塞到整个任务结束；回调在调用 `start()` 的线程或压缩器内部线程发出。进入 Root 进程的只有 tar（经 `callTarCli` 或 `TarJNI`）和文件读写（经 libsu-nio）。现状细节以 [Root 服务架构](../architecture/root-service.md)「AIDL 类型、进程内调用」为准。

2026-08 审查与 [架构加固实施计划](../../dev/plans/2026-08-arch-hardening.md) 都把「为 AIDL 化的 `IFileCompressor` 强行跨进程」列为非目标，理由是进程内调用没有实际问题，但没有写下「既然不跨进程，为什么还用 AIDL 类型」。

## 决定

1. **压缩器长期留在 app 进程，直接调用。** 不把 zstd 压缩搬进 Root 进程，也不为它开新的 Binder 方法。
2. **三个接口继续用 AIDL 定义，不改成 Kotlin 接口。** 它们只当作「`api` 模块里的接口声明」使用；文档和新代码不得据此推断跨进程、异步或 Binder 线程语义。
3. 任务契约（`start()` 同步阻塞、返回时必为终态、取消有独立结果、不可重入）按 [r03-3](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md) 与 [架构加固第二期](../../dev/plans/2026-11-arch-hardening.md) D1 余项写进接口注释和实现；这些改动只改签名和语义，不改变第 1、2 条。
4. 将来若确实需要把压缩搬进 Root 进程（例如为了让 app 进程崩溃不影响进行中的压缩），另立决策，届时再定 Binder 线程、回调生命周期和取消语义，并推翻本篇第 1 条。

## 拒绝的方案

- 把压缩搬进 Root 进程，让 AIDL 名副其实。压缩的 CPU 与内存开销会算到 Root 进程，一次压缩崩溃会断开所有 Root 调用；跨进程回调要处理 Binder 线程池、`DeadObjectException` 和进程死亡后的任务状态，换来的只是让接口定义「看起来一致」。2026-08 审查已判定进程内调用没有实际问题。
- 把三个接口改成普通 Kotlin 或 Java 接口。语义上更诚实，但要同时改 `api`、`provider` 的四个压缩器实现和 app 里的全部调用方与测试替身，`ICompressCallback.Stub` 的匿名实现散在 `ArchiveMaker`、`SnapshotCreator`、`InstanceStore`、`TarCompressor` 等处；收益只是去掉一层误导，而误导可以由文档和接口注释消除。AIDL 定义也为第 4 条保留了以后跨进程的余地。
- 维持 `DESIGN.md` 原句不改。它让压缩性能、内存和崩溃问题被归到错误的进程，已经在 r06-4 里造成多篇文档前后矛盾。

## 影响

- 不改代码、AIDL 或存储格式。
- 现行文档：`DESIGN.md`「混合 AIDL/纯接口」按本篇改写；`AGENTS.md` 的 `IFileCompressor` 一句、[Root 服务架构](../architecture/root-service.md)、[架构总览](../architecture/overview.md) 分层图、`provider/README.md` 与 `api/README.md` 已按现状写，不需再改。
- 新代码调用 `start()` 时按同步阻塞处理：放在 IO 调度器或专用线程，不在主线程，也不要再写轮询 `state()` 等待完成的循环。

## 现行入口

- [设计哲学](../../DESIGN.md)
- [Root 服务架构](../architecture/root-service.md)
- [压缩管线](../architecture/compression-pipeline.md)
