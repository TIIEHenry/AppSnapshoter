# r02 隐藏 API 与系统源码移植

审查了本路前缀里的 38 个文件：`hiddenapi/src` 的 11 个 Java/Kotlin 桩与清单；`systemapi/src/main` 的 25 个源码，其中 `SettingsState*`、`XmlApi30`、`BinaryXml*`、`FastData*`、`TypedXml*`、`XmlObjectFactory`、`IoUtils`、`DisplayControl`、`BuildConfigUtil` 逐行读过，`XmlUtils`、`KXmlParser`、`SystemProperties` 读了项目调用到和改过的部分，`FastXmlSerializer`、`KXmlSerializer`、`HexDump`、`HexEncoding`、`ModifiedUtf8`、`StringPool`、`Xml*Wrapper` 确认是未改动的 AOSP 代码；`systemapi/src/test` 的 1 个单测。前缀内的未提交改动（`SettingsStateApi26.java`、`SettingsStateApi31.java` 与新增的 `systemapi/src/test/`）对照 diff 看过，方向与 2026-11-06 项目审查 r01-1 的方案一致。隐藏 API 签名、与框架同名的类和真实 `SettingsState` 的文件格式，对照了本机 SDK 源码 android-30/31/33/34/35/36。跳过的已登记问题：2026-10-24 的 r04-1～r04-5；2026-11-06 项目审查 r01-1、r02-1（含其落地记录里 system_server 内存表回写的限制）；2026-11-06 架构审查 r01-5。本路共发现 4 条。

看过但不报：`hiddenapi` 里实际被调用的隐藏方法（`getInstalledPackagesAsUser(int, int)`、`getPackageInfoAsUser`、`getApplicationInfoAsUser`、运行时权限的授予、撤销与标志读写、`permissionToOpCode`、`setMode`、`UserManager.get` / `getUsers`、`ActivityThread.systemMain` / `getSystemContext`）在 SDK android-30～36 上签名都在；`UserInfo` 桩与框架类同名，运行时用的是框架类，其 `id`、`name`、`CREATOR` 都标了 `@UnsupportedAppUsage`，app 进程可以访问。`FastDataOutput.writeInternedUTF` 用有符号 `Short` 存引用，要超过 32768 个不同名字才会错位，SSAID 文件只有十几个标签和属性名。API 34+ 的系统用 Modified UTF-8 写 ABX 字符串，项目副本按标准 UTF-8 读写，差异只在 U+0000 和增补字符，这类值在 `SettingsState` 层已经转成 Base64。Root 进程改写后 `settings_ssaid.xml` 的属主变成 root、权限位随 su 的 umask，常见的 022 下 system_server 仍能读，没能坐实后果。`AtomicFile.openRead()` 的任何打开失败都抛 `FileNotFoundException` 并被当成「没有文件」，但主流 root 方案下读不到现有文件的情形很少。双方同时写 `.new` 的竞争按 2026-11-06 项目审查 r01 引言里的残余风险处理。

## r02-1 API 34 起 `XmlApi30` 的文本 XML 路径链接到框架 `XmlUtils.makeTyped` 时抛 `NoSuchMethodError`，读写 SSAID 会让 Root 服务进程中止

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-07）

