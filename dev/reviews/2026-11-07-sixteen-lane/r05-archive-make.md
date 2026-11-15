# r05 快照制作、存档模型与管理

审查了本路前缀下的 13 个源文件（根下 `ArchiveItem.kt`、`ArchiveNames.kt`、`MetaInfoHelper.kt`、`SharedApks.kt`，`bean/` 下 5 个 Java 类，`make/` 下 `ArchiveMaker.kt`、`SnapshotTasks.kt`，`manage/` 下 `ArchiveManager.kt`、`RetentionPolicyExecutor.kt`）、工作区里已删除的 `ArchivedApks.java` 的差异，以及 9 个测试文件（`MetadataWriteTest.kt`、`SharedApksTest.kt`，`make/` 下 5 个，`manage/` 下 2 个，含工作区新增的 `SharedApkStagingTest.kt`、`RetentionPolicyExecutorTest.kt`）。本路前缀里有他人未提交的改动，按改动后的活码审查：元数据改经 `IFileSystem` 读写（r03-1）；新共享 APK 先打进待发布目录的 `.apk-staging/`，写清单前才搬进 `apks/`，失败时由 `ArchiveManager.discardUnpublishedSharedApk` 回收（r03-6）。审查期间 `RetentionPolicyExecutor` 又按 r03-5 改写成 `selectArchivesToDelete`，旧代码里过期时间 `expiryDays * 24 * 60 * 60 * 1000L` 在天数不小于 24856 时的 `Int` 溢出随之消失，不再计入。跳过的已登记问题：项目审查 r03-1、r03-2、r03-5、r03-6；架构审查 r05-2、r05-3、r05-5、r05-6、r05-8、r10-2、r10-3、r10-4（及 `dev/inbox/product/apk-less-snapshot-reinstall.md`）、r10-5、r10-7。`InstanceStore.backup` 不处理 `SnapshotTasks.stagedApk`，实例备份在元数据步骤之后失败时，已搬进 `apks/` 的新 APK 不会回收；根因在范围外（实例路），未报。本路共发现 3 条。

## r05-1 「删除全部」经 `deleteAppCompletely` 递归删除整个包目录，`instances/` 里的固定实例被一并删掉

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-07）

- 级别：高
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:160-170`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:126-130`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:140`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:94-110`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemPopupMenu.kt:263-273`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:387-404`、`app/src/main/res/values/strings.xml:240-243`、`app/src/main/res/values/strings.xml:501`、`docs/systems/snapshot/INSTANCE.md:93`、`docs/systems/snapshot/GROUP_MEMBERSHIP.md:174`
- 症状：在存档页长按应用，在「删除所有存档？」确认框里点「删除全部」后，该应用在这个分组下的固定实例（带名称和账号、可能已被外部调用方用 `externalId` 绑定的锁定备份）随包目录一起被删，卡片也从分组移除。确认框只写「确定要删除应用所有存档吗？」，没有提到实例；外部调用方之后按实例 id 切换会失败。`GROUP_MEMBERSHIP.md:174` 还把这个入口写成多独占组损坏态的修复办法，照做的用户同样会丢掉该组里的实例。
- 原因：`deleteAppCompletely` 直接 `fs.delete(item.packageDir)`（`ArchiveManager.kt:167`），`FileSystemImpl.delete` 递归删除整棵目录，`instances/` 没有任何保留。同文件的清空存档把 `InstancePaths.ROOT_DIR` 列为保留项（`:129-130`），仍有实例时也不删 `apks/`（`:126`、`:140`），说明实例本应独立于普通存档的删除。现行设计 `INSTANCE.md:93` 写明实例行上的删除「是删除这份备份的唯一入口」，`strings.xml:501` 也对用户承诺「只有删掉实例才会删掉这份备份」。
- 方向：`deleteAppCompletely` 在 `InstanceCatalog.hasSlots()` 为真时保留 `instances/` 及其引用的 `apks/`，或者拒绝执行并提示先在实例列表里删除实例。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | `app/…/archive/manage/ArchiveManager.kt:160-175` 的 `deleteAppCompletely` 在 `mutate` 内直接 `fs.delete(item.packageDir)`（`:167`），前后不看 `InstanceCatalog`；`provider/…/filesystem/FileSystemImpl.kt:94-110` 的 `deleteEntry` 逐层递归删除，`instances/{id}/` 连同 `.committing`、`.previous` 一起消失。同文件 `clearAllArchives` 把 `InstancePaths.ROOT_DIR` 列为保留项（`:126-130`），有实例时不删 `apks/`（`:140`），两个入口对实例的处理相反。入口链：长按卡片（`app/…/main/launch/GroupItemAdapter.kt:191`）弹出菜单，长按删除按钮（`app/…/main/launch/popup/ArchiveItemPopupMenu.kt:181-185`）出确认框，中性按钮「删除全部」（`:270-272`）经 `GroupItemAdapter.kt:359-360`、`:387-404` 调到这里，成功后 `applyDeleteAppResult`（`GroupItemAdapter.kt:482-493`）把卡片移出分组，沿途没有任何实例检查。确认文案 `app/src/main/res/values/strings.xml:241` 只说存档，`:501` 对用户承诺只有删实例才删这份备份；`docs/systems/snapshot/INSTANCE.md:93` 写明实例行删除是唯一入口，`docs/systems/snapshot/GROUP_MEMBERSHIP.md:174` 把这个入口列为多独占损坏态的修复路径。既有审查、计划和 inbox 都没有登记，本轮其他路也没有同一缺陷（r14 已让给本路）。补充：观察「方向」里的第一种做法（只保留 `instances/`）行不通，`app/…/group/SnapGroup.kt:112-142` 按包目录是否存在认成员，目录留下后 `loadGroups()` 会把卡片加回来，损坏态也修不掉，方案改为有实例时拒绝执行。另外 `hasSlots()` 用的是 `listDir`，`FileSystemImpl.kt:63-67` 列目录失败时返回空表，会被当成没有实例，方案里一并处理。级别「高」维持：删掉的是界面已承诺不会随普通存档删除的账号备份，且不可恢复。 |

