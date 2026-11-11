# 项目全量审查（2026-11-06）

状态：执行中。范围：按当前工作区代码（基于 `3c9e672` 及工作区已落地的架构加固改动）分八路全量审查各模块实现、边界条件、错误处理、并发、生命周期、权限、持久化与兼容性。负责：agent:main。

同日已完成 [架构审查](../2026-11-06-architecture/README.md)（r01–r11）并立 [架构加固第二期](../../plans/2026-11-arch-hardening.md)；更早有 [2026-10-24 分路审查](../2026-10-24/review-2026-10-24.md)。本轮按代码目录划分为互不重叠的 8 路，重点排查具体实现中的真实缺陷、行为回归、边界遗漏与未覆盖的失败路径。上游 GNU tar（`io-tar/src/main/jni/tar`）和 `zstd-jni` 不在范围内。

## 分路

| 路 | 主题 | 范围 | 文件 |
|---|---|---|---|
| r01 | 契约、系统接口与原生层 | `api/src`、`instance-sdk/src`、`hiddenapi/src`、`systemapi/src`、`io-nativefs/src`、`io-tar`（JNI 与构建脚本，不含上游 GNU tar）、`io-zstd/src/main/kotlin` | [r01-contracts-native.md](r01-contracts-native.md) |
| r02 | Provider：Root 服务、命令与文件系统管线 | `provider/src/main`、`provider/src/test`、`provider/src/androidTest`（`appmanager`、`service`、`root`、`filesystem`、`nota`） | [r02-provider.md](r02-provider.md) |
| r03 | 快照制作、恢复与存档管理 | `app/.../snapshot/archive`（`make`、`restore`、`manage`、`bean`、`SharedApks`、`MetaInfoHelper`、`ArchiveNames`）及对应测试 | [r03-archive-core.md](r03-archive-core.md) |
| r04 | 固定实例与外部控制面 | `app/.../snapshot/instance`、`app/.../snapshot/external`、`app/src/main/AndroidManifest.xml` 及对应测试与布局 | [r04-instance-external.md](r04-instance-external.md) |
| r05 | 配置、分组模型与应用元数据 | `app/.../snapshot/config`、`app/.../snapshot/group`、`app/.../snapshot/app`、`app/.../snapshot/glide` 及对应测试 | [r05-config-group.md](r05-config-group.md) |
| r06 | 仓库状态、工具类与公共 UI | `app/.../snapshot/repository`、`app/.../snapshot/utils`、`app/.../snapshot/ui`、`SnapshotApp.kt`、`SnapshotViewModel.kt`、`SingletonViewModelFactory.kt` 及对应测试 | [r06-repository-state.md](r06-repository-state.md) |
| r07 | 主壳、时间线、应用页与设置关于页 | `MainActivity.kt`、`main/timeline`、`main/apps`、`main/selectapp`、`main/settings`（含 `about/`）及对应测试与资源 | [r07-timeline-apps-settings.md](r07-timeline-apps-settings.md) |
| r08 | 存档页、制作恢复编排与批处理 | `main/launch`（`makearchive`、`batch`、`popup`、`config`、`group`、`groupset`、`groupsort`、`addgroup`、`app`、`exception` 及根下文件）及对应测试 | [r08-launch-batch.md](r08-launch-batch.md) |

## 汇总

44 条问题全部完成一轮独立核对（核对人 `agent:v01-verifier` 至 `agent:v08-verifier`）：成立 29 条、收窄 13 条、不成立 2 条（r02-4、r02-5）。生产代码未在本次审查中修改。

| 路 | 条数 | 成立 | 收窄 | 不成立 | 已知 | 重复 |
|---|---:|---:|---:|---:|---:|---:|
| r01 契约、系统接口与原生层 | 5 | 2 | 3 | 0 | 0 | 0 |
| r02 Provider 模块 | 5 | 3 | 0 | 2 | 0 | 0 |
| r03 快照制作、恢复与存档管理 | 6 | 3 | 3 | 0 | 0 | 0 |
| r04 固定实例与外部控制面 | 6 | 6 | 0 | 0 | 0 | 0 |
| r05 配置、分组模型与应用元数据 | 5 | 3 | 2 | 0 | 0 | 0 |
| r06 仓库状态、工具类与公共 UI | 5 | 1 | 4 | 0 | 0 | 0 |
| r07 主壳、时间线、应用页与设置关于页 | 6 | 6 | 0 | 0 | 0 | 0 |
| r08 存档页、制作恢复编排与批处理 | 6 | 5 | 1 | 0 | 0 | 0 |
| 合计 | 44 | 29 | 13 | 2 | 0 | 0 |

核对人建议调级的有：r01-1（P1→P2）、r01-2（P2→P3）、r01-3（P2→P3）、r03-1（P1→P2）、r03-2（P1→P3）、r03-3（P1→P2）、r04-2（P1→P2）、r06-1（P1→P2）、r06-2（P1→P2）。下方按调整后的风险级别排序。

### P1：高危（会导致进程崩溃、丢失配置/快照数据、绕过跨组锁或异步丢写）

| 编号 | 判定 | 问题与影响 |
|---|---|---|
| r02-1 | 成立 | `SsaidManagementHandler.getSettingsState` 每次调用新建并启动一个永不 `quit` 的 `HandlerThread("ssaid_handler")`，`insertSettingLocked` 只改内存并延迟 200ms 异步写盘，`setPackageSsaidAsUser` 在落盘前立即返回 `true`；200ms 内连续调用会用独立 `SettingsState` 互相覆盖 `settings_ssaid.xml` |
| r04-1 | 成立 | `McpInstanceServer` 为每个客户端连接启动无异常捕获的裸 `Thread`，在 Bearer 令牌校验前执行 Socket 读写；任何本机进程连上 `127.0.0.1:47331` 后断连或 10s 超时都会抛未捕获 `IOException`，触发 Android 默认 `UncaughtExceptionHandler` 直接杀死应用进程 |
| r05-1 | 成立 | `ArchivedApp.loadArchives` 与 `SnapGroup.loadApps` 用最新快照 `meta-info.json` 里的 `packageName` 覆盖 `ArchivedApp.appInfo`（且使已安装应用的 `appInfo.packageInfo` 恒为 `null`），当清单包名与目录名不一致时会绕过 `PackageOpGuard` 的 `appOpKey` 跨组互斥，并让快照、实例和锁定操作串包 |
| r06-3 | 收窄 | `FileSystemImpl.listDir` 在目录不可读或远端失败时返回空列表而非 `null`，`discoverGroupSetMembers` 将其当作空目录处理，导致 `refreshGroupSet` 等路径把分组集内所有已登记子分组从 `GlobalConfig.groups` 中误注销并清空其 MMKV |
| r06-4 | 收窄 | `PackageDirTransfer.isCompletePackageDir` 只要目标目录非空就视为已完整迁移；`collectRelativeTree` 忽略 `TYPE_OTHER` / `TYPE_NONE`（含异常回退值）且仍置 `listed = true`，存在残留空壳被当成已迁移或漏拷后删源的风险 |

**落地（agent:main，2026-11-07）**：上表 5 条 P1 与 P2 中的 r02-2、r02-3、r04-3、r04-4、r04-5、r07-3、r08-4 已改代码，由 agent:provider-fixer（r02）、agent:instance-fixer（r04）、agent:meta-pkg-fixer（r05-1）、agent:repo-fixer（r06-3、r06-4）、agent:mainthread-fixer（r07-3、r08-4，连同架构审查 r04-2）并行实施，各条小节末尾有落地记录。合并后 `assembleDebug` 通过，`:provider` 82 个、`:app` 400 个单测全部通过。真机验收都还没做；新行为对应的需求条目待用户确认后再补，建议文本写在各条落地记录里。

### P2：中危（功能失效、主线程重连断言崩溃、并发竞态、恢复/保留策略偏差）

