# r03 快照制作、恢复与存档管理

通读了 `app/src/main/java/tiiehenry/android/app/snapshot/archive` 下的全部 20 个源文件（`make/ArchiveMaker.kt`、`make/SnapshotTasks.kt`、`restore/ArchiveRestorer.kt`、`restore/DataRestorer.kt`、`restore/ApkInstaller.kt`、`restore/PermissionRestorer.kt`、`restore/RestorePreflight.kt`、`restore/DataItemCallback.kt`、`manage/ArchiveManager.kt`、`manage/RetentionPolicyExecutor.kt`、`SharedApks.kt`、`MetaInfoHelper.kt`、`ArchiveNames.kt`、`ArchiveItem.kt`、`ArchivedApks.java` 及 `bean/` 下全部 5 个 Java 类）与 `app/src/test/java/tiiehenry/android/app/snapshot/archive` 下的全部 14 个单元测试文件，并对照了 `AGENTS.md`、`docs/requirements/snapshot-safety.md`、同日架构审查（r01–r11）及第二期架构加固计划。

没有发现问题的部分：`SnapshotTasks.commitSnapshot` 的四阶段提交顺序、单文件额外项目经 `replaceRestoredFile` 的暂存与回滚、`RestorePreflight.childPath` 与 `ArchiveNames` 对目录逃逸和重名的拦截、`completeRestore` 先写恢复记录再写权限与 SSAID、`SharedApks` 的内容摘要计算与 `sharedApkReferencedOnDisk` 对磁盘清单的保守扫描、`ArchiveManager` 删除三态结果及图标路径判定逻辑均与单元测试一致。已被架构审查或加固计划覆盖而不重复计入的既有项：恢复取消语义与 `TaskSession`（AS-07 / 第二期第 1 批）、额外项目路径允许域（AS-06 / 第二期第 2 批）、`meta-info.json` 的 `packageName` 与存档目录未做一致性校验（`dev/inbox/security/meta-package-name-mismatch.md`）、`fixed_permissions.json` 存放在同步根目录跨设备污染（架构审查 r05-4）、`ArchiveMaker` 吞异常返回 `null` 与数据项表驱动结构债（架构审查 r05-5、r05-8）、`ArchiveManager` 在调用方主线程执行（本轮 r08-4 已报）。剩余风险：旧快照无 `apkDigest` 在多设备混跑时的兼容边界仍依赖同步升级。本路共发现 6 条问题。

## r03-1 分组目录不在非 Root 可写域或缺少所有文件访问权限时，`MetaInfoHelper` 用 `java.io.File` 直接读写描述文件与清单导致快照制作和恢复预检全部失败

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:34-46`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:55-71`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:124-162`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:223-248`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:194-202`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:464-468`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:575`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:437`
- 触发条件：用户在分组设置中将分组存储路径 `rootPath` 设为应用进程无直接 POSIX 读写权限的目录（如 `/data/local/tmp/...`、`/data/backup/...`、外置存储挂载点），或未授予 `MANAGE_EXTERNAL_STORAGE` 权限（`MainActivity` 对未授权仅弹提示框而不阻止进入主界面操作）。
- 影响：`ArchiveMaker`、压缩管线、`ArchiveManager` 和 `MetaInfoHelper.read(fs, ...)` / `readPermissions(fs, ...)` 均通过 Root `IFileSystem` 访问存档目录，唯独 `MetaInfoHelper` 的 `writePendingMetaInfo`、`writePermissions`、`saveDataItem`、`readDataItem`、`readDataItemSafe`、`readSharedApkDataItem`、`writeToArchive` 直接在普通应用进程内使用 `java.io.File` / `JsonUtils.writeToFile` 读写。制作快照时，Root 压缩器已将数 GB 的 `.tar.zst` 写入 `archiveDir` 或 `apks/{versionCode}/`，但在 `onDone` 回调执行 `MetaInfoHelper.saveDataItem`（`ArchiveMaker.kt:575`）或 `meta-info` 任务执行 `writePendingMetaInfo`（`:464`）时因 `EACCES` 抛出 `IOException`，整次快照在压缩完成后失败；恢复已有快照时，`ArchiveRestorer.prepareRestore`（`:437`）调用 `MetaInfoHelper.readDataItem(name, dir)` 直接用 `File.readText()` 读描述文件抛出 `FileNotFoundException`（Permission denied），被包装成 `ArchiveValidationException`，导致恢复预检报「存档不完整或校验失败」。
- 修复方向：将 `MetaInfoHelper` 中所有基于 `java.io.File` 的读写方法改为经 `IFileSystem`（如 `openFile` 或 `readText` / `writeText`）访问，使存档元数据的读写权限模型与压缩载荷及 `MetaInfoHelper.read(fs, ...)` 保持一致。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | 核对 `MetaInfoHelper.kt:190-214` 确认仅 `read(fs, jsonFile)` 与 `readPermissions(fs, permissionsFile)` 走 `IFileSystem.openFile`，其余 `readSharedApkDataItem`（`:34-41`）、`writePendingMetaInfo`（`:43-46`）、`saveDataItem`（`:55-71`）、`readDataItemSafe`/`readDataItem`（`:124-162`）、`writePermissions`（`:223-230`）、`writeToArchive`（`:241-248`）均直接走 `java.io.File` 与 `JsonUtils.writeToFile`（`JsonUtils.kt:93-107`）。`ArchiveMaker.kt:77, 84-85` 由 Root `fileSystem.mkdirs` 创建 `packageDir` 与 `.snapshot-<uuid>.pending`（属主为 `root:root`），在非 FUSE 的 POSIX 目录（即使父目录可写）或缺少外部存储权限（如 `MainActivity.kt:116-120` 重建跳过检查、`:453-458` 在 API 28-29 直接放行、或经外部实例接口调用）下，`ArchiveMaker.kt:194, 465-466, 575`、`SnapshotCreator.kt:258`、`InstanceStore.kt:207`、`ArchiveRestorer.kt:437` 与 `ArchivedApp.kt:155-160` 都会因应用进程无直接文件权限而失败。补充说明：`MainActivity.kt:294-298` 在首次启动 1 秒后弹出的检查框是 `setCancelable(false)`，并非普通可关提示框。建议级别改为 P2：默认 `/sdcard` 且已授所有文件访问权限时不触发，触发时表现为备份或预检失败，不会损坏已有数据。 |

