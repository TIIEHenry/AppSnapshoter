# r06 快照恢复

审查了本路前缀下的全部 6 个源文件（`ArchiveRestorer.kt`、`DataRestorer.kt`、`ApkInstaller.kt`、`RestorePreflight.kt`、`PermissionRestorer.kt`、`DataItemCallback.kt`）和 8 个测试文件（`RestorePreflightTest.kt`、`SingleRestoreGuardTest.kt`、`AdvancedRestoreRefreshTest.kt`、`RestoreCompletionOrderTest.kt`、`PermissionRestoreTest.kt`、`RestoreCancellationTest.kt`、`ExtraFileReplacementTest.kt`，以及工作区新增的 `RestoreOwnershipTest.kt`），并沿调用链读了 provider 侧的权限处理、tar 解压与 SELinux 设置。审查期间另一个代理在本路的 `ApkInstaller.kt`、`ArchiveRestorer.kt`、`DataRestorer.kt` 和两个测试里落地项目审查 r03-1～r03-4（未提交），结论按改动后的活码给出。跳过的已登记问题：项目审查 r03-1、r03-2、r03-3、r03-4（活码已按方向改）；架构审查 r05-3（跳装只比版本号和大小）、r05-4（`fixed_permissions.json` 随同步）、r05-7 与 AS-07（取消语义）、r10-4、r10-6、r08 开头列的剩余风险第三条（共享存储 FUSE 上 `chcon` 报 EOPNOTSUPP）；AS-06 与 `dev/inbox/security/extra-item-restore-target.md`（额外项目目标允许域）。恢复时不核对 APK 的包名和签名，属于 `docs/architecture/cross-cutting/security.md:17` 已接受的「快照文件被篡改」风险，未列。本路共发现 4 条。

## r06-1 高级恢复不勾 APK 时，只要已装 APK 与快照不同就不写恢复记录，「自上次恢复以来」批量恢复会再次整包覆盖

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-07）