| 编号 | 判定 | 问题与影响 |
|---|---|---|
| r01-1 | 收窄 | `SettingsStateApi26` 与 `SettingsStateApi31` 在新文件或空文件上初始化时 `mVersion` 保持 `-1`，写回退回旧编码，且空文件无 `.fallback` 时 `SettingsStateApi31` 直接抛 `IllegalStateException` |
| r02-2 | 成立 | `AppManagerImpl.getInstalledAppInfosCached` 无锁暴露可变 `appInfos` 引用（并发遍历可抛 `ConcurrentModificationException`），且 `getInstalledPackages` 忽略 `flags` 并无条件重拉全机所有用户的包与标签 |
| r02-3 | 成立 | `FileCompressor.detectAlgorithm` 只将 `.apk` 判为 TAR、默认返回 `ALGORITHM_ZSTD`，未记录算法的 `.tar` 归档回退检测时会被送入 `ZstdDecompressor` 报帧头错误（且 `item.algorithm` 为 `null` 时 `.ifEmpty` 抛 NPE） |
| r03-1 | 成立 | `MetaInfoHelper` 写清单与读写数据项描述文件直接走 `java.io.File` 而非 `IFileSystem`，分组目录在非 FUSE 的 root 目录或缺少存储权限时备份与预检失败 |
| r03-3 | 收窄 | 外部 `data`/`obb`/`media` 目录在应用首次启动前不存在，解压前 `getFileSecurityContext` 读到空串跳过 `chcon`；且 `DataRestorer` 在 `publishExtractedDirectory` 替换目录后才调 `getGid(targetDir)`，读到的是 Root 新建目录的 `gid = 0` 而非原目录属组 |
| r03-4 | 成立 | `ArchiveRestorer.restoreArchiveWithSelectedTypes` 无条件写恢复记录，高级恢复只勾选部分项（如 `media`）也会把最新快照记入 `RestoreRecordStore`，导致后续「自上次恢复以来」批量恢复跳过该应用尚未恢复的其余项 |
| r03-5 | 收窄 | `RetentionPolicyExecutor` 条件 A「最大保留版本数」未按 `versionCode` 分组而是直接截断扁平的 `unlockedArchives`，导致旧版本快照被新版挤掉或单版本保留数被截断 |
| r04-2 | 成立 | `InstanceConfirmations.ask` 未检查 `POST_NOTIFICATIONS` 权限（`targetSdk = 36` 未声明该权限时通知静默丢弃）且后台 `startActivity` 被 BAL 拦截时不抛异常仍返回 `true`；同时 `InstanceGateway.operation` 不推进 10 分钟确认超时，轮询方会挂起在 `CONFIRM_REQUIRED` 达 24 小时 |
| r04-3 | 成立 | `InstanceGateway.bind` 在 `PackageOpGuard` 锁外读取 `current` 并校验 `ownsInstance` 后再调 `worker.edit` 全量写回，并发绑定或编辑会互相覆盖，且 `bindInstance` 允许空 `externalId` 返回成功 |
| r04-4 | 成立 | `InstanceSheet.runOp` 在 `detached = false`（新建、更新、编辑、删除）时于主线程构造 `InstanceStore` 并立即求值 `fileSystem`，服务需重连时触发 `FileSystemProviderImpl` 主线程 `check` 崩溃 |
| r04-5 | 成立 | `InstanceStore.backup` 在 `publishCommit` 之前已将 `.committing` 内的清单改名为 `meta-info.json`；新建实例若 `publishCommit` 失败抛错，`finally` 的 `reconcileDetailed` 会将未发布的 `.committing` 转正为正式实例 |
| r05-2 | 成立 | `GroupConfig.fromJson` 未兜底显式为 `null` 的嵌套字段；且 `refreshGroup` 替换 `SnapGroup` 实例后 `GroupActionsController` 闭包仍持旧实例，`GroupConfigFragment` 点保存会用旧 `groupConfigData` 覆盖刚在分组设置里改过的 `group.json` |
| r05-3 | 收窄 | `AddGroupBottomSheet` 与 `GroupSettingFragment` 在 `users` 异步返回晚于选目录时会把从 `group.json` 读出的 `userId` 重置为 0（另有 `addAppsToGroup` 硬编码 `userId = 0` 与 `AppIconUtils` 线程问题，与 r06-1、r06-2 互指） |
| r05-4 | 成立 | `AppInfoModelLoader` 与 `AppTagHelper` 仅以 `packageName` 为缓存键（不区分 `userId`、版本或分组图标变化），且 `AppTagHelper.appTagsCache` 为非线程安全 `LinkedHashMap`，被后台协程与主线程并发读写 |
| r06-1 | 收窄 | `AppIconUtils.loadAndSaveAppIcon` 在后台线程连续调用线程要求互斥的 `Glide.clearDiskCache()` 与 `Glide.clearMemory()`，必抛 `IllegalArgumentException`（被内部 catch 吞掉）且每次写图标无差别清空全局磁盘缓存 |
| r06-2 | 成立 | `AppDataRepository.addAppsToGroup` 创建空包目录时不检查 `fileSystem.mkdirs(packageDir)` 返回值即记为 `Added`，且向 `loadAndSaveAppIcon` 硬编码传 `userId = 0` |
| r06-5 | 收窄 | `AppStatusHelper.getPackageStatus` 用 `!=` 比较 `versionCode` 导致应用升级后或 `getPackageInfo` 失败时被误标为 `CAN_UPDATE`；`SnapshotCreator` 与 `InstanceStore` 在释放 `PackageOpGuard` 后才调用 `releasePackageAfterSnapshot` 存在解冻竞态 |
| r07-1 | 成立 | `AppsFragment` 与 `SelectAppFragment.newInstance` 的 `filterIgnoredApps` 均为 `false`，「忽略应用」在应用页和选应用页完全不生效；且从设置返回不刷新过滤、`IgnoreAppsFragment` 不观察 `appsList` |
| r07-2 | 成立 | `AppsItemPopupMenu.showJoinGroupPicker` 只从 `archiveList` 过滤 `GroupCard`，而分组集折叠时不发射 `GroupCard`，导致折叠分组集内的所有分组无法从应用页「加入」 |
| r07-3 | 成立 | `TimelineBatchOperator.batchExport` 在主线程求值 `fileSystem`（重连时崩溃），二次导出到同一目录因 `overwrite = false` 必败并报「暂无成功」，导出后不清多选，且删除/导出完成框未绑「成功项/失败项」回调、删除失败数按存档累加 |
| r07-4 | 成立 | `TimelineViewModel.requery` 并发查询无取消或代际号；`chip_custom` 已选中时再次点击无法重开日期选择器，取消选择器会误重置为 7 天；`TimelineAdapter.setMultiSelectMode(false)` 清空 `expandedIds` 却不刷新展开视图 |
| r07-5 | 成立 | 切 Tab 重建时 `AppsListComponent` 把搜索框和系统/用户图标重置为默认外观但 `AppsViewModel` 保留旧过滤条件；`bindCatalog` 在后台线程无代际校验调用 `setAppsMap`；`SelectAppAdapter` 多选下再次长按任意行会退出多选并清空已选 |
| r08-1 | 成立 | `GroupSortBottomSheet` 在分组集展开时仍允许直接交换顶层 `SortableItem.Root`，导致集内 `Member` 子行错位并在点击收起时按旧下标越界崩溃或覆写其他项 |
| r08-2 | 成立 | 分组卡片长按 `btnMove` 进入自定义拖拽排序后隐藏原工具栏并显示 `btnConfirm`，但全仓未给 `btnConfirm` 绑定点击事件，点击打勾无反应、无法退出排序模式 |
| r08-3 | 成立 | `ShotOptionsManager` 与 `ActionConfigManager` 在控件监听中直接原地修改 `group.config` 与 `AppConfigManager` 缓存中的配置对象，未点保存关闭弹窗后改动仍在内存生效并会在后续操作中被顺带写盘 |
| r08-4 | 成立 | `GroupItemAdapter` 与 `ArchiveItemPopupMenu` 五处删档与重载入口在 `LauncherViewModel.viewModelScope`（主线程）直接调用 `ArchiveManager`，阻塞主线程且在文件服务需重连时触发主线程断言崩溃 |
| r08-5 | 成立 | `SnapshotCreator` 在 `publish` 已将快照正式落盘后仍在 `afterCommit` 执行取消检查与卸载抛错，触发时会跳过版本保留策略与备份告警，并将已落盘的快照报告为失败 |

### P3：低危与可维护性

