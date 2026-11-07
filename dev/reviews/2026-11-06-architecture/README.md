# 架构审查（2026-11-06）

状态：执行中。范围：按当前代码（基于 `3c9e672` 与工作区未提交改动）重审模块边界、Root 与 IPC、压缩管线、应用层状态、快照恢复域和文档一致性。负责：agent:main。

上一轮是 [2026-08 架构审查](../2026-08-architecture/README.md)，处置在 [架构加固计划](../../plans/2026-08-arch-hardening.md)（阻塞）；[2026-10-24 分路审查](../2026-10-24/review-2026-10-24.md) 已落地一批正确性修复。本轮各路先核对与本路相关的 2026-08 发现是否仍成立，仍成立且已在加固计划里的写「已知」并链接，新问题写「待核对」。上游 GNU tar（`io-tar/src/main/jni/tar`）和 `zstd-jni` 不在范围内。

## 分路

| 路 | 主题 | 范围 | 文件 |
|---|---|---|---|
| r01 | 模块边界 | Gradle 依赖、包可见性、`:app` 对 `provider` 内部的引用、`api` / `instance-sdk` 的分层 | [r01-module-boundaries.md](r01-module-boundaries.md) |
| r02 | Root 与 IPC | `ProvidersImpl`、`IServiceClient`、Root 服务与 Handler、libsu-nio、app 进程 root shell、AIDL 表面、绑定与重连 | [r02-root-ipc.md](r02-root-ipc.md) |
| r03 | 压缩管线与任务契约 | `IFileCompressor` / `ITaskHandler`、tar / zstd 管线、FIFO、取消、错误传播、JNI 层 | [r03-compression-pipeline.md](r03-compression-pipeline.md) |
| r04 | 应用层状态与生命周期 | `SnapshotApp`、`AppDataRepository`、`SnapshotViewModel`、`SnapGroup` / `AppInfo`、协程作用域、并发 | [r04-app-state.md](r04-app-state.md) |
| r05 | 快照恢复域与存储 | 存档制作与恢复、数据项分派、批量操作、时间线、实例、配置与 MMKV、存储布局 | [r05-snapshot-domain.md](r05-snapshot-domain.md) |
| r06 | 文档与代码一致性 | `DESIGN.md`、`docs/architecture/`、模块 README、`AGENTS.md` 的陈述与代码现状 | [r06-docs-drift.md](r06-docs-drift.md) |
| r07 | 复审：FIFO 修复 | r03-1 的落地改动（`BlockingFifo`、`TarFifoTransfer` 及测试） | [r07-fix-fifo.md](r07-fix-fifo.md) |
| r08 | 复审：Root 命令与属主下沉 | r02-2、r01-1 的落地改动（`root/` 新工具、各 Handler、AIDL、`IFileSystem`、`DataRestorer`） | [r08-fix-root-commands.md](r08-fix-root-commands.md) |
| r09 | 复审：锁 | r05-1、r04-1 的落地改动（`PackageOpGuard`、`GlobalBatchRunner`、批处理类、单次恢复入口、适配器） | [r09-fix-locks.md](r09-fix-locks.md) |
| r10 | 复审：存档域 | r05-3、r05-4 的落地改动（`SharedApks`、`ArchiveMaker`、`ArchiveManager` 回收、`RestorePreflight`、权限与 SSAID） | [r10-fix-archive.md](r10-fix-archive.md) |
| r11 | 复审：交叉点 | 多组改过的同一文件、AIDL 与 `api` 接口变化、旧快照与旧版本兼容、文案三语同步 | [r11-fix-integration.md](r11-fix-integration.md) |

## 汇总

43 条全部经过一轮独立核对（核对人 `agent:v01-verifier` 至 `agent:v06-verifier`，各核一路）。没有判不成立的；收窄的条目在各自小节写了不成立的部分。尚无签收，生产代码未改。