**方案**

- 修改 `app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt`：为 `writePendingMetaInfo`、`writePermissions`、`saveDataItem`、`readDataItemSafe`、`readDataItem`、`readDataItems`、`readSharedApkDataItem`、`writeToArchive` 增加 `fs: IFileSystem` 参数，统一通过 `fs.fileType`、`fs.openInputStream` 与 `fs.openOutputStream` 读写，不再直接调用 `java.io.File` 或 `JsonUtils.writeToFile`。
- 同步更新调用方 `ArchiveMaker.kt`（`makeSnapshot`、`createMetaInfoTask`、`createPermissionTask`、`createCompressCallback`）、`SnapshotCreator.kt:258`、`InstanceStore.kt:207`、`ArchiveRestorer.kt:437`、`ArchivedApp.kt:155-168`、`InstanceSlot.kt:35-38` 与 `ArchiveItemAdapter.kt:409, 495`，传入 `IFileSystem`。
- 守住不变量：存档目录与 `apks/` 下所有清单、权限文件和数据项描述文件的读写均经同一 `IFileSystem` 完成，不依赖应用进程自身的 POSIX 目录权限。
- 验证：在 `app/src/test/java/tiiehenry/android/app/snapshot/archive/` 下用假 `IFileSystem`（模拟本地 `java.io.File` 不可读但 `IFileSystem` 可读写）验证 `MetaInfoHelper` 的写入与 `RestorePreflight.prepare` 预检读取均通过。

**落地**（agent:archive-fixer，2026-11-07）：`MetaInfoHelper` 的读写方法（`read`、`readPermissions`、`writePermissions`、`writePendingMetaInfo`、`saveDataItem`、`readDataItemSafe`、`readDataItem`、`readDataItems`、`readSharedApkDataItem`、`writeToArchive`）都改为传入 `fs: IFileSystem`，经 `openInputStream` / `openOutputStream` 读写；文本读写放在内部可替换的 `readText` / `writeText` 里，JVM 单测换成内存实现。`writePermissions` 改为失败时抛异常；`saveDataItem` 遇到嵌套名时经 `fs.mkdirs` 建父目录。调用方 `ArchiveMaker`、`SnapshotCreator`、`ArchiveRestorer.prepareRestore`、`InstanceStore`（预检那一行）、`InstanceSlot`、`ArchiveItemAdapter`（锁定时写清单、高级恢复对话框读共享 APK，后者本来就在 IO 线程）都已切换。删去没有调用方的 `createPermissionTask`、`getPredictTotalSize`、`hasDataItem`、`getDataItem`。未做：`ArchivedApp` 的 `dataItemsReader` / `extraItemReader` 在 `group/**`，本轮不归我改，仍调保留下来的无 `fs` 重载 `readDataItems(names, path)` / `readDataItem(name, path)`。这两个重载仍走 `java.io.File`：应用进程读不到分组目录时，存档列表里数据项描述为空、额外项目被跳过；制作快照和恢复预检不受影响。需要 `group` 的负责人把这两个 reader 换成带 `fs` 的版本，再删掉这两个重载。测试：`MetadataWriteTest` 改用 `MemoryArchiveFs`，路径只存在于假文件系统里，`java.io.File` 访问不到；原 6 条的语义保留，新增 `metadata written and validated only through the file system`（写入描述、权限和待提交清单后，经 `RestorePreflight.prepare` 预检通过）和共享 APK 描述的读取。待真机：把分组路径设到 `/data/local/tmp/...`，制作并恢复一次。需求已补：AS-16（快照元数据只经 `IFileSystem` 读写，存档列表的两个 reader 写明不在范围），`MetadataWriteTest` 已标验收（agent:spec-writer，2026-11-07）。

**落地（续）**（agent:followup-fixer，2026-11-07）：`ArchivedApp` 的 `dataItemsReader` / `extraItemReader` 改为接收 `IFileSystem`，`loadArchives` 把调用方传入的 `fs` 交给它们，走 `MetaInfoHelper.readDataItems(fs, …)` / `readDataItem(fs, …)`；随后删去 `MetaInfoHelper` 里两个不带文件系统的重载和不再使用的 `java.io.File` import。`fs` 本来就由调用方在 IO 线程取得（`AppDataRepository` 的进程级作用域、`ArchiveManager.reloadArchives` 的 `Dispatchers.IO`），没有新增取 `fileSystem` 的地方。行为：数据项描述缺失时仍跳过（`readDataItemSafe`），额外项目描述读不到时仍只跳过该键。测试：`ArchivedAppLoadTest` 新增 `descriptorsAreReadThroughTheFileSystemOnly`（清单、数据项描述和额外项目描述只存在于 `MemoryArchiveFs`，用默认 reader 加载后数据项与额外项目齐全），原有用例的替身 lambda 改为三参数。待真机：同上一段，分组路径放到应用进程读不到的目录后看存档列表的数据项描述。

## r03-2 应用在非主用户（如系统分身 `userId = 999`）安装且包含 split APK 时，备份打包的每个 `.apk` 在恢复时均被当作独立应用安装而失败