**方案**

- 问题类：普通存档入口的整目录删除越过了固定实例的删除边界。
- 不变量：`{packageDir}/instances/` 下的槽（含 `.committing`、`.previous`）只能由实例行的删除和对外 `deleteInstance` 删除；包目录里有实例槽、或列 `instances/` 失败时，「删除全部」不删包目录里的任何东西，也不把卡片移出分组；没有实例时，目录和图标的删除与成败判定和现在相同。
- 改动：`ArchiveManager.deleteAppCompletely` 在 `mutate` 块内、`fs.delete` 之前检查实例槽，有槽时返回可区分的结果（例如给 `ArchiveMutation` 加一个「有实例」分支），并把检查和删除抽成接收 `fs`、`packageDir`、`iconFile` 的 `internal` 函数以便单测；`InstanceCatalog.hasSlots` 改用 `listDirOrNull`，列目录失败按有实例处理（`clearAllArchives` 随之更保守，规则本身不变）；`GroupItemAdapter.deleteAppCompletely` 与 `archiveMutationUi` 对「有实例」只提示先在实例列表里删除实例，不调用 `applyDeleteAppResult`；`res/values/strings.xml`、`values-zh-rCN`、`values-en` 新增这条提示，并把 `archive_delete_all_message` 改成写明会移除卡片、有实例时不能执行；`docs/systems/snapshot/GROUP_MEMBERSHIP.md:174` 的修复路径补上「该组有实例时先删实例或改为 shared」，`docs/systems/snapshot/INSTANCE.md` 的边界一节补同一句。这是用户可见的行为变化，修复时按仓库规则补需求条目。不采用「保留 `instances/`、删其余」，理由见核对。
- 不改：`clearAllArchives` 的保留规则；实例行删除与 `InstanceGateway` 的 `deleteInstance`；`FileSystemImpl.delete` 的递归语义；分组和分组集的「删除组配置及关联文件」（见本轮 r10-1、r10-3）；不给「删除全部」加连实例一起删的选项，产品若要这样，先改 `INSTANCE.md:93` 的约定并补决策记录。
- 验证：新增 JVM 单测，用 `MemoryArchiveFs` 调抽出的删除函数：包目录有 `instances/abc/instance.json` 时返回「有实例」，`instances/`、`apks/`、普通快照目录和图标都还在；`instances/` 只剩 `abc.committing` 时同样拒绝；`listDirOrNull` 对 `instances/` 返回 null 时拒绝；没有 `instances/` 时整目录删除成功。`ArchiveDeletionTest` 现有的 `complete deletion is false when the package directory deletion is false` 和两条图标用例保持通过；`ArchiveMutationUiTest` 加一条「有实例」结果不刷新网格、显示提示。真机：给分组里的某个应用建一个实例，长按卡片、长按删除按钮、点「删除全部」，应看到提示，卡片和 `instances/{id}/` 都在，外部调用方 `listInstances` 仍能列出；在实例表删掉实例后再点「删除全部」，卡片移除。