- 级别：中
- 代码：`systemapi/src/main/java/android/util/XmlApi30.java:96`、`systemapi/src/main/java/android/util/XmlApi30.java:148`、`systemapi/src/main/java/android/util/XmlApi30.java:176`、`systemapi/src/main/java/android/util/XmlApi30.java:211`、`systemapi/src/main/java/com/android/internal/util/XmlUtils.java:254`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:775`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:778`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:731`
- 症状：Android 14 及以上（API 34+），只要 `/data/system/users/<id>/settings_ssaid.xml` 是文本 XML，或者文件不足 4 字节，每次 `getPackageSsaidAsUser` / `setPackageSsaidAsUser` 都会在构造 `SettingsStateApi31` 时抛 `NoSuchMethodError`。`persist.sys.binary_xml=false` 的设备上 system_server 写的就是文本（它经 `Xml.resolveSerializer` 写盘，见 android-31/33 `SettingsState.java:802`；开关见 android-34/36 `android/util/Xml.java` 的 `ENABLE_BINARY_DEFAULT`），被其他工具写成文本的文件也一样。这个 `Error` 穿出 Binder 事务，Root 服务进程被中止：备份记不下 SSAID，恢复写不回 SSAID，同一进程里其他正在进行的 Root 操作一起中断，之后每次 SSAID 调用都会重复。API 31–33 不受影响。
- 原因：移植的 `com.android.internal.util.XmlUtils` 与设备启动类路径上的框架类同名。Root 进程里加载 APK 的类加载器先委托启动类加载器，运行时链接到的是框架版本，项目里的 `XmlUtils.java` 不会被加载。`XmlApi30.newFastPullParser()`（`:96`）和 `newFastSerializer()`（`:176`）按项目副本的签名（`XmlUtils.java:131`、`:254`）编译，调用描述符的返回类型是 `android.util.TypedXmlSerializer` / `android.util.TypedXmlPullParser`；框架从 API 34 起把这两个 `makeTyped` 的返回类型改成了 `com.android.modules.utils.TypedXmlSerializer` / `TypedXmlPullParser`（本机 SDK 源码 android-34/35/36 `com/android/internal/util/XmlUtils.java:30-31` 及两个 `makeTyped`；android-31/33 仍是 `android.util.*`），链接因此失败。`resolvePullParser` 在魔数不是 `ABX\0` 时走 `newFastPullParser`（`XmlApi30.java:148`），`resolveSerializer` 在 `ENABLE_BINARY_DEFAULT` 为 false 时走 `newFastSerializer`（`:211`）。`parseStateFromXmlStreamLocked` 只接 `XmlPullParserException | IOException`（`SettingsStateApi31.java:778`），provider 的 `SsaidManagementHandler` 只接 `Exception`，`Binder.execTransactInternal` 只接 `RemoteException|RuntimeException`（android-34 `android/os/Binder.java:1346`）；`Error` 到了原生层，AOSP 的 Binder 对事务里抛出的 `java.lang.Error` 直接中止进程。和旧编号的关系：2026-11-06 项目审查 r01-1 刚补的空文件分支（`SettingsStateApi31.java:731-736`）在 API 34+ 上走不到，0 字节文件会先抛这个 `Error`。`systemapi` 的 JVM 单测加载的是项目副本，测不出来。
- 方向：文本路径不要再经过与框架同名的 `com.android.internal.util.XmlUtils`，把类型化包装（最好连同其余移植的 XML 类）挪到项目自有的包名下，并在 SSAID 读写入口把 `LinkageError` 按失败处理。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | 活码与观察一致：`systemapi/src/main/java/android/util/XmlApi30.java:96`、`:176` 按项目副本 `systemapi/src/main/java/com/android/internal/util/XmlUtils.java:131`、`:254` 的签名调用 `makeTyped`（返回 `android.util.TypedXml*`），魔数不是 `ABX\0`（含 0–3 字节文件）时经 `:148`、`ENABLE_BINARY_DEFAULT` 为 false 时经 `:211` 走文本路径；`provider/build.gradle.kts:63` 以 `implementation(project(":systemapi"))` 把这些类打进 APK，`app/build.gradle.kts:26` 的 release 也是 `isMinifyEnabled = false`，类名不会被改。本机 SDK 源码里框架 `com/android/internal/util/XmlUtils.java` 的两个 `makeTyped` 在 android-31/33（`:129`、`:252`）返回 `android.util.TypedXml*`，android-34/35/36 改为 `com.android.modules.utils.TypedXml*`（android-34 `:30-31`、`:130`、`:253`）；android-34 起框架里已没有 `android/util/TypedXml*`、`com/android/internal/util/BinaryXml*` 和 `FastData*`，所以二进制路径用的是 APK 里的副本、照常可用，只有文本路径链接框架 `XmlUtils` 时找不到这个描述符。用 javap 看 libsu 6.0.0：Root 进程由 `CLASSPATH=… /system/bin/app_process … RootServerMain` 启动，服务类经 `createPackageContextAsUser(...).getClassLoader().loadClass()` 加载，都是先查启动类路径的 `PathClassLoader`。传播链：构造器 `systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:268-269` 调 `readStateSyncLocked`，`:775` 抛出后 `:778` 只接 `XmlPullParserException \| IOException`，`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:27`、`:54` 只接 `Exception`，`provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapshotRootService.kt:47-52` 的 `onTransact` 不兜底，android-34 `android/os/Binder.java:1346` 只接 `RemoteException\|RuntimeException`；原生层遇到 `java.lang.Error` 中止进程是按 AOSP `android_util_Binder.cpp` 推理，未上真机。0 字节文件在 API 34+ 上先在 `:775` 抛错，`:731-736` 的空文件分支确实到不了。补一处细节：写路径 `:211` 抛出的链接错误会被 `SettingsStateApi31.java:521` 的 `catch (Throwable t)` 接住，只让 `persistSyncLocked()` 返回 false，不中止进程；文件不存在且 `persist.sys.binary_xml=false` 时表现为写回失败。快照侧 `app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:630-634` 把 Root 进程死亡带来的异常记为读取失败。`dev/` 下没有登记过框架同名类遮蔽；本次 r04-1 是 `Os.fcntlInt` 的另一个缺陷，不算重复。级别中维持。 |

**方案**

- 问题类：项目里与框架启动类路径同名的移植类（`com.android.internal.util.*`、`com.android.org.kxml2.*`、`libcore.*`，API 31–33 上还有 `android.util.TypedXml*`）在 Root 进程里一律让位给框架版本，按项目副本签名编译的调用在框架改了签名的版本上链接失败；SSAID 入口只接 `Exception`，`LinkageError` 穿出 Binder 事务使 Root 进程中止。
- 不变量：SSAID 读写路径上的类型化包装、解析器和序列化器都来自项目自有包名，在 API 31–36 和 JVM 单测里执行同一份代码，不依赖框架隐藏类的签名；API 34+ 上文本 XML、0–3 字节的 `settings_ssaid.xml` 与二进制文件一样能读写（0 字节仍按 2026-11-06 项目审查 r01-1 当新文件）；任何 `Throwable` 都不穿出 `SsaidManagementHandler` 的两个 Binder 方法：读失败转成 `IllegalStateException`（经 Binder 传回，快照记读取失败），写失败返回 false（恢复给出 SSAID 告警）。
- 改动：至少把 `XmlUtils` 里的 `ForcedTypedXmlPullParser`、`ForcedTypedXmlSerializer` 和两个 `makeTyped`，连同 `TypedXmlPullParser`、`TypedXmlSerializer` 移到项目自有包（例如 `tiiehenry.android.snapshot.systemapi.xml`），`XmlApi30.newFastPullParser()`、`newFastSerializer()` 直接构造自有包装；SSAID 路径上其余移植的 XML 类（`BinaryXml*`、`FastData*`、`FastXmlSerializer`、`Xml*Wrapper`、`KXmlParser`、`XmlObjectFactory`）一并迁过去，`SettingsStateApi31` 改引用新包。`SsaidManagementHandler.getPackageSsaidAsUser`、`setPackageSsaidAsUser` 的 catch 扩到 `LinkageError`（或 `Throwable`），分别转成 `IllegalStateException` 和 false。`systemapi/README.md` 与 `docs/modules/systemapi/INDEX.md` 写明：框架包名下的类在设备上被框架版本遮蔽，只能当编译期桩，不能放要在设备上执行的实现。
- 不改：`hiddenapi` 里按框架签名声明的桩和 `android.os.SystemProperties`（它们本来就要链接到框架）；`ENABLE_BINARY_DEFAULT` 按 `persist.sys.binary_xml` 选格式；`readStateSyncLocked` 的 `.fallback` 流程和 r01-1 的空文件处理；Api26 的文本解析（见 r02-3）；与 system_server 的跨进程写竞争（2026-11-06 项目审查 r01 引言和 r02-1 落地记录里的残余风险）。
- 验证：`provider` 加 JVM 单测，经 `SsaidManagementHandler` 的内部构造器注入 `openState` 抛 `NoSuchMethodError` 的 `SsaidStore`，断言 `getPackageSsaidAsUser` 抛 `IllegalStateException`、`setPackageSsaidAsUser` 返回 false（后者的失败分支调 `LogHelper.e`，`provider` 单测没开 `unitTests.isReturnDefaultValues`，需要先开或换掉日志点）。`systemapi/src/test` 加一条读源文件的守护测试，断言 `XmlApi30.java`、`SettingsStateApi31.java` 和新包里的类不再引用 `com.android.internal.`、`com.android.org.`、`libcore.` 与 `android.util.Typed` 开头的类：JVM 上总是加载项目副本，跑不出遮蔽，而 `XmlApi30` 的静态字段读 native 的 `SystemProperties`，也不能在 JVM 上直接调用。`SettingsStateEncodingTest.api31NullTagIsNotWrittenAsLiteralNull` 随迁包改引用，`SsaidStoreTest` 5 例照常通过。真机：API 34、35、36 各一台 root 设备，先备份 `/data/system/users/0/settings_ssaid.xml`，用 `abx2xml` 转成文本（或 `setprop persist.sys.binary_xml false` 后让系统重写），做一次单应用快照和恢复，确认清单 SSAID 为已保存、恢复没有 SSAID 告警、logcat 没有 `java.lang.Error thrown during binder transaction`、Root 进程 pid 不变；再截成 0 字节重复一次，确认按新文件写出且 `version` 不低于 121；测完还原文件。API 31–33 上用二进制和文本文件各回归一次。

**落地**（agent:ssaid-read-fixer，2026-11-12）：未改：待真机确认。没有把 XML 类搬出框架包名，没有改 `XmlApi30` 的链接方式，没有写框架遮蔽那段文档。

## r02-2 读 SSAID 时用 `AtomicFile.openRead()`，会删掉 system_server 正在写的 `settings_ssaid.xml.new`，系统那次写盘悄悄丢失

状态：收窄。

**观察**（作者：agent:r02-reviewer，2026-11-07）

- 级别：低
- 代码：`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:706`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:708`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:729`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:521`
- 症状：Root 进程每次读写 SSAID 都先构造 `SettingsState` 重读文件（制作快照时每个应用读一次，恢复写回前也读一次），读的时候对系统文件调用 `AtomicFile.openRead()`。如果这时 system_server 正在写同一个文件（应用第一次读 ANDROID_ID、应用被卸载都会触发），它的 `settings_ssaid.xml.new` 会被删掉。system_server 的改名失败只打日志，仍当作写成，不会重写；这次 SSAID 改动要等下一次 SSAID 变动才会落盘，期间重启的话，刚生成 SSAID 的应用会拿到新的 ANDROID_ID。
- 原因：`AtomicFile.openRead()` 不是纯读。API 30 起它在主文件和 `.new` 同时存在时删除 `.new`（本机 SDK 源码 android-30/34/36 一致，android-34 `android/util/AtomicFile.java:255-259`），前提是读和写都在同一个进程里串行。system_server 写这个文件用的也是 `AtomicFile`（android-33 `SettingsState.java:797-800`），`finishWrite` 改名失败只记日志（android-33 `AtomicFile.java:184`、`:350-351`），随后照样置 `wroteState = true`（android-33 `SettingsState.java:843-845`）。移植的 `readStateSyncLocked` 原样沿用了 system_server 内部的读法，现在却在另一个进程里执行。和已登记内容的关系：2026-11-06 项目审查 r01 引言把与 SettingsProvider 的跨进程文件竞争列为残余风险，说的是双方并发写、要靠系统接口或调用时机规避；这里是只读路径破坏系统的写盘，可以在本地避免。
- 方向：读系统文件时不用 `AtomicFile.openRead()`，直接只读打开主文件（存在遗留 `.bak` 时只读 `.bak`），读路径不删除、不改名目录里的任何文件。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 收窄 | 机制成立：`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:706-708`、`:729` 和 `SettingsStateApi26.java:521` 读文件都经框架 `AtomicFile.openRead()`；本机 SDK 源码 android-30/33/34/36 一致，android-34 `android/util/AtomicFile.java:255-259` 在主文件与 `.new` 并存时删 `.new`，`:172-188` 的 `finishWrite` 改名失败只经 `:338-353` 的 `rename` 打日志；system_server 写这个文件也用 `AtomicFile`（android-33 `com/android/providers/settings/SettingsState.java:797-802`），`:843-845` 在 `finishWrite` 之后照样置 `wroteState = true`。不成立的是后果：android-33 `com/android/providers/settings/SettingsProvider.java:2762-2821` 的应用 SSAID 是 `HmacSHA256(userkey, 签名)` 取前 64 位，这次写盘丢了、重启后按同一 `userkey` 会算出同一个值，应用不会「拿到新的 ANDROID_ID」；卸载触发的删除（`:3222-3228`）开机时由 `syncSsaidTableOnStartLocked`（`:2823-2855`）再做一次；instant app 的 ID 由 PMS 保存。真正补不回来的只有某个用户第一次生成随机 `userkey`（`:2739-2756`）的那次写，而且要恰好落在 Root 进程读文件的毫秒级窗口里。只读调用改动系统目录这一点仍是缺陷；2026-11-06 项目审查 r01 引言说的「跨进程文件竞争」指双方并发写，没有登记这条只读路径，不判已知。级别低维持。 |

