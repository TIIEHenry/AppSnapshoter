# r03 Provider：Root 服务、处理器与应用管理

审查了本路前缀下的 32 个源码文件（`provider/src/main/aidl/` 2 个、`provider/src/main/AndroidManifest.xml`、`service/` 14 个、`root/` 3 个、`appmanager/` 6 个、`utils/` 2 个、`nota/` 4 个）和 `service/`、`root/`、`appmanager/` 下的 9 个单测。审查开始时本路前缀内实际有未提交改动：`SnapshotRootService.kt`、`RootArgv.kt` 与六个处理器有修改，另有新增的 `RootCallers.kt`、`TarArgvValidator.kt`、`TarIoPaths.kt` 及其测试，都对照 diff 看过，方向与架构审查 r02-1、r02-3 和加固计划 D5 一致。跳过的已登记问题：2026-11-06 项目审查 r02-1（含 SSAID 被 system_server 内存表覆盖的限制）、r02-2；2026-11-06 架构审查 r02-1、r02-2、r02-3、r02-5、r02-6、r02-7、r08-1、r08-2 及 r08 列出的剩余风险；2026-10-24 r02-2、r02-4；加固第二期第 3 批的 `moveTaskToFront` 条目；本轮 r01-1（`calculateTreeSize` 失败跨 Binder 变成 0）；`docs/systems/snapshot/multi-user-adaptation.md` §6.2 已接受的 `AppManagerImpl.loadIcon` 不按用户加载。本路共发现 3 条。

看过但不报：新增的调用方校验和 tar 路径限制用 `javap` 对照了 libsu 6.0.0，Root 进程的 context 由 `createPackageContextAsUser(包名, …, UserHandle.of(uid / 100000))` 建出，`getApplicationContext()` 返回的就是它，所以 `appUid` 和 `cacheDir` 在副用户下也与 app 进程一致，app 实际构造的三种 tar argv 都在白名单内。`SsaidStore` 落盘经 `AtomicFile` 新建文件，属主会从 system 变成 root，system 进程能否读回取决于 su 实现给 Root 进程的 umask，本地无法确认。`ReflectionCache` 用不加锁的静态 `HashMap`，只在 Root 进程冷启动后首次并发调用 `getPermissions` 时可能竞争。`isPackageRunning` 只按进程名匹配，只影响列表上的运行指示。`StreamParallelCopier` 的队列容量是缓冲数减 2，读线程不会覆盖尚未写出的缓冲。

## r03-1 Android 9 上 `getPermissions` 按 Android 10 才有的 `getOpsForPackage` 签名反射，每次都失败，权限和 AppOps 从不进快照

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-07）

