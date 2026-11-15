# 十六路并行审查（2026-11-07）

状态：执行中。范围：按当前工作区代码（基于 `97aec58`，含审查开始时他人尚未提交的改动）把源码切成 16 路互不重叠的路径前缀，第一波各路独立写发现，第二波由另一批新代理逐条对照活码核对并写方案。负责：agent:review-lead。

近期已有 [2026-11-06 项目全量审查](../2026-11-06-project/README.md)、[2026-11-06 架构审查](../2026-11-06-architecture/README.md)、[架构加固第二期](../../plans/2026-11-arch-hardening.md) 和 [2026-10-24 分路审查](../2026-10-24/review-2026-10-24.md)。这些记录里已有的问题，以及活码里已经按那个方向改过的，本轮不再列出。上游 GNU tar（`io-tar/src/main/jni/tar/`）、gnulib 生成头（`io-tar/src/main/jni/tar-gnu-embedded/`、`io-tar/src/main/jni/tar-lib-embedded/`）和上游 `zstd-jni`（`io-zstd/src/main/jni/zstd-jni/`）不在范围内；`docs/`、`dev/`、`archive/` 和商店素材 `fastlane/` 不是源码，也不在范围内。本次审查不改生产代码和测试，不提交。

每路最多 5 条，每条必须引用本次读到的代码行。第一波作者写成 `agent:rNN-reviewer`，第二波核对人写成 `agent:vNN-verifier`，两波是不同的代理实例。

## 汇总

两波都已完成，62 条发现都有了核对结论：成立 47 条，收窄 12 条，不成立 2 条，重复 1 条，没有判「已知」的。成立和收窄的 59 条按核对后的级别是高 5 条、中 25 条、低 29 条；第二波调低了 4 条（r04-2、r11-1、r11-5、r15-5，都是中→低），没有调高的。每条的修法写在该条小节的 `**方案**` 里，含问题类、不变量、改动、不改和验证，没有另建方案文件。生产代码和测试未在本次审查中修改，也没有提交；待负责人签收后再按方案修复。

第二波核对期间，他人把审查开始时的未提交改动提交为 `ec486b5`，之后工作区里又出现新的未提交改动。各条按核对当时磁盘上的代码判定：r06-4 和 r14-2 已被这些进行中的改动修掉，所以判不成立；如果那些改动被撤回，r14-2 回到 [r05-2](../2026-11-06-project/r05-config-group.md) 落地记录里的「未做」项。

修复时要一起看的几处：

- r06-1 已按 [恢复记录的范围](../../../docs/decisions/restore-record-scope.md) 收窄 AS-03.4：数据项和额外项都恢复了就写记录，没勾选的 APK 不再挡住记录。局部提取仍不写。
- r10-2 是 r08-1 的重复，仓库侧的写入调用点按 r08-1 的方案一起改。
- r08-3 的压缩等级部分和 r15-5 是同一个缺陷，r08-3 的核对已把这部分交给 r15-5。
- r14-1 和 r15-3 都是界面没接住配置层的拒写异常，r14-3 和 r15-4 都是在主线程或异常处理之外解析 `fileSystem`。入口不同，可以共用一套修法。
- r04-1、r02-1 的结论来自本机 SDK 数据和 AOSP 源码，没有在 Android 9、10 和 API 34 以上的真机上复现，修复前先按各自方案里的真机步骤确认。

