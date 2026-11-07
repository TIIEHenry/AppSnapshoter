# r02 Provider：Root 服务、命令与文件系统管线

审查了 `provider/src/main`（AIDL 2 个、Kotlin/Java 源码 47 个）、`provider/src/test`（10 个单元测试）与 `provider/src/androidTest`（2 个仪器化测试及 Manifest）的全部源码。今天刚落地的 `ShellArgs`、`RootArgv`、`RootCommand`、`TarFifoTransfer`、`BlockingFifo`、`ReliablePipeTransfer`、`ExtractPublish`、`TarMemberNames`、`TarCliLaunch`、`PermissionApply` 及对应单测在命令注入防护、FIFO 占位写端握手、解压原子替换与符号链接边界上逻辑清晰。已在 [架构审查](../2026-11-06-architecture/README.md) 与 [架构加固第二期](../../plans/2026-11-arch-hardening.md) 登记的既有项（Handler 剩余 `RemoteException`、tar argv 与缓存路径白名单、两套绑定状态机与 `AppManagerImpl` 断连回退、`ITaskHandler` 契约与 tar 终止令牌）不再重复列出。剩余需真机确认的风险（`ProcessBuilder` 在 `SIGCHLD=SIG_IGN` 下的退出码、`ParcelFileDescriptor.close()` 唤醒阻塞 FIFO 读端、KernelSU / APatch 下 `/system/bin/cmd` 与 `/system/bin/chown` 的执行权限）与 r07/r08 一致。本路共发现 5 条新问题。