**方案**

- 问题类：读系统 `settings_ssaid.xml` 用了会改目录的 `AtomicFile.openRead()`：API 30 起它删除 `.new`，遇到遗留的 `.bak` 还会改名盖回主文件，Root 进程的只读调用因此能吃掉 system_server 正在进行的一次写盘。
- 不变量：`SettingsStateApi26` / `SettingsStateApi31` 构造时的读取（主文件和 `.fallback`）不删除、不改名、不创建目录里的任何文件；读到的内容符合 `AtomicFile` 的提交语义：存在 `.bak` 时读 `.bak`（旧实现下写到一半的主文件不可信），否则读主文件，`.new` 一律当作未提交而忽略；2026-11-06 项目审查 r01-1 的「不存在或 0 字节按新文件」判断针对实际打开的那个文件。
- 改动：在 `systemapi` 加一个只读打开的辅助函数（`.bak` 存在就打开 `.bak`，否则打开主文件，都不存在抛 `FileNotFoundException`），替换 `SettingsStateApi31.readStateSyncLocked` 的 `:706-708`、`:729` 和 `SettingsStateApi26.readStateSyncLocked` 的 `:521`；Api31 `:731` 的长度判断、Api26 `:514` 的存在判断和 `:537` 的长度判断改为看实际打开的那个文件。
- 不改：写路径继续用 `AtomicFile.startWrite` / `finishWrite` / `failWrite`；Api31 从 `.fallback` 解析成功后拷回主文件（`:741-759`）保持现状；双方同时写 `.new`、以及 system_server 内存表下次写盘盖掉我们的写入，仍按 2026-11-06 项目审查 r01 引言和 r02-1 落地记录里的残余风险处理。
- 验证：`systemapi/src/test` 给辅助函数加 JVM 单测（只用 `java.io.File` 和临时目录）：主文件加 `.new` 时读到主文件内容且 `.new` 仍在；主文件加 `.bak` 时读到 `.bak` 内容且两个文件都在、内容不变；只有 `.bak` 时读 `.bak`；都不存在抛 `FileNotFoundException`。真机：API 30 以上的 root 设备先备份 `settings_ssaid.xml`，在旁边放一个内容任意的 `settings_ssaid.xml.new`，做一次会读 SSAID 的单应用快照，确认 `.new` 仍在、清单 SSAID 正常；测完删掉 `.new` 并核对主文件没变。