| 编号 | 判定 | 问题与影响 |
|---|---|---|
| r01-2 | 成立 | `IServiceClient.onServiceConnected` 在 `onConnected` / `linkDeath` 前提前赋值 `client`，且 `waitFetch` 超时分支只查 `isBinderUsable` 不查 `isDeliverable` 与代际号 |
| r01-3 | 收窄 | `NativeFileSystem.getUid`/`getGid` 在 JNI 层使用跟随符号链接的 `stat` 并把 `0xFFFFFFFF` 强转为 `-1`（当前全仓 0 调用） |
| r01-4 | 收窄 | `io-tar/jni.cpp` 在 `fork()` 后用 `getppid() == 1` 检测父进程死亡，在 Magisk/KernelSU 等 subreaper 环境下不成立；`createExclusiveTemp` 未前置拒绝末尾 `/` |
| r01-5 | 成立 | `UserInfoHide` 作为 `appsList` 的 `Map` 键定义为可变普通 `class` 且未实现 `equals`/`hashCode`/`toString` |
| r03-2 | 收窄 | `ArchiveMaker` 与 `ApksUtil` 对 `publicSourceDir`/`sourceDir` 读取不一致，`ApkInstaller` 建临时目录未检查返回值且存在冗余类型常量 |
| r03-6 | 成立 | 勾选 APK 的快照直接向正式 `apks/{versionCode}/` 写入载荷与描述文件，后续任务失败或取消时不清理新增无引用 APK；`MetaInfoHelper.getTotalSize` 漏算共享 APK 与 `extraItems` |
| r04-6 | 成立 | `InstanceConfirmActivity` 点击确认后未把网关操作状态更新为 `running`，且配置变更重建时泄漏 `ItemProgressDialog` 并因 `peek(id) == null` 直接关闭页面 |
| r05-5 | 收窄 | `GroupSetConfig.load()` 在 MMKV 已有 `KEY_ACCENT_COLOR` 时跳过解析 `groupset.json` 的 `accentColor`，外部同步修改或清空颜色后不生效；`ArchiveRoot` 与 `GlobalConfig.groups` 缺少对含逗号 ID 的前置 `require` |
| r07-6 | 成立 | `MainActivity.scope` 在 `onDestroy` 未取消、从设置授权文件权限返回无 `onResume` 复检且 `savedInstanceState != null` 时跳过权限检查；`TimelineGrouping` 与 `TimelineHeatmapView` 硬编码中文日期格式；`TimelineBatchOperator.showSuccessAppsDialog` 显示内部 UUID `key.groupId` 而非分组名 |
| r08-6 | 收窄 | `ExtraItemsManager` 与 `ExtraItemEditBottomSheet` 将文件选择器 `rootPath` 硬编码为 `Download` 目录，且 `FilePickerBottomSheet.navigateUp` 用字符串长度限制向上返回（尾斜杠下无法退回根路径） |

## 真机验收（2026-11-07）

（作者：agent:device-verifier，2026-11-07）

设备：Redmi K60 Ultra（23078RKD5C），Android 16，KernelSU。被测构建：提交 `afe7520` 的调试包。原装 1.3.0 是可调试版本，versionCode 同为 6，签名摘要一致（`91c78d78…b71d`），用 `adb install -r` 覆盖安装，用户的 MMKV 哈希在安装前后一致。安装前把本应用私有数据备份到电脑 `/tmp/verify-apk/snapshot-app-backup-{ce,de}.tgz`。toybox `tar` 只认最后一个 `-C`，一条命令带两个 `-C` 会把 `user_de` 打包两次、漏掉 `user`（含 MMKV），所以 CE 和 DE 分成了两个包。

测试对象是手工构建的 `tiiehenry.snapshot.verify.dummy`（`hasCode=false`），内部数据含 300 MB 随机大文件，外部 `files` 两个文件；测试分组 `dvgroup` 建在 `/sdcard/AppSnapshotVerify/group`。

验收做到第 5 项中途就停了。12:33:46 至 12:34:07 的 logcat 里有 `deviceId=5`（真实触摸屏）的触摸，adb 注入的事件是 `deviceId=-1`：有人在同时操作这台手机。这些真人触摸在用户自己的 `snaptest` 分组里给 Alook 浏览器做了一份快照 `AsyncStudio/snaptest/alook.browser/20261107_123403_428`（12:34:02 长按，12:34:03 点菜单「快照」）。保留策略日志为「没有需要删除的存档」，没有删除旧快照。为了不和真人操作冲突，后续界面操作全部停止。

| 项 | 结果 | 依据 |
|---|---|---|
| 1 启动、Root 绑定、应用页加载（AS-10） | 通过 | `:root:0` 进程起来，应用页列出全部已安装应用；logcat 里唯一的 FATAL 来自 `com.baidu.input`，与本应用无关 |
| 2 快照与 FIFO（r03-1） | 通过 | `data`、`user`、`user_de` 三个 `.tar.zst` 非空，md5 与描述文件一致，解压后 6 个文件哈希与原数据一致；`meta-info.json` 可解析，`apk.json` 指向 `apks/1/` |
| 3 改数据后恢复（r01-1、r08-2、AS-17） | 通过，有新缺陷 | 内容复原，多出的 `junk.txt` 被删；`files`、`shared_prefs` 的属主、`app_data_file:s0:c116,c257,c512,c768` 标签和外部目录 `10372:1078` 与恢复前一致；但 `cache`、`code_cache` 的属组被改，见下方第一条缺陷 |
| 4 卸载后恢复（r08-1） | 通过 | 日志 `AppManagerImpl: installApk`，走 `/system/bin/cmd package install`；应用装回（新 uid 10382），数据哈希一致，属主和 MLS 类别换成新 uid 的（`c126,…`） |
| 5 Root 服务被杀后的操作（r04-2、r08-4、r07-3、AS-12） | 部分通过 | 两次 `kill -9` 掉 `:root:0` 之后切换锁定（锁和解锁各一次），都没有崩溃，Root 服务自动重连，`meta-info.json` 可解析；删除和两次导出没做（停止）；发现第二条缺陷 |
| 6 恢复中强制取消（AS-07） | 未做 | 已停止 |
| 7 额外项目允许域（AS-06） | 未做 | 已停止 |
| 8 包名一致性（AS-08） | 未做 | 已停止 |
| 9 MCP（AS-21） | 未做 | 已停止；没有动外部控制开关 |
| 10 SSAID（r02-1、AS-03） | 未做 | 已停止；`kill` 前 `ps -T` 里 `ssaid_handler` 只有 1 个线程。测试应用不跑代码，快照的 `ssaidState` 是 `none`，要测写回需要在测试快照副本的清单里填一个 SSAID |

发现的缺陷（未建问题编号，交给负责汇总的人分配）：

- **恢复把 cache 目录的属组改成应用 gid。** 原来是 `drwxrws--x 10372 20372 cache`（`u0_a372_cache`），恢复后变成 `10372 10372`，`code_cache` 也一样；卸载后恢复同样如此。tar 里记录的属组是对的，但 `chownRecursive(path, uid, gid)` 把整棵树统一 chown 成了 uid:uid。目录带 setgid，之后新建的缓存文件都会继承应用 gid，不再计入系统的缓存配额统计。复现：给有 `cache` 目录的应用做快照，再恢复，然后对比 `ls -ln /data/user/0/<pkg>`。
- **Root 服务断开期间，存档页把已安装应用显示为未安装，单击会走恢复。** `AppStatusHelper.isAppInstalled` 吞掉 `AppManagerImpl.isInstalled` 的异常（`Root service not connected`）并返回 false。用户分组里的应用全部显示红色感叹号，名称退回包名。Root 重连、点分组刷新之后仍然这样，切一次底栏 Tab 才恢复。`GroupItemAdapter.handleItemClick` 对「未安装」直接调用 `performArchiveRestore(UNINSTALLED_GRID)`，在这段时间里单击用户应用，会拿最新快照覆盖正在使用的应用数据。另外 `isInstalled` 在主线程里 `runBlocking`（栈里是 `main` 线程）。复现：`su -c kill -9 $(pidof tiiehenry.android.app.snapshot:root:0)` 后立刻回到存档页。
- **应用格子靠近屏幕底部时，长按菜单被裁掉。** 菜单不向上翻，存档列表只露出半行或完全看不到，例如 `dvgroup` 在列表末尾时，较早的快照点不到。截图：`/tmp/verify-dummy/shots/popup-with-archive.png`。