- 级别：中
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:43`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:68`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:89`、`provider/src/main/java/nota/lang/reflect/ReflectionCache.java:68`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:455`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:476`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:133`
- 症状：在 Android 9（minSdk 28）设备上，每次制作快照时读权限都抛异常。清单把 `permissionsState` 记成 `read_failed`，不写 `permissions.json`，单应用快照提示「未能读取权限，这份快照不含权限」；之后恢复只得到「备份时未能读取权限，未恢复权限」的告警。这台设备上的运行时权限和 AppOps 模式一次也没有被备份或恢复过，`AppInfo.getPermissions` 在该系统上也总是抛异常。
- 原因：`getPermissions` 经 `ReflectionCache.getMethod` 查找 `AppOpsManager.getOpsForPackage(int, String, String[])`（`PermissionManagementHandler.kt:43-49`），没有按系统版本分支。Android 9 的 `AppOpsManager` 只有 `getOpsForPackage(int, String, int[])`，`String...` 重载从 Android 10 才加入；我用本机 Robolectric 的 Android 9、10 framework jar 经 `javap` 核对过，9 只有 `int[]` 版，10 两个都有。于是 `ReflectionCache.java:68` 的 `objClass.getMethod` 抛 `NoSuchMethodException`，`PermissionManagementHandler.kt:68` 把它改抛为 `IllegalStateException("Failed to get ops")`，`:89` 再包成「Failed to get permissions」整体抛出，丢的是整张权限表，而不只是 AppOps 模式。`ArchiveMaker.kt:455-459` 与 `:476-480` 按 AS-03.1 把失败记进清单，这条需求只保证失败不被当成「没有」，挡不住 Android 9 上永远读不到。
- 方向：按 SDK 选签名，API 28 反射 `getOpsForPackage(int, String, int[])`（传 null 取全部），API 29 起用 `String...` 版本，并为选方法的逻辑补单测。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | `provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:43-49` 不分版本按 `(Int, String, Array<String>)` 查 `getOpsForPackage`，`provider/src/main/java/nota/lang/reflect/ReflectionCache.java:68` 直接 `objClass.getMethod`，找不到即抛 `NoSuchMethodException`；`PermissionManagementHandler.kt:68-69` 把它改抛成 `IllegalStateException`，这一步在逐条权限的 `runCatching`（`:72`）之外，由 `:89-90` 包成「Failed to get permissions」整体抛出。用 `javap` 对照本机 Robolectric android-all：9 只有 `getOpsForPackage(int, String, int[])`，10 至 16 两个重载都有；后面用到的 `PackageOps.getOps`、`OpEntry.getOp`、`OpEntry.getMode` 在 9 和 16 都存在，Android 9 上只卡在这一处。调用链：`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:108-110` 不经 `safeCall`，异常原样到 `app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:455-459`，`readPermissionsForSnapshot`（`:644-650`）返回 null，`:476-480` 记 `read_failed`，`:485-487` 不写 `permissions.json`，`:655` 产生 `PERMISSIONS_READ_FAILED` 提示；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:132-135` 恢复时只告警。`provider/build.gradle.kts:13`、`app/build.gradle.kts:16` 是 `minSdk = 28`，`README.md:46` 写明最低支持 Android 9。症状里的 `AppInfo.getPermissions`（`app/src/main/java/tiiehenry/android/app/snapshot/app/AppInfo.kt:114`）全仓没有调用方，这一句不带来额外影响。已登记记录和本次其他各路都没有这一条。工作区对该文件的未提交改动只把类改成 `internal`，不涉及这段逻辑。未上 Android 9 真机。级别维持中。 |

**方案**

- 问题类：反射按 Android 10 起才有的重载签名写死，支持范围内的旧系统必然找不到方法，读不到 AppOps 又拖垮整张权限表。
- 不变量：API 28 至 36 上 `getPermissions` 都能读到该包的 AppOps 模式并返回完整权限表；AppOps 真读不到时仍抛 `IllegalStateException`，快照仍按 AS-03.1 记 `read_failed`，不把失败当成「没有」。
- 改动：`PermissionManagementHandler.getPermissions` 里查找 `getOpsForPackage` 的部分抽成可单测的内部函数（输入 `Class<*>`，返回 `Method`）：先查 `(int, String, String[])`，抛 `NoSuchMethodException` 时退到 `(int, String, int[])`，两者都以 null 作第三个参数取全部 op；也可以按 `Build.VERSION.SDK_INT < Build.VERSION_CODES.Q` 直接选 `int[]`。本机 Robolectric 9 至 16 的 framework jar 里 `int[]` 重载一直存在，两种写法都覆盖 28 至 36。查到的方法仍经 `ReflectionCache` 缓存。
- 不改：AppOps 读取失败让整个 `getPermissions` 抛异常的约定不改，不在本条把它降级成 `APP_OP_MODE_UNREAD`，那会改变 AS-03 的语义；`AppManagerImpl.getPermissions`、`ArchiveMaker.readPermissionsForSnapshot`、`RestorePreflight` 的 `read_failed` 处理和提示文案不改；`setOpsMode`、`resetAppOps` 等恢复路径不改。
- 验证：在 `provider/src/test/java/tiiehenry/android/snapshot/provider/service/handler/` 为查找函数新增单测，用 JVM 上的假类断言：只有 `int[]` 重载的类能选到方法，以 null 调用后返回假类给的列表；两种重载都有的类选到设计选定的那一个；两种都没有时抛异常，不返回 null。已有 `PermissionApplyTest` 保持通过。真机：Android 9（API 28）设备上，对一个已授予某项运行时权限、并用 `cmd appops set <包名> <op> ignore` 改过模式的应用制作单应用快照，不出现「未能读取权限」提示，`meta-info.json` 的 `permissionsState` 为 `saved`，`permissions.json` 含该权限和对应 mode；同机恢复后 `cmd appops get <包名>` 与 `dumpsys package <包名>` 里的授权和备份一致。Android 10 以上设备按同样步骤回归一次。若 API 28 上压缩先因 r04-1 所述问题失败，先修它，或单独调用 Root 服务的 `getPermissions` 验证读取。

**落地**（agent:provider-cmd-fixer，2026-11-12）：`getOpsForPackageMethod`（`provider/.../handler/GetOpsForPackage.kt`）经 `ReflectionCache.getMethod` 先查 `(int, String, String[])`，`NoSuchMethodException` 再查 `(int, String, int[])`；`PermissionManagementHandler.getPermissions` 仍把第三参传 null。测试 `GetOpsForPackageMethodTest`：`int array overload is selected and invoked with null`、`string array overload is preferred when both exist`、`missing overloads throw instead of returning null`。未跑测试。需求建议 AS-48（API 28 至 36 都能读到该包 AppOps；真读不到仍抛 `IllegalStateException`，快照仍按 AS-03.1 记 `read_failed`）。未做：未改 `docs/requirements/snapshot-safety.md`；未上 Android 9 / 10 真机；`setOpsMode` 与恢复路径未动。

## r03-2 `launchApp` 只看 `am start` 的退出码，解析不到启动 Activity 时也报成功，`AppManagerImpl` 因此跳过能启动的显式组件兜底

状态：收窄。

**观察**（作者：agent:r03-reviewer，2026-11-07）

- 级别：中
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/root/RootArgv.kt:66`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/AppLauncher.kt:12`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/AppLauncher.kt:23`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:273`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:281`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:409`
- 症状：在存档列表里启动一个应用，如果它的启动 Activity 只声明了 `MAIN` 和 `LAUNCHER`、没有 `DEFAULT` 类别（Android Studio 模板生成的就是这种写法），什么也不会打开，也不弹「无法启动应用」，Root 侧没有任何日志。应用正在运行时同样如此。
- 原因：`RootArgv.amStartLauncher` 的最后一个参数只给包名（`RootArgv.kt:66-72`），AOSP `Intent.parseCommandArgs` 对这种参数只 `setPackage`，得到的是隐式 Intent。AMS 解析 Activity 时总会加 `MATCH_DEFAULT_ONLY`（Android 9 `ActivityStackSupervisor.resolveIntent`、Android 14 `ActivityTaskSupervisor.resolveIntent`），`IntentResolver.buildResolveList` 在这个标志下只收带 `CATEGORY_DEFAULT` 的过滤器，结果是 `START_INTENT_NOT_RESOLVED`。`ActivityManagerShellCommand.runStartActivity` 对这类结果只打印 `Error: Activity not started, unable to resolve Intent` 后 `break`，函数末尾仍 `return 0`，android-9.0.0_r61 与 android14-release 的源码相同。`AppLauncher` 只看退出码（`AppLauncher.kt:12`、`:23`），输出被丢弃，失败日志的分支也走不到。`AppManagerImpl.launchApp` 拿到 true 就在 `:273` 返回，不再走 `:281-290` 用 `LauncherApps` 取显式组件启动的兜底，而主用户的应用走那条路能正常启动；`GroupItemAdapter.kt:409-411` 只在返回 false 时提示。和旧编号的关系：旧实现提前关闭 shell（架构审查 r02-1 的核对），运行中的应用在 `moveTaskToFront` 失败后会落到 app 侧兜底；r02-2 落地修好了 shell，本轮未提交改动又按加固第二期第 3 批去掉了 `moveTaskToFront`，现在运行中和未运行的应用都走这条误报路径。
- 方向：Root 侧先按用户解析出启动器组件（`queryIntentActivitiesAsUser`，不带 `MATCH_DEFAULT_ONLY`）再用 `-n` 显式启动，至少要把输出里的 `Error:` 行判为失败返回 false。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 收窄 | API 28 至 34 上按描述成立：`provider/src/main/java/tiiehenry/android/snapshot/provider/root/RootArgv.kt:66-72` 末参只给包名；`Intent.parseCommandArgs` 对不含 `:` 和 `/` 的参数只 `setPackage`（SDK `sources/android-33` 源码，Android 9 字节码同样）；解析时一律加 `MATCH_DEFAULT_ONLY`（Android 9 `ActivityStackSupervisor.resolveIntent` 与 16 `ActivityTaskSupervisor.resolveIntent` 的字节码都或上常量 65536，SDK 30、33 源码相同）；`IntentResolver.buildResolveList` 在该标志下跳过不含 `CATEGORY_DEFAULT` 的过滤器（9 字节码，30、33 源码）；`runStartActivity` 对 `START_INTENT_NOT_RESOLVED` 打印 `Error: Activity not started, unable to resolve …` 后落到末尾 `return 0`（Android 9、14 字节码，30、33 源码）。`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/AppLauncher.kt:12-23` 只看退出码（`RootCommand.kt:8` 的 `isSuccess` 即 `code == 0`），`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:273` 拿到 true 即返回，跳过 `:279-291` 的 `LauncherApps` 显式组件兜底，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:409-411` 只在 false 时提示。不成立的部分：Android 15、16（API 35、36）不是这个行为。本机 Robolectric android-all 15（两个构建）和 16 的 `runStartActivity` 在 `unable to resolve` 及其余所有 `Error:` 分支打印后直接 `return 1`，`AppLauncher` 记日志并返回 false，`AppManagerImpl` 走 `LauncherApps` 兜底，主用户的应用能打开；作者只核对到 android14-release。`moveTaskToFront` 的删除已随 `ec486b5` 提交，磁盘上运行中和未运行的应用都只走 `am start`，这部分与描述一致。`dev/plans/2026-11-arch-hardening.md:52` 只记了删掉 `moveTaskToFront`，没有登记这一误报，本次其他各路也没有。未上真机。级别维持中：Android 9 至 14 仍占支持范围的大半，模板写法的应用点击启动既不打开也不提示。 |