**落地**（agent:ssaid-read-fixer，2026-11-12）：已改代码。`SettingsStateApi26` / `Api31` 已不在树里，读取改在 `provider/.../handler/SsaidFile.kt`：新增 `readCommittedSsaid`，同目录的「主文件名.bak」是普通文件就只读它，否则只读主文件，都不是普通文件就抛 `FileNotFoundException`；不删除、不改名、不创建，`.new` 不打开。`SystemSsaidFile.read()` 改为调用它，`FileNotFoundException` 仍变成 null。写路径仍是 `replaceOwnedFile`，未加「`.new` 与 `.bak` 都不存在」的核对。测试 `SsaidCommittedReadTest`：`main file plus new is read from the main file and new stays`、`main file plus bak is read from bak and both files keep their bytes`、`only bak is read`、`missing main and bak throw FileNotFoundException`。未跑测试。需求建议 AS-45，仍未写入 `docs/requirements/snapshot-safety.md`。未做：API 30 以上真机在 `settings_ssaid.xml.new` 旁做一次读 SSAID 的快照，确认 `.new` 仍在。

## r02-3 API 28–30 上 `SettingsStateApi26` 把截断的文本 `settings_ssaid.xml` 当成完整文件：r04-3 补在 `KXmlParser` 副本上的检查被框架类遮蔽，Api26 自己也不检查

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-07）