现场遗留：测试应用已卸载，`/data/local/tmp` 下的临时文件已删，调试版 AppSnapShotor 保留安装。测试分组 `dvgroup` 和 `/sdcard/AppSnapshotVerify/`（604 MB）还在：删除分组要在应用里操作，等手机空闲时到存档页 `dvgroup` 的设置里删除分组，再执行 `rm -rf /sdcard/AppSnapshotVerify`。本应用私有数据没有异常，没有用备份回滚。

**落地：缓存目录属组（agent:device-defect-fixer，2026-11-07）**：`DataRestorer.restoreData` 在整棵树 `chownRecursive(targetDir, uid, gid)` 成功之后，对内部项（`user`、`user_de`）的直接子目录 `cache`、`code_cache`（`fileType` 为目录才做，符号链接跳过）再递归 chown 成 `uid:cacheGid`；失败计入这一项的错误。缓存属组由纯函数 `cacheAppGid` 按 `UserHandle.getCacheAppGid` 计算（appId 不在 10000–19999 时返回 -1，不改），要改哪些目录由 `cacheDirOwnership` 给出；外部项和 `resolveRestoreOwnership` 不变。没有采用「保留恢复前的属组」：恢复前目录可能不存在（卸载后恢复），计算值在两种情况下都对。需求 AS-33，测试 `RestoreOwnershipTest` 新增 3 个用例。真机待复验：恢复后 `ls -ln /data/user/0/<pkg>` 里 `cache`、`code_cache` 是 `10372 20372` 且仍带 setgid（`chown` 对目录不清 setgid，按内核行为推断，未实测）。

**落地：Root 断开时的安装状态（agent:device-defect-fixer，2026-11-07）**：

- `AppManagerImpl.isInstalled` 不再经 `safeCall(..., false)`，直接调 `rootService().isInstalled`，未连接或调用失败时抛错（`IPackageManager.isInstalled` 的 Javadoc 写明）；`IAppManager` 接口签名不变，测试 fake 不用改。`AppStatusHelper` 新增 `InstallState`（已安装、未安装、未知）和 `installState(...)`，`PackageStatus` 新增 `UNKNOWN`，存档页格子显示灰色问号 `ic_status_unknown`。`isAppInstalled` 保留为「确认已安装」，所以快照按钮、分组批量存档在状态未知时照旧不做。
- 单击格子改在 `viewModelScope` 里切到 IO 线程查 `installState`（未连接时会等绑定），按 `gridClickAction` 决定：已安装就启动，确认未安装才 `performArchiveRestore(UNINSTALLED_GRID)`，未知只提示 `group_install_state_unknown`。分组批量恢复的「未安装」范围改用 `countsAsInstalledForRestoreScope`，状态未知不计入。`ArchiveRestorer` 两个入口和 `InstanceStore.requireInstalled` 直接调 `isInstalled`，现在 Root 断开时抛错中止，不再把已安装应用当成未安装去装 APK。`releasePackageAfterSnapshot` 在状态未知时照常尝试解冻、失败保留挂起记录，原来会直接 `markReleased` 丢掉记录。
- 刷新：推测「点分组刷新后仍错」的原因是分组卡片的指纹在 IO 线程算（那时会等到 Root 连上，得到「已安装」），和断开前一样，外层 `DiffUtil` 判定没变化，不重新 bind，内层格子一直留着主线程上算出的错误状态；名称则被 `AppInfo.label` 的 `lazy` 缓存成了包名。现在 `GroupItemAdapter.submitApps` 发现未知角标就在 IO 线程每 1.5 秒查一次，最多 3 次，查到后 `refreshStatuses` 重取整组；分组刷新按钮先 `refreshItemStatuses` 再重载；`AppInfo.label` 只缓存查到的结果，`AppCellSnapshot` 加了名称字段，名称变化也会重新 bind。没有改 `IServiceClient` 加连接成功的回调。
- 主线程：单击路径已移到 IO 线程。格子角标、名称和长按菜单的按钮启用仍在主线程查（已连接时是一次同步 Binder 调用，未连接时 `RootServiceAwait` 在主线程立即抛错，不阻塞）。要全部移走，需要把状态放进 IO 线程里算好的快照，并让恢复、卸载后的 `updateCurrent` 也走后台，改动面跨仓库加载和分组网格，这次没有做。分组批量恢复对话框统计范围时也仍在主线程查。2026-11-07 由 agent:appinfo-fixer 随 [架构审查 r04-6](../2026-11-06-architecture/r04-app-state.md) 收掉：格子、名称、长按菜单按钮和批量恢复统计都改读后台发布的 `ArchivedApp.runtime`，恢复后的刷新也走后台（AS-34.4）。
- 需求 AS-34；测试 `InstallStateTest`（3 个用例）、`MetadataReadsPropagateTest` 新增 `isInstalled` 的源码扫描。真机待复验：`kill -9` 掉 `:root:0` 后回到存档页，格子显示灰色问号而不是红色感叹号，单击提示无法确认、不恢复，几秒内自动恢复成绿色勾号和系统名称；点分组刷新也能恢复。

**落地：长按菜单被裁（agent:device-defect-fixer，2026-11-07）**：原因是 `PopupWindow` 的高度为 `WRAP_CONTENT` 时 `showAsDropDown` 不知道菜单多高，不会向上翻；布局里给 `RecyclerView` 写的 `android:maxHeight` 也不生效。`ArchiveItemPopupMenu` 现在在显示前按锚点在可见区域里的上下空间测量内容高度，交给纯函数 `placePopup`：下方放得下就向下，否则朝空间较大的一侧；那一侧也放不下时给快照列表设固定高度（不低于 56dp），列表在菜单里滚动。向上时给 `showAsDropDown` 传负的 `yoff` 并设定菜单高度；快照列表异步重载完再 `reposition`（`PopupWindow.update`）。需求 AS-35；测试 `PopupPlacementTest`（4 个用例）。真机待复验：`dvgroup` 在列表末尾时长按，菜单向上弹出，最早的快照能点到；快照很多时列表可滚动。

### 第二轮（d1318b1）

（作者：agent:device-verifier，2026-11-07）

被测构建是提交 `d1318b1` 的调试包，签名和 versionCode（6）与已装版本一致，用 `adb install -r` 覆盖安装；安装前把本应用私有数据分 CE、DE 两包备份到 `/tmp/verify-apk/r2/`，MMKV 哈希在安装前后一致。测试应用这次装了两个版本：v1（8 KB），以及带 150 MB 资源的 v2（用来测 APK 摘要缓存）；内部数据含大文件（50 MB 到 1200 MB），`cache` 和 DE 侧都放了文件。每个大步骤前都检查了 logcat，15:08 以后没有出现真实触摸事件（非 `deviceId=-1`）。

