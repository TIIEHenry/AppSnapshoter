# r02 Root 与 IPC

读了启动与绑定（`SnapshotApp`、`AppShell`、`MainActivity` 的 root 检查）、`ProvidersImpl` / `IServiceClient` / `SnapShotRootServiceClient` / `FileSystemProviderImpl` / `FileSystemImpl` / `AppManagerImpl`、`SnapshotRootService` 与全部 Handler、`FileSystemManagerRootService`、`PmShell` / `SELinuxShell` 及所有 `Shell.cmd` / `Shell.Builder` 调用点、`ISnapShotRootService.aidl`、`instance-sdk` 与 `:app/external` 的导出入口，并沿 APK 安装、额外项目恢复两条路径追到 root shell。旧发现核对结果：2026-08 杂项里的 libsu-nio 重连已由 `FileSystemProviderImpl` 的 DeathRecipient 加懒重绑修复，不再列；`SnapshotRootService.Impl` 的 Handler 仍是 `lateinit`，但 `onBind` 在返回 binder 前经 `apply { onBind() }` 完成初始化，没有可观察的未初始化窗口，不再列；2026-10-24 r02 已修的符号链接、解压先清空、取消关管道不重复报。共 7 条。

## r02-1 Root 服务用 `throw RemoteException` 报错，异常过不了 Binder，客户端拿到的是看似合法的默认值

