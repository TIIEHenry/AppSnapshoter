# r08 复审：Root 命令与属主下沉

读了 r02-2、r01-1 的方案与落地记录，新文件 `ShellArgs.kt`、`RootArgv.kt`、`RootCommand.kt`、`BitmapUtils.kt`、`RootArgvTest.kt`，被删的 `PmShell`、`SELinuxShell`、`ShellResult` 旧版，以及 `ProcessManager`、`AppLauncher`、`PackageManagerDelegate`、`PermissionManagementHandler`、`SsaidManagementHandler`、`FileSystemHandler`、`LinkSafeFiles`、`FileSystemImpl`、`AppManagerImpl`、`SnapshotRootService`、`ISnapShotRootService.aidl`、`IFileSystem`、`DataRestorer`、`ApkInstaller`、`ArchiveRestorer` 的改动和调用方。全仓搜 `Shell.cmd`、`Shell.su`、`fastCmd`、`newJob`、`ProcessBuilder`、`Runtime.exec`、`"sh"`、`"-c"` 和 native 的 `system`/`popen`：provider 已没有把快照数据拼进 shell 的地方，`:app` 只剩 `isRoot` 检查。进入 argv 的路径都要求以 `/` 开头，包名首字符必须是字母，上下文首字符是字母或数字，会话号只能是数字，split 名由代码生成，所以不会被 `pm`、`chcon`、`ls` 当成选项。用 `javap` 看了 libsu 6.0.0 字节码：`RootService.bind` 经 `Shell.getShell().execTask` 在主 shell 里启动 `app_process`，主 shell 先是 `su --mount-master`，再 `nsenter --mount=/proc/1/ns/mnt sh`，所以 root 服务进程和旧的 app 主 shell 一样处在全局挂载命名空间和 su 的 SELinux 域，`/data/media` 与 `/data/user*` 的 chown/chcon 环境与修复前一致；命令都用 `/system/bin` 绝对路径，与 PATH 无关；`RootServiceServer$AppObserver` 发现 APK 更新会以 “Package updated” 退出，绑定也不是 daemon 模式，所以 AIDL 中间插入三个方法导致的事务号后移不会碰上旧进程。在 /tmp 用 Java 测了两项：上下文和包名正则（`s0:c512,c768`、`s0-s15:c0.c1023`、单段 `android`、大写和下划线都通过，带结尾 NUL 的被拒，而代码在校验前已经去掉 NUL）；`RootCommand` 同样的超时写法遇到不 `exec` 的包装脚本时，子进程会存活。共 2 条。

剩余风险，需真机确认：一是 root 服务进程里 `ProcessBuilder` 的退出码是否可靠。如果 su 实现让该进程继承了 `SIGCHLD` 为 `SIG_IGN`，`waitpid` 会得到 ECHILD，JDK 会把退出码当成 0，`pm uninstall` 之类的失败就会被当成成功；`callTarCli` 也依赖同一机制。可以用卸载不存在的包来验证。二是 KernelSU、APatch 下 `/system/bin/pm`、`am`、`appops` 是否都存在、是否能从 su 域执行。三是额外项目恢复到 `/storage/emulated/...` 时，FUSE 上的 `chcon` 可能报 EOPNOTSUPP，这在修复前就会失败，不是回归。四是顶层符号链接不再跟随：五类数据目标（`/data/user*/N/pkg`、`/data/media/N/Android/{data,obb,media}/pkg`）的最后一级都是真实目录，中间的 `/data/user/0` 链接仍由内核解析，所以没有影响；只有末级就是符号链接的额外项目，行为会变成只改链接本身，比旧的 `"$path/"` 跟随过去更安全。五是 `chownTree` 用递归，目录深度受 PATH_MAX 限制，最多约 2000 层，估计不会栈溢出；但 `StackOverflowError` 不是 `Exception`，万一溢出会穿过 Binder，导致 root 进程中止。

## r08-1 `RootCommand` 超时只杀 `pm`/`am`/`appops` 的 sh 包装，`cmd` 子进程继续执行，安装被报失败后仍可能在后台完成