## r02-1 `SsaidManagementHandler` 每次调用泄漏一个 `HandlerThread`，写回在 200ms 延迟落盘前即返回且并发读写无互斥

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P1
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:23`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:37`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:61`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:73`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:339`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:81`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:436`
- 触发条件：备份或恢复过程中调用 `getPackageSsaidAsUser` 或 `setPackageSsaidAsUser`（尤其是批量备份、批量恢复或恢复后 200ms 内目标应用启动、Root 服务解绑退出）。
- 影响：有三层后果。（1）`getSettingsState(userId)` 每次调用都新建并 `start()` 一个名为 `ssaid_handler` 的 `HandlerThread`，从不 `quitSafely()`，也未按 `userId` 缓存 `SettingsState`；批量备份/恢复数十个应用时会在 Root 服务进程内永久泄漏数十个 Looper 线程与 fd。（2）`SettingsStateApi26` / `SettingsStateApi31` 的 `insertSettingLocked` 只把变更放入内存 `mSettings`，并通过 `sendMessageDelayed(..., 200)` 异步调度 `doWriteState()`，且构造 `SettingsState` 与调用 `insertSettingLocked` / `getSettingLocked` 时调用方都未 synchronized 传入的 `lock`。`setPackageSsaidAsUser` 在磁盘尚未写入时就立即返回 `true`：若磁盘写入随后失败（异常只在后台线程打 `Log.wtf`），上层已将恢复判为成功且无告警；若多次调用并发执行，两个独立 `SettingsState` 实例各自全量解析旧 XML、延迟 200ms 后用各自的 `AtomicFile` 互相覆盖 `/data/system/users/<userId>/settings_ssaid.xml`；若 Root 服务在 200ms 窗口内因解绑或进程退出而终止，SSAID 根本不会落盘。
- 修复方向：`SsaidManagementHandler` 按 `userId` 复用同一个 `SettingsState` 实例与共享 `HandlerThread`（或使用同步落盘入口），所有对 `getSettingLocked` / `insertSettingLocked` 的访问在同一个 `lock` 上同步，并在 `setPackageSsaidAsUser` 返回前等待落盘完成並校验写入结果。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | `SsaidManagementHandler.kt:61-84` 的 `getSettingsState` 在每次 `getPackageSsaidAsUser`（`:23`）和 `setPackageSsaidAsUser`（`:37`）调用时都新建 `Object()` 锁与 `HandlerThread("ssaid_handler")` 并 `start()`，全类与 `SettingsState` 均无 `quitSafely()` 调用，且 `:24`、`:38` 未对传入的 `lock` 加锁（仅构造函数 `SettingsStateApi26.java:203-205`、`SettingsStateApi31.java:268-270` 内部对各自新 `mLock` 同步）。`SettingsState.java:1-27` 未暴露同步写盘接口，`doWriteState()` 在 `SettingsStateApi26.java:345` 与 `SettingsStateApi31.java:442` 均为 `private`，`insertSettingLocked`（`SettingsStateApi26.java:223-252`、`SettingsStateApi31.java:300-340`）只改内存并通过 `sendMessageDelayed` 延迟 200ms（`SettingsStateApi26.java:73,339-340`、`SettingsStateApi31.java:81,436-437`）异步写盘。`setPackageSsaidAsUser`（`:38-50`）甚至未检查 `insertSettingLocked` 返回值便立即返回 `true`；200ms 窗口内连续或并发调用会各自读取旧 XML 后互相覆盖，且后台写盘异常只在 `SettingsStateApi26.java:405`、`SettingsStateApi31.java:514` 打 `Log.wtf`。级别维持 P1。 |

**方案**

- 在 `SettingsState.java`、`SettingsStateApi26.java`、`SettingsStateApi31.java` 中暴露同步落盘方法（或抽出同步读写入口并在写盘失败时返回 `false`），使单次读写无需依赖 200ms 延迟的 `Handler` 消息队列；若保留 `SettingsState` 实例，则在 `SsaidManagementHandler.kt` 中按 `userId` 缓存实例并共享单一 `HandlerThread`。
- 在 `SsaidManagementHandler.kt` 中用进程内同一把锁（如按 `userId` 或全局锁 `synchronized(lock)`）包裹 `getSettingLocked`、`insertSettingLocked` 与同步落盘调用，守住「同一用户 `settings_ssaid.xml` 读写互斥且 `setPackageSsaidAsUser` 返回前已完成原子落盘并校验结果」的不变量（注意当新旧值相同时 `insertSettingLocked` 返回 `false` 代表无需变更而非写盘失败）。
- 新增单测（在临时目录构造 `settings_ssaid.xml`）验证连续多次写入不同包 SSAID 后 XML 同时保留全部条目、写盘失败时返回 `false`，且多次调用不会新增残留 `ssaid_handler` 线程。

**落地**（agent:provider-fixer，2026-11-07）：`systemapi` 的 `SettingsState` 接口加 `persistSyncLocked(): Boolean`，`SettingsStateApi26` / `SettingsStateApi31` 实现为先 `removeMessages(MSG_PERSIST_SETTINGS)` 再在调用线程执行 `doWriteState(false)`；`doWriteState` 改为返回是否写成，参数 `rescheduleOnFailure` 只在 Handler 消息路径为 true，同步路径失败时不再排后台重试。`SsaidManagementHandler.kt` 新增 `internal class SsaidStore`：读和写都在同一把进程级锁内进行，每次调用新建 `SettingsState` 重读文件（没有按 `userId` 缓存实例，因为 system_server 也写这个文件，跨调用缓存会把旧条目写回去）；`insertSettingLocked` 返回 true 时以 `persistSyncLocked()` 的结果作返回值，返回 false 时只在文件里已是同值才算成功。`HandlerThread` 改为文件级 `lazy` 单例，整个进程只启动一个，只用于满足构造参数。`setPackageSsaidAsUser` 只有落盘成功才返回 true，落盘失败返回 false 并打日志。测试：新增 `SsaidStoreTest`（5 条）：`a write returns true only after the value is on disk`、`a failed disk write returns false`、`an unchanged value succeeds without a write`、`each call re-reads the file so entries written by the system are kept`、`concurrent writes for different packages keep every entry`（24 个并发写最终全部保留，且同一时刻最多一个调用在访问 `SettingsState`）。线程只启动一次这一点 JVM 单测验不了，靠代码审读。文档：`docs/architecture/root-service.md`、`docs/modules/provider/INDEX.md`、`docs/modules/systemapi/INDEX.md`。需真机验：（1）API 26–30 与 31+ 各恢复一次带 SSAID 的快照，确认 `settings_ssaid.xml` 立即写入且其他应用条目还在；（2）批量恢复后 `ps -T` 查 Root 进程只有一个 `ssaid_handler`；（3）system_server 内存里的 SSAID 表会不会在它下次写盘时盖掉我们的写入，这个限制本次没有改。需求已补：AS-03.3（SSAID 写回只有落盘后才算成功），`SsaidStoreTest` 已标验收（agent:spec-writer，2026-11-07）。

## r02-2 `AppManagerImpl.getInstalledPackages` 返回未加锁的可变缓存引用，且忽略 `flags` 并无条件触发全用户重拉

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P2
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:34`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:58`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:70`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:82`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PackageManagerDelegate.kt:41`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:410`
- 触发条件：多用户设备上 `AppDataRepository.loadApps` 按用户遍历调用 `appManager.getInstalledPackages(0, user.id)`，或两个线程同时调用 `getInstalledPackages`。
- 影响：（1）`fetchInstalledAppInfos()` 在 `synchronized(appInfos)` 块内执行 `appInfos.clear()` 和 `addAll(infos)`，但 `getInstalledAppInfosCached()` 不加锁直接返回底层 `mutableListOf<AppInfo>()` 引用；调用方在 `getInstalledPackages` 的 `.filter { ... }.map { ... }` 遍历期间若另一处触发 `fetchInstalledAppInfos()`，会抛出 `ConcurrentModificationException` 或读到被清空一半的列表。（2）`getInstalledPackages` 第一行无条件调用 `fetchInstalledAppInfos()`，而 Root 侧 `PackageManagerDelegate.getInstalledAppInfos()` 每次都会遍历系统**所有**用户并逐包调用耗时的 `loadLabel(mPackageManager)`，导致 `loadApps` 在有 $U$ 个用户时把全机应用与标签重复加载 $U$ 遍，缓存形同虚设。（3）`flags` 参数被完全丢弃，Root 侧固定传 `0`。
- 修复方向：`appInfos` 读写统一在锁内完成并返回不可变快照（`toList()`）；按 `(userId, flags)` 直接委托 Root 侧 `getInstalledPackagesAsUser(flags, userId)`，或仅在缓存为空/显式刷新时拉取一次。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | `AppManagerImpl.kt:34` 的 `appInfos` 仅在 `fetchInstalledAppInfos`（`:63-66`）写入时加锁，而 `getInstalledAppInfosCached`（`:70-75`）无锁检查 `isEmpty()` 并直接返回底层 `MutableList` 引用，`getInstalledPackages`（`:82-87`）在锁外遍历该列表；且当 `fetchInstalledAppInfos` 返回空列表时，`:83` 与 `:72` 会在单次调用里连续拉取两遍。`:app` 唯一调用点 `AppDataRepository.loadApps`（`AppDataRepository.kt:406-411` 经 `InstalledCatalog.kt:37-40`）按用户循环调用 `getInstalledPackages(0, user.id)`，每次都在 `:83` 无条件触发 Root 侧 `PackageManagerDelegate.getInstalledAppInfos`（`PackageManagerDelegate.kt:41-64`）遍历全体用户并逐包执行 `loadLabel`（`:54`），`flags` 参数也被丢弃并硬编码为 `0`（`:46`）。级别维持 P2。 |

**方案**

- 在 `AppManagerImpl.kt` 中对 `appInfos` 的全部读写统一使用 `synchronized(appInfos)`，并在锁内完成过滤映射或返回 `toList()` 不可变快照，守住「调用方遍历期间底层缓存不被并发修改」的不变量。
- 避免在 `loadApps` 按用户遍历时重复全量拉取并加载标签：在 `ISnapShotRootService.aidl` 与 `PackageManagerDelegate.kt` 暴露按 `(flags, userId)` 查询包名列表的方法供 `AppManagerImpl.getInstalledPackages(flags, userId)` 直接委托，或仅在显式刷新/缓存为空时拉取一次全用户列表。
- 新增单测验证多用户场景下 `loadApps` 不会对每个用户重复触发全用户包枚举，`flags` 能正确透传，且并发调用 `getInstalledPackages` 不抛 `ConcurrentModificationException`。

**落地**（agent:provider-fixer，2026-11-07）：采用方案第一种。`ISnapShotRootService.aidl` 新增 `getInstalledPackageNames(int flags, int userId)`，经 `SnapshotRootService`、`AppManagementHandler` 落到 `PackageManagerDelegate.getInstalledPackageNames`，后者只对该用户调 `getInstalledPackagesAsUser(flags, userId)`，排除 `CORE_SYSTEM_PACKAGES`，不调 `loadLabel`。`AppManagerImpl` 删掉 `appInfos` 缓存和 `fetchInstalledAppInfos` / `getInstalledAppInfosCached`，`getInstalledPackages` 改经顶层 `internal fun installedPackagesForUser` 直接委托，每次返回新列表，并去掉本应用包名。没有共享的可变状态，并发问题也就没有了。方案外的一处行为变化：原来的 `safeCall` 在 Root 服务失败时返回空列表，`loadApps` 会把它当成「该用户没有应用」发布并标记已加载；现在服务未连接或回复为 null 时抛 `IllegalStateException`，`scanInstalledCatalog` 记该用户失败、不发布，由页面按 `AppsCatalogUi.MAX_VISIBLE_ATTEMPTS` 退避重试，与 `InstalledCatalog` 的既有约定一致。`getInstalledAppInfos` 这条 AIDL 现在 app 侧已无调用方，暂时保留。测试：新增 `InstalledPackagesForUserTest`（5 条）：`flags and user are forwarded and only that user is queried`、`one query per user call`、`the app itself is left out`、`the result does not alias the list from the service`、`a missing reply fails instead of reading as no apps`。文档：`docs/systems/snapshot/multi-user-adaptation.md`、`docs/architecture/root-service.md`、`docs/modules/provider/INDEX.md`。需真机验：多用户（含分身或工作资料）设备上应用页刷新，每个用户的列表正确，加载耗时明显短于原来；Root 服务被杀后应用页显示进度并重试，不显示空列表。需求已补：AS-10（某用户已安装列表获取失败算该用户加载失败，不显示为空，页面继续重试），`InstalledPackagesForUserTest`、`InstalledCatalogScanTest` 已标验收（agent:spec-writer，2026-11-07）。

## r02-3 `FileCompressor.detectAlgorithm` 把任意后缀的 `.apk` 判为 TAR，且默认分支把 `.tar` 归档误判为 ZSTD

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P2
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileCompressor.kt:22`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileCompressor.kt:29`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:81`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:163`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:70`
- 触发条件：`MetaDataItem.algorithm` 为空（旧快照或外部构造的元数据）并调用 `decompressor.detectAlgorithm(file)` 自动检测算法，且归档文件是 `TarCompressor` 产出的 `.tar` 文件（`fileExtension` 对非 zstd 算法返回 `".tar"`）。
- 影响：`detectAlgorithm(file)` 只写了 `if (file.endsWith(".apk")) return ALGORITHM_TAR` 和 `if (file.endsWith(".zst")) return ALGORITHM_ZSTD`，默认分支直接返回 `ALGORITHM_ZSTD`。因此由 `TarCompressor` 生成的 `.tar` 归档（如 `data.tar`、`user.tar`）在回退检测时会被当成 ZSTD 交给 `ZstdDecompressor`，在 `ZstdInputStream` 读取帧头时抛出 `IOException: Unknown frame descriptor` 导致恢复失败；反过来 `.apk` 并不是此管线生成的归档后缀。
- 修复方向：`detectAlgorithm` 显式识别 `.tar`（返回 `CompressorAlgorithms.ALGORITHM_TAR`）与 `.tar.zst` / `.zst`（返回 `CompressorAlgorithms.ALGORITHM_ZSTD`），并为未知后缀补充单测。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | `FileCompressor.fileExtension`（`FileCompressor.kt:22-27`）对 `ALGORITHM_ZSTD` 返回 `".tar.zst"`、其余返回 `".tar"`，从不产出 `".apk"`；但 `detectAlgorithm`（`:29-37`）只把 `.apk` 判为 `ALGORITHM_TAR`、把 `.zst` 与默认分支均判为 `ALGORITHM_ZSTD`。正常快照在 `ArchiveMaker.kt:116-118,562-572` 会写入非空 `algorithm`，但当旧快照或外部元数据中 `dataItem.algorithm` 为空串（`DataRestorer.kt:81,163`、`ApkInstaller.kt:70`）或向 `FileCompressor.decompress`（`:135-139`）传入未知算法触发回退检测时，`.tar` 归档会被误判为 ZSTD 并交给 `ZstdDecompressor.decompress`（`ZstdDecompressor.kt:51,67`）读取帧头而失败。此外 `MetaDataItem.getAlgorithm()`（`MetaDataItem.java:62`）在 JSON 缺失该字段时返回 `null`，调用处直接 `.ifEmpty` 还会触发 NPE。级别维持 P2。 |