| 路 | 条数 | 成立 | 收窄 | 已知 | 重复 |
|---|---:|---:|---:|---:|---:|
| r01 模块边界 | 7 | 6 | 1 | 0 | 0 |
| r02 Root 与 IPC | 7 | 4 | 2 | 0 | 1 |
| r03 压缩管线 | 6 | 3 | 2 | 1 | 0 |
| r04 应用层状态 | 8 | 5 | 2 | 1 | 0 |
| r05 快照恢复域 | 8 | 6 | 2 | 0 | 0 |
| r06 文档一致性 | 7 | 6 | 1 | 0 | 0 |
| 合计 | 43 | 30 | 10 | 2 | 1 |

核对人建议调级的有 r03-4、r03-6、r04-4、r05-2、r06-3（P1 改 P2）和 r04-7（P2 改 P3），下面的分批按调整后的级别排。

### 先修：会丢数据或越权

| 编号 | 问题 |
|---|---|
| r03-1 | 压缩时 FIFO 读端先于 tar 打开写端就读到 EOF：小目录生成空归档并报成功，大小和 MD5 自洽，恢复预检拦不住；大目录写满管道后永久挂起。加固计划 D3 第 1 点基于同一错误假设，实施前要先改 |
| r02-2 | 快照里的 tar 成员名、额外项目目标路径、meta 包名被拼进 root shell 命令，双引号挡不住 `$(...)` 和换行；快照在共享存储并经 Syncthing 同步，属于不可信输入 |
| r01-1 | 恢复的属主和 SELinux 还原仍在 app 进程经 `SELinuxShell` 执行（5 处，含额外项目和外部切换实例路径）；与 r02-2 一起修，root 侧不能原样搬 shell 拼接 |
| r05-1 | 单次恢复、锁定、重命名不占 `PackageOpGuard`，可与同包快照、删除并发；单次恢复进行时还能开批处理 |
| r04-1 | 五条批处理路径挂在界面作用域上，取消后 `withContext(Main)` 先抛，`endBatchOperation()` 不执行，全局批处理锁直到进程被杀；分组批量存档还会泄漏包级锁 |
| r05-3 | 共享 APK 只认版本号加大小；回收只看内存里的存档表，多设备同步时可能删掉另一台仍引用的 APK |
| r05-4 | `permissions.json` 缺失、SSAID 读写失败都不进入备份和恢复结果，恢复照样报成功 |

**落地（2026-11-06）**：上表 7 条已改代码，各条小节末尾有「落地」记录；新增需求 AS-02 至 AS-05（[快照安全需求](../../../docs/requirements/snapshot-safety.md)）。`:provider` 62 个、`:app` 323 个单测通过。真机验收都还没做，步骤写在各条落地记录和对应测试里。

### 提交前要处理：工作区未提交改动

这两条针对其他人尚未提交的改动，本次审查没有动它们。

- r04-4：`AppDataRepository.loadGroups` 新加的 1 秒去重窗口没有强制刷新的入口，写操作后的刷新会返回写之前读到的结果。
- r03-6：`io-tar/build.gradle.kts` 的 `stageTarCli` 不声明对 CMake 构建的依赖，会把另一个变体的旧 `libtar-cli.so` 拷进源码树 `io-tar/src/main/jniLibs/`。

**已处理（agent:workspace-fixer，2026-11-06，用户确认后改动）**：r04-4 改为按请求代号合并刷新；r03-6 改为让 CMake 直接产出 `libtar-cli.so`，删掉拷贝任务和源码树里的二进制。细节见两条的落地记录。`assembleDebug` 与 `assembleRelease` 均已通过。

### 文档现在就改，不等代码

r06-1、r06-2、r06-4、r06-5、r06-6、r06-7 都是现行文档把错误当事实陈述。加固计划的「文档更新」一节绑在尚未开工的 Phase C 上，核对人建议先改文档。r06-2 里外部控制面的门禁实际存在（默认关闭、调用方同意、确认页、MCP 令牌），错的是安全文档把它评成低风险的前提；代码侧残余写在 r06-2 的方案里，其中「合并后的清单没有 `INTERNET` 权限，MCP 可能起不来」未在设备上验证。