**方案**

- 问题类：Root 侧用只带包名的隐式启动器 Intent 调 `am start`，又只看退出码；Android 9 至 14 上解析不到 Activity 时命令仍退出 0，`launchApp` 误报成功并跳过兜底。
- 不变量：`ISnapShotRootService.launchApp` 只在系统接受了启动请求时返回 true，即退出码 0 且输出里没有以 `Error` 开头的行（`Warning:` 行，如送达栈顶、任务带到前台，仍算成功）；启动 Activity 没有声明 `CATEGORY_DEFAULT` 的应用在 API 28 至 36 上都能从 Root 侧启动；Root 侧失败时一定返回 false，让 `AppManagerImpl` 兜底或界面提示「无法启动应用」。
- 改动：`hiddenapi` 的 `PackageManagerHidden` 加 `queryIntentActivitiesAsUser(Intent, int, int)` 存根（API 28 与 36 签名相同）；`AppLauncher.launchApp`（需要时经 `AppManagementHandler` 注入 `PackageManagerHidden`）先用 `ACTION_MAIN` 加 `CATEGORY_LAUNCHER` 加 `setPackage(包名)` 按 userId 查询，flags 不带 `MATCH_DEFAULT_ONLY`，取第一个组件，查不到直接返回 false；`RootArgv.amStartLauncher` 改为接收组件，argv 末尾用 `-n <包名>/<类名>`，包名仍经 `PackageNames.require`，类名按 Java 类名规则校验（允许 `$`）；输出判定写成 `RootArgv` 里的纯函数，与 `parseInstallSessionId`、`parseLsContext` 同类，`AppLauncher` 在退出码之外用它判失败并把输出写进日志。同步改 `docs/architecture/root-service.md` 里「`launchApp` 只执行 `cmd activity start` 加启动器 Intent」的描述。
- 不改：`AppManagerImpl.launchApp` 的 `LauncherApps`、`getLaunchIntentForPackage` 兜底和 Flyme 用户兼容不动；AIDL 签名不变；不恢复 `dumpsys` 找任务和 `moveTaskToFront`；`RootCommand` 的退出码与超时约定不变。
- 验证：改 `RootArgvTest` 的 `package commands keep the package name as the last single argument`，断言 `amStartLauncher` 末尾是 `-n` 加组件；`package commands refuse hostile package names` 补恶意类名用例；新增输出判定用例：`Error: Activity not started, unable to resolve Intent { … }` 判失败，`Error type 3` 后接 `Error: Activity class … does not exist.` 判失败，`Warning: Activity not started, its current task has been brought to the front` 判成功，只有 `Starting: Intent { … }` 判成功。真机：Android 9 至 14 一台、Android 16 一台，装一个启动 Activity 只有 `MAIN` 和 `LAUNCHER` 的应用（Android Studio 模板即可），在未运行、已在后台运行两种状态下，分别从主用户和工作资料或应用分身的存档列表点击启动，都应打开；对没有启动入口的应用点击，应弹「无法启动应用」，Root 侧 logcat 有对应失败日志。