**落地**（agent:archive-make-fixer，2026-11-12）：`deleteAppIfNoInstances` 在 `mutate` 内、`fs.delete` 之前看 `InstanceCatalog.hasSlots`。有槽，或 `instances/` 存在但 `listDirOrNull` 为 null / 抛错，返回 `ArchiveMutation.HasInstances`，目录、`apks/`、快照和图标都不动。目录不存在仍视为没有实例。`GroupItemAdapter.deleteAppCompletely` 对该结果只 Toast `archive_delete_all_has_instances`，不调用 `applyDeleteAppResult`。`archive_delete_all_message` 三语改为写明会移除卡片、有实例时不能执行。`GROUP_MEMBERSHIP.md` 修复路径补了「该组有实例时先删实例或改为 shared」。测试：`ArchiveDeletionTest` 的 `package directory with an instance slot is kept`、`a committing slot blocks complete deletion`、`an unreadable instances directory blocks complete deletion`、`complete deletion removes the package directory when there is no instances directory`；`ArchiveMutationUiTest` 的 `instances block complete deletion without refreshing the grid`。未跑测试。需求建议 AS-51（未写入 `snapshot-safety.md`）。未做：真机。`INSTANCE.md` 删除边界应补同一句：「该组有实例时先删实例或改为 shared，删除全部不会删掉 instances/。」另一路在改该文件，本路未动。

## r05-2 额外项名为 `permissions` 或 `meta-info.pending` 时，描述文件被快照自己的 `permissions.json`、`meta-info.pending.json` 覆盖，该应用每次快照都在提交前校验失败

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/ArchiveNames.kt:10-11`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/ArchiveNames.kt:17-28`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:148-177`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:553`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:484-487`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:25-26`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/config/fragments/ExtraItemEditBottomSheet.kt:181-184`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/RestorePreflight.kt:90-95`
- 症状：给应用添加名为 `permissions` 的额外项后（名称留空时，选中名为 `permissions` 的目录或文件会自动填成这个名字），这个应用此后每次快照都在全部载荷压缩完成后报失败，待发布目录被删除；只有当次权限读取失败的那一次能成功。名为 `meta-info.pending` 的额外项同样每次失败。
- 原因：保留名只有六个内置项和 `meta-info`、`uninstall-app`（`ArchiveNames.kt:10-11`），`extraItemNamesConflict` 不拦快照目录里另外两个元数据文件的主名；2026-10-24 r09-1 的修复只覆盖了任务键。额外项压缩完成时 `saveDataItem` 把描述文件写到 `{archiveDir}/permissions.json`（`ArchiveMaker.kt:553`），清单登记 `permissions.json`（`:177`）；元数据任务随后在同一目录写入权限数组 `permissions.json` 和清单 `meta-info.pending.json`（`:484-487`），截断覆盖了那份描述文件。提交前校验按清单读额外项描述文件（`RestorePreflight.kt:90-95`），读到的是权限数组或清单，解析失败或 `file` 为空，抛 `ArchiveValidationException`。
- 方向：把 `permissions`、`meta-info.pending`（即 `MetaInfoHelper` 固定文件名去掉 `.json` 后的主名）加进 `SNAPSHOT_RESERVED_TASK_KEYS`，让这类名字在压缩前就失败并提示改名。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | `app/…/archive/ArchiveNames.kt:10-11` 的保留集只有 `CompressItems.all`（`app/…/config/CompressItems.kt:13-19` 六项）加 `meta-info`、`uninstall-app`，`extraItemNamesConflict`（`:17-28`）不拦 `permissions`、`meta-info.pending`；编辑弹窗 `confirmEdit`（`app/…/main/launch/config/fragments/ExtraItemEditBottomSheet.kt:238-264`）只查空值，名称留空时按所选路径末段自动填名（`:181-184`），配置类也没有名称校验。单次快照推演：`app/…/main/launch/makearchive/SnapshotCreator.kt:197-228` 先跑完全部载荷，额外项源路径存在时（`app/…/archive/make/ArchiveMaker.kt:154`）`onDone` 经 `ArchiveMaker.kt:553` 把描述文件写成 `{pending}/permissions.json`，清单登记 `permissions.json`（`:177`）；提交时 `SnapshotCreator.kt:248` 才启动元数据任务，`ArchiveMaker.kt:484-486` 写入 `meta-info.pending.json`，权限读取成功时再写权限数组 `permissions.json`，`provider/…/filesystem/FileSystemImpl.kt:226-231` 以 `MODE_TRUNCATE` 打开，描述文件被整份覆盖；随后 `SnapshotCreator.kt:255-269` 调预检，`app/…/archive/restore/RestorePreflight.kt:90-95` 按清单把这份文件读成 `MetaDataItem`，解析失败或 `file`、`md5` 为空都经 `:71-76`、`:104-117` 变成 `ArchiveValidationException`，`SnapshotCreator.kt:299` 删除待发布目录。权限读取失败时 `ArchiveMaker.kt:485` 不写权限文件，描述文件保住，只有这一次成功，与观察一致；`meta-info.pending` 则每次都被清单覆盖。实例备份同样先跑载荷、再写元数据并预检（`app/…/instance/InstanceStore.kt:224-247`），一样失败；它还在同一目录写 `instance.json`（`InstanceStore.kt:231`、`app/…/instance/InstanceCatalog.kt:95-96`），名为 `instance` 的额外项在实例备份里也会撞名，属同一类，方案一并覆盖。2026-10-24 r09-1 只拦任务键，其余既有记录未登记，本轮其他路也没有。级别「低」维持：不丢数据，只是每次压缩完才失败。 |

