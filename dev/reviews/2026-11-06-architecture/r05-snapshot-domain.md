# r05 快照恢复域与存储

读了存档制作（`ArchiveMaker`、`SnapshotTasks`、`SnapshotCreator`、`MetaInfoHelper`、`ArchiveNames`）、恢复（`ArchiveRestorer`、`RestorePreflight`、`DataRestorer`、`ApkInstaller`、`PermissionRestorer`）、存档管理（`ArchiveManager`、`RetentionPolicyExecutor`、`ArchiveRenameHelper`、锁定切换）、批量操作（`GroupBatchArchiver`、`GroupBatchRestorer`、`TimelineBatchOperator`、`RestoreRecordStore`、`ArchiveResolver`）、固定实例（`InstanceStore`、`InstanceCatalog.referencesApk`）、配置（`GlobalConfig`、`ConfigFileStore`、`CompressItems`）和 `PackageOpGuard`，对照了 2026-08 发现 1、3、7、9、杂项、可测试性和加固计划，以及 2026-10-24 的 r09–r15 落地记录。共 8 条。2026-08 发现 3 里 `DataRestorer` 的越界部分仍成立，已由 r01-1 报告，本路只在 r05-8 里引用；GlobalConfig 双写仍成立（`config/GlobalConfig.kt:22-34`），属于迁移卫生，本路不单列。

## r05-1 单次恢复、锁定和重命名不占包级占用锁，可与同包的快照、删除和批处理并发改写

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:97-135`、`:137-182`、`:184-227`、`:229-296`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/LauncherViewModel.kt:68-112`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemAdapter.kt:361-369`、`:389-401`；`app/src/main/java/tiiehenry/android/app/snapshot/utils/ArchiveRenameHelper.kt:22-49`；`app/src/main/java/tiiehenry/android/app/snapshot/group/PackageOpGuard.kt:5-8`、`:14-21`；对照已占锁的路径：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:101-117`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:179-193`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:363-383`
- 现象：`PackageOpGuard` 的注释写明它是「全局批任务 + 按 packageDir 的单应用快照/恢复/移动」的唯一占用表。快照、存档删除、清空、实例备份和恢复、目录移动都先 `tryBeginPackageOp`，但存档页的三条恢复入口 `restoreArchiveItem`、`restoreAdvanced`、`restoreLatest` 直接在 IO 协程里调用 `restoreArchive`，整条链上没有一次占锁，也不检查全局批处理。锁定切换和重命名在适配器里直接改文件，同样不占锁。由此可以出现：同一应用一边在做快照（应用被挂起、tar 正在读数据目录），一边被恢复强停并覆盖数据，快照把新旧混合的数据打包，而校验只比对写出的文件，照样提交成功；恢复正在解压某份存档时，保留策略或时间线批量删除把它删掉；全局批处理在单次恢复进行中照样能开始，因为 `tryBeginGlobalBatch` 只看 `packageOps`，而恢复从未登记；重命名和恢复、快照之间同样没有互斥。锁是否生效取决于每个入口有没有记得去拿，恢复这个最具破坏性的操作恰好没有。
- 复发机制：占锁是调用方自愿的，没有一个「对某个包目录执行写操作」的领域入口统一拿锁和放锁。新入口（2026-10 的实例、移动）都是各自补上的，存档页的旧入口和适配器里的小操作没人回头补。
- 关联：新问题。r04-1 讲的是同一把锁在作用域取消后不释放，本条讲的是有的写路径根本不拿锁。

推测：r04-1 修复后若把写操作收进进程级执行器，本条可以随之收口；在那之前，最小修复是让三条恢复入口、锁定和重命名也走 `ArchiveManager.withPackageOp` 那样的包装。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | 我在全仓搜过占锁点：`tryBeginPackageOp` 只出现在 `SnapshotCreator.kt:105`、`ArchiveManager.kt:187`、`InstanceStore.kt:366`、`AppDataRepository.kt:155`、`:1177`、`:1182`，批处理内部另有 `GroupBatchArchiver.kt:132`。`ArchiveRestorer.kt:97-296` 和它调用的 `DataRestorer`、`ApkInstaller` 全程没有占锁；批量恢复只拿全局锁（`GroupBatchRestorer.kt:37`、`TimelineBatchOperator.kt:45`），实例恢复是 `InstanceStore.kt:91` 经 `:363-383` 的 `guarded` 才占包级锁；锁定（`ArchiveItemAdapter.kt:389-401`）和重命名（`:361-369`）也不占锁。唯一的部分兜底在界面：批处理期间 `GroupItemAdapter.kt:113-115`、`:145`、`:188` 禁用点击和长按，所以挡住了「批处理中再开单次恢复」，但反过来不行，`PackageOpGuard.kt:14-21` 只看 `packageOps`，单次恢复进行中照样能开批处理，单次快照、删除、重命名与恢复之间也互不排斥；它和 r04-1 的区别是 r04-1 讲锁拿到后不释放，本条讲恢复根本不拿锁。 |

**方案**

- 三个单次恢复入口（`restoreArchiveItem`、`restoreAdvanced`、`restoreLatest`）在 IO 协程里先拒绝 `isGlobalBatchRunning()` 并 `tryBeginPackageOp(archivedApp.packageDir)`，失败就提示 `batch_operation_in_progress`，在 `finally` 里释放。`restoreArchiveSuspend` 增加 `packageOpHeld` 参数：批处理调用方在全局锁下用 `tryBeginPackageOpWhileBatch` 登记当前包，实例路径传「已持有」。
- 把 `ArchiveManager.withPackageOp` 移到 `PackageOpGuard`，作为公开的 `suspend` 包装，锁定切换和重命名也包进去。释放不要放在 `withContext(Dispatchers.Main)` 里，否则又会出现 r04-1 那种取消后不释放。
- 要守住的不变量是：改写 `{packageDir}` 内容或目标应用数据的路径，在改写期间都在 `PackageOpGuard` 里有登记。验收用 JVM 单测和假 guard，证明恢复期间 `tryBeginGlobalBatch()` 和同目录的 `tryBeginPackageOp()` 都返回 false，正常结束、抛异常和取消之后都恢复为 true。
- 加固计划没有覆盖包级锁。r04-1 的进程级执行器落地时可以把这层包装收进去，但本条的最小修复不依赖它。

