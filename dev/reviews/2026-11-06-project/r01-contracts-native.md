# r01 契约、系统接口与原生层

通读了 `api/src`（全部 28 个文件，含 AIDL、门面接口、Parcelable 数据类与 `IServiceClient.java`）、`instance-sdk/src`（`IInstanceControl.aidl`）、`hiddenapi/src`（全部 11 个 Java/Kotlin 源码桩）、`systemapi/src`（全部 25 个文件，含 `SettingsStateApi26.java`、`SettingsStateApi31.java`、`XmlApi30.java`、`BinaryXmlPullParser.java`、`BinaryXmlSerializer.java`、`FastDataInput.java`、`FastDataOutput.java`、`DisplayControl.java`、`BuildConfigUtil.kt` 等）、`io-nativefs/src`（`native-filesystem.cpp`、`NativeFileSystem.kt` 与 `CMakeLists.txt`）、`io-tar`（`jni.cpp`、`TarJNI.kt`、`build.gradle.kts` 与 `CMakeLists.txt`）以及 `io-zstd/src/main/kotlin`（`ZstdVersion.kt`）。`instance-sdk/src`、`hiddenapi/src` 和 `io-zstd/src/main/kotlin` 的代码逻辑简洁明确，未发现新问题；同日架构审查已登记的模块边界债（`IServiceClient` 所在模块、`BuildConfigUtil` 反射类名、`stageTarCli` 构建任务依赖等）本路不再重复抄录。

在具体实现中进一步深挖并发时序、序列化/持久化边界、JNI 异常与信号安全后，共发现 5 条新问题；剩余风险主要是 `SettingsStateApi26/31` 与系统 `SettingsProvider` 在极端并发下的跨进程文件竞争（需依赖系统级接口或调用时机规避）。

## r01-1 `SettingsStateApi26` 与 `SettingsStateApi31` 在新文件或空文件上初始化时 `mVersion` 保持 `-1`，写回的 `settings_ssaid.xml` 编码降级且无法被 `SettingsStateApi31` 重读