| 路 | 条数 | 成立 | 收窄 | 不成立 | 已知 | 重复 |
|---|---|---|---|---|---|---|
| [r01](r01-contracts-native.md) | 1 | 1 | 0 | 0 | 0 | 0 |
| [r02](r02-system-shims.md) | 4 | 3 | 1 | 0 | 0 | 0 |
| [r03](r03-provider-service.md) | 3 | 2 | 1 | 0 | 0 | 0 |
| [r04](r04-provider-filesystem.md) | 3 | 1 | 2 | 0 | 0 | 0 |
| [r05](r05-archive-make.md) | 3 | 3 | 0 | 0 | 0 | 0 |
| [r06](r06-archive-restore.md) | 4 | 3 | 0 | 1 | 0 | 0 |
| [r07](r07-instance-external.md) | 5 | 5 | 0 | 0 | 0 | 0 |
| [r08](r08-config-meta.md) | 4 | 3 | 1 | 0 | 0 | 0 |
| [r09](r09-group.md) | 3 | 2 | 1 | 0 | 0 | 0 |
| [r10](r10-repository-state.md) | 5 | 4 | 0 | 0 | 0 | 1 |
| [r11](r11-utils-widgets-res.md) | 5 | 3 | 2 | 0 | 0 | 0 |
| [r12](r12-shell-timeline.md) | 5 | 4 | 1 | 0 | 0 | 0 |
| [r13](r13-apps-settings.md) | 4 | 4 | 0 | 0 | 0 | 0 |
| [r14](r14-launch-core.md) | 3 | 2 | 0 | 1 | 0 | 0 |
| [r15](r15-launch-groups.md) | 5 | 3 | 2 | 0 | 0 | 0 |
| [r16](r16-build-tooling.md) | 5 | 4 | 1 | 0 | 0 | 0 |
| 合计 | 62 | 47 | 12 | 2 | 0 | 1 |

### 高

| 编号 | 问题 | 判定 | 级别 |
|---|---|---|---|
| [r05-1](r05-archive-make.md) | 「删除全部」经 `deleteAppCompletely` 递归删除整个包目录，`instances/` 里的固定实例被一并删掉 | 成立 | 高 |
| [r06-1](r06-archive-restore.md) | 高级恢复不勾 APK 时，只要已装 APK 与快照不同就不写恢复记录，「自上次恢复以来」批量恢复会再次整包覆盖 | 成立 | 高 |
| [r07-1](r07-instance-external.md) | 「同意待处理的调用方」在点击时整批放行存储里的全部待同意项，列表回到前台也不刷新，会同意用户没看到的调用方 | 成立 | 高 |
| [r08-1](r08-config-meta.md) | 已加载的分组、分组集和应用配置只在构造时读盘，之后按内存整份写回：经 Syncthing 同步来的配置改动不被快照采用，还会被下一次写入覆盖并回传对端 | 成立 | 高 |
| [r10-1](r10-repository-state.md) | 已删除的分组集或最后一个分组再被删一次时，路径回退成全局根，带文件删除会递归删掉整个快照根目录 | 成立 | 高 |

### 中