**方案**

- 问题类：额外项描述文件 `{name}.json` 与制作流程写进同一待发布目录的固定元数据文件同名，被后写的元数据截断覆盖。
- 不变量：启用的额外项名称加 `.json` 后，不等于制作流程写进待发布目录的任何固定文件（`meta-info.json`、`meta-info.pending.json`、`permissions.json`，实例备份另有 `instance.json`）；冲突在任何压缩开始前失败，沿用 `prepareExtraItemCompression` 抛错、删待发布目录的路径；编辑弹窗保存时同样拦下。
- 改动：`ArchiveNames.kt` 的 `SNAPSHOT_RESERVED_TASK_KEYS` 补入由 `MetaInfoHelper.PENDING_META_INFO_FILE_NAME`、`MetaInfoHelper.PERMISSIONS_FILE_NAME`、`InstancePaths.META_FILE` 去掉 `.json` 得到的主名，从常量派生而不是手写字符串，今后新增固定文件时不会漏；`ExtraItemEditBottomSheet.confirmEdit` 在名称命中保留名时设 `tilName.error`，新增一条提示文案并同步 `values`、`values-zh-rCN`、`values-en`。
- 不改：现有的任务键重名和逃逸目录门禁（2026-10-24 r09-1、r09-5）；描述文件命名规则 `{name}.json` 和快照目录布局；`makeSnapshot` 失败只返回 null、用户看不到原因，已由 [架构审查 r05-5](../2026-11-06-architecture/r05-snapshot-domain.md) 登记；已有配置里同名的额外项不自动改名，由用户按提示改。
- 验证：`ExtraItemSnapshotGateTest` 的 `extra name matching a built-in task key conflicts` 和 `conflicting extra names do not compress` 补 `permissions`、`meta-info.pending`、`instance`，断言抛 `IOException` 且不调用 `compress`；新增一条对账测试：`MetaInfoHelper`、`InstancePaths` 里每个写进快照目录的固定 `.json` 文件名去掉后缀后都在保留集里。真机：给应用加一个名为 `permissions` 的额外项，保存时应被拦下；直接改配置文件写入这个名字后做快照，应在压缩开始前失败，包目录里不留待发布目录。

**落地**（agent:archive-make-fixer，2026-11-12）：`SNAPSHOT_RESERVED_TASK_KEYS` 从 `MetaInfoHelper.META_INFO_FILE_NAME`、`PENDING_META_INFO_FILE_NAME`、`PERMISSIONS_FILE_NAME` 和 `InstancePaths.META_FILE` 去掉 `.json` 得到主名；`uninstall-app` 仍是任务键，不是文件名。`ExtraItemEditBottomSheet.confirmEdit` 在名称命中保留名时设置 `tilName.error` 为 `extra_item_name_reserved`（三份 `strings_r05.xml`）。测试：`ExtraItemSnapshotGateTest` 的 `extra name matching a built-in task key conflicts`、`conflicting extra names do not compress` 补了 `permissions`、`meta-info.pending`、`instance`；新增 `fixed snapshot json stems stay reserved`。未跑测试。需求建议 AS-52（未写入 `snapshot-safety.md`）。未做：真机；已有配置里的同名额外项不自动改名。