状态：收窄。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:126-127`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:215-220`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:44-46`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:83-105`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:112-124`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/ApksUtil.kt:18-29`
- 触发条件：在多用户/工作资料/国产 ROM 应用分身（如 `userId = 10` 或 `999`）下，为包含 split APK 的应用制作快照后，在应用未安装或版本变化需要安装 APK 时执行恢复；或该应用在主用户下未安装、仅安装在子用户下时执行快照与恢复。
- 影响：
  1. `ApkInstaller.listApkFiles`（`:112-124`）把 `fs.fileType(dir) == 1` 硬编码为目录判断，但 `IFileType.TYPE_DIR = 1`、`IFileType.TYPE_FILE = 0` 是接口常量，更关键的是它递归收集解压临时目录下的全部 `*.apk`，而在 `ApkInstaller.installApks`（`:90-105`）中：`listApkFiles` 按 `fs.listDir(tempDir)` 的文件系统返回顺序排列，不保证 `base.apk` 排在第一位，而 `PackageManagerDelegate.installApks`（`237-238`）把下标 `0` 命名为 `"base"`、其余命名为 `"split_$index"`（虽然 `pm install-write` 仅用名字作区分，但若 `listDir` 包含非本次安装包或子目录残留就会混入）。
  2. 更严重的缺陷在 `ArchiveMaker` 与 `ApksUtil` 的字段不一致：`ArchiveMaker.kt:126-127` 读取 `applicationInfo.publicSourceDir` 与 `applicationInfo.splitPublicSourceDirs` 计算摘要并传给 `compressMultiple`（`:187, 215`），而 `ApksUtil.calculateInstalledApkSize`（`ApksUtil.kt:21, 25`）读取的却是 `appInfo.sourceDir` 与 `appInfo.splitSourceDirs`。在某些 ROM 或特定框架构造的 `ApplicationInfo`（如未填充 `publicSourceDir` 或 `splitPublicSourceDirs` 的跨用户查询结果）中，`publicSourceDir` 可能为 `null` 或与 `sourceDir` 不一致：`installedApks` 会变成 `[null]`，`fileSystem.md5(null)` 失败使 `apkDigest == null`，勾选 APK 时在 `ArchiveMaker.kt:189` 直接抛出 `IOException("APK digest unavailable: null")` 导致快照失败。
  3. 此外，`ApkInstaller.kt:44-46` 先调 `fs.createTempFile("apk-", ".tmp")` 在应用缓存目录创建临时文件，再通过 `fs.delete(tempDir)` 和 `fs.mkdirs(tempDir)` 改成同名目录，但从不检查 `delete` 与 `mkdirs` 的返回值；一旦删除或建目录失败，后续解压会写向普通文件或失败，且若前一次崩溃遗留同名目录会导致文件混入。
- 修复方向：`ArchiveMaker` 与 `ApksUtil` 统一使用同一 helper 提取已安装 APK 路径列表（`publicSourceDir ?: sourceDir`、`splitPublicSourceDirs ?: splitSourceDirs`）；`ApkInstaller` 直接创建带随机 UUID 的唯一空目录并校验 `mkdirs` 成功，`listApkFiles` 使用 `IFileType.TYPE_DIR` 常量并将 `base.apk` 稳定排在首位。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 收窄 | 不成立的部分：第一，标题称「每个 `.apk` 在恢复时均被当作独立应用安装而失败」不实，`ApkInstaller.kt:100-104` 在 `apkFiles.size > 1` 时调用 `appManager.installApks(apkFiles, userId)`，`PackageManagerDelegate.kt:224-263` 通过同一次 `install-create` 会话的 `install-write` 与 `install-commit` 一次性安装全部 split APK；第二，`PackageManagerDelegate.kt:140-155` 在 Root 服务内调 `mPackageManagerHidden.getApplicationInfoAsUser(packageName, flags, userId)`，Android 框架对各用户均将 `publicSourceDir` 与 `splitPublicSourceDirs` 赋值为 `sourceDir` 与 `splitSourceDirs`；第三，`ZstdDecompressor.kt:41, 91-100` 与 `TarDecompressor.kt:103, 129-138` 均先解压到兄弟目录 `.extract-<uuid>` 再经 `publishExtractedDirectory`（`ExtractPublish.kt:26-49`）移走并删除旧 `tempDir`，不会写向普通文件或混入历史残留。成立的部分：`ArchiveMaker.kt:126-127, 186` 读 `publicSourceDir`/`splitPublicSourceDirs`，而 `ApksUtil.kt:21, 25`、`AppInfo.kt:144-145` 与 `PackageManagerDelegate.kt:121-123` 读 `sourceDir`/`splitSourceDirs`，两处字段来源不一致；`ApkInstaller.kt:44-46` 先建临时文件再跨进程 `delete` 和 `mkdirs` 属于多余操作，且 `ApkInstaller.kt:114, 120` 硬编码字面量 `1` 而非 `IFileType.TYPE_DIR`、未对 `apkFiles` 做稳定排序。建议级别改为 P3：多用户下恢复并不会把 split APK 当独立应用逐个安装，解压也有原子目录替换保护，仅存字段入口不一致与代码卫生问题。 |

**方案**

- 在 `app/src/main/java/tiiehenry/android/app/snapshot/utils/ApksUtil.kt` 新增 `installedApkPaths(appInfo: ApplicationInfo): List<String>`，主包取 `appInfo.publicSourceDir ?: appInfo.sourceDir`，split 取 `(appInfo.splitPublicSourceDirs ?: appInfo.splitSourceDirs).orEmpty()`，`ApksUtil.calculateInstalledApkSize`、`ArchiveMaker.makeSnapshot`（`:126-127, 186`）与 `AppInfo.isModernModules`（`:144-145`）统一调用该函数。
- 在 `app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ApkInstaller.kt:44-46, 112-124` 中，将 `listApkFiles` 改为使用 `IFileType.TYPE_DIR` 常量，收集后按 `base.apk` 优先、其余按文件名升序稳定排序。
- 守住不变量：已安装 APK 的大小计算、内容摘要计算与打包列表始终基于同一组路径序列。
- 验证：在 `app/src/test/java/tiiehenry/android/app/snapshot/utils/` 新增单测，覆盖仅设置 `sourceDir`/`splitSourceDirs` 或仅设置 `publicSourceDir`/`splitPublicSourceDirs` 时 `ApksUtil.installedApkPaths` 与大小计算结果一致，并验证 `listApkFiles` 排序结果。