- 级别：高
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:368-388`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:427`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:688-695`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:266-286`、`app/src/test/java/tiiehenry/android/app/snapshot/archive/restore/RestoreCompletionOrderTest.kt:96-100`
- 症状：应用已安装，但已装 APK 的版本号或总大小与快照不同。例如同一版本在新设备上从商店安装，拿到的分包组合不同，总大小就不同（`ApksUtil.calculateInstalledApkSize` 是 base 加全部 split 的字节和）；或者应用已自动更新。用户对最新快照做高级恢复，取消勾选 APK、保留全部数据项和额外项，数据全部恢复成功，却不写恢复记录。之后执行范围为「自上次恢复以来」的分组批量恢复时，`GroupBatchRestorePlanner.needsRestoreSinceLast`（`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorePlanner.kt:100-104`）在没有记录或记录较旧时返回真，这个应用再次进入批量，经 `restoreArchiveSuspend`（`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorer.kt:108`）走完整恢复：重新安装快照里的 APK（同版本号或快照版本更新时装得上），再用同一份快照覆盖全部数据，用户在高级恢复之后产生的数据丢失。装不上时（例如快照版本更旧、系统拒绝降级），这个应用每次批量都进失败名单。
- 原因：r03-4 的修复把 `apkRequired` 取成 `!installedApkMatches`（`:427`），而 `installedApkMatches` 的计算注明与是否勾选 APK 无关（`:368`）。用户有意保留已装 APK 时，`coversAllSnapshotItems` 也把 `apk` 算进必需项并返回假（`:694`）；新测试 `RestoreCompletionOrderTest.kt:99` 把这一结果固定了下来。r03-4 的方案原本只在 `needInstallApk` 为真（勾选了 APK 且需要安装）时才把 `apk` 计入。按 r10-1 与 AS-03.3，恢复记录在「数据项全部恢复后」写入，用来防止「自上次恢复以来」重复覆盖同一应用。活码把「数据已全部应用、只是没换 APK」当成局部恢复，重新打开了 r10-1 堵上的重复覆盖。和旧编号的关系：由 r03-4 的修复引入。
- 方向：`apkRequired` 按 r03-4 方案改取 `needInstallApk`，未勾选 APK 时不把它计入必需项。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | 活码与描述一致（核对期间 AS-07 取消改动落进同一文件，行号后移，行为未变）：`app/…/archive/restore/ArchiveRestorer.kt:374-395` 不论是否勾选 APK 都算 `installedApkMatches`，`:437` 传 `apkRequired = !installedApkMatches`，`:721-729` 在它为真时把 `apk` 加进必需项；不勾 APK、其余全选、已装 APK 与快照不同时 `coversAllSnapshotItems` 为假，`completeRestore`（`:706-713`）不写记录。`git diff` 显示 HEAD 这里是 `recordRestore = true`，回归来自未提交的 r03-4 修复；`app-test/…/archive/restore/RestoreCompletionOrderTest.kt:99` 把这一情况断言为假。后果链属实：`app/…/main/launch/batch/GroupBatchRestorePlanner.kt:100-104` 无记录或记录较旧即返回真，`GroupBatchRestorer.kt:108` 经 `restoreArchiveSuspend` 走完整恢复，`ArchiveRestorer.kt:269-290` 在版本号或大小不同时先装快照 APK、再覆盖全部数据。两侧大小都是 `app/…/utils/ApksUtil.kt:36-37` 的 base 加全部 split（制作侧 `app/…/archive/make/ArchiveMaker.kt:449`），新机从商店装出的分包组合不同即不等。装不上的分支也成立：多分包走 `provider/…/root/RootArgv.kt:33-35` 的 `install-create`，不带 `-d`，降级被拒，应用每轮进失败名单。语义依据：[r03-4](../2026-11-06-project/r03-archive-core.md) 方案的不变量只写数据项与额外项，第三个参数用 `needInstallApk`，落地记录说明是有意改成 `!installedApkMatches`；AS-03.3 与 [r10-1](../2026-11-06-architecture/r10-fix-archive.md) 把记录定义为「这份快照的数据已应用到设备」，按这个定义，现改法重新打开了 r10-1 堵上的重复覆盖。核对期间另一代理把这一行为写成需求 AS-03.4（`docs/requirements/snapshot-safety.md:31`，「且已安装 APK 与快照一致或本次也恢复了 APK」）；它和工作区 `docs/systems/snapshot/INDEX.md:76`、`docs/systems/snapshot/group-batch-restore/01-overview.md:63` 的同类改动都未提交，HEAD 没有。AS-03.4 自述的目的是「不因局部提取退出」该范围，数据全部应用、只差 APK 不是局部提取；在这个场景下它和 AS-03.3 冲突，保留哪一条要由负责人定。级别维持高。 |

**方案**

- 问题类：高级恢复判断是否覆盖整份快照时，把用户没勾选、也不会安装的 APK 算成必需项，数据已全部应用却不写恢复记录。
- 不变量：恢复记录表示这份快照的数据项和额外项目都已应用到设备（AS-03.3）。高级恢复只要选中项覆盖快照声明的全部数据项和额外项目就写记录，与是否勾选 APK、已装 APK 是否与快照一致无关；只选子集仍不写（r03-4）。
- 改动：`ArchiveRestorer.kt` 的 `coversAllSnapshotItems` 去掉 `apkRequired` 参数和追加 `apk` 的那一项（按 r03-4 方案传 `needInstallApk` 效果相同：它为真时 `selectedTypes` 必含 `apk`），`restoreArchiveWithSelectedTypes` 的调用点随之改；`installedApkMatches` 只剩跳装用途，可以回到只在勾选 APK 时比较。同一次改动删掉 AS-03.4 里「且已安装 APK 与快照一致或本次也恢复了 APK」和 `docs/systems/snapshot/INDEX.md:76` 里「（以及已安装 APK 与快照不同时的 APK）」；改 AS-03.4 是推翻已写入的需求，按开发规范补决策记录。
- 不改：`completeRestore` 先写记录、再写权限和 SSAID 的顺序；`GroupBatchRestorePlanner.needsRestoreSinceLast`；完整恢复的跳装比较（只比版本号和大小，架构审查 r05-3 已登记）；只选子集不写记录。
- 验证：`RestoreCompletionOrderTest` 的 `advanced restore of every item writes the record` 删掉第 99 行的反向断言，改为断言全部数据项和额外项目、不含 `apk` 时为真；`advanced restore of a subset does not write the record` 保留；新增一条：全选数据项和额外项目、不勾 APK 时 `completeRestore` 写了记录，`GroupBatchRestorePlanner.needsRestoreSinceLast` 返回假（验收 AS-03.3、r03-4）。真机：已装 APK 与快照总大小不同的应用（新机从商店装同一版本），高级恢复取消 APK、其余全选，之后分组批量恢复选「自上次恢复以来」，该应用不在任务里，数据不被覆盖。

