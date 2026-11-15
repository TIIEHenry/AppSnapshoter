# r11 工具类、公共控件与资源

审查了本路全部前缀：`app/…/utils/` 11 个、`app/…/ui/widget/` 6 个 Kotlin 源文件，`app-test/…/ui/widget/TextHighlightTest.kt` 与 `app/src/androidTest/` 的 `ExampleInstrumentedTest.kt`，以及 `app/src/main/res/` 下 178 个资源文件（三套 `strings.xml` 用脚本比对键、占位符和转义，并逐个核对 122 个带占位符字符串的调用点；布局、菜单、导航图和 `xml/` 扫描硬编码文案；`values-night`、`values-land`、`values-w600dp` 与默认值逐项对比；写死黑色的矢量图逐个核对使用处着色）。本路前缀里有他人未提交的改动（`ApksUtil`、`AppIconUtils`、`AppStatusHelper`、`ArchiveRenameHelper`、`fragment_external_access.xml`、`fragment_ignore_apps.xml` 和三份 `strings.xml`），按改后的活码审查。跳过已登记的 2026-11-06-project r06-1、r06-2、r06-5、r05-3 和 2026-11-06-architecture r05-6；`ArchiveRenameHelper.isValidArchiveName` 在审查期间正按 r06-5 的方向修改，不再列出。核对后不报：夜间主题缺 `actionBarSize`（AppCompat 1.7.1 的 `Toolbar.onLayout` 用 `min(minHeight, 实际高度)` 对齐按钮，没有可见偏差）；`AppIconUtils` 覆盖写图标不带 `MODE_TRUNCATE`（残留字节落在 PNG 的 IEND 之后，不影响解码）；`PathHelper` 不看 URI 的 authority（只影响非 ExternalStorageProvider 的目录树，真机上的 docId 形态未能确认）。本路共发现 5 条。

## r11-1 `AppSuspendTracker` 无锁读改写挂起记录，不同应用并发挂起或解冻时会丢记录，被丢的应用操作结束后一直保持挂起

状态：收窄。