**落地**（agent:archive-fixer，2026-11-07）：新增 `ApksUtil.installedApkPaths`，主包取 `publicSourceDir ?: sourceDir`，split 取 `splitPublicSourceDirs ?: splitSourceDirs`。`calculateInstalledApkSize`、`ArchiveMaker`（摘要、打包列表、取扩展名用第一项）和 `AppInfo.isModernModules` 都改用它。`ApkInstaller` 的临时目录改为 `cacheDir/apk-<uuid>`，并检查 `mkdirs` 的返回值，不再先建临时文件再删掉改成目录；`listApkFiles` 改用 `IFileType.TYPE_DIR`；安装前按 `installOrder` 排序（`base.apk` 在前，其余按文件名）。冗余的 `ArchivedApks.java` 删除，APK 目录统一由 `SharedApks.dir` 用 `DIR_NAME` 拼出，得到的字符串与原来相同（`{packageDir}/apks/{versionCode}`）。测试：新增 `InstalledApkPathsTest` 4 条，覆盖两组字段、两组字段各缺一种时结果一致，以及安装顺序。

## r03-3 `DataRestorer.restoreData` 在新安装或重装应用后数据目录尚未创建时，`fs.getGid(targetDir)` 返回 `-1` 导致外部数据、OBB 与媒体目录每次恢复必败