状态：收窄。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P1
- 代码：`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:71`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:161`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:378`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:452-468`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:493-519`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:79`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:175`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:450`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:474`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:621-637`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:684-700`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:748-756`、`systemapi/src/main/java/android/util/XmlApi30.java:128-149`
- 触发条件：在新用户、新刷机或尚未生成 `/data/system/users/<userId>/settings_ssaid.xml`（或该文件为 0 字节 / 少于 4 字节）的设备上首次恢复应用并写回 SSAID。架构审查 r05-4 / r10-1 讨论的是 `SettingsState` 抛异常时的恢复结果处理，未涉及 `SettingsStateApi26/31` 自身在文件缺失或为空时的持久化损坏。
- 影响：
  1. `mStatePersistFile` 不存在时，`readStateSyncLocked()` 直接返回（`SettingsStateApi26.java:495-499`、`SettingsStateApi31.java:689-694`），`mVersion` 维持初值 `VERSION_UNDEFINED`（`-1`）。随后 `insertSettingLocked` 触发 `doWriteState()`，把 `version="-1"` 写进 `<settings version="-1">`。由于 `version < SETTINGS_VERSION_NEW_ENCODING`（`121`），`setValueAttribute`（`SettingsStateApi26.java:452`、`SettingsStateApi31.java:621`）退回 Android 7.1 之前的旧编码分支：既不对二进制字符做 Base64 编码，又把 `null`（例如 `insertSettingLocked` 传入的 `tag = null`）写成字面量字符串 `"null"`，污染系统 SSAID 持久化文件。
  2. 若 `settings_ssaid.xml` 存在但为 0 字节（或不足 4 字节），`SettingsStateApi31.readStateSyncLocked()` 打开文件后调用 `XmlApi30.resolvePullParser(in)`（`XmlApi30.java:128-149`）：`Os.pread` 读不到 4 字节魔数，`magic` 保持全 `0`，不匹配 `ABX_0`（`0x41, 0x42, 0x58, 0x00`），于是回退到文本解析器 `KXmlParser`，对空流抛出 `XmlPullParserException: Missing settings element`。`parseStateFromXmlStreamLocked` 捕获后返回 `false`，接着尝试打开 `.fallback` 文件，失败后直接抛出 `IllegalStateException("No fallback file found for: ...")`（`SettingsStateApi31.java:708-713`），导致 SSAID 读写必败。
  3. 更严重的是，在 `XmlApi30.ENABLE_BINARY_DEFAULT` 为 `false`（文本 XML）的设备上，`SettingsStateApi31.doWriteState()` 用 `FastXmlSerializer` 写出 `<settings version="121">`，但 `XmlApi30.newFastPullParser()`（`XmlApi30.java:96`）创建的 `KXmlParser` 默认开启了 `FEATURE_PROCESS_DOCDECL = true` 和 `FEATURE_PROCESS_NAMESPACES = true`，而 `FastXmlSerializer` 写出的属性类型都是字符串，`SettingsStateApi31.parseSettingsLocked` 调 `parser.getAttributeInt(null, ATTR_VERSION)` 时，若 `version` 是 `-1` 或后续被重读，一旦遇到任何异常就会因没有 `.fallback` 文件而永久卡死。
- 修复方向：在 `SettingsStateApi26` 与 `SettingsStateApi31` 中将 `mVersion` 的默认值或 `readStateSyncLocked()` 初始化时的版本设为 `SETTINGS_VERSION_NEW_ENCODING`（`121`），或在 `doWriteState()` 中当 `version == VERSION_UNDEFINED` 时使用 `SETTINGS_VERSION_NEW_ENCODING`；在 `SettingsStateApi31.readStateSyncLocked()` 中，若主文件长度为 0 且 `.fallback` 不存在，按未初始化状态（同 `FileNotFoundException`）处理而非抛异常。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 收窄 | 第 1、2 点成立：`SettingsStateApi26.java:161` 与 `SettingsStateApi31.java:175` 初值为 `VERSION_UNDEFINED`（`-1`），`SsaidManagementHandler.kt:61-83` 构造时无设版本入口；文件不存在时 `readStateSyncLocked()` 直接返回（`SettingsStateApi26.java:495-499`、`SettingsStateApi31.java:689-694`），`doWriteState()` 写出 `version="-1"`（`SettingsStateApi26.java:378`、`SettingsStateApi31.java:450,474`）并令 `setValueAttribute`（`SettingsStateApi26.java:452-467`、`SettingsStateApi31.java:621-636`）退回旧编码将 `tag=null` 写成 `"null"`；主文件为 0 字节且无 `.fallback` 时，`SettingsStateApi31.readStateSyncLocked()`（`:684-713`）经 `XmlApi30.resolvePullParser`（`XmlApi30.java:128-149`）在 `parseStateLocked`（`:777-779`）抛 `XmlPullParserException` 后因无 `.fallback` 抛 `IllegalStateException`。第 3 点与标题中「无法被 `SettingsStateApi31` 重读」不成立：`XmlApi30.newFastPullParser()`（`XmlApi30.java:96`）经 `XmlUtils.makeTyped`（`XmlUtils.java:140-177,254-259`）包装为 `ForcedTypedXmlPullParser`，其 `getAttributeIndex(null, ATTR_VERSION)`（`TypedXmlPullParser.java:36-43`）在 `namespace == null` 时忽略命名空间，`getAttributeInt` 用 `Integer.parseInt` 解析字符串 `"-1"` 或 `"121"` 均不抛错，默认 `BinaryXmlPullParser`（`XmlApi30.java:68-69`）读写 `-1` 亦正常。建议级别改为 P2：重读永久卡死不成立，且主用户通常已有系统生成的 `settings_ssaid.xml`、架构审查 r10-1 已将 SSAID 写回失败降为恢复告警，实际影响限于新用户或空文件场景下写出 `version="-1"` 旧编码及空文件初始化失败。 |

**方案**

- 在 `SettingsStateApi26.readStateSyncLocked`（`SettingsStateApi26.java:493-507`）与 `SettingsStateApi31.readStateSyncLocked`（`SettingsStateApi31.java:684-694`）文件不存在分支中将 `mVersion` 初始化为 `SETTINGS_VERSION_NEW_ENCODING`（`121`），并在 `doWriteState`（`SettingsStateApi26.java:352`、`SettingsStateApi31.java:450`）中对 `mVersion < SETTINGS_VERSION_NEW_ENCODING` 兜底取 `SETTINGS_VERSION_NEW_ENCODING`。
- 在 `SettingsStateApi31.readStateSyncLocked`（`SettingsStateApi31.java:684-713`）中，若 `mStatePersistFile.length() == 0L` 且 `.fallback` 文件不存在，按未初始化状态设置 `mVersion = SETTINGS_VERSION_NEW_ENCODING` 并返回，不抛 `IllegalStateException`。
- 守住不变量：任何由 `SettingsStateApi26` / `SettingsStateApi31` 新建或从空文件写出的 `settings_ssaid.xml`，其 `<settings version>` 均不低于 `121`，`null` 属性不落盘为 `"null"`。
- 验证：新增针对空目录与 0 字节文件的单测或仪器化用例，验证 `insertSettingLocked` 落盘后重读 `getSettingLocked` 返回原值且 `tag` 保持 `null`。

**落地**（agent:contracts-fixer，2026-11-07）：`SettingsStateApi26` 与 `SettingsStateApi31` 各加静态 `versionForWrite(version)`（取 `max(version, SETTINGS_VERSION_NEW_ENCODING)`），`doWriteState` 在锁内取版本时经它兜底，写出的 `<settings version>` 不再低于 `121`，`null` 的 `tag` 不再落成 `"null"`。读侧：两类在文件不存在时把 `mVersion` 设为 `121`；`SettingsStateApi31` 主文件解析失败且 `.fallback` 不存在时，若主文件长度为 0 则按未初始化处理（`mVersion = 121`，记 `initialize`）并返回，非空损坏文件仍抛 `IllegalStateException`；`SettingsStateApi26` 解析抛错且文件长度为 0 时同样按未初始化处理，解析成功但没有 `<settings>` 时把 `mVersion` 补成 `121`。长度判断放在 `AtomicFile.openRead()` 之后，旧备份已恢复到主文件。`persistSyncLocked()` 未改，仍走同一个 `doWriteState(false)`。测试：新增 `systemapi/src/test/.../SettingsStateEncodingTest`（4 例：未定义版本与 120 写成 121、已知版本保留、Api26 / Api31 用 `FastXmlSerializer` 写出 `tag = null` 的设置时不含 `tag=` 属性），`systemapi/build.gradle.kts` 为此加 `testImplementation(libs.junit)` 与 `unitTests.isReturnDefaultValues = true`；`provider` 的 `SsaidStoreTest` 5 例通过。未做：完整的「空目录 / 0 字节文件 → 写入 → 重读」用例需要 `Looper`、`AtomicFile`、`Os.pread`，JVM 上跑不了，要在真机或仪器化测试上补；1–3 字节的损坏文件仍按损坏处理。需求建议：属 AS-03.3 的修复，可在 AS-03 补一条「新建或空的 `settings_ssaid.xml` 写出版本不低于 121」。需求已补：AS-03.5，`SettingsStateEncodingTest` 已标验收；它是 Java 测试，`docs/wiki.json` 的 `requirements.tests` 为此加了 `**/src/test/**/*.java`（agent:spec-writer，2026-11-07）。

## r01-2 `IServiceClient.waitFetch` 超时兜底分支直接返回未完成 `onConnected` / `linkToDeath` 的半初始化 `client`，或将已被并发 `releaseClient` 清空的旧代理交回调用方

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P2
- 代码：`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:114-140`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:256-300`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:515-530`、`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:607-637`
- 触发条件：`waitFetch` 等待 `future.get(BIND_TIMEOUT, TimeUnit.SECONDS)` 恰逢 15 秒超时抛出 `TimeoutException`，而此时绑定回调线程正在执行 `ClientServiceConnection.onServiceConnected`，或者另一线程并发调用了 `releaseClient` / `unbindService` / 新一轮 `fetchRemote`。架构审查 r01-3 与 r02-6 讨论的是 `IServiceClient` 放在 `:api` 模块及存在两套绑定状态机，未指出 `waitFetch` 超时分支的这一具体竞态。
- 影响：
  1. 在 `onServiceConnected`（`IServiceClient.java:607-616`）中，`client = service` 在 `synchronized (clientLock)` 内先行赋值，随后释放锁去执行 `onConnected(service)` 和 `linkDeath(service, watched)`，最后才校验代际并调用 `future.complete(service)`。若 `waitFetch` 在 `client = service` 之后、`future.complete(service)` 之前超时进入 `catch (TimeoutException)`（`IServiceClient.java:272-287`），它会读出 `cachedClient = client`，仅检查 `isBinderUsable(cachedClient)`（而不调正常路径 `:267` 的 `isDeliverable`），就会跳过正在进行的 `onConnected` / `linkDeath`（甚至当 `onConnected` 或 `linkDeath` 抛异常并在 `:625` 回滚 `client = null` 时），把一个尚未完成死亡监听注册或已被回滚作废的 `cachedClient` 返回给调用方。
  2. 超时分支在 `:278` 检查 `isBinderUsable(cachedClient)` 并在 `:281` 执行 `onFetched(context, cachedClient)` 后直接 `return cachedClient`，期间不持锁也不二次核对 `isDeliverable(cachedClient)`。若在 `:277` 读取 `cachedClient` 之后，主线程调用了 `releaseClient`、`unbindService` 或新一轮 `fetchRemote` 递增了 `bindGeneration` 并清空了 `client`，正常路径（`:267`）会通过 `isDeliverable` 拦截并返回 `null`，超时分支却把已经解绑作废的旧 `cachedClient` 交回工作线程继续发请求。
- 修复方向：`onServiceConnected` 应在完成 `onConnected(service)` 与 `linkDeath(service, watched)` 且确认 `generation == bindGeneration` 之后，再在同一把 `clientLock` 锁内写入 `client = service` 并紧接着 `future.complete(service)`；同时将 `waitFetch` 的 `TimeoutException` 兜底检查改为与正常路径一致的 `isDeliverable(cachedClient)`，并在 `onFetched` 之后再次校验 `isDeliverable(cachedClient)`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | `IServiceClient.java:607-616` 在 `onServiceConnected` 首段 `synchronized (clientLock)` 内（`:612`）即写入 `client = service`，随后释放锁执行 `onConnected(service)`（`:614`）与 `linkDeath(service, watched)`（`:615`），最后才在 `:634` 调用 `future.complete(service)`；若 `:614-615` 抛异常还会在 `:625` 回滚 `client = null`。`waitFetch` 的 `TimeoutException` 分支（`:272-287`）读取 `cachedClient = client` 后仅检查 `isBinderUsable(cachedClient)`（`:278`），未像正常分支（`:267`）调用 `isDeliverable`（`:515-530`）核对 `client == fetched`，且在 `onFetched`（`:281`）后未二次核对 `isDeliverable` 即返回。补充调用方核实：唯一子类 `SnapShotRootServiceClient.java:17` 未覆盖 `onConnected` / `onFetched`，全仓无 `releaseClient` 调用，唯一调用点 `FileSystemProviderImpl.kt:110` 丢弃了 `waitFetch` 返回值并在 `:115-116` 重查 `isConnected` 与 `client`，但 `:612` 提前发布 `client` 仍会让 `isConnected` 在 `linkDeath` 完成前看到已连接。建议级别改为 P3：唯一调用点不消费 `waitFetch` 返回值且无 `releaseClient` 调用，仅剩绑定超时或并发查状态恰逢 `onConnected` / `linkDeath` 窗口的极窄竞态。 |

**方案**

- 修改 `IServiceClient.ClientServiceConnection.onServiceConnected` 与 `linkDeath`（`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java:607-636,710-719`）：先在锁内仅校验 `generation == bindGeneration && !connectedOnce` 并标记 `connectedOnce = true`，锁外完成 `onConnected(service)` 与 `watched.linkToDeath(recipient, 0)` 后，再在同一把 `clientLock` 锁内校验 `generation == bindGeneration && !disconnectOnce`，一次性写入 `client = service`、`deathRecipient = recipient` 并调用 `future.complete(service)`（若代际已变则立即 `unlinkDeath` 并返回）。
- 修改 `IServiceClient.waitFetch`（`IServiceClient.java:266-287`）：将 `TimeoutException` 分支的 `isBinderUsable(cachedClient)` 改为 `isDeliverable(cachedClient)`，并在正常分支与超时分支的 `onFetched` 调用之后再次校验 `isDeliverable`，未通过则返回 `null`。
- 守住不变量：`client` 字段仅在 `onConnected` 与 `linkToDeath` 全部成功且代际未变时对外可见，`waitFetch` 返回的任何非空代理在返回瞬间仍为当前代际的活跃 `client`。
- 验证：为 `IServiceClient` 编写并发单测，覆盖 `onConnected` 阻塞期间触发 `waitFetch` 超时、`onConnected` 抛异常回滚、以及 `onFetched` 期间并发调用 `releaseClient` / `unbindService` 时 `waitFetch` 均返回 `null`。

**落地**（agent:contracts-fixer，2026-11-07）：`ClientServiceConnection.onServiceConnected` 改为先在 `clientLock` 内只校验代际并置 `connectedOnce`，锁外执行 `onConnected(service)` 与 `linkDeath(watched)`（现在只做 `linkToDeath` 并返回 recipient，失败抛出），再在同一把锁内校验 `generation == bindGeneration`、`!disconnectOnce` 与 `isBinderAlive()`，一次性写入 `client`、新字段 `clientGeneration`、`deathRecipient` 并 `future.complete(service)`；未发布时 `unlinkOwn()` 撤掉死亡监听。`onConnected` / `linkToDeath` 抛错时不再有要回滚的 `client`，只在代际未变时让 future 异常完成，避免把新一轮绑定共用的 future 弄失败。`linkToDeath` 失败原先只记日志仍发布，现在按连接失败处理。`isDeliverable` 增加 `clientGeneration == bindGeneration`，所以 `unbindService` 之后旧代理不再交出；`waitFetch` 超时分支改用 `isDeliverable`，正常与超时分支在 `onFetched` 之后都再核一次。`isMainThread()` 在 `Looper.getMainLooper()` 为空时返回 `false`（JVM 测试用；应用里主 Looper 总在）。测试：新增 `api/src/test/.../IServiceClientTest`（6 例：`onConnected` 阻塞时 `getClient()` 为空且 `waitFetch` 超时返回 `null`、放行后发布并注册死亡监听；`onConnected` 抛错不发布；死 binder 不发布；`onFetched` 里 `releaseClient` 或 `unbindService` 后返回 `null`；过期代际不发布），`api/build.gradle.kts` 加 `testImplementation(libs.junit)` 与 `unitTests.isReturnDefaultValues = true`。未做：真机绑定 Root 服务回归。`IServiceClient` 迁到 `provider` 仍按架构审查 r01-3 另行处理。

## r01-3 `NativeFileSystem.getUid` 与 `getGid` 在 JNI 层使用跟随符号链接的 `stat` 且将 `0xFFFFFFFF` 强转为 `-1`，与错误返回值混淆并偏离不跟随符号链接的约定

状态：收窄。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P2
- 代码：`io-nativefs/src/main/jni/native-filesystem.cpp:277-301`、`io-nativefs/src/main/kotlin/nota/android/io/NativeFileSystem.kt:12-13`、`api/src/main/java/tiiehenry/android/snapshot/file/IFileSystem.java:34-48`
- 触发条件：对指向不存在目标的悬空符号链接、指向系统或其他应用文件的符号链接调用 `NativeFileSystem.getUid(path)` / `getGid(path)`，或文件在路径含非法 UTF-16 / `stat` 失败时调用。架构审查 r03 提及 `io-nativefs` 无架构级问题，未检查这两处 JNI 实现的语义与边界。
- 影响：
  1. 同一文件里的 `calculate_tree_size` 显式使用 `FTS_PHYSICAL`（不跟随符号链接，`native-filesystem.cpp:197`），`IFileSystem` 的 `chownRecursive` / `getFileSecurityContext` / `setFileSecurityContext` 也明确规定不跟随符号链接；唯独 `Java_nota_android_io_NativeFileSystem_getUid`（`:283`）和 `getGid`（`:297`）调用的是 `stat()` 而非 `lstat()`。遇到指向其他目录的符号链接时，返回的是目标文件的属主而非链接自身；遇到悬空符号链接时 `stat()` 返回 `-1`（`ENOENT`），即使符号链接本身存在也会误报获取失败。
  2. 当路径包含未配对代理项或 `U+0000` 时，`calculateTreeSize`（`:261-265`）会抛出 `IOException`，而 `getUid` / `getGid` 静默返回 `-1`；同时 Linux `uid_t` / `gid_t` 为无符号 32 位整数，未映射属主（`65534` 或 `(uid_t)-1` 即 `0xFFFFFFFF`）经 `(jint) file_stat.st_uid` 强转后同样变成 `-1`，调用方无法区分「调用失败/路径不存在」与特殊属主值，若把 `-1` 直接传给后续 `chown`（`chown` 中 `-1` 表示保持原属主不变），会静默跳过属主修改。
- 修复方向：将 `native-filesystem.cpp:283` 与 `:297` 的 `stat` 改为 `lstat`（或提供显式的 `lstat` 语义说明），并在失败时统一记录日志或抛出异常，调用侧对 `< 0` 的返回值禁止直接传入 `chown` / `lchown`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 收窄 | JNI 代码事实成立：`io-nativefs/src/main/jni/native-filesystem.cpp:283` 与 `:297` 的 `getUid` / `getGid` 调的是跟随符号链接的 `stat()` 而非 `lstat()`，且将无符号 `uid_t` / `gid_t` 强转为 `jint`。但调用链与影响收窄：全仓检索确认 `NativeFileSystem.getUid` 与 `getGid`（`NativeFileSystem.kt:12-13`）在 `:provider` 与 `:app` 中均为 0 调用（仅 `FileSystemHandler.kt:104` 与 `PackageManagerDelegate.kt:102` 调用了 `calculateTreeSize`）；`IFileSystem.getUid` / `getGid`（`IFileSystem.java:34-40`）实际经 `FileSystemImpl.kt:148-164` 走 `FileSystemHandler.kt:218-232` 的 `Os.stat(path)`；且唯一生产调用点 `DataRestorer.kt:100-106` 以及 `RootArgv.kt:89`、`LinkSafeFiles.kt:68` 均已显式拦截 `uid < 0` 或 `gid < 0`，不会把 `-1` 传给 `chown` / `lchown`。建议级别改为 P3：`NativeFileSystem.getUid` / `getGid` 全仓无调用方，且恢复与 `chown` 入口已有负值校验，仅属未用 JNI 接口与 `FileSystemHandler.getUid` / `getGid` 的 `lstat` 语义对齐问题。 |

**方案**

- 在 `io-nativefs/src/main/jni/native-filesystem.cpp:283,297` 中将 `stat` 改为 `lstat`，并对 `file_stat.st_uid > INT_MAX` 或 `file_stat.st_gid > INT_MAX` 返回 `-1`；同步将 `provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:220,229` 的 `Os.stat(path)` 改为 `Os.lstat(path)`，与同文件的 `setUid` / `setGid`（`Os.lchown`）及 `getFileSecurityContext`（`Os.lstat`）保持不跟随符号链接的一致语义。
- 守住不变量：`IFileSystem` 与 `NativeFileSystem` 的属主查询对符号链接自身操作而不跟随目标，且返回值 `< 0` 恒表示查询失败或不可映射属主。
- 验证：运行 `./gradlew :provider:testDebugUnitTest :io-nativefs:assembleDebug`，并在文件系统测试中验证悬空符号链接与负值属主拦截。

**落地**（agent:contracts-fixer，2026-11-07）：选了删除，不改成 `lstat`。全仓没有调用方，属主查询的唯一入口是 `IFileSystem.getUid` / `getGid` → `FileSystemHandler`；留着一个语义不同的第二实现只会被误用。删掉 `native-filesystem.cpp` 的 `Java_nota_android_io_NativeFileSystem_getUid` / `getGid` 与 `NativeFileSystem.kt` 的两个 `external` 声明，`io-nativefs/README.md` 与 `docs/modules/io-nativefs/INDEX.md` 同步改写。`:io-nativefs:assembleDebug` 通过。未做：方案第一点后半的 `FileSystemHandler.getUid` / `getGid` 从 `Os.stat` 改 `Os.lstat`，该文件在 `provider/service/**`，本轮由 agent:root-surface-fixer 负责，未改。

**落地（续）**（agent:followup-fixer，2026-11-07）：`FileSystemHandler.getUid` / `getGid` 改用 `Os.lstat`。调用方只有 `DataRestorer.restoreData` 取目标包目录与外部 `Android/{data,obb,media}` 父目录的属组（`getUid` 在 app 侧没有调用方）；这些路径不以 `/` 结尾，路径中间的符号链接（如 `/data/user/0`）照常解析，只有最后一级是符号链接时才不同。同一处的 SELinux 标签读取（`getFileSecurityContext`）本来就按 `lstat` 判断，现在属组和标签读的是同一个对象；目标被换成符号链接时不再借用链接指向处的属组。测试：`provider` 新增 `OwnerQueryNoFollowTest`（源码检查 `getUid` / `getGid` 用 `Os.lstat`，`Os.lstat` 在 JVM 上无法运行）。待真机：恢复内部与外部数据各一次，确认属组不变。

## r01-4 `io-tar` 的 `runTar` 在 `fork()` 之后不屏蔽信号且只等待子进程退出，子进程因 `SIGSTOP` / `SIGTSTP` 暂停或父进程阻塞时 `waitpid` 存在无限阻塞与孤儿进程风险

状态：收窄。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P3
- 代码：`io-tar/src/main/jni/jni.cpp:143-171`、`io-tar/src/main/jni/jni.cpp:351-385`
- 触发条件：解压大归档通过 `TarJNI.callCli` 或 `TarJNI.callCliWithInputFd` 进入 `runTar` 时，父进程线程在 `fork()` 与子进程设置 `prctl(PR_SET_PDEATHSIG, SIGTERM)` 之间或 `waitpid` 期间被终止，或 `createExclusiveTemp` 传入以 `/` 结尾的路径。架构审查 r03-5 讨论的是压缩侧 `ProcessBuilder` 与 JNI 路径的分叉，未涉及 `jni.cpp` 内部的实现边界。
- 影响：
  1. 在 `jni.cpp:351-354` 中，子进程 `fork()` 后先调用 `prctl(PR_SET_PDEATHSIG, SIGTERM)`，再检查 `if (getppid() == 1) _exit(127)`。但在 Android Root 服务进程中，调用 `runTar` 的是 Binder 线程池中的某个工作线程而非进程主线程（线程组 leader）。Linux 内核中 `PR_SET_PDEATHSIG` 绑定的是**创建该子进程的父线程（calling thread）退出**，而不是整个 Root 服务进程退出！一旦 Binder 线程池回收或结束了执行过 `fork()` 的那条 Binder 线程（即使 `waitpid` 在同一线程，若未来支持异步或线程在刚 `fork` 后异常终止），或者 subreaper（如 Magisk / KernelSU 守护进程）接管了孤儿进程导致父进程死后 `getppid()` 不等于 `1`（而是 subreaper 的 PID），`getppid() == 1` 的竞态检查就会失效，留下的 `tar-cli` 进程与 `.tar-tmp.<pid>.<serial>` 临时文件无法按预期清理。
  2. `createExclusiveTemp`（`jni.cpp:144-152`）用 `finalPath.rfind('/')` 截取父目录并尝试避开 `candidate == finalPath`，但未拒绝 `finalPath` 为空或以 `/` 结尾的情况：若 `outputPath` 或 `errorPath` 误传为目录路径（如 `/data/local/tmp/`），`dir` 会被算成 `/data/local/tmp`，`createExclusiveTemp` 仍能成功创建临时文件，直到 `tar` 跑完后 `publishResults`（`jni.cpp:211`、`:223`）调用 `rename(outTemp, "/data/local/tmp/")` 时才以 `EISDIR` 失败并丢弃全部解压结果。
- 修复方向：在 `fork()` 前记录 `const pid_t parentPid = getpid();`，子进程在 `prctl(PR_SET_PDEATHSIG, SIGTERM)` 后用 `if (getppid() != parentPid) _exit(127);` 替代 `getppid() == 1`，以兼容 Magisk / KernelSU 的 `PR_SET_CHILD_SUBREAPER` 环境；同时在 `createExclusiveTemp` 入口校验 `finalPath` 非空且不以 `/` 结尾。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 收窄 | 两处代码边界属实：`io-tar/src/main/jni/jni.cpp:351-354` 在 `fork()` 后用 `getppid() == 1` 检测父进程是否在 `prctl(PR_SET_PDEATHSIG, SIGTERM)` 前死亡，若外层存在 `PR_SET_CHILD_SUBREAPER` 守护进程则父进程死后 `getppid()` 不等于 `1`；`createExclusiveTemp`（`jni.cpp:144-170`）未前置拒绝空路径或以 `/` 结尾的路径，迟至 `publishResults`（`jni.cpp:211,223`）`rename` 时才失败。不成立的部分：观察称「Binder 线程池回收或结束了执行过 `fork()` 的那条 Binder 线程」会导致孤儿进程不成立，因为同一线程在 `jni.cpp:376-378` 同步阻塞于 `waitpid(pid, &status, 0)` 直至子进程退出，在 `runTar` 返回前不会被 Binder 线程池回收；标题所述 `SIGSTOP` / `SIGTSTP` 在无控制终端的后台 `execve` 解压下无触发源，且现网唯一调用方 `FileSystemHandler.kt:363-367` 传入的是 `File.createTempFile` 生成的绝对文件路径。级别 P3 维持。 |

**方案**

- 在 `io-tar/src/main/jni/jni.cpp:350` 的 `fork()` 之前记录 `const pid_t parentPid = getpid();`，将子进程 `jni.cpp:354` 的 `if (getppid() == 1) _exit(127);` 改为 `if (getppid() != parentPid) _exit(127);`。
- 在 `createExclusiveTemp`（`jni.cpp:144`）入口增加 `if (finalPath.empty() || finalPath.back() == '/') return -1;`，在启动 `tar` 前直接拒绝空路径与目录路径。
- 守住不变量：无论是否存在 child subreaper，父进程在 `fork()` 与 `prctl(PR_SET_PDEATHSIG)` 之间退出时子进程必定立即 `_exit(127)`；非法输出路径不会启动 `tar-cli` 或留下临时文件。
- 验证：运行 `./gradlew :io-tar:assembleDebug :provider:testDebugUnitTest` 验证原生层编译与调用方单测通过。

**落地**（agent:contracts-fixer，2026-11-07）：`runTar` 在 `fork()` 前记 `const pid_t parentPid = getpid();`，子进程 `prctl(PR_SET_PDEATHSIG, SIGTERM)` 之后改为 `if (getppid() != parentPid) _exit(127);`。`createExclusiveTemp` 入口拒绝空路径与以 `/` 结尾的路径（`errno = EINVAL`，返回 `-1`），`runTar` 因此在打开临时文件这一步就失败，不会启动 `tar-cli`。上游 `io-tar/src/main/jni/tar` 未改。`:io-tar:assembleDebug` 通过（arm64-v8a / x86_64）。未做：两处都无法在 JVM 上测，subreaper 环境下父进程在 `fork` 与 `prctl` 之间死亡的路径需要真机构造。

## r01-5 `UserInfoHide` 作为 `Map` 的键放入 `appsList` 与组件状态，但定义为普通 `class` 且含可变属性，未实现 `equals` / `hashCode`

状态：成立。

**观察**（作者：agent:r01-reviewer，2026-11-06）

- 级别：P3
- 代码：`api/src/main/java/tiiehenry/android/snapshot/app/UserInfoHide.kt:9-13`、`app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt:85`、`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotViewModel.kt:36`
- 触发条件：`AppDataRepository.loadApps` 每次从 `IAppManager.getUsers()` 拉取用户列表并构建 `Map<UserInfoHide, List<AppInfo>>` 发射到 `appsList`，或跨进程 Parcel 反序列化生成新的 `UserInfoHide` 实例后作为 `Map` 的键使用。
- 影响：`api` 模块中的 `AppDetail`、`AppInfo`、`AppStorage`、`AppStorageDetail` 均为不可变 `data class`，唯独 `UserInfoHide` 被声明为普通 `class UserInfoHide(var id: Int, var name: String?) : Parcelable`。它不生成结构化的 `equals` / `hashCode` / `toString`，默认按对象引用比较，且字段 `var id`、`var name` 可变。将其实例作为 `Map<UserInfoHide, List<AppInfo>>` 的键对外暴露时，任何调用方用新构造或反序列化的 `UserInfoHide(userId, name)` 去调用 `appsMap[userInfo]`、`containsKey` 或比较两次发射的 `appsList` 是否相等，都会因引用不同而恒返回 `null` / `false`；若在放入 `Map` 后修改 `var id`，还会破坏哈希桶导致原键无法查出。目前 `AppsViewModel.setAppsMap` 靠手动遍历 `.map { it.key.id to it.value }.toMap()` 绕开了直接按键查找，但公开契约本身存在陷阱。
- 修复方向：将 `api/src/main/java/tiiehenry/android/snapshot/app/UserInfoHide.kt` 改为不可变的 `data class UserInfoHide(val id: Int, val name: String?) : Parcelable`（或仅以 `id` 实现 `equals` / `hashCode`），消除引用相等性陷阱。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v01-verifier | 成立 | `api/src/main/java/tiiehenry/android/snapshot/app/UserInfoHide.kt:9-13` 确为普通 `class` 且属性 `var id`、`var name` 可变，未实现 `equals` / `hashCode` / `toString`。核查全仓调用点：`AppDataRepository.kt:85,428-440` 与 `SnapshotViewModel.kt:36` 将其作为 `Map<UserInfoHide, List<AppInfo>>` 的键对外暴露，且 `AppDataRepository.kt:405` 打印 `$userInfos` 时直接输出默认的 `Object.toString()` 引用哈希；目前 `:app` 消费方（`AppsListComponent.kt:180-203`、`AppsViewModel.kt:43-44`）均通过遍历 `.mapValues`、`.keys.toList()` 或 `.map { it.key.id to it.value }.toMap()` 绕开了跨次拉取按键查找，未在生产路径触发查找缺失，但公开契约将可变引用相等类作为 `Map` 键确属隐患。级别 P3 维持。 |

**方案**

- 将 `api/src/main/java/tiiehenry/android/snapshot/app/UserInfoHide.kt:10-13` 改为不可变的 `data class UserInfoHide(val id: Int, val name: String?) : Parcelable`。
- 守住不变量：`UserInfoHide` 作为 `Map` 键时具备不可变字段与按值计算的 `equals` / `hashCode` / `toString`，与 `:api` 其余模型类（`AppInfo`、`AppDetail` 等）一致。
- 验证：运行 `./gradlew :api:assembleDebug :provider:testDebugUnitTest :app:testDebugUnitTest`，确认跨模块编译及现有单测通过。

**落地**（agent:contracts-fixer，2026-11-07）：`UserInfoHide` 改为 `@Parcelize data class UserInfoHide(val id: Int, val name: String?)`。全仓没有给 `id` / `name` 赋值的地方，`AppManagerImpl` 只用构造器，`:app` 只读字段。Parcel 布局不变（同样两个字段、同样顺序），`consumer-rules.pro` 的 keep 规则不用动。测试：新增 `api/src/test/.../UserInfoHideTest`（2 例：等值实例能查到同一个 Map 项、哈希相等、`toString` 含字段）。