**落地**（agent:main，2026-11-12）：按 [恢复记录的范围](../../../docs/decisions/restore-record-scope.md) 改。`coversAllSnapshotItems` 只要求数据项和额外项目；`apkRequired` 已删除。已安装包是否与快照一致，只在勾选了 APK 时用于跳装。`RestoreCompletionOrderTest` 的 `advanced restore of every data item writes the record without the apk` 断言写了记录且 `needsRestoreSinceLast` 为假。`:app:testDebugUnitTest --tests RestoreCompletionOrderTest` 已通过。真机未做。

## r06-2 额外项目恢复不还原属主，落在本应用私有目录里的文件保留源设备的 uid，应用无法读写

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:124-213`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:138`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:142-145`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:202-211`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:112`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:501-546`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:25`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:407-408`
- 症状：额外项目的目标在 `/data/user/{u}/{pkg}/…`、`/data/user_de/{u}/{pkg}/…` 或 `/data/data/{pkg}/…` 下，例如 AS-06 决策列为允许的 `/data/data/{pkg}/shared_prefs`。换机恢复或卸载重装后应用 uid 变了，恢复出来的文件和目录仍属于源设备上的 uid；目标的父目录原本不存在时，`fs.mkdirs(parentDir)` 以 root 建出的目录属于 root。应用读写这些文件得到 EACCES，表现为配置或数据丢失、功能异常甚至崩溃，恢复却提示成功。目标原本不存在时 `pathContext` 为空（`:138`、`:205`），SELinux 上下文也不还原，文件带着 root 进程创建时的标签。
- 原因：制作时 `tar -cpf` 记录源文件的属主（`FileSystemImpl.kt:25`），恢复时 root 进程里的 GNU tar 以 `-xpf` 解压（`FileSystemHandler.kt:407-408`），以 root 身份运行时默认按归档还原属主。`restoreData` 解压后会把目标 `chownRecursive` 到目标应用的 uid（`DataRestorer.kt:112`），`restoreExtraItem` 全程没有任何属主处理，只在 `pathContext` 非空时做 `chcon`。完整恢复先恢复数据项、再恢复额外项目（`ArchiveRestorer.kt:501-546`），所以 `user` 刚按新 uid 改完属主，随后解压的额外项目又把这一部分换回源 uid。AS-06.1（`docs/requirements/snapshot-safety.md:55`）明确允许这两个私有目录作为目标。架构审查 r01-1 的验收补充只提到「这条路径只做 `chcon`」，没有登记成缺陷；r03-3 的修复也只改了 `restoreData`。
- 方向：目标落在本应用私有目录时，`restoreExtraItem` 解压后按目标应用 uid 递归改属主（包括 root 新建的父目录），目标原本不存在时从已存在的祖先目录取 SELinux 上下文。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | 活码与描述一致（核对期间 AS-07 取消改动让行号后移两三行，行为未变）：`app/…/archive/restore/DataRestorer.kt:126-216` 的 `restoreExtraItem` 没有 uid 参数，也不调 `chownRecursive`，只在 `:208-210` 当 `pathContext` 非空时 `chcon`；`:141` 遇到不存在的目标得到空串（`provider/…/service/handler/FileSystemHandler.kt:292-297` 的 `lstat` 失败即返回空），所以新目标连标签也不还原；`:145-148` 的 `fs.mkdirs(parentDir)` 在 root 进程里执行，新建的中间目录属于 root。属主来源：制作时 `provider/…/filesystem/FileSystemImpl.kt:25` 的 `tar -cpf` 记下属主，恢复时 `FileSystemHandler.kt:407-408` 以 `tar -xpf - -C` 解压，内置 GNU tar 在 root 下 `same_owner_option` 默认为真（`io-tar/src/main/jni/tar/src/extract.c:223`），按归档还原属主；`provider/…/filesystem/compressors/` 下两个解压器和发布步骤都不改属主。`restoreData` 在 `:114` 改属主，`app/…/archive/restore/ArchiveRestorer.kt:542` 把步骤排成 `dataSteps + extraSteps`，额外项目（`:530-541`）排在数据项之后，会把 `user` 已改好的那一段换回源 uid。目标可达：核对期间 AS-06 的 `ExtraItemTargets` 已落地并接进预检（`RestorePreflight.kt:113`），别名表把 `/data/user/{u}`、`/data/user_de/{u}` 和 u=0 的 `/data/data` 归为私有目录（`provider/…/filesystem/ExtraItemTargets.kt:46-54`），只拒绝包目录本身和别的包（`:77-81`），`/data/data/{pkg}/shared_prefs` 这类子路径照常放行。未登记：[r01-1](../2026-11-06-architecture/r01-module-boundaries.md) 只在新增验收里写了「这条路径只做 `chcon`」，没有作为缺陷给方案；`dev/plans/2026-11-arch-hardening.md` 第 2 批、AS-06 决策和 `dev/inbox/security/extra-item-restore-target.md` 只管路径允许域；核对期间新写入的 AS-17（`docs/requirements/snapshot-safety.md:163`）只管数据项目录的属组和标签，不含额外项目。级别维持中：要用户把额外项目配在私有目录下，且 uid 变了（换机或重装）或父目录原本不存在才触发，决策写明典型取值是共享存储路径。 |