状态：收窄。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:49-55`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:82-116`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/compressors/zstd/ZstdDecompressor.kt:79-101`、`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:227-232`
- 触发条件：
  1. 目标设备上的应用虽已安装（或刚由 `ApkInstaller` 安装完 APK），但从未启动过，此时系统尚未在 `/data/media/{u}/Android/data/{pkg}`、`Android/obb/{pkg}` 或 `Android/media/{pkg}` 下创建包目录；用户恢复包含 `data`、`obb` 或 `media` 的快照。
  2. 或者恢复前目标目录虽存在，但 `targetDir` 为 `/data/media/{u}/Android/{data,obb,media}/{pkg}`，解压完成后 `DataRestorer` 读取 `gid` 与还原 SELinux 上下文。
- 影响：
  1. 在解压前（`DataRestorer.kt:49`），`val pathContext = fs.getFileSecurityContext(targetDir).orEmpty()` 在 `targetDir` 尚不存在时因 `Os.lstat` 抛 `ENOENT`（`FileSystemHandler.kt:267-271`）返回空串 `""`。解压完成后（`:108-111`），因 `pathContext.isEmpty()`，跳过了 `setFileSecurityContext`，导致新创建的 `/data/user/{u}/{pkg}`、`/data/user_de/{u}/{pkg}` 或 `/data/media/{u}/Android/data/{pkg}` 整棵目录树保留着 `tar` 解压时的临时上下文（如 Root 服务的上下文或父目录默认上下文），而非应用私有数据所需的 `u:object_r:app_data_file:s0:c...`，在 Enforcing 模式的 Android 上应用启动即因 SELinux `avc: denied` 无法读写自身数据而崩溃！
  2. 对 `data`、`obb`、`media` 三项，`DataRestorer.kt:95-106` 虽然在解压生成 `targetDir` 之后调用 `gid = fs.getGid(targetDir)`，但 `ZstdDecompressor` / `TarDecompressor` 是先在父目录创建 `.pkg.extract-<uuid>` 再 `move(scratch.temp, targetDir)`，新目录的属组是 Root 解压进程创建的 `0`（root），而不是 Android 外部存储所需的 `ext_data_rw` / `ext_obb_rw` / `media_rw`（或原目录属组）！因为原 `targetDir` 已经被 `publishExtractedDirectory` 删除替换，此時 `fs.getGid(targetDir)` 读到的是刚由 `mkdirs(scratch.temp)` 创建的目录本身的 gid（`0`），随后 `fs.chownRecursive(targetDir, uid, 0)` 把整个外部数据/OBB/媒体目录的属组全部改成了 `0`（root）！
- 修复方向：
  1. 在解压替换 `targetDir` **之前**先读取原 `targetDir` 的 `gid`（若 `targetDir` 存在）；若 `targetDir` 在解压前不存在（如卸载后首次恢复了 APK，或从未创建过外部目录），应在解压后或安装后通过 `restorecon -R`（或从已存在的父目录/系统默认规则推导）恢复正确的 SELinux 上下文与外部存储属组，绝不能在 `publishExtractedDirectory` 覆盖原目录之后再去 `stat(targetDir)` 读取 `gid`（那时读到的只是新建临时目录的 root gid）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 收窄 | 不成立的部分：第一，标题称 `fs.getGid(targetDir)` 返回 `-1` 导致恢复必败不成立，因为 `DataRestorer.kt:100` 是在 `decompressor.decompress`（`:82-90`）将 `scratch.temp` 发布为 `targetDir` 之后才调用 `fs.getGid(targetDir)`，此时 `targetDir` 已存在，`Os.stat`（`FileSystemHandler.kt:227-232`）不会返回 `-1`；第二，影响第 1 点中 `/data/user/{u}/{pkg}` 与 `/data/user_de/{u}/{pkg}` 在 `ApkInstaller` 安装 APK 时已由系统 `installd` 创建，不会在解压前缺失；第三，`FileSystemImpl.kt:231` 打包了 `.` 且 `FileSystemHandler.kt:366` 以 root 执行 `tar -xpf`，解压后 `scratch.temp` 的 `gid` 会被设为归档内记录的源设备 `.` 目录 `gid`（仅在 tar 未覆盖顶层目录时才是 `0`），而非恒为 `0`。成立的部分：对安装后尚未首次启动而未生成的 `/data/media/{u}/Android/{data,obb,media}/{pkg}`，`DataRestorer.kt:49` 在解压前调 `getFileSecurityContext(targetDir)` 会因 `ENOENT`（`FileSystemHandler.kt:267-271`）得到空串并在 `:108-111` 跳过 `setFileSecurityContext`；且 `DataRestorer.kt:100` 在 `publishExtractedDirectory`（`ExtractPublish.kt:26-49`，由 `ZstdDecompressor.kt:91-100` 和 `TarDecompressor.kt:129-138` 调用）删掉目标设备原 `targetDir` 之后才读取 `getGid(targetDir)`，丢失了目标设备原有的外部存储目录 `gid`。建议级别改为 P2：内部数据目录 `/data/user` 与 `/data/user_de` 在安装 APK 后已存在，问题集中在外部存储 `data`/`obb`/`media` 目录在解压前不存在或跨设备属组不同时的属组与 SELinux 上下文恢复。 |

**方案**

- 修改 `app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt`：将 `restoreData` 中读取原目录 `gid` 与 `pathContext` 的逻辑移到 `decompressor.decompress` 之前；若 `targetDir` 尚不存在（`fs.fileType(targetDir) == IFileType.TYPE_NONE`），在 `fs.mkdirs(parentDir)` 之后回退读取 `parentDir`（即 `/data/media/{u}/Android/{data,obb,media}`）的 `gid` 与 `getFileSecurityContext(parentDir)`。
- 抽取出纯函数 `internal fun resolveTargetOwnershipAndContext(isExternalMediaItem: Boolean, uid: Int, targetExists: Boolean, targetGid: () -> Int, parentGid: () -> Int, targetContext: () -> String, parentContext: () -> String)`，供 `DataRestorer.restoreData` 调用。
- 守住不变量：`publishExtractedDirectory` 替换 `targetDir` 之前必须捕获目标设备上的有效 `gid` 与 SELinux 上下文；当 `targetDir` 尚未创建时，从已存在的父目录继承属组与上下文，不读取解压后由归档带入的 `gid` 且不跳过 `setFileSecurityContext`。
- 验证：在 `app/src/test/java/tiiehenry/android/app/snapshot/archive/restore/` 下新增单测，覆盖「`targetDir` 已存在时取 `targetDir` 的 `gid` 与上下文」与「`targetDir` 不存在时回退取 `parentDir` 的 `gid` 与上下文」两种情形。

**落地**（agent:archive-fixer，2026-11-07）：只改 app 侧，未动 `IFileSystem` 和 provider。`DataRestorer.restoreData` 在 `mkdirs(parentDir)` 之后、解压之前，经纯函数 `resolveRestoreOwnership` 取属组和 SELinux 标签：外部 `data`/`obb`/`media` 的目标已存在时取目标自己的，不存在时取父目录 `/data/media/{u}/Android/{data,obb,media}` 的；内部 `user`/`user_de` 属组仍用应用 uid，目标不存在时不重标。父目录 `/data/user/{u}` 是系统标签，不能拿来回退，这一点与方案的写法不同。另外，读不到属组（`gid < 0`）时改为在解压前报失败，不再先覆盖数据再报错。测试：新增 `RestoreOwnershipTest` 3 条（外部目标已存在、外部目标缺失回退父目录、内部目标不读父目录）。待真机：应用安装后从未启动、外部目录还不存在时恢复含 `data`/`obb`/`media` 的快照，用 `ls -lZd` 确认包目录的属组和标签与系统新建的一致（尤其 Android 11 以后标签是否带应用的 MLS 类别）；若不一致，要改成在 provider 侧调用 `restorecon` 或让系统先建目录。需求已补：AS-17（.1 覆盖前取属组与标签，`RestoreOwnershipTest` 已标验收；.2 读不到属组时解压前失败，标为人工验证，agent:spec-writer 以代码阅读核对，2026-11-07）。

## r03-4 高级恢复未勾选 `apk` 但应用版本不同时，`restorePermissions` 写入了最新快照恢复记录，导致尚未恢复的数据项被「自上次恢复以来」批量恢复永久跳过

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt:409-418`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/RestoreRecordWriter.kt:8-16`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/batch/GroupBatchRestorePlanner.kt:100-104`
- 触发条件：用户在存档页打开某应用的最新快照，进入「高级恢复」（`restoreAdvanced` -> `restoreArchiveWithSelectedTypes`），仅勾选部分非核心项（例如只勾选 `media`、某一个额外项目，而不勾选 `user`、`user_de`、`data`）；随后对该分组执行范围选为「自上次恢复以来」（`SINCE_LAST_RESTORE`）的分组批量恢复。
- 影响：`restoreArchiveWithSelectedTypes`（`ArchiveRestorer.kt:409-412`）无条件传入 `recordRestore = true`，调用 `RestoreRecordWriter.onRestoreSuccess(archivedApp, archiveItem)` 将该快照的 `makeTime` 写入 `RestoreRecordStore`。而 `GroupBatchRestorePlanner.needsRestoreSinceLast`（`:100-104`）仅判断 `latest.metaInfo.makeTime > record.archiveMakeTime`。结果用户只是通过高级恢复提取了该快照里的一个额外文件或 `media`，系统就把整份最新快照标记为「已完整恢复」；之后执行「自上次恢复以来」批量恢复时，该应用会被直接判定为无需恢复而跳过，未恢复的 `user`、`user_de`、`data` 与 APK 不会再被批量恢复覆盖。
- 修复方向：仅当高级恢复勾选的 `selectedTypes` 覆盖了该快照声明的全部数据项与额外项时才将 `recordRestore` 置为 `true`（或将部分恢复单独标记，使 `needsRestoreSinceLast` 不因局部提取而跳过整包恢复）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | 核对 `ArchiveRestorer.kt:409-418` 与 `:656-663` 确认：`restoreArchiveWithSelectedTypes` 在 `restoreItems` 返回 `true` 后无条件调用 `completeRestore(recordRestore = true, writeRecord = { RestoreRecordWriter.onRestoreSuccess(archivedApp, archiveItem) })`（甚至不依赖标题提到的 `restorePermissions` 是否为真，`completeRestore` 总是先执行 `writeRecord()`）。`RestoreRecordWriter.kt:8-16` 将 `archiveItem.metaInfo.makeTime` 写入 `RestoreRecordStore`，随后 `GroupBatchRestorePlanner.needsRestoreSinceLast`（`GroupBatchRestorePlanner.kt:100-104`）比较 `latest.metaInfo.makeTime > record.archiveMakeTime` 得到 `false`，导致仅恢复了单个数据项或额外项的应用被「自上次恢复以来」批量恢复跳过。 |

**方案**