**方案**

- 修改 `FileCompressor.detectAlgorithm`（`FileCompressor.kt:29-37`）：对以 `.tar.zst` 或 `.zst` 结尾的路径返回 `CompressorAlgorithms.ALGORITHM_ZSTD`，对以 `.tar`（及兼容 `.apk`）结尾的路径返回 `CompressorAlgorithms.ALGORITHM_TAR`，守住「`fileExtension` 产出的归档后缀都能被 `detectAlgorithm` 还原为对应算法」的不变量。
- 在 `DataRestorer.kt:81,163` 与 `ApkInstaller.kt:70` 将 `dataItem.algorithm.ifEmpty` 改为 `dataItem.algorithm.orEmpty().ifEmpty`，防止 JSON 缺失 `algorithm` 字段反序列化为 `null` 时触发空指针。
- 在 `provider/src/test` 下新增 `FileCompressorTest`，覆盖 `.tar.zst`、`.zst`、`.tar` 的 `fileExtension` 与 `detectAlgorithm` 往返一致性，以及 `decompress` 传入空算法时的回退路由。

**落地**（agent:provider-fixer，2026-11-07）：`FileCompressor.kt` 抽出顶层 `internal` 函数 `archiveExtension`（`fileExtension` 委托它）、`detectArchiveAlgorithm`（`.zst` 判 ZSTD，`.tar` 和兼容旧快照的 `.apk` 判 TAR，其他后缀仍回退 ZSTD）和 `decompressAlgorithm`（已知算法原样使用，空、null 或未知算法按文件名检测）。`decompress` 改为按 `decompressAlgorithm` 分派，不再递归调用自己。app 侧 `DataRestorer.kt` 两处和 `ApkInstaller.kt` 一处改为 `dataItem.algorithm.orEmpty().ifEmpty { ... }`。测试：新增 `FileCompressorAlgorithmTest`（6 条）：`every produced extension detects back to its algorithm`、`extensions match the archive formats`、`suffixes map to algorithms`、`an unknown suffix falls back to zstd`、`a known algorithm is used as given`、`an empty, missing or unknown algorithm is detected from the file`。需真机验：手工去掉 `meta-info.json` 中某项的 `algorithm` 字段后，分别恢复 TAR 和 ZSTD 快照，均能成功。