| 项 | 结果 | 依据 |
|---|---|---|
| 杀 Root 后锁定、解锁 | 通过 | 每次操作前都 `kill -9` 掉 `:root:0`，都没有崩溃；清单仍含 `apkDigest`、`ssaidState`、`permissionsState` 和 `formatVersion: 1`，目录里没有 `.tmp`、`.bak` |
| 杀 Root 后时间线删除 | 通过，有新缺陷 | 删除没有崩溃，共享 APK 也正确回收；但删错了快照，见缺陷 2 |
| 杀 Root 后时间线导出两次到同一目录（AS-12） | 通过，有疑似缺陷 | 两次都成功，第二次覆盖了改坏的 `data.json`，载荷 md5 与原快照一致；导出内容没有 `apks/`，见缺陷 7 |
| 恢复中强制取消（AS-07） | 部分通过 | 改写阶段强制取消后立即结束，结果为失败，详情写「已替换：data；未替换：user, user_de」，与磁盘一致，之后再次恢复成功；预检阶段取消约 2.9 秒才停（缺陷 6）；恢复中切深色模式两次里崩溃一次（缺陷 4） |
| 额外项目允许域（AS-06） | 通过 | 配置页 `/data/system` 不能保存，提示「不在允许范围」；把清单里的目标改成 `/data/local/tmp/as06` 后恢复，失败并提示，路径没有被创建，应用数据不变；共享存储上的正常额外项目能恢复 |
| 包名一致性（AS-08） | AS-08.1 通过 | 日志 `Archive 20261107_170000_002 package=com.example.verify.other differs from directory …, skipped`，菜单里没有这份快照；被跳过后界面上选不到它，AS-08.2 无法从界面触发 |
| MCP（AS-21） | 通过 | 开启后显示「正在监听 127.0.0.1:47331」；`adb forward` 后建空连接保持 15 秒再断开，应用进程不变，没有崩溃日志。关闭后令牌哈希已变，清理时按备份还原了 `external_instance_access` 两个 MMKV 文件 |
| SSAID（r02-1、AS-03） | 部分通过，有新缺陷 | 测试应用不跑代码，所以在快照副本的清单里填了 `ssaid`。恢复后 `settings_ssaid.xml` 的 mtime 在恢复完成前就更新了，`ssaid_handler` 线程只有 1 个；但写出的文件属主和权限不对，见缺陷 5 |
| AS-33 cache 属组 | 通过 | 原地恢复和卸载后恢复（新 uid 10384）后，CE、DE 的 `cache`、`code_cache` 都是 `uid:20000+appId`，带 setgid，缓存文件属组也对；连故意改坏的属组也被修正 |
| AS-34 安装状态未知 | 部分通过 | 断开期间重绑格子会显示灰色问号；单击时等到 Root 重连查到已安装，就去启动应用；Root 持续 25 秒连不上时，提示「Root 服务未连接，无法确认应用是否已安装，未执行恢复」；短暂断开后 1 秒内自动变回绿勾。点分组刷新能否恢复没能单独验证：那次 Root 卡在缺陷 1 里 |
| AS-35 长按菜单向上 | 通过 | `dvgroup` 在屏幕底部时长按，菜单向上弹出，五份快照都能点到 |
| 锁定后清单字段 | 通过 | 同第一行 |
| APK 摘要缓存 | 通过 | 150 MB APK 首次快照的 md5 用了 458 ms；之后的快照从读缓存到开始压缩只隔 6 ms。第二次快照仍有一次约 465 ms 的 md5，那是复用已有 APK 载荷前的校验（`payloadReusable`） |
| 快照中强制取消（AS-25） | 部分通过 | 批量存档在压缩阶段强制取消，约 0.2 秒结束（`stopTar` 在 41 ms 内），没有残留 `libtar-cli.so` 和 `.snapshot-*.pending`；压缩完成后正在算 md5 时取消，约 3 秒才停（缺陷 6）；取消后提示仍是「全部归档完成」（缺陷 8） |
| 压缩中杀 Root | 通过 | 任务报 `ArchiveFailedException` 并结束，测试应用已解除挂起，没有残留 tar 进程和 `.pending`，进度框可以关闭，Root 自动重启 |
| AS-36 只经安装状态查询重绑 | 通过 | 杀 Root 后只切 Tab，日志一次 `bindService start`、`doBind`，一次 `onServiceConnected` |
| 保留策略、时间线删除回收共享 APK | 通过 | 时间线删掉最后一份引用 `apks/2` 的快照后，`apks/2` 被删；保留策略删掉 v1 快照后，`apks/1` 被删（这次保留策略是在缺陷 3 的串组下跑的） |
| 冷启动不在主线程等 `getShell` | 通过 | `SnapShotApp: isRoot true` 打在 tid 26243、26285，主线程是 19351；`am start -W` TotalTime 775 ms |
| 卸载测试应用后应用页进度条 | 通过 | 卸载后约 2 秒内进度条消失，列表正常 |
| 首次拒绝 root | 未做 | 要改 KernelSU 授权，会影响用户 |

发现的缺陷（未建编号，交给汇总的人分配）：

1. **Root 进程在启动握手阶段被杀后，应用再也不会重连。** libsu 刚拉起 `:root:0`、还没回连时把它杀掉一次，之后 `doBind` 不再拉起新进程，每 15 秒报 `Service not connected after timeout`，后来连 `doBind` 都不再调用；点分组刷新也没用，只能强停应用。复现：杀掉 `:root:0`，轮询到新进程出现立即 `kill -9` 一次，然后切 Tab 触发查询。界面一直显示问号，单击只提示不恢复，所以不会误操作数据。
2. **时间线批量删除按内存里的旧锁状态判断，删掉了磁盘上已锁定的快照。** 在存档页长按菜单里把 A 锁上、B 解锁，再去时间线批量删除：A（磁盘上 `locked:true`）被删，B（`locked:false`）被当成锁定跳过。`deleteEntryArchives` 只看 `metaInfo.isLocked`，锁定切换只改了菜单那一份 `ArchiveItem`，时间线用的是 `groupList` 里另一份旧对象，`ArchiveManager.deleteArchive` 也不重读清单。
3. **长按菜单的「快照」用错分组（偶发）。** 15:55:49 日志 `createSnapshot … dir=…/AppSnapshotVerify/group/… group=deb8110`：目录是 dvgroup 的，分组却是用户的 `snaptest`，于是按 `snaptest` 的保留策略（最多 1 个版本）删掉了 dvgroup 里的 v1 快照 `123046_242`。用户目录经全量 `stat` 对比没有变化。重启应用后按同样的步骤（时间线删除、杀 Root 切 Tab、导出后回存档页）试了三次都没复现。`ViewHolder.group` 每次执行时读 `adapter.group`，外层卡片复用时会改指向，怀疑和这个有关。
4. **恢复进行中切深色模式，偶发崩溃。** 栈为 `IllegalArgumentException: You cannot start a load for a destroyed activity`，在 `GroupItemAdapter.loadAppIcon(GroupItemAdapter.kt:165)` 处 `Glide.with`。恢复因此中断：`data` 已替换，`user`、`user_de` 没恢复。中断后 `/data/user/0/.tiiehenry.snapshot.verify.dummy.extract-<uuid>`（324 MB）留在系统数据目录里，重启应用和再次恢复都不会清理。两次里出现一次；没崩的那次恢复做完了，但 Activity 重建后批量进度框和结果框都没了。单纯切深色模式不崩。
5. **SSAID 写回后 `settings_ssaid.xml` 变成 `root:root 0644`。** 同目录系统写的文件都是 `1000:1000 0600`。另外 `<settings version>` 从系统原来的 `-1` 变成 `121`，`tag="null"` 被去掉；其余 76 条内容不变。这样 SSAID 和派生用的 `userkey` 对能读这个 SELinux 类型的进程都可读，`system_server` 也不能原地改写它。复现：恢复一份 `ssaidState: saved` 的快照，然后 `ls -lnZ /data/system/users/0/settings_ssaid.xml`。验收后已用备份把原文件逐字节还原（`0600 1000:1000`）。
6. **整文件 md5 不响应取消。** 恢复预检时取消，当前的 md5（1.2 GB 约 3.8 秒）做完后还会开始下一次 md5，约 2.9 秒才停；快照压缩完成后对载荷算 md5 时取消，也要约 3 秒。
7. **时间线导出不复制共享 APK。** 导出目录里只有快照目录，没有 `apks/`；清单里有 `apk.json`，导出的快照拿到别处会缺 APK 描述项。
8. **批量存档取消后提示「全部归档完成」。** 结果框标题是「已完成」，提示是「全部归档完成」（成功 0、失败 0），而批量恢复取消后显示的是「已中止」。
9. **删除分组（仅删配置）后，分组 MMKV 文件残留。** `files/mmkv/specialCharacter/<md5("group:<id>")>` 和 `.crc` 还在，里面有 rootPath 和恢复记录。

清理：dvgroup 在应用里用「仅删除组」删除（弹窗写的是 `dvgroup[aa7746d]`）；测试应用已卸载；`/sdcard/AppSnapshotVerify`、`Android/snapshot/app_configs/tiiehenry.snapshot.verify.dummy@0`、解压暂存目录、`/data/local/tmp/dv-*` 都已删除；应用停止时按备份还原了 `external_instance_access` 两个 MMKV 文件，并删除了 dvgroup 的 MMKV 文件；`settings_ssaid.xml` 已还原；深色模式回到原来的 `no`。核对：`AsyncStudio` 下全部文件的路径、大小和 mtime 与测试前一致；`snaptest` 的 JSON 和 MMKV 哈希不变；`app_configs` 只有目录 mtime 变化；Alook 快照 `20261107_123403_428` 保留未动。调试版 AppSnapShotor 保留安装，重启后正常连上 Root。