### 契约与边界：随加固计划重新排期

r03-2（已知，D1）、r03-3、r03-4、r03-5、r02-1、r02-3、r02-5、r02-6、r01-2、r01-3。r03-2 与 r04-5 已被计划覆盖；其余条目的方案写清了哪部分已在计划、哪部分是新增。计划仍是阻塞，重新排期时要按本轮现行行号和 r03-1 的结论更新 D3。

### 结构债

r01-4 至 r01-7、r02-7、r04-2、r04-3、r04-6 至 r04-8、r05-2、r05-5 至 r05-8、r06-3。其中 r04-2（主线程取 `fileSystem`，需要重连时抛异常）仍是 P1，可以单独先修。

### 待人决定

用户把下面三件交给 agent:fable 拍板（2026-11-06）。签收仍留给人。

- 额外项目的目标路径：限制在本机决定的允许域内，制作、恢复预检、配置编辑三处同一判断，越界即失败。见 [额外项目的路径允许域](../../../docs/decisions/extra-item-restore-target.md)，需求 AS-06。
- 「取消正在进行的恢复」：改写起点之后整段不可被协程取消；普通取消做完当前应用，强制取消立即中断并报告部分恢复。推翻了 2026-10-24 r10 的重跑和 r15-2 的项间中断。见 [恢复取消](../../../docs/decisions/restore-cancellation.md)，需求 AS-07。
- 加固计划：结束旧计划，另立 [架构加固第二期](../../plans/2026-11-arch-hardening.md)。旧计划有他人未提交改动，等提交后改为「被替代」再归档。
- 顺带发现 meta 包名与存档目录的一致性没有校验，记在 [inbox](../../../archive/dev/inbox/security/meta-package-name-mismatch.md)。

落地（agent:main，2026-11-07）：前两条决定已按决策记录实现。额外项目的允许域在 `ExtraItemTargets`，制作、恢复预检和配置编辑共用；恢复取消在 `RestoreCancellation` 与 `TaskSession`，存档侧的强制取消随第二期第 5 批接入（AS-25）。meta 包名校验已实现，inbox 条目已归档。

## 修复复审裁定

r07 至 r11 的 17 条由 agent:fable-verifier 独立核对并裁定处置（2026-11-06）：成立 15、收窄 2（r09-4、r10-6）、不成立 0、重复 0。级别都维持作者原判：P1 一条（r10-1）、P2 六条、P3 十条。r08-1 在接到本机的 Android 16 真机和 JVM 上各做了一次实验，r08-2 在 JVM 上实验，其余按代码核对。各条的依据和方案写在分路文件里；下面只列处置。

| 编号 | 判定 | 级别 | 处置 |
|---|---|---|---|
| r07-1 | 成立 | P2 | 需求措辞本轮改；`BlockingFifo` 仪器化测试并入真机验收 |
| r08-1 | 成立 | P2 | 本轮修：直接 exec `/system/bin/cmd`，安装超时放宽并写明「可能仍在进行」 |
| r08-2 | 成立 | P3 | 本轮修：`chownRecursive` 改 argv `chown -hR`，Java 遍历只作兜底 |
| r09-1 | 成立 | P2 | 本轮修：包级锁加 `userId:packageName` 键 |
| r09-2 | 成立 | P3 | 本轮修：`launchGlobalBatch` 以 ATOMIC 启动，四处替换 |
| r09-3 | 成立 | P3 | 本轮修：被拒分支改用 `busyMessageRes()` |
| r09-4 | 收窄 | P3 | 随 r09-1、r09-2 补三项纯函数测试；`GroupBatchArchiver` 推进链抽取后续；AS-05 措辞本轮改 |
| r10-1 | 成立 | P1 | 本轮修：数据项写完即写恢复记录；SSAID 写回失败降为告警 |
| r10-2 | 成立 | P2 | 本轮修回收侧保守匹配；清单格式版本后续；多设备升级说明本轮写 |
| r10-3 | 成立 | P2 | 本轮修：列表须含 `apks`，`TYPE_NONE` 按读不到处理，清空时同样校验 |
| r10-4 | 成立 | P2 | 后续，产品决定，见 [待处理项](../../inbox/product/apk-less-snapshot-reinstall.md)；升级说明本轮写 |
| r10-5 | 成立 | P3 | 后续，性能项 |
| r10-6 | 收窄 | P3 | 本轮修：旧快照权限文件损坏改为告警并跳过；新快照严格行为不变 |
| r10-7 | 成立 | P3 | 后续，并入 r05-6 清扫入口 |
| r11-1 | 成立 | P3 | 本轮修：`ArchiveManager` 三入口返回三态，忙时提示占用 |
| r11-2 | 成立 | P3 | 后续（涉及 `instance-sdk` 契约与批量完成对话框）；AS-03.1 措辞本轮改 |
| r11-3 | 成立 | P3 | 本轮修，纯文档 |

