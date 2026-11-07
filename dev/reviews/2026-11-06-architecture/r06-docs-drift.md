# r06 文档与代码一致性

读了 `AGENTS.md`、`DESIGN.md`、`docs/current-sources.md`、`docs/architecture/` 下五篇（含工作区未提交的 `overview.md`、`security.md` 改动）、九个模块 `README.md`，以及它们链到的 `docs/modules/provider/INDEX.md`、`docs/modules/io-tar/INDEX.md`、`docs/systems/compression/INDEX.md`，逐条对照代码和 `docs/wiki.json` 的提醒配置，共 7 条。2026-08 审查「与既有文档的偏差」表的六行里，只有 `root-service.md` 一行有部分修正，其余仍在。`wiki.py check` 只报出本目录尚未写完的分路文件链接，不检查文档陈述与代码是否一致。

## r06-1 「界面不碰 Root、无任意命令执行」仍写在设计原则和安全文档里，代码与另两篇文档都已不是这样

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P1
- 文档：`DESIGN.md:18` 写「UI 层**永远不直接接触** Root 内部逻辑」，`DESIGN.md:19` 写「Root 操作通过 AIDL 接口暴露，仅包含预定义方法，无任意命令执行」，`DESIGN.md:20` 写「双 Root 服务分离」。`AGENTS.md:21` 写「界面不直接做 Root 操作，只通过 `Providers`」，启动顺序只列 MMKV、`ProvidersImpl`、`isRoot`、`bindRootService()`。`docs/architecture/cross-cutting/security.md:63` 写「UI 层不直接接触 Root 操作」。
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/SnapshotApp.kt:46` 在创建 `ProvidersImpl` 之前调用 `AppShell.initMainShell`，`app/src/main/java/tiiehenry/android/app/snapshot/utils/AppShell.kt:23-27` 把 libsu 默认 shell 设成 `su` + `FLAG_MOUNT_MASTER`，初始化时 `nsenter --mount=/proc/1/ns/mnt sh`，这是 app 进程里常驻的第三条 Root 通道。`app/src/main/java/tiiehenry/android/app/snapshot/archive/restore/DataRestorer.kt:13,51,108,113,140,211` 直接 import `provider.root.SELinuxShell`，在 app 进程用这条 shell 执行 `ls -Z`、`chown -hR`、`chcon -hR`。`provider/src/main/aidl/tiiehenry/android/snapshot/provider/service/ISnapShotRootService.aidl:70` 的 `callTarCli` 接受任意 `argv`，`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:99-117` 不做校验就交给 `ProcessBuilder`；仓库里没有 `TarArgvValidator` 一类的白名单。
- 现象：同一条安全不变量在仓库里有三种说法。`DESIGN.md` 和 `AGENTS.md` 说成立；`security.md:15,66` 与 `root-service.md:121` 已承认 `-I`、`--to-command` 能执行外部程序，但 `security.md:63` 同页又说 UI 层不碰 Root。读者按设计原则做安全判断，会以为 Root 面只有两个服务的 AIDL 方法，漏掉 app 进程的 root shell 和宽 tar 参数；按 `AGENTS.md` 写新代码的人，看到 `DataRestorer` 的先例会以为「app 模块里调 `SELinuxShell`」是被允许的。`AGENTS.md` 的启动顺序漏了 `initMainShell`，而 `Shell.getShell().isRoot` 判断用的正是它配置的 builder，调整启动顺序时容易把两者拆开。
- 复发机制：`DESIGN.md` 在 `docs/wiki.json` 的 `remind.ask_user` 里，Agent 不能在没有用户确认时改它，于是每次修订都只改到 `security.md` / `root-service.md`，原则页留着旧结论。边界本身没有机械检查（`BoundaryImportTest` 不存在），`app → provider` 的 Gradle 依赖让 `provider.root.*` 对 app 可见。
- 关联：对应 2026-08 文档偏差「`DESIGN.md` 无任意命令执行」「`security.md`」「`AGENTS.md` app 只经 Providers 访问 root」三行，以及 2026-08 发现 3、安全观察 1、2；加固计划 `dev/plans/2026-08-arch-hardening.md` 的边界收口与 argv 白名单任务未开始。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | `DESIGN.md:18-19`、`AGENTS.md:21` 和 `docs/architecture/cross-cutting/security.md:63` 仍把「UI 不碰 Root、无任意命令执行」当成现状，而 `SnapshotApp.kt:46` 在创建 `ProvidersImpl` 前调用 `AppShell.initMainShell`（`AppShell.kt:12,23-27` 设置 su、`FLAG_MOUNT_MASTER` 和 nsenter），`DataRestorer.kt:13,51,108,113,140,211` 在 app 进程经 `SELinuxShell` 执行属主与 SELinux 命令，`FileSystemHandler.kt:99-117` 不校验 argv；代码侧主条是 r01-1。[加固计划 文档更新](../../plans/2026-08-arch-hardening.md) 里 `DESIGN.md`、`AGENTS.md`、`security.md` 三行绑在未开工的 Phase C 上，只写「改为白名单强制」，没有覆盖 `AGENTS.md` 启动顺序漏掉 `initMainShell`，文档应先按现状改，不等代码。两处小偏差不影响判定：作者引的 `security.md:66` 实为第 65 行，`root-service.md:122` 只说参数交给 `libtar-cli.so`，并没有承认 `-I` 与 `--to-command`。 |

**方案**

- 现在就改 `docs/architecture/cross-cutting/security.md`「IPC 安全 / 进程隔离」第 63 行和 `AGENTS.md:21`：写明 app 进程另有 libsu 主 shell（root 检测，以及恢复时的属主和 SELinux 还原），`DataRestorer` 经 `SELinuxShell` 是待收口的已知例外，指向 r01-1 与加固计划 Phase C；`AGENTS.md` 的启动顺序补上「`AppShell.initMainShell` 在创建 `ProvidersImpl` 之前」。
- `DESIGN.md:18-19` 在 `docs/wiki.json` 的 `remind.ask_user` 里，先请用户确认，再改成「目标」和「现状见 `security.md`」分开写，原则页不陈述尚未实现的不变量。
- 在 `docs/current-sources.md` 加一行「Root 通道与安全不变量」，现行列指向 `security.md`，注明 `DESIGN.md` 只写原则、不作为现状依据。
- 加固计划「文档更新」一节对应三行改为「先按现状改，Phase C 交付时再改成白名单与机械检查」，避免文档继续等代码。

**待用户确认**（agent:docs-fixer，2026-11-07）：`DESIGN.md` 在 `remind.ask_user` 里，未改。建议把「### 2. Root 操作安全隔离」整段（原文第 15-21 行）改为：

```markdown
### 2. Root 操作安全隔离

