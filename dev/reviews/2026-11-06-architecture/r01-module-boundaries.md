# r01 模块边界

读了 9 个模块的 `build.gradle.kts` 与 `settings.gradle.kts`、`api` / `provider` / `instance-sdk` / `systemapi` 的全部源文件清单，以及 `:app` 里所有引用 `tiiehenry.android.snapshot.provider`、`com.topjohnwu.superuser`、隐藏 API 桩的文件。盘点用 `rg` 完成：`:app` 对 `tiiehenry.android.snapshot.provider` 的引用共 4 行、3 个文件，其中越界 2 行（`provider.root`、`provider.utils`），全限定名内联引用 0 处；`:app` 业务代码里 `Shell.cmd(` 为 0 处，但经 `SELinuxShell` 在 app 进程执行的 root 命令有 5 处；`provider` 的 Kotlin 顶层声明 public 31 个、internal 26 个、private 4 个，Root 进程侧的类全部是 public；`:app` 有 16 个 Java 文件，`provider` 有 4 个；`api` 的 `IServiceClient.java` 现为 753 行。共 7 条。

## r01-1 恢复流程仍从 `:app` 经 `provider.root.SELinuxShell` 在 app 进程执行 root shell

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P1（正确性/契约）
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:13`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:51`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:108`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:113`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:140`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:211`、`app/src/main/java/tiiehenry/android/app/snapshot/app/AppInfo.kt:12`、`app/src/main/java/tiiehenry/android/app/snapshot/app/AppInfo.kt:59`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/SELinuxShell.kt:28`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppShell.kt:23`
- 现象：`DataRestorer` 直接 import `provider.root.SELinuxShell`，在 `restoreData` 和 `restoreExtraItem` 两个函数里共 5 次调用 `getContext` / `chown -hR` / `chcon -hR`。`SELinuxShell.execute` 走 `Shell.cmd(...)`，也就是 app 进程里由 `AppShell.initMainShell` 配置的 libsu 主 shell，而不是 Root 服务。2026-08 审查只列了 `restoreData` 的 3 处，`restoreExtraItem` 的 2 处同样存在，后者作用在用户配置的额外项目路径上。属主和 SELinux 上下文还原是恢复正确性的一环，却落在 AGENTS.md 规定“不直接做 Root 操作，只通过 `Providers`”的界面层里。另外 `AppInfo.kt:12` 仍 import `provider.utils.drawableToBitmap`。还有一处隐式耦合：`SELinuxShell` 放在 `:provider`，但它依赖的主 shell 配置（`su`、`FLAG_MOUNT_MASTER`、`nsenter` 进入全局挂载命名空间）写在 `:app` 的 `AppShell` 里，换一个进程调用它就拿不到同样的环境。
- 复发机制：`app` 以 `implementation(project(":provider"))` 依赖整个 `provider`，Root 侧的 `SELinuxShell`、`PmShell` 都是 public；`IFileSystem` 只有非递归的 `setUid` / `setGid`，没有递归 chown 和 getcon / chcon。只要 AIDL 缺某个 root 操作，调用方就会走 provider 里现成的 shell 封装。
- 关联：对应 2026-08 发现 3；加固计划 D4（属主/SELinux 操作下沉 root 服务）和不变量 I4。计划里这两项的任务都未勾选。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | 行号全部属实：`DataRestorer.kt:13` 导入 `SELinuxShell` 并在 `:51`、`:108`、`:113`、`:140`、`:211` 调用，`SELinuxShell.kt:28` 的 `Shell.cmd` 用的是 `AppShell.kt:11-12`、`:23-27` 配置的 `su` 主 shell，`AppInfo.kt:12` 仍越界导入。吸收 r02-4（同一现象）的事实：外部切换实例经 `InstanceConfirmActivity.kt:67`、`InstanceStore.kt:104` 进入 `DataRestorer`；`DataRestorer.kt:120`、`:218` 把 shell 输出带进 `RestoreFailedException`，root 侧 `FileSystemHandler.kt:217`、`:226` 却只回布尔值；额外项目路径来自快照元数据（`RestorePreflight.kt:46-50`）。主体修法在 [加固计划 D4](../../plans/2026-08-arch-hardening.md) 和 Phase C，但 root 侧 fallback 的 shell 环境、失败原因保留、额外项目与外部切换的验收计划都没写，所以判成立；文档侧见 r06-1，注入见 r02-2。 |

**方案**

