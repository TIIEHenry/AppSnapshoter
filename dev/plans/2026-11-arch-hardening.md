# 架构加固第二期

状态：执行中。范围：2026-11-06 架构审查之后的加固批次。负责：agent:main。
覆盖需求：AS-06、AS-07。

接替 [架构加固实施计划](2026-08-arch-hardening.md)。旧计划阻塞期间，D3 第 1 点、D4、D7 已经按别的方式落地或被替代，D1 的取消语义已有决策，行号全部漂移，所以另立本计划。旧计划 I1–I5 的不变量表仍是本计划的目标框架，读那张表即可，这里不再抄一遍。问题来源是 [2026-11-06 架构审查](../reviews/2026-11-06-architecture/README.md) 的 r01–r11。

## 承接与作废

| 旧计划项 | 去向 |
|---|---|
| D1 `TaskSession` 与两级取消 | 第 1 批，语义以 [恢复取消](../../docs/decisions/restore-cancellation.md) 为准 |
| D1 余项（`int start()`、删 `state()`、删三处死轮询、`ArchiveMaker` 手写 handler） | 第 5 批 |
| D2 错误码通道 | 第 5 批 |
| D3 FIFO 看门狗 | 作废。原设计基于 FIFO 打开会阻塞的错误假设，已由 r03-1 的占位写端替代 |
| D4 属主与 SELinux 下沉 root 服务 | 作废。r01-1 已改为返回错误文本的 `IFileSystem` 方法 |
| D5 `callTarCli` argv 白名单 | 第 3 批 |
| D6 边界机械检查 | 第 4 批 |
| D7 libsu-nio binder 重连 | 作废，已完成 |
| Phase E 结构清理 | 第 6 批之后 |
| Phase F 数据项表驱动 | 维持原触发条件：下次新增数据项类型时做 |

## 开工门槛

这些不算计划项，但下面各批要在它们之后开始：

- 2026-11-06 修复的 7 条 P1 与修复复审的本轮修完成真机验收，步骤见各问题的「落地」段。复审额外要验的：r07-1 的 `BlockingFifoTest` 仪器化用例；r08-1 的 `cmd package install`（含 split APK）在 Magisk、KernelSU、APatch 上各一台；root 服务里 `ProcessBuilder` 退出码是否可靠（卸载不存在的包应非零）；r08-2 的 GBK 文件名恢复后属主；r10-1 在 SSAID 写回失败的 ROM 上恢复后有记录、不再落入「自上次恢复以来」。
- r06 的六条文档漂移改掉。已处理（2026-11-07，agent:docs-fixer）：r06-1 至 r06-7 涉及的现行文档、`AGENTS.md` 和 `docs/wiki.json` 提醒已按代码现状改，见各条落地记录。未完成：`DESIGN.md` 第 2、3 条原则与「混合 AIDL/纯接口」三处在 `remind.ask_user` 里，建议文本写在 r06-1、r06-4、r06-5 的「待用户确认」段，等用户确认；r06-2 的代码部分（补 `INTERNET`、隐藏 MCP 开关）留待后续。
- r04-4、r03-6 涉及的他人未提交改动在提交前处理。已处理（2026-11-06），见两条的落地记录；`assembleRelease` 已于 2026-11-07 通过。
- r04-2（主线程取 `fileSystem`）单独先修。已修（2026-11-07，agent:mainthread-fixer）：仓库入口改收 `RootDeps`、在协程内解析，`RootDepsOffMainThreadTest` 守住；同类的项目审查 r08-4（`ArchiveManager`）、r07-3（时间线导出）一并修，见三条的落地记录。未完成：杀 root 服务进程后的真机验收。

## 任务清单

### 第 1 批：恢复取消语义（AS-07）

