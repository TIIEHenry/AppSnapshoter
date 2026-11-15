# 取消正在进行的恢复

状态：当前有效。范围：单次恢复、分组批量恢复、时间线批量恢复、实例恢复、外部切换实例里「取消」和「强制取消」对当前这一次恢复的效果，以及协程取消与用户取消的关系。决策人：agent:fable，2026-11-06。

对应需求：AS-07。

来源：[r05-7](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)、[r03-2](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md)。被本篇推翻的两条见「推翻的决定」。

## 背景

一次恢复的顺序是：校验用户、查是否已安装、预检（`ArchiveRestorer.kt:270`）、`forceStopPackage`（`:271`）、逐项替换数据（`:275`，APK 安装是第一项）、权限与 SSAID（`:291`）、写恢复记录（`:292`）。预检通过之前不改写任何东西（AS-01）；`forceStopPackage` 之后的每一步都在改写目标应用。

取消现在由调用方各自决定：

- 分组批量恢复（`GroupBatchRestorer.kt:204-252`）：第一次取消只在应用之间生效；强制取消对当前恢复的协程 `Job.cancel()`，`restoreArchiveSuspend` 在下一个数据项之前的 `ensureActive()` 处中断（`ArchiveRestorer.kt:88`、`:639-648`）。被取消的应用既不进成功名单也不进失败名单（`:244-247`），用户得不到它处于什么状态的任何说明。这是 2026-10-24 r15-2 的落地。
- 实例恢复（`InstanceStore.kt:91-126`）：捕获 `CancellationException` 后在 `NonCancellable` 里把同一次恢复从头再跑一遍。这是 2026-10-24 r10-2 的落地。实际上实例表（`InstanceSheet.kt:163-168`、`:477-482`）和外部确认页（`InstanceConfirmActivity.kt:61-73`）都已把恢复放到独立作用域，这个分支在正常路径上不会被走到。
- 时间线批量恢复（`TimelineBatchOperator.kt:53-59`、`:86-106`）：强制取消按钮只写 `isForceCancelled`，没有任何读取。
- 单次恢复：进度框不可取消（`AbstractProgressDialog.kt:22`），但协程挂在界面作用域上，作用域取消时异常在进度更新处抛出，被当成普通失败。

provider 一侧已经具备安全中断单个数据项的能力：`ZstdDecompressor.kt:39-119` 与 `TarDecompressor` 都先解压到目标旁边的暂存目录，解压完整后才原子替换目标，`cancel()` 关闭管道并经 `shouldCommitExtract` 阻止发布，所以被取消的那一项目标目录保持原样；单文件额外项目同样先落暂存再替换（`DataRestorer.kt:164-192`）。但 app 里没有任何代码调用 `ITaskHandler.cancel()`（r03-2），强制取消要等当前项自己跑完。

两次决定的方向相反：r10-2 认为半恢复不可接受，r15-2 认为用户要求停就必须停。两者都没有写下取舍，也都没有回答「停下之后应用是什么状态、谁告诉用户」。

## 决定

恢复的取消语义由 `ArchiveRestorer` 统一实现，调用方只负责把用户的意图传进来；五个入口行为一致。

1. **改写起点**是预检通过之后、`forceStopPackage` 之前。起点之前收到任何取消（普通、强制或协程取消），恢复中止，目标应用的 APK、数据、权限、SSAID 都未改动，结果是「已取消，未改动」；批处理里这个应用不计入成功或失败。
2. **起点之后直到恢复记录写完，整段运行在 `NonCancellable` 里。** 页面销毁、配置变更、作用域结束这类协程取消不再中断一次已经开始改写的恢复，当前应用做完。用户的取消只经显式信号传入（信号对象按加固计划 D1 命名为 `TaskSession`，持有普通/强制两级标志和当前 `ITaskHandler`），不经协程 `Job.cancel()`。
3. **普通取消（停止）**：当前应用做完（含权限、SSAID 和恢复记录），不开始下一个应用。
4. **强制取消**：立即对当前 `ITaskHandler` 调用 `cancel()`。取消到达时若该项尚未通过提交判断，目标目录保持原样。已经替换成功之后到达的取消不改完成：目标是新内容，调用方照常修属主和 SELinux；发布后的尺寸统计失败只记日志，报告的大小为 -1。尚未提交的项被打断后，剩余数据项、权限、SSAID 不做；不写恢复记录；结果是 `PartialRestoreException`，带已替换项和未替换项两张清单。单次恢复在进度框里显示它；批处理把它计入失败名单，原因文案写「已强制取消，应用处于部分恢复状态。已替换：…；未替换：…」。不再有「既不成功也不失败」的静默结束。APK 安装一旦发起（`pm install` 进行中）不可中断，强制取消在它返回后生效，安装结果计入已替换。
5. **不做回滚。** 沿用 [快照破坏性操作的安全顺序](snapshot-operation-safety.md) 里「不提供整个应用数据恢复的事务回滚」的决定：回滚要在 `/data` 上保留每一项的旧目录直到整个应用做完，空间翻倍，而且回滚本身也可能失败。部分恢复状态以诚实告知代替；用户的补救是再恢复一次同一快照，它会重新替换全部项。
6. 五个入口统一：分组批量、时间线批量、实例恢复、外部切换实例都经 `restoreArchiveSuspend` 的同一实现，时间线批量恢复改用 `runGroupRestoreLoop`。外部切换实例没有用户取消入口，只受第 2 条约束。单次恢复现在没有取消按钮，本决定不要求加；将来加上就是强制取消（只有一个应用，没有「下一个」）。时间线批量删除和导出不在本篇范围，它们的「强制取消」按钮在接线之前应等同普通取消或隐藏。