**观察**（作者：agent:r11-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppSuspendTracker.kt:28-38`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:117-118`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:129-132`、`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppStatusHelper.kt:153-158`
- 症状：两个不同应用的挂起或解冻同时发生时，`pending_unsuspend_packages` 里其中一个应用的记录会被另一线程整集合写回覆盖。能同时发生的路径有：外部调用方的每个实例请求单开一个线程（`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:114`），对 A、B 两个应用同时新建或更新实例都会走 `InstanceStore.backup` 的挂起（`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:184`）；外部请求与界面上另一应用的单应用快照（`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/makearchive/SnapshotCreator.kt:153`）同时进行；进程启动时的兜底解冻线程（`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:59-62`）与刚到的外部请求重叠。记录被丢的应用在操作结束时，`releasePackageAfterSnapshot` 看到「未追踪」直接返回 `true`，不执行 `pm unsuspend`，应用保持挂起、在启动器里打不开；记录已经没了，下次启动的 `recoverOrphanedSuspensions` 也不会再处理它。
- 原因：`markSuspended` 和 `markReleased` 都是 `decodeStringSet` 读出整个集合、改副本、再 `encode` 写回，中间没有锁。`PackageOpGuard` 只按包目录和应用键互斥（`app/src/main/java/tiiehenry/android/app/snapshot/group/PackageOpGuard.kt:36-43`），不同应用允许并行，启动兜底也不经过它。两个线程都读到 `{}`、各自加入自己的包后写回，后写的覆盖先写的；解冻一侧同样会把别人刚加入的记录写没。`releasePackageAfterSnapshot` 把「集合里没有」当成「本流程没挂起过」，所以丢记录直接变成漏解冻。同进程的 `ExternalAccessStore.update` 已为同类 MMKV 读改写加了进程级锁（`app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalAccessStore.kt:31-33`），这里没有。与 2026-11-06-project 的 r06-5 不同：r06-5 修的是同一应用「先放包锁再解冻」的顺序（未提交改动已改为 `releaseSuspensionThenEndOp`），本条是不同应用之间争用同一个 MMKV 集合。
- 方向：让 `markSuspended`、`markReleased` 在进程级锁内完成读改写，或改成每个应用一个独立的 MMKV 键，使不同应用的记录互不覆盖。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v11-verifier | 收窄 | 机制成立：`app/…/utils/AppSuspendTracker.kt:28-38` 的 `markSuspended`、`markReleased` 都是 `decodeStringSet` 读出整个集合、改副本、`encode` 整体写回，中间没有锁（同进程 `app/…/external/ExternalAccessStore.kt:30-37` 对同类读改写加了进程级锁）；`app/…/utils/AppStatusHelper.kt:117-118` 挂起成功才登记，`:130-132` 未登记直接返回 true、不解冻，`:153-158` 启动兜底只遍历登记表。并发确实会发生：`app/…/external/InstanceGateway.kt:114` 每个 create/update/delete 单开线程，`app/…/instance/InstanceStore.kt:173`（观察里的 `:184`，未提交改动挪了行）在 `backup` 里挂起，`:402` 只按目录和 appKey 取 `PackageOpGuard`；`app/…/main/launch/makearchive/SnapshotCreator.kt:153` 同理；`app/…/SnapshotApp.kt:59-62` 的兜底线程不取锁；Root 侧 `provider/…/service/handler/ProcessManager.kt:25-33` 经 `provider/…/root/RootCommand.kt:19-22` 每条命令各起一个 `ProcessBuilder` 进程，不会把不同应用的挂起排成先后。与 [r06-5](../2026-11-06-project/r06-repository-state.md)（同一应用先解冻再放锁，其落地明确保留无计数集合）和本次 r03-3（挂起返回值）不是同一缺陷，前述审查、计划和待处理项里也没有登记。不成立的部分是「一直保持挂起」：丢了记录的应用下次被单应用快照、实例备份或分组批量存档时，`AppStatusHelper.kt:115-118` 会重新挂起并登记，`:140-143` 结束时照常解冻，挂起只持续到这个应用下一次被操作；而且丢记录要求两个线程的读改写恰好交错在同一次 `decodeStringSet` 到 `encode` 之间的内存操作里，概率很低。级别：中→低 |

**方案**

- 问题类：进程内多个线程对同一个 MMKV 集合键做无锁读改写，后写的整集合覆盖先写的，不同应用的挂起记录互相吞掉。
- 不变量：经 `preparePackageForSnapshot` 挂起成功的（包名，用户），在它自己的 `releasePackageAfterSnapshot` 解冻成功之前一直留在 `pending_unsuspend_packages` 里，不受其他条目的登记、解除和启动兜底影响；对不同条目并发调用 `markSuspended`、`markReleased`，结果等于按某个先后顺序逐个执行。
- 改动：`AppSuspendTracker` 加一个进程级锁对象，`markSuspended`、`markReleased` 的读改写在同一把锁里完成（做法同 `ExternalAccessStore.update`），`isTracked`、`pendingEntries` 也在锁内读。为了能在 JVM 上测，把「读集合、改、写回」抽成接收读写函数（或一个小存储接口）的 internal 函数，`AppSuspendTracker` 用 MMKV 实现它。
- 不改：不改成引用计数，同一应用的挂起仍靠 `PackageOpGuard` 的 appKey 排成先后（r06-5 的落地）；不改键名和集合格式，已有记录不用迁移；不改 `releasePackageAfterSnapshot` 对未登记条目返回 true 的语义；启动兜底不取 `PackageOpGuard` 的问题不在本条范围。
- 验证：新增 JVM 单测（如 `AppSuspendTrackerConcurrencyTest`）：用读出时复制集合的内存存储模拟 MMKV，驱动抽出的读改写函数；多个线程经 `CountDownLatch` 同时起跑，各自对不同包循环登记、部分解除上千次，结束后断言集合正好等于「已登记且未解除」的条目。在读和写之间插 `Thread.yield()` 的变体，加锁前应能复现丢记录。真机：对两个不同应用同时发起 `createInstance`（或一边外部创建实例、一边在存档页给另一个应用做快照），全部结束后两个应用都能从桌面打开，`adb shell dumpsys package <包名>` 里该用户的 `suspended=false`。

**落地**（agent:utils-fixer，2026-11-12）：`AppSuspendTracker` 增加进程级锁，`markSuspended`、`markReleased`、`isTracked`、`pendingEntries` 都在锁内读写。读改写抽成不加锁的 `updatePendingSet(read, write, betweenReadAndWrite, edit)`，MMKV 只按原键 `pending_unsuspend_packages` 读写；集合没有变化时不写回。没有改成引用计数，未登记的解除仍不写回。单测 `AppSuspendTrackerConcurrencyTest`：锁内四个线程各登记并部分解除 1000 次，读和写之间 `Thread.yield()`，结果等于仍登记的条目；不加锁时用闩停在读完、写之前，结果只剩一条。未跑测试，未做真机。需求正文未写入 `snapshot-safety.md`。

## r11-2 备份规则仍是模板，MMKV 里的本机状态（对外服务开关、同意名单、MCP 令牌哈希、分组登记、待解除挂起）随系统备份和换机迁移进入新安装

状态：成立。

**观察**（作者：agent:r11-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/res/xml/data_extraction_rules.xml:6-19`、`app/src/main/res/xml/backup_rules.xml:8-13`
- 症状：清单开着 `android:allowBackup="true"` 并指向这两份规则（`app/src/main/AndroidManifest.xml:45-47`）。用户重装应用时系统从云备份恢复，或用设备迁移换机后，`{filesDir}/mmkv/` 原样回到新安装：`external_instance_access` 里的对外服务总开关、已同意调用方、MCP 子开关和令牌哈希都还在，`SnapshotApp.onCreate` 末尾的 `ExternalRuntime.refresh`（`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:72`、`app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalRuntime.kt:32-57`）随即在 127.0.0.1 开始监听并接受旧令牌；已同意的调用方不用在这台设备上重新同意，就能新建、更新、删除实例（切换实例仍会弹确认页）。默认实例里按旧设备路径登记的分组、`rootPath` 和待解除挂起记录也一并带过来。
- 原因：两份文件都是 IDE 生成的样例：`<cloud-backup>` 里只有注释，`<device-transfer>` 整段被注释，`<full-backup-content>` 里也只有注释。按平台规则，没有 `include` 时应用私有目录全部参与备份与迁移，MMKV 默认就在 `filesDir` 下。`docs/decisions/config-persistence-split.md:16`、`:25` 把这些键定为只对本机成立、同步过去反而有害的状态，并写明「授权不能经同步对端扩散」；`docs/architecture/cross-cutting/security.md:90`、`:111` 写对外服务总开关默认关闭、MMKV 只存本机状态。现有规则让这些状态经系统备份离开本机，并在另一个安装里直接生效。
- 方向：在两份规则里把 MMKV 目录（至少 `external_instance_access` 与默认实例）从 cloud-backup 和 device-transfer 中排除。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v11-verifier | 成立 | `app/src/main/AndroidManifest.xml:45-47` 开着 `allowBackup="true"` 并指向两份规则；`app/src/main/res/xml/data_extraction_rules.xml:7-12` 的 `<cloud-backup>` 里只有注释，`:13-18` 整段 `<device-transfer>` 被注释；`app/src/main/res/xml/backup_rules.xml:8-13` 的 `<full-backup-content>` 里只有注释。平台规则是某一段没有 `include` 就整域参与：`<cloud-backup>` 存在但为空即全部进云备份；缺 `<device-transfer>` 段时设备迁移没有任何排除（targetSdk 31 起不再回退到 `fullBackupContent`，回退了它也是空的）；API 28 至 30 用 `backup_rules.xml`，同样为空。应用私有存储只有 MMKV（`app/…/SnapshotApp.kt:43` 的 `MMKV.initialize(this)`，默认在 `{filesDir}/mmkv`）和旧版 `external_instance_access` 偏好（`app/…/external/ExternalAccessStore.kt:47-55` 在 MMKV 没有该键时把它导入），都没有排除。恢复后 `app/…/external/ExternalRuntime.kt:32-57` 只看 `ExternalAccessStore` 的状态，`:78-80` 的 `wantsMcp` 所需的总开关、MCP 子开关、令牌哈希和内置调用方同意都随文件回来，`app/…/SnapshotApp.kt:72` 一启动就监听；同意名单按包名加证书 SHA-256 存（`ExternalAccessStore.kt:58-65`、`:89-99`），不含 uid，`app/…/external/ExternalAccess.kt:48-53` 对同一身份的调用方直接放行。文档依据与观察一致：`docs/decisions/config-persistence-split.md:16`、`:25`，`docs/architecture/cross-cutting/security.md:90`、`:111`。前述审查、计划、待处理项和本次 r07 路都没有登记。补充：系统恢复会校验备份里的签名，r16-1 修好之前跨版本重装的云恢复会被拒，但同一 APK 重装或签名一致的迁移仍会生效，不影响判定 |