### 本轮要修（按实施顺序）

同一文件的改动排在一起，前面的不依赖后面的。函数级细节和测试写法在对应小节的「方案」里。

1. r10-1：`ArchiveRestorer` 两条恢复路径把 `RestoreRecordWriter.onRestoreSuccess` 挪到 `restoreItems` 成功之后；`PermissionRestorer.restorePermissions` 改为返回告警列表，SSAID 失败不再抛；`RestoreWarning` 加 `SSAID_RESTORE_FAILED`；`PermissionRestoreTest` 改断言，新增 `RestoreCompletionOrderTest`；AS-03.3 改措辞。
2. r10-6：`RestorePreflight.prepare` 旧快照分支把解析失败收成 `PERMISSIONS_UNREADABLE` 告警；新字符串三语；`RestorePreflightTest` 拆用例；AS-03.2 改措辞。与第 1 步共用 `RestoreWarning` 和 `showRestoreSuccess`。
3. r10-3 + r10-2：`sharedApkReferencedOnDisk` 加「列表须含 `apks`」和「无摘要清单同时引用 `{size}-*`」；`readSnapshotManifest` 把 `TYPE_NONE` 归 `Unreadable`；`ArchiveManager.clearAllArchives` 的删 `apks/` 条件抽成 `sharedApksRemovable` 并要求重列结果含 `apks`；`SharedApksTest` 加五条用例。
4. r09-2：`GlobalBatchRunner.kt` 改成 `launchGlobalBatch(scope, …)`（ATOMIC），时间线三处与分组批量恢复一处替换；`GlobalBatchReleaseTest` 加「启动前已取消」。
5. r09-1：`PackageOpGuard` 加应用键；`launchSingleRestore`、`SnapshotCreator.beginSnapshotPackageOp`、`InstanceStore.guarded`、`GroupBatchArchiver` 取放都带 `appKey`；`PackageOpGuardLockTest` 加五条。
6. r09-4（本轮部分）：`launchSingleRestore` 协程体抽成 `restoreUnderPackageOp`，新建 `SingleRestoreGuardTest`；`restoreArchiveSuspend` 的前置 `check` 抽成 `requirePackageOpHeld` 并测；`AdvancedRestoreRefreshTest` 的源码匹配改目标。依赖第 5 步的 `appKey` 签名。
7. r09-3 + r11-1：`SnapshotCreator`、`InstanceStore`、`GroupBatchArchiver` 和四个批处理入口的被拒提示改 `busyMessageRes()`；`ArchiveManager` 三入口返回 `ArchiveMutation`，`GroupItemAdapter` 三处区分忙与失败，`archiveMutationUi` 加 `Busy` 用例；`RetentionPolicyExecutor`、`TimelineBatchOperator` 两处调用方适配。
8. r08-1：`RootArgv` 的 `pm`/`am`/`appops` 改为 `/system/bin/cmd package|activity|appops`；`RootCommand` 超时分支先等被杀进程退出；`PackageManagerDelegate.INSTALL_TIMEOUT_SECONDS` 放宽并改超时文案；`RootArgvTest` 改断言，新建 `RootCommandTest` 一条超时用例。
9. r08-2：`RootArgv.chown`；`FileSystemHandler.chownRecursive` 改走 argv，启动失败才退回 `LinkSafeFiles`；`RootArgvTest` 加用例；provider / api / root-service 三处文档改描述。与第 8 步同改 `RootArgv`。
10. 文档：r11-3（`root-service.md:82`、`api/INDEX.md:63`）；r07-1 的 AS-04 验收说明；r09-4 的 AS-05 验收说明；r11-2 的 AS-03.1 措辞；r10-2 与 r10-4 在 `docs/systems/snapshot/INDEX.md` 的多设备升级说明；r05-3 落地记录补「摘要算不出时仍写 `{size}`」。