**方案**

- 问题类：额外项目恢复从不还原属主，SELinux 标签也只在目标原本存在时还原，落在应用私有目录的解压结果保留归档里的源 uid，root 新建的中间目录属于 root。
- 不变量：额外项目目标在本应用 `/data/user/{u}/{pkg}`、`/data/user_de/{u}/{pkg}`（含 u=0 的别名 `/data/data/{pkg}`）之内时，恢复后目标整棵树和本次新建的中间目录，属主、属组都是目标应用 uid，与 `restoreData` 的内部目录一致；标签取目标原有的，目标原本不存在时取包目录内最近一个已存在祖先的；改属主或标签失败时这一项报失败，不提示成功。
- 改动：`DataRestorer.restoreExtraItem` 增加目标应用 uid 参数，`ArchiveRestorer.restoreItems` 按 `restoreData` 的取法（`appManager.getPackageInfo(packageName, 0, userId)`，取不到抛 `MissingUidException`）传入；在 `fs.mkdirs(parentDir)` 之前找出最近的已存在祖先，记下要新建的最高一层；解压替换成功后，对「新建的最高一层，没有则目标本身」调用 `fs.chownRecursive(…, uid, uid)` 和 `fs.setFileSecurityContext(…, 标签, true)`，错误并进 `RestoreFailedException`。「目标是否在本应用私有目录、标签取谁」抽成纯函数，写法参照 `resolveRestoreOwnership`；判断私有目录复用 `ExtraItemTargets` 的别名表（它已能把路径归到 `USER`、`USER_DE`），不另写一份。需求侧把 AS-17 的范围扩到落在私有目录的额外项目。
- 不改：共享存储目标（`/storage/emulated/{u}`、`/data/media/{u}`，含其 `Android/data`、`obb`、`media` 下的目标）的属主处理，FUSE 上改属主和标签的语义要先真机确认，另行登记；provider 的 tar 参数（不加 `--no-same-owner`）；`restoreData` 与 `resolveRestoreOwnership` 的现有分支；AS-06 允许域本身。
- 验证：在 `RestoreOwnershipTest` 为新纯函数加用例：`/data/data/{pkg}/shared_prefs`（u=0）和 `/data/user_de/0/{pkg}/x` 判为私有目录、属主取 uid；目标已存在时标签取目标的；目标为 `/data/user/0/{pkg}/files/sub/a` 且 `files/sub` 不存在时，改属主从 `files/sub` 开始、标签取 `files` 的；`/storage/emulated/0/Download/x` 判为不处理。真机：设备 A 给某应用配额外项目 `/data/data/{pkg}/shared_prefs`，快照后在该应用 uid 不同的设备 B 上恢复，`ls -lnZ` 确认 `shared_prefs` 及其中文件的 uid 等于 B 上的应用 uid、标签带应用的 MLS 类别，打开应用设置仍在；再配一个父目录不存在的目标，确认新建的中间目录不属于 root。