**落地：缺陷 1，Root 进程在启动握手中被杀后不再重连（agent:rebind-fixer，2026-11-07）**：

- libsu 的行为（读 6.0.0 源码，并用 `javap -c` 核对 Gradle 缓存里 `service-6.0.0.aar` 的字节码一致）：`RootServiceManager.createBindTask` 在没有存活的 Root 进程时把这次绑定排进 `pendingTasks`，若「进程在途」标记 `REMOTE_EN_ROUTE` 未置位，就置位并返回拉起任务。这个标记只在 `ServiceReceiver.onReceive` 收到 Root 进程的回连广播、`mgr.connect` 和 `linkToDeath` 都成功后才清除，同时处理排队的绑定。进程在广播前死掉（或广播到达时 `connect` 失败），标记永远留着：之后每次 `bind` 只排队、返回 `null`，不再拉起进程，排队的请求也不会被 `unbind` 移除（`unbind` 只查已连接的记录）。`RootService.stop` 对没有回连的非守护进程直接返回，libsu 没有任何公开 API 清这个标记。已连上的 Root 进程之后死掉不受影响：`onBinderDied` 置空 `mRemote`，标记早已清除，下一次 `bind` 正常拉起，这就是 AS-36 真机通过的那条路。另外，Root 侧进程启动后 10 秒没有客户端回连会自行退出。
- 新代码仍受影响：`dde4369` 之后每次超时作废尝试、下一次调用会重新调 `RootService.bind`，但 libsu 卡在在途状态，只会继续排队，表现与原来相同。
- 「后来连 `doBind` 都不再调用」（推测，旧的 `IServiceClient` 和 `RootServiceAwait` 已删，无法在新代码上复现）：旧代码每次 `await` 都会重新走 `fetchRemote` 到 `doBind`，所以日志里不再出现 `doBind` 说明没有新的调用方了。这期间自动触发查询的只有有次数上限的重试：格子未知角标的复查（`GroupItemAdapter` 的 `STATUS_RECHECK_ATTEMPTS` 为 3 次）和应用页的可见重试（`AppsCatalogUi.MAX_VISIBLE_ATTEMPTS` 为 5 次），用完后只有用户操作才会再查。新代码里每次调用在上一次尝试到期后一定新建尝试并投递 `bind`，`RootServiceBindingTest` 的连续超时用例覆盖这一点。
- 修法（没有反射 libsu 私有字段）：`RootServiceBindings` 不再调 `RootService.bind`，改为调 `RootService.bindOrTask`，自己在 `Shell.EXECUTOR` 上执行返回的拉起任务（与 `RootService.bind` 内部做法相同，执行前确认 `Shell.getShell().isRoot`），并由进程级的 `RootProcessLauncher` 留住最后一次拉起任务。`RootServiceBinding` 记录这次尝试的 `bind` 是否已在主线程执行过；这样的尝试到期仍没有任何回调时，在解绑之后、下一次 `bind` 之前于主线程调注入的 `recover`。`recover` 调 `RootProcessLauncher.restart()`：先在 root shell 里 `kill -9` 名为 `<包名>:root:<用户>` 的进程，再重跑留住的拉起任务。新进程回连后清掉标记并处理全部排队请求，其中已作废尝试的连接被 `RootServiceBinding` 再解绑一次。两个服务通常同时超时，所以 10 秒内的第二次重启请求跳过（`RESTART_INTERVAL_MILLIS`，短于 15 秒的绑定超时，所以同一个服务的每次超时都能重启）。`bind` 还没执行就到期（主线程忙）或 `bind` 抛错不会恢复。
- 改动文件：`provider/.../service/RootServiceBinding.kt`、`RootServiceBindings.kt`（含新的 `RootProcessLauncher`）、`RootServiceBindingTest.kt`（新增 4 个用例：绑定发出后不回调时按「解绑、恢复、再绑定」的顺序执行；连续 3 次超时每次都解绑、恢复并新建绑定，之后排队的旧绑定回连会被再解绑；只在主线程请求过的尝试到期后由下一次请求恢复；`bind` 还没执行就到期不恢复。原有的绑定失败用例补了「不恢复」断言）、新文件 `RootProcessLauncherTest.kt`（3 个用例）。需求 AS-37.4、AS-37.5（`docs/requirements/snapshot-safety.md`），设计见 `docs/architecture/root-service.md`「连接生命周期」，`docs/modules/provider/INDEX.md` 同步。
- 风险：重启依赖 libsu 的进程命名 `<包名>:root:<用户>`，以及 `pidof` 能按这个名字找到进程；名字对不上时不会杀掉旧进程，只重跑拉起任务。慢启动的 Root 进程若恰好在决定恢复之后、`kill` 之前回连，会被杀掉，各连接随即断开，下一次调用重绑，这时可能短暂多出一个没有服务的 Root 进程，它在应用进程退出时随之退出。拉起任务第一次超过 15 秒（例如设备极慢）时，每次超时都会杀掉重来。升级 libsu 时要重看 `RootServiceManager` 的在途标记和 `bindOrTask` 的语义。
- 测试：`:provider:testDebugUnitTest --rerun` 下 `RootServiceBindingTest` 18 个、`RootProcessLauncherTest` 3 个、`RootServiceExceptionsTest` 1 个，全部通过。真机待复验（AS-37.5）：`kill -9` 掉 `:root:0`，轮询 `pidof <包名>:root:0` 到新进程出现立即 `kill -9` 一次，然后切 Tab 触发查询；约 15 秒内日志出现 `got no callback, recovering` 和 `restarting root process`，新的 `:root:0` 出现并连上，格子恢复绿勾，不需要强停应用。

**落地：缺陷 4，解压暂存目录残留（agent:restore-ui-fixer，2026-11-07）**：

- 原因：`TarDecompressor`、`ZstdDecompressor` 把数据目录先解到同级的 `.{包名}.extract-{uuid}`，再经 `publishExtractedDirectory` 换上去，只在任务自己的 `finally` 里删临时目录。解压任务跑在应用进程里，进程被崩溃杀掉时 `finally` 不执行，之后没有任何入口认得这个名字。
- 修法：命名规则收进 `ExtractScratchNames`（`provider/.../filesystem/ExtractPublish.kt`），`leftoverOwner` 只认 `.{包名}.extract-{小写 uuid}`（包名至少两段、每段字母开头）。Root 侧新增 `deleteExtractScratch`（AIDL、`IFileSystem`、`FileSystemImpl`、`SnapshotRootService`、`FileSystemHandler`），先经新的 `RootExtractTargets.requireLeftoverScratch` 校验名字，再按 `moveExtracted` 同一套 `requireEntry` 判断允许域，用 `LinkSafeFiles.deleteRecursively` 删除，不跟随符号链接。app 侧 `ExtractScratchSweeper`：`ArchiveRestorer` 的两个恢复入口在校验用户、包名后（调用方已持有包级锁或全局批处理锁）清本用户 `user`、`user_de`、`Android/data|obb|media` 父目录下本包的残留；`SnapshotApp` 连上 Root 后的一次性任务改为占住全局批处理锁、解冻遗留挂起、再按 `/data/user`、`/data/user_de` 列出的用户全量清扫。删不掉只记日志。
- 没做：`.backup-` 目录不清（两次改名之间它是原数据的唯一副本，见 `ExtractScratchNames` 注释）；额外项目的 `.snapshot-restore-*`、`.snapshot-original-*` 和额外项目目录旁的 `.extract-` 不在固定父目录里，没有清扫入口。
- 需求 AS-38；测试 `ExtractScratchNamesTest`（3 个用例，含 15 个不该匹配的名字和 Root 侧拒绝的路径）、`ExtractScratchSweeperTest`（4 个用例）。真机待复验：恢复大应用时 `am force-stop` 本应用，确认 `/data/user/0/.<包名>.extract-<uuid>` 残留；重启应用等 Root 连上后它消失，日志有 `Deleted leftover extraction directories`；再造一次残留后直接再次恢复同一应用，恢复开始前它被删掉。