- [x] 按 [恢复取消](../../docs/decisions/restore-cancellation.md) 的实施清单落地 `TaskSession`、改写起点和 `NonCancellable` 区段，覆盖 r05-7、r03-2。已完成（agent:cancel-fixer，2026-11-07）：`rewriteFromStart` 与 `runRestoreSteps` 在 `ArchiveRestorer` 统一实现，五个入口共用；时间线批量恢复改用 `runGroupRestoreLoop`；`InstanceStore` 重跑分支删除。验收 `RestoreCancellationTest`、`TaskSessionTest`、`GroupRestoreLoopTest`，与清单的差异见决策「实施记录」。未完成：决策里的两项真机验收；存档一侧的强制取消仍只在任务之间生效，归第 5 批。
- [x] 改掉决策里列出的仍写旧取消语义的文档。已完成（agent:cancel-fixer，2026-11-07）：`INSTANCE.md`、`group-batch-restore/` 的 03、06、07、快照系统 `INDEX.md` 并发段，以及现行权威表那一行。

### 第 2 批：额外项目允许域（AS-06）

- [x] 按 [额外项目的路径允许域](../../docs/decisions/extra-item-restore-target.md) 落地 `ExtraItemTargets` 与三处接入，覆盖 r02-2 余项。已完成（agent:extra-target-fixer，2026-11-07）：纯函数放在 `provider` 供 app 与 Root 进程共用；恢复预检、制作、配置编辑三处接入，恢复进度行显示目标路径，文件选择器的约束补为 AS-06.5；验收见 AS-06 与决策的实施记录。未完成：决策里列的真机两项。
- [x] `security.md` 威胁模型改为「快照内容与共享存储上的配置是不可信输入」。已完成（agent:extra-target-fixer，2026-11-07）。
- [x] 处理 [meta 包名与存档目录不一致](../../archive/dev/inbox/security/meta-package-name-mismatch.md) 的分诊结论。2026-11-07 随项目审查 r05-1 落地：加载时以包目录名为权威包名，恢复前校验清单包名与目标包名，见 [r05-1](../reviews/2026-11-06-project/r05-config-group.md) 落地记录。

### 第 3 批：Root 表面收窄

- [x] D5：`TarArgvValidator`，`callTarCli` 只接受白名单 argv。已完成（agent:root-surface-fixer，2026-11-07）：只收打包 `tar -cpf -` 与解包 `tar -xpf -` 两种形状，其余选项一律拒绝并返回 -2，盘点到的三处现网 argv 全部通过，见 [r02-3](../reviews/2026-11-06-architecture/r02-root-ipc.md) 落地记录。
- [x] r02-3：`stdOut`、`stdErr`、`pipeFile` 限定在缓存目录；`onTransact` 校验调用方 uid。已完成（agent:root-surface-fixer，2026-11-07）：`TarIoPaths` 规范化后要求在 Root 上下文的 `cacheDir` 内且不是符号链接，`RootCallers` 拒绝非本应用 uid；未做真机验收。
- [x] r02-1：11 处 `RemoteException` 换成能过 Binder 的异常，加源码扫描测试。已完成（agent:root-surface-fixer，2026-11-07）：余下 10 处（SSAID 一处此前已改）全部改为 `IllegalStateException`，`RootServiceExceptionsTest` 扫描 root 侧源码守住；`AppManagerImpl` 对元数据三项的处理不在本项。
- [x] 第 2 批的目标允许域下沉到 root 解压入口。已完成（agent:extra-target-fixer，2026-11-07）：`TarArgvValidator` 的解包形状必须带 `-C` 且目录在允许域的并集内；`FileSystemHandler` 的 `extractTar`、`extractTarFromFd` 和 `callTarCli` 的解包形状经 `RootExtractTargets`，原路径与解析符号链接后的路径都要通过（AS-06.6）。Root 侧不知道被恢复的包，挡不住写进别的包的私有目录；解压后的 `move` 不在校验内。未做真机验收（确认 `canonicalPath` 不误拒正常恢复）。
- [x] r06-2 代码部分：给 `app` 补 `android.permission.INTERNET` 并在真机确认 MCP 能监听；补上之前在设置页隐藏 MCP 开关，并在 `INSTANCE.md` 写清现状。已完成（agent:external-fixer，2026-11-07）：`AndroidManifest.xml` 声明 `INTERNET`，`McpInstanceServer` 仍只绑 `127.0.0.1`；不再需要隐藏开关，改为 `ExternalRuntime` 记下监听结果，设置页 MCP 开关下方显示「正在监听」或错误色的「无法监听」及原因；`INSTANCE.md` MCP 小节与 `security.md` 残余风险已改。未完成：真机确认 MCP 能监听，见 r06-2 落地记录。
- [x] `AppLauncher` 的 `am moveTaskToFront` 在 Android 16 上是未知命令（退出 255），每次都靠回退到 `am start`；换成可用的调用或删掉这一步。已完成（agent:root-surface-fixer，2026-11-07）：删掉 `dumpsys` 找任务和 `moveTaskToFront`，只执行原本每次都会走到的 `am start`，真机上的启动行为不变。
- [x] r10-3 余项：`IFileSystem.listDirOrNull`，让列目录失败和空目录可区分；之后去掉 `SharedApks` 里「列表须含 `apks`」的间接判断。已完成（agent:repo-fixer，2026-11-07，随项目审查 r06-3 落地）：`FileSystemImpl` 透传 libsu 的 null；`sharedApkReferencedOnDisk` 收 `List<String>?`，null 保留 APK，去掉 `mustContain`；分组集发现与 `PackageDirTransfer` 也改用它。`ArchiveManager.clearAllArchives` 的 `sharedApksRemovable`（重列须含 `apks`）和 `cleanupArchivedApks` 的版本目录判断仍用 `listDir`，未改。