状态：成立。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P2
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/root/RootCommand.kt:31`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/RootCommand.kt:32`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/RootCommand.kt:33`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PackageManagerDelegate.kt:196`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PackageManagerDelegate.kt:295`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:93`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:96`
- 触发条件：`pm install`、`install-write` 或 `install-commit` 超过 300 秒，`am force-stop` 或 `appops reset` 超过 30 秒，`pm clear` 或 `pm uninstall` 超过 60 秒。例如低端存储上安装数 GB 的单 APK、安装时长时间 dexopt，或者 PackageManager 卡在校验上。旧实现走 libsu job，没有命令级超时，会一直等；新实现给每条命令加了超时，这是修复引入的新失败方式。
- 影响：`/system/bin/pm`、`am`、`appops` 在 Android 9 及以上是 `#!/system/bin/sh` 包装脚本，最后一行是 `cmd package "$@"` 这类调用，不带 `exec`。`destroyForcibly()` 只给直接子进程 sh 发 SIGKILL，真正干活的 `cmd` 子进程成了孤儿，继续运行并持有输出管道。读线程因此一直阻塞，`run` 要再等满 5 秒的 `READER_JOIN_MS` 才返回 -1，读线程和 `cmd` 进程都留在 root 进程里。在 /tmp 用同样的写法和一个不 `exec` 的包装脚本实测：超时后读线程仍存活，耗时 2 秒加 5 秒，子进程 `sleep` 仍在运行。安装路径上，`installApk` 返回 false，`ApkInstaller` 抛 `InstallFailedException` 并中止恢复，但 `cmd package install -r -d` 可能稍后完成。结果是用户看到“安装失败”，应用却已被替换，而且因为带 `-d`，可能是降级。旧数据仍在，没有被恢复，降级后的 APK 读新版本的数据可能崩溃。`pm clear` 走 `safeRun`，调用方本来就拿不到结果，超时后清除仍在后台进行。
- 修复方向：超时后结束整棵进程树，而不只是 sh。可以在 root 进程里遍历 `/proc/<pid>/task/*/children`（或 `/proc/*/stat` 的 ppid）找到子进程一并 SIGKILL；也可以绕过包装脚本，直接执行 `/system/bin/cmd package ...`、`cmd activity ...`、`cmd appops ...`，这样 `destroyForcibly` 杀的就是干活的进程。安装类命令另外考虑不设超时或把超时放宽，与旧行为一致；超时返回的错误文本写明“操作可能仍在进行”。超时后若被杀的是 `install-write`，现有的 `install-abandon` 能清理会话，但单 APK 的 `pm install` 没有可以撤销的会话，需要在失败提示里说明。验收补一条 JVM 测试：用不 `exec` 的包装脚本启动长时子进程，断言超时后子进程已不存在，`run` 在超时加少量余量内返回。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | 两处都实测了。真机（Android 16，API 36，接在本机的设备）`cat /system/bin/pm` 是 `#!/system/bin/sh` 加 `cmd package "$@"`，`appops` 同形，`am` 只有 `instrument` 分支 `exec`，其余是 `cmd activity "$@"`，与作者一致；在 `/data/local/tmp` 放一个 `sleep 20 "$@"` 的同形脚本运行，`ps` 看到 sh 与 sleep 是父子两个进程（mksh 不对脚本末行做隐式 exec），`kill` 掉 sh 后 sleep 仍在。JVM 上按 `RootCommand.kt:19-37` 原样复刻（`ProcessBuilder` + 守护读线程 + `waitFor(2 s)` + `destroyForcibly()` + `reader.join(5000)`）跑一个 `sleep 30 "$@"` 的包装脚本：`waitFor` 返回 false，`join` 后读线程仍存活，总耗时 7.0 s，`ps` 看到 `sleep 30` 已被重新挂到子收割进程下继续运行。所以每次超时都会漏一个读线程和一个孤儿 `cmd`，而 `installApk`（`PackageManagerDelegate.kt:194-216`）在 `ApkInstaller.kt:93-97` 被当成安装失败。旧 `PmShell`（HEAD）走 libsu job 无超时，这是本轮新增的失败方式，判成立。补充一点作者没写的：即使直接杀的是 `cmd`，`pm install` 在 `cmd` 把会话 commit 给 system_server 之后被杀，安装仍会由 system_server 完成，所以「报失败但装上了」只能靠放宽安装超时和提示文案来缓解，杀进程树解决不了。级别 P2 维持。 |

**方案**