## r02-4 单路径 `createTarArchive` 未拒绝前导 `-` 的排除项与路径，且 `sourceDir` 为根目录或盘符根时构造出错误的 `-C` 与成员名

状态：不成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P2
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:212`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:227`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:239`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/TarMemberNames.kt:32`
- 触发条件：（1）调用 `createTarArchive` 时，`targetFile`、`sourceDir`（如软链或配置路径）或 `excludeFiles` 中某一项以 `-` 开头；（2）额外项目或调用方传入的单文件位于 `/` 下（如 `sourceDir = "/file"`，`File("/file").parent` 为 `"/"`，正常；但若 `sourceDir` 无父路径或为 `"/"`）。
- 影响：多路径打包 `buildMultiTarCommand` 已专门用 `--add-file=` 防止文件名被 GNU tar 解析为命令行选项，但单路径 `createTarArchive` 在 `--` 之前直接拼接 `-C $directory` 和 `-X $excludeFile`。若 `directory` 或 `excludeFile` 以 `-` 开头，或在计划 D5 `TarArgvValidator` 落地前传入特殊参数，tar 会将其当作选项解析。此外当 `sourceDir` 为 `"/"` 时，`sourceFile.name` 为空串 `""`，若误走文件分支会向 tar 传入空成员名而报错。
- 修复方向：在 `createTarArchive` 中用 `ShellArgs.requireAbsolutePath` 校验 `sourceDir` 与 `excludeFiles`（拒绝非 `/` 开头或含控制字符的路径），校验 `targetFile` 为 `"-"` 或绝对路径，并对单文件分支校验 `member.isNotEmpty()`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 不成立 | 反例一：在 `FileSystemImpl.kt:231-246` 中，`targetFile`、`-C` 后的 `directory`、`-X` 后的 `excludeFile` 分别是短选项 `-f`、`-C`、`-X` 的必选参数（见 `io-tar/src/main/jni/tar/src/names.c:79,99`），`excludes` 采用单 token 的 `--exclude=$exclude`（`:235`），而唯一的成员名 `member` 前已显式插入 `--`（`:245-246`）；GNU tar 的 `argp`/`getopt_long` 会无条件将 `-f`/`-C`/`-X` 后的下一个 `argv` 元素作为选项参数消费，即便以 `-` 开头也不会当成新选项解析（生产调用 `ZstdCompressor.kt:137` 与 `TarCompressor.kt:124` 传入的 `targetFile` 本身就是 `"-"`，`excludeFiles` 均传空表）。`buildMultiTarCommand`（`TarMemberNames.kt:9-11,32-42`）之所以对成员名用 `--add-file=`，是因为多段 `-C` 之间不能放 `--` 来保护位置参数 `member`，并非因为 `-C` 的参数需要转义。反例二：当 `sourceDir` 为 `"/"` 时，`fileType("/")`（`FileSystemImpl.kt:30-45`）返回 `IFileType.TYPE_DIR` 而非 `TYPE_FILE`，走 `:229-230` 的 `else` 分支得到 `directory = "/"`、`member = "."`；Linux 下普通文件（`TYPE_FILE`）不可能是 `"/"`，`java.io.File` 构造时也会剥离尾随 `/`（且普通文件带尾随 `/` 在 `stat` 时返回 `ENOTDIR` 即 `TYPE_NONE`，被 `:224` 的 `require` 拒绝），不存在 `sourceFile.name` 为空串的普通文件分支。 |