**方案**

- 问题类：备份与迁移规则还是 IDE 模板，应用私有目录整体进入云备份和设备迁移，决策里定为本机状态的 MMKV 随之进入新安装并直接生效。
- 不变量：`{filesDir}/mmkv/` 下的所有实例（默认、`group:`、`groupset:`、`external_instance_access`）和旧版 `shared_prefs/external_instance_access.xml` 不出现在云备份、设备迁移和 API 28 至 30 的全量备份里，恢复时也不写回；从备份恢复或迁移得到的新安装首次启动时，对外服务总开关和 MCP 子开关为关，同意名单与令牌哈希为空，MCP 不监听。
- 改动：`app/src/main/res/xml/data_extraction_rules.xml` 的 `<cloud-backup>` 加 `<exclude domain="file" path="mmkv/"/>` 和 `<exclude domain="sharedpref" path="external_instance_access.xml"/>`，取消注释 `<device-transfer>` 并加同样两条；`app/src/main/res/xml/backup_rules.xml` 的 `<full-backup-content>` 加同样两条，删掉模板注释。`docs/architecture/cross-cutting/security.md`「配置存储」和 `docs/architecture/cross-cutting/storage.md` 的 MMKV 部分写明 MMKV 不进系统备份与设备迁移。
- 不改：不改 `android:allowBackup`（targetSdk 31 起它挡不住设备迁移，起作用的是排除规则；要不要整体关闭系统备份是另一项产品取舍）；不改 MMKV 的实例、键名和存放位置；快照目录里的 JSON 配置不经这两份规则，不动；`ExternalAccessStore` 的旧版迁移逻辑不动。
- 验证：新增资源守卫单测（照 `LaunchUiSourceGuardTest` 的方式读文件）：解析两份 XML，断言 `<cloud-backup>`、未被注释的 `<device-transfer>` 和 `<full-backup-content>` 三段都含上面两条 `exclude`。真机（API 31 及以上）：`adb shell bmgr enable true`，`adb shell bmgr transport com.android.localtransport/.LocalTransport`；打开对外服务、同意一个调用方、打开 MCP 后执行 `adb shell bmgr backupnow tiiehenry.android.app.snapshot`；卸载，用同一 APK 重装，按 `adb shell bmgr list sets` 给出的令牌执行 `adb shell bmgr restore <令牌> tiiehenry.android.app.snapshot`，首次启动前用 Root 确认 `files/mmkv/` 和 `shared_prefs/external_instance_access.xml` 没有被写回，启动后设置页总开关为关、MCP 未监听；再用 LocalTransport 的设备迁移参数（`adb shell settings put secure backup_local_transport_parameters is_device_transfer=true`）重复一遍。