**落地**（agent:main，2026-11-06）：`ArchiveRestorer` 三个单次恢复入口经共享的 `launchSingleRestore` 取 `PackageOpGuard` 包级锁；`ArchiveItemAdapter` 的锁定切换和重命名同样取锁；取不到时提示 `package_operation_busy`（三种语言已同步）或已有的 `batch_operation_in_progress`。`tryBeginGlobalBatch` 本就拒绝有包登记时开始，单次恢复登记后自然生效。`restoreArchiveSuspend` 不取锁（批量与实例恢复已在外层持锁，锁不可重入），入口 `check(guard.isBusy(packageDir))` 防止新调用方漏锁。`PackageOpGuardLockTest` 覆盖。需求 AS-05。

## r05-2 锁定切换在界面适配器里就地非原子重写已提交的 `meta-info.json`，写坏后存档从所有列表消失

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemAdapter.kt:389-401`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:237-244`；`app/src/main/java/tiiehenry/android/app/snapshot/utils/JsonUtils.kt:93-106`；`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:65-75`、`:116`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:56-65`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/MetaInfo.java:35-36`；对照：`app/src/main/java/tiiehenry/android/app/snapshot/config/ConfigFileStore.kt:70-83`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:252-262`
- 现象：快照提交时，清单先写成 `meta-info.pending.json`，校验后整目录改名再把清单改名，提交本身是原子的。提交之后，用户可变的「锁定」标记却存在这份清单里：`toggleArchiveLock` 在 RecyclerView 适配器里修改内存中的 `MetaInfo`，再用 `JsonUtils.writeToFile` 以 `File.writeText` 直接覆盖 `meta-info.json`。这一步没有临时文件和改名，也不占包级锁（见 r05-1），写入的是加载时缓存下来的对象而不是磁盘上的当前内容。写到一半失败或进程被杀，清单就被截断；下一次 `loadArchives` 解析失败时只记日志并 `continue`，不把 `archivesComplete` 置假，这份存档于是从存档页、时间线和保留策略里同时消失，也不再算作共享 APK 的引用者（见 r05-3）。同一仓库里配置文件已经有先写临时文件再替换的 `ConfigFileStore`，实例元数据有 `.bak` / `.tmp` 恢复，唯独作为恢复预检依据的快照清单在提交后仍走非原子写。
- 复发机制：快照清单没有自己的写入入口，`MetaInfoHelper.writeToArchive` 和 `JsonUtils.writeToFile` 对任何调用方开放；把可变的用户标记放进不可变清单，意味着以后每加一个「存档属性」都会照这个写法再改一次清单。
- 关联：新问题。2026-08 杂项和 2026-10-24 r09 都没有覆盖提交后的清单改写。

推测：清单经 fastjson 反序列化再整体写回，未来版本加进清单、而旧版本不认识的字段会在一次锁定切换后被丢掉；这一点按 fastjson 默认行为推断，没有在设备上验证。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | `ArchiveItemAdapter.kt:396-397` 先改内存里的 `MetaInfo`，再调 `MetaInfoHelper.writeToArchive`（`MetaInfoHelper.kt:237-244`），最后落到 `JsonUtils.kt:93-103` 的 `file.writeText`，中间没有临时文件和改名；全仓提交后改写 `meta-info.json` 的入口只有这一处，而 `ConfigFileStore.kt:70-83` 是先写临时文件再替换。加载时清单不是文件或解析结果为 null，都在 `ArchivedApp.kt:67-75` 直接 `continue`，不把 `failed` 置真，所以 `:116` 的 `archivesComplete` 仍为真（`ArchivedAppLoadTest` 也没有解析失败的用例）；保留策略（`RetentionPolicyExecutor.kt:125`）和 APK 回收（`ArchiveManager.kt:59-65`）都只读这张内存表，存档会同时从列表、保留策略和引用计数里消失。建议级别改为 P2：要在一次小文件覆盖写的瞬间被杀或写失败才会触发，后果是存档被隐藏、负载仍在磁盘上，只有叠加 r05-3 才会真正丢掉 APK。 |

**方案**

- 在 `MetaInfoHelper` 里加一个原子更新入口：在 IO 线程从磁盘重新读 `meta-info.json`，应用修改，写到同目录的临时文件，再用改名覆盖（可以复用 `ConfigFileStore.write` 的「写临时文件再替换」）；任何一步失败都删掉临时文件，原清单不动。`toggleArchiveLock` 改调这个入口，并放进 r05-1 的包级锁里。
- 去掉或收窄 `writeToArchive` 的公开入口，只保留 pending 清单写入和上面的原子更新两条路径。若想彻底不改清单，可以把锁定改成快照目录里的标记文件，读取时兼容旧清单的 `locked` 字段；这样也避开了作者推测的 fastjson 丢未知字段问题。
- 加载侧：区分「目录里没有 `meta-info.json`」（pending 目录，算有意跳过）和「有清单但解析失败」（置 `failed = true`），让 `archivesComplete` 为假，供 r05-3 的回收判断保守处理。
- 验收：JVM 单测模拟临时文件写失败和改名失败，断言原清单字节不变；`ArchivedAppLoadTest` 增加解析返回 null 时 `archivesComplete` 为假的用例。加固计划没有覆盖此项。

**落地**（agent:storage-fixer，2026-11-07）：按方案第一条做，和 r10-2 的 `formatVersion` 一起设计，见决策 [快照清单的格式版本与原子更新](../../../docs/decisions/snapshot-manifest-format-version.md)。新增 `archive/SnapshotManifests.kt`：`update` 在 IO 线程从磁盘重读清单的原始 JSON 对象，只改目标键（锁定只改 `locked`，其余键包括不认识的都保留），写 `meta-info.json.tmp` 并读回逐字节比对，再把原清单改名为 `meta-info.json.bak`、临时文件改名为清单、删备份；`IFileSystem.move` 不覆盖已有目标，所以没法一步替换，第二次改名失败时放回备份，进程死在两次改名之间时加载读备份照常列出，清扫入口或下一次改写经 `recover` 放回。清单 `formatVersion` 高于本版本时返回 `NewerFormat`，不改写。`ArchiveManager.setArchiveLocked` 在包级锁内调它；`ArchiveItemAdapter.toggleArchiveLock` 只调这个入口，成功后才改内存里的 `locked`，`NewerFormat` 提示新字符串 `archive_manifest_newer_format`（三语同步）。`MetaInfoHelper.writeToArchive` 删除，提交后的清单只剩这一条改写路径。加载侧按方案第三条：清单存在但解析失败时 `failed = true`，`archivesComplete` 为假；没有 `meta-info.json` 的目录仍按有意跳过。方案第二条里「改成标记文件」没有采纳：旧版本看不到标记文件，会按保留策略删掉新设备上锁定的快照，理由写在决策「拒绝的方案」。测试：`SnapshotManifestsTest` 11 条（临时文件写失败、短写、两次改名各自失败、未知字段保留、更高版本不写、`recover`）、`ArchivedAppManifestLoadTest` 3 条。需求 AS-29。未做：真机锁定、解锁后检查清单字段完整。

## r05-3 共享 APK 的身份只认「版本号 + 大小」，回收是否安全又只看内存里的存档表

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:172-201`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:25-33`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:248-267`、`:322-343`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:46-91`；`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:24-27`、`:65-75`；对照：`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceCatalog.kt:379-391`
- 现象：APK 存在 `{packageDir}/apks/{versionCode}/{安装大小}.tar.zst`，所有快照共用。制作时判断能否复用，比较的是已有压缩包和它自己的描述文件（长度、md5）是否一致，从不和当前安装的 APK 比对，所以同版本号、同总大小但内容不同的构建（重签名、换渠道包、改 split）会复用旧包，新快照的清单却指向它。恢复时是否跳过安装，两条恢复路径各自复制了一段「版本号相等且大小相等」的判断，同样不看内容。删除存档后回收 APK 时，`cleanupArchivedApks` 用内存里的 `item.archives` 判断是否还有别的快照引用这份 APK；而加载时清单缺失或解析失败的快照、加载之后经 Syncthing 同步进来的快照都不在这张表里，`archivesComplete` 也没有被参考，于是仍被磁盘上快照引用的 APK 会被删掉。实例一侧的引用检查是按磁盘列目录、读失败按「仍被引用」处理的，两套引用模型并存，普通存档这套更不保守。
- 复发机制：APK 身份键、复用判定、跳装判定和引用计数分别写在制作、两条恢复路径和删除四处，没有一个以磁盘为准的「共享 APK 仓库」对象；任何新的删除或复制路径都要自己重新回答「这份 APK 还有谁在用」。
- 关联：对应 2026-08 杂项「APK 去重键」（仍成立，行号已变）；回收依据内存缓存是新问题。加固计划未覆盖。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | 复用判断 `ArchiveMaker.kt:179-197` 只比对共享包和它自己的描述文件（长度、md5），身份键是 `versionCode` 加 `ApksUtil.calculateInstalledApkSize`（`ApksUtil.kt:18-29`）算出的总字节数，从不和当前安装的 APK 比内容；跳装判断在 `ArchiveRestorer.kt:249-267` 和 `:323-342` 各写一遍，同样只看版本号和大小。回收时 `ArchiveManager.kt:46-65` 只查内存里的 `item.archives`，`ArchivedApp.kt:67-75` 跳过的快照不在表里，`archivesComplete` 没有被参考，单个删除 `GroupItemAdapter.kt:307` 之前也不重新加载；实例侧 `InstanceCatalog.kt:379-401` 则是列目录、读失败按「仍被引用」处理，作者的描述属实。维持 P1：`README.md:63-77` 把多设备 Syncthing 同步作为支持场景，两台设备会写出同一个 `apks/{versionCode}/{size}.tar.zst`，一台按过期的内存表删掉它，删除会同步到另一台。 |

**方案**

- 先做最小一步：`cleanupArchivedApks` 在删除之后重新列 `{packageDir}`，逐个读快照清单（包括 pending 目录和解析失败的目录），任何读不到或解析失败都按「仍被引用」保留，做法和 `InstanceCatalog.referencesApk` 一致。更省事的先行版本是 `archivesComplete` 为假时一律不回收。
- 抽出一个共享 APK 仓库对象（可以从 `ArchivedApks` 扩展），持有路径、身份键、`isReferenced(versionCode, size)` 和复用判断；两条恢复路径的跳装判断改调同一个纯函数，并配单测。
- 身份键：在 APK 描述文件里加入安装包内容摘要（各 split 的 md5 或签名摘要），复用前和当前安装包比对；旧描述文件没有这个字段时不复用，重新打包，以保证兼容。这一步改动较大，可以在回收修复之后单独交付。
- 验收：JVM 单测构造「内存表缺一份快照、磁盘上有它的清单」和「清单解析失败」两种情形，断言 APK 文件保留。加固计划没有覆盖此项。

**落地**（agent:main，2026-11-06）：新增 `archive/SharedApks.kt`：新快照的共享 APK 存为 `apks/{versionCode}/{size}-{摘要}`，摘要由 base 与 split 的 md5 合成并写进清单 `apkDigest`；复用前比对描述文件与压缩包；没有摘要的旧清单只引用 `{size}`，新代码不复用、不覆盖它；摘要算不出时，勾 APK 的快照失败，不勾 APK 的快照清单仍写 `{size}`（不写 `apkDigest`），这类快照退回旧行为（agent:r10-fixer 按 r10-4 补，2026-11-06）。删除后回收改为重新列目录并读全部清单（含 pending），任一缺失、读不到或解析失败都保留；清空全部存档时 `apks/` 最后删。恢复时的跳装判断仍只比版本号和大小（误判只少装一次，未改）。`SharedApksTest` 覆盖。需求 AS-02。

## r05-4 权限文件缺失、SSAID 读取或写回失败都不进入备份和恢复的结果

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:425-432`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:200-210`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:33-45`、`:53-56`、`:86-88`、`:90-97`；`api/src/main/java/tiiehenry/android/snapshot/app/IPermissionManager.java:39`；`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:48-54`、`:221-230`；`provider/src/main/aidl/tiiehenry/android/snapshot/provider/service/ISnapShotRootService.aidl:57`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:18-83`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:290-294`
- 现象：制作时 SSAID 读取抛异常会被转成空串写进清单，和「这个应用本来没有 SSAID」无法区分；恢复时空串直接跳过 SSAID 写回。写回本身经过 `IPermissionManager.setPackageSsaidAsUser`，它的签名是 `void`，`AppManagerImpl` 用 `safeRun` 吞掉异常，也丢掉了 AIDL 返回的 `boolean`，`PermissionRestorer` 因此无从得知写回失败。权限列表方面，备份时 `permissions.json` 写失败会让快照失败，说明它是必需文件；但恢复预检和备份提交前的校验都不检查它，`readPermissions` 在文件缺失或解析失败时返回空列表，权限恢复整段被跳过，随后照样提示恢复成功。2026-10-24 的 r09-2 和 r02-4 只把 AppOps 的失败接进了结果，SSAID 和权限文件这两条路径仍是静默的。
- 复发机制：恢复域的「必需产物」清单只覆盖数据项和 APK，权限、SSAID 这些附属状态没有登记进预检；`IPermissionManager` 这层接口把 Root 侧的布尔结果抹成 `void`，上层想检查也检查不了。
- 关联：对应 2026-08 发现 7（错误被吞）在恢复域的残留；加固计划 D2 的最低交付只要求 `FileSystemHandler` 补日志，没有覆盖权限管理接口。新问题部分是预检未登记 `permissions.json`。