- 在 `app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt` 新增纯函数 `internal fun coversAllSnapshotItems(metaInfo: MetaInfo, selectedTypes: Set<String>, needInstallApk: Boolean): Boolean`，计算该快照应恢复的全部项集合（`metaInfo.dataItems` 除 `apk.json` 外的普通项名、`metaInfo.extraItems` 的键去掉 `.json` 后缀，以及 `needInstallApk` 为真时的 `apk`），仅当 `selectedTypes.containsAll(required)` 时返回 `true`。
- 将 `ArchiveRestorer.restoreArchiveWithSelectedTypes`（`:409-412`）传给 `completeRestore` 的 `recordRestore = true` 改为 `recordRestore = coversAllSnapshotItems(archiveItem.metaInfo, selectedTypes, needInstallApk)`。
- 守住不变量：`RestoreRecordStore` 中的恢复记录只代表整份快照的数据项与额外项已全部应用到设备，局部提取不会把快照标记为已完整恢复。
- 验证：在 `app/src/test/java/tiiehenry/android/app/snapshot/archive/restore/RestoreCompletionOrderTest.kt` 新增单测，验证高级恢复仅选子集时 `coversAllSnapshotItems` 为 `false`、`completeRestore` 不写恢复记录，`GroupBatchRestorePlanner.needsRestoreSinceLast` 仍返回 `true`；全选时返回 `true` 并写入记录。

**落地**（agent:archive-fixer，2026-11-07）：按方案新增 `coversAllSnapshotItems(metaInfo, selectedTypes, apkRequired)`，`restoreArchiveWithSelectedTypes` 传给 `completeRestore` 的 `recordRestore` 改用它。第三个参数没有用方案里的 `needInstallApk`：标题场景是「未勾 APK、已安装版本不同」，此时 `needInstallApk` 为假，会漏判。改为不论是否勾选 APK，都先算出已安装 APK 是否与快照一致（`installedApkMatches`），`needInstallApk = needRestoreApk && !installedApkMatches`，`apkRequired = !installedApkMatches`。其余恢复流程没有动。测试：`RestoreCompletionOrderTest` 新增 `advanced restore of a subset does not write the record`、`advanced restore of every item writes the record`（含 APK 需要与不需要两种情况）。需求已补：AS-03.4（高级恢复只取部分项时不写恢复记录），`RestoreCompletionOrderTest` 已标验收（agent:spec-writer，2026-11-07）。

## r03-5 保留策略开启「最大保留版本数」与「同版本最低保留数」时，阶段一直接按总快照数截断，无视同版本最低保留数与额外保留规则