**落地**（agent:utils-fixer，2026-11-12）：`data_extraction_rules.xml` 的 `<cloud-backup>` 与取消注释后的 `<device-transfer>`，以及 `backup_rules.xml` 的 `<full-backup-content>`，都排除 `file/mmkv/` 和 `sharedpref/external_instance_access.xml`；两份文件里的模板注释已删。`android:allowBackup` 未改。`security.md`「配置存储」和 `storage.md` 的 MMKV 段写明不进入系统备份与设备迁移。单测 `R11ResourceGuardTest` 解析这三段。未跑测试，未做 bmgr。需求正文未写入 `snapshot-safety.md`。

## r11-3 `TextHighlight.matchRanges` 拿小写串的下标去标原文，名称含土耳其字母 `İ` 时高亮错位，匹配在结尾时 `setSpan` 越界崩溃

状态：成立。

**观察**（作者：agent:r11-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/ui/widget/TextHighlight.kt:12-20`、`app/src/main/java/tiiehenry/android/app/snapshot/ui/widget/TextHighlight.kt:36-42`
- 症状：应用名、分组名或分组集名里有 `İ`（U+0130，土耳其语常用，如「İşCep」「İstanbul Kart」）时，在时间线或存档页搜索的词正好是名称结尾那几个字符（如 `cep`、`kart`），`setSpan` 抛 `IndexOutOfBoundsException`（`setSpan (3 ... 6) ends beyond length 5`），异常出在列表绑定里，应用直接崩溃；匹配不在结尾时高亮整体往后错一格。
- 原因：`lowercase()` 按 `Locale.ROOT` 把 `İ` 变成 `i` 加 U+0307 两个字符，`lowerText` 比原文长。第 17 行在 `lowerText` 上找到的下标、第 19 行用原 `query.length` 算出的结尾，都被当成原文下标交给 `SpannableString.setSpan`。用 jshell 验证：`"İşCep".toLowerCase(Locale.ROOT)` 长 6，`indexOf("cep")` 为 3，结尾 6 大于原文长度 5。列表过滤用逐字符比较的 `contains(query, ignoreCase = true)`（`app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineViewModel.kt:47-49`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/ArchiveSearchFilter.kt:68`、`:102-105`），这类条目会留在结果里并进入高亮；调用点是 `app/src/main/java/tiiehenry/android/app/snapshot/main/timeline/TimelineAdapter.kt:195-196`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupItemAdapter.kt:104`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/GroupsAdapter.kt:475`、`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/groupset/GroupSetHeaderBinder.kt:31`。`TextHighlightTest` 只测了 ASCII。
- 方向：在原文上逐位置做大小写不敏感比较（如 `regionMatches(ignoreCase = true)`），区间以原文下标为准，并补含 `İ` 的单测。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v11-verifier | 成立 | `app/…/ui/widget/TextHighlight.kt:12-20` 在 `lowercase()`（Kotlin 固定按 `Locale.ROOT`）得到的副本上 `indexOf`，结尾用原 `query.length` 算，`:36-42` 把区间原样交给原文的 `setSpan`。在 /tmp 用 JDK 21 和 ICU4J 75.1（Android 对 U+0130 的小写交给 ICU）各验了一遍：`"İşCep"` 小写后长 6，`"İstanbul Kart"` 长 14；照抄的 `matchRanges` 分别得到区间 3 until 6 和 10 until 14，按 `SpannableStringInternal.checkRange` 的判断得到 `setSpan (3 ... 6) ends beyond length 5`；`"İş"` 搜 `ş` 同样越界；遍历全部码位，按 `Locale.ROOT` 小写后 UTF-16 长度会变的只有 U+0130。列表过滤 `app/…/main/timeline/TimelineViewModel.kt:47-49`、`app/…/repository/ArchiveSearchFilter.kt:68`、`:102-105` 用逐字符比较的 `contains(ignoreCase = true)`，上述例子都返回 true，条目留在结果里；绑定时的高亮调用在 `app/…/main/timeline/TimelineAdapter.kt:195-196`、`app/…/main/launch/GroupItemAdapter.kt:104`、`app/…/main/launch/GroupsAdapter.kt:484`（观察里的 `:475`，未提交改动挪了行）、`app/…/main/launch/groupset/GroupSetHeaderBinder.kt:31`。这类输入能出现：分组名只去首尾空白并判空（`app/…/main/launch/addgroup/AddGroupBottomSheet.kt:161-163`），应用名来自系统标签。`app-test/…/ui/widget/TextHighlightTest.kt:9-27` 只有 ASCII 用例。补充：只有匹配前面出现 `İ` 时才错位，`"Kart İstanbul"` 搜 `kart` 的区间是对的，不影响判定 |