## r05-3 换压缩算法后不复用已有的有效共享 APK：重新打包并替换描述文件，旧载荷成为孤儿，替换中途失败时旧快照失去 APK 描述

状态：成立。

**观察**（作者：agent:r05-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:190-195`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:197-214`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/SnapshotTasks.kt:38-42`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/ArchiveManager.kt:96-107`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/SharedApks.kt:34`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileCompressor.kt:126-129`
- 症状：分组或应用配置把压缩算法从 ZSTD 改为 TAR（或反过来）后，对版本和安装内容都没变的应用再做一次勾 APK 的快照：已有的 `apks/{versionCode}/{stem}.tar.zst` 及其描述文件仍然有效，却会重新打包一份 `{stem}.tar`，并把 `{stem}.json` 换成指向新包。旧包从此没有描述文件指向，但一直留在磁盘上，直到这个 stem 不再被任何快照或实例引用；保留策略为每个版本至少留一份时，等于永久多占一份 APK 的空间（常见数百 MB 到数 GB）。切回原算法时另一份又成为孤儿。另外，换描述文件是先删旧的再搬新的，搬入失败时引用这个 stem 的全部旧快照都读不到 APK 描述，需要安装 APK 的恢复会在预检失败，直到下一次发布成功。
- 原因：复用判断用当前算法的扩展名拼出 `filePath`（`ArchiveMaker.kt:190-195`），只检查这个路径是否是文件、长度和 md5 是否与描述文件一致（`:207-214`），不看已读出的描述文件 `savedApk.file` 指向哪个载荷。判为不可复用后，`publishStagedSharedApk` 对载荷和描述文件都是「目标存在就先删，再搬入」（`SnapshotTasks.kt:38-42`），旧描述文件被删，旧载荷因扩展名不同不受影响。回收只在 stem 无人引用时才按 `belongsTo` 删除该 stem 的全部文件（`ArchiveManager.kt:96-107`、`SharedApks.kt:34`）。这一行为在 r03-6 的暂存改动之前就存在，暂存只是把替换挪到了元数据步骤。
- 方向：复用判断按描述文件记录的 `file` 校验已有载荷，有效就复用、与当前算法无关；确需替换时先把旧的一对移开，新的一对就位后再删旧的。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v05-verifier | 成立 | `app/…/archive/make/ArchiveMaker.kt:190-195` 用当前算法的扩展名拼 `filePath`（`provider/…/filesystem/FileCompressor.kt:22-23` 的 `fileExtension` 只看算法，`:126-129` 里 ZSTD 为 `.tar.zst`、其余为 `.tar`），`:197-213` 读出的 `savedApk` 只用来比长度和 md5，`app/…/archive/SharedApks.kt:48-57` 的 `payloadReusable` 不看 `descriptor.file`；换成 TAR 后 `{stem}.tar` 不存在，判为不可复用，重新打包进 `.apk-staging/`（`ArchiveMaker.kt:217-242`）。发布时 `app/…/archive/make/SnapshotTasks.kt:34-44` 对载荷和描述文件都是目标存在先删、再 `move`；`provider/…/filesystem/FileSystemImpl.kt:360-385` 的 `move` 是 `renameTo`，目标存在时直接返回 false，所以只能先删。旧 `{stem}.tar.zst` 名字不同不受影响，此后没有描述文件指向：恢复只按描述文件的 `file` 找载荷（`app/…/archive/restore/RestorePreflight.kt:120-126`、`app/…/archive/restore/ApkInstaller.kt:42`），`MetaInfoHelper.storedSize` 也只算描述文件记录的大小；回收只在 stem 无人引用时按 `belongsTo` 全删（`app/…/archive/manage/ArchiveManager.kt:96-107`、`SharedApks.kt:34`），`app/…/archive/manage/RetentionPolicyExecutor.kt:141-177` 不开最大版本数时同版本快照一直保留，孤儿也一直留着。切回 ZSTD 时孤儿 `.tar.zst` 存在但长度与指向 `.tar` 的描述文件不符，又被重打并覆盖，`.tar` 成为孤儿，与观察一致。先删后搬的窗口真实但很窄：同一目录树内 `renameTo` 很少失败，要 Root 服务在删和搬之间断开或进程被杀才会落进去；落进去后，全量恢复传 `selectedTypes = null`（`app/…/archive/restore/ArchiveRestorer.kt:287`），`RestorePreflight.kt:118-126` 对清单含 `apk.json` 的快照即使不需装 APK 也要读描述文件，影响比观察写的「需要安装 APK 的恢复」略宽。`git diff` 显示暂存前 HEAD 的复用判断相同，只是直接在 `apks/` 里删同名载荷再压，「之前就存在」属实。架构 r05-3（身份键）和项目 r03-6（暂存）都没有涉及换算法。级别「低」维持。 |