**落地**（agent:restore-fixer，2026-11-12）：`DataRestorer.restoreExtraItem` 增加目标应用 uid。`ArchiveRestorer.restoreItems` 按 `restoreData` 用 `getPackageInfo(packageName, 0, userId)` 取值，取不到抛 `MissingUidException`。解压前调用纯函数 `resolveExtraItemOwnership`：是否落在本应用私有目录复用 `ExtraItemTargets.check`（含 `/data/data` 这个 u=0 别名），不另写别名表。`mkdirs` 之前记下要新建的最高一层，以及标签来源（目标已存在取目标，否则取包目录内最近的已存在祖先，含包目录本身；走到包目录之上即停）。解压替换成功后对该路径 `chownRecursive(uid, uid)` 和 `setFileSecurityContext`，错误并进 `RestoreFailedException`。共享存储仍只在目标原有标签非空时 `chcon`，不改属主。读不到标签时不调用 `setFileSecurityContext`，与 `restoreData` 相同。`DataRestorer` 在体积计算失败或返回 -1 时没有跳过属主和 SELinux 的分支：解压是否成功只看 `CompressErrorCode.OK`，成功后照旧 `chownRecursive` 与 `setFileSecurityContext`；解压器未改。未再写暂存清扫，未扫 `.backup-`。

建议文本（未写入 `docs/requirements/snapshot-safety.md`）：AS-17.3 额外项目目标在本应用 `/data/user/{u}/{pkg}`、`/data/user_de/{u}/{pkg}`（含 u=0 的别名 `/data/data/{pkg}`）之内时，解压替换成功后，对本次新建的最高一层（没有新建则目标本身）把属主和属组改为目标应用 uid，并沿同一路径递归设置 SELinux 标签。标签在建目录和解压之前取得：目标已存在时取目标自己的，否则取包目录内最近一个已存在祖先的（含包目录本身）。改属主或设置标签失败时这一项恢复失败。共享存储目标不改属主。

验收：`RestoreOwnershipTest` 覆盖私有目录属主取 uid、目标已存在时标签取目标、`files/sub` 不存在时从 `files/sub` 改属主且标签取 `files`、共享存储与包目录本身不处理、包目录缺失时不爬到 `/data/user/0`。未跑测试，未做真机。