推测：`fixed_permissions.json` 写在 `globalRootPath`（`/sdcard/Android/snapshot`），它同时是分组默认根目录（`config/GroupConfig.kt:34`），可能随 Syncthing 同步到别的设备；而它记录的是本机 ROM 上不可变更的权限，跨设备共享后会让另一台设备跳过本可授予的权限。是否真被同步取决于用户的同步目录设置。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | SSAID 读取失败其实在 `AppManagerImpl.kt:215-218` 就被 `safeCall` 转成 null，再由 `ArchiveMaker.kt:426-432` 变成空串，写回时 `PermissionRestorer.kt:86-88` 遇到空串直接跳过；`IPermissionManager.java:39` 的签名是 `void`，`AppManagerImpl.kt:221-229` 用 `safeRun` 丢掉 `ISnapShotRootService.aidl:57` 返回的 `boolean`，取不到 uid 时也只打日志。`ArchiveMaker.kt:446-448` 让 `permissions.json` 写失败成为快照失败，但 `RestorePreflight.kt:18-83` 不检查这个文件，`MetaInfoHelper.kt:200-209` 在文件缺失或解析失败时返回空列表，`PermissionRestorer.kt:56`、`:82-84` 只记日志就继续，`ArchiveRestorer.kt:290-294` 照样提示成功。推测部分也有依据：`README.md:77` 让用户把全局根目录整个交给 Syncthing 同步，而 `PermissionRestorer.kt:33-34` 的 `fixed_permissions.json` 就在这个目录里。 |