状态：收窄。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/RetentionPolicyExecutor.kt:102-116`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/RetentionPolicyExecutor.kt:138-186`、`app/src/main/java/tiiehenry/android/app/snapshot/config/ShotConfig.java:19-25`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/app/AppConfigFragment.kt:198-216`
- 触发条件：
  1. 用户在保留策略中勾选「最大保留版本数」（`maxVersionCount = M`，文案为 `retention_max_versions`「最大保留版本数 / Max versions to keep」），同时勾选「同版本最低保留」（`minSameVersionCount = K`）或「同版本额外保留」；某应用在最新版 `v2` 下连续制作了 `M` 份快照，在旧版 `v1` 下有 1 份快照。
  2. 或者用户在应用单独配置页开启了「快照选项」的单独控制（`appConfig.shotConfig.enabled = true`），但将「保留策略」Tab 的单独控制开关关闭（`appConfig.shotConfig.versionRetention.enabled = false`），期望保留策略回退使用分组默认配置；反之，关闭了「快照选项」单独控制，却开启了「保留策略」单独控制。
- 影响：
  1. 条件 A（`RetentionPolicyExecutor.kt:139-151`）名为「最大保留版本数」（`maxVersionCount`），实现却没有按 `versionCode` 分组统计不同版本数，而是直接对扁平的 `unlockedArchives` 执行 `unlockedArchives.drop(effectiveMax)` 加入 `toDelete`；随后的条件 B+C（`:169-185`）只在 `unlockedArchives.filter { it !in toDelete }` 的剩余快照上运行。因此只要新版本 `v2` 制作了 `M` 份快照，旧版本 `v1` 的所有快照在条件 A 就被全部标记删除，条件 B「同版本最低保留 K 个」对旧版本完全不起作用；反之，若只有一个版本但制作了超过 `M` 份快照，即使设了 `minSameVersionCount + extraRetentionCount > M`，也会被条件 A 提前砍到只剩 `M` 份。
  2. 当某份旧快照损坏导致 `metaInfo.packageInfo` 为 `null` 时，`RetentionPolicyExecutor.kt:173` 与 `:198` 的 `it.metaInfo.packageInfo.versionCode` 直接抛出 `NullPointerException`，使整个应用的保留策略执行中断失败（`:92`）。
- 修复方向：明确条件 A「最大保留版本数」是按不同 `versionCode` 保留最近 `M` 个版本（先按 `versionCode` 降序/最新时间排序保留前 `M` 个版本组，再在每个保留的版本组内应用条件 B+C 的 `totalRetentionPerVersion` 与过期时间），并对 `it.metaInfo.packageInfo` 做空安全过滤；补齐 `RetentionPolicyExecutor.analyzeArchivesToDelete` 的单元测试。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 收窄 | 成立的部分：`RetentionPolicyExecutor.kt:139-151` 的条件 A（`strings.xml:410` 文案「最大保留版本数 / Max versions to keep」）未按 `versionCode` 分组统计版本数，而是对扁平列表执行 `unlockedArchives.drop(effectiveMax)`，导致条件 B+C（`:169-212`）只能在截断后的剩余快照上运行，新版制作 `M` 份快照后会把旧版快照全部删空，单版本下 `minSameVersionCount + extraRetentionCount > M` 也会被条件 A 截断到 `M` 份。不成立的部分：第一，触发条件 2 中 `AppConfigFragment.kt:126-128, 210` 与 `VersionRetentionManager.kt:73, 107` 为「保留策略」Tab 提供独立的 `versionRetention.enabled` 开关，`resolveRetentionConfig`（`RetentionPolicyExecutor.kt:107-115`）直接按 `appRetention.enabled` 判断是否回退到 `groupConfig.shotConfig.getVersionRetentionConfig()`，配置回退统一化亦已由 [架构审查 r05-8](../2026-11-06-architecture/r05-snapshot-domain.md) 与 [架构加固第二期](../../plans/2026-11-arch-hardening.md) 第 6 批覆盖；第二，影响第 2 点中 `ArchivedApp.loadArchives`（`ArchivedApp.kt:82-113`）在 `:86` 读取 `packageInfo.packageName` 时已在 `try/catch` 中过滤掉 `packageInfo == null` 的损坏清单，运行时不会进入 `ArchiveManager.getSortedArchives(item)`（`RetentionPolicyExecutor.kt:125`）。 |

**方案**

- 修改 `app/src/main/java/tiiehenry/android/app/snapshot/archive/manage/RetentionPolicyExecutor.kt` 的 `analyzeArchivesToDelete`（`:121-215`）：先过滤掉 `metaInfo.packageInfo == null` 的项，将 `unlockedArchives` 按 `metaInfo.packageInfo.versionCode` 分组（由于 `unlockedArchives` 已按 `makeTime` 降序，`LinkedHashMap` 的键顺序即各版本最新快照的时间降序）。
- 当 `config.isMaxVersionCountEnabled` 为真时，保留前 `maxVersionCount` 个版本组，将其余版本组的全部未锁定快照加入 `toDelete`；随后在保留下来的版本组内应用条件 B+C（`totalRetentionPerVersion` 截断与额外保留过期检查）。
- 守住不变量：「最大保留版本数 `M`」限制的是不同 `versionCode` 的版本组数，「同版本最低保留 `K` + 额外保留 `E`」限制的是每个保留版本组内的未锁定快照数，已锁定快照始终不删且不占未锁定配额。
- 验证：在 `app/src/test/java/tiiehenry/android/app/snapshot/archive/manage/` 新增 `RetentionPolicyExecutorTest`，覆盖「多版本 `v2` 有 `M` 份时 `v1` 仍保留并受 `K` 约束」「单版本 `K + E > M` 时保留 `K + E` 份」与「额外保留过期删除但不低于 `K`」三类场景。

**落地**（agent:archive-fixer，2026-11-07）：`analyzeArchivesToDelete` 改为调用纯函数 `selectArchivesToDelete(sortedArchives, config, now)`。先滤掉已锁定和 `packageInfo == null` 的快照，再按 `versionCode` 分组，组的先后按各组最新快照时间；条件 A 保留前 `maxVersionCount` 个版本组，其余组的快照全部删除；条件 B、C 只在保留下来的版本组里执行（截断到 K + E，超出 K 的部分过期即删）。旧实现里没有用到的 `formatDays` 和过期检查里的 `extraCount` 随之删除。行为变化：「最大保留版本数」从「最多保留 M 份未锁定快照」改为「最多保留 M 个版本」，单版本多份快照不再被它截断。测试：新增 `RetentionPolicyExecutorTest` 6 条，覆盖方案的三类场景，以及「最大版本数整组删除」「锁定快照不占版本数」「无包信息的快照不动」。需求已补：AS-15（保留策略按版本分组），`RetentionPolicyExecutorTest` 已标验收（agent:spec-writer，2026-11-07）。

## r03-6 勾选 APK 的快照直接向正式 `apks/{versionCode}/` 写入载荷与描述文件，中途失败或取消时不清理且 `MetaInfoHelper` 大小统计漏算共享 APK 与额外项

状态：成立。

**观察**（作者：agent:r03-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:181-233`、`app/src/main/java/tiiehenry/android/app/snapshot/archive/MetaInfoHelper.kt:267-352`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:179-193`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:336-338`
- 触发条件：
  1. 制作勾选了 `apk` 的快照时，其他普通数据项全部写入临时目录 `.snapshot-<uuid>.pending`，唯独 APK 任务直接将压缩目标路径设为正式共享目录 `apks/{versionCode}/{size}-{digest}.tar.zst`（`ArchiveMaker.kt:192`），且在任务完成回调 `onDone` 时立即将 `{size}-{digest}.json` 写入正式 `apks/{versionCode}/`（`:228, 575`）；随后后续某个数据项（如 `user`）压缩失败或用户取消快照。
  2. 调用 `MetaInfoHelper.getTotalSize`、`getPredictTotalSize`、`hasDataItem` 或 `getDataItem`（`MetaInfoHelper.kt:272-352`）查询含 `apk.json` 或额外项目的存档。
- 影响：
  1. 当后续数据项失败或快照被取消时，`SnapshotCreator` 的 `failAndAbort`（`:180`）和 `finally`（`:337`）只删除 `snapshotTasks.dir`（即 `.snapshot-<uuid>.pending`），而不会回滚或清理刚才写入 `apks/{versionCode}/` 的共享 APK 载荷与描述文件（哪怕该版本还没有任何一份成功提交的快照引用它）。若失败发生在 APK 正在写入中途（未走完 `ZstdCompressor` 的 `catch` 删除，如进程被杀），残留在 `apks/{versionCode}/` 的半截文件与描述文件将一直占用空间，直到下一次同版本快照或删除其他快照触发 `cleanupArchivedApks`。
  2. `MetaInfoHelper.getTotalSize` 与 `getPredictTotalSize`（`:272-306`）仅用 `readDataItems(metaInfo.dataItems, archiveDir)` 在快照子目录内查找 `metaInfo.dataItems`：由于 `apk.json` 实际存储在 `apks/{versionCode}/{stem}.json` 而不在 `archiveDir` 内，`readDataItemSafe("apk.json", archiveDir)` 恒返回 `null`；同时 `metaInfo.extraItems` 也未被计入。因此这些辅助方法计算出的存档大小恒漏掉共享 APK 与全部额外项目，`hasDataItem(metaInfo, "apk", archiveDir)` 与 `getDataItem(metaInfo, "apk", archiveDir)` 也恒返回 `false` / `null`。