**方案**

- 问题类：在大小写转换后的副本上取下标，再当成原文下标使用；转换会改变长度的字符让区间错位或越界。
- 不变量：`matchRanges` 对任意输入不抛异常，每个区间都落在原文长度以内；区间对应的原文子串与 query 按 `contains(ignoreCase = true)` 的同一套逐字符规则相等，列表过滤留下的名称，高亮也按同一规则找。
- 改动：`TextHighlight.matchRanges` 不再生成 `lowercase()` 副本，改为在原文上用 `text.indexOf(query, start, ignoreCase = true)`（或逐位置 `regionMatches(..., ignoreCase = true)`）查找，区间为 `index until index + query.length`；`highlight` 不变。
- 不改：两处列表过滤（`TimelineViewModel`、`ArchiveSearchFilter`）和四个调用点不动；`TimelineTextHighlight` 别名不动；不引入按语言区分的大小写规则（土耳其语 i 与 İ 的语言相关配对不在本条范围）。
- 验证：`TextHighlightTest` 新增用例：`matchRanges("İşCep", "cep") == listOf(2 until 5)`、`matchRanges("İstanbul Kart", "kart") == listOf(9 until 13)`、`matchRanges("İş", "ş") == listOf(1 until 2)`、`matchRanges("İşCep", "iş") == listOf(0 until 2)`（与过滤结果一致），并断言每个区间的 `last` 小于原文长度；原有 ASCII 用例保持通过。