- 已在计划：按 D4 给 `ISnapShotRootService` 加 `getFileSecurityContext`、`setFileSecurityContext`、`chownRecursive`，经 `IFileSystem` 转发；`DataRestorer` 改走 `IFileSystem`，删掉 `DataRestorer.kt:13` 的导入；`AppInfo.kt:12`、`:59` 改用 app 自己的小函数。`AppInfo` 这一步不依赖 AIDL 改动，可以先单独交付。
- 新增：root 侧不能把 `SELinuxShell` 原样搬过去当 fallback。它的 `Shell.cmd` 在 root 进程里拿不到 `AppShell` 的 builder（`nsenter`、`FLAG_MOUNT_MASTER`），而且命令是字符串拼接。fallback 要用显式 argv（`ProcessBuilder` 或 `Os` API），不经过 `sh -c`，这样也就消除了 r02-2 说的命令替换。
- 新增：保留失败原因。D4 的方法如果只返回 `boolean`，`DataRestorer.kt:120`、`:218` 现在带给用户的 shell 输出就丢了。要么让接口返回错误文本，要么在 root 侧记录原因、app 侧给固定提示，做法和 r03-4 的错误分层保持一致。
- 新增验收：Phase C 的手测目前只写了应用数据目录。还要补两条路径的 `ls -Z` 和属主核对：额外项目恢复（这条路径只做 `chcon`）、外部调用方发起的切换实例。另外，`BoundaryImportTest` 落地后要能拦住 `DataRestorer` 这类导入（见 r01-2）。

**落地**（agent:main，2026-11-06）：root 侧新增 `chownRecursive`（逐项 `Os.lchown`，不进入符号链接，最多报 5 处失败）、`getFileSecurityContext`（`Os.getxattr`，符号链接用 argv `ls -Zd`）、`setFileSecurityContext`（argv `chcon -h[R]`，上下文先校验），经 `ISnapShotRootService.aidl`、`IFileSystem`、`FileSystemImpl` 暴露，返回错误文本（空为成功）而非计划 D4 的布尔值，以保留失败原因。`DataRestorer` 改用这些方法并把原因带进 `RestoreFailedException`；外部切换实例经同一路径。`:app` 对 `provider.root`、`provider.utils` 的 import 清零（`drawableToBitmap` 移到 `app/.../utils/BitmapUtils.kt`）。行为差异：顶层路径是符号链接时不再跟随。app 进程主 shell 本身（I4 残留面）和 r01-2 的机械检查未做。

## r01-2 provider 的 Root 进程专用类型对 `:app` 全部可见，I4 没有任何机械检查

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P2（结构性债）
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/root/SELinuxShell.kt:8`、`provider/src/main/java/tiiehenry/android/snapshot/provider/root/PmShell.kt:7`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:28`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/AppManagementHandler.kt:20`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/root/fsm/FileSystemManagerRootService.kt:8`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapshotRootService.kt:32`、`provider/src/main/java/tiiehenry/android/snapshot/provider/utils/BitmapUtils.kt:13`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/util/LogHelper.kt:8`、`api/src/main/java/tiiehenry/android/snapshot/provider/Providers.java:1`、`app/build.gradle.kts:81`
- 现象：`provider` 的 Kotlin 顶层声明里 public 31 个、internal 26 个。26 个 internal 全部是 2026-10 修复新增的 `filesystem/` 小工具和 `PermissionApply.kt`，加固计划 D6 点名要 internal 化的类一个都没动：`SELinuxShell`、`PmShell`、`service/handler/` 下 7 个 handler 类、`FileSystemManagerRootService`、`SnapshotRootService` 仍是 public。`app/src/test` 里没有 `BoundaryImportTest`，仓库里也没有 Detekt 或 lint 规则检查 `:app` 的 import。所以 I4 现在只是文字约定，r01-1 的越界 import 能直接编译通过。I4 的禁用前缀表本身也有缺口：`api` 把 `Providers`、`IProvider`、`FileSystemProvider` 放在 `tiiehenry.android.snapshot.provider` 包里，和 `provider` 模块的根包重名，所以不能简单禁掉整个前缀，只能逐个列子包。列表漏掉了 `provider.appmanager.*`（其中除合法入口 `ProvidersImpl` 外还有 `AppManagerImpl` 和 `util/` 下 4 个 helper 对象），也没有覆盖 `provider` 里 `nota.io.*`、`nota.lang.reflect.*` 两个不在该命名空间下的包。
- 复发机制：`app → provider` 是 `implementation` 依赖，`provider` 的可见性默认 public，边界只能靠调用方自觉。合法入口（`ProvidersImpl`）和内部实现（`AppManagerImpl`、`util/*`）在同一个包里，按包名列禁用表必然会漏。
- 关联：对应 2026-08 发现 3 的“复发机制”；加固计划 D6、I4。包名重叠和禁用表遗漏 `appmanager`、`nota.*` 是新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | `SELinuxShell.kt:8`、`PmShell.kt:7`、`FileSystemHandler.kt:28` 等 7 个 handler 类、`FileSystemManagerRootService.kt:8` 都是 public；行首 `internal` 全部落在 `filesystem/` 和 `PermissionApply.kt`（我按行数统计为 28 处，口径差异不影响结论）；仓库里没有 `BoundaryImportTest`，也没有 Detekt 或 lint 配置。I4 的禁用表（`dev/plans/2026-08-arch-hardening.md:31`）确实没有 `provider.appmanager.*` 和 `nota.*`，而 `AppManagerImpl.kt:28` 与 `appmanager/util/` 下 4 个对象都是 public。小误差：D6（计划第 101 行）的点名列表里没有 `SnapshotRootService`，不过它是 public 这一点属实。 |