- 级别：低
- 代码：`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:530`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:556`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:576`、`systemapi/src/main/java/com/android/org/kxml2/io/KXmlParser.java:378`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:804`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:847`
- 症状：API 28–30 上，`settings_ssaid.xml` 如果在两个标签之间被截断，Api26 照常读完，只保留截断点之前的条目，不报错。制作快照时截断点之后的应用被读成「没有 SSAID」，不会按读取失败记进清单；恢复写回会把这份残缺表连同新条目整份写回。
- 原因：Api26 用 `android.util.Xml.newPullParser()`（`SettingsStateApi26.java:530`），在设备上经 `XmlObjectFactory` 得到启动类路径里的 `com.android.org.kxml2.io.KXmlParser`（android-30 `android/util/Xml.java:90-95`），它在文件尾直接返回 `END_DOCUMENT`，不看是否还有未闭合的标签（android-30/34/36 `com/android/org/kxml2/io/KXmlParser.java:377-378`）。2026-10-24 r04-3 的修复给项目自己的 `KXmlParser` 副本加了「深度大于 0 就抛错」（`KXmlParser.java:378-382`），但这个类与框架同名，类加载先委托启动类加载器，副本在设备上不会被加载；`systemapi/README.md` 写的「`KXmlParser` 在标签尚未闭合时遇到文件尾会抛出 `XmlPullParserException`」在运行时并不成立。Api31 另有兜底：没读到 `<settings>`、或循环因 `END_DOCUMENT` 退出就抛错（`SettingsStateApi31.java:804-806`、`:847-849`）。Api26 的 `parseStateLocked` / `parseSettingsLocked`（`:556-566`、`:576-604`）没有这层检查，遇到 `END_DOCUMENT` 就正常返回。和旧编号的关系：r04-3 的问题类在 Api26 上仍然存在。
- 方向：Api26 照 Api31 补上「缺 `<settings>`、或根元素闭合前遇到 `END_DOCUMENT` 就抛 `XmlPullParserException`」，不再依赖移植的 `KXmlParser`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | 活码与观察一致：`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:530` 用公开的 `android.util.Xml.newPullParser()`，本机 SDK android-30 `android/util/Xml.java:90-95` 经 `XmlObjectFactory` 创建框架 `KXmlParser`，整条链在启动类路径内解析，APK 里的副本走不到；框架 `com/android/org/kxml2/io/KXmlParser.java:377-378`（android-30/34/36 相同）在文件尾直接返回 `END_DOCUMENT`，与项目副本 diff 只差格式和 `systemapi/src/main/java/com/android/org/kxml2/io/KXmlParser.java:378-382` 的深度检查。Api26 的 `parseStateLocked`（`:556-566`）和 `parseSettingsLocked`（`:576-604`）遇到 `END_DOCUMENT` 正常返回，`:533-535` 还把没有 `<settings>` 的文件当成空表；对照 Api31 有 `SettingsStateApi31.java:804-806`、`:847-849`。后果按代码成立：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:636-637` 把读成功但为空记成 `SIDE_STATE_NONE`，不是读取失败（AS-03.1 要求读取失败不当成「没有」）；写回经 `provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:84-85` 把残缺的 `mSettings` 整份写回。`systemapi/README.md` 第 3 行和 `docs/modules/systemapi/INDEX.md:50` 说 `KXmlParser` 遇到未闭合标签会抛错，在设备上不成立。不判已知：[2026-10-24 r04-3](../2026-10-24/review-2026-10-24-r04-systemapi.md) 的代码与方案只覆盖 Api31 和 `KXmlParser` 副本，2026-10-24 总表已把它记为落地，Api26 是那次修复漏掉的缺口。触发要有非原子的外部写入或文件系统损坏，而且恰好截在两个标签之间（系统和本项目都经 `AtomicFile` 写）；android-30 的系统 `com/android/providers/settings/SettingsState.java:1048`、`:1073`、`:1096` 同样不查截断。级别低维持。 |

**方案**

- 问题类：Api26 的文本解析分不清「根元素正常闭合」和「流提前结束」，截断的 `settings_ssaid.xml` 被当成完整状态；它依赖的框架 `KXmlParser` 不查未闭合标签，2026-10-24 r04-3 补在项目副本上的检查在设备上用不到。
- 不变量：Api26 只有读到 `<settings>` 并遇到与它配对的 `END_TAG` 才算读完；缺 `<settings>`，或 `parseStateLocked` / `parseSettingsLocked` 的循环因 `END_DOCUMENT` 退出，都抛 `XmlPullParserException`，`readStateSyncLocked` 清空已读入的 `mSettings` 后转成 `IllegalStateException`（快照记读取失败，写回返回 false，不把半份表写回）；文件不存在和 0 字节仍按 2026-11-06 项目审查 r01-1 当新文件、版本取 121。
- 改动：`SettingsStateApi26.parseStateLocked` 记录是否见过 `TAG_SETTINGS`，循环结束后没见过就抛；`parseSettingsLocked` 的循环因 `END_DOCUMENT` 退出就抛（与 Api31 `:804-806`、`:847-849` 同形）；`readStateSyncLocked` 去掉 `:533-535` 的「解析成功但版本未定义就补 121」分支（没有 `<settings>` 现在会抛错，0 字节文件由 `:537-543` 的长度分支接住），catch 里先 `mSettings.clear()`；`systemapi/README.md` 与 `docs/modules/systemapi/INDEX.md:50` 改成按 `SettingsState` 自己的检查描述截断处理。
- 不改：Api26 继续用公开 SDK 的 `android.util.Xml.newPullParser()` 和 `Xml.newSerializer()`；不给 Api26 加 `.fallback` 回退；项目 `KXmlParser` 副本的去留随 r02-1 的迁包一起定；写路径不动。
- 验证：`systemapi/src/test` 加 Api26 解析单测：把两个 parse 方法放宽到包可见（或反射调用），用按事件序列回放的假 `XmlPullParser` 模拟框架 `KXmlParser` 在文件尾直接给 `END_DOCUMENT`，断言 `<settings>` 里两条 `<setting/>` 之后直接结束会抛 `XmlPullParserException`、没有 `<settings>` 就结束会抛、完整文档不抛且版本取自 `<settings version>`（JVM 上 `ArrayMap` 是桩，不断言条目数）。真机：API 28–30 的 root 设备先备份 `settings_ssaid.xml`，用 `head -c` 截到某个 `/>` 之后写回，给截断点之后的一个应用做快照和恢复，确认快照提示 SSAID 读取失败、恢复提示写回失败且文件没被改写；再换成 0 字节文件确认仍按新文件写出；测完还原文件并重启，核对系统 SSAID 正常。

**落地**（agent:ssaid-read-fixer，2026-11-12）：没有改 `parseStateLocked`：`SettingsStateApi26` 已删除。现行解析在 `provider/.../SsaidXml.kt` 的 `parse`：根元素不是 `<settings>`、没有整数 `version`、或结束时仍在元素内部（`depth != 0`）都抛，`put` 因此不写回；文件不存在或 0 字节仍建版本 121 的新文档。这次没有改这段解析，也没有新增「解析成功但版本未定义就补 121」或 `mSettings.clear()`（失败时不留下半份表）。已有测试 `SsaidXmlTest.a file that is not a complete settings document is not rewritten`（截到 `</settings>` 之前、去掉 `version`、根元素不是 `settings`）。本次未新增单测，未跑测试。文档改为按读取方自己的检查描述截断：`systemapi/README.md` 末句，`docs/modules/systemapi/INDEX.md` 的 `KXmlParser` 那一格。没有写框架遮蔽那段文档。需求建议 AS-46，与 AS-03.8「不是完整 `<settings>` 文档时不写」重叠，未写入 `docs/requirements/snapshot-safety.md`。未做：假 `XmlPullParser` 回放 `END_DOCUMENT` 的包可见单测；API 28–30 真机截断验收。

## r02-4 `AtomicFile.finishWrite` 同步或改名失败时 `persistSyncLocked()` 仍返回 true，SSAID 写回误报成功

状态：成立。

**观察**（作者：agent:r02-reviewer，2026-11-07）

- 级别：低
- 代码：`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:404`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:406`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:514`、`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi31.java:516`、`systemapi/src/main/java/com/android/providers/settings/SettingsState.java:26`
- 症状：写完 `settings_ssaid.xml.new` 后 fsync 失败（I/O 错误），或者 `.new` 改名到主文件失败（例如 `.new` 已被另一个进程的 `AtomicFile.openRead()` 删掉），`persistSyncLocked()` 仍返回 true。`SsaidStore.write` 据此返回 true，恢复结果显示 SSAID 已写回，实际主文件没有替换，或者内容没有落到盘上。
- 原因：`doWriteState` 把 `finishWrite` 正常返回当成写成，紧接着置 `wroteState = true`。`AtomicFile.finishWrite` 不抛异常：`FileUtils.sync` 失败只返回 false 并打日志，`close` 的 `IOException` 和改名失败也只打日志（android-30 `android/util/AtomicFile.java:145-157`、`android/os/FileUtils.java:242-250`；android-33 相同）。`SettingsState.persistSyncLocked` 的注释写明写失败返回 false（`SettingsState.java:26`），2026-11-06 项目审查 r02-1 的落地也以「只有落盘成功才返回 true」为前提，这两类失败不在其内。
- 方向：在 `finishWrite` 之前自己调用 `out.getFD().sync()`，失败时走现有的 `failWrite` 分支；`finishWrite` 之后确认 `.new` 已不存在，否则返回 false。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v02-verifier | 成立 | 活码与观察一致：`systemapi/src/main/java/com/android/providers/settings/SettingsStateApi26.java:404-406` 和 `SettingsStateApi31.java:514-516` 在 `finishWrite` 正常返回后立即置 `wroteState = true`，`doWriteState` 返回它，`persistSyncLocked()`（Api26 `:256-259`、Api31 `:345-348`）直接返回 `doWriteState(false)`，`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/SsaidManagementHandler.kt:84-85` 把它当作写回结果。框架 `AtomicFile.finishWrite`（本机 SDK android-30 `android/util/AtomicFile.java:145-157`，android-33/34/36 `:172-188`）不抛异常：`FileUtils.sync` 失败只返回 false（android-30 `android/os/FileUtils.java:242-250`），`close` 的 `IOException` 和 `rename` 失败（android-34 `:338-353`）都只打日志。这与 `systemapi/src/main/java/com/android/providers/settings/SettingsState.java:24-27` 的注释和 AS-03.3「落盘后才算成功」不符。触发面窄：改名失败要有别的进程在这几毫秒里对同一文件调 `openRead()`（system_server 只在 SettingsProvider 启动或用户启动时读这个文件），fsync 失败是 I/O 错误。2026-10-24 r04-2 和 2026-11-06 项目审查 r02-1 都没涉及 `finishWrite` 吞错，不判已知。级别低维持。 |

**方案**

- 问题类：`doWriteState` 把 `AtomicFile.finishWrite` 正常返回当成已经落盘，而 `finishWrite` 对 fsync、关闭和改名失败只打日志，`persistSyncLocked()` 会在主文件没被替换或数据没同步时返回 true。
- 不变量：`persistSyncLocked()` 返回 true，当且仅当新内容已经 fsync 并提交为主文件：提交后 `.new`（API 30 起的实现）和 `.bak`（API 28–29 的旧实现）都不存在、主文件存在；任何一步失败都返回 false；Handler 异步写失败仍按 2026-10-24 r04-2 的写代数逻辑重新排队。
- 改动：在 `systemapi` 抽一个 `SettingsStateApi26` 与 `SettingsStateApi31` 共用的提交函数：先 `out.getFD().sync()`（失败抛 `IOException`），再 `finishWrite(out)`，最后核对 `.new`、`.bak` 都不存在且主文件存在，核对不过返回 false；Api26 `:404-406` 与 Api31 `:514-516` 改为只在它返回 true 时置 `wroteState`，sync 抛出时走现有的 `catch` 和 `failWrite`。
- 不改：`AtomicFile` 的文件名约定和 `failWrite` 路径；r04-2 的写代数与重排；`SsaidStore.write` 与 `SsaidManagementHandler` 的返回约定；与 system_server 的跨进程并发写仍按残余风险处理。
- 验证：仪器化测试（`systemapi` 或 `provider` 的 `src/androidTest`）在应用缓存目录用真实 `AtomicFile`：`startWrite` 写入后删掉 `.new` 再调用提交函数，断言返回 false、主文件内容不变；正常路径返回 true、主文件为新内容。`SsaidStoreTest` 的 `a failed disk write returns false` 继续通过（它覆盖的是 `persistSyncLocked()` 返回 false 之后的上层行为）。fsync 失败在 JVM 和真机上都难以稳定构造，靠代码审读。

**落地**（agent:ssaid-read-fixer，2026-11-12）：未改代码，未写单测，未跑测试。`persistSyncLocked`、`doWriteState` 和 `AtomicFile.finishWrite` 已随 `SettingsState` 删除，没有 Api26/Api31 可以共用的提交函数可抽。现行写盘是 `provider/.../SsaidFile.kt` 的 `replaceOwnedFile`：临时文件上先 `fd.sync()`，再 `ATOMIC_MOVE`；同步或改名抛错就删掉临时文件并继续抛出，`SsaidManagementHandler.setPackageSsaidAsUser` 接住 `Exception` 后返回 false。失败路径不会返回 true。没有加「`.new` 与 `.bak` 都不存在且主文件存在」的核对：现行临时文件是 `*.snapshot-tmp`，把 system_server 的 `.new` 当成自己的提交失败会把一次已经落盘的写回报成失败。已有 `SsaidStoreTest.a failed disk write throws and leaves the file as it was`、`SsaidFileOwnershipTest.a failure leaves the target untouched and no temporary file`，覆盖的是替换抛错后原文件不动，不是删掉 `.new` 再提交，也不是 fsync 失败。需求建议 AS-47，与 AS-03.3「落盘后才算成功」、AS-03.7「失败不留临时文件、原文件不变」重叠，未写入 `docs/requirements/snapshot-safety.md`。未做：方案里的仪器化测试；真机 fsync 失败。