- 修复方向：APK 压缩任务同样先写入 `.snapshot-<uuid>.pending` 临时目录，在 `commitSnapshot` 的 `publish` 阶段再移动至 `apks/{versionCode}/`（若目标尚不存在），使取消或失败时随 `pending` 目录一并清理；修正或清理 `MetaInfoHelper` 中未解析共享 APK 与额外项目的辅助查询方法。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v03-verifier | 成立 | 核对 `ArchiveMaker.kt:181-233, 575` 与 `SnapshotCreator.kt:179-193, 231-233, 336-338`（及 `InstanceStore.kt:239`）确认：APK 压缩任务直接向 `apks/{versionCode}/{size}-{digest}.tar.zst` 写入并在 `onDone` 时立即把 `{size}-{digest}.json` 写进 `apks/{versionCode}/`，后续数据项失败或取消时只删 `.snapshot-<uuid>.pending`，未被引用的共享 APK 残留不清理（[架构审查 r05-6](../2026-11-06-architecture/r05-snapshot-domain.md) 现象曾顺带提及「APK 压缩包直接写进共享 `apks/`，不经 pending」，但方案与 [架构加固第二期](../../plans/2026-11-arch-hardening.md) 未包含该项修复）。同时核对 `MetaInfoHelper.kt:272-352` 与全仓调用点 `GroupBatchArchiver.kt:311`：`getTotalSize` 只调 `readDataItems(metaInfo.dataItems, archiveDir)`，因 `apk.json` 实际位于 `apks/{versionCode}/{stem}.json` 且未读取 `metaInfo.extraItems`，导致分组统计的存档总大小漏算共享 APK 与额外项目；`getPredictTotalSize`、`hasDataItem`、`getDataItem` 在全仓已无调用方。 |

**方案**

- 修改 `ArchiveMaker.kt:181-233` 与提交阶段（`SnapshotCreator.kt:270-283`、`InstanceStore.kt:216-232`）：当需要新打包 APK 时，先将 `{stem}.tar.zst` 与 `{stem}.json` 写入 `archiveDir`（`.snapshot-<uuid>.pending`），或在快照中止/失败的 `finally` 中对本次新建的 `versionCode` + `stem` 调用 `cleanupArchivedApks` 级别的磁盘引用检查，无快照和实例引用时立即清理。
- 修改 `MetaInfoHelper.getTotalSize`（`MetaInfoHelper.kt:272-285`）与 `GroupBatchArchiver.showGroupStatistics`（`GroupBatchArchiver.kt:310-313`）：直接汇总已加载的 `archive.dataItems`、`archive.extraItems.keys` 以及（若 `metaInfo.dataItems` 含 `apk.json`）`readSharedApkDataItem(archive.metaInfo, app.packageDir)` 的 `targetSize`（同一分组内相同 `versionCode` + `stem` 的共享 APK 按包去重计入一次），并删除 `MetaInfoHelper` 中已无调用方的 `getPredictTotalSize`、`hasDataItem`、`getDataItem`。
- 守住不变量：未成功发布的快照不在 `apks/{versionCode}/` 留下无引用的孤立载荷，存档大小统计覆盖普通数据项、额外项与共享 APK。
- 验证：在 `app/src/test/java/tiiehenry/android/app/snapshot/archive/` 下新增单测，验证包含 `apk.json` 与 `extraItems` 时总大小计算结果正确，且快照在第二个任务失败中止后不残留无引用的共享 APK 文件。

**落地**（agent:archive-fixer，2026-11-07）：方案的两种做法都用上了。第一，暂存：需要新打包的 APK 压缩到 pending 目录下的 `.apk-staging/`，描述文件也写在那里；`SnapshotTasks` 带上 `stagedApk`。元数据任务在写待提交清单之前调用 `publishStagedSharedApk`：先移载荷、后移描述文件，替换同 stem 的旧文件，再删掉暂存目录。因此载荷任务失败或取消时，APK 随 pending 目录一起删除。原来在压缩前删除同名旧载荷的那一步移到了这里，制作失败时不会先删掉一份可能还在同步中的载荷。第二，回收：APK 已移进 `apks/` 之后、发布之前失败（预检失败、写清单失败、在预检或发布前取消），`SnapshotCreator` 的 `finally` 先删 pending 目录，再调用 `ArchiveManager.discardUnpublishedSharedApk`。它和删除存档共用 `deleteSharedApkIfUnreferenced`，磁盘上的快照或实例仍引用时保留。大小统计：新增 `MetaInfoHelper.storedSize(archives, sharedApkOf)`，按已加载的数据项、额外项目，加上每个 `{包}/{versionCode}/{stem}` 只算一次的共享 APK；`GroupBatchArchiver.showGroupStatistics` 改用它；`getTotalSize` 等四个旧方法删除。未做：`InstanceStore.backup` 的 `finally` 没接 `discardUnpublishedSharedApk`（本轮只能改它的释放顺序）。实例备份在载荷阶段失败时已由暂存兜住，只剩「APK 已移入、实例预检或发布失败」这一小段窗口会留下无引用 APK，等下次删除同版本快照时回收。测试：新增 `SharedApkStagingTest` 5 条（后续任务失败时 `apks/` 不留东西、发布替换旧描述并删暂存目录、发布后失败且无引用时回收、有已发布快照引用时保留、无新 APK 时不动）和 `StoredSizeTest` 2 条。需求已补：AS-02.3（新 APK 先暂存，未发布时回收无引用 APK；实例备份的窗口写明），`SharedApkStagingTest` 已标验收（agent:spec-writer，2026-11-07）。

**落地（续）**（agent:followup-fixer，2026-11-07）：`InstanceStore.backup` 记下 `tasks.stagedApk`，`finally` 在删 pending 目录、丢弃未发布的 `.committing` 并对账之后，未发布时调用 `ArchiveManager.discardUnpublishedSharedApk`，与 `SnapshotCreator` 共用同一回收。顺序上放在对账之后：对账没删掉的 `.committing` 目录里没有正式清单，`InstanceCatalog.referencesApk` 读不到清单时按「仍引用」处理，APK 会保留到下次对账或删除同版本快照时再回收，不会误删。测试：`SharedApkStagingTest` 新增 `failed instance backup keeps the APK while its committing slot remains and reclaims it after`。`InstanceStore` 本身依赖 `SnapshotApp`，没有 JVM 用例覆盖 `finally` 的调用。