| 编号 | 问题 | 判定 | 级别 |
|---|---|---|---|
| [r02-1](r02-system-shims.md) | API 34 起 `XmlApi30` 的文本 XML 路径链接到框架 `XmlUtils.makeTyped` 时抛 `NoSuchMethodError`，读写 SSAID 会让 Root 服务进程中止 | 成立 | 中 |
| [r03-1](r03-provider-service.md) | Android 9 上 `getPermissions` 按 Android 10 才有的 `getOpsForPackage` 签名反射，每次都失败，权限和 AppOps 从不进快照 | 成立 | 中 |
| [r03-2](r03-provider-service.md) | `launchApp` 只看 `am start` 的退出码，解析不到启动 Activity 时也报成功，`AppManagerImpl` 因此跳过能启动的显式组件兜底 | 收窄 | 中 |
| [r04-1](r04-provider-filesystem.md) | `BlockingFifo` 调用 API 30 才公开的 `Os.fcntlInt`，Android 9、10 上每次压缩都抛 `NoSuchMethodError` 并绕过 `catch (Exception)`，快照让应用崩溃 | 成立 | 中 |
| [r06-2](r06-archive-restore.md) | 额外项目恢复不还原属主，落在本应用私有目录里的文件保留源设备的 uid，应用无法读写 | 成立 | 中 |
| [r06-3](r06-archive-restore.md) | 权限写回遇到一条授予或撤销失败就整段中断，AppOps 已被重置，后续权限和 SSAID 都不再写回 | 成立 | 中 |
| [r07-2](r07-instance-external.md) | `externalId` 写入时套用实例名称的校验，文档格式 `xai/acct-1` 绑定和创建总是 `FAILED`，去首尾空白也只在写入时做 | 成立 | 中 |
| [r07-3](r07-instance-external.md) | MCP 的 `initialize` 只回 `protocolVersion`，缺规范必填的 `capabilities` 和 `serverInfo`，标准 MCP 客户端在握手阶段就失败 | 成立 | 中 |
| [r08-2](r08-config-meta.md) | 配置文件读失败时用默认值顶替并照常交给快照，`readFailed` 只拦保存：被锁定的应用会在快照后被卸载，排除规则和额外项目被静默忽略 | 成立 | 中 |
| [r09-1](r09-group.md) | 分组目录或包目录读不到时，`loadApps` 和 `loadArchives` 当成空目录，把已发布的成员表换成空表，独占归属检查随之失效 | 成立 | 中 |
| [r09-2](r09-group.md) | `SnapGroup.loadApps` 在整轮磁盘与 Root IPC 扫描期间一直持有 `apps` 监视器，原地重载时主线程读者被卡住 | 成立 | 中 |
| [r10-3](r10-repository-state.md) | 带文件删除分组或分组集时绕过 PackageOpGuard，能删掉正在恢复、快照或切换实例的包目录 | 成立 | 中 |
| [r11-2](r11-utils-widgets-res.md) | 备份规则仍是模板，MMKV 里的本机状态（对外服务开关、同意名单、MCP 令牌哈希、分组登记、待解除挂起）随系统备份和换机迁移进入新安装 | 成立 | 中 |
| [r11-3](r11-utils-widgets-res.md) | `TextHighlight.matchRanges` 拿小写串的下标去标原文，名称含土耳其字母 `İ` 时高亮错位，匹配在结尾时 `setSpan` 越界崩溃 | 成立 | 中 |
| [r11-4](r11-utils-widgets-res.md) | `AppDetailsLauncher.open` 不带用户，非当前用户的应用点「详情」会打开当前用户的同名应用，或打开即关 | 成立 | 中 |
| [r12-1](r12-shell-timeline.md) | 热力图点某一天不会切到单日区间，点击回调永远走不到 | 成立 | 中 |
| [r12-2](r12-shell-timeline.md) | 同一应用在多个分组各占一行时，批量恢复按行重复改写这个应用，最后留下的不是所选策略对应的快照 | 成立 | 中 |
| [r14-1](r14-launch-core.md) | 存档页写分组配置时不处理失败：配置文件读不出或写不进时，绑定自定义排序卡片、拖拽排序、切换排序方式和切换锁定都会在主线程抛异常崩溃 | 成立 | 中 |
| [r14-3](r14-launch-core.md) | `fileSystem` 的解析在本路调用点放在异常处理之外：看分组统计在主线程解析，Root 服务需要重连时直接崩溃；快照收尾和高级恢复在重连失败时崩溃，快照收尾还跳过解除挂起和释放包锁 | 成立 | 中 |
| [r15-1](r15-launch-groups.md) | 分组配置弹窗重建后保存到一份脱离仓库的 `GroupConfig`，快照仍按旧选项执行，之后的整份保存还会把刚存的选项写回旧值 | 收窄 | 中 |
| [r15-2](r15-launch-groups.md) | 分组的用户不在本机用户列表时，下拉框停在第 0 项，分组设置的任何保存都会把 `group.json` 的 `userId` 改成第 0 个用户 | 成立 | 中 |
| [r15-3](r15-launch-groups.md) | 两个配置弹窗的保存按钮不处理配置层的拒写异常，配置文件读失败或写盘失败时点保存直接崩溃 | 成立 | 中 |
| [r15-4](r15-launch-groups.md) | 分组配置与应用单独配置弹窗在主线程解析 `fileSystem`，Root 服务需要重连时一打开就崩溃 | 成立 | 中 |
| [r16-1](r16-build-tooling.md) | 发布 APK 用 CI 每次新生成的调试密钥签名，各版本证书不同，GitHub 发布版之间无法覆盖升级 | 成立 | 中 |
| [r16-2](r16-build-tooling.md) | 原生库和 `libtar-cli.so` 按 4 KB 对齐，在 16 KB 页大小的内核上无法执行和加载 | 成立 | 中 |

### 低