**落地**（agent:provider-cmd-fixer，2026-11-12）：`PackageManagerHidden` 增加 `queryIntentActivitiesAsUser(Intent, int, int)`。`AppLauncher` 用 `ACTION_MAIN` + `CATEGORY_LAUNCHER` + `setPackage`、flags `0` 取第一个组件，没有则记日志并返回 false；`RootArgv.amStartLauncher` 改为 `-n 包名/类名`，类名经 `JavaClassNames`（允许 `$`）。输出判定是 `RootArgv.amStartAccepted`：有以 `Error` 开头的行则失败，失败日志带上命令输出。`docs/architecture/root-service.md` 只改了 `launchApp` 那一句。测试：`RootArgvTest` 的 `package commands keep the package name as the last single argument`（末尾 `-n` 与带 `$` 的类名）、`package commands refuse hostile package names`（恶意类名）、`am start output with an Error line is rejected`、`am start Warning and Starting lines are accepted`。未跑测试。需求建议 AS-49（退出码 0 且输出无 `Error` 行才返回 true；没有 `CATEGORY_DEFAULT` 的启动 Activity 也能从 Root 侧启动；失败返回 false 以便兜底或提示）。未做：未改需求文档；未上 Android 9 至 14 与 Android 16 真机；`AppManagerImpl` 兜底、AIDL、`moveTaskToFront` 未动；`docs/modules/provider/INDEX.md`、`docs/modules/hiddenapi/INDEX.md` 与 `docs/systems/snapshot/multi-user-adaptation.md` 里仍是旧描述（不在允许路径）。