- 处置：本轮修。改动面小（`RootArgv` 常量、`PackageManagerDelegate` 超时、`RootArgvTest`、一条 `RootCommand` 超时测试），且是本轮引入的回归。
- 采纳「绕过包装脚本」，否决「遍历 /proc 杀进程树」：minSdk 28，Android 9 起 `pm`、`am`、`appops` 都是 `cmd` 的壳，直接 exec `/system/bin/cmd` 杀到的就是干活的 binder 客户端，它死后管道写端关闭，读线程立刻 EOF，不再等 5 s；`/proc` 遍历多一套易错代码而且仍解决不了 system_server 侧继续安装的问题。
- `RootArgv.kt`：把 `PM`、`AM`、`APPOPS` 三个常量换成 `private const val CMD = "/system/bin/cmd"`，`pm*` 系列以 `listOf(CMD, "package", ...)` 开头，`am*` 以 `listOf(CMD, "activity", ...)`，`appopsReset` 以 `listOf(CMD, "appops", ...)`；`dumpsys`、`chcon`、`ls` 不变。`RootArgvTest` 里断言 argv 前两项。
- `PackageManagerDelegate.kt`：`INSTALL_TIMEOUT_SECONDS` 从 300 放到 1800（旧行为是无限等；单 APK 数 GB 加 dexopt 在低端机上几分钟是常态）；超时分支的 `CommandResult.output` 文案改成 `Timed out after Ns, the operation may still be running: <argv[0] argv[1]>`，`installApk` / `installApks` 把它原样记进日志并返回 false。`install-write` 超时后已有的 `install-abandon` 保留。
- `RootCommand.kt`：超时分支 `destroyForcibly()` 后改为 `process.waitFor(2, SECONDS)` 再 `reader.join(READER_JOIN_MS)`，让被杀进程先退出、读线程先拿到 EOF；其余不变。
- 测试：`provider/src/test/.../root/RootCommandTest.kt` 新增一条，`RootCommand.run(listOf("/bin/sleep", "30"), timeoutSeconds = 1)`（`assumeTrue(File("/bin/sleep").canExecute())`）断言返回 `code == -1`、`output` 含 `may still be running`，整次调用在 3 s 内完成，并用 `ProcessHandle.allProcesses()` 找不到命令行为 `/bin/sleep 30` 的存活进程；这是「杀到的就是干活的进程」的 JVM 证据。
- 真机验收（写进 r02-2 落地记录的验收步骤）：root 服务里 `cmd package install -r -d --user 0 /path` 对一份 split APK 成功；`cmd activity start` 拉起应用；KernelSU / APatch 各试一台。

**落地**（agent:r08-fixer，2026-11-06）：

- `RootArgv.kt`：去掉 `PM`、`AM`、`APPOPS` 三个路径常量，改成 `CMD = "/system/bin/cmd"` 加 `listOf(CMD, "package")`、`listOf(CMD, "activity")`、`listOf(CMD, "appops")` 三个前缀，`pm*`、`am*`、`appopsReset` 的其余参数不变；`dumpsys`、`chcon`、`ls` 不变。
- 等价性核对：在两台 Android 16（API 36，MEIZU 21 与 23078RKD5C）上 `cat` 了 `/system/bin/pm`、`am`、`appops`，`pm` 与 `appops` 只有一行 `cmd package "$@"` / `cmd appops "$@"`，`am` 除 `instrument` 外是 `cmd activity "$@"`，都是原样透传，所以子命令和参数在 `cmd` 下逐字等价，退出码也是 `cmd` 的退出码。`cmd package help` 里 `install [-rtfdg] [-i PACKAGE] [--user ...]`、`install-create`、`install-write SESSION_ID SPLIT_NAME [PATH]`、`install-commit`、`install-abandon`、`uninstall [--user]`、`clear [--user] PACKAGE`、`suspend`/`unsuspend` 都在；`cmd activity help` 有 `force-stop [--user] <PACKAGE>` 和 `start-activity`（`start` 是它的别名）；`cmd appops help` 有 `reset [--user] [<PACKAGE>]`。对不存在的包：`cmd package uninstall` 与 `pm uninstall` 都是 `Failure [not installed for 0]`、退出 1；`cmd package clear` 退出 1；`cmd activity force-stop`、`cmd appops reset` 退出 0（与包装脚本一致，这两个命令本来就不对未知包报错）。另发现 `am moveTaskToFront` 在 API 36 上是 `Unknown command`、退出 255，经包装脚本和 `cmd` 都一样，属既有问题，`AppLauncher` 失败后会回退到 `am start`，本条不改。
- `RootCommand.kt`：超时分支 `destroyForcibly()` 后 `waitFor(2 s)` 再 `join` 读线程；超时文本改为 `Timed out after Ns, the operation may still be running: <argv[0] argv[1]>`（例如 `/system/bin/cmd package`）。
- `PackageManagerDelegate.kt`：`INSTALL_TIMEOUT_SECONDS` 300 → 1800。`installApk`、`installApks` 本来就把 `result.output` 原样写进错误日志，未改；`install-write` 失败后的 `install-abandon` 保留。
- 测试：`RootArgvTest` 现有 argv 断言改成 `cmd` 前缀，新增 `pm am and appops run cmd directly instead of their sh wrappers`（13 个构造器的前两项）并在 session id 用例里补 `install-abandon` 断言；新建 `RootCommandTest.timeout kills the process it started and returns promptly`：`run(["/bin/sleep","30"], 1)` 返回 `code = -1`、文本含 “may still be running”、3 s 内返回、`/proc` 里没有存活的 `/bin/sleep 30`。存活检查读 `/proc/*/cmdline` 而不是 `ProcessHandle`，因为单测按 android.jar 编译，没有这个类。`:provider:testDebugUnitTest` 66 个通过，本条用例实测 1.1 s。
- 需真机确认：KernelSU、APatch 下 root 服务进程能否执行 `/system/bin/cmd`（su 域对 `cmd` 的 binder 调用是否被拦）；`cmd package install-create/write/commit` 对 split APK 在 root 服务里成功；root 服务里 `ProcessBuilder` 的退出码是否可靠（用卸载不存在的包应得到非零，见本文件开头的剩余风险一）。
## r08-2 递归 chown 用 Java 字符串路径遍历，非 UTF-8 文件名无法往返，恢复项因此报失败且该文件留为 root 属主