完成后重跑 `:provider` 与 `:app` 单测，并在各条小节末尾补「落地」记录，格式同 r01 至 r05。第二期计划第 1 批改 `ArchiveRestorer` 和四个批处理入口，要在第 1、4、5、6 步合入之后再开工（计划的风险表已写明）。

**落地（agent:main，2026-11-06）**：上面 10 步已由 agent:r10-fixer（第 1–3 步与相关文档）、agent:r09-fixer（第 4–7 步与 AS-05）、agent:r08-fixer（第 8、9 步与 r11-3）实施，各条小节末尾有落地记录。强制重跑后 `:provider` 66 个、`:app` 350 个单测全部通过。方案外的两处：r10-fixer 顺带让 `cleanupArchivedApks` 只在首次列出的全是待删文件、删后重列为空时才删版本目录（没有单测）；AS-02.1、AS-02.2 随 r10-2 改了措辞。`assembleDebug` 和真机验收都还没做。

### 后续项去向

[架构加固第二期](../../plans/2026-11-arch-hardening.md) 由 agent:main 负责，下面的条目由它吸收，括号里是建议的批次：

- 真机验收（开工门槛那一项，随 r03-1、r02-2、r01-1 的验收一起做）：r07-1 的 `BlockingFifoTest` 仪器化用例；r08-1 的 `cmd package install` 在 Magisk / KernelSU / APatch 上各一台；r08-2 的 GBK 文件名恢复后属主；r10-1 的 SSAID 失败 ROM 上恢复记录与「自上次恢复以来」范围。
- 第 3 批 Root 表面收窄：r10-3 的 `IFileSystem.listDirOrNull`。
- 第 5 批任务契约：r09-4 的 `GroupBatchArchiver` 推进链抽取与测试；r11-2 的实例结果警告字段（`instance-sdk` AIDL 末尾追加）与批量存档完成对话框汇总。
- 第 6 批快照域结构债：r10-2 的清单 `formatVersion`（与 r05-2 一起设计）；r10-5 的摘要缓存、可取消的摘要任务和批量删除单次扫描；r10-7 并入 r05-6 的清扫入口。
- 待处理项：r10-4 → [不含 APK 的新快照在应用卸载后装不回应用](../../inbox/product/apk-less-snapshot-reinstall.md)（产品三选一，核对人建议自动补存）。

### 复审里仍需真机确认的点

JVM 和代码阅读都定不了、各条判定没有依赖它们的：ART 上 `File.list()` 对非 UTF-8 文件名的解码细节（r08-2）；`ParcelFileDescriptor.close()` 能否唤醒阻塞在 FIFO 读上的线程（r07-1）；root 服务进程里 `ProcessBuilder` 的退出码是否可靠（r08 前言，若 `SIGCHLD` 被忽略会把失败当成功，用卸载不存在的包即可验）；KernelSU、APatch 下 `/system/bin/cmd` 能否从 su 域执行（r08-1 方案）；批量存档时每个应用一条 LONG Toast 是否被系统丢弃（r11-2）。