**方案**

- `IPermissionManager.setPackageSsaidAsUser` 改为返回 `boolean`（取不到 uid 或远端返回 false 都算 false），`PermissionRestorer` 在返回 false 时抛出，和 AppOps 失败一样进入恢复结果。`api` 只改接口签名，不加实现。
- 制作侧区分「读取失败」和「没有 SSAID」：读取失败让快照失败，或者在清单里记录 SSAID 的读取状态，不再用空串冒充「没有」。
- 恢复预检登记 `permissions.json`：新快照要求它存在且能解析；`readPermissions` 区分「文件不存在」和「解析失败」，后者抛出。旧快照没有这个文件时降级为跳过，并在结果里提示。提交前的校验复用同一检查，和 r05-5 的提交流程合并后只需改一处。
- `fixed_permissions.json` 改为按设备保存（例如放进 MMKV，或在文件名里带设备标识），避免经 Syncthing 共享到别的设备。
- 验收：`PermissionRestoreTest` 增加「SSAID 写回返回 false 时恢复失败」，`RestorePreflightTest` 增加「`permissions.json` 损坏时预检失败」，并在 `docs/requirements/snapshot-safety.md` 追加对应需求条目。加固计划 D2 只要求 `FileSystemHandler` 补日志，并把布尔接口错误化列为非目标；权限接口的结果通道不在计划里。

**落地**（agent:main，2026-11-06）：清单新增 `ssaidState`、`permissionsState`，备份时读取失败写进清单并提示用户；root 侧 SSAID 与权限读取失败改抛 Binder 能带回的 `IllegalStateException`；`setPackageSsaidAsUser` 返回 `boolean`，写回失败使恢复失败。`RestorePreflight` 登记 `permissions.json`：清单写明已保存而文件缺失或损坏时预检失败，旧快照缺文件时告警并跳过；`readPermissions` 失败不再变成空列表。`SnapshotSideStateTest`、`RestorePreflightTest`、`PermissionRestoreTest` 覆盖。需求 AS-03。实例保存的提交校验（`InstanceStore`）未加权限文件检查。