| 编号 | 问题 | 判定 | 级别 |
|---|---|---|---|
| [r01-1](r01-contracts-native.md) | 目录大小遍历遇到途中被删的子项就整树失败，失败经 Root 服务后变成 0，`measuredTreeBytes` 的中止逻辑在生产路径上不会触发 | 成立 | 低 |
| [r02-2](r02-system-shims.md) | 读 SSAID 时用 `AtomicFile.openRead()`，会删掉 system_server 正在写的 `settings_ssaid.xml.new`，系统那次写盘悄悄丢失 | 收窄 | 低 |
| [r02-3](r02-system-shims.md) | API 28–30 上 `SettingsStateApi26` 把截断的文本 `settings_ssaid.xml` 当成完整文件：r04-3 补在 `KXmlParser` 副本上的检查被框架类遮蔽，Api26 自己也不检查 | 成立 | 低 |
| [r02-4](r02-system-shims.md) | `AtomicFile.finishWrite` 同步或改名失败时 `persistSyncLocked()` 仍返回 true，SSAID 写回误报成功 | 成立 | 低 |
| [r03-3](r03-provider-service.md) | `suspendPackage` 只看 `cmd package suspend` 的退出码，系统拒绝挂起的包也报成功，快照前不再提示「无法挂起」 | 成立 | 低 |
| [r04-2](r04-provider-filesystem.md) | 目标目录已被替换后解压任务仍可能报失败（`TarDecompressor` 晚到的取消、发布后 `calculateSize` 抛错），调用方因此不还原属主和 SELinux 标签 | 收窄 | 中→低 |
| [r04-3](r04-provider-filesystem.md) | 解压暂存目录和旧数据备份目录在进程被杀或删除失败后永久留在 `/data/user/<u>`、`/data/media/<u>/Android/*` 等系统目录，没有任何清扫 | 收窄 | 低 |
| [r05-2](r05-archive-make.md) | 额外项名为 `permissions` 或 `meta-info.pending` 时，描述文件被快照自己的 `permissions.json`、`meta-info.pending.json` 覆盖，该应用每次快照都在提交前校验失败 | 成立 | 低 |
| [r05-3](r05-archive-make.md) | 换压缩算法后不复用已有的有效共享 APK：重新打包并替换描述文件，旧载荷成为孤儿，替换中途失败时旧快照失去 APK 描述 | 成立 | 低 |
| [r07-4](r07-instance-external.md) | MCP 的 10 秒只是单次读超时，鉴权前慢速发送就能长期占住 4 个工作线程，本机应用不需要令牌就能让 MCP 停摆 | 成立 | 低 |
| [r07-5](r07-instance-external.md) | 确认页成为任务根时，第二个切换请求的确认页打不开，点通知也只会把第一页带到前台 | 成立 | 低 |
| [r08-3](r08-config-meta.md) | `ActionConfig`、`ExcludeConfig` 读 JSON 不处理 `null` 和越界值：配置弹窗一打开就闪退，`compressAlgorithm` 为 `null` 时每次快照都抛空指针 | 收窄 | 低 |
| [r08-4](r08-config-meta.md) | `ConfigFileStore.write` 写完临时文件不 `sync` 就改名，断电或内核崩溃后配置文件可能变成空文件或半截内容 | 成立 | 低 |
| [r09-3](r09-group.md) | 加入分组的结果在 Activity 销毁后才返回时，`AddAppsResultUi` 仍用旧 Activity 弹移动确认框，`show()` 抛 `BadTokenException` | 收窄 | 低 |
| [r10-4](r10-repository-state.md) | 改分组的用户号或路径时不做独占冲突检查，同一次保存还能绕过 setMembershipMode 的校验 | 成立 | 低 |
| [r10-5](r10-repository-state.md) | 排序保存把面板打开时读到的整张 archiveRoots 原样写回，期间新增的分组集会被注销、被删的分组集会复活 | 成立 | 低 |
| [r11-1](r11-utils-widgets-res.md) | `AppSuspendTracker` 无锁读改写挂起记录，不同应用并发挂起或解冻时会丢记录，被丢的应用操作结束后一直保持挂起 | 收窄 | 中→低 |
| [r11-5](r11-utils-widgets-res.md) | 版本保留布局里过期天数的提示「0 = 不过期」写死中文，英文界面也显示中文 | 收窄 | 中→低 |
| [r12-3](r12-shell-timeline.md) | 「今天」「昨天」的区间在选中时就定死，跨过午夜后仍按前一天筛选 | 成立 | 低 |
| [r12-4](r12-shell-timeline.md) | 选导出目录期间 Activity 重建，回来后导出 0 项却提示「导出完成」，还清掉了保留下来的多选 | 成立 | 低 |
| [r12-5](r12-shell-timeline.md) | 未授予所有文件访问时直接 `startActivity` 打开系统授权页，系统没有这个页面时启动即崩溃 | 收窄 | 低 |
| [r13-1](r13-apps-settings.md) | 忽略列表以截断后整写的方式保存，写坏后忽略功能永久失效，页面却显示「暂无忽略的应用」 | 成立 | 低 |
| [r13-2](r13-apps-settings.md) | 忽略应用页只发一次目录请求，失败后不按 `MAX_VISIBLE_ATTEMPTS` 退避重试，进度条一直转 | 成立 | 低 |
| [r13-3](r13-apps-settings.md) | 已忽略但未安装的应用在忽略应用页看不到、无法移除，页面还会显示「暂无忽略的应用」 | 成立 | 低 |
| [r13-4](r13-apps-settings.md) | 进入应用页时解析 `fileSystem` 失败会把 `AppsViewModel.fileSystem` 覆盖成 null，此后勾选分组标签总是空列表 | 成立 | 低 |
| [r15-5](r15-launch-groups.md) | 压缩等级原样写进滑块，`action.json` 里的等级不是 1 到 9 的奇数时，切到「动作」页就崩溃 | 收窄 | 中→低 |
| [r16-3](r16-build-tooling.md) | 两个 Git 钩子以 100644 提交，新克隆和新 worktree 按文档配置后，钩子被 Git 跳过且提交照常成功 | 成立 | 低 |
| [r16-4](r16-build-tooling.md) | commit-msg 钩子先删掉所有 `#` 行再解析尾注，`git commit -v` 时读不到 `Docs-Reviewed` | 收窄 | 低 |
| [r16-5](r16-build-tooling.md) | `markdown_links` 遇到未闭合的左方括号就停止解析整篇剩余内容，`check` 漏报断链，`archive` 漏改入链 | 成立 | 低 |