## r03-3 `suspendPackage` 只看 `cmd package suspend` 的退出码，系统拒绝挂起的包也报成功，快照前不再提示「无法挂起」

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-07）

- 级别：低
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/ProcessManager.kt:25`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/ProcessManager.kt:43`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/RootArgv.kt:57`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:115`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:153`
- 症状：给当前默认桌面、默认拨号应用、启用了设备管理器的应用（以及系统安装器、卸载器、校验器）制作快照时，系统拒绝挂起，`suspendPackage` 却返回 true。`SnapshotCreator` 不弹「无法挂起 %1$s，备份期间应用可能仍在运行」，`AppSuspendTracker` 把它记成已挂起，快照在应用照常运行、继续写数据的情况下进行，用户不知道这次没有冻结。
- 原因：`ProcessManager.suspendPackage` 经 `runPackageCommand` 只看 `cmd package suspend --user N <包名>` 的退出码（`ProcessManager.kt:25-28`、`:42-43`）。AOSP `PackageManagerShellCommand.runSuspend` 调用 `setPackagesSuspendedAsUser` 后不看它返回的未处理包列表，只打印 `Package <包名> new suspended state: false` 并 `return 0`，android-9.0.0_r61 与 android14-release 相同；Android 9 的 `PackageManagerService.canSuspendPackageForUserLocked` 对设备管理器、当前桌面、安装器、卸载器、校验器、默认拨号、静态共享库和 `android` 一律拒绝。`AppStatusHelper.preparePackageForSnapshot` 把这个 true 当成挂起成功并记账（`AppStatusHelper.kt:115-118`），`SnapshotCreator.kt:153` 的提示分支走不到。
- 方向：挂起后按用户查询 `isPackageSuspendedForUser`，或解析输出里的 `new suspended state: true` 确认生效，未生效就返回 false。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | `provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/ProcessManager.kt:25-28` 经 `runPackageCommand` 执行 `provider/src/main/java/tiiehenry/android/snapshot/provider/root/RootArgv.kt:57-58` 的 `cmd package suspend --user N <包名>`，`ProcessManager.kt:42-43` 只看 `isSuccess`（`RootCommand.kt:8` 即 `code == 0`），输出只在失败分支写进日志。AOSP 侧逐版核对：`PackageManagerShellCommand.runSuspend` 调 `setPackagesSuspendedAsUser` 后把返回的未处理包数组直接 `pop` 丢弃，打印 `Package <包名> new suspended state: <isPackageSuspendedForUser 的结果>` 并返回 0，只在 `RemoteException`、`IllegalArgumentException` 时返回 1（Android 9、14、15、16 的 Robolectric 字节码，SDK `sources/android-30`、`android-33` 源码）。Android 9 `PackageManagerService.setPackagesSuspendedAsUser` 对 `canSuspendPackageForUserLocked` 返回 false 的包只加进返回列表、不抛异常；该函数拒绝设备管理器、当前桌面、必需的安装器、卸载器、校验器、默认拨号、受保护包、静态共享库和 `android`（9 字节码里的日志串）。app 侧 `app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:115-118` 拿到 true 就 `markSuspended`，`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:153-160` 的「无法挂起」提示走不到；`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:184` 本来就忽略返回值。快照后的 `unsuspend` 对没挂起的包同样退出 0，记录随之清掉，不会留下残余挂起记录。已登记记录里没有这一条，本次 r11-1 是 `AppSuspendTracker` 并发丢记录，是另一个缺陷。未上真机。级别维持低。 |

**方案**

- 问题类：Root 侧挂起只看 `cmd package suspend` 的退出码，而系统拒绝挂起时该命令也退出 0。
- 不变量：`suspendPackage` 返回 true 当且仅当命令结束后该包在目标用户下确实处于挂起状态；返回 false 时 `SnapshotCreator` 弹「无法挂起」，`AppSuspendTracker` 不记账。
- 改动：`ProcessManager.suspendPackage` 不再直接复用只看退出码的 `runPackageCommand`（或给它加一个输出校验参数），退出 0 之后再确认状态，二选一：解析输出里目标包的 `Package <包名> new suspended state: true` 行（9 至 16 都打印这一行，值来自系统的 `isPackageSuspendedForUser`），解析写成 `RootArgv` 里的纯函数；或在 Root 进程调 `PackageManager.isPackageSuspendedForUser(包名, userId)`（9 与 16 签名相同，需在 `PackageManagerHidden` 加存根）。确认失败时返回 false，日志带上命令输出。
- 不改：`unsuspendPackage` 仍只看退出码，Android 10 起别的挂起方（例如数字健康）可能让状态保持 true，不能据此判失败；`AppStatusHelper`、`SnapshotCreator`、`AppSuspendTracker` 的逻辑和「无法挂起」文案不改；AIDL 签名不改；快照前仍只挂起、不强停。
- 验证：`RootArgvTest` 新增解析用例：目标包 `new suspended state: true` 判成功，`false` 判失败，输出缺这一行或只有别的包的行判失败，包名是另一包名前缀时不误配。真机：把一个第三方桌面设为默认桌面后对它制作单应用快照，应弹「无法挂起 <包名>，备份期间应用可能仍在运行」，MMKV 的 `pending_unsuspend_packages` 不含它；对普通应用制作快照，快照期间 `dumpsys package <包名>` 里该用户 `suspended=true`，结束后回到 `false`。

**落地**（agent:provider-cmd-fixer，2026-11-12）：`ProcessManager.suspendPackage` 在退出码 0 之后用 `RootArgv.suspendConfirmed` 确认输出里有该包的 `Package <包名> new suspended state: true`，否则返回 false，失败日志含命令输出。`unsuspendPackage` 仍只看退出码。测试 `RootArgvTest` 的 `suspend output confirms only the target package`（true 成功、false 失败、缺行或别的包失败、包名互为前缀不误配）。未跑测试。需求建议 AS-50（返回 true 当且仅当命令结束后该包在目标用户下处于挂起状态）。未做：未改需求文档；未上真机；`AppStatusHelper`、`SnapshotCreator`、文案和 AIDL 未动。