状态：收窄。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P1（正确性/契约）
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:34`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:68`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:89`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:316`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:353`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:20`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PackageManagerDelegate.kt:176`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/ProcessManager.kt:146`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/AppLauncher.kt:63`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/AppLauncher.kt:74`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:176`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:228`、`provider/src/main/aidl/tiiehenry/android/snapshot/provider/service/ISnapShotRootService.aidl:41`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:39`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:224`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:422`
- 现象：Root 进程的 Handler 有 11 处用 `throw RemoteException(...)` 表达失败（权限 7 处，SSAID、图标、运行状态、启动应用各 1 处）。Binder 只编组固定几类异常（`SecurityException`、`IllegalArgumentException`、`IllegalStateException`、`NullPointerException`、`UnsupportedOperationException`、`ServiceSpecificException`、Parcelable 异常等），`RemoteException` 不在其中。服务端 `Parcel.writeException` 遇到它会重新抛出，框架只在 root 进程 logcat 打一行 “Uncaught remote exception”，事务按失败返回，客户端代理读到空回复，结果是 0、空列表或 null，而不是异常。其余失败路径用另外两种约定：`FileSystemHandler` 的 `mkdirs` / `exists` / `getUid` / `openFile` / `md5` 用 `runCatching{}.getOrNull()` 转成 false、-1 或 null，且不留日志；`resetAppOps` 调 `ShellUtils.fastCmd` 后不看结果，一律返回 true（`PermissionManagementHandler.kt:353-359`），这让 2026-10-24 r02-4 “`resetAppOps` 返回 false 时权限恢复失败”的修复在 root 侧失效。客户端 `AppManagerImpl.safeCall` 再把剩下的异常也换成默认值。AIDL 方法签名只有布尔、整数或可空返回，没有错误字段。直接后果是快照元数据会记录错误内容：`ArchiveMaker.kt:422-428` 把 `getPermissions`、`getPackageUid`、`getPackageSsaidAsUser` 的结果写进 meta，root 侧读权限失败时，快照照常成功并记下一张空权限表，恢复时自然不会还原权限。`AppLauncher.kt:63` 在判断 `moveTaskToFront` 是否成功之前就关闭了 shell，失败时第 70 行在已关闭的 shell 上建任务并抛异常，第 74 行再转成 `RemoteException`，因此这条吞错路径在正常使用中就会被走到，只是客户端的 LauncherApps 兜底把它掩盖了。
- 复发机制：契约层没有错误通道，每个 Handler 作者各选一种失败表达方式。`RemoteException` 看上去正是 Binder 方法该抛的异常，新代码会继续照抄。客户端的 `safeCall` 又让所有约定在调用方眼里都变成同一个默认值，没有测试或检查能发现哪一种失败被丢掉了。
- 关联：对应 2026-08 发现 7 与加固计划 I3。I3 的最低交付（`FileSystemHandler` 所有失败路径留含原因的日志）未完成。`RemoteException` 不能跨 Binder 是本轮新确认的细节。

推测：客户端具体拿到哪个值取决于 AGP 生成的代理代码。若代理在 `transact` 返回 false 时改为抛异常，`safeCall` 仍会把它换成默认值，失败原因同样丢失。按空回复推算，`getPackageUid` 失败时客户端得到的是 0 而不是 -1，`AppManagerImpl.kt:224` 的 `uid != -1` 判断会放行，SSAID 会按 uid 0 去读写。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 收窄 | 主体属实：11 处 `throw RemoteException` 都在 Handler 里（`PermissionManagementHandler.kt:34`、`:36`、`:68` 先被同函数 `:88` 的 catch 收拢，再从 `:89` 抛出），AIDL 生成的代理 `ISnapShotRootService.java:1324-1326`（`provider/build` 下的 release 产物）不看 `transact` 的返回值，直接 `readException()` 再 `readInt()`，所以空回复下客户端得到 0、空列表或 null，`getPackageUid` 失败得 0 会越过 `AppManagerImpl.kt:224` 和 `PermissionRestorer.kt:134` 的 `-1` 判断；`resetAppOps` 恒为真（`PermissionManagementHandler.kt:353-359`）和 `ArchiveMaker.kt:422-427` 写空权限表也属实。不成立的是 `AppLauncher` 那段：libsu 6.0.0 的 `ShellImpl.exec0` 遇到已关闭的 shell 只调 `shellDied()`，返回 code 为 -1 的结果，不抛异常，所以 moveTaskToFront 失败后 `AppLauncher.kt:70` 静默得到失败结果并返回 false，走不到 `:74`；这其实是另一个缺陷（`:63` 过早关闭 shell，`am start` 永远不会执行），不能证明 RemoteException 吞错在日常使用中被触发。root 侧错误分层的另一角度见 r03-4。 |

**方案**

- root 侧把 11 处 `throw RemoteException(...)` 换成能过 Binder 的 `IllegalStateException`，保留原消息；加一个源码扫描单测，断言 `provider/src/main/java/.../service/handler/` 下不再构造 `RemoteException`。这一步只动 `provider`，可单独交付。
- `AppManagerImpl` 对写进快照元数据的三项（`getPermissions`、`getPackageUid`、`getPackageSsaidAsUser`）不再用 `safeCall` 的默认值，把异常交给 `ArchiveMaker`，由它把该应用的快照判为失败；`getPackageUid` 的失败值统一为 -1。守住的不变量是：root 侧失败不会被写成“空权限表”或“uid 0”。
- `resetAppOps` 改看命令退出码（和 r02-2 的 argv 改造一起做）；`AppLauncher` 把 `shell.close()` 移到 `finally`，moveTaskToFront 失败后仍能执行 `am start`。
- 与计划的关系：[加固计划 I3](../../plans/2026-08-arch-hardening.md) 的最低交付只覆盖 `FileSystemHandler` 的失败日志，计划的非目标又排除了 `IFileSystem` 布尔方法的错误码化；本方案只改异常类型和三处元数据调用，不与之冲突，属于新增。验收：在设备上对不存在的包名制作快照，app 侧日志能看到带包名的异常，快照报失败而不是成功。

**落地**（agent:root-surface-fixer，2026-11-07）：方案第一步完成。`SsaidManagementHandler` 与 `getPermissions` 外层 catch 此前已改，余下 10 处（`PermissionManagementHandler` 6 处、`PackageManagerDelegate.loadIcon`、`ProcessManager.isPackageRunning`、`AppLauncher.launchApp`）全部改为 `IllegalStateException`，保留原消息，删掉不再使用的 `RemoteException` import。`getPackageUid` 失败时客户端现在收到 `IllegalStateException`，`AppManagerImpl.safeCall` 换成 -1，不再从空回复读出 0。新增 `RootServiceExceptionsTest`：扫描 `provider/src/main/java/.../provider/service/`、`root/`、`filesystem/root/` 下的源码（跳过 app 进程里的 `SnapShotRootServiceClient.java`），断言没有构造 `RemoteException(`。方案第三步此前已随 r02-2 落地（`resetAppOps` 看退出码、`AppLauncher` 不再提前关 shell）。顺带做了第二期第 3 批的 `AppLauncher` 项：API 36 上 `am moveTaskToFront` 是 `Unknown command`、退出 255（[r08 核对](r08-fix-root-commands.md)），所以删掉 `dumpsys activity tasks` 解析和这一步，`launchApp` 只执行原来每次都会走到的 `cmd activity start` 加启动器 Intent；`RootArgv.amMoveTaskToFront`、`dumpsysActivityTasks` 一并删除。未做：方案第二步（`AppManagerImpl` 对写进元数据的三项不再用默认值、`ArchiveMaker` 判失败），`AppManagerImpl` 不在本次范围；真机验收。需求已补：AS-13.4（Root 侧失败以 Binder 能传给调用方的异常报告），`RootServiceExceptionsTest` 已标验收（agent:spec-writer，2026-11-07）。

**落地（续）**（agent:followup-fixer，2026-11-07）：方案第二步。`getPermissions` 与 `getPackageSsaidAsUser` 此前（r05-4 落地）已去掉 `safeCall`；本次 `AppManagerImpl.getPackageUid` 也直接调 root 服务：root 侧报 `applicationInfo` 为空时返回 -1，读取失败或未连接时抛异常，不再折成默认值，`IPermissionManager.getPackageUid` 的注释写明这一约定。`ArchiveMaker` 没有按方案把读失败判为快照失败，因为已采用的 AS-03.1 规定「备份时 SSAID 或权限读取失败，写进清单，不当成没有；提示用户」，而且部分 ROM 上 SSAID 读不到是常态：权限读失败仍记 `permissionsState = read_failed`、不写 `permissions.json`、提示用户（不会写成空权限表）；uid 改在 `readSsaidForSnapshot` 里读，uid 读取抛错或小于 0 都记 `ssaidState = read_failed` 并带上真实原因，不会拿错误的 uid 去读 SSAID；读成功但没有值记 `none`。`PermissionRestorer` 原来在 uid 为 -1 时抛 `IllegalStateException`，现在 uid 读取失败直接抛出 root 侧异常，恢复结果相同。测试：`SnapshotSideStateTest` 新增 uid 读取抛错、按解析出的 uid 读 SSAID 两条；`provider` 新增 `MetadataReadsPropagateTest`（三项不经 `safeCall`）。需求建议（agent:spec-writer）：若要按方案把权限读失败改成快照失败，需要先改 AS-03.1 并补决策记录；目前不变量「root 侧失败不会被写成空权限表或 uid 0」由清单状态守住。待真机：对不存在或刚卸载的包制作快照，日志能看到带包名的异常。

## r02-2 快照里的 tar 成员名、额外项目路径和包名被拼进 root shell 命令字符串，双引号挡不住命令替换

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P1（正确性/契约）
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:44`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:93`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:112`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PackageManagerDelegate.kt:195`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PackageManagerDelegate.kt:237`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/PmShell.kt:25`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/PmShell.kt:46`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/PmShell.kt:131`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/ShellResult.kt:11`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:46`、`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:134`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:471`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:140`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/SELinuxShell.kt:49`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/ProcessManager.kt:17`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/AppLauncher.kt:69`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PackageManagerDelegate.kt:265`、`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:83`、`docs/architecture/cross-cutting/security.md:17`
- 现象：快照放在共享存储上，并按设计经 Syncthing 在设备间同步，任何持有全部文件访问权的应用也能写入。快照内容进入 root 命令时有三条路径没有转义。第一条是 APK 安装：`ApkInstaller` 把存档里的 APK tar 解到 app 缓存下的临时目录（`ApkInstaller.kt:44-46`），把所有以 `.apk` 结尾的文件名拼成完整路径交给 `installApk` / `installApks`（`ApkInstaller.kt:93`、`101`、`112-124`）。Root 侧的 `PmShell` 把路径包在双引号里，再用空格拼成一条命令交给 `Shell.cmd`（`PmShell.kt:25`、`46-88`、`131-140`，`ShellResult.kt:11-12`）。sh 在双引号内仍会展开 `$(...)` 和反引号；临时目录在 `/data` 上，文件名连双引号本身都能包含。因此存档里一个名为 `$(命令).apk` 的 tar 成员，会在恢复未安装应用时以 root 执行。第二条是额外项目：目标路径直接取 meta JSON 里的字符串（`ArchivedApp.kt:134`），`RestorePreflight` 只检查它是绝对路径且有父目录（`RestorePreflight.kt:46-51`）。该路径先作为 root 写入目标，再在 app 进程的 root 主 shell 里经 `SELinuxShell.getContext` 拼进 `ls -Zd "$path"`（`DataRestorer.kt:140`、`SELinuxShell.kt:49-58`），同样会做命令替换。第三条是包名：`ProcessManager` 四个方法、`AppLauncher`、`uninstallApk`、`resetAppOps` 都把包名不加引号地拼进命令，而包名来自 meta JSON（`ArchivedApp.kt:83-90`）。眼下这些调用前大多先经过 `isInstalled`（`ArchiveRestorer.kt:246`、`420`，`GroupItemAdapter.kt:147`），带元字符的名字过不了这一关，但这层保护靠的是调用方的顺序，root 侧并不校验。md5 校验帮不上忙，因为 md5 就写在同一份 meta 里。安全文档把“快照文件被篡改”定为低风险，理由是“设备 Root 后文件系统本身已不安全”（`security.md:17`），可这里的攻击者是没有 root 的应用或同步对端，这条链正好把它们提升为 root。
- 复发机制：仓库里有三种拼 shell 字符串的写法（`PmShell`、`SELinuxShell`、Handler 内联字符串），都靠手工加双引号，没有共用的 argv 构造或转义工具。也没有一条规则把存档内容当作不可信输入。Root 侧的 AIDL 方法接收任意 `String`，不校验包名格式和路径。以后每加一个“把快照里的东西交给 shell”的功能，都会再出现同样的拼接。
- 关联：新问题。它和 2026-08 安全观察 1、2 相邻，但不是同一件事：那两条讲的是 `callTarCli` 的 argv 和 app 进程主 shell 的存在。加固计划 I5 的 argv 白名单覆盖不到这里。

推测：Android 外部存储会拒绝少数 FAT 非法字符（如双引号），但 `$`、`(`、`)`、反引号、`;` 都是合法字符，所以经共享存储传进来的目录名同样能触发第一、二条路径。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | 三条污点链都追到了 root shell：第一条，`ApkInstaller.kt:44-46` 让 root tar 把存档解到临时目录，`:112-124` 把列出的文件名原样拼成路径，经 `PackageManagerDelegate.kt:195`、`:237` 进入 `PmShell.kt:25`；libsu 6.0.0 的 `CommandSource` 把整串命令加换行写进 `su` 或 `sh` 进程的 stdin，效果等同把整行交给 shell 解析，双引号挡不住 `$(...)` 和反引号，文件名里的换行还能直接断出新命令。第二条，额外项目目标路径来自 meta（`ArchivedApp.kt:134`），`RestorePreflight.kt:46-49` 只查绝对路径和父目录，`DataRestorer.kt:140` 经 `SELinuxShell.kt:49-58` 把它拼进 app 进程主 shell；2026-10-24 r09-5 落地的规范化检查只管制作侧额外项名称和恢复侧 `item.file`（`RestorePreflight.kt:62`、`:87-94`），不碰 tar 成员名和目标路径，中间没有任何转义。第三条比作者写的更容易触发：恢复未安装应用时，只要 meta 没有普通数据项，`PermissionRestorer.kt:58` 的 `getPackageUid` 失败按 r02-1 的 Binder 行为会得到 0（据生成代理推断，未在设备上验证），越过 `:134` 的 `-1` 判断，带元字符的 meta 包名随即进入 `PermissionManagementHandler.kt:353` 的 `appops reset`，并不依赖 `isInstalled` 的顺序保护。 |

**方案**

- 新增不变量：root 侧命令一律不经 shell 解析来自调用方的字符串。`PmShell`、`ProcessManager`、`AppLauncher`、`uninstallApk`、`resetAppOps` 改用 `ProcessBuilder(listOf("pm", "install", ..., path))` 这类显式 argv（root 进程本身是 uid 0，不需要 `su`），`pm install-create` 后面的 `grep` 改在 Kotlin 里解析输出。这一步只动 `provider`，可单独交付。
- root 侧在 `SnapshotRootService.Impl` 入口按 Android 包名规则校验 `packageName`，不合规就抛 `IllegalArgumentException`，不再依赖调用方先调 `isInstalled`。
- 额外项目这一支随 [加固计划 D4](../../plans/2026-08-arch-hardening.md) 把 `SELinuxShell` 移进 root 进程，改用 `android.os.SELinux` 或 argv fallback（与 r01-1 的方案一致）。D4 落地前，可先在 `SELinuxShell` 里改用单引号包裹（`'` 写成 `'\''`），并拒绝含换行或 NUL 的路径，作为止血。
- 文档：`docs/architecture/cross-cutting/security.md:17` 改为“快照内容是不可信输入”，写明攻击者是没有 root 的应用或同步对端。额外项目目标路径本身就是任意 root 写入点，转义修不了，建议另开一条 `dev/inbox` 由人决定是否限制目标路径。
- 验收：JVM 单测覆盖 argv 构造和包名校验，输入含 `$(touch x)`、反引号、双引号、换行和分号；设备手测用一个 tar 成员名为 `$(id>/data/local/tmp/r02-2).apk` 的存档恢复未安装应用，`/data/local/tmp/r02-2` 不得出现。[加固计划 D5](../../plans/2026-08-arch-hardening.md) 只管 `callTarCli` 的 argv，本条其余部分都是新增。

**落地**（agent:main，2026-11-06）：新增 `root/ShellArgs.kt`、`root/RootArgv.kt`、`root/RootCommand.kt`；`pm install`/`install-create`/`write`/`commit`/`abandon`、`uninstall`、`ProcessManager`、`AppLauncher`、`appops reset` 全部改为 `ProcessBuilder` 显式 argv，`install-create` 的会话号在 Kotlin 里解析；`PmShell`、`SELinuxShell`、`ShellResult` 删除。`SnapshotRootService.Impl` 在会拼进命令的入口按 Android 包名规则校验，不合规抛 `IllegalArgumentException`。额外项目这一支随 r01-1 下沉。`RootArgvTest` 覆盖转义、包名校验、argv 构造和真实 `sh`/`printf` 下的无注入。额外项目目标路径是否限制另记 [待处理项](../../../archive/dev/inbox/security/extra-item-restore-target.md)。顺带修了 `AppLauncher` 提前关闭 shell、`am start` 从不执行的问题。真机验收未做。`security.md` 的「快照内容是不可信输入」未改（该文件另有他人未提交改动）。

**落地**（agent:extra-target-fixer，2026-11-07）：余项完成。

- 额外项目路径按 [额外项目的路径允许域](../../../docs/decisions/extra-item-restore-target.md) 限制（AS-06）。新增 `provider/.../filesystem/ExtraItemTargets.kt`，app 与 Root 进程共用：`check` 按分组用户和被恢复的包判断，`checkExtractionTarget` 是 Root 解压入口用的并集。路径含 `.`/`..` 分量直接拒绝，共享存储按大小写不敏感比较。
- app 侧三处：`RestorePreflight.prepare`（选中的额外项目越界时在 md5 校验前抛 `ArchiveValidationException`，文案带项目名和路径）、`ArchiveMaker` 经 `prepareExtraItemCompression` 的 `requireAllowedPath` 在压缩前失败、`ExtraItemEditBottomSheet` 打开已有项、选回路径和 `confirmEdit` 时显示原因且不保存。恢复进度的额外项目行显示目标路径。
- Root 侧：`TarArgvValidator` 的解包形状必须是 `tar -xpf - -C <目录>` 且目录在并集内；`FileSystemHandler` 的 `extractTar`、`extractTarFromFd` 和 `callTarCli` 的解包形状经新增的 `RootExtractTargets`，原路径和 `canonicalPath` 都要通过，建目录前后各判断一次。
- `security.md` 威胁模型新增「快照内容与共享存储上的配置是不可信输入」一行（高），替换原「快照文件被篡改」（低）；IPC 与残余风险同步。
- 测试：`ExtraItemTargetsTest`、`RootExtractTargetsTest`、`TarArgvValidatorTest`（解包形状改动）、`RestorePreflightTest`、`ExtraItemSnapshotGateTest`、`FilePickerPathsTest`。
- 残余：Root 侧不知道被恢复的包，并集挡不住写进别的包的私有目录；解压后替换目标的 `move` 不在校验内；制作时读取源路径的符号链接只由 app 侧字面判断，Root 打包侧（`tar -cpf` 的 `-C`）未加允许域。真机未验：篡改 meta 的恢复失败、配置页输入 `/data/system` 不能保存、`canonicalPath` 在各设备上不误拒正常恢复。

## r02-3 Root 服务表面等价于任意路径 root 读写加任意参数 tar 执行，而同一进程已挂上三个导出入口

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P1（正确性/契约）
- 代码：`provider/src/main/aidl/tiiehenry/android/snapshot/provider/service/ISnapShotRootService.aidl:66`、`provider/src/main/aidl/tiiehenry/android/snapshot/provider/service/ISnapShotRootService.aidl:70`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapshotRootService.kt:190`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:99`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:115`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:171`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:228`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TarCliLaunch.kt:10`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/root/fsm/FileSystemManagerRootService.kt:9`、`app/src/main/AndroidManifest.xml:18`、`app/src/main/AndroidManifest.xml:63`、`app/src/main/AndroidManifest.xml:71`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:27`、`DESIGN.md:19`
- 现象：`callTarCli` 把调用方给的 argv 除第 0 项外原样交给 root 进程里的 GNU tar（`SnapshotRootService.kt:190-192`、`TarCliLaunch.kt:10-16`），没有任何校验，`--to-command`、`-I`、`--use-compress-program`、`--checkpoint-action=exec` 都能以 root 执行程序。它的另外三个参数也是任意 root 路径：`stdOut` / `stdErr` 经 `Redirect.to(File(...))` 以 root 创建或截断任意文件（`FileSystemHandler.kt:115-116`），`pipeFile` 经 `Redirect.from` 以 root 读取任意文件（`FileSystemHandler.kt:171-174`）。其余文件方法都按路径工作：`openFile` 带 `MODE_CREATE` 时会先建好父目录再返回 root 打开的 fd（`FileSystemHandler.kt:228-237`），`copyRecursively`、`deleteRecursively`、`writeText`、`setUid` 都接受任意路径；`FileSystemManagerRootService` 则直接暴露完整的 libsu-nio 文件系统。所以 app 进程与 root 之间实际上没有权限边界，DESIGN.md:19 的“仅包含预定义方法，无任意命令执行”没有任何执行点。过去的缓解理由是“只有本应用进程能绑定 Root 服务”。现在同一个进程里还有导出的 `InstanceControlService`、导出的 `InstanceProvider`（`AndroidManifest.xml:63-75`，所需权限是 `protectionLevel="normal"`，见第 18-20 行）和监听 `127.0.0.1:47331` 的 MCP 服务（`McpInstanceServer.kt:27`、`183`）。它们的门禁（同意名单、证书、令牌）都写在 app 代码里，网关或解析层的任何缺陷都等同于 root 缺陷。
- 复发机制：AIDL 方法的粒度是“通用原语”（路径加 argv），而不是“领域操作”（打包某应用的某数据项）。新功能只要再调用这些原语就能做到任何事，root 侧没有位置放策略。
- 关联：对应 2026-08 安全观察 1 与加固计划 I5（`TarArgvValidator` 仍不存在）。I5 只管 argv；`stdOut` / `stdErr` / `pipeFile` 和路径型文件方法不在任何计划条目里。导出入口带来的放大是新情况，文档侧见 r06-2。

推测：libsu `RootService` 是否会在服务端校验绑定方 uid，本轮没有读 libsu 源码确认。若不校验，暴露面还要再大一圈。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | 行号属实：`TarCliLaunch.kt:10-16` 把 argv 原样交给 GNU tar，`FileSystemHandler.kt:115-116`、`:171-174` 以 root 打开调用方给的任意输出、错误和输入路径，`:228-236` 的 `openFile` 会先建父目录；`AndroidManifest.xml:18-20` 的 `CONTROL_INSTANCES` 是 `normal`，`:63-75` 导出 Service 和 Provider，门禁写在 app 代码里（`InstanceCaller.kt:21-30` 取调用方 uid 和签名证书），MCP 只监听 `127.0.0.1`（`McpInstanceServer.kt:27`），并在 `:134-137` 校验 Bearer 令牌的 SHA-256。作者的推测我按 libsu 6.0.0 字节码确认了：`RootServiceServer.connect` 和 `bind` 只拿 `getCallingUid()` 记账，不拒绝任何 uid；但服务管理 binder 由 root 进程用 `setPackage` 定向广播只交给本包，本应用也没用 daemon 模式（不会 `addService`），所以外部应用拿不到这个 binder，暴露面仍限于 app 进程本身。argv 部分已在 [加固计划 D5](../../plans/2026-08-arch-hardening.md)，路径型参数和导出入口带来的放大是新增；文档侧见 r06-2。 |

**方案**

- 已在计划：按 D5 实现 `TarArgvValidator` 并接入 `callTarCli`，可单独交付。
- 新增：同一入口校验 `stdOut`、`stdErr`、`pipeFile`，规范化后必须位于本应用缓存目录（app 侧创建 FIFO 的位置）之内，`lstat` 结果为 FIFO 或尚不存在，否则返回错误码。这样 tar 的三个路径参数从“任意 root 读写”收成“只碰自己的临时文件”。
- 新增：`SnapshotRootService.Impl` 覆写 `onTransact`，`Binder.getCallingUid()` 不等于本应用 uid 时抛 `SecurityException`。libsu 不做这件事，这几行是纵深防御，防止 root binder 日后被误转交给外部调用方。
- 路径型文件方法（`openFile`、`copyRecursively`、`deleteRecursively`、`writeText`、`setUid`）的领域化收窄不在本条做，等 D4 之后按调用点逐个评估。本条先随 r06-2 删掉 `DESIGN.md:19` 里“无任意命令执行”的说法。
- 验收：`TarArgvValidator` 单测按 D5；路径校验单测覆盖 `../`、符号链接和缓存目录以外的绝对路径；uid 判定写成纯函数，用 JVM 单测覆盖本应用 uid 与其他 uid 两种输入。

**落地**（agent:root-surface-fixer，2026-11-07）：前三条方案完成。

- argv 盘点：`callTarCli` 只有两个调用点，都在 `FileSystemImpl`。`createTarArchive` 发 `tar -cpf <target> -C <dir> [--exclude=<模式>]* [-X <文件>]* -- <成员>`（拼法抽成 `buildSingleTarCommand`），`createTarArchiveForMultiple` 发 `buildMultiTarCommand` 的 `tar -cpf <target> [-C <dir>] --add-file=<名字>...`；现网 `target` 恒为 `-`（`ZstdCompressor`、`TarCompressor`），`-X` 列表恒为空（`ArchiveMaker` 传 `arrayListOf()`），排除模式来自共享存储上的配置。第三处是 root 内部的解包 `tar -xpf - -C <dir>`，走 `TarJNI.callCli` 而不经 `callTarCli`，抽成 `extractTarArgv` 后也过校验。
- 新增 `service/handler/TarArgvValidator.kt`：`argv[0]` 必须是 `tar`；`argv[1]` 是由 `c`/`x`（恰好一个）、`p`、`f` 组成的短选项簇且 `f` 在末尾；归档必须是 `-`，从而 `host:path` 远程归档也被拒；打包模式之后只收 `-C <绝对路径>`、`-X <绝对路径>`、`--exclude=…`、非空 `--add-file=…`、`--` 和其后的非空成员名，解包模式只收 `-C <绝对路径>`；`--` 之前不收裸操作数，其余一律拒绝。和 D5 原设计的差别：归档限定为 `-`，`-C`/`-X` 的值必须是绝对路径。
- 新增 `service/handler/TarIoPaths.kt`：`stdOut`、`stdErr` 必须是 FIFO 或尚不存在，`pipeFile` 非空时必须是 FIFO 或普通文件；路径要绝对、不含 NUL，`canonicalPath` 严格位于 Root 进程上下文的 `cacheDir` 之内，路径本身经 `Os.lstat` 判断，是符号链接就拒绝。libsu 6.0.0 的 `RootServerMain` 用 `createPackageContextAsUser(包名, …, 客户端 uid / 100000)` 建上下文，所以这个 `cacheDir` 就是 app 进程 `createTempFile` 建 FIFO 的目录。`FileSystemHandler.callTarCli` 先跑两项校验，被拒时记日志、返回新常量 `TAR_REJECTED`（-2），不启动 tar；tar 无法启动仍返回 -1。残留：校验与 `ProcessBuilder` 按路径打开之间有竞态窗口，缓存目录归 app uid 所有。
- 新增 `service/RootCallers.kt`，`SnapshotRootService.Impl.onTransact` 对 `FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION` 的调用要求 `Binder.getCallingUid() == context.applicationInfo.uid`，否则抛 `SecurityException`（Binder 会把它传给调用方）。若 libsu 建按用户的上下文失败、退回用户 0 的上下文，次用户下的调用会全被拒，需在多用户设备上确认。
- 测试：`TarArgvValidatorTest`（17 条：三处现网 argv 和含 `--to-command=sh`、`$(id)`、换行的排除模式通过；`-I`、`--use-compress-program`、`--to-command`、`--checkpoint-action`、`--rsh-command`、`-F`、`--info-script`、`--new-volume-script`、长选项缩写、`-T`/`--files-from`/`--exclude-from`、越界模式簇、非 `-` 归档、相对 `-C`/`-X`、`--` 前的裸操作数、空成员名、解包带成员或排除项全部被拒；再用本机 GNU tar 跑一遍，确认通过校验的恶意模式和名字只当模式和文件名用，标记文件不出现）、`TarIoPathsTest`（12 条：缓存内 FIFO、子目录、缺失输出、普通文件只读不写、目录、指向内外的符号链接、跳出缓存的父目录链接、`../`、缓存外绝对路径、同前缀兄弟目录、缓存目录本身、相对路径与 NUL）、`RootCallersTest`（2 条）。`:provider:testDebugUnitTest` 全部通过。
- 文档：`docs/architecture/root-service.md`「安全隔离」写明白名单与路径规则，`docs/architecture/cross-cutting/security.md` 威胁表、IPC 安全与残余风险同步，`docs/modules/provider/INDEX.md` 补新类。`DESIGN.md:23` 仍写「`callTarCli` 尚无 argv 白名单」，本轮由 agent:spec-writer 负责该文件，未改。
- 需求建议（未写入，交 agent:spec-writer）：在 `docs/requirements/snapshot-safety.md` 新增一条「Root 服务只为本应用执行受限的 tar」，验收拆成「`callTarCli` 拒绝白名单外的 argv」（`TarArgvValidatorTest`）、「tar 的 I/O 路径只能在本应用缓存目录内」（`TarIoPathsTest`）、「非本应用 uid 的调用被拒」（`RootCallersTest`）、「Root 侧失败以 Binder 能编组的异常传给调用方」（`RootServiceExceptionsTest`）。需求已补：AS-13（.1 argv 白名单、.2 I/O 路径限于缓存目录、.3 只接受本应用 uid、.4 Binder 能编组的异常），四个测试已标验收；`DESIGN.md` 第 23 行按现状改写，`compression-pipeline.md` 与 `docs/systems/compression/INDEX.md` 补了参数校验和调用方限制（agent:spec-writer，2026-11-07）。
- 未做：路径型文件方法的领域化收窄（方案第四条，等后续按调用点评估）；第 2 批的允许域下沉到 root 解压入口；真机验收（压缩、恢复各跑一次，确认缓存目录判定与 uid 校验不误拒）。

**落地**（agent:tar-fixer，2026-11-07）：加固第二期第 3 批的两个缺口，打包入口的源路径和解压后的改名，按解压入口已有的允许域补上。

- 盘点。打包：`callTarCli` 的打包形状只来自 `FileSystemImpl.createTarArchive`（`-C <目录> -- .` 或 `-C <父目录> -- <文件名>`）和 `createTarArchiveForMultiple`（`[-C <目录>] --add-file=<名字>…`），调用方只有 `ArchiveMaker`：数据项目录是 `AppInfo` 的 `/data/user/{u}/<pkg>`、`/data/user_de/{u}/<pkg>`、`/data/media/{u}/Android/data|obb|media/<pkg>`；额外项目已在 app 侧过按包的 `ExtraItemTargets.check`；APK 是 `ApplicationInfo` 的 `sourceDir` 与 split，即 `/data/app/…/*.apk`，未更新的系统应用在 `/system`、`/product` 等分区。`-X` 列表恒为空。改名：解压后的改名只有 `publishExtractedDirectory`（两个解压器，临时目录与备份目录是目标的同级 `.{名}.extract-*`、`.{名}.backup-*`）和额外项目单文件恢复的 `replaceRestoredFile`（同级 `.snapshot-restore-*/<名>`、`.snapshot-original-*`）。APK 恢复解压到 app 缓存目录下的 `apk-*`，同样在 `/data/user/{u}/…` 之内。快照存放根不是任何打包源或解压后的改名路径。
- 打包：`TarArgvValidator.createMembers` 把每个成员按它前面最后一个 `-C` 拼成绝对路径，成员名含 `.`、`..` 分量（整名 `.` 除外）、以 `/` 结尾或相对成员前没有 `-C` 时拒绝。新增 `RootArchiveSources`：范围 `ArchiveSourceDomain` 是 `checkExtractionTarget` 的并集，加 `/data/app`、`/mnt/expand/<uuid>/app`、`/system`、`/system_ext`、`/product`、`/vendor`、`/odm`、`/oem` 下的 `.apk` 文件。原路径和 tar 实际打开的路径都要通过：成员 `.` 由 tar `chdir` 进入，解析整条路径；具名成员只解析父目录，因为 tar 不带 `-h` 时把末端符号链接存成链接（测试里用本机 GNU tar 确认）。被拒时 `callTarCli` 返回 -2，压缩任务是 `ERR_ARGV_REJECTED`（AS-06.7）。
- 改名：`ISnapShotRootService.moveExtracted` 与 `IFileSystem.moveExtracted`，Root 侧源和目标都经 `RootExtractTargets.requireEntry`（原路径与解析父目录后的路径），源不存在或目标已存在时返回 false，建目标父目录后再判断一次，再 `Os.rename`。上面盘点到的两处改用它（AS-06.8）。其他调用方的 `IFileSystem.move` 仍是 libsu-nio 的通用改名。
- 测试：`RootArchiveSourcesTest`（15 条：现网全部打包形状含 split、系统应用、扩展存储 APK 与同名 APK 冲突时的相对成员；域外目录和文件、安装根下非 APK、`..`/`./`/尾 `/` 成员、绝对成员、无 `-C` 的相对成员、多个 `-C` 的就近规则；`-C` 是指向域外的符号链接、成员在符号链接目录之下被拒，具名符号链接成员通过；解析前先做字面判断、解析失败拒绝；本机 GNU tar 对比具名链接与 `-C` 链接）、`RootExtractTargetsTest` 新增 5 条（解压器与额外项目恢复的全部改名路径通过、域外拒绝、父目录符号链接绕过拒绝、末端符号链接按链接本身通过、`resolveParent`）。
- 残余：校验与 tar 打开、与 `rename` 之间的竞态窗口同 AS-13.2；`-X` 文件不在校验内（只读排除模式，现网为空）；Root 侧不知道正在存档的包，打包时挡不住读别的包的数据目录。真机未做：系统应用、二级用户各存档、恢复一次，确认 `canonicalPath` 不误拒。

## r02-4 app 进程常驻 root 主 shell，恢复的属主与 SELinux 还原仍经它执行，外部切换实例也走这条路

状态：重复。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P1（正确性/契约）
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppShell.kt:23`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:46`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/SELinuxShell.kt:28`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:13`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:51`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:108`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:113`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:211`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:217`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:104`
- 现象：`AppShell.initMainShell` 把 app 进程的默认 shell 设为 `su`，加 `FLAG_MOUNT_MASTER`，并在初始化时 `nsenter` 进入全局挂载命名空间（`AppShell.kt:23-32`，由 `SnapshotApp.kt:46` 调用）。此后 app 进程里任何 `Shell.cmd` 都以 root 运行。恢复时的数据解包在 root 进程里完成（`FileSystemHandler.extractTar*`），随后的 `chown -hR` / `chcon -hR` 和读取原上下文，却由 `DataRestorer` 经 `SELinuxShell` 在 app 进程的这个主 shell 里执行（共 5 处）。同一次恢复因此由两个 root 执行者分担：它们在不同进程，挂载命名空间来源不同，失败语义也不同（一边是 `ShellResult.code` 加输出文本，一边是布尔值），中间没有任何协调。Root 进程已经有基于 `Os.lchown` 的非递归 `setUid` / `setGid`（`FileSystemHandler.kt:217`、`227`），但没有递归 chown，也没有 SELinux 接口。外部调用方发起、经用户确认的实例切换会走 `InstanceStore.restore`，再到 `ArchiveRestorer` 和 `DataRestorer`（`InstanceStore.kt:104`、`112`），所以导出入口触发的恢复同样会用到 app 进程的 root shell。
- 复发机制：只要 app 进程持有可用的 root 主 shell，而 AIDL 又缺某个 root 操作，最省事的做法就是在 app 进程里直接拼 shell。加固计划 I4 只禁业务代码出现 `Shell.cmd(`，经 `provider.root.*` 封装间接调用不会被字面扫描发现。
- 关联：对应 2026-08 发现 3、安全观察 2，加固计划 D4 / I4（均未开始）。r01-1 从模块边界角度记录了同一现象，本条记录 root 通道与进程语义，核对时可合并。

推测：Root 服务进程由 libsu 经 app 主 shell 拉起，大概率继承了全局挂载命名空间，此时两边看到的路径一致。这一点没有在设备上验证；如果不一致，`chcon` 可能作用在与解包不同的视图上。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 重复 | 与 r01-1 是同一现象，按汇总人的裁定判重复，以 r01-1 为主条；r01-1 的核对已吸收本条的外部切换路径和两边失败语义不一致这两点。本条事实我核过：`AppShell.kt:23-27` 设了 `su` 和 `FLAG_MOUNT_MASTER`，`DataRestorer.kt:51`、`:108`、`:113`、`:140`、`:211` 五处经 `SELinuxShell.kt:28` 的 `Shell.cmd` 在 app 进程执行，外部切换经 `InstanceStore.kt:104`、`:112` 进入恢复；`FileSystemHandler.kt:227` 应为 `:226`（`setGid` 所在行）。复发机制里说经 `provider.root.*` 的间接调用躲得过 I4 不准确：I4（`dev/plans/2026-08-arch-hardening.md:31`）同时禁止 `:app` 引用 `provider.root.*`，`DataRestorer.kt:13` 的导入会被扫描拦下。 |

## r02-5 同一个 Root binder 的两条客户端路径连接语义不同，`AppManagerImpl` 不等待也不重绑，断连被当成“未安装”“无权限”

状态：收窄。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P2（结构性债）
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:36`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:58`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:130`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:234`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:92`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:18`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:176`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:689`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/ProvidersImpl.kt:33`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:271`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:387`
- 现象：`FileSystemImpl` 每次调用都经 `FileSystemProviderImpl.awaitRootService` 取服务，binder 死后会懒重绑并在工作线程等待（`FileSystemProviderImpl.kt:92-117`）。`AppManagerImpl` 包的是同一个 `SnapShotRootServiceClient`，却直接读 `client` 字段（`AppManagerImpl.kt:36-37`），既不等待也不重绑。binder 死亡时 `IServiceClient` 把 `client` 置空（`IServiceClient.java:689`），观察者列表没有任何消费者（第 176-180 行；仓库里没有 `addConnectionObserver` 调用）。从这时起，直到某次 `IFileSystem` 调用碰巧触发重绑，所有 `IAppManager` 调用都会在 `safeCall` 里抛出 `IllegalStateException`，并换成领域意义上的默认值：`isInstalled` 为 false，`getPermissions` 为空列表，`getPackageUid` 为 -1。`fetchInstalledAppInfos` 还会用这份空结果清空并覆盖已安装应用缓存（`AppManagerImpl.kt:58-67`）。启动时 `bindRootService` 到连接完成之间也有同样的窗口。`ProvidersImpl.getAppManager` 只返回惰性对象，不碰 binder（`ProvidersImpl.kt:33-35`），所以 `MainActivity` 用 `providers.appManager` 做的“服务可用”检查（第 271-273 行、第 387-389 行）实际只验证了 `fileSystem` 一侧。AGENTS.md 要求“初始空 Map 不是已加载”，并为应用目录加了可见时退避重试，这在一定程度上是在界面层补这个缺口。
- 复发机制：`Providers` 契约没有连接状态，一次调用会不会等连接，取决于落到哪个实现。新加的 `IAppManager` 方法会照抄 `safeCall(默认值)`，把“服务不可用”继续翻译成某个合法答案。
- 关联：新问题。2026-08 杂项的 libsu-nio 重连已在 `FileSystemProviderImpl` 修复，但修复只覆盖了 `IFileSystem` 一侧。文档侧见 r06-6，主线程取 `fileSystem` 的问题见 r04-2。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 收窄 | 主体属实：`AppManagerImpl.kt:36-37` 直接读 `client`，不等待也不重绑，`safeCall` 把未连接换成默认值，`fetchInstalledAppInfos` 在 `:58-67` 用空结果覆盖缓存，`IServiceClient.java:689` 置空 client 后，`:176-180` 的观察者全仓无人注册，`ProvidersImpl.kt:33-35` 只返回惰性对象。不成立的是“`MainActivity` 的检查只验证了 fileSystem 一侧”：`ProvidersImpl.kt:48-49` 的 `provide()` 先走 `FileSystemProviderImpl.kt:92-116` 的 `awaitRootService`，等的正是 `AppManagerImpl` 共用的那个 `SnapShotRootServiceClient`，所以 `MainActivity.kt:271-273`、`:387-389` 在检查那一刻也确认了主服务已连接；真正的缺口是检查之后 binder 再死，或调用方没有先碰 `fileSystem` 的那段时间。文档侧见 r06-6。 |

**方案**

- 把 `FileSystemProviderImpl.awaitRootService` 里“未连接就在主线程发起绑定、在工作线程等待”的逻辑提成 `SnapShotRootServiceClient` 上的一个方法，`AppManagerImpl.rootService()` 改调它；在主线程上仍立即失败，不阻塞界面。这是 [加固计划 D7](../../plans/2026-08-arch-hardening.md) 在主服务一侧的对应物，计划没有覆盖，属于新增。
- `fetchInstalledAppInfos` 区分“调用失败”和“确实没有应用”：失败时保留旧缓存，并把异常交给 `AppDataRepository`，让 `isAppsCatalogLoaded` 保持 false，走现有的退避重试，而不是发出一份空目录。
- 验收：设备上杀掉 root 服务进程后，不经任何 `IFileSystem` 调用，直接在应用页触发 `isInstalled`，结果仍为 true，日志里出现一次重绑；JVM 单测用假 client 覆盖“断连时缓存不被清空”。

**落地**（agent:module-fixer，2026-11-07）：方案第一条完成。`SnapShotRootServiceClient.awaitService(context)` 是主服务两条客户端路径共用的取服务入口：binder `isBinderAlive` 就直接返回；否则把一次 `fetchRemote` 投到主线程，调用线程最多等 10 秒让绑定发起，再 `waitFetch`（15 秒）；在主线程上调用时照样投递重绑，但立即抛 `IllegalStateException`。等待逻辑抽成纯 JVM 的 `provider/.../service/RootServiceAwait.kt`：并发调用共用一次投递，绑定失败、超时和中断都转成 `IllegalStateException`。`AppManagerImpl.rootService()` 与 `FileSystemProviderImpl.awaitRootService` 都改调它，`FileSystemProviderImpl` 里原来手写的 `rootBinding` 删除。行为差异：主服务断开后，`IAppManager` 调用在工作线程会触发重绑并等待，最坏约 25 秒，不再立即折成默认值；已连接时的判断从 `pingBinder` 改成 `isBinderAlive`，每次调用少一次 Binder 往返。方案第二条已经没有对象：`fetchInstalledAppInfos` 已删，应用目录走 `getInstalledPackages`，失败时抛出，不覆盖缓存；Root 侧的 `getInstalledAppInfos` 现在客户端无人调用。测试：`RootServiceAwaitTest`（6 条：已连接不绑定、工作线程在主线程绑定后等待、主线程立即失败但发起绑定、三个并发调用只绑定一次、绑定失败、绑定后仍未连接）。文档：`root-service.md`「连接生命周期」与客户端图、provider 模块页。未做：真机验收（杀掉 root 服务进程后，不经文件系统，直接在应用页触发 `isInstalled`，日志出现一次重绑，结果为 true）；`IServiceClient` 与文件服务两套状态机的合并仍归 r02-6。需求 AS-36 由 agent:main 补写（2026-11-07）；`isInstalled` 不再经 `safeCall` 折成 false，见 AS-34。

## r02-6 两个 Root 服务各有一套手写的绑定状态机，线程要求、超时和死亡处理互不一致

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P2（结构性债）
- 代码：`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:30`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:43`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:230`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:383`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapShotRootServiceClient.java:47`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapShotRootServiceClient.java:56`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:24`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:76`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:108`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:129`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:58`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:279`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:412`
- 现象：主服务用 `:api` 里 753 行的 `IServiceClient`，它有代际号、future 交接和 DeathRecipient，唯一的子类是 `SnapShotRootServiceClient`。文件服务用 `FileSystemProviderImpl` 里另写的一套（`FileSystemProviderImpl.kt:24-90`），锁、future 和死亡处理都是独立的。两套的约定不同。线程上，`IServiceClient.fetchRemote` 必须在主线程调用，否则直接抛异常（`IServiceClient.java:230-233`）；`FileSystemProviderImpl` 则自己 post 到主线程。超时上，`waitFetch` 等 15 秒（第 43 行），`awaitRootService` 先等 10 秒再叠加一次 `waitFetch`，最坏 25 秒（`FileSystemProviderImpl.kt:108-110`），`awaitManager` 等 10 秒（第 129 行）。死亡处理上，前者清空 client 并通知（无人订阅的）观察者，后者解绑后把重绑留给下一次访问（第 76-90 行）。绑定回调线程上，前者用一个静态的单线程非守护线程池（`IServiceClient.java:30-41`，经 `SnapShotRootServiceClient.java:47` 交给 `RootService.bind`），后者用 libsu 默认的主线程。`SnapShotRootServiceClient` 还留着按包名区分的静态 `instancesMap`（第 56-73 行），是多提供方设计的残留，实际只有一个包。`bindRootService` 有三个调用点（`SnapshotApp.kt:58`、`MainActivity.kt:279`、`412`），而绑定进行中再次调用 `fetchRemote` 会递增代际号并解绑尚未完成的连接，从头再绑（`IServiceClient.java:383-391`）。
- 复发机制：修一套不会自动修到另一套。2026-08 杂项的重连只在文件服务那套落地，`IServiceClient` 的观察者机制又一直没人用，正是这种分叉的结果。以后再加 Root 服务，很可能出现第三套。
- 关联：对应 2026-08 发现 4（`IServiceClient` 在 `:api` 内），加固计划 Phase E 的迁移任务未做。r01-3 从模块分层角度记录了同一个文件，本条记录两套状态机的语义分叉。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | 行号属实：`IServiceClient.java:30-41` 的单线程非守护线程池经 `SnapShotRootServiceClient.java:47` 交给 `RootService.bind`，`:230-233` 要求主线程，`:43` 等 15 秒；`FileSystemProviderImpl.kt:24-90` 是另一套锁和 future，`:108-110` 先等 10 秒再叠一次 `waitFetch`，`:129` 等 10 秒；`SnapShotRootServiceClient.java:56-73` 的 `instancesMap` 只用到一个包名。`IServiceClient.java:445-459` 的 `beginBind` 在未连接时递增代际号，`:383-391` 的 `bindRemote` 随即解绑上一次未完成的连接，三个调用点（`SnapshotApp.kt:58`、`MainActivity.kt:279`、`:412`）都会走到这里。[加固计划 Phase E](../../plans/2026-08-arch-hardening.md) 只把 `IServiceClient` 搬出 `:api`，不合并两套状态机，所以判成立；模块分层角度见 r01-3。 |

**方案**

- 先做不改语义的小步：超时统一成一个常量；删掉 `instancesMap`、`getInstance(String)` 和 `freeInstance`，`getInstance()` 改成普通单例；绑定进行中再调 `fetchRemote` 时直接返回当前 future，不再递增代际号、解绑重来。守住的不变量是“同一时刻最多一个未完成的绑定”。
- 再随 Phase E 把 `IServiceClient` 移到 `provider` 之后，让文件服务也用它的一个子类（`FileSystemManagerRootService` 的 binder 同样走代际号、DeathRecipient 和同一线程策略），删除 `FileSystemProviderImpl` 里手写的状态机；r02-5 的共用等待方法落在这个类上。
- 验收：冷启动后连续触发三个绑定调用点，日志里 `RootService.bind` 只出现一次；杀掉任一 root 进程后，下一次调用都能重连（复用计划 Phase D 的手测项）。

**落地**（agent:rootconn-fixer，2026-11-07）：两步合成一步做，与 r01-3 同一次改动。新增 `provider/.../service/RootServiceBinding.kt`（Kotlin，纯 JVM），两个服务各用一个实例，`RootServiceBindings` 接上 libsu：`RootService.bind` / `unbind` 投递到主线程，连接回调在共用的守护线程 `root-service-callbacks`。规则只有一套：同一服务同一时刻最多一次未完成的绑定，绑定进行中再请求（含三个 `bindRootService` 调用点）加入当前尝试，不递增代际号、不解绑重来；每次尝试带代际号，作废尝试晚到的回调只记日志；`asInterface`、`linkToDeath` 都成功且 binder 存活才发布；DeathRecipient、断开、`onBindingDied`、`onNullBinding` 或调用时发现 binder 已死，都丢弃连接并在主线程解绑，下一次调用重绑；`await()` 在工作线程等待、在主线程发起后立即抛错；超时统一为 `BIND_TIMEOUT_MILLIS`（15 秒，从尝试发起算），到期作废并解绑，下一次重来。删除 `IServiceClient`、`SnapShotRootServiceClient`（连同 `instancesMap`、`getInstance`、`freeInstance`）、`RootServiceAwait` 和 `FileSystemProviderImpl` 里手写的状态机；`FileSystemProviderImpl` 只剩发起文件服务绑定和 `provide()` 时等两个连接。r02-5 的共用等待入口落在 `RootServiceBinding.await()`，`AppManagerImpl.rootService()` 改调它，`RootServiceAwait` 的单测并入新测试。行为差异：主服务重连最坏等待从约 25 秒（10 秒等绑定发起加 15 秒 `waitFetch`）变为 15 秒，文件服务从 10 秒变为 15 秒；`bindRootService()` 可在任意线程调用，绑定进行中再调不再解绑重来；`waitForConnection()` 等两个服务（原来只等主服务），未连接时自己发起绑定；主服务的连接回调线程从 `api` 里非守护的单线程池换成守护线程，文件服务的回调从主线程换到这条线程；判断已连接只看 `isBinderAlive`，不再 `pingBinder`。顺带提供连接状态入口：`Providers.isRootServiceConnected()` 与 `addRootConnectionListener` / `removeRootConnectionListener`（`api` 新增 `RootConnectionListener` 接口），`ProvidersImpl` 合并两个连接，值变化时在主线程回调；app 层未接线。需求 AS-37（AS-37.1 单次绑定与超时作废、AS-37.2 文件服务同样重连、AS-37.3 连接状态），AS-36 的验收改指新测试。测试：`RootServiceBindingTest` 14 条（已连接不重绑、工作线程在主线程绑定后等待、主线程立即失败但发起绑定、主线程取已连接服务不阻塞、三个并发调用一次绑定、绑定中重复请求不重来、绑定失败后下次重绑、超时作废并解绑且晚到回调无效、无人等待的过期尝试被替换、binder 死亡后解绑并重绑且状态回调为 true/false/true、发现 binder 已死时重绑、旧连接晚到的断开不影响新连接、连接前断开让等待方失败、发布前已死的 binder 不交出）。文档：`root-service.md` 客户端架构、「连接生命周期」改成一张规则表并新增「连接状态」，provider、api 模块页，`security.md`，`overview.md`，`docs/wiki.json` 的 root-connection 监视路径。未做：真机验收（冷启动后三个绑定点日志里每个服务只有一次 `bind #1`；`kill` Root 进程后经应用管理和经文件系统的下一次调用都重连）。

## r02-7 启动时在主线程同步等待 root shell，root 可用性只在 `onCreate` 判断一次，挂起恢复绑死在这一次判断上

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P2（结构性债）
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:52`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:55`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:59`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:69`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppShell.kt:27`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:56`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:382`、`app/src/main/java/tiiehenry/android/app/snapshot/main/MainActivity.kt:412`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:158`、`app/src/main/AndroidManifest.xml:63`
- 现象：`SnapshotApp.onCreate` 在主线程调用 `Shell.getShell().isRoot`（第 55 行）。主 shell 尚未建立时，这一步会阻塞到 su 授权返回，或到构建器设定的 30 秒超时（`AppShell.kt:27`）。`MainActivity` 的检查也在 `Dispatchers.Main` 作用域里再调一次（第 56 行、第 382 行）。应用进程现在可以被外部调用方冷启动（导出的 `InstanceControlService` 和 `InstanceProvider`，`AndroidManifest.xml:63-75`），这时外部绑定要等这次阻塞结束才会被处理。root 判断的结果不保存：为 false 或抛异常时（第 57 行、第 69-71 行只 `printStackTrace`），既不绑定，也不执行 `recoverOrphanedSuspensions`（第 59-67 行）。之后用户授权、`MainActivity` 重新 `bindRootService`（第 279 行、第 412 行），也不会补跑挂起恢复，因为它全仓库只有 `SnapshotApp.kt:62` 一个调用点。结果是：被中断的快照挂起的应用会一直保持挂起，直到下一次冷启动时 root 恰好立即可用。
- 复发机制：没有一个对象负责“root 会话”的生命周期。root 检查、绑定和连接后任务分散在 `SnapshotApp`、`MainActivity` 两处和 `FileSystemProviderImpl` 的懒绑定里，每个新的“连接后要做的事”都得自己挑一个挂点，很容易只挂在冷启动上。
- 关联：新问题。

推测：`InstanceProvider` 在 `Application.onCreate` 之前就已发布，`onCreate` 卡在 `getShell` 期间到达的查询会在 binder 线程上访问还没赋值的 `_providers`（第 52 行之前），抛出 `UninitializedPropertyAccessException`，最后被网关转成 `FAILED`。这一点没有在设备上复现。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | 观察属实：`SnapshotApp.kt:55` 在主线程调 `Shell.getShell()`，受 `AppShell.kt:27` 的 30 秒超时约束；`:57`、`:69-71` 失败时既不绑定也不做挂起恢复，`recoverOrphanedSuspensions` 全仓只有 `SnapshotApp.kt:62` 一个调用点，`MainActivity.kt:279`、`:412` 的重绑不会补跑；导出 Service 的 `onBind` 在主线程分发，冷启动时要等这次阻塞结束。推测部分需要修正：`_providers` 在 `:52` 已经赋值，卡在 `:55` 期间到达的 Provider 查询在 binder 线程执行，不受主线程阻塞，也不会碰到未初始化的 `_providers`，未初始化的窗口只有 `:52` 之前那几行。加固计划没有涉及启动流程，属于新问题。 |

**方案**

- `SnapshotApp.onCreate` 把 root 检查移到后台线程：仍按 AGENTS.md 的顺序（MMKV、`ProvidersImpl`、`isRoot`、`bindRootService()`），只是 `isRoot` 在工作线程取得，`bindRootService()` 再 post 回主线程（`fetchRemote` 要求主线程）。同一次改动要更新 AGENTS.md 里启动顺序的描述，写明检查在后台线程。
- 把“连接成功后要做的事”挂在连接成功这一事件上：`ProvidersImpl` 在一次绑定成功后执行进程级的一次性任务，把 `recoverOrphanedSuspensions` 从 `SnapshotApp` 移进去，用原子标志保证每个进程只跑一次；这样 `MainActivity` 的重绑也能触发它。
- 验收：首次启动拒绝 root，随后在检查弹窗里授权并重试，遗留的挂起记录不重启进程就被恢复；冷启动时 StrictMode 不再报告主线程上的 `getShell` 等待。

**落地**（agent:app-state-fixer，2026-11-07）：两条都做了，挂点放在 app 层而不是 `ProvidersImpl`。新增 `RootSession`（app 根包）：`check()` 在调用线程判断 `isRoot`，第一次为真时请求绑定，并安排连接后的一次性任务；`checkInBackground()` 在新线程里调它。结果不缓存，任务返回 true 才算完成，等不到连接、任务返回 false 或抛错时下一次 `check()` 重试，并发的检查只排一次任务。`SnapshotApp.onCreate` 仍按 MMKV → `AppShell.initMainShell` → `ProvidersImpl` 的顺序，随后读出遗留挂起记录、构造 `RootSession`（`isRoot` 仍是 `Shell.getShell().isRoot`，用的是前面设置的 shell；`bindRootService()` 经主线程 `Handler` 投递）并 `checkInBackground()`，不再在主线程等 su。一次性任务是解冻：只处理启动时读到的记录（之后再读会混进本进程正在快照的包），先 `tryBeginGlobalBatch()` 占住全局批处理锁、做完释放，锁被占就留到下次。`MainActivity.checkRootPermission` 改为在 IO 线程调 `rootSession.check()`，不再在主线程读 `Shell`，也不再导入 libsu，所以检查弹窗里授权后重试会补绑定、补解冻。没有放进 `ProvidersImpl`：解冻是 app 层逻辑（`AppStatusHelper`、`AppSuspendTracker`、`PackageOpGuard`），`provider` 不能反向依赖 app；`ProvidersImpl` 本轮也由 agent:module-fixer 在改连接语义（r02-5）。`AppStatusHelper.recoverOrphanedSuspensions` 加了 `entries` 参数。`BoundaryImportTest` 的 libsu 白名单去掉 `main/MainActivity.kt`。`RootSessionTest` 覆盖：无 root 不绑定、先拒后授不重启也解冻、多次检查只绑定和解冻一次、并发检查只排一次、连接失败或锁被占或抛错后重试、后台判断抛错只上报，并源码扫描 `onCreate` 的顺序和 `MainActivity` 不读 `Shell`。文档：AGENTS.md 启动顺序那句补了 `RootSession`，`docs/architecture/root-service.md` 启动流程、`security.md` 授权流程、provider 模块页的 libsu 白名单同步。需求 AS-31。行为差异：`ExternalRuntime.refresh` 不再排在 root 判断之后，冷启动时立即执行。未做：真机验收（首次拒绝 root、弹窗里授权重试后遗留挂起被解冻；冷启动 StrictMode 不报主线程 `getShell`）；服务断开后的重绑仍由 `MainActivity` 校验失败时 `bindRootService()` 和 provider 的懒重连负责，`RootSession` 只请求第一次绑定。