## r05-5 快照提交流程在 `SnapshotCreator` 和 `InstanceStore` 各抄一份，`ArchiveMaker` 失败仍以 null 返回

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/SnapshotTasks.kt:5-22`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:61-75`、`:80-86`、`:136`、`:374-384`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:99`、`:152-155`、`:181-212`、`:228-275`、`:288-294`；`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:171-189`、`:190-232`、`:254-280`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:396-405`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/ArchiveNames.kt:10-11`
- 现象：快照的成功边界（压缩项全部完成、写清单、按清单预检、整目录改名、清单改名、之后才允许卸载）是快照安全决策的核心不变量，但 `commitSnapshot` 只固定了四个闭包的调用顺序，闭包内容由调用方自己写。`SnapshotCreator` 和 `InstanceStore` 各自实现了一遍：都用字符串键 `"meta-info"`、`"uninstall-app"` 从 `SnapshotTasks.tasks` 里摘出特殊任务，都逐个 `start()` 后查 `state()`，都复制了同一段 `RestorePreflight.prepare` 加 `verifyFile` 闭包（恢复侧还有第三份），都手写两步改名。两份已经分叉：一份检查取消、一份不检查；一份执行卸载、一份手动丢掉卸载任务；实例路径还把 `archiveName` 参数当成相对路径 `instances/<id>.committing` 传进去，再回头校验 `finalDir` 是否落对。r05-4 若要把 `permissions.json` 加进提交校验，必须两处同改。另一方面，`ArchiveMaker.makeSnapshot` 对任何异常（包括独占冲突拒绝建目录、额外项重名、拿不到 `ApplicationInfo`）都打印堆栈后返回 null，用户只看到 `"no task"` 或「实例保存失败」，原因不过边界。`SnapshotCreator` 的阻塞压缩仍跑在 `Dispatchers.Default`。
- 复发机制：制作的产出是一个按字符串键装 `ITaskHandler` 的袋子，没有「快照事务」这一层类型来持有提交协议；每多一种「备份到某处」的场景（普通存档、实例、将来的外部请求）就会再抄一遍提交流程。
- 关联：对应 2026-08 发现 7（`ArchiveMaker` 吞错仍成立）和杂项「`SnapshotCreator` 用 `Dispatchers.Default`」（仍成立）；加固计划 Phase A「`ArchiveMaker` 内 meta-info / uninstall 任务适配新契约」未做。提交流程重复是新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | `commitSnapshot`（`SnapshotTasks.kt:12-22`）只固定四个闭包的顺序。`SnapshotCreator.kt:181-275` 与 `InstanceStore.kt:189-232`、`:254-280` 各自按字符串键摘出 `meta-info` 和 `uninstall-app`，各写一份 `RestorePreflight.prepare` 加 `verifyFile`（第三份在 `ArchiveRestorer.kt:396-405`），两步改名也各写一遍；取消检查和卸载处理确实已经分叉，实例路径把 `instances/<id>.committing` 当作 `archiveName` 传进去，再在 `InstanceStore.kt:186-188` 回头校验。`ArchiveMaker.kt:380-384` 吞掉异常返回 null，`SnapshotCreator.kt:288-294` 只给出 `no task`；有一处小误差，独占冲突在 `ArchiveMaker.kt:62-75` 是直接 `return null` 并打 `Log.w`，不经过异常，但结论不变。`ArchiveMaker` 吞错和 `Dispatchers.Default`（`SnapshotCreator.kt:99`）已在 [加固计划 Phase A 与 Phase E](../../plans/2026-08-arch-hardening.md)，提交流程重复是新增部分；跨层错误通道的总问题见 r03-4。 |

**方案**

- 新增一个提交器类，接收 `SnapshotTasks`、取消检查函数和「是否执行卸载」开关，在内部完成：逐个运行任务并检查终态、写清单、按清单预检（包括 r05-4 的 `permissions.json`）、两步改名和提交后动作。`SnapshotCreator` 和 `InstanceStore` 只提供发布目标和发布后回调（实例的 `publishCommit`）。
- 把 `verifyFile` 闭包提成 `RestorePreflight` 旁边的一个函数，参数是 `IFileSystem`，三处共用。
- 特殊任务不再靠字符串键从任务表里摘：`SnapshotTasks` 增加 `meta` 和可空的 `uninstall` 两个字段。
- `ArchiveMaker.makeSnapshot` 改为返回带原因的结果（`sealed class`，或者抛出带类别的异常），独占冲突、额外项重名、拿不到 `ApplicationInfo` 分别给出可读提示，和加固计划 D2 的错误分层方向一致。
- 验收：把 `SnapshotCommitTest` 扩展到提交器，用假文件系统覆盖「预检失败不改名」「第二次改名失败时删除目录」「卸载失败不删已提交的快照」，两条调用路径共用这些测试。

**落地**（agent:commit-fixer，2026-11-07）：新增 `archive/make/SnapshotCommitter.kt`，按顺序跑负载任务（每项前检查取消和回调失败）、运行清单任务、按清单经 `RestorePreflight.prepare` 预检（含 `permissions.json`，实例备份由此补上 r05-4 留下的权限文件检查）、两步改名、发布后才运行卸载任务（AS-14 的「已发布即成功」由 `commitSnapshot` 和发布后不再检查取消保证）；没有发布时删掉待提交目录（或改名后的目录，由发布目标决定），再经 `ArchiveManager.discardUnpublishedSharedApk` 回收已移入 `apks/` 的新 APK。普通存档与实例的差别只剩 `SnapshotPublishTarget`（实例先建 `instances/`、改名后交给 `catalog.publishCommit`，失败时改名后的目录由 catalog 丢弃）、`afterMetadata`（写 `instance.json`）和 `beforeApkDiscard`（实例的 `discardCommit` 与对账，排在 APK 回收之前）。`SnapshotTasks` 增加 `meta`、`uninstall` 两个字段，不再按字符串键摘任务。`verifyFile` 提成 `RestorePreflight.verifyOnDisk(fs)`，提交器和 `ArchiveRestorer.prepareRestore` 共用。`ArchiveMaker.makeSnapshot` 返回非空，失败抛 `SnapshotPrepareException`，原因分独占冲突、额外项目名、额外项目路径、读不到应用信息和其他，各带三语文案（`snapshot_exclusive_conflict`、`snapshot_extra_item_name_invalid`、`snapshot_app_info_unavailable`、`snapshot_prepare_failed`）；`prepareExtraItemCompression` 改抛 `ExtraItemNameException`（仍是 `IOException`）。`SnapshotCreator` 的协程从 `Dispatchers.Default` 改到 `Dispatchers.IO`。提交器的 `startTask` 由 agent:task-contract-fixer 按新的 `int start()` 契约接上 `TaskSession::startAttached`，强制取消中断的负载任务按「已取消」结束。测试：`SnapshotCommitterTest` 13 条（预检失败不改名、第二次改名失败删目录、发布后卸载失败只告警、实例路径不卸载、`permissions.json` 缺失预检失败、负载任务失败带任务名和错误码、回调失败、取消的两种时机、未发布时回收新 APK、发布目标自管改名目录时先清理再回收）；原 `SnapshotCommitTest` 保留。需求 AS-28.1、AS-28.2。未做：真机上跑一次普通快照和实例备份。

## r05-6 包目录布局没有单一定义：保留名、APK 路径和临时目录各处自写，半成品没有清扫入口

状态：收窄。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P2
- 代码：布局规则散落处：`app/src/main/java/tiiehenry/android/app/snapshot/archive/ArchivedApks.java:4-6`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:77`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:25-30`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:52-54`、`:110-118`、`app/src/main/java/tiiehenry/android/app/snapshot/group/ArchivedApp.kt:39-42`、`:65-70`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/ArchiveRenameHelper.kt:188-195`、`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:323-335`、`:403-409`；半成品来源：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:84-86`、`:184`、`:199-201`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:253-262`、`:302-305`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:173-176`、`:196-199`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:44-46`；对照：`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:370-372`
- 现象：一个包目录里实际有快照子目录、`apks/{versionCode}/{size}.*`、`instances/`、图标文件和 `.snapshot-<uuid>.pending` 临时目录，这些规则没有一个类型持有。APK 目录路径至少有三种写法（`ArchivedApks`、预检里手拼的字符串、删除时按 `substringBefore(".")` 匹配文件名）；保留名只体现在 `loadArchives` 和 `clearAllArchives` 的过滤里，重命名校验不知道它们，可以把快照改名成 `apks` 或 `instances`，它随即从列表消失并被当成 APK 仓库或实例目录处理。时间线导出只复制快照子目录，不带共享 APK，导出结果在需要安装 APK 时过不了预检。半成品方面，制作的 pending 目录放在包目录里，只在本进程的 `finally` 里删除；进程被杀后它永久留下；若死在「整目录改名」和「清单改名」之间，会留下一个名字像正式快照、里面只有 `meta-info.pending.json` 的目录。APK 压缩包直接写进共享 `apks/`，不经 pending。恢复的暂存目录 `.snapshot-restore-*` / `.snapshot-original-*` 建在目标的父目录里（例如 `/data/media/0/Android/data`）。这些残留在加载时被静默跳过，只有「清空全部存档」会顺带删掉包目录里的一部分，并且会随 Syncthing 同步到其他设备。实例一侧有 `reconcileAll` 在每次占锁时对账，普通快照一侧没有对应的清扫入口。
- 复发机制：每个功能（实例、APK 去重、额外文件暂存、导出、重命名）都自己决定在包目录里放什么、跳过什么；新增一种目录或临时名时，没有一处能让其他读者自动知道。
- 关联：新问题。`docs/architecture/cross-cutting/storage.md` 的布局图与现状不符已由 r06-5 报告，本条只讲代码侧没有布局的所有者。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 收窄 | 主体属实：`ArchivedApks.java:4-6`、`RestorePreflight.kt:77`、`ArchiveManager.kt:52-54` 三种 APK 路径写法并存；保留名只在 `ArchivedApp.kt:39-42` 和 `ArchiveManager.kt:110-118` 里过滤，`ArchiveRenameHelper.kt:188-195` 不认识它们；导出（`TimelineBatchOperator.kt:323-335`）只复制快照目录；pending 目录在 `ArchiveMaker.kt:84-86` 建在包目录内，只靠 `SnapshotCreator.kt:302-305` 的 `finally` 清理，若在两步改名之间被杀，会留下只有 `meta-info.pending.json`、没有 `meta-info.json` 的目录，加载时被 `ArchivedApp.kt:67-70` 静默跳过。不成立的部分有两处：恢复暂存目录 `.snapshot-restore-*` 和 `.snapshot-original-*` 只在单文件额外项里出现（`DataRestorer.kt:173-176`、`:196-199`），建在用户配置的目标文件旁边，数据目录恢复不走这里，所以 `/data/media/0/Android/data` 这个例子不对，这类残留也不在包目录里，不会被加载跳过，也不会随包目录同步；另外，改名成 `apks` 或 `instances` 只在该目录尚不存在时才能成功，因为 `ArchiveRenameHelper.kt:39-42` 会拒绝已存在的目标。代码侧没有布局所有者，文档侧的布局图失真见 r06-5。 |

**方案**

- 新增一个包目录布局类（纯 Kotlin，构造参数是 `packageDir`），提供 APK 目录和文件路径、实例目录、`isReserved(name)`、`isPendingSnapshot(name)` 和新建 pending 目录名。`ArchivedApks`、`RestorePreflight`、`MetaInfoHelper.readSharedApkDataItem`、`ArchiveManager`、`ArchivedApp`、`ArchiveRenameHelper` 都改用它；`ArchivedApks` 是 `:app` 里的 Java 类，可以顺手并进去。
- 重命名校验调用 `isReserved` 和 `isPendingSnapshot`，拒绝保留名和以点开头的名字。
- 在已经占包级锁的 `AppDataRepository.reconcileInstances`（`AppDataRepository.kt:141-171`）同一轮里加普通快照的清扫：删除过期的 `.snapshot-*.pending`；对「有 `meta-info.pending.json`、没有 `meta-info.json`」的目录，预检通过就补完改名，不通过就删除。单文件额外项的暂存残留不在包目录里，不归这里管，只需在 `DataRestorer` 里保证暂存名可识别。
- 导出时把被导出快照引用的 `apks/{versionCode}/{size}.*` 一并复制到目标包目录。
- 验收：布局类的单测覆盖保留名和路径，清扫逻辑用假文件系统单测；和 r06-5 一起更新 `storage.md` 的布局图。加固计划没有覆盖此项。

**落地**（agent:storage-fixer，2026-11-07）：新增 `archive/PackageDirLayout.kt`（单例，不收 `packageDir` 构造参数，路径函数按参数给出）：`APKS_DIR`、`INSTANCES_DIR`、`PENDING_PREFIX`/`PENDING_SUFFIX`、`APK_STAGING_DIR`、`COMMITTING_SUFFIX`，`isReserved`、`mayBeSnapshot`、`isPendingSnapshot`、`newPendingName`、`apkVersionDir` 等。`SharedApks.DIR_NAME`、`SharedApks.dir`、`InstancePaths.ROOT_DIR`、`InstancePaths.COMMITTING_SUFFIX`、`APK_STAGING_DIR` 改为它的别名，已有调用方不必改；`ArchiveMaker` 的待提交目录名、`ArchivedApp` 的 `"apks"` 字面量、`ArchiveRenameHelper.isValidArchiveName`、`ArchiveManager.clearAllArchives`、`PackageDirTransfer`、`sharedApksReferencedOnDisk` 改用它。`ArchivedApks.java` 已在此前删除。清扫入口是 `archive/manage/PackageDirSweeper.kt`，接在 `AppDataRepository.reconcileInstances` 实例对账之后、同一把包级锁内：删除 24 小时内无改动的 `.snapshot-*.pending`（待提交清单记了新打包的 APK 时交给 `deleteSharedApkIfUnreferenced`）；对「有 `meta-info.pending.json`、没有 `meta-info.json`」的目录，没有按方案跑预检，而是在超过 24 小时、包名与目录一致、格式版本不高于本版本时直接补完改名，因为提交器在改名前已经预检过，恢复时的预检（AS-01）还会再查一次；放回清单更新留下的备份；删除超过 24 小时的空目录。其他以 `.` 开头的条目、非空且无清单的目录都不删，只记日志。24 小时门槛是为了不删另一台设备正在写、经同步过来的半成品。测试：`PackageDirLayoutTest` 5 条、`PackageDirSweeperTest` 11 条。需求 AS-30。未做：时间线导出带上被引用的共享 APK（方案第四条）；补完改名的快照要到下一次重载才出现在列表里。

## r05-7 时间线批处理的「强制取消」是空操作，三套批处理循环对「取消正在进行的恢复」各有相反的处理

状态：收窄。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineBatchOperator.kt:52-60`、`:73`、`:160-168`、`:173`、`:183`、`:293-301`、`:309`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:51-57`、`:204-252`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:70-76`、`:143-144`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:186`、`:222-226`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:58-82`；`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:104-116`
- 现象：时间线的批量恢复、批量删除和批量导出都在第一次取消后把完成按钮换成「强制取消」，点击只置 `isForceCancelled`，但三个循环都只读 `isCancelled`，`isForceCancelled` 从不被读取，强制取消对用户没有任何效果。分组批量恢复有抽出来的 `runGroupRestoreLoop`，强制取消会 `cancel()` 当前恢复的 Job；分组批量存档把强制标志传进 `SnapshotCreator`，只能在任务之间生效。更关键的是「取消一个已开始的恢复」在域内有两种相反的策略：`InstanceStore.restore` 认为半恢复不可接受，取消时在 `NonCancellable` 里把同一次恢复做完再抛出；分组批量恢复的强制取消则让 `restoreArchiveSuspend` 在下一个数据项前的 `ensureActive` 处中断，应用可能已恢复了 `data` 而 `user_de`、权限、SSAID 都没恢复。同一个恢复操作的取消语义由调用方决定。
- 复发机制：批处理没有共用的执行循环，取消是每个调用方自己的一对 `AtomicBoolean`；`runGroupRestoreLoop` 抽出后只有一处使用，时间线的三个循环仍是内联写法。2026-10-24 r15-2 只修了分组批量恢复，同类入口没有一起改。
- 关联：对应 2026-08 发现 1（取消标志扩散，仍成立）和加固计划 Phase A 的 `TaskSession`（未建）。r04-1 讲同一批入口的作用域与锁释放，r04-8 讲批处理收尾无法单测，本条讲取消语义本身。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 收窄 | 事实属实：`TimelineBatchOperator.kt:53-58`、`:161-166`、`:294-299` 的 `isForceCancelled` 只写不读；`GroupBatchRestorer.kt:53-56`、`:226-240` 会取消当前恢复的 Job；`GroupBatchArchiver.kt:144` 把强制标志当作 `isCanceled` 传给 `SnapshotCreator`。这部分（强制取消无效、三套循环取消粒度不同）与 r03-2 基本重合，归 r03-2。本条只保留恢复域的语义冲突：`InstanceStore.kt:105-116` 在取消时用 `NonCancellable` 把同一次恢复做完，而 `ArchiveRestorer.kt:58-79` 经 `beforeOverwrite` 的 `ensureActive` 在数据项之间中断；后者是 2026-10-24 r15-2 要求的「强制停止必须中止当前恢复」，前者来自 2026-10-24 r10 对半恢复的处置，两次决定方向相反，也没有记录取舍。 |