### 不成立和重复

| 编号 | 问题 | 判定 | 原级别 | 说明 |
|---|---|---|---|---|
| [r06-4](r06-archive-restore.md) | 恢复进度里额外项目一行硬编码中文「(额外)」，英文界面也显示中文 | 不成立 | 低 | 核对期间 AS-06.4 的进行中改动已换成三语资源 |
| [r10-2](r10-repository-state.md) | 仓库一直复用缓存的分组和分组集实例，同步进来的配置文件从不重读，刷新分组集等写路径会用旧内存覆盖其他设备的改动 | 重复 | 中 | 与 r08-1 是同一个缺陷 |
| [r14-2](r14-launch-core.md) | 点过「刷新」的分组卡片上，排序长按仍绑着旧 `SnapGroup`，拖拽排序用全量 `save()` 把旧实例里的快照项、排除和动作写回磁盘，配置弹窗刚保存的修改被静默回退 | 不成立 | 中 | 核对期间 `GroupsAdapter.kt` 的进行中改动已改为只写当前实例的 `group.json` |

## 分路

下表中 `app/…/` 指 `app/src/main/java/tiiehenry/android/app/snapshot/`，`app-test/…/` 指 `app/src/test/java/tiiehenry/android/app/snapshot/`，`provider/…/` 指 `provider/src/main/java/tiiehenry/android/snapshot/provider/`，`provider-test/…/` 指 `provider/src/test/java/tiiehenry/android/snapshot/provider/`。