状态：成立。

**观察**（作者：agent:r08-reviewer，2026-11-06）

- 级别：P3
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:398`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/LinkSafeFiles.kt:74`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/LinkSafeFiles.kt:96`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:106`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:114`
- 触发条件：恢复的数据目录里有文件名不是合法 UTF-8 的条目。比如应用用 native 代码按 GBK 写了文件名，或者快照 tar 成员名本身含有这类字节，tar 解包时会原样保留。
- 影响：`chownTree` 用 `File(path).list()` 取子项名，字节被解码成含替换字符的 `String`，再拼成路径交给 `Os.lstat` / `Os.lchown`，重新编码后的字节和磁盘上的名字对不上，结果是 ENOENT，被记成 `missing ...`。在 /tmp 用 JDK 实测，名字为 `\xb2\xe2\xca\xd4.txt` 的文件，经 `File.list()` 再 `exists()` 得到 false。ART 的解码细节未在设备上确认，属推测，但只要不是字节级往返，结果就一样。旧实现是 toybox `chown -hR`，按原始字节遍历，不受影响。修复后，这类条目由 root tar 解出后一直是 root 属主，应用读不到；整个数据项被 `DataRestorer` 判为 `RestoreFailedException`，而修复前同样的数据可以恢复成功。
- 修复方向：递归 chown 不要往返 Java 字符串。可以改回 argv 形式的 `/system/bin/chown -hR <uid>:<gid> <path>`（与 `chcon` 一致，参数校验已有），也可以在 `io-nativefs` 里加一个按字节、用 `openat`/`fchownat(AT_SYMLINK_NOFOLLOW)` 遍历的 JNI 实现。至少把 `missing` 子项和 ENOENT 与真正的 lchown 失败分开报告。`LinkSafeFilesTest` 补一条用含非 UTF-8 名字的真实目录跑 `AndroidLinkOps` 等价实现的用例，或在仪器化测试里覆盖。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:fable-verifier | 成立 | 链路核对：`FileSystemHandler.kt:235-244` → `LinkSafeFiles.chownRecursive` → `chownTree`（`LinkSafeFiles.kt:74-97`）用 `ops.list(path)`（`AndroidLinkOps.list` 是 `File(path).list()`，`:398`）取子项名再 `childPath` 拼字符串交给 `Os.lstat` / `Os.lchown`。JVM 实测（OpenJDK 21，`sun.jnu.encoding` 为 UTF-8 和 ASCII 两种）：目录里放名字为 `\xb2\xe2\xca\xd4.txt` 的文件，`File.list()` 返回 4 个 U+FFFD 加 `.txt`，拼回去 `exists()` 为 false，`ls | od` 确认磁盘名仍是原字节；ART 的 `File.list()` 同样是 `JNU_NewStringPlatform` 解码，`Os.lchown(String)` 再按 UTF-8 编码，字节不可能往返，与作者推断一致（设备上未另测）。在 `chownTree` 里这个子项走 `FsKind.MISSING` 分支记成 `missing ...`，`chownRecursive` 返回非空，`DataRestorer.kt:106-115` 把它放进 `errors` 并抛 `RestoreFailedException`，`ArchiveRestorer.restoreItems`（`:518-522`）据此中止，这份数据项的其他文件已解压、该文件属主仍是 root。HEAD 的 `SELinuxShell.chown` 是 toybox `chown -hR`，按字节遍历，所以确是本轮引入的回归。触发需要应用自己写非 UTF-8 文件名，少见，级别 P3 维持。 |

**方案**

- 处置：本轮修。是回归，改动面一个函数，列在本轮清单末尾。
- 采纳「改回 argv `chown`」，否决 JNI 新实现：`chcon` 已经是同样的 argv 路径（`FileSystemHandler.kt:279`），toybox `chown -hR` 不带尾随 `/` 时对顶层符号链接只改链接本身、`-R` 默认不跟随内部链接，语义和现有 Java 遍历一致；JNI 实现要动 `io-nativefs`，面大，收益只是多一层错误细节。
- `RootArgv.kt` 加 `fun chown(uid: Int, gid: Int, path: String, recursive: Boolean = true): List<String> = listOf(CHOWN, if (recursive) "-hR" else "-h", "$uid:$gid", ShellArgs.requireAbsolutePath(path))`，`CHOWN = "/system/bin/chown"`，`require(uid >= 0 && gid >= 0)`。`FileSystemHandler.chownRecursive` 改成先 `RootCommand.run(RootArgv.chown(uid, gid, path), 300)`，成功返回空串，非零退出返回 `chown <path> exit N: <output>`（toybox 会把每个失败条目打到 stderr，`redirectErrorStream` 已合流）；只有 `ProcessBuilder.start()` 抛 `IOException`（没有 `/system/bin/chown`）时才退回 `linkSafe.chownRecursive`。
- `LinkSafeFiles.chownRecursive` 和 `LinkSafeFilesTest` 的 chown 用例保留作兜底，函数注释写明「仅在 toybox chown 不可用时使用，非 UTF-8 文件名会被记成 missing」。
- 测试：`RootArgvTest` 加 `chown` argv 构造与负数 uid 拒绝；`FileSystemHandler` 本身无 JVM 测试，不新增。
- 文档：`docs/modules/provider/INDEX.md`、`docs/modules/api/INDEX.md`、`docs/architecture/root-service.md` 里「`chownRecursive`（逐项 `Os.lchown`）」的描述改成「argv `chown -hR`，不可用时逐项 `Os.lchown`」。
- 真机验收：恢复一份含 GBK 文件名的数据项（可用 `adb shell` 以 root 用 `printf` 在应用数据目录造一个文件后快照），恢复后 `ls -l` 属主为应用 uid。

**落地**（agent:r08-fixer，2026-11-06）：

- `RootArgv.kt` 加 `chown(uid, gid, path, recursive = true)`：`listOf("/system/bin/chown", "-hR" 或 "-h", "uid:gid", path)`，`uid`、`gid` 为负抛 `IllegalArgumentException`，路径经 `ShellArgs.requireAbsolutePath`（必须以 `/` 开头、无换行和 NUL，所以不会被当成选项）。不带 `-L`/`-H`，toybox 默认 `-P`，顶层链接只改链接本身，树内链接不进入，与 r01-1 的不跟随性质一致。
- `FileSystemHandler.chownRecursive`：先 `RootCommand.run(RootArgv.chown(...), 300)`，退出 0 返回空串，非零返回 `chown <path> exit N: <output>`；只有 `RootCommand.run` 抛 `IOException`（即 `ProcessBuilder.start()` 失败，命令不可用）才记一条警告并退回 `linkSafe.chownRecursive`。参数校验失败仍由外层 `catch` 变成 `chown <path>: <message>`。
- `LinkSafeFiles.chownRecursive` 注释补上「仅在 toybox `chown` 无法启动时使用，非 UTF-8 名字会被记成 missing」；`LinkSafeFilesTest` 的 chown 用例保留。
- 文档：`docs/architecture/root-service.md`、`docs/modules/provider/INDEX.md`、`docs/modules/api/INDEX.md` 的 `chownRecursive` 描述改成「argv `chown -hR`，不可用时逐项 `Os.lchown`」。
- 测试：`RootArgvTest` 新增 `chown argv does not follow links and puts the path last`、`chown refuses negative ids and unsafe paths`；`:provider:testDebugUnitTest` 66 个通过。真机（MEIZU 21，API 36）以 shell 用户在 `/data/local/tmp` 造了一个 GBK 名字文件和一个指向 `/system` 的链接，`/system/bin/chown -hR 2000:2000` 对目录和对顶层链接都退出 0；若跟随链接，shell 用户改 root 属主的 `/system` 会 EPERM，所以确认不跟随。这只证明非 UTF-8 名字不会 ENOENT（属主本来就是 2000），改属主的效果仍要按方案的真机验收在 root 下确认。
- 需真机确认：KernelSU、APatch 的 su 域能否执行 `/system/bin/chown`（toybox）并 lchown `/data/user*/N/pkg` 与 `/data/media/N/Android/*/pkg`。