**落地**（agent:utils-fixer，2026-11-12）：`matchRanges` 改为在原文上 `indexOf(query, start, ignoreCase = true)`，区间是 `index until index + query.length`，不再做 `lowercase()` 副本。`highlight`、列表过滤和调用点未动。`TextHighlightTest` 增加 İşCep/cep、İstanbul Kart/kart、İş/ş、İşCep/iş，并断言每个区间的 `last` 小于原文长度。未跑测试。需求正文未写入 `snapshot-safety.md`。

## r11-4 `AppDetailsLauncher.open` 不带用户，非当前用户的应用点「详情」会打开当前用户的同名应用，或打开即关

状态：成立。

**观察**（作者：agent:r11-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppDetailsLauncher.kt:11-15`
- 症状：应用页切到其他用户（工作资料、分身用户等）长按应用点详情，或存档页里属于非当前用户的应用点信息按钮，系统设置打开的是当前用户下同一包名的详情页。两个用户都装了时，看到和操作的（强行停止、清除存储）是当前用户那一份；只装在目标用户时，设置在当前用户查不到这个包，详情页打开后立即结束，看起来点了没反应。
- 原因：`open(context, packageName)` 只把 `package:` URI 交给 `startActivity`，`ACTION_APPLICATION_DETAILS_SETTINGS` 按调用方所在用户解析。两个调用方手里都有目标用户：`app/src/main/java/tiiehenry/android/app/snapshot/main/apps/AppsItemPopupMenu.kt:63-72` 同一弹窗的设置按钮把 `appInfo.userId` 传给 `AppConfigFragment`，详情按钮只传包名；`app/src/main/java/tiiehenry/android/app/snapshot/main/launch/popup/ArchiveItemPopupMenu.kt:157-166` 按 `item.appInfo.userId` 判断已安装才启用信息按钮，打开时同样丢掉用户。
- 方向：给 `open` 加 `userId`，目标不是当前用户时改用 `LauncherApps.startAppDetailsActivity` 打开对应资料的详情，打不开就禁用按钮并提示，不再静默打开当前用户的页面。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v11-verifier | 成立 | `app/…/utils/AppDetailsLauncher.kt:11-15` 没有用户参数，只把 `package:` URI 交给 `startActivity`，由本应用所在用户的设置解析。`app/…/main/apps/AppsItemPopupMenu.kt:63-67` 设置按钮传 `appInfo.userId`，`:69-72` 详情按钮只传包名；`app/…/main/launch/popup/ArchiveItemPopupMenu.kt:157-166` 用 `AppStatusHelper.isAppInstalled(item)`（`app/…/utils/AppStatusHelper.kt:62-71`，按 `item.appInfo.userId` 查）决定是否启用，打开时同样丢掉用户。非当前用户的应用确实会出现：应用页的用户标签来自 Root 侧 `appManager.users`（`app/…/main/apps/AppsListComponent.kt:169`），切换走 `:293` 的 `setUserFilter`，分组也带 `userId`。AOSP Settings 主线的 `AppInfoDashboardFragment` 固定用 `UserHandle.myUserId()` 取条目，不读 `EXTRA_USER_HANDLE`，所以给 Intent 加用户也没用；包不在当前用户时，`ApplicationsState.getEntry` 的兜底查询不带 `MATCH_ANY_USER`，返回空，`ensurePackageInfoAvailable` 随即 `finishAndRemoveTask()`，就是打开即关。若设置进程里的应用列表已经加载过（管理员用户按 `MATCH_ANY_USER` 加载），则会显示当前用户的「未安装」条目，同样不是目标用户那一份；厂商设置可能另有差异，不影响判定。前述审查、计划和待处理项没有登记，`docs/systems/snapshot/APPS_TAB_ITEM_POPUP.md:167` 只写了打开 `ACTION_APPLICATION_DETAILS_SETTINGS` |

**方案**

- 问题类：打开系统应用信息时丢掉了目标用户，系统按本应用所在用户解析，非当前用户的应用打开的是别的用户那一份，或者直接关闭。
- 不变量：两处「详情」「信息」按钮只打开 `appInfo.userId` 那一份的系统详情；目标用户无法从本应用打开时，不打开任何其他用户的页面，而是禁用按钮或给出提示。
- 改动：`AppDetailsLauncher.open` 增加 `userId` 参数，并把「走哪条路」抽成纯函数，输入目标用户、本进程用户和 `LauncherApps.getProfiles()` 可达的资料，输出当前用户、同组资料、不可达三种结果。当前用户维持现有 Intent 和 `ACTION_MANAGE_APPLICATIONS_SETTINGS` 回退；同组资料（工作资料、克隆资料等）用 `LauncherApps.startAppDetailsActivity`，用户传 `UserHandle.of(userId)`，组件取 `LauncherApps.getActivityList` 的首个入口，没有入口时用包名构造（系统实现只用其中的包名）；不可达时给出新提示，文案同步三份 `strings.xml`。`AppsItemPopupMenu` 和 `ArchiveItemPopupMenu` 传 `appInfo.userId`，后者的 `btnInfo.isEnabled` 同时看可达性。
- 不改：不经 Root 或 `am start --user` 打开（界面不直接做 Root 操作，后台用户的 Activity 也看不到）；设置按钮（`AppConfigFragment` 已带 `userId`）、卸载和其他按钮不动；当前用户的行为和回退不变。
- 验证：为抽出的路由纯函数新增 JVM 单测，覆盖当前用户、可达资料、不可达三种结果。真机：用 Test DPC 或 Shelter 建工作资料（或启用系统分身），在应用页切到该用户，长按某应用点详情，确认打开的是带资料角标、属于该资料的那一份；存档页里属于该资料的应用点信息按钮，结果相同；只装在完整次级用户里的应用，按钮禁用或给出提示，不再打开当前用户的页面。

**落地**（agent:utils-fixer，2026-11-12）：`open` 现为 `open(context, packageName, userId)`。`resolveAppDetailsRoute` 按目标用户、本进程用户和可达资料返回当前用户、同组资料、不可达。当前用户仍走原来的详情 Intent，失败再退到 `ACTION_MANAGE_APPLICATIONS_SETTINGS`。同组资料用 `LauncherApps.startAppDetailsActivity`；用户句柄取 `getProfiles()` 里对上 `userId` 的那一个，没有启动入口时用 `ComponentName(packageName, packageName)`。`UserHandle.of` 和 `getIdentifier` 是 SystemApi，不在 app 的编译 SDK 里，app 也不依赖 hiddenapi，所以用户号从 `Process.myUid() / 100000` 和 `UserHandle.toString()`（`UserHandle{id}`）得到。不可达或资料页打不开时 Toast `app_details_user_unreachable`，写在三份 `strings_r11.xml`，没有改现有 `strings.xml`。`AppsItemPopupMenu` 的详情按钮传 `appInfo.userId`。`ArchiveItemPopupMenu` 本路未改；工作区里它已经传入 `item.appInfo.userId`。`btnInfo` 仍只按安装状态启用，不可达时由 `open` 提示，不打开别的用户。单测 `AppDetailsRouteTest` 覆盖三种结果。未跑测试，未做真机。需求正文未写入 `snapshot-safety.md`。

## r11-5 版本保留布局里过期天数的提示「0 = 不过期」写死中文，英文界面也显示中文

状态：收窄。

**观察**（作者：agent:r11-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/res/layout/include_version_retention.xml:164`
- 症状：系统语言为英文时，应用配置和分组配置的保留策略区（`app/src/main/res/layout/fragment_app_config.xml:104-105`、`app/src/main/res/layout/fragment_group_config.xml:105-106` 都 include 这份布局）里，过期天数输入框下方的提示仍显示中文「0 = 不过期」。
- 原因：`app:helperText` 写的是中文字面量，三份 `strings.xml` 里没有对应的键，Kotlin 里也没有 `setHelperText` 在运行时覆盖。`docs/guides/getting-started/i18n.md:25`、`:33` 只把同一布局里的单位「个」「天」（第 58、91、130、165 行）登记为已知例外，这句提示不在例外内，违反 `AGENTS.md` 三份 `strings.xml` 同步的规则。
- 方向：提示改用 `@string/` 新键，并同步 `values`、`values-zh-rCN`、`values-en` 三份文件。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v11-verifier | 收窄 | 所述事实都成立：`app/src/main/res/layout/include_version_retention.xml:164` 写的是 `app:helperText="0 = 不过期"`，由 `app/src/main/res/layout/fragment_app_config.xml:104-105` 和 `app/src/main/res/layout/fragment_group_config.xml:105-106` 引入；三份 `strings.xml` 都没有这句的键，核对时它们的未提交改动只加了恢复相关的键；Kotlin 只切换 `tilExtraRetentionDays.isEnabled`（`app/…/main/launch/config/VersionRetentionManager.kt:49`、`:65`、`:157`），没有 `setHelperText`；`docs/guides/getting-started/i18n.md:25`、`:33` 只把单位「个」「天」列为例外。不成立的是级别：这只是输入框下方一行辅助说明没翻译，输入、单位和保存都不受影响；英文用户读不懂时最多不知道 0 表示不过期，填 0 也只会不删，没有数据风险；本次审查里同类的 r06-4（恢复进度里的「(额外)」）记为低。级别：中→低 |