Root 权限是双刃剑。设计目标：
- 界面代码不直接执行 Root 命令，只经 `Providers` 进入 Root 服务
- Root 服务只暴露预定义方法，不提供任意命令执行
- 双 Root 服务分离：主服务（业务逻辑）和文件 I/O 服务（libsu-nio）
- Handler 模式隔离各领域（应用管理、权限、SSAID、文件系统）

这些是目标，不是对现状的陈述。现状，包括 app 进程的 libsu 主 shell、`callTarCli` 尚无 argv 白名单、模块边界尚无机械检查和对外控制面，见 [安全策略](docs/architecture/cross-cutting/security.md)。
```

用户 2026-11-07 在对话中同意，agent:spec-writer 已落地：`DESIGN.md`「Root 操作安全隔离」按上文改写；`docs/current-sources.md`「安全不变量与对外控制面」一行的说明同步改为「写的是设计目标，不是现状依据」。

**落地**（agent:docs-fixer，2026-11-07）：提交 `29424ad` 落地 r01-1 后 `SELinuxShell` 已删除，`DataRestorer` 改用 `IFileSystem.chownRecursive` / `getFileSecurityContext` / `setFileSecurityContext`，所以方案里「`DataRestorer` 经 `SELinuxShell` 是待收口的已知例外」不再成立，文档按今天的代码写。`docs/architecture/cross-cutting/security.md`：授权流程补上 `AppShell.initMainShell`；「Shell 生命周期」写明 app 进程的 libsu 主 shell 只用于 root 检测和启动 Root 服务，命令超时按 `RootCommand` 现值列出；「进程隔离」改为界面的 Root 操作只经 `Providers`、属主与 SELinux 还原在 Root 进程，并注明这条边界尚无机械检查（第二期第 4 批）；威胁表「Root 权限滥用」写明 `callTarCli` 没有 argv 白名单（第二期第 3 批）。`AGENTS.md`：启动顺序补 `AppShell.initMainShell`，说明 `isRoot` 用的就是它设置的 shell、两步不能拆开；补一句主 shell 不执行业务命令，并链接 `security.md`。`docs/architecture/root-service.md` 的启动时序图和步骤同步。`docs/current-sources.md` 加「安全不变量与对外控制面」一行，注明 `DESIGN.md` 的原则不作现状依据。未做：`DESIGN.md` 第 18-19 行（待用户确认，见上）；2026-08 加固计划「文档更新」表不再改，该计划已由 [架构加固第二期](../../plans/2026-11-arch-hardening.md) 接替。

## r06-2 安全威胁模型和架构总览都没有对外控制面，威胁表仍写「无暴露的 ContentProvider」

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P1
- 文档：`docs/architecture/cross-cutting/security.md:19` 把「恶意应用伪造请求」定为低风险，理由是「AIDL 接口无暴露的 ContentProvider 或 Broadcast」。`AGENTS.md:20` 写「`app` 依赖 `api`、`hiddenapi`、`provider`」。`docs/architecture/overview.md:13-33` 的模块依赖图没有 `instance-sdk`，`overview.md:127` 写 Gradle 模块 8 个。
- 代码：`app/build.gradle.kts:78` 有 `implementation(project(":instance-sdk"))`，`settings.gradle.kts` 共 9 个模块。`app/src/main/AndroidManifest.xml:63-75` 导出 `InstanceControlService` 与 `InstanceProvider`，保护权限 `CONTROL_INSTANCES` 在 `AndroidManifest.xml:18-20` 定义为 `protectionLevel="normal"`，任何应用声明即可获得。`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:27` 在 `127.0.0.1` 上开 `ServerSocket`，`McpInstanceServer.kt:134-136` 用 Bearer token 的 SHA-256 鉴权。这些入口最终驱动 `InstanceStore` 做备份恢复，即会经 Root 服务操作其他应用数据。
- 现象：真正的门禁是应用内同意名单和 token，写在 `docs/systems/snapshot/INSTANCE.md:183`，但架构层的安全文档完全不知道这个入口，还给出相反结论。做安全评估或改 Manifest 的人读 `security.md` 会认定本应用没有外部 IPC 面，不会去审 `CONTROL_INSTANCES` 是 normal 级权限、MCP 端口对本机所有进程可达这两点；按 `AGENTS.md` 的依赖清单做模块边界检查也会把 `app → instance-sdk` 当成违规。
- 复发机制：`docs/wiki.json` 里 `instance-sdk` 的提醒只关联 `INSTANCE.md`，`app` 的提醒在架构目录下只关联 `overview.md`，不含 `security.md`；新增外部入口的提交不会被提醒去改威胁模型。
- 关联：新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | `docs/architecture/cross-cutting/security.md:19` 以「无暴露的 ContentProvider 或 Broadcast」把伪造请求定为低风险，而 `app/src/main/AndroidManifest.xml:18-20,63-75` 声明 normal 级 `CONTROL_INSTANCES` 并导出 `InstanceControlService` 与 `InstanceProvider`（其余七个 Manifest 都没有导出组件或权限声明），`overview.md:13-33,127` 和 `AGENTS.md:20` 也漏了 `instance-sdk`（这部分与 r01-7 重叠，代码侧见 r02-3）。这不是缺少门禁的代码缺口：normal 级是 `docs/systems/snapshot/INSTANCE.md:183` 写明的取舍，门禁在运行时，`ExternalAccess.kt:14,19,45-53` 的总开关和 MCP 子开关默认关闭，调用方按包名加证书摘要（`InstanceCaller.kt:10-19`）须在应用内同意，切换另弹确认页（`InstanceGateway.kt:100`），MCP 还要令牌哈希和 `local.mcp` 同意（`ExternalRuntime.kt:17-19`、`McpInstanceServer.kt:133-137`）。代码层面仍有三处残余：门禁写在 app 进程，背后是不设限的 root 原语（r02-3）；已同意的调用方不经确认即可覆盖或删除任何未绑定实例，包括用户在应用内自建的（`InstanceProtocol.kt:25-26`、`InstanceStore.kt:324`）；合并后的 Manifest（`app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`）没有 `INTERNET`，按 Android 的网络权限模型 `McpInstanceServer.kt:27` 的 `ServerSocket` 会被拒，MCP 很可能根本起不来，本轮未上真机验证。 |

**方案**

- 文档：重写 `security.md` 威胁表「恶意应用伪造请求」一行，并新增「对外控制面」小节，列出两个导出组件、normal 级权限的取舍、总开关和同意名单和确认页和 MCP 令牌四道运行时门禁，以及「门禁在 app 进程、背后 root 原语不设限」的残余风险，链接 `INSTANCE.md` 与 r02-3，按残余风险重评等级。
- 文档：`overview.md` 依赖图与统计补上 `instance-sdk`（9 个模块），`AGENTS.md:20` 的依赖清单补 `app → instance-sdk`，与 r01-7 一起改；`docs/wiki.json` 新增一条以 `app/src/main/AndroidManifest.xml` 和 `app/src/main/java/**/external/*` 为代码、以 `security.md` 为文档的提醒，或把 `security.md` 加进 `instance-sdk` 提醒。
- 代码：给 `app` 补 `android.permission.INTERNET` 并在真机上确认 MCP 能监听；补上之前在设置页隐藏 MCP 开关，并在 `INSTANCE.md` 写清现状。
- 代码：外部调用方对未绑定实例的 update / delete 是否也要走确认页，属于产品取舍，建议另起需求条目决定；root 侧原语收窄随 r02-3 处置。

**落地**（agent:docs-fixer，2026-11-07）：`docs/architecture/cross-cutting/security.md` 威胁表「恶意应用伪造请求」评级改为「中」，指向新增的「对外控制面」小节。该小节列出三个入口（`InstanceControlService`、`InstanceProvider`、只绑 `127.0.0.1` 的 `McpInstanceServer`）、normal 级 `CONTROL_INSTANCES` 只证明声明过、四道运行时门禁（总开关、按包名加证书摘要的应用内同意、`switchInstance` 确认页、MCP 子开关与令牌哈希），以及三条残余风险（门禁在 app 进程而背后 root 原语不设限、已同意调用方可不经确认更新或删除未绑定实例、合并后的 Manifest 没有 `INTERNET`），门禁细节链接 `INSTANCE.md`，原语收窄链接 r02-3。`docs/architecture/overview.md` 依赖图加 `instance-sdk`，统计改为 9 个模块；`AGENTS.md` 依赖清单补 `app → instance-sdk`；`docs/modules/app/INDEX.md` 概述提到 `external/`。`docs/wiki.json` 新增 `external-surface` 提醒：代码 `app/src/main/AndroidManifest.xml`、`app/src/main/java/*/external/*`、`instance-sdk/src/main/*`，文档 `security.md`。未做（留待后续）：补 `android.permission.INTERNET` 并真机确认 MCP 能监听、补之前隐藏 MCP 开关，已登记为第二期第 3 批的一项；外部 update / delete 是否走确认页仍是未决的产品取舍，只在 `security.md` 残余风险里写明。

**落地**（agent:external-fixer，2026-11-07）：代码部分。`app/src/main/AndroidManifest.xml` 声明 `android.permission.INTERNET`，合并后的 Manifest 已含该权限；`McpInstanceServer.start` 仍是 `ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))`，只绑回环。没有按原方案在补权限前隐藏 MCP 开关，改为如实显示：`ExternalRuntime` 记下 `server.start()` 的异常文本，新增 `McpStatus`（关、总开关关闭、正在监听、失败及原因）；`ExternalAccessFragment` 在 MCP 开关下方显示状态，失败用错误色；打开该页时先 `refresh` 一次（受原有 30 秒退避限制），开关关再开立即重试。顺带修了 r04 总述里的两条低风险项：`ExternalRuntime.refresh` 只持有 `applicationContext`，不再在单例 MCP 闭包里抓住 `SettingsActivity`；`onViewCreated` 不再重复注册开关监听，MCP 关闭分支清空令牌文本。`INSTANCE.md` 的 MCP 小节写了 `INTERNET` 的原因、此前不监听且不提示的现状和状态显示；`security.md` 残余风险改为「已声明 `INTERNET`，它也允许对外联网，应用除 MCP 外没有网络代码」。测试（`ExternalAccessTest`）：`mcp_status_reports_listen_failure`。未做：真机打开总开关与 MCP，确认状态为「正在监听 127.0.0.1:47331」，并用带令牌的 `curl -X POST http://127.0.0.1:47331 -H 'Authorization: Bearer <令牌>' -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'` 拿到工具列表。需求条目建议（编号由 agent:spec-writer 续排）：「本机 MCP 的开关状态反映实际监听」。.1 `app` 声明 `INTERNET`，MCP 只绑 `127.0.0.1`；.2 MCP 应监听却没在监听时，设置页显示「无法监听」及原因，不显示为已开启（`ExternalAccessTest` 覆盖状态判定，界面人工验证）。需求已补：AS-21（.1 由 `ExternalAccessTest` 验收；.2 为人工验证，agent:spec-writer 以代码阅读核对，2026-11-07）。

## r06-3 压缩侧 tar 已改由 Root 进程的 `ProcessBuilder` 启动，文档仍写 `TarJNI` fork 并有父进程死亡信号

状态：收窄。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P1
- 文档：`docs/architecture/compression-pipeline.md:32` 写压缩协程经「`TarJNI.callCli()` (fork 子进程)」，`compression-pipeline.md:77,81` 写「`fork()` 后 `execve`」「`prctl(PR_SET_PDEATHSIG)` 防止孤儿进程」。`docs/systems/compression/INDEX.md:20` 的 TAR 打包一行写「`TarJNI` → exec `libtar-cli.so`，fork() + dup2() + execve」。`docs/architecture/overview.md:65`、`io-tar/README.md`、`docs/modules/io-tar/INDEX.md:17,42-45` 同样描述。
- 代码：压缩走 `provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemImpl.kt:229,273` 调 `callTarCli`，`provider/src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt:113-117` 用 Java `ProcessBuilder(tarCliCommand(...))` 启动 `libtar-cli.so`，标准流用 `Redirect.to(File)` 接到 FIFO，不经过 `jni.cpp`，也没有 `PR_SET_PDEATHSIG`。`TarJNI.callCli` / `callCliWithInputFd` 只剩解压路径在用（`FileSystemHandler.kt:257,268`），`io-tar/src/main/jni/jni.cpp:351-359` 的 fork + prctl 只覆盖解压。这一变化来自提交 `f4038c1`（2026-10-25）。
- 现象：读者会以为备份时 Root 服务进程被杀，tar 子进程会随之收到 SIGTERM；实际压缩侧的 tar 会被托管给 init 继续写 FIFO。排查或修改压缩侧的取消、退出码、标准流处理时，按文档会去改 `jni.cpp`，改了对压缩没有作用。
- 复发机制：`f4038c1` 同时改了 `docs/architecture/overview.md` 一行，而 `provider` 的提醒把整个 `docs/architecture/*` 当成关联文档，碰到任意一篇就不再提醒，`compression-pipeline.md` 没被要求更新。`native` 的提醒只看 `io-*` 目录，tar 启动方式搬到 `provider` 后不再触发它。
- 关联：新问题。2026-08「主要优势」里对 `PR_SET_PDEATHSIG` 的肯定，现在只对解压成立。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 收窄 | 压缩路径的漂移成立：`docs/architecture/compression-pipeline.md:32` 与 `docs/systems/compression/INDEX.md:20` 仍写打包经 `TarJNI`，而 `FileSystemImpl.kt:229,273` 调用 `callTarCli`，`FileSystemHandler.kt:113-117` 用 `ProcessBuilder` 启动 tar、没有 `PR_SET_PDEATHSIG`，`git show f4038c1`（2026-10-25）可见 `TarJNI.callCli` 被换成 `ProcessBuilder`。不成立的部分是 `io-tar/README.md:3`、`docs/modules/io-tar/INDEX.md:17,42-46` 和 `overview.md:65`：它们描述的是 `TarJNI` 模块本身，`jni.cpp:351-359` 仍是 fork、prctl、execve，解压仍走这条路（`FileSystemHandler.kt:257,268`），只缺一句「压缩不经此路径」；`compression-pipeline.md:73-81` 的组件说明同理，错在挂在「TAR 打包」标题下。建议级别改为 P2：错误集中在两篇管线文档的几行，孤儿进程与取消的实际风险由代码侧 r03-5 跟踪。 |

**方案**

- `compression-pipeline.md`「三阶段管线」第 32 行改为「`rootService.callTarCli` → Root 进程 `ProcessBuilder` 启动 `libtar-cli.so`」；「核心组件 / TAR 打包」改成两条启动路径的对照（压缩：`ProcessBuilder`，无父进程死亡信号、无超时；解压：`TarJNI` fork 加 `PR_SET_PDEATHSIG`），链接 r03-5。
- `docs/systems/compression/INDEX.md:20,50` 同步；`io-tar/README.md` 与 `docs/modules/io-tar/INDEX.md` 各补一句「压缩侧不经 `TarJNI`，见压缩管线」。
- `docs/wiki.json` 的 `native` 提醒把 `provider` 里的 `TarCliLaunch.kt` 与 `FileSystemHandler.kt` 纳入代码；或把 `provider` 提醒的 `docs/architecture/*` 换成按主题列出的具体文件，避免改到任一篇架构文档就算已更新。

**落地**（agent:docs-fixer，2026-11-07）：`compression-pipeline.md`「三阶段管线」那一行在本轮之前已改为 `callTarCli` 加 `ProcessBuilder`，未再动。「核心组件 / TAR 打包」改成「tar 进程的两条启动路径」对照表：压缩经 `FileSystemHandler.callTarCli` 的 `ProcessBuilder`，没有父进程死亡信号和超时，取消靠关掉 FIFO 读端让 tar 写失败；解压经 `TarJNI` fork、`dup2`、`execve` 并设 `PR_SET_PDEATHSIG`；写明改压缩侧要改 `FileSystemHandler.callTarCli` 与 `TarCliLaunch.kt`，链接 r03-5。`docs/systems/compression/INDEX.md` 的技术方案表拆成「TAR 打包」「TAR 解包」两行，涉及模块表的 `io-tar` 一行同步。`io-tar/README.md` 与 `docs/modules/io-tar/INDEX.md` 各补一句压缩侧不经 `TarJNI`。`overview.md` 的按进程分层图也标出两条启动路径。`docs/wiki.json`：两种做法都用了，但没有把 `FileSystemHandler.kt` 并进 `native`（那组文档含 `io-zstd`、`io-nativefs` 的页，改任一篇就算已更新），而是新增 `tar-launch` 提醒，代码 `TarCliLaunch.kt`、`TarFifoTransfer.kt`、`handler/FileSystemHandler.kt`、`io-tar/src/main/*`，文档 `compression-pipeline.md` 与 `docs/systems/compression/INDEX.md`；`provider` 提醒的 `docs/architecture/*` 换成 `overview.md`、`root-service.md`、`compression-pipeline.md` 三篇。

## r06-4 多篇文档仍把压缩器画在 Root 进程，并把 `IFileCompressor` 当成跨进程异步接口

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P2
- 文档：`docs/architecture/overview.md:51,59-61` 把 `FileSystemImpl`、`FileCompressor → Zstd/Tar Compressor/Decompressor` 放在「Root 服务层」框内并标「双 Root 服务」。`provider/README.md` 开头写「Root 进程里的服务实现」，`docs/modules/provider/INDEX.md:17` 写「运行在 Root 进程中」。`docs/architecture/root-service.md:93,98` 把 `IFileCompressor`、`ICompressCallback`、`ITaskHandler` 列在「AIDL 接口（跨进程，异步）」下。`AGENTS.md:21` 写「`IFileCompressor` 用 AIDL，因为需要 `ICompressCallback` 和可取消的 `ITaskHandler`」，`DESIGN.md:45` 写「异步+回调场景（压缩进度）用 AIDL」。
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:35` 在 app 进程构造 `FileSystemImpl`，`FileSystemImpl.kt:24` 再构造 `FileCompressor`，zstd 的压缩和解压 CPU 工作都在 app 进程。`ISnapShotRootService.aidl` 没有任何方法返回或接收 `IFileCompressor` / `ITaskHandler`，这几个 Stub 从不跨 Binder。`ZstdCompressor.kt:87-100` 的 `start()` 同步执行整个 `doCompress`。
- 现象：`root-service.md:70-87` 的客户端图已正确把 `FileCompressor` 画在 App 进程，但同页的接口表、`overview.md`、模块入口 `provider/README.md` 给出相反的进程归属。按入口文档判断，会把压缩性能、内存或崩溃隔离问题归到 Root 进程，会以为 `ICompressCallback` 在 Binder 线程回调、`start()` 异步返回。`provider` 实际同时承载 app 进程客户端和 Root 进程服务两种角色，入口文档只写了后一种。
- 复发机制：`current-sources.md` 规定「模块说明」以模块 `README.md` 为准，但 `provider/README.md` 只有一句定位，进程角色没有单一权威页；`overview.md` 的分层图按模块而不是按进程画，每次只改文字不改图。
- 关联：对应 2026-08 文档偏差「`overview.md` 分层图」「`overview.md` 双 Root 服务」两行，以及 2026-08「实际运行时拓扑」第 1、3 条；工作区里 `overview.md` 的未提交改动只改了 ViewModel 表一行，分层图未动。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | `FileSystemProviderImpl.kt:35` 在 app 进程构造 `FileSystemImpl`，`FileSystemImpl.kt:24` 再构造 `FileCompressor`，`ISnapShotRootService.aidl` 没有任何方法收发 `IFileCompressor` 或 `ITaskHandler`（它们只在 `api/src/main/aidl` 下定义），`ZstdCompressor.kt:88-100` 的 `start()` 同步跑完 `doCompress`；而 `overview.md:51-61`、`provider/README.md:3`、`docs/modules/provider/INDEX.md:17`、`root-service.md:93-100`、`AGENTS.md:21`、`DESIGN.md:45` 仍写成 Root 进程或跨进程异步。[加固计划 文档更新](../../plans/2026-08-arch-hardening.md) 只有 `overview.md` 分层图一行且绑在 Phase C，`root-service.md` 接口表、`provider/README.md`、`AGENTS.md:21` 和 `DESIGN.md:45` 都没覆盖；计划「非目标」已明确不做 `IFileCompressor` 真跨进程化，所以这些文档应现在就按现状改。 |

**方案**

- `overview.md`「分层架构」图按进程重画：`FileSystemImpl`、`FileCompressor` 和各 Compressor 移到 App 进程框，Root 进程只留两个服务和四个 Handler，以 `root-service.md:70-87` 的客户端图为准。
- `root-service.md`「接口设计」把 `IFileCompressor`、`ICompressCallback`、`ITaskHandler` 移出「跨进程，异步」，注明它们是 AIDL 类型但在 app 进程内直接调用、`start()` 同步阻塞（与 r03-3 一致）；`AGENTS.md:21` 改成同样的意思。
- `provider/README.md` 开头写明模块同时承载 app 进程客户端（`ProvidersImpl`、`FileSystemImpl`、`FileCompressor`）和 Root 进程服务，`docs/modules/provider/INDEX.md:17` 同步。
- `DESIGN.md:45` 需用户确认后再改；若决定长期保留进程内压缩，补一条决策记录说明为什么仍沿用 AIDL 类型。

**待用户确认**（agent:docs-fixer，2026-11-07）：`DESIGN.md` 未改。建议把「### 混合 AIDL/纯接口」两条（原文第 43-46 行）改为下面三条；若用户决定长期保留进程内压缩，另补一条决策记录说明为什么仍沿用 AIDL 类型（`docs/decisions/*` 同样需要用户确认）：

```markdown
### 混合 AIDL/纯接口

- 需要进入 Root 进程的调用走 AIDL（`ISnapShotRootService`）和 libsu-nio 的 `FileSystemManager`
- 应用列表、文件系统等用纯 Java 接口，进程内执行，实现再经上面两个 binder 进入 Root 进程
- 压缩器接口（`IFileCompressor`、`ICompressCallback`、`ITaskHandler`）定义成 AIDL 类型，但压缩器在 app 进程构造、直接调用，`start()` 同步阻塞；现状见 [Root 服务架构](docs/architecture/root-service.md)
```

用户 2026-11-07 在对话中同意，agent:spec-writer 已落地：`DESIGN.md`「混合 AIDL/纯接口」按上文三条改写，第三条末尾链接决策记录 [进程内压缩沿用 AIDL 类型](../../../docs/decisions/in-process-compressor-aidl-types.md)（压缩器长期留在 app 进程，三个接口仍用 AIDL 定义但不表示跨进程或异步）；`docs/current-sources.md`「压缩管线与 tar 启动方式」一行补了这篇决策。

**落地**（agent:docs-fixer，2026-11-07）：`docs/architecture/overview.md`「分层架构」按进程重画，`FileSystemImpl`、`FileCompressor` 和各压缩器在 App 进程，Root 进程只有两个服务和四个 Handler；同时纠正 `ISnapShotRootService` 原来画在 `:api` 契约层的错误（它在 `provider/src/main/aidl`）。`docs/architecture/root-service.md`：概述补 `provider` 的两种角色；「接口设计」拆成「AIDL 接口（跨进程）」只剩 `ISnapShotRootService`，以及「AIDL 类型、进程内调用」三个接口，写明 `start()` 同步阻塞、回调不在 Binder 线程，链接 r03-3；「混合设计决策」表改为「混合设计的现状」一段，引用 2026-08 计划的非目标。`provider/README.md` 开头和 `docs/modules/provider/INDEX.md` 概述写明两种角色，各包标出所在进程，依赖图补上 `FileCompressor`。`AGENTS.md` 的 `IFileCompressor` 那句改为「AIDL 类型，但在 app 进程直接调用、`start()` 同步阻塞」。`api/README.md`、`docs/modules/api/INDEX.md`（`IFileCompressor` 行、混合设计表、概述）和 `docs/glossary.md` 的 AIDL 条目同步。未做：`DESIGN.md` 第 43-46 行（待用户确认，见上）。

## r06-5 存储策略页内部互相矛盾，且与设计原则「MMKV 是唯一配置持久化」都不符合现状

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P2
- 文档：`docs/architecture/cross-cutting/storage.md:16-19` 的布局树把 `2026-01-01_120000.tar.zst` 和 `.meta` 直接放在包目录下，`storage.md:50-51` 又说一次快照是 `yyyyMMdd_HHmmss_SSS` 子目录、内含 `meta-info.json`。`storage.md:66` 说成员不是 `group.json` 里的 `apps` 列表，`storage.md:70` 又说「`apps` 列表存储分组内的应用」。`storage.md:25` 把 `.nomedia` 放在快照根目录。`storage.md:77` 写分组 MMKV 在 `{filesDir}/mmkv/{groupId}/`，`storage.md:95` 写分组 MMKV「存储分组内应用的配置（快照选项、排除规则等）」。`storage.md:133` 的同步表写 `{rootPath}/{pkg}/*.tar.zst`。`DESIGN.md:25` 写「MMKV 作为唯一配置持久化」，`docs/architecture/overview.md:118` 写「MMKV 分组实例 → GroupConfig (每分组配置)」。`security.md:89` 写「Root 进程通过 AIDL 读取配置」。
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/archive/make/ArchiveMaker.kt:507` 用 `yyyyMMdd_HHmmss_SSS` 作快照子目录名，`ArchiveMaker.kt:411,444` 写 `meta-info.json`。`app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfig.kt:17` 用 `MMKV.mmkvWithID("group:$groupId")`，MMKV 里只存 `rootPath`（`GroupConfig.kt:21,33,39`）；快照项、排除、动作配置是分组目录下的 `items.json`、`excludes.json`、`action.json`（`GroupConfig.kt:45-48`，`ConfigFiles.java:12-18`），应用配置在快照根 `app_configs/`（`AppConfig.kt:56`）。`app/src/main/java/tiiehenry/android/app/snapshot/group/SnapGroup.kt:74` 在分组目录建 `.nomedia`。`provider/src/main` 没有读取任何配置的代码，Root 进程只接收调用方传入的参数；另有 `groupset:` 与 `ExternalAccessStore` 两个 MMKV 实例未列出。
- 现象：同一页前后结论相反，读者无法判断哪段是现状。按文档改迁移或同步逻辑，会以为分组配置在 MMKV、换设备会丢，实际 `items.json` 等随 Syncthing 同步；按布局树写外部工具读存档会找错文件。`DESIGN.md` 的「唯一配置持久化」会让人拒绝或误判已经存在的 JSON 配置文件。
- 复发机制：`storage.md` 不在任何提醒的关联文档里（`app` 的提醒在架构目录只关联 `overview.md`），配置代码改动不会提醒它；页内后来补的段落只追加，不改前面的旧段落。`DESIGN.md` 需要用户确认才能改。
- 关联：新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | 页内矛盾属实：`docs/architecture/cross-cutting/storage.md:16-19` 与 `:50-51`、`:65` 与 `:70`、`:95` 与 `:99` 两两冲突；代码侧 `ArchiveMaker.kt:507` 用 `yyyyMMdd_HHmmss_SSS` 子目录，`GroupConfig.kt:17,21` 的 MMKV 只存 `rootPath`，`GroupConfig.kt:45-48` 与 `ConfigFiles.java:12-18` 用 JSON 文件，`GroupSetConfig.kt:15` 与 `ExternalAccessStore.kt:42` 另有两个 MMKV 实例，`provider/src/main` 没有任何 MMKV 引用，所以 `DESIGN.md:25`、`overview.md:118`、`security.md:89` 也不符（包目录布局的代码侧见 r05-6）。复发机制一句需要修正：`scripts/wiki/wiki.py:1994` 用 `fnmatchcase`，`*` 会跨目录，`provider` 提醒的 `docs/architecture/*` 其实覆盖 `cross-cutting/storage.md`，准确说法是配置代码在 `app` 而 `app` 提醒不含它；另外同步表在 `storage.md:134`，不是 133。 |

**方案**

- 重写 `storage.md`「文件布局」树：包目录下是 `yyyyMMdd_HHmmss_SSS/` 子目录，内含 `meta-info.json` 与各项 `.tar.zst`；分组目录含 `group.json`、`items.json`、`excludes.json`、`action.json`、`.nomedia`；快照根含 `app_configs/`。删除第 70 行与第 95 行的旧结论。
- 「MMKV 存储」改为列出四个实例（默认、`group:`、`groupset:`、`external_instance_access`）及各自的键；「Syncthing 同步」表补上分组 JSON 配置与 `app_configs/` 可同步；`overview.md:118`、`security.md:89` 同步。
- `DESIGN.md:25` 需用户确认后改为「MMKV 存本机状态，可同步的配置用 JSON 文件」，这是对原则的修订，应补一条决策记录。
- `docs/wiki.json` 的 `app` 提醒加入 `docs/architecture/cross-cutting/storage.md`；`docs/current-sources.md` 加「存储布局」一行，现行列指向 `storage.md`。

**待用户确认**（agent:docs-fixer，2026-11-07）：`DESIGN.md` 未改。建议把「### 3. 配置简单，存储透明」第一条（原文第 25 行「MMKV 作为唯一配置持久化（快、简单、可靠）」）改为：

```markdown
- MMKV 只存本机状态（快、简单、可靠）；需要随快照同步的配置（分组的快照项、排除、动作，以及应用配置）用快照目录里的 JSON 文件，布局见 [存储策略](docs/architecture/cross-cutting/storage.md)
```

这是对原则的修订，按 `AGENTS.md` 要补一条决策记录（`docs/decisions/*`，同样需要用户确认）。

用户 2026-11-07 在对话中同意，agent:spec-writer 已落地：`DESIGN.md`「配置简单，存储透明」第一条按上文改写，并链接新建的决策记录 [配置持久化分工](../../../docs/decisions/config-persistence-split.md)（可同步配置用 JSON、本机状态用 MMKV 的判断标准，以及推翻「MMKV 是唯一配置持久化」）；`docs/current-sources.md`「存储布局与配置持久化」一行改为同时指向这篇决策。

**落地**（agent:docs-fixer，2026-11-07）：`docs/architecture/cross-cutting/storage.md` 重写「文件布局」树：快照根下的 `app_configs/{packageName@userId}/`，分组目录里的 `group.json`、`items.json`、`excludes.json`、`action.json`、`.nomedia` 和应用图标，包目录下的 `yyyyMMdd_HHmmss_SSS/`（`meta-info.json`、`permissions.json`、各项 `.json` 与 `.tar.zst`）、`apks/` 和 `.snapshot-{uuid}.pending/`。删掉「`apps` 列表存储分组内的应用」和「分组 MMKV 存快照选项、排除规则」两段旧结论；新增「分组与应用配置文件」表；「MMKV 存储」改为四类实例表（默认、`group:`、`groupset:`、`external_instance_access`）及各自的键，`GlobalConfig` 键名按代码改为 `timeline_preset` 等下划线形式；同步表补上分组 JSON 与 `app_configs/`。`overview.md`「配置持久化」和 `security.md`「配置存储」同步，写明 Root 进程不读配置。`docs/current-sources.md` 加「存储布局与配置持久化」一行。`docs/wiki.json`：没有按方案把 `storage.md` 加进 `app` 提醒，因为那组文档已含 `docs/systems/*` 等宽模式，加进去也是改任一篇就算已更新；改为新增 `storage` 提醒，代码 `app/src/main/java/*/config/*`、`ExternalAccessStore.kt`、`AppSuspendTracker.kt`，文档 `storage.md`。未做：`DESIGN.md` 第 25 行及其决策记录（待用户确认，见上）。

## r06-6 Root 服务断开后的行为只有一篇未提交文档在讲，且漏了包管理路径不会重绑

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P2
- 文档：`docs/architecture/root-service.md` 全文没有描述两个服务 Binder 死亡后的行为，`root-service.md:89` 只讲 `IServiceClient` 的代际丢弃。工作区未提交的 `docs/architecture/cross-cutting/security.md:45` 写「Root 服务崩溃后不会主动重连……下一次调用经 `FileSystemProviderImpl.awaitRootService` 懒绑定」。
- 代码：`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:46-90,119-134` 已给 libsu-nio 文件服务加了 `DeathRecipient`，死亡后下一次 `awaitManager` 重绑；`FileSystemProviderImpl.kt:92-117` 在主服务断开时也会重新 `fetchRemote`。但 `provider/src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt:37` 只读 `rootServiceClient.client`，为空就抛 `IllegalStateException`，不触发重绑；`IServiceClient.addConnectionObserver` 在仓库里没有调用方。
- 现象：`security.md` 的新句子容易被读成「所有 Root 调用都会懒重绑」。实际只有经 `IFileSystem` 的调用会重绑，应用列表、权限、强停等经 `IAppManager` 的调用在 Root 服务被杀后会一直失败，直到某次文件系统调用把主服务绑回来。权威的 `root-service.md` 对此不置一词，改重连逻辑的人得去安全页找。2026-08 杂项里「`fsmFuture` 一次性、无重连」在代码侧已修，文档侧没跟上。
- 复发机制：连接生命周期没有归属页，`root-service.md` 与 `security.md` 都写了一部分；`api` 的提醒关联 `root-service.md`，但重连代码在 `provider`，`provider` 的提醒碰到任意架构文档就满足。
- 关联：对应 2026-08 文档偏差「`root-service.md` 未描述 libsu-nio binder 死亡后的行为」一行（代码已修、文档部分修正）和 2026-08 杂项「`FileSystemProviderImpl` 无重连」。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | `git diff` 确认作者说的未提交文档是 `docs/architecture/cross-cutting/security.md:45`，它把已提交版本的「Root 服务崩溃时 libsu 自动重连」改成「不会主动重连，下一次调用经 `awaitRootService` 懒绑定」；`root-service.md:89` 只讲代际丢弃，其余现行文档都没有描述死亡后的行为。代码与作者一致：`FileSystemProviderImpl.kt:46-48,76-90,119-126` 给文件服务挂了 DeathRecipient 并在下次访问时重绑，`FileSystemProviderImpl.kt:92-117` 会重新 `fetchRemote`，而 `AppManagerImpl.kt:36-37` 只读 `client`、为空就抛错，`addConnectionObserver` 只有 `IServiceClient.java:187` 的定义（代码侧见 r02-5）。[加固计划 文档更新](../../plans/2026-08-arch-hardening.md) 的 `root-service.md` 一行绑在 Phase D，而 Phase D 的文件服务重绑代码已先落地，计划也不含 `IAppManager` 不重绑这一点，所以不判已知。 |

**方案**

- 在 `root-service.md` 新增「连接生命周期」一节作为唯一归属：两个服务各自的绑定、死亡处理和重绑触发点，写明经 `IAppManager` 的调用不触发重绑、会一直失败到下一次文件系统调用；`security.md:45` 收成一句话加链接，不再并列描述。
- 未提交的 `security.md:45` 改动由其作者决定去留；若被丢弃，已提交版本的「libsu 自动重连」同样是错的，仍要按上一条改。
- `docs/wiki.json` 让 `FileSystemProviderImpl.kt`、`AppManagerImpl.kt` 的改动明确指向 `root-service.md`，不再由 `docs/architecture/*` 任一篇满足；`docs/current-sources.md` 加「Root 连接与重连」一行。

**落地**（agent:docs-fixer，2026-11-07）：`docs/architecture/root-service.md` 新增「连接生命周期」一节，开头声明是唯一归属。表里列出两个服务各自的绑定入口、死亡后的处理和重绑触发点（主服务在下一次经 `Providers.fileSystem` 或 `FileSystemImpl` 特权方法时由 `awaitRootService` 重新 `fetchRemote`；文件服务在下一次 `awaitManager` 时重新 `onInstall`，都最多等 10 秒），并写明经 `IAppManager` 的调用不触发重绑、会一直失败到下一次文件系统调用，`addConnectionObserver` 没有调用方，在主线程等待重连会抛出，链接 r02-5。`security.md` 原来那句收成一句加链接。`docs/modules/provider/INDEX.md` 的 `AppManagerImpl` 行注明不触发重绑。`docs/current-sources.md` 加「进程拓扑、Root 通道、Root 连接与重连」一行。`docs/wiki.json` 新增 `root-connection` 提醒，代码 `FileSystemProviderImpl.kt`、`AppManagerImpl.kt`、`ProvidersImpl.kt`、`SnapShotRootServiceClient.java`、`IServiceClient.java`，文档只有 `root-service.md`。本节按 2026-11-07 的代码写；r02-5 改动 `AppManagerImpl` 的重绑时要同改这一节，新提醒会在提交时提示。

## r06-7 架构主题在权威表里没有行，`api` 是否允许实现、总览统计数等结论各篇不一

状态：成立。

**观察**（作者：agent:r06-reviewer，2026-11-06）

- 级别：P3
- 文档：`docs/current-sources.md` 只有「旧架构长文的去向」和「模块说明」两行涉及架构，进程拓扑、Root 通道、安全不变量、存储布局都没有行。`AGENTS.md:20` 写「`api` 里的 Java 接口……保持接口和数据类，不写实现」，`api/README.md` 与 `docs/architecture/root-service.md:89,130` 却把 `IServiceClient` 写成 `api` 里的正常成员。`docs/architecture/overview.md:15-18,46,61,91,127-131` 写 app 87 个 Kotlin 文件、provider 34 文件、AIDL 7 个、`ISnapShotRootService` 30+ 方法、Gradle 模块 8 个；`docs/modules/provider/INDEX.md:6,17` 写 34 个源文件。
- 代码：`api/src/main/java/tiiehenry/android/snapshot/app/IServiceClient.java` 现有 753 行绑定实现，同目录还放着 `IServiceClient_FIX.md`。当前计数为 app 181 个 Kotlin 文件，provider 41 个 Kotlin、4 个 Java、2 个 AIDL，AIDL 文件共 10 个（api 7、provider 2、instance-sdk 1），`ISnapShotRootService.aidl` 约 52 个方法，Gradle 模块 9 个。
- 现象：同一主题有三到五篇文档各说一部分（r06-1、r06-4、r06-6 都是这种情况），权威表又没有指定以哪篇为准，读者只能逐篇比对或去读 2026-08 审查。`AGENTS.md` 的 `api` 规则与另两篇文档直接冲突，新人照 `AGENTS.md` 会以为 `IServiceClient` 是要立即迁走的违规，照 `api/README.md` 又会以为可以继续往 `api` 加实现。总览里写死的计数已偏离一倍，读者会据此低估 app 模块规模。
- 复发机制：手写统计数和文件计数没有生成或校验；`current-sources.md` 只在归档旧文时加行，现行文档之间的冲突不会触发补行。
- 关联：`api` 规则冲突对应 2026-08 发现 4（`IServiceClient` 在 `api`）；其余为新问题。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v06-verifier | 成立 | `docs/current-sources.md` 的表里涉及架构的只有「模块说明」「旧架构长文的去向」两行，进程拓扑、Root 通道、安全不变量、存储布局都没有行。计数已复核：app 181 个 Kotlin，provider 41 个 Kotlin、4 个 Java、2 个 AIDL，全仓 AIDL 10 个，`ISnapShotRootService.aidl` 有 52 个方法声明，`settings.gradle.kts:27-35` 共 9 个模块，`IServiceClient.java` 753 行且同目录有 `IServiceClient_FIX.md`，对照 `overview.md:15-18,46,61,127-131` 与 `docs/modules/provider/INDEX.md:6,17` 均已过时。需要微调一处：`api/README.md:3` 自己就写了「这里不写实现」，同时又把 `IServiceClient` 称作基类，属于页内自相矛盾，并不是鼓励往 `api` 加实现；`api` 规则冲突的代码侧主条是 r01-3。 |

**方案**

- 在 `docs/current-sources.md` 加四行：进程拓扑与 Root 通道指向 `root-service.md`，安全不变量与对外控制面指向 `security.md`，存储布局指向 `storage.md`，压缩管线指向 `compression-pipeline.md`；`DESIGN.md`、`AGENTS.md`、`overview.md` 在这些主题上只链接，不复述结论。
- 删掉 `overview.md`「统计」和依赖图里的手写文件数，或改由脚本生成；`docs/modules/provider/INDEX.md:6,17` 同步。
- `api` 是否允许 `IServiceClient` 这类实现随 r01-3 的处置决定：要么迁出并保持 `AGENTS.md:20`，要么改 `AGENTS.md:20` 并补决策记录；在此之前 `api/README.md` 写明它是待迁出的例外。

**落地**（agent:docs-fixer，2026-11-07）：`docs/current-sources.md` 加四行：进程拓扑、Root 通道、Root 连接与重连指向 `root-service.md`；安全不变量与对外控制面指向 `security.md`；存储布局与配置持久化指向 `storage.md`；压缩管线与 tar 启动方式指向 `compression-pipeline.md`。`overview.md` 开头加一段，说明这些主题以哪篇为准、本页只做概览。手写计数：`overview.md` 删掉依赖图和分层图里的文件数，统计表删掉源文件、Kotlin、AIDL、BottomSheet 计数，Gradle 模块改为 9；`root-service.md` 概述和接口表、`docs/modules/provider/INDEX.md`、`docs/glossary.md` 删掉「30+ 方法」与文件数；`docs/modules/app/INDEX.md` 删掉 87 个 Kotlin 文件和 24 个包；`docs/modules/api/INDEX.md` 删掉文件数，并去掉「必须保持纯净」与 `IServiceClient` 绑定实现并存的矛盾。`api` 规则：r01-3 尚未处置，按方案在 `AGENTS.md`、`api/README.md`、`docs/modules/api/INDEX.md`、`root-service.md` 写明 `IServiceClient` 是待迁到 `provider` 的例外，不要照它再加实现。未做：计数改由脚本生成（本次只删除）。