**落地：缺陷 4，批量进度框与结果框随 Activity 重建丢失（agent:restore-ui-fixer，2026-11-07）**：

- 原因：分组批量恢复跑在 `LauncherViewModel.viewModelScope`（随 Activity 配置变更保留，所以恢复做完了），但 `GroupItemsProgressDialog` 和结果名单都挂在旧 Activity 上，重建后没有人再显示。时间线批量恢复和导出跑在 `viewLifecycleOwner.lifecycleScope`，切深色模式时协程被取消，按 AS-07.2 做完当前应用就停。
- 修法：新增 `main/launch/batch/BatchProgress.kt`：`BatchProgressStore` 用 `StateFlow` 保存当前批处理的进度、成功与失败名单、停止请求和结束信息，结束后保留到 `consume`；`BatchProgressCenter` 持有进程级作用域（`SupervisorJob + IO`，异常只记日志）。`GroupBatchRestorer` 和 `TimelineBatchOperator` 的批量恢复、批量导出改在这个作用域里跑，只写 store，传给 `ArchiveRestorer` 的是 application context。`BatchProgressHost` 挂在 `MainActivity.onCreate`，`repeatOnLifecycle(STARTED)` 订阅：有状态就建或更新进度框，结束时显示结果，关闭结果框才 `consume`；`onDestroy` 去掉 dismiss 回调再关框，不消费，所以重建后同一个框再出现，后台结束的结果在回到前台时补显示一次。停止按钮经 `requestStop`：第一次普通取消，第二次在恢复里是强制取消，在导出里仍是普通取消。名单里的图标走 `ImageView.loadAppIcon`。
- 没做：分组批量存档（`GroupBatchArchiver`）、时间线批量删除（agent:lock-group-fixer 在改）、单应用快照与恢复（`SnapshotCreator`、`ArchiveRestorer.launchSingleRestore` 的 `ItemProgressDialog`，仍跑在 `LauncherViewModel.viewModelScope`）没有迁过来，结构相同，可以按同样方式接 store。
- 需求 AS-39；测试 `BatchProgressStoreTest`（4 个用例）。真机待复验：分组批量恢复和时间线批量恢复进行中切深色模式，进度框重新出现并继续走，做完显示结果框；恢复中按 Home、做完后回到应用，结果框补显示，关掉后再切深色模式不再出现；时间线导出中途离开时间线页，导出继续。

**落地：缺陷 7，时间线导出不复制共享 APK（agent:restore-ui-fixer，2026-11-07）**：

- 原因：`batchExport` 只把每份快照目录复制到 `{目标}/{分组 id}/{userId}/{包名}/{快照}`，共享 APK 在源包目录的 `apks/` 下，没人复制。现行设计（AS-12、`docs/systems/timeline/`）没有写过「导出不带 APK」，不是有意的决定，所以没有补决策记录。
- 修法：新的纯函数 `timelineExportApkCopies` 按每份清单的 `packageInfo` 在源 `apks/{versionCode}/` 里选 `{size}-{摘要}` 的描述文件和载荷（同名去重），没有时退回旧名 `{size}`（AS-02.4），版本目录读不到或没有对应文件时不列；目标是 `timelineExportPackageDir` 下的 `apks/{versionCode}/`，与分组里的包目录同构，所以把导出里的 `{userId}` 目录当作分组目录时，`RestorePreflight`、`ApkInstaller` 的 `SharedApks.dir(packageDir, …)` 能读到。复制前先建版本目录，复制经原来的 `copyExportArchives`（覆盖已有目标），APK 复制失败时这个应用记为导出失败。没有单独的「导入」功能可核对。删掉了已不用的 `recordExportEntry`。
- 需求 AS-12.3；测试 `TimelineExportApksTest`（3 个用例：选哪些文件和旧名退路、导出后按 `SharedApks.dir` 找到、重复导出覆盖）。真机待复验：时间线导出两次到同一目录，导出目录 `{包名}/apks/{versionCode}/` 下有描述文件和载荷、md5 与源一致；把导出目录拷到另一台设备当分组目录，卸载应用后恢复能装上 APK。

**落地：缺陷 5，SSAID 写回破坏 `settings_ssaid.xml` 的属主和内容（agent:ssaid-fixer，2026-11-07）**：

- 原因：`SsaidStore` 用 `systemapi` 里复制的 `SettingsStateApi31/26` 把整份文件读进来再整份重写。`versionForWrite` 把任何低于 121 的版本抬到 121，Api26 还在解析后把 -1 改成 121，于是按新编码写出，`null` 的 `tag` 被省略；写盘经 `AtomicFile`，`.new` 由 root 进程新建，umask 下是 `root:root 0644`，改名后原文件的属主、权限和标签都丢了。
- 修法：不再用 `SettingsState`（三个类和 `SettingsStateEncodingTest` 已删，`ssaid_handler` 线程随之没有）。新的 `SsaidXml` 把文件解析成元素和属性的列表，只改目标那一条 `<setting>`（值、默认值、包名，`id` 取最大值加一；没有就追加在 `<settings>` 末尾），其余元素和属性原样写回；格式按魔数判断，ABX 仍用二进制序列化器写，`version`、`defaultSysSet`、`preserve_in_restore` 按 system_server 的类型写成整数和布尔；值按原版本编码，版本 -1 时空 `tag` 仍是 `"null"`。文件不是完整的 `<settings>` 文档时抛错、不写。`SystemSsaidFile` 写回前 `Os.stat` 和 `getxattr` 取原属主、权限位和标签，纯函数 `SsaidFileOwnership.resolve` 决定目标值（缺失或 root 属主用 1000:1000 0600，标签读不到用父目录的）；`replaceOwnedFile` 在同目录建 `settings_ssaid.xml.*.snapshot-tmp`（避开 system_server 用的 `.new`），先 `fchown`、`fchmod`、标签不同时 `setxattr`，再写内容、`fsync`、`ATOMIC_MOVE` 改名，任何一步失败删临时文件、原文件不动。读文件经 `AtomicFile.readFully`，中断写留下的备份照旧接管；原来 Api31 在主文件损坏时读 `.fallback` 并改写主文件，现在主文件损坏就读写都失败，不再替系统修文件。root 属主的文件被改回 system 是有意的：这种文件只可能是旧版本的写回留下的。
- 需求 AS-03.7、AS-03.8（AS-03.5 不变，改由新测试覆盖）；测试 `SsaidXmlTest`（10 个用例，文本样例按 FastXmlSerializer 的真实输出写，含 `version="-1"`、`tag="null"`、`preserve_in_restore`，改一条后逐行比对其余行不变；ABX 样例改一条后与预期字节完全相同）、`SsaidFileOwnershipTest`（7 个用例）、`SsaidStoreTest` 改用内存文件（5 个用例）。真机待复验：恢复一份 `ssaidState: saved` 的快照后 `ls -lnZ /data/system/users/0/settings_ssaid.xml` 仍是 `1000 1000`、`-rw-------`、`u:object_r:system_data_file:s0`，目录里没有 `*.snapshot-tmp`；用 `abx2xml`（或直接看文本）对比写前写后，只有目标那一条变了，`version` 仍是 -1；被旧版本写成 `root:root 0644` 的文件写回一次后变回 `1000:1000 0600`；重启后目标应用读到的 ANDROID_ID 是快照里的值。

**落地：缺陷 6，整文件 md5 不响应取消（agent:ssaid-fixer，2026-11-07）**：