要守住的不变量：一次恢复的结束状态只有三种，且每种都告诉了用户——未改动、完整、部分恢复并列出项目。协程取消不能产生第三种。

## 推翻的决定

- 2026-10-24 r10-2「捕获 `CancellationException` 后在 `NonCancellable` 里把同一次恢复重跑一遍」。保留它的目标（页面销毁不得造成半恢复），改为从改写起点起整段不可取消、不重跑。重跑把破坏性窗口拉长一倍，而且第二遍本身不可取消；一个解压挂住的恢复会永远停在那里。
- 2026-10-24 r15-2「强制停止经协程 `Job.cancel()` 让 `restoreArchiveSuspend` 在数据项之间中断」。保留它的目标（强制停止必须停住当前恢复），改为显式信号加立即中断当前项，并给出部分恢复结果。原做法要等当前项跑完才停，停下后又不告诉用户应用处于什么状态。

## 拒绝的方案

- 强制取消也做完当前应用（r10 的方向推广到所有入口）。强制取消存在的理由是解压挂住或用户选错了，前者做不完，后者做完也不是用户要的；做完当前应用已经是普通取消的语义，再把强制取消也定义成这样，按钮就没有存在的意义。
- 在数据项之间停，不立即中断（维持 r15-2 的粒度）。provider 侧的中断已经是原子的，等当前项跑完只是慢，没有换来任何安全性；对一个挂住的解压，它等不到。
- 事务回滚。见决定第 5 条。
- 把取消语义留给调用方，各入口按场景决定。这正是现在的状态：两套相反的语义、一套空操作、没有记录。

## 影响

- 行为变化：强制取消从「等当前项跑完」变成「立即生效」；批处理失败名单会多出「部分恢复」这一类原因；挂在界面作用域上的恢复在作用域取消时不再被中断。
- 用户可见文案：三种语言各增加「已取消，未改动」和「已强制取消，应用处于部分恢复状态。已替换：%1$s；未替换：%2$s」两条。
- 旧快照与存储格式不受影响。不改 AIDL；`ITaskHandler.cancel()` 已存在。
- 加固计划 D1 的 `TaskSession` 由本篇先建出第一片（两级标志加当前 handler）。`int start()`、删除 `state()` 等契约改写已在 2026-11-07 第 5 批完成，`TaskSession.startAttached` 返回任务的错误码。
- 实施后要改的现行文档：`docs/systems/snapshot/INSTANCE.md` 第 284 行、`docs/systems/snapshot/group-batch-restore/03-ui-design.md` 的「取消行为」、`06-quality-roadmap.md` 与 `07-appendix.md` 的取消行、`docs/systems/snapshot/INDEX.md` 的并发段。实施前这些段落描述的是旧代码行为，[现行权威表](../current-sources.md) 已登记以本篇为准。

## 实施与验收