**方案**

- 问题类：布局里用户可见的说明文字写成中文字面量，不走字符串资源，不随系统语言切换。
- 不变量：`include_version_retention.xml` 里除 i18n 指南登记的单位例外之外，没有用户可见的字面量；新键在 `values`、`values-zh-rCN`、`values-en` 三份里一一对应。
- 改动：三份 `strings.xml` 新增一个键（如 `retention_expiry_days_helper`，中文「0 = 不过期」，英文「0 = never expires」）；`include_version_retention.xml:164` 改为 `app:helperText="@string/retention_expiry_days_helper"`。
- 不改：单位「个」「天」仍按 `docs/guides/getting-started/i18n.md` 登记的例外处理，不在本条范围；`VersionRetentionManager` 的启用逻辑和「0 天表示不过期」的语义不动。
- 验证：新增资源守卫单测（照 `LaunchUiSourceGuardTest` 的方式读文件）：扫描 `res/layout/` 下 `android:text`、`android:hint`、`app:helperText`、`app:suffixText` 等属性的取值，断言不含汉字字面量，例外名单只放 i18n 指南已登记的项；同一测试比对三份 `strings.xml` 的键集合相等。手工：系统语言切到英文，打开应用配置和分组配置的保留策略区，过期天数下方显示英文提示。

**落地**（agent:utils-fixer，2026-11-12）：`include_version_retention.xml` 的 `app:helperText` 改为 `@string/retention_expiry_days_helper`。中文「0 = 不过期」，英文「0 = never expires」，写在三份 `strings_r11.xml`，没有改现有 `strings.xml`。单位「个」「天」未动。`R11ResourceGuardTest` 扫描 `res/layout/` 里 `android:text`、`android:hint`、`app:helperText`、`app:suffixText`，汉字字面量只允许「个」和「天」，并比对三份 locale 里全部 `strings*.xml` 的键。未跑测试，未做手工切语言。