- 原因：`IFileSystem.md5` 是一次阻塞的 Root Binder 调用，Root 侧读完整个文件才返回；`RestorePreflight` 逐个载荷校验时不看取消，`TarCompress` 压缩完对目标算 md5 时也不看 `TaskCancellation`，提交器的校验同样如此。
- 修法：新的 `FileMd5`（provider，公开给 app）经 `openInputStream` 拿 Root 侧打开的只读描述符，在调用进程里按 1 MiB 分块算 md5，每块之前查取消，取消抛 `Md5CancelledException`（`CancellationException` 的子类）；描述符跨 Binder 传过来后是本地读，和解压读载荷是同一条路径，没有多一次拷贝。接线四处：`TarCompress` 压缩完的 md5 查 `cancellation.cancelled`，停下后照旧删目标，任务以 `ERR_CANCELLED` 结束；`RestorePreflight.prepare` 新增 `isCancelled`，每个载荷校验前查，`verifyOnDisk(fs, isCancelled)` 让单次 md5 也能停，两种停下都抛 `PreflightCancelledException`，不再被包成校验失败；`ArchiveRestorer.prepareRestore` 改为挂起函数，取消条件是会话的任何取消或协程已取消（改写起点之前都按 AS-07.1 处理），停下转成「已取消，未改动」的 `RestoreCancelledException`；`SnapshotCommitter` 的默认校验和 `prepare` 都接 `isCancelled`（批量存档里是强制取消），校验阶段停下转成未创建；`ArchiveMaker` 复用已有共享 APK 前的 md5 每块调一次 `checkCancelled`。安装状态的 APK 摘要（`SharedApks.installedDigest`）、`ApkInstaller` 解压后的摘要和 `FileCompressor.checkFileValid` 仍用 Root 侧的 `md5`，前者本来就在文件之间查取消。
- 需求 AS-07.5、AS-25.6；测试 `FileMd5Test`（3 个用例）、`PreflightCancellationTest`（3 个用例）、`SnapshotCommitterTest` 新增「md5 中途取消按未创建结束」。真机待复验：1.2 GB 载荷恢复预检时取消，1 秒内结束并提示「已取消，未改动」，不再开始下一次 md5；批量存档在压缩完成后的 md5 阶段强制取消，1 秒内结束，没有残留 `.snapshot-*.pending`；app 进程读 `/sdcard` 和分组目录下载荷的 md5 速度与原来 Root 侧相当（原来 1.2 GB 约 3.8 秒）。

**落地：缺陷 2，时间线批量删除按内存里的旧锁删掉已锁定快照（agent:lock-group-finisher，2026-11-11）**：

- 原因：锁定切换只改了菜单那一份 `ArchiveItem`。时间线用的是 `groupList` 里另一份旧对象，`deleteEntryArchives` 看 `metaInfo.isLocked`，`ArchiveManager.deleteArchive` 也不重读清单，于是磁盘上已锁定的被删、磁盘上已解锁的被跳过。
- 修法：`deleteUnlockedSnapshot` 在包级锁内调用 `SnapshotManifests.lockedOnDisk`（清单缺失时读中断更新留下的 `.bak`）。已锁定返回 `ArchiveMutation.Locked`，不删、不回收共享 APK；清单读不出来不删，记为删除失败。时间线 `deleteEntryArchives` 把 `Locked` 计为跳过，不进成功或失败。锁定写盘成功后 `markArchiveLocked` 改掉 `groupList` 里同一路径的每份副本。菜单删除遇到 `Locked` 时重载该应用的存档列表，提示「存档已锁定，未删除」。保留策略选出待删项后同样走这个入口。清空全部存档和删除整个应用目录仍是删目录，不按单份锁定跳过。确认框里的「将跳过几份」仍按当时内存副本计数。
- 需求 AS-41；测试 `DeleteLockedOnDiskTest`（5 个用例）、`TimelineBatchHelpersTest` 的「磁盘已锁定则跳过」、`ArchiveMutationUiTest` 的锁定提示。真机待复验：存档页把 A 锁上、B 解锁，再到时间线批量删除，A 还在、B 被删。

**落地：缺陷 3，长按「快照」用错分组（agent:lock-group-finisher，2026-11-11）**：

- 原因：格子来自各分组卡片共用的回收池，`ViewHolder` 每次读外层卡片当前的 `adapter.group`。卡片复用后，点到的应用目录仍是原分组的，分组配置却换成了另一组，保留策略就按那一组去删这个目录里的快照。
- 修法：格子每次 bind 换上当前适配器，快照、恢复、删除用 `resolveGroup(item.group.id)` 取这个应用自己的分组。`packageDirInGroup` 要求包目录是分组根的直接子目录。`SnapshotCreator` 在取得包级锁之前拒绝不匹配的目录，`RetentionPolicyExecutor` 在选出待删快照之前拒绝，两边都提示「不在分组 … 的目录下，已拒绝执行」。
- 需求 AS-42；测试 `PackageDirOwnershipTest`（5 个用例）。真机待复验：长按「快照」的日志里 `group=` 与目录所属分组一致；把别的分组配成最多保留 1 个版本，不会删掉这个分组里的旧快照。目录对不上时日志有 `createSnapshot refused`。

**落地：缺陷 4，Glide 在已销毁的 Activity 上加载（agent:lock-group-finisher，2026-11-11）**：

- 范围只包括 `IllegalArgumentException: You cannot start a load for a destroyed activity`。解压暂存目录是 AS-38，批量进度框丢失是 AS-39，这里不动。
- 原因：切深色模式后 Activity 已销毁，回收池里的格子或还在绑定的 View 仍调用 `Glide.with`，异常杀掉进程，正在进行的恢复一起断掉。池子原来放在 `GroupsAdapter` 的 companion 里，重建后还会拿出指向旧 Activity 的格子。
- 修法：图标加载只经 `ImageView.loadAppIcon` / `clearAppIcon`。宿主 Activity 已经 `isDestroyed` 时不调用 Glide。格子回收池改挂在 `GroupsAdapter` 实例上。
- 需求 AS-40；测试 `AppIconLoadingSourceTest`（2 个用例）、`PackageDirOwnershipTest` 里回收池不在 companion 的断言。真机待复验：恢复进行中切换深色模式，不再出现这条例外。

**落地：缺陷 8，批量存档取消后提示「全部归档完成」（agent:lock-group-finisher，2026-11-11）**：

- 原因：结束语只看成功、失败名单。强制取消落在当前应用上时，该项按 AS-25.1 不进任何名单；若它又是最后一个，推进链已经走到末尾，于是成功 0、失败 0，仍显示「已完成」和「全部归档完成」。批量恢复取消后显示的是「已中止」。
- 修法：`batchArchiveOutcome` 在用户点过取消，或推进在名单走完之前停下时记为已中止。`GroupBatchArchiver` 把进度框标题设为「已中止」，Toast 和包名行用「已中止归档：完成 n 个，未完成 m 个」。没人取消的一轮，即使有失败，仍是「已完成」和「全部归档完成」。
- 需求 AS-25.7；测试 `BatchArchiveOutcomeTest`（5 个用例）。真机待复验：批量存档在压缩阶段取消后，进度框标题是「已中止」，提示不是「全部归档完成」。

**落地：缺陷 9，仅删除分组后分组 MMKV 残留（agent:lock-group-finisher，2026-11-11）**：

- 原因：取消登记只改 `GlobalConfig.groups`，`files/mmkv` 里 `group:{id}`（`rootPath`、折叠状态、各应用的恢复记录）和它的 `.crc` 没有清。
- 修法：仅删除分组、连同分组集移除其下分组、扫描发现目录已不在、空分组升级为分组集，这四条都调用 `GroupLocalStorage.discard`：立刻 `clearAll`，并把 id 记入默认实例的 `pending_removed_group_storage`。不在当场 `removeStorage`，因为别处的 `SnapGroup` 可能还握着这个实例的本地句柄。`SnapshotApp.onCreate` 在 `MMKV.initialize` 之后、创建 `SnapshotViewModel` 之前调用 `purgeDiscarded`：仍未重新登记的 id 删除文件，删不掉的留到再下次，同一 id 又登记回来的保留文件。
- 需求 AS-18.5；测试 `GroupLocalStorageTest`（4 个用例）。真机待复验：仅删除分组后，该分组 MMKV 里不再有 `rootPath` 和恢复记录；冷启动后对应文件消失。

上述五条的测试：`:app:testDebugUnitTest --rerun-tasks` 跑 `GroupLocalStorageTest`、`AppIconLoadingSourceTest`、`PackageDirOwnershipTest`、`DeleteLockedOnDiskTest`、`BatchArchiveOutcomeTest`、`TimelineBatchHelpersTest`、`ArchiveMutationUiTest`。XML 合计 32 个用例，0 失败、0 错误（agent:lock-group-finisher，2026-11-11）。