**方案**

- 先定规则并写进决策记录（可以在现有的「快照破坏性操作的安全顺序」里补一节）：恢复开始覆盖第一个数据项之后，取消是否允许留下部分恢复的应用。建议在第一次覆盖之前随时可以取消；覆盖开始之后，要么统一按实例路径做完，要么允许跳过剩余项，但必须告诉用户应用处于部分恢复状态，并列出已恢复的项。
- 把这条规则放进 `ArchiveRestorer` 里统一实现（例如给 `restoreArchiveSuspend` 一个取消策略参数），`InstanceStore` 和两类批处理不再各自决定；时间线批量恢复改用 `runGroupRestoreLoop`，这样 r03-2 的接线也只需改一处。
- 验收：`RestoreCancellationTest` 增加「在第二个数据项之前取消」在所选策略下的期望结果。加固计划 Phase A 的 `TaskSession` 只定义了 soft 和 force 两级取消怎么传播，没有定义恢复中途取消后应用该处于什么状态，这部分是新增。

**落地**（agent:cancel-fixer，2026-11-07）：规则按 [取消正在进行的恢复](../../../docs/decisions/restore-cancellation.md)（AS-07）在 `ArchiveRestorer` 里统一实现：预检通过后经 `rewriteFromStart` 检查起点（`TaskSession` 已取消或协程已取消则抛 `RestoreCancelledException`，什么都没改），之后强停、逐项替换、恢复记录、权限和 SSAID 整段在 `NonCancellable` 里；`runRestoreSteps` 在强制取消时抛 `PartialRestoreException`，带已替换和未替换两张清单。`InstanceStore.restore` 的重跑分支删除；`GroupBatchRestorer` 去掉 `currentRestore` 和 `Job.cancel()`；时间线批量恢复改用 `runGroupRestoreLoop`（改为泛型，两处共用），强制取消按钮调用 `session.cancel(force = true)`；时间线批量删除和导出也改用 `TaskSession`，强制按钮等同普通取消。验收：`RestoreCancellationTest`「force cancel before the second item reports a partial restore without a record」等 9 例、`GroupRestoreLoopTest` 7 例、`TaskSessionTest` 5 例。与决定的细节差异见决策「实施记录」。未完成：决策里的两项真机验收。