## r06-3 权限写回遇到一条授予或撤销失败就整段中断，AppOps 已被重置，后续权限和 SSAID 都不再写回

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:58-79`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:88-90`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:153-155`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/PermissionRestorer.kt:157-175`、`provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:139-153`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/PermissionManagementHandler.kt:184-221`
- 症状：存档权限表里只要有一条在本机写不回去，权限恢复就停在这一条：它之后的 AppOps 模式和运行时权限都停在 `appops reset` 之后的默认值，SSAID 也不再写回，结果提示「恢复失败」（数据项已恢复，完整恢复时恢复记录也已写）。这种失败对同一份快照是确定的，每次重试都停在同一条。例如：高级恢复只选 `user`/`user_de`、不装 APK，而已装的新版本不再申请存档里的某条权限（系统抛「has not requested permission」）；目标设备没有这条权限的定义（定义它的应用未安装，或权限比目标系统版本新，系统抛「Unknown permission」）；工作资料里被设备策略固定的权限。
- 原因：Root 侧除「not a changeable permission type」返回 -1 外，其余授予或撤销异常都返回 0（`PermissionManagementHandler.kt:184-221`），`AppManagerImpl` 把 0 变成 `IllegalStateException`（`AppManagerImpl.kt:144`、`:152`）。`writeArchivedPermissions` 对非「不可变更类型」的异常直接重新抛出（`PermissionRestorer.kt:166-174`），`setOpsMode` 失败同样直接抛出（`:159-163`），循环就此结束，而循环之前已经执行了 `resetAppOps`（`:153-155`）。`restoreSsaid` 排在整段权限写回之后（`:88-90`），一起被跳过，用户也收不到 SSAID 未恢复的告警。AS-03.3 只要求权限写回失败时恢复报失败，没有要求放弃其余权限和 SSAID；这种「一条失败全部停」来自 2026-10-24 r09-2 去掉 `runCatching` 的修复。
- 方向：循环逐条收集失败并继续写其余模式和权限，SSAID 照常写回，最后再按 AS-03.3 汇总报失败，并列出没写回的权限。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | 活码与描述一致：`app/…/archive/restore/PermissionRestorer.kt:153-155` 先 `resetAppOps`，`:157-176` 的循环里 `setOpsMode` 返回假即抛（`:159-163`），授予或撤销的普通异常原样抛出（`:166-174`），之后的条目不再写；`restoreSsaid` 在 `:88-90`，排在整段权限写回之后，异常时一起跳过，SSAID 告警只在 `:104` 正常返回时带出。失败来源：`provider/…/service/handler/PermissionManagementHandler.kt:197-219`（授予）与 `:240-262`（撤销）除消息含「is not a changeable permission type」返回 -1 外都返回 0，`provider/…/appmanager/AppManagerImpl.kt:144`、`:152` 把 0 变成 `IllegalStateException`。制作侧 `PermissionManagementHandler.kt:71-86` 用 `runCatching` 跳过源设备上没有定义的权限，所以失败来自目标侧差异：目标系统没有这条权限的定义、已装版本不再申请（高级恢复只要选了 `user`/`user_de` 就写回权限，`ArchiveRestorer.kt:407-409`）、被策略固定的撤销，对同一份快照每次都复现。上层 `completeRestore`（`ArchiveRestorer.kt:706-713`）先写记录，异常照常传出，单次恢复提示「恢复失败」。`app-test/…/archive/restore/PermissionRestoreTest.kt:66-76`、`:102-113` 把「失败后不再写」固定了下来。未登记：2026-10-24 r09-2 的方案（[r09 计划](../2026-10-24/review-2026-10-24-r09-archive-plan.md)）不变量是「`resetAppOps` 之后，存档里每条 `op != OP_NONE` 的权限都要写回原来的模式」，现在的中断让失败点之后的条目违反它；[r10-1](../2026-11-06-architecture/r10-fix-archive.md) 只把记录移到权限之前，写明权限写回失败仍抛出，没有处理其余条目和 SSAID。描述里「运行时权限都停在 `appops reset` 之后的默认值」不准确：`appops reset`（`provider/…/root/RootArgv.kt:75`）只重置 AppOps 模式，失败点之后条目的授予状态停在恢复前（由这次恢复刚装上的 APK 即未授予），不影响结论。级别维持中。 |

**方案**

- 问题类：权限写回在第一条失败处中断，`appops reset` 之后其余条目的模式、授予或撤销，以及 SSAID 都不写回。
- 不变量：`resetAppOps` 成功后，存档里每条权限都尝试写回（`op != OP_NONE` 的写模式，不在固定列表里的做授予或撤销），一条失败不阻止其余条目；SSAID 不论权限结果如何都尝试写回，写不回仍是告警；只要有一条没写回，恢复最后仍报失败（AS-03.3），失败信息列出没写回的权限名，SSAID 告警不随异常丢失。`resetAppOps` 失败、uid 或用户句柄取不到时，仍在写任何一条之前失败；恢复记录照旧先写。
- 改动：`PermissionRestorer.kt` 的 `writeArchivedPermissions` 把 `setOpsMode` 返回假或抛错、授予或撤销的普通异常逐条收进失败名单后继续，返回新记入的固定名称和失败名单；`restorePermissions` 依次做权限写回、`restoreSsaid`、保存 `fixed_permissions.json`，最后失败名单非空才抛出，异常同时带上 SSAID 告警。「先全部写、最后汇总抛出」的编排抽成顶层函数，像 `completeRestore` 一样可单测。汇总失败的文案放进 `strings.xml`，同步 `values-zh-rCN`、`values-en`。
- 不改：root 侧授予、撤销返回 1/0/-1 的约定和 `AppManagerImpl` 把 0 变成异常；不可变更类型记入 `fixed_permissions.json` 的规则；`completeRestore` 的顺序；AS-03.3「权限写回失败使恢复报失败」的结论。
- 验证：`PermissionRestoreTest` 新增：第一条授予失败时，后续条目的 `setOpsMode` 和授予仍被调用，最后抛出且信息含该权限名；某条 `setOpsMode` 失败后其后条目照常写；权限写回失败时 SSAID 写入仍被调用、告警仍可见。现有 `set ops mode failure fails permission restore`、`false set ops mode result fails permission restore`、`ordinary grant failure fails permission restore` 里「失败后不再写」的断言按新不变量改写，仍断言最终抛出。真机：把 Android 13 以上设备上已授予 `POST_NOTIFICATIONS` 的应用快照恢复到 Android 12 设备（或高级恢复只选 `user`，目标是已不申请某条权限的新版本），确认提示失败并列出该权限，`appops get <pkg>` 与 `dumpsys package <pkg>` 显示其余条目已写回，应用读到的 `ANDROID_ID` 等于快照里的 SSAID。

**落地**（agent:restore-fixer，2026-11-12）：`writeArchivedPermissions` 把 `setOpsMode` 返回假或抛错、授予或撤销的普通异常按权限名收进失败名单后继续，同一条在模式失败后仍尝试授予或撤销；不可变更类型仍只记入固定名单。`resetAppOps` 失败，或 uid、用户句柄取不到时，仍在写任何一条之前抛出。顶层函数 `completePermissionRestore` 依次写权限、`restoreSsaid`、保存 `fixed_permissions.json`，失败名单非空才抛 `PermissionRestoreException`。异常带 SSAID 告警列表，`toString` 只留用户文案。汇总句在三份 `strings_r06.xml`：`archive_permission_restore_incomplete`，有告警时用 `archive_permission_restore_incomplete_with_warning`（`%2$s` 为现有 SSAID 告警句）。未改现有 `strings.xml`。

建议文本（未写入 `docs/requirements/snapshot-safety.md`）：AS-03.9 `resetAppOps` 成功后，存档里每条 `op != OP_NONE` 的权限都写模式，不在固定列表里的都做授予或撤销。某一条失败记入名单后继续其余条目，同一条在模式失败后仍尝试授予或撤销。随后照常写回 SSAID 并保存 `fixed_permissions.json`。名单非空时恢复报失败，文案列出没写回的权限名，并带上 SSAID 告警。`resetAppOps` 失败，或 uid、用户句柄取不到时，仍在写任何一条之前失败。

验收：`PermissionRestoreTest` 改写「失败后不再写」的三条，新增授予失败后续照写、`setOpsMode` 返回假后续照写、权限失败时 SSAID 仍写且告警留在异常上，并覆盖 reset 失败不写 SSAID、仅 SSAID 失败不抛、新固定权限在抛出前保存。未跑测试，未做真机。

## r06-4 恢复进度里额外项目一行硬编码中文「(额外)」，英文界面也显示中文

状态：不成立。

**观察**（作者：agent:r06-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:534`
- 症状：系统语言为英文时，单次恢复和高级恢复的进度框在恢复额外项目时显示「<名称> (额外)」。
- 原因：这行用户可见文案直接写在 Kotlin 字符串模板里，没有放进 `res/values/strings.xml` 并同步 `values-zh-rCN`、`values-en`，违反 AGENTS.md 的国际化规则；同文件其余进度和结果文案都经 `getString()` 取资源。
- 方向：改成带占位符的字符串资源并同步三份 `strings.xml`；AS-06.4 要在这一行补目标路径，可以一起改。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 不成立 | 活码已经改掉：核对期间 AS-06.4 的落地（工作区未提交，`ArchiveRestorer.kt` 修改于 11:33）把这一行换成资源，`app/…/archive/restore/ArchiveRestorer.kt:550-554` 现为 `context.getString(R.string.archive_restore_extra_progress, …)`，参数是项目名和该项的目标路径，`:556` 交给 `loadingDialog.setCurrentItem`；新键在 `app/src/main/res/values/strings.xml:388`、`values-zh-rCN/strings.xml:388`、`values-en/strings.xml:388` 三份都有，英文为「%1$s (extra) → %2$s」。`app/src/main/java` 里已没有拼进界面的「(额外)」字面量，剩下的「额外」都在注释里。作者写稿时 `:534` 的硬编码属实，触发条件也成立，只是已被修掉。 |