### 第 4 批：边界机械检查

- [x] D6：`:provider` 内部类 `internal` 化，加 `BoundaryImportTest`（r01-2 的 allow-list 版），防止 r01-1 回归。2026-11-07 落地（agent:boundary-fixer），公开面清单见 [provider 模块 · 对 app 的公开面](../../docs/modules/provider/INDEX.md#对-app-的公开面)，记录见 [r01-2](../reviews/2026-11-06-architecture/r01-module-boundaries.md)。

### 第 5 批：任务契约与错误通道

- [ ] D1 余项与 D2，见旧计划对应小节。
- [ ] r03-3 小步、r03-5 tar 终止令牌。
- [ ] 按现状重写 I1、I2 的联合验收。
- [ ] r09-4 余项：`GroupBatchArchiver` 逐项推进链抽成可测函数并补测试。
- [ ] r11-2：实例备份的读取告警进结果（`instance-sdk` AIDL 末尾追加警告字段），批量存档完成对话框汇总告警，替代逐项 Toast。
- [ ] 剩余三处固定「已有批量任务进行中」提示（`AppsFragment` 卸载、`AddAppsResultUi` 两处）：要先让 `AppDataRepository` 的 `Busy` 带上占用原因。

### 第 6 批：快照域结构债

- [ ] r05-2 清单原子更新、r05-5 提交器、r05-6 布局类与清扫、r05-8 有效配置解析。
- [ ] r10-2 余项：清单 `formatVersion`，与 r05-2 一起设计，让旧版本不再整份重写新格式清单。
- [ ] r10-5：APK 摘要缓存、可取消的摘要计算、批量删除只扫一次清单。
- [ ] r10-7：并入 r05-6 的清扫入口，清掉残留的无清单目录。
- [ ] `ArchiveManager.cleanupArchivedApks` 删版本目录的条件抽成纯函数并补单测。
- [ ] 之后再排旧计划 Phase E 与 r02-5、r02-6、r02-7。

## 验收标准

- [ ] 每批的验收写在对应决策记录或审查问题的「方案」里，该批完成时逐项打勾并引用测试名。
- [ ] 旧计划 I1–I5 在第 5 批结束时全部成立。

## 风险与依赖

| 风险或依赖 | 缓解 |
|---|---|
| 第 1 批改动 `ArchiveRestorer` 与四个批处理入口，和 r09 的锁修复交叠 | 先合入本轮修复复审的结论再开工 |
| 旧计划文件有他人未提交的一行改动 | 那行提交后，再把旧计划状态改为「被替代」并用 `wiki.py archive` 归档 |