- 新增 `app/.../archive/make/TaskSession.kt`：`cancel()`、`cancel(force = true)`、`isCancelled`、`isForceCancelled`、`attach(ITaskHandler)` / `detach()`；强制时对已附着的 handler 调用 `cancel()`。
- `ArchiveRestorer.restoreArchiveSuspend(context, archivedApp, archiveItem, recordRestore, session)`：`prepareRestore` 之后检查 `session` 与 `ensureActive()`（起点），随后 `withContext(NonCancellable)` 包住停止、数据项、权限、记录；`restoreItems` 每项之前检查强制标志并累计已替换项，强制时抛 `PartialRestoreException`。删除 `beforeOverwrite` 参数；`beforeEachAppDataOverwrite` 改为按 `session` 判断。
- `DataRestorer.restoreData` / `restoreExtraItem`、`ApkInstaller.installApks` 接收 `session`，`task.start()` 前后 `attach` / `detach`。
- `GroupBatchRestorer.runGroupRestoreLoop`：去掉 `currentRestore: AtomicReference<Job>` 和 `job.cancel()`，改传 `session`；`PartialRestoreException` 进 `onFailed`；起点前取消不计入。
- `TimelineBatchOperator` 的批量恢复改用 `runGroupRestoreLoop`，强制按钮调用 `session.cancel(force = true)`。
- `InstanceStore.restore`：删除 `catch (e: CancellationException)` 重跑分支。`InstanceConfirmActivity`、`InstanceSheet` 只改签名。
- 文案三种语言同步。
- `RestoreCancellationTest` 改写为四个用例：起点前取消不改写任何项；起点后协程取消不中断、全部项完成；第二项之前强制取消时已替换 `[第一项]`、未替换 `[其余]`、抛 `PartialRestoreException`、不写记录；普通取消不中断当前应用。批处理循环的测试增加「部分恢复进入失败名单，起点前取消不进任何名单」。
- 真机：批量恢复两个大应用，第一个应用的第二项解压中按强制取消，2 秒内停止，该项目标目录内容和修改时间不变，失败名单显示部分恢复原因与两张清单；再恢复一次同一快照成功。恢复进行中切换深色模式，恢复完整结束。

### 实施记录

agent:cancel-fixer，2026-11-07。按上面的清单落地，和清单不同的地方：

- 起点检查和 `NonCancellable` 合成一个函数 `rewriteFromStart(session, cancelledMessage, rewrite)`，逐项替换是 `runRestoreSteps`（都在 `archive/restore/RestoreCancellation.kt`）；`beforeEachAppDataOverwrite` 删除，没有保留同名函数。`TaskSession.startAttached(task)` 把 `attach`、阻塞的 `start()`、`detach` 包在一起，`DataRestorer` 两处和 `ApkInstaller` 都用它。
- 起点前取消抛 `RestoreCancelledException`，它是 `CancellationException` 的子类，消息是「已取消，未改动」；批处理循环据此不计入任何名单并停止。强制取消抛 `PartialRestoreException`，`toString()` 只给用户文案，失败名单详情直接显示它。清单为空时写「无」，三种语言多了这一条文案。
- 高级恢复（只恢复选中的项）同样经 `rewriteFromStart`，用一个不会被取消的会话，所以也只受第 2 条约束。
- APK 解压完成、`pm install` 发起之前若已强制取消，不再安装，APK 计入未替换；安装发起后照决定第 4 条处理。
- 全部数据项都已替换后才到达的强制取消不再拦截权限、SSAID 和恢复记录：已经没有「剩余项」，这时停下只会留下一个数据完整、权限缺失、又落回「自上次恢复以来」的应用。
- 时间线批量删除和导出也改用 `TaskSession`，它们的「强制取消」按钮调用普通 `cancel()`，去掉了只写不读的 `isForceCancelled`。
- 分组批量存档（`GroupBatchArchiver` / `SnapshotCreator`）的强制取消不在本篇范围。2026-11-07 第 5 批已让它经同一个 `TaskSession` 中断当前压缩任务，语义见 AS-25.1 与 [r03-2](../../dev/reviews/2026-11-06-architecture/r03-compression-pipeline.md) 落地记录。

2026-11-07 agent:ssaid-fixer 补：真机上预检阶段的取消要等正在算的整文件 md5 做完（1.2 GB 约 3.8 秒）才停。预检现在把会话与协程状态传给 `RestorePreflight.prepare`，每个载荷校验之前查一次，md5 改用 `FileMd5` 在调用进程里分块读、每 1 MiB 查一次；停下按第 1 条的「已取消，未改动」结束（AS-07.5）。

验收测试：`RestoreCancellationTest`（起点前普通取消与协程取消都不改写任何项；起点后协程取消不中断、全部项完成并写记录；第二项之前强制取消得到已替换 `[data]`、未替换 `[user, user_de]`、不写记录；阻塞中的解压任务被强制取消后该项目标不变；普通取消不中断当前应用）、`TaskSessionTest`、`GroupRestoreLoopTest`（部分恢复进入失败名单并停止，起点前取消不进任何名单，普通取消与作用域取消都做完当前应用、不开始下一个）。真机验收未做。

## 现行入口

- [AS-07](../requirements/snapshot-safety.md)
- [快照破坏性操作的安全顺序](snapshot-operation-safety.md)
- [快照系统](../systems/snapshot/INDEX.md)
- [实例](../systems/snapshot/INSTANCE.md)