## r02-5 `LinkSafeFiles.copyRecursively` 在 `overwrite = true` 且目标已是非空真实目录时直接抛 `IOException` 失败

状态：不成立。

**观察**（作者：agent:r02-reviewer，2026-11-06）

- 级别：P3
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/LinkSafeFiles.kt:113`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/LinkSafeFiles.kt:141`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/LinkSafeFiles.kt:149`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:411`
- 触发条件：调用 `copyRecursively(source, target, overwrite = true)`，其中 `source`（或树内某个子项）是普通文件或符号链接，而对应的 `target` 路径当前是一个非空真实目录。
- 影响：`copyEntry` 对 `FsKind.FILE` 和 `FsKind.SYMLINK` 调用 `replaceExisting(target, overwrite = true)`，而 `replaceExisting` 对 `FsKind.DIRECTORY` 调用的是 `ops.removeEmptyDirectory(path)`（即 `File(path).delete()`，只能删除空目录）。当目标目录非空时，`removeEmptyDirectory` 抛出 `IOException`，外层 `runCatching` 捕获后返回 `false`，导致复制中止且目标树处于半覆盖状态。这与 `overwrite = true` 的递归复制契约不一致。
- 修复方向：在 `replaceExisting`（或调用处）对 `overwrite = true` 且目标为 `FsKind.DIRECTORY` 的情况改为调用 `deleteTree(path)`（不跟随符号链接地清空并删除该目录），或明确文档化不覆盖非空目录并在 `LinkSafeFilesTest` 补充对应用例。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 不成立 | `LinkSafeFiles.replaceExisting`（`LinkSafeFiles.kt:148-158`）顶部的 KDoc 已明确声明契约 `A symlink is unlinked and not traversed. A real non-empty directory is not removed.`，且 `LinkOps.removeEmptyDirectory`（`:18`、`FileSystemHandler.kt:411-414`）及测试桩 `MemoryLinkOps.removeEmptyDirectory`（`LinkSafeFilesTest.kt:241-246`）均是特意按「仅删除空目录、非空目录抛 `IOException`」设计的。这与 Kotlin 标准库 `File.copyRecursively(..., overwrite = true)`（内部对已存在目录同样调用只删空目录的 `File.delete()`）以及 POSIX 用文件覆盖目录的语义完全一致：拒绝用单个普通文件或符号链接静默递归清空整个非空目录树是防止误删数据的安全边界，而非实现缺陷；全仓唯一传 `overwrite = true` 的调用点 `AppDataRepository.moveGroupIcon`（`AppDataRepository.kt:1266-1270`）仅复制单个 `.png` 图标文件且前置已调用 `fileSystem.delete(dstIcon)`。 |
