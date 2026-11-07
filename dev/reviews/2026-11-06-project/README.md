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