## r05-8 数据项分派仍散在制作、预检、恢复和属主修复多处，计划构建与执行混写无法单测

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:87-101`、`:170-372`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:248-267`、`:322-343`、`:511-567`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:24-123`、`:125-221`、`:86-93`、`:99-106`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:72-78`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:36-44`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/ArchiveNames.kt:10-11`；`app/src/main/java/tiiehenry/android/app/snapshot/app/AppInfo.kt:162-194`；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupBatchArchiver.kt:35-44`；`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/RetentionPolicyExecutor.kt:102-116`
- 现象：新增一种数据项仍要同步改至少五处：`ArchiveMaker` 里 data / user / user_de / obb / media 五段几乎逐字相同的分支，恢复侧 `restoreDataItem` 的 `when`，`DataRestorer` 里按名字决定 gid 取值的硬编码（data、obb、media 取目录 gid，其余取 uid），预检里对 `CompressItems.all` 的校验，以及额外项的保留键表。`DataRestorer.restoreData` 和 `restoreExtraItem` 是两份近似复制（回调、`state()` 轮询、SELinux 上下文处理），`ApkInstaller` 里还有第三份轮询；2026-08 发现 3 指出的 `SELinuxShell` 越界在这两份里仍成立，已由 r01-1 报告。配置回退规则也没有单一解析点：压缩项和排除规则看 `appConfig.shotConfig.enabled`，动作看 `actionConfig.enabled`，保留策略看 `shotConfig.versionRetention.enabled`，批量存档的筛选又复制了一份动作回退。可测试性上，`makeSnapshot` 把配置解析、文件存在性探测、`IAppManager` 调用、APK 复用判定和 `compressor.compress` 构造任务写在一个函数里，现有测试只覆盖了从中抽出来的小函数（额外项重名门禁、落盘目录）；恢复侧的跳装判定在两处复制，也没有测试。
- 复发机制：没有数据项描述表，每加一种类型或改一条规则都靠逐处搜索；计划构建不是纯函数，只能整条链路手测，前面 r05-3 的跳装判定、r05-4 的必需产物清单这类规则也就无处落测试。
- 关联：对应 2026-08 发现 9 和「可测试性」一节（均仍成立，行号已变）；加固计划 Phase F 未排期，Phase A 的「删除 `DataRestorer` / `ApkInstaller` 轮询」未做。

推测：保留策略的回退规则和压缩项不一致可能是有意为之（单独开关保留策略），但配置文档没有写回退优先级，代码里三种写法无法判断哪种是设计。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | 五段数据项分支（`ArchiveMaker.kt:225-371`）结构相同；`restoreDataItem` 的 `when` 在 `ArchiveRestorer.kt:511-567`，gid 规则硬编码在 `DataRestorer.kt:99-106`；`DataRestorer.kt:87-93`、`:181-186` 和 `ApkInstaller.kt:72-78` 是三份轮询；跳装判断复制在 `ArchiveRestorer.kt:249-267` 和 `:323-342`。配置回退确实有三种写法：`ArchiveMaker.kt:87-101` 按 `shotConfig.enabled` 和 `actionConfig.enabled`，`RetentionPolicyExecutor.kt:102-116` 按保留策略自己的 `enabled`，`GroupBatchArchiver.kt:39-43` 又抄了一份动作回退；测试里只有 `ExtraItemSnapshotGateTest`、`SnapshotWriteTargetTest` 触及制作侧，跳装判断没有测试。数据项表驱动在 [加固计划 Phase F](../../plans/2026-08-arch-hardening.md)（不排期），删除轮询在 Phase A，`SELinuxShell` 在 Phase C；配置回退的单一解析点和计划构建的纯函数化不在计划里，是新增部分；契约侧的轮询和成败信号问题见 r03-3。 |

**方案**

- 先做不依赖 Phase F 的小步：新增一个有效配置解析函数，输入分组配置和应用配置，一次给出压缩项、排除规则、动作和保留策略，并在注释里写明每项的回退规则。`ArchiveMaker`、`GroupBatchArchiver`、`RetentionPolicyExecutor` 改用它，再用单测固定现有行为；保留策略的独立开关若是有意设计，就在这里写成明确规则。
- 恢复侧的跳装判断抽成纯函数并加单测，和 r05-3 的共享 APK 仓库对象合并做。
- 把 `makeSnapshot` 拆成两步：先生成计划（纯函数，输入配置、路径存在性结果和包信息，输出要压缩的项），再按计划创建任务；计划部分加单测。这一步也是 Phase F `ItemSpec` 的前置。
- 轮询删除随加固计划 Phase A，`SELinuxShell` 随 Phase C（r01-1），本条不重复做。

**落地**（agent:commit-fixer，2026-11-07）：新增 `archive/DataItemPlan.kt`，全是纯函数。`resolveSnapshotConfig` 一次给出压缩项、排除规则、动作和保留策略，注释写明回退规则：压缩项与排除规则跟应用 `shotConfig.enabled`，动作跟 `actionConfig.enabled`，保留策略只跟应用自己的 `versionRetention.enabled`（按现有行为写成明确规则，不跟 `shotConfig.enabled`）；`ArchiveMaker`、`RetentionPolicyExecutor`、`GroupBatchArchiver` 的自动快照筛选改用它。`planSnapshotItems` 输入压缩项、排除规则、源目录与存在性探测，输出要打包的 APK 和目录项；`ArchiveMaker` 五段目录分支合成一段按计划创建任务。行为差异：任务按 `CompressItems.all` 的固定顺序执行，原来按 `HashSet` 的迭代顺序。`planRestoreSelection` 与 `installedApkMatches` 把两条恢复路径里复制的跳装判定、是否写回权限、「选了数据但应用未装且不装 APK」三条规则合成一处；目录项的路径由 `AppInfo.dataItemDir` 给出，制作与 `restoreDataItem` 共用；`DataRestorer` 按目录 gid 修属主的外部项集合改用 `DataItemKinds.externalItems`。恢复侧的数据项列表仍由 `RestorePreflight.prepare` 产出（本就是纯函数且有 `RestorePreflightTest`）。测试：`DataItemPlanTest` 10 条。未做：数据项描述表（Phase F，触发条件不变）、`DataRestorer` 两份轮询的合并（随第 5 批的任务契约）。