| 路 | 主题 | 范围 | 文件 |
|---|---|---|---|
| r01 | 契约与原生层 | `api/src/`、`instance-sdk/src/`、`io-nativefs/src/`；`io-tar/src/main/` 下的 `kotlin/`、`jni/jni.cpp`、`jni/tar-cli.c`、`jni/CMakeLists.txt`、`jni/tar-config/`；`io-zstd/src/main/` 下的 `kotlin/`、`jni/CMakeLists.txt`、`AndroidManifest.xml` | [r01-contracts-native.md](r01-contracts-native.md) |
| r02 | 隐藏 API 与系统源码移植 | `hiddenapi/src/`、`systemapi/src/` | [r02-system-shims.md](r02-system-shims.md) |
| r03 | Provider：Root 服务、处理器与应用管理 | `provider/src/main/aidl/`、`provider/src/main/AndroidManifest.xml`、`provider/…/service/`、`provider/…/root/`、`provider/…/appmanager/`、`provider/…/utils/`、`provider/src/main/java/nota/`；`provider-test/…/` 下的 `service/`、`root/`、`appmanager/` | [r03-provider-service.md](r03-provider-service.md) |
| r04 | Provider：文件系统、压缩与 tar 管线 | `provider/…/filesystem/`、`provider-test/…/filesystem/`、`provider/src/androidTest/` | [r04-provider-filesystem.md](r04-provider-filesystem.md) |
| r05 | 快照制作、存档模型与管理 | `app/…/archive/` 根下的 `ArchiveItem.kt`、`ArchiveNames.kt`、`ArchivedApks.java`、`MetaInfoHelper.kt`、`SharedApks.kt`；`app/…/archive/bean/`、`make/`、`manage/`；`app-test/…/archive/` 根下的 `MetadataWriteTest.kt`、`SharedApksTest.kt` 与 `make/`、`manage/` | [r05-archive-make.md](r05-archive-make.md) |
| r06 | 快照恢复 | `app/…/archive/restore/`、`app-test/…/archive/restore/` | [r06-archive-restore.md](r06-archive-restore.md) |
| r07 | 固定实例与外部控制面 | `app/…/instance/`、`app/…/external/`、`app/src/main/AndroidManifest.xml`、`app-test/…/instance/`、`app-test/…/external/` | [r07-instance-external.md](r07-instance-external.md) |
| r08 | 配置模型与应用元数据 | `app/…/config/`、`app/…/app/`、`app/…/glide/`、`app-test/…/config/` | [r08-config-meta.md](r08-config-meta.md) |
| r09 | 分组与分组集模型 | `app/…/group/`、`app-test/…/group/` | [r09-group.md](r09-group.md) |
| r10 | 仓库状态与应用入口 | `app/…/repository/`、`app/…/` 根下的 `SnapshotApp.kt`、`SnapshotViewModel.kt`、`SingletonViewModelFactory.kt`、`app-test/…/repository/` | [r10-repository-state.md](r10-repository-state.md) |
| r11 | 工具类、公共控件与资源 | `app/…/utils/`、`app/…/ui/`、`app/src/main/res/`、`app-test/…/ui/`、`app/src/androidTest/` | [r11-utils-widgets-res.md](r11-utils-widgets-res.md) |
| r12 | 主壳与时间线 | `app/…/main/MainActivity.kt`、`app/…/main/timeline/`、`app-test/…/main/timeline/` | [r12-shell-timeline.md](r12-shell-timeline.md) |
| r13 | 应用页、选应用与设置 | `app/…/main/apps/`、`app/…/main/selectapp/`、`app/…/main/settings/`、`app-test/…/main/apps/`、`app-test/…/main/settings/` | [r13-apps-settings.md](r13-apps-settings.md) |
| r14 | 存档页、制作编排、批处理与弹出菜单 | `app/…/main/launch/` 根下 8 个文件（`ArchiveListItem.kt`、`GroupActionsController.kt`、`GroupBatchArchiver.kt`、`GroupItemAdapter.kt`、`GroupsAdapter.kt`、`LauncherFragment.kt`、`LauncherViewModel.kt`、`PathRegistrationUi.kt`）；`app/…/main/launch/` 下的 `makearchive/`、`batch/`、`exception/`、`popup/`；`app-test/…/main/launch/` 根下的 `ArchiveDisplayCollapsedTest.kt`、`ArchiveMutationUiTest.kt` 与 `batch/` | [r14-launch-core.md](r14-launch-core.md) |
| r15 | 分组配置、分组集与排序界面 | `app/…/main/launch/` 下的 `config/`、`group/`、`groupset/`、`groupsort/`、`addgroup/`、`app/`；`app-test/…/main/launch/groupsort/` | [r15-launch-groups.md](r15-launch-groups.md) |
| r16 | 构建、发布与文档工具 | 根下 `build.gradle.kts`、`settings.gradle.kts`、`gradle.properties`、`gradlew`、`gradlew.bat`、`gradle/`；各模块的 `build.gradle.kts`、`proguard-rules.pro`、`consumer-rules.pro`；`.github/`、`scripts/` | [r16-build-tooling.md](r16-build-tooling.md) |