**方案**

- 已在计划：按 [加固计划 D6](../../plans/2026-08-arch-hardening.md) 给 root 侧专属类加 `internal`，并新增 `BoundaryImportTest`。测试可以先于 D4 单独交付：把当前两处越界（`DataRestorer.kt:13`、`AppInfo.kt:12`）列成显式例外，r01-1 修完后删掉例外。
- 新增：把 I4 的禁用前缀表改成允许列表。`:app` 里凡是出现 `tiiehenry.android.snapshot.provider.` 前缀的引用，只放行 `appmanager.ProvidersImpl`，以及测试从 `api/src/main/java` 读出来的 `api` 自有类名；其余一律拒绝，`nota.` 前缀也拒绝。这样包名重叠不需要手工维护子包清单。
- 新增：`internal` 化的范围补上 `AppManagerImpl` 和 `appmanager/util/*`。`ProvidersImpl` 只在私有属性里持有 `AppManagerImpl`，改成 `internal` 不影响它的公开签名。
- 验收：`./gradlew test` 跑 `BoundaryImportTest`；在 `:app` 里临时加一行 import `AppManagerImpl` 或 `nota.io.StreamParallelCopier`，测试必须失败。

**落地**（agent:boundary-fixer，2026-11-07）：`:provider` 的 28 个类型与 2 个顶层函数改为 `internal`：7 个 handler 类、`root/` 下 6 个（`RootArgv`、`RootCommand`、`CommandResult`、`ShellArgs`、`PackageNames`、`SecurityContexts`）、`AppManagerImpl` 与 `appmanager/util/` 4 个对象、`FileSystemImpl`、`FileSystemProviderImpl`、`FileCompressor`、`IAlgorithmCompressor`、`MD5Utils`、4 个压缩器、`nota.io.FlowableStreamParallelCopier`、`drawableToBitmap`、`normalizeTarStdErr`；Java 的 `nota.lang.reflect.ClassInfo` 改为包私有。仍为 public 的是 `ProvidersImpl`、`ExtraItemTargets`（AS-06 新增的纯路径校验，app 预检与 root 解包入口共用）、两个 `RootService` 子类、`StatFsResult`，以及 Java 的 `SnapShotRootServiceClient`、`StreamParallelCopier`、`ReflectionCache`，逐个理由见 [provider 模块 · 对 app 的公开面](../../../docs/modules/provider/INDEX.md#对-app-的公开面)。`app/src/test/.../BoundaryImportTest.kt` 按允许列表扫描 `app/src/main` 全文：provider 命名空间只放行这两个类和运行时从 `api/src/main` 读出的类；provider 里命名空间外的包（运行时读出，现为 `nota.io`、`nota.lang.reflect`）全部拒绝；libsu 只允许 `AppShell`、`SnapshotApp`、`MainActivity` import `Shell`，后两处只读 `Shell.getShell().isRoot`，`Shell.cmd(` 等调用、`ProcessBuilder(`、`Runtime.getRuntime().exec` 拒绝。验收里“临时加 import”由测试内的合成源码用例代替（`checker rejects provider internals, foreign provider packages and shell commands`），不改 `:app` 源码；现在 import `AppManagerImpl` 已是编译错误。首次运行即拦下 `ExtraItemTargets` 的三处引用，评估后列入允许列表。未做：r01-3 的 `IServiceClient` 迁移、r01-7 的 `app → hiddenapi` 收口与依赖图检查。

## r01-3 `api` 里的 `IServiceClient` 绑定实现继续膨胀，文档改口把它说成基类

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P2（结构性债）
- 代码：`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:28`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:30`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:43`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient_FIX.md`、`api/src/main/java/tiiehenry/android/snapshot/provider/AppManagerProvider.java:7`、`api/src/main/java/tiiehenry/android/snapshot/provider/FileSystemProvider.java:7`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapShotRootServiceClient.java:17`、`api/README.md:5`、`docs/modules/api/INDEX.md:62`
- 现象：AGENTS.md 规定 `api` 只放 AIDL 需要的接口和数据类、不写实现。`IServiceClient.java` 在 2026-08 审查时约 454 行，2026-10-25 的修复（`f4038c1`）在原地把它改到 753 行，里面有 public static 可变的 `ThreadPoolExecutor executor` 和 `BIND_TIMEOUT`、`CompletableFuture` 等待、DeathRecipient 和重绑逻辑。它唯一的子类是 `provider` 的 `SnapShotRootServiceClient`，`:app` 没有直接引用，迁到 `provider` 不影响任何调用方。`api` 源码目录里还夹着一篇修复说明 `IServiceClient_FIX.md`。`AppManagerProvider` 是带字段和构造函数的抽象类，全仓库 0 个使用者。`api/README.md` 和 `docs/modules/api/INDEX.md` 已改成“绑定客户端基类”“包含绑定实现”，等于在文档层承认了例外，和 AGENTS.md 的规则相互矛盾。
- 复发机制：修复按“bug 在哪个文件就改哪个文件”落地，没有人检查 `api` 里是否出现实现代码；模块文档跟着现状改写，新读者会把“api 可以放基类”当成现行规则。
- 关联：对应 2026-08 发现 4；加固计划 Phase E「`IServiceClient` 迁出 `:api` 至 `:provider`」，未勾选。`AppManagerProvider` 无人使用和 `IServiceClient_FIX.md` 是新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | `IServiceClient.java` 现为 753 行，`f4038c1` 之前是 454 行；`:30` 的 `executor` 和 `:43` 的 `BIND_TIMEOUT` 都是 public static 且不是 final；全仓库唯一的子类是 `SnapShotRootServiceClient.java:17`，`:app` 没有引用。`AppManagerProvider.java:7` 没有任何使用者，`IServiceClient_FIX.md` 在 `api` 源码目录里，`api/README.md:5` 和 `docs/modules/api/INDEX.md:62` 已把绑定实现写成本模块的正常成员。迁移本身已在 [加固计划 Phase E](../../plans/2026-08-arch-hardening.md)，死代码、源码目录里的说明文件和文档改口是新增部分；双状态机的语义分叉见 r02-6，文档冲突见 r06-7。 |

**方案**

- 已在计划：按 Phase E 把 `IServiceClient` 移到 `provider` 的 `service/` 包，和 `SnapShotRootServiceClient` 放在一起。只搬文件、不改语义，受影响的只有这一个子类，可以单独交付。两套绑定状态机的合并留给 r02-6。
- 新增：删除 `AppManagerProvider.java`。`IServiceClient_FIX.md` 里仍然有效的内容并进 `docs/architecture/root-service.md`，原文件移出源码目录（放进 `dev/` 或按 wiki 流程归档）。
- 新增：迁移时在同一次改动里把 `api/README.md:5` 和 `docs/modules/api/INDEX.md:62` 改回“只放接口和数据类”，与 AGENTS.md 一致。如果决定保留这个例外，就要按 AGENTS.md 补决策记录，并和 r06-7 一起改规则文本。
- 验收：`./gradlew :provider:build assembleDebug` 通过，`api/src/main/java` 下不再有 `IServiceClient` 和 `AppManagerProvider`。

**落地**（agent:rootconn-fixer，2026-11-07）：没有原样搬，和 r02-6 一起改写成 `provider/.../service/RootServiceBinding.kt`（Kotlin），两个 Root 服务共用，细节见 [r02-6](r02-root-ipc.md) 落地记录。`api` 删除 `IServiceClient.java`、`IServiceRemoteObserver.java`（只有前者用）、`AppManagerProvider.java`（0 个使用者）和 `IServiceClientTest.java`，`api/consumer-rules.pro` 去掉 `IServiceClient` 的 keep，`api/build.gradle.kts` 去掉只为它开的 `isReturnDefaultValues`。`provider` 删除 `SnapShotRootServiceClient.java` 及其 keep，`JavaSourceBaselineTest` 基线减为 18 个，`RootServiceExceptionsTest` 的 app 侧排除改成新文件名。全仓引用核过：`instance-sdk`、`:app` 都没有用到这几个类。`IServiceClient_FIX.md` 删除：它记的是旧类 `waitFetch` 在 `finally` 里换掉共享 future 的竞态，仍有效的一点（等待者超时不能换掉共享 future）并进 `root-service.md`「连接生命周期」；`wiki.py archive` 只收登记过的 Markdown，不收源码目录里的文件，原文留在 git 历史。`api` 新增的只有接口：`Providers` 加 `isRootServiceConnected`、`addRootConnectionListener`、`removeRootConnectionListener`，以及 `RootConnectionListener`（`BoundaryImportTest` 从 `api/src/main` 读允许类，自动放行）。文档改回「只放接口和数据类」：AGENTS.md 删掉 `IServiceClient` 例外那句，`api/README.md`、`docs/modules/api/INDEX.md`、`docs/standards/development.md` 同步。旧计划 Phase E 的这一项写的是「`api` 仅留 `IServiceRemoteObserver`」，实际一并删除，连接状态改由 `Providers` 提供。验收：`api/src/main/java` 下已没有 `IServiceClient` 和 `AppManagerProvider`；`:api:testDebugUnitTest :provider:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug` 通过（方案写的 `:provider:build` 未单独跑）。

## r01-4 跨进程主契约 `ISnapShotRootService` 在 `provider`，它的 Parcelable 却在 `api` 且 `:app` 从不使用，`AppInfo` 一名两义

状态：收窄。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P3（可维护性）
- 代码：`provider/src/main/aidl/tiiehenry/android/snapshot/provider/service/ISnapShotRootService.aidl:3`、`provider/src/main/aidl/tiiehenry/android/snapshot/provider/service/ISnapShotRootService.aidl:21`、`api/src/main/java/tiiehenry/android/snapshot/app/AppInfo.kt:10`、`api/src/main/aidl/tiiehenry/android/snapshot/app/AppInfo.aidl`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:34`、`app/src/main/java/tiiehenry/android/app/snapshot/app/AppInfo.kt:20`、`api/README.md:3`
- 现象：`api/README.md` 自称“Root 服务的契约”，但 app 进程和 Root 进程之间真正跨进程的 AIDL `ISnapShotRootService` 和 `StatFsResult` 放在 `provider`。反过来，只被这份 provider 私有 AIDL 使用的 Parcelable `AppInfo`、`AppDetail`、`AppStorage`、`AppStorageDetail` 放在 `api`，`:app` 对这 4 个类型的 import 都是 0。结果是 `api` 的公开面里混着 provider 内部的线格式，而改 Root 服务接口（例如 D4 要加的三个方法）必须同时改两个模块。同时 `:app` 有自己的 `AppInfo` data class（28 个文件 import），和 `api` 的 Parcelable `AppInfo` 毫无关系，包名只差 `tiiehenry.android.app.snapshot.app` 与 `tiiehenry.android.snapshot.app` 的词序，IDE 自动 import 很容易选错。
- 复发机制：契约位置没有规则：进程内门面接口在 `api`，跨进程 AIDL 在 `provider`，它们的 Parcelable 放哪一边全看当时的作者。同名类型没有前缀约定，新增线格式类型时会继续和 app 的领域对象撞名。
- 关联：`AppInfo` 同名部分对应 2026-08 发现 5 的附带说明（发现 5 的主体是 app `AppInfo` 携带服务引用，归 r04）；AIDL 与 Parcelable 分置两个模块是新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 收窄 | 主体属实：`ISnapShotRootService.aidl:3`、`:21` 使用 `api` 的 `AppInfo`，`api` 里只有这 4 个类型的定义文件互相引用，`IAppManager` 等进程内接口不用它们，`:app` 对它们的 import 和全限定引用都是 0；app 侧 `AppInfo.kt:20` 是另一个同名类，28 个文件导入它。不成立的部分是推论：D4 的三个新方法只用 `String`、`int`、`boolean`，要同时改 `api` 是因为 `IFileSystem` 需要转发（计划第 90 行），与 Parcelable 放在哪里无关；而且 `ISnapShotRootService.aidl:5` 用的 `AppPermission` 确实是 `:app` 经 `IAppManager` 使用的共享类型，不是所有 Parcelable 都该搬。与 r04-6 角度不同，不判重复。 |

**方案**

- 把 `AppInfo`、`AppDetail`、`AppStorage`、`AppStorageDetail` 的 Kotlin 类和 `.aidl` 声明移到 `provider` 的 `service/bean/`，和 `StatFsResult` 放在一起；`AppPermission` 留在 `api`。受影响的只有 `provider` 内部，可以单独交付。
- 搬迁时把 Root 侧的类改名（例如 `RemoteAppInfo`），消除和 app 领域 `AppInfo` 的同名。
- 把 `api/README.md:3` 改成准确描述：`api` 是进程内门面接口加压缩管线 AIDL，Root 服务的主 AIDL 在 `provider`。
- 这一步和 [加固计划 Phase E](../../plans/2026-08-arch-hardening.md) 里“app `AppInfo` 去掉服务引用”的任务（即 r04-6）互不依赖。验收：`assembleDebug` 通过，`api/src/main` 里不再有这 4 个类型。

**落地**（agent:module-fixer，2026-11-07）：`AppInfo`、`AppDetail`、`AppStorage`、`AppStorageDetail` 的 Kotlin 类移到 `provider/src/main/java/.../provider/service/bean/`，包名 `tiiehenry.android.snapshot.provider.service.bean`，和 `StatFsResult` 同处；AIDL 声明只重建签名里直接出现的 `RemoteAppInfo.aidl`、`AppStorage.aidl`，放在 `provider/src/main/aidl/.../service/bean/`，`api` 的 `AppDetail.aidl` 没有任何签名用到，删除不重建。Root 侧的 `AppInfo` 改名 `RemoteAppInfo`，另外三个不和 app 撞名，保留原名。`AppPermission` 留在 `api`。`ISnapShotRootService.aidl`、`SnapshotRootService`、`AppManagementHandler`、`PackageManagerDelegate` 改 import，`AppManagerImpl` 删掉没用的 `AppStorage` import。keep 规则从 `api/consumer-rules.pro` 移到 `provider/consumer-rules.pro`（`service.bean.**`）。`api/README.md` 第 3 行改成「app 侧用的契约…Root 服务的主 AIDL 及只有它用的 Parcelable 在 `provider`」，`docs/modules/api/INDEX.md`、provider 模块页（公开面表与 `service` 包表）同步。`BoundaryImportTest` 的允许类从 `api/src/main` 读，挪走后这 4 个类不再被放行，`:app` 对它们的引用本来就是 0，测试通过。`api/src/main` 里已没有这 4 个类型；`assembleDebug` 未单独跑，`:app:compileDebugKotlin` 通过。

## r01-5 `systemapi` 和 `provider` 用字符串和反射反向绑定 app 身份，`BuildConfigUtil` 的反射目标写错

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P3（可维护性）
- 代码：`systemapi/src/main/java/tiiehenry/android/app/snapshot/BuildConfigUtil.kt:1`、`systemapi/src/main/java/tiiehenry/android/app/snapshot/BuildConfigUtil.kt:8`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:200`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:265`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapShotRootServiceClient.java:64`
- 现象：依赖图最底层的 `systemapi` 在 app 的包名 `tiiehenry.android.app.snapshot` 下声明了 `BuildConfigUtil`，再用反射读取 app 的 `BuildConfig`。反射写的是 `Class.forName("tiiehenry.android.app.snapshot")`，这是包名而不是类名，必然抛 `ClassNotFoundException`，被 `runCatching` 吞掉后 `DEBUG` 恒为 false，所以 `SettingsStateApi26` / `SettingsStateApi31` 的 `mHistoricalOperations` 在 debug 构建里也不会开启。`provider` 的 `SnapShotRootServiceClient.getInstance()` 也把 app 包名写死成字符串。这两条向上的依赖在 Gradle 图里看不到，编译器也查不出来，改 app 包名或 `namespace` 时会静默失效。
- 复发机制：下层模块需要上层的构建信息时没有注入入口，只能靠字符串和反射去读，写错了也不会有编译错误。
- 关联：新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | 亲自确认 `BuildConfigUtil.kt:8` 是 `Class.forName("tiiehenry.android.app.snapshot")`，这是包名；真正的类 `tiiehenry.android.app.snapshot.BuildConfig` 由 `app/build.gradle.kts:38` 的 `buildConfig = true` 生成。查找失败后 `fromBuildConfig` 返回 null，`:12` 的 `null as Boolean` 抛出的异常又被外层 `runCatching` 吞掉，`DEBUG` 恒为 false，所以 `SettingsStateApi26.java:200` 和 `SettingsStateApi31.java:265` 在 debug 构建里也不开历史记录；`SnapShotRootServiceClient.java:64` 写死了包名字符串。补充一处同类错误：`app/proguard-rules.pro:32` 保留的是不存在的 `tiiehenry.android.app.snapshot.systemapi.BuildConfigUtil`，因为 `app/build.gradle.kts:26` 关闭了混淆，目前没有实际影响。 |

**方案**

- 去掉反射：`SettingsStateApi26`、`SettingsStateApi31` 是否记历史改成构造参数，由 root 侧的 `SsaidManagementHandler` 传入（它在 `provider` 里，可以直接读 `provider` 自己的 `BuildConfig.DEBUG`，需要在 `provider` 打开 `buildConfig`），然后删除 `BuildConfigUtil.kt` 和 `proguard-rules.pro:31-32` 的两条 keep。如果想先止血，只把 `:8` 的类名改成 `tiiehenry.android.app.snapshot.BuildConfig` 也能修好 bug，但向上依赖还在。
- `SnapShotRootServiceClient.getInstance()` 改为由 `ProvidersImpl` 传入 `context.packageName`；它目前是唯一的调用方（`ProvidersImpl.kt:18`）。
- 验收：如果先采用止血修法，在 `app/src/test` 加一个 JVM 单测，断言 `BuildConfigUtil.DEBUG == BuildConfig.DEBUG`；彻底修法则检查 `systemapi/src/main` 和 `provider/src/main` 里不再出现 `tiiehenry.android.app.snapshot"` 这个字面量。加固计划没有覆盖这一条。

**落地**（agent:module-fixer，2026-11-07）：按彻底修法做。`SettingsStateApi26`、`SettingsStateApi31` 的构造函数加 `boolean recordHistory`，`SsaidManagementHandler` 传 `provider` 自己的 `BuildConfig.DEBUG`（`provider/build.gradle.kts` 打开 `buildConfig`，类名 `snapshot.provider.appmanager.BuildConfig`）；删除 `systemapi/.../BuildConfigUtil.kt` 和 `app/proguard-rules.pro` 里两条相关 keep。行为差异：debug 构建的 Root 进程现在会在内存里保留最近 20 次 SSAID 操作（原来因反射失败恒为关），不落盘，也不传出进程。`SnapShotRootServiceClient` 写死包名的无参 `getInstance()` 删除，`ProvidersImpl` 改传 `context.packageName`；`instancesMap` 的清理留给 r02-6。检查：`app/src/test/.../ModuleDependencyGraphTest` 的 `modules under provider do not name the app package` 按 Gradle 图求 `provider` 及其全部依赖，扫描它们的 `src/main`，不得出现 `tiiehenry.android.app.snapshot`（比方案说的字面量更严，import 也算）。`docs/modules/systemapi/INDEX.md` 与 `systemapi/README.md` 写明身份由上层传入。

## r01-6 “新代码用 Kotlin”没有检查，规则生效后 `:app` 仍新增了 Java 配置类

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P3（可维护性）
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupSetConfigData.java:12`、`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfigData.java`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/MetaDataItem.java`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapShotRootServiceClient.java:17`
- 现象：`:app` 现有 16 个 Java 文件（`config/` 10 个、`archive/bean/` 5 个、`ArchivedApks.java`），`provider` 有 4 个（`SnapShotRootServiceClient` 和 `nota.*` 下 3 个）。其中 `GroupSetConfigData.java` 是 2026-08-21 的 `cc10e87` 新增的，当时 AGENTS.md 已写明“Kotlin for all new code in app and provider”。`GroupConfigData.java` 和 `MetaDataItem.java` 在 2026-10 仍有改动。这些配置和元数据 bean 用 public 字段配合 fastjson2 做序列化，它们的写法决定了 `group.json`、`groupset.json`、`items.json` 等持久化格式。
- 复发机制：新的配置 bean 会照着同目录的 Java 邻居写；没有任何构建步骤统计或拒绝 `:app` / `:provider` 新增的 `.java`。
- 关联：新问题。

推测：配置 bean 留在 Java 可能是为了保证 fastjson2 的字段序列化行为稳定。如果是这样，应当在规则里写成显式例外，而不是让规则和现状并存。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | `app/src/main` 下有 16 个 `.java`（`config/` 10 个、`archive/bean/` 5 个、`ArchivedApks.java`），`provider/src/main` 下有 4 个，与观察一致。`GroupSetConfigData.java` 由 `cc10e87`（2026-08-21）新增，`GroupSetConfigData.java:12` 是 public 字段的 bean；那次提交里的 `AGENTS.md:77` 已写明 “Kotlin for all new code in `app` and `provider`”。`GroupConfigData.java` 和 `MetaDataItem.java` 在 `61bc808`、`f4038c1`（2026-10）都有改动，仓库里没有任何统计或拒绝新增 `.java` 的检查。 |

**方案**

- 先定规则：由人决定，fastjson2 持久化 bean（`config/`、`archive/bean/`）是否算显式例外，再把结论写进 `docs/standards/development.md`，并同步 AGENTS.md 的那句话。改 AGENTS.md 需要人确认。
- 加检查：在 `docs/wiki.json` 的 `verify` 里登记一个小脚本或单测，列出 `app/src/main` 与 `provider/src/main` 下的 `.java`，和允许列表（当前 20 个）比对，出现新增就失败。
- 不要为了消除例外顺手把这些 bean 迁到 Kotlin。真要迁，先补 `group.json`、`groupset.json`、`items.json` 的读写回归测试，覆盖字段名、默认值和缺字段的情况。加固计划没有覆盖这一条。

**落地**（agent:module-fixer，2026-11-07）：方案第二条完成。新增 `app/src/test/.../JavaSourceBaselineTest.kt`，列出 `app/src/main`、`provider/src/main` 下的 `.java`，和测试里的基线比对。基线现为 19 个：`:app` 15 个（`config/` 10 个、`archive/bean/` 5 个；`ArchivedApks.java` 已不存在），`provider` 4 个（`SnapShotRootServiceClient` 和 `nota.*` 下 3 个）。出现基线外的 `.java` 就失败；基线里的文件被删或转成 Kotlin 后测试也失败，要求从基线删掉，所以清单只减不增。经 `./gradlew test` 进入 `verify` 的 `unit-tests`，不另登记命令。`docs/standards/development.md` 写明三项结构检查和基线规则，包括 bean 转 Kotlin 前先补文件格式的读写回归测试。方案第一条（fastjson2 bean 是否定为长期例外、改 AGENTS.md 的规则句）要人决定，没有动，开发规范里写的是「还没有定」。提醒：r01-3 如果把 `IServiceClient.java` 原样搬进 `provider`，本测试会失败，搬迁时一并转成 Kotlin。

## r01-7 声明的模块依赖图与 Gradle 实际不一致：漏了 `app → instance-sdk`，`app → hiddenapi` 只为一个常量

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P3（可维护性）
- 代码：`app/build.gradle.kts:78`、`app/build.gradle.kts:82`、`settings.gradle.kts:28`、`AGENTS.md:20`、`docs/architecture/overview.md:24`、`docs/architecture/overview.md:127`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceControlService.kt:12`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:3`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:131`
- 现象：`settings.gradle.kts` 有 9 个模块，`app` 实际依赖 `api`、`instance-sdk`、`provider`、`hiddenapi`。AGENTS.md 的模块依赖规则和 `overview.md` 的依赖图都没有 `instance-sdk`，`overview.md` 的统计表仍写 8 个模块。`app → hiddenapi` 这条边在 `:app` 里只用到 `AppOpsManagerHidden.OP_NONE` 一个常量，却让界面层在编译期能直接拿到 `ActivityManagerHidden`、`PackageManagerHidden`、`UserManagerHidden` 等全部隐藏 API 桩，为绕过 `Providers` 直接调框架隐藏接口留了第二条路。
- 复发机制：模块依赖规则只写在文档里，Gradle 侧没有允许列表检查，新增模块或新增依赖边时文档不会跟着报错。
- 关联：新问题。2026-08 “主要优势”里写的“依赖方向严格单向，经 build.gradle.kts 逐一核实”在方向上仍成立，但没有覆盖 `instance-sdk`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | `settings.gradle.kts` 有 9 个 `include`，`app/build.gradle.kts:78` 依赖 `:instance-sdk`，`:82` 依赖 `:hiddenapi`；`AGENTS.md:20` 和 `docs/architecture/overview.md:24-26` 都没有 `app → instance-sdk`，`overview.md:127` 仍写 8 个模块（该文件的未提交改动没有碰这几行）。`:app` 对 `hiddenapi` 的唯一使用是 `PermissionRestorer.kt:3` 和 `:131` 的 `AppOpsManagerHidden.OP_NONE`，`UserInfo`、`ActivityManagerHidden` 等其他桩在 `:app` 里引用为 0。统计数漂移与 r06-7 有重叠，本条只记依赖边。 |

**方案**

- 文档：在 `AGENTS.md:20` 和 `overview.md:24-32` 的依赖图里补上 `app → instance-sdk`，`overview.md:127` 改为 9，和 r06-7 的统计修正放在同一次改动里。改 AGENTS.md 需要人确认。
- 收掉 `app → hiddenapi`：在 `api` 里加一个常量（例如放在 `AppPermission` 旁边，值与 `AppOpsManager.OP_NONE` 相同，即 -1），`PermissionRestorer.kt:131` 改用它，再删掉 `app/build.gradle.kts:82`，同时更新 AGENTS.md 的依赖规则。
- 机械检查：加一个小脚本，解析各模块 `build.gradle.kts` 里的 `project(":x")`，和文档声明的依赖表比对，登记进 `docs/wiki.json` 的 `verify`；以后新增模块或依赖边时会报错。加固计划没有覆盖这一条。

**落地**（agent:module-fixer，2026-11-07）：`api` 的 `AppPermission` 加 `OP_NONE = -1`（与 `AppOpsManager.OP_NONE` 相同），`PermissionRestorer` 改用它；删除 `app/build.gradle.kts` 的 `implementation(project(":hiddenapi"))`，`:app` 编译期不再看得到隐藏 API 桩，运行时这些类仍经 `provider` 打进 APK。AGENTS.md「模块依赖」一句去掉 `hiddenapi`（`app → instance-sdk` 此前已补，`overview.md` 的模块数此前已是 9），并写明改依赖边要同步哪两处；`overview.md` 依赖图删掉 `app --> hiddenapi`，图下说明检查；`docs/guides/getting-started/build.md` 的项目结构同步。机械检查没有另写脚本，而是新增 `app/src/test/.../ModuleDependencyGraphTest.kt`，经 `./gradlew test` 进入 `verify` 的 `unit-tests`：从 `settings.gradle.kts` 取模块，解析各模块 `build.gradle.kts` 里的 `<配置>(project(":x"))`（跳过 `test*`、`androidTest*` 配置），分别和 `overview.md`「模块依赖图」mermaid 里的边、AGENTS.md「模块依赖：」一句里的边比对，三处必须一致，文档里出现 `settings.gradle.kts` 没有的模块也失败。顺带改正 `docs/modules/systemapi/INDEX.md` 和 `systemapi/README.md`「供 `hiddenapi` 引用」的说法：`hiddenapi` 没有任何 project 依赖。