**方案**

- 问题类：共享 APK 的复用和替换按当前算法拼出的载荷名判断，而不是按描述文件记录的载荷，有效载荷被重复打包，旧载荷脱离描述文件，成为不可达、不计入大小、只在整个 stem 回收时才删除的孤儿。
- 不变量：发布完成后，同一 `apks/{versionCode}/{stem}` 只有描述文件 `file` 指向的那一个载荷；描述文件存在、`file` 是该目录下属于该 stem 的直接子项、载荷长度和 md5 与描述一致时一律复用，与当前算法无关；只有不能复用（描述缺失、越界或不符）时才重新打包和替换，替换因此只会碰已经失效的一对，仍有效的旧快照不会失去描述文件。
- 改动：`ArchiveMaker.makeSnapshot` 的 APK 分支先读 `savedApk`，用 `savedApk.file` 定位载荷（与 `RestorePreflight.childPath` 相同的目录内检查，再加 `SharedApks.belongsTo(file, stem)`），然后调 `SharedApks.payloadReusable`；把这段决策抽成 `SharedApks` 里可单测的纯函数。`publishStagedSharedApk`（`SnapshotTasks.kt`）在新的一对就位后，删除同 stem 下不被新描述文件指向的其他载荷，顺带清掉已有安装里来回换算法留下的孤儿，仍在持包级锁的元数据步骤里执行。若还要消除替换失效一对时的短窗口，可改为描述文件先改名备份、新文件就位后再删备份，读取侧在正式文件缺失时认备份（同 `instance.json` 的 `.bak` 做法），这一步可选。
- 不改：stem 身份键 `{size}-{digest}` 和 `apks/{versionCode}/` 布局；`deleteSharedApkIfUnreferenced` 的引用判断和按 stem 全删；r03-6 的暂存与 `discardUnpublishedSharedApk`；没有有效载荷时新 APK 仍按当前算法打包；无摘要旧名 `{size}` 的处理（架构 r10-4）；多台设备同时用不同算法写同一 stem 的同步竞态不在本条。
- 验证：`SharedApksTest` 新增：描述文件 `file` 为 `{stem}.tar.zst` 且该文件长度、md5 匹配时判为可复用，即使当前算法的扩展名是 `.tar`；`file` 含 `..`、是绝对路径或不属于该 stem 时不可复用。`SharedApkStagingTest` 新增：对抽出的决策函数，`apks/7/` 已有 `42-abc.tar.zst` 和指向它的有效描述文件、当前算法为 TAR 时不产生 `stagedApk`；已有失效的 `42-abc.tar.zst`、发布新的 `42-abc.tar` 后，目录里只剩 `42-abc.tar` 和 `42-abc.json`；现有 5 条（含 `metadata step publishes payload and descriptor and removes the staging directory`）保持通过。真机：同一应用先用 ZSTD 做一次勾 APK 的快照，把分组压缩算法改成 TAR 再做一次，进度里不出现 APK 一项，`apks/{versionCode}/` 下仍只有 `{stem}.tar.zst` 和 `{stem}.json`，新旧两份快照都能带 APK 恢复。

**落地**（agent:archive-make-fixer，2026-11-12）：`SharedApks.reusablePayloadName` 用描述文件的 `file` 做目录内检查和 `belongsTo`，再交给 `payloadReusable`，不看当前算法的扩展名。`ArchiveMaker` 的 APK 分支在可复用时不打新包。`publishStagedSharedApk` 在新的一对就位后，删掉同 stem 下不被新描述指向的其他载荷。测试：`SharedApksTest` 的 `recorded payload is reusable even when the current algorithm extension differs`、`payload paths that escape or belong to another stem are not reusable`；`SharedApkStagingTest` 的 `a valid payload of another algorithm is reused and does not stage a new apk`、`publishing a new payload removes other payloads of the same stem`。未跑测试。需求建议 AS-53（未写入 `snapshot-safety.md`）。未做：描述文件 `.bak` 窗口。读取侧要在正式文件缺失时认 `.bak`，落点在 `MetaInfoHelper.readSharedApkDataItem` 和 `RestorePreflight`，不在本路允许路径；只在发布时改名备份，恢复仍然读不到，所以这步没做。真机未做。
