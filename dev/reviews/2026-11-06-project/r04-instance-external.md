# r04 固定实例与外部控制面

读了 `app/src/main/java/tiiehenry/android/app/snapshot/instance/` 下全部 6 个文件（`InstanceStore.kt`、`InstanceCatalog.kt`、`InstanceSheet.kt`、`InstanceSlot.kt`、`InstancePaths.kt`、`InstanceModels.kt`）、`app/src/main/java/tiiehenry/android/app/snapshot/external/` 下全部 12 个文件（`InstanceGateway.kt`、`InstanceControlService.kt`、`InstanceProvider.kt`、`McpInstanceServer.kt`、`InstanceConfirmActivity.kt`、`InstanceConfirmations.kt`、`ExternalAccess.kt`、`ExternalAccessStore.kt`、`ExternalAccessFragment.kt`、`ExternalRuntime.kt`、`InstanceCaller.kt`、`InstanceProtocol.kt`）、`app/src/main/AndroidManifest.xml`、7 个相关布局文件（`bottom_sheet_instances.xml`、`item_instance.xml`、`dialog_instance_form.xml`、`dialog_instance_confirm.xml`、`popup_instance_actions.xml`、`activity_instance_confirm.xml`、`fragment_external_access.xml`）、三语 `strings.xml` 以及 `instance/` 与 `external/` 下的全部 4 个单测文件，并对照了 `INSTANCE.md`、同日架构审查（r01–r11）与第二期加固计划。

没有发现问题的部分：槽位 id 正则与路径边界（`InstanceNames.isSlotId`、`baseId`）、`instance.json` 写入 `.tmp` → `.bak` → 正式文件的顺序及读取时不回退到已存在正式文件旁的 `.bak`（避免旧 `externalId` 越权）、`InstanceProvider` 只读限制、共享 UID 调用方拒绝（`InstanceCaller.fromUid`）、`listInstances` 按 `externalId` 过滤可见实例、多卡片返回 `AMBIGUOUS_CARD`、实例恢复在 `CancellationException` 时于 `NonCancellable` 中补完同一次恢复，以及三语文案占位符均一致。已被架构审查覆盖而不重复单列的既有项：合并清单缺少 `android.permission.INTERNET` 导致 MCP `ServerSocket` 可能因无 `AID_INET` 权限无法监听（架构审查 r06-2）、实例备份提交流程与 `SnapshotCreator` 重复且未校验 `permissions.json` 与 `snapshotWarnings`（架构审查 r05-4、r05-5、r11-2）、`InstanceCatalog.hasSlots` 与 `referencesApk` 依赖 `fs.exists` / `fs.listDir` 在远端失败时不抛异常而返回 `false` / 空表（架构审查 r10-3 同一根因）。其余低风险项：`ExternalRuntime.refresh` 被 `ExternalAccessFragment` 传入 `requireContext()` 时在单例 `McpInstanceServer` 闭包中捕获了 `SettingsActivity`，以及 `ExternalAccessFragment.onViewCreated` 在 `render()` 之后重复注册 `switchMcp` 监听器且关闭分支漏清空 `binding.mcpToken.text`。共发现 6 条问题。

## r04-1 `McpInstanceServer` 在每个客户端连接的裸线程中无捕获执行 Socket 读写，客户端超时或断连会抛出未捕获异常直接杀死应用进程

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:41`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:72-97`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:100-131`
- 触发条件：本机 MCP 服务开启并成功监听 `127.0.0.1:47331` 后，任意本机进程建立 TCP 连接但 10 秒内未发完 HTTP 头或 `Content-Length` 指定长度的请求体（触发 `SOCKET_TIMEOUT_MS = 10_000` 的 `SocketTimeoutException`），或在读取请求、写出响应中途关闭/重置连接（触发 `SocketException` 或其他 `IOException`）。
- 影响：`server.accept()` 后以 `Thread { handle(client) }.start()` 为每个连接直接启动裸 `java.lang.Thread`，而 `handle`、`readHeader`、`readExactly` 与 `out.write` 全程没有任何 `try/catch`（`client.use` 仅在 `finally` 中关闭 Socket 并原样重抛异常）。在 Android 运行时中，任意后台线程未捕获的异常都会交给默认的 `RuntimeInit$KillApplicationHandler`，导致整个 `tiiehenry.android.app.snapshot` 进程直接崩溃退出，中断正在进行的快照或恢复；且连接在进入 `answer()` 鉴权前就已执行 `readHeader` / `readExactly`，本机任意无需持有 MCP 令牌的进程只需连上端口空等 10 秒即可使本应用崩溃。
- 修复方向：在 `McpInstanceServer.handle` 最外层包裹 `try/catch (e: Exception)` 捕获 Socket 超时与 IO 异常并安静关闭连接；将无上限的 `Thread { ... }.start()` 改为有界线程池或协程调度，防止并发连接耗尽线程。补一条单测：向 `handle` 或读取流程注入抛出 `SocketTimeoutException` / `IOException` 的流，断言异常不逃逸出处理入口。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:33-45` 的 `try/catch` 只包住 `accept()` 循环本身，`:41` 为每个连接启动的 `Thread { handle(client) }` 没有任何异常捕获。`handle`（`:72-97`）设置 `socket.soTimeout = SOCKET_TIMEOUT_MS`（`:74`，`:187` 为 10 秒）后，在 `answer()` 校验 Bearer 令牌（`:133-138`）之前先调 `readHeader`（`:100-120`）和 `readExactly`（`:122-131`），并在 `:94-95` 执行 `out.write`；`client.use` 只负责关闭连接并原样重抛 `SocketTimeoutException` 或 `IOException`。全仓未注册自定义 `UncaughtExceptionHandler`，Android 默认的 `RuntimeInit$KillApplicationHandler` 会在任意后台线程抛出未捕获异常时直接终止应用进程，级别维持 P1。 |

**方案**

- 将 `McpInstanceServer.handle`（`McpInstanceServer.kt:72-97`）拆出可注入 `InputStream` / `OutputStream` 的 `internal fun serveClient(input: InputStream, output: OutputStream)`，并在 `handle(client)` 最外层用 `try/catch (e: Exception)` 包裹 `client.use { ... }`，捕获 `IOException` 等读写异常并记录调试日志，不再向线程外抛出。
- 在 `McpInstanceServer` 内用固定上限的线程池（如 `Executors.newFixedThreadPool(4)` 配合有界队列，在 `stop()` 时关闭）替代 `:41` 无上限的 `Thread { handle(client) }.start()`。
- 不变量：单个 MCP 客户端连接的超时、断连、畸形报文或写回失败不得逃逸出客户端处理入口，也不得终止监听线程或应用进程。
- 测试：在 `McpInstanceServerTest` 中向客户端处理函数传入抛 `SocketTimeoutException` 和 `IOException` 的流，断言调用正常返回不抛异常。

**落地**（agent:instance-fixer，2026-11-07）：`McpInstanceServer` 拆出 `internal fun serveClient(input, output): Boolean`，读头、读体、`answer` 和写回全部在其中 `try/catch (e: Exception)`，失败返回 false；`handle(client)` 只设 `soTimeout` 并在外层再包一层 `try/catch` 吞掉 `getInputStream` / `close` 的异常。`start()` 为每个监听器建 `ThreadPoolExecutor`（4 个守护线程，`ArrayBlockingQueue(16)`），`RejectedExecutionException` 时直接关闭新连接，监听线程退出时 `shutdown()`。测试（`McpInstanceServerTest`）：`client_read_timeout_does_not_escape`、`client_reset_during_body_does_not_escape`、`client_closed_before_response_does_not_escape`、`complete_request_gets_http_response`。`INSTANCE.md` 的 MCP 小节补了连接上限和单连接失败不影响进程。未做：真机上用 `nc 127.0.0.1 47331` 空连 10 秒、或并发 20 个空连接，确认应用不崩、MCP 仍可用。

## r04-2 外部切换实例 `InstanceConfirmations.ask` 误判通知与后台启动成功，且 `getOperation` 不推进 10 分钟确认超时，导致调用方在无确认入口时挂起长达 24 小时

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P1
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:34-58`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:67-115`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:98-105`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:184-197`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:272`、`app/src/main/AndroidManifest.xml:23`、`app/build.gradle.kts:17`
- 触发条件：
  1. 应用 `targetSdk = 36`，在 Android 13+ 上 `POST_NOTIFICATIONS` 是运行时危险权限，但全仓没有任何代码调用 `requestPermissions` 申请该权限（或用户在系统设置中关闭了通知）；此时应用在后台收到外部 `switchInstance` 请求。
  2. 或者通知已正常发出，但用户划掉通知（未触发 Activity），或超过 10 分钟（`PENDING_TTL_MS`）未点击确认，外部调用方持续轮询 `getOperation`。
- 影响：
  1. 在无通知权限时，`NotificationManagerCompat.notify` 不会抛 `SecurityException`（系统服务静默丢弃通知并正常返回），第 100 行仍将 `shown = true`；第 105 行 `appContext.startActivity(intent)` 在后台被 Android 10+ 后台 Activity 启动限制（BAL）拦截时，系统同样只返回 `START_ABORTED` 而不向调用进程抛异常，第 106 行再次将 `shown = true`。结果用户既看不到通知也看不到 `InstanceConfirmActivity`，`ask()` 却返回 `true`，违背 `INSTANCE.md`「确认通知和确认页都打不开时立即成为 `error` / `FAILED`」的设计契约。
  2. 通知未设置 `deleteIntent`，用户划掉通知后不再有任何入口打开确认页；而 `InstanceGateway.operation`（`getOperation`）只按 24 小时的 `OPERATION_TTL_MS` 过期，从不调用 `InstanceConfirmations.peek(id)` 或 `prune()`（`prune` 只在下一次 `switchInstance` 调用 `put` 时触发，`peek` 只在打开 `InstanceConfirmActivity` 时触发）。因此即使 10 分钟确认有效期已过，轮询 `getOperation` 的调用方仍会继续收到长达 24 小时的 `state: "confirm", code: "CONFIRM_REQUIRED"`。
- 修复方向：`InstanceConfirmations.ask` 发通知前先检查 `NotificationManagerCompat.from(appContext).areNotificationsEnabled()`，仅当通知确实可用且 `notify` 成功时才因通知置 `shown = true`；后台调用 `startActivity` 不能作为无通知权限时的成功兜底，并在开启对外实例服务时检查/请求 `POST_NOTIFICATIONS`。给确认通知补 `setDeleteIntent` 触发 `cancel`。在 `InstanceGateway.operation` 返回前先对仍在 `confirm` 态的 `id` 调用 `InstanceConfirmations.peek(id)`，使 10 分钟超时在轮询时立即把操作翻转为 `CANCELLED`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `app/build.gradle.kts:17` 的 `targetSdk = 36`，`app/src/main/AndroidManifest.xml:23` 声明了 `POST_NOTIFICATIONS`，但全仓无任何运行时权限申请；`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:99-100` 未检查 `areNotificationsEnabled()` 就置 `shown = true`，`:105-106` 在后台调用 `appContext.startActivity(intent)` 被系统 BAL 静默拦截（返回 `START_ABORTED` 不抛异常）时也置 `shown = true`。同时 `InstanceConfirmations.peek(id)`（`:48-58`，含 10 分钟 `PENDING_TTL_MS` 超时取消）只在 `InstanceConfirmActivity.kt:29` 调用，`prune`（`:67-75`）只在 `put`（`:41`）调用，而 `InstanceGateway.operation`（`InstanceGateway.kt:184-197`）只检查 24 小时 `OPERATION_TTL_MS`（`:272`），导致轮询方在 10 分钟后仍收到 `confirm`。建议级别改为 P2：等待确认期间尚未进入 `InstanceStore.restore`，不占 `PackageOpGuard` 也不改写目标应用数据，影响限于外部调用方轮询挂起而非数据损坏或进程崩溃。 |

**方案**

- 在 `InstanceConfirmations.ask`（`InstanceConfirmations.kt:78-115`）中，仅当 `open != null && NotificationManagerCompat.from(appContext).areNotificationsEnabled()` 且 `notify` 未抛异常时才将通知计为 `shown = true`；`startActivity(intent)` 仅在应用处于前台可见（如 `ProcessLifecycleOwner` 或前台 Activity 存活）时才计为 `shown = true`，并在 `ExternalAccessFragment` 打开对外服务开关时检查及请求 `POST_NOTIFICATIONS`。
- 在 `InstanceGateway.operation`（`InstanceGateway.kt:184-197`）返回 `entry.result` 前先调用 `InstanceConfirmations.peek(id)`（再重读 `operations[id]`），使超过 10 分钟 `PENDING_TTL_MS` 的待确认项在轮询时立即翻转为 `error` / `CANCELLED`。
- 不变量：当用户没有任何可达入口完成确认时，`ask` 必须立即返回 `false` 并将操作置为 `FAILED`；待确认项超过 `PENDING_TTL_MS` 后，下一次 `getOperation` 必须返回 `CANCELLED`。
- 测试：将 `InstanceConfirmations` 的超时与 `InstanceGateway` 状态推进抽成可注入时钟的纯函数，在 `ExternalAccessTest` 中单测 10 分钟超时后轮询 `getOperation` 立即返回 `CANCELLED`。

**落地**（agent:external-fixer，2026-11-07）：`InstanceConfirmations.ask` 只在 `canNotify`（`areNotificationsEnabled()` 且确认渠道不是 `IMPORTANCE_NONE`）并且 `notify` 未抛异常时把通知算作可达；`startActivity` 只在已发出通知或本应用可见时才尝试，且只在可见时算数，可见性取 `ProcessLifecycleOwner` 是否至少 `STARTED`（为此在 `app` 显式依赖 `androidx.lifecycle:lifecycle-process`，此前已经是传递依赖）。判定抽成纯函数 `promptReachable`。`ExternalAccessFragment` 打开总开关时在 Android 13+ 申请 `POST_NOTIFICATIONS`，通知不可用时开关下方显示错误色提示，点按进入系统通知设置。`InstanceGateway.operation` 改调伴生对象的 `poll(id, caller, now)`：先确认操作属于该调用方，再 `InstanceConfirmations.peek(id, now)` 让过期待确认项翻成 `CANCELLED`，然后重读 `operations[id]`；`peek` 与 `put` 都可注入时钟（`putAt`）。方案外未做：没有给通知加 `deleteIntent`，划掉通知后靠 10 分钟有效期在下次轮询时取消；若加，需处理确认页已打开时通知被划掉的冲突。测试（`ExternalAccessTest`）：`stale_confirmation_is_cancelled_on_poll`、`poll_does_not_expire_another_callers_confirmation`、`background_activity_start_is_not_a_reachable_prompt`。`INSTANCE.md` 操作流程写明通知与前台的判定、无通知权限时切换直接失败、轮询时的 10 分钟超时。未做：真机在 Android 13+ 拒绝通知权限、本应用退到后台时由外部调用 `switchInstance`，确认立即得到 `FAILED`；授予权限后通知能打开确认页；不点确认等 10 分钟后轮询得到 `CANCELLED`。需求条目建议（与 r04-6 合为一条，编号由 agent:spec-writer 在 `snapshot-safety.md` 续排）：「外部切换实例的确认状态如实推进」。.1 确认通知不可用（应用通知或确认渠道关闭）且本应用不可见时，`switchInstance` 立即返回 `error` / `FAILED`，后台启动确认页不算可达入口；.2 待确认项超过 10 分钟后，调用方下一次 `getOperation` 返回 `CANCELLED`；.3 用户确认后到恢复结束前，`getOperation` 返回 `RUNNING`，不因确认有效期被取消；.4 确认页在恢复期间重建时继续显示进度、结束后关闭，不遗留对话框窗口（人工验证）。.1 至 .3 由 `ExternalAccessTest` 覆盖。需求已补：AS-20.1 至 AS-20.4，`ExternalAccessTest` 已标 .1 至 .3；.4 为人工验证，agent:spec-writer 以代码阅读核对（2026-11-07）。

## r04-3 `InstanceGateway.bind` 在包级锁外读取实例并校验 `externalId` 归属，且 `bindInstance` 允许空 `externalId` 返回成功

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:136-137`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:165-174`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:58-63`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:70-91`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceModels.kt:59-84`
- 触发条件：
  1. 两个外部请求并发对同一未绑定实例调用 `bindInstance`（传入不同 `externalId`），或外部 `bindInstance` / `unbindInstance` 与应用内 `InstanceSheet` 编辑资料并发执行。
  2. 调用方调用 `bindInstance` 时未传 `externalId`（或传空串/空白串），或对未绑定实例调用 `unbindInstance` 并传入任意 `externalId`。
- 影响：
  1. `InstanceStore.update`、`restore`、`delete` 都在 `guarded`（持有 `PackageOpGuard` 并完成 `reconcileAll`）内部调用 `requireOwned` 校验归属，但 `InstanceGateway.bind` 在锁外调用 `worker.list()` 读取 `current` 并校验 `InstanceProtocol.ownsInstance`，随后才调用 `worker.edit(current.id, current.name, current.account, current.note, writeExternalId)` 加锁写入。两个并发 `bindInstance` 请求都会在锁外看到 `current.externalId == ""` 并通过校验，后进锁的一方在 `edit` 内不重验归属，直接覆盖前一方刚绑定的 `externalId`，而双方都收到 `ok: true`；若与应用内编辑资料并发，`bind` 还会把锁外读到的旧 `name`、`account`、`note` 传进 `edit`，冲掉用户刚修改的字段。
  2. `bindInstance` 传空 `externalId` 时，`ownsInstance("", "")` 为 `true`，`InstanceNames.check` 将 `externalId` 视为可选字段放行，最终写入空串并返回 `ok: true`，调用方误以为绑定成功；对原本未绑定的实例调用 `unbindInstance` 并传任意 `externalId` 时，也因 `ownsInstance("", request.externalId)` 为 `true` 而无意义重写 `instance.json` 并刷新 `updatedAt`。
- 修复方向：在 `InstanceStore` 内新增受 `guarded` 保护的 `bind(id, externalId)` 与 `unbind(id, expectedExternalId)`：在锁内 `reconcileAll()` 后读取 `current` 并校验归属，只更新 `externalId` 与 `updatedAt`，不从锁外回传 `name`、`account`、`note`；`bind` 要求正规化后的 `externalId` 非空（为空抛 `InstanceError.VALIDATION`），`unbind` 要求 `expectedExternalId` 非空且与 `current.externalId` 相等（否则抛 `InstanceError.NOT_FOUND`）。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:165-174` 的 `bind` 先在 `guarded` 锁外调用 `worker.list()`（`InstanceStore.kt:49`）读取 `current` 并校验 `InstanceProtocol.ownsInstance`，再调用 `worker.edit`（`InstanceStore.kt:70-91`）进锁写入；而 `edit` 只调 `catalog.read(id)` 与 `requireInfo`，不重验 `current.externalId`，因此两个先后进锁的并发请求会相互覆盖绑定，或用锁外旧的 `name`、`account`、`note` 覆盖应用内刚修改的资料。同时 `InstanceModels.kt:73-74` 将 `externalId` 当作可选字段（空串返回 `""`），`InstanceProtocol.kt:25-26` 对未绑定实例或空串调用方的 `ownsInstance` 返回 `true`，导致 `bindInstance` 传空 `externalId` 或对未绑定实例调用 `unbindInstance` 都会改写 `instance.json` 并返回成功，级别维持 P2。 |

**方案**

- 在 `InstanceStore.kt` 中新增受 `guarded` 保护的 `bind(id: String, externalId: String): String` 与 `unbind(id: String, expectedExternalId: String): String`，`InstanceGateway.perform`（`InstanceGateway.kt:136-137`）直接调用这两个方法并删去锁外的 `InstanceGateway.bind`。
- 在锁内 `reconcileAll()` 后由 `catalog.read(id)` 读取最新 `current`，只改写 `externalId` 与 `updatedAt`，保留锁内读到的 `current.name`、`current.account`、`current.note`。
- 不变量：`bind` 的 `externalId` 正规化后必须非空且满足 `InstanceProtocol.ownsInstance(current.externalId, info.externalId)`；`unbind` 的 `expectedExternalId` 必须非空且与 `current.externalId` 严格相等（未绑定实例或归属不匹配一律抛 `InstanceError.NOT_FOUND`），归属判断与元数据写入在同一把 `PackageOpGuard` 锁内完成。
- 测试：在 `InstanceInfoTest` / `ExternalAccessTest` 中补充绑定与解绑归属校验纯函数单测，覆盖空 `externalId` 拒绝、未绑定实例解绑拒绝及已绑定实例跨调用方抢绑拒绝。

**落地**（agent:instance-fixer，2026-11-07）：`InstanceStore` 新增 `bind(id, externalId)` 与 `unbind(id, expectedExternalId)`，都在 `guarded` 内 `catalog.read(id)` 后判归属，经 `writeExternalId` 只改 `externalId` 与 `updatedAt`；`bind` 先把 `externalId` 去空白，为空抛 `InstanceError.VALIDATION`（`instance_external_invalid`，对外为 `FAILED`），再用 `requireInfo` 查同卡重复。归属判断抽成纯函数 `InstanceProtocol.mayBind` / `mayUnbind`。`InstanceGateway.perform` 直接调这两个方法，删去锁外的 `bind`。方案外一处：`InstanceStore.edit` 去掉 `externalId` 参数，改为保留锁内读到的 `current.externalId`，否则应用内编辑会用表单打开时的旧值冲掉并发写入的绑定；`InstanceSheet` 调用随之改。测试（`ExternalAccessTest`）：`bind_requires_external_id_and_ownership`、`unbind_only_clears_own_binding`。`INSTANCE.md` 的 `externalId` 条补了空值、未绑定解绑和锁内判断。未做：`InstanceStore.bind` / `unbind` 依赖 `SnapshotApp` 与 `PackageOpGuard`，没有锁内并发的单测；真机用两个调用方并发 `bindInstance` 同一实例，确认只有一方成功。需求已补：AS-11（`externalId` 去空白后不能为空、未绑定实例解绑返回 `INSTANCE_NOT_FOUND`、归属判断与写入在同一把包级锁内、应用内编辑不改 `externalId`），`ExternalAccessTest` 已标 AS-11.1、AS-11.2；AS-11.3 标为人工验证，agent:spec-writer 以代码阅读核对（2026-11-07）。

## r04-4 `InstanceSheet` 非恢复操作在主线程构造 `InstanceStore` 并立即解析 `fileSystem`，Root 服务断连需重绑时直接在主线程抛异常失败

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceSheet.kt:476-486`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:38-45`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:107`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:127`、`provider/src/main/java/tiiehenry/android/snapshot/provider/filesystem/FileSystemProviderImpl.kt:136-140`
- 触发条件：Root 服务或 `FileSystemManagerRootService` 在后台被系统回收断开后，用户在 `InstanceSheet` 中执行新建实例、更新备份、编辑资料或删除实例（即 `detached = false` 的全部操作）。
- 影响：`InstanceSheet.runOp` 在 `detached = false` 时使用 `host.lifecycleScope`（默认调度在 `Dispatchers.Main.immediate`）启动协程，在进入 `InstanceStore.guarded` 的 `withContext(Dispatchers.IO)` 之前，先在主线程执行 `InstanceStore(storeContext, app, progress)` 构造函数。构造函数第 43 行立即读取 `SnapshotApp.getInstance().fileSystem`，触发 `FileSystemProviderImpl.provide()`；一旦底层服务需要重连，`awaitRootService()` 或 `awaitManager()` 中的 `check(Looper.myLooper() != Looper.getMainLooper())` 立即在主线程抛出 `IllegalStateException("Root service reconnecting")` / `"File service reconnecting"`，被 `runOp` 捕获后直接弹出英文异常文本 Toast 并中止操作，无法在 IO 线程完成懒重连（架构审查 r04-2 仅覆盖了 `SnapshotViewModel.appDeps()`，未覆盖 `InstanceSheet` 与 `InstanceStore`）。
- 修复方向：将 `InstanceStore` 的 `fs`、`appManager`、`catalog` 改为懒加载（只在 `guarded` 的 `withContext(Dispatchers.IO)` 内首次访问）或在 `InstanceSheet.runOp` 的协程里统一通过 `withContext(Dispatchers.IO)` 构造并调用 `InstanceStore`。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceSheet.kt:478-485` 在 `detached = false` 时用 `host.lifecycleScope.launch`（`Dispatchers.Main.immediate`）启动协程，并在进入 `InstanceStore.guarded` 的 `withContext(Dispatchers.IO)`（`InstanceStore.kt:373`）之前先在主线程执行 `InstanceStore(storeContext, app, progress)` 构造；其中 `confirmUpdate`（`:180`）和 `actionDelete`（`:209`）之前没有任何 IO 预热，`showForm`（`:246-281`）若在校验后断连也会命中。`InstanceStore.kt:43-45` 在构造期立即求值 `SnapshotApp.getInstance().fileSystem`，触发 `FileSystemProviderImpl.kt:136-140` 的 `provide()`，服务断连需重绑时 `:107` 或 `:127` 的主线程 `check` 立即抛 `IllegalStateException`。[架构审查](../2026-11-06-architecture/README.md) 的 r04-2 只覆盖 `SnapshotViewModel.appDeps()`，未包含 `InstanceStore` 与 `InstanceSheet`，级别维持 P2。 |

**方案**

- 将 `InstanceStore.kt:43-45` 的 `fs`、`appManager`、`catalog` 改为 `by lazy(LazyThreadSafetyMode.NONE)`（或每次在 IO 上下文中解析），并将 `list()` 也限制在后台线程调用。
- 在 `InstanceSheet.runOp`（`InstanceSheet.kt:483-485`）中把 `InstanceStore(storeContext, app, progress).block()` 包进 `withContext(Dispatchers.IO)`，确保构造与执行始终不在主线程触发 `FileSystemProviderImpl.provide()`。
- 不变量：任何 `IFileSystem` / `IAppManager` 的获取与重连等待只发生在后台线程，主线程不直接调用 `SnapshotApp.getInstance().fileSystem`。
- 测试：在架构审查 r04-2 的主线程 `fileSystem` 源码扫描单测中一并纳入 `InstanceStore.kt` 与 `InstanceSheet.kt`，断言主线程入口不直接求值 `fileSystem`。

**落地**（agent:instance-fixer，2026-11-07）：`InstanceStore` 的 `fs`、`appManager`、`catalog` 改为 `by lazy`，构造时不再取 `SnapshotApp.fileSystem`；`InstanceSheet.runOp` 把 `InstanceStore(storeContext, app, progress).block()` 包进 `withContext(Dispatchers.IO)`，`detached` 两条路径都一样。`list()` 仍要求调用方在后台线程：`InstanceGateway` 在 Binder 线程调用，`InstanceSheet` 自己用 `InstanceCatalog` 且已在 IO 上。架构审查 r04-2 的主线程扫描单测在仓库里不存在，改为新增 `InstanceProviderThreadTest`：`store_resolves_providers_lazily`、`sheet_builds_store_on_io`、`sheet_reads_file_system_only_on_io`。`INSTANCE.md` 边界情况补了一句。未做：真机上杀掉 Root 服务后在实例表里新建、更新、编辑、删除，确认走 IO 重连而不是弹「Root service reconnecting」。

## r04-5 `InstanceStore.backup` 在新建实例的 `publishCommit` 失败抛错后，`finally` 的 `reconcileDetailed` 会将未发布的 `.committing` 目录转正为正式实例

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P2
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:51-55`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:216-252`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceCatalog.kt:121-166`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceCatalog.kt:252-274`
- 触发条件：新建实例 `InstanceStore.create` 在 `publish` 阶段已完成 `fs.move(tasks.dir, tasks.finalDir)`（`ownsCommittingDir = true`）及 `fs.move(pendingManifest, manifest)`，此时 `{id}.committing` 内同时具备可读的 `meta-info.json` 与 `instance.json`；随后第 228 行的 `catalog.publishCommit(id)` 因瞬时读取未决（`backupReady` 返回 `Unknown`）或 `fs.move(committing, finalSlot)` 返回 `false` 而失败。
- 影响：`publish` 块在第 229 行抛出 `InstanceException(instance_save_failed)`（此时 `published = false`、`failure != null`），向界面或外部 SDK / MCP 调用方报告创建失败；但紧接着 `finally` 块因 `ownsCommittingDir == true` 执行 `catalog.reconcileDetailed(id)`。由于新建实例尚无 `{id}` 与 `{id}.previous`，且 `{id}.committing` 内的清单已提前改名为正式 `meta-info.json`（`backupReady(committing) == SlotReadiness.Ready`），`reconcileDetailed` 第 252–273 行将其当作进程崩溃遗留的完整提交目录，直接调用 `fs.move(committing, slot)` 转正为正式实例（若当次移动仍失败，下次 `reconcileAll` 也会将其转正）。最终调用方收到 `FAILED` 错误，磁盘和列表里却多出了该实例。
- 修复方向：当 `published == false` 且 `existing == null`（新建实例未完成发布）时，`finally` 中应直接删除 `committingDir` 而不是调用会把 `.committing` 转正的 `reconcileDetailed`；或者把 `meta-info.pending.json` 改名为 `meta-info.json` 移到槽位目录到位之后，使未完成发布的 `.committing` 不会被误判为已就绪槽位。在 `InstanceCatalogTest` 增加新建实例 `publishCommit` 失败后不产生正式槽位的测试。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:221-230` 在 `publish` 中先将 `tasks.dir` 移入 `tasks.finalDir`（`{id}.committing`）并置 `ownsCommittingDir = true`，接着在 `:228` 先执行 `fs.move(pendingManifest, manifest)` 把清单改名为正式 `meta-info.json`，然后才调用 `catalog.publishCommit(id)`。新建实例时 `existing == null`（`:53`），磁盘上没有 `{id}` 和 `{id}.previous`；一旦 `publishCommit(id)`（`InstanceCatalog.kt:121-166`）返回 `false`，`:229` 抛出 `InstanceException`（`published = false`），而 `:242-244` 的 `finally` 因 `ownsCommittingDir == true` 调用 `catalog.reconcileDetailed(id)`。`InstanceCatalog.kt:252-273` 看到仅有 `committing` 且 `backupReady(committing) == SlotReadiness.Ready`，便执行 `fs.move(committing, slot)` 将其转正为正式实例（即使当次移动失败，下次 `reconcileAll` 也会转正），导致调用方收到失败而实例却已生成，级别维持 P2。 |

**方案**

- 在 `InstanceStore.backup` 的 `finally`（`InstanceStore.kt:241-247`）中区分新建与更新：当 `!published && existing == null` 时，若 `ownsCommittingDir` 为真则直接调用 `fs.delete(committingDir)`（以及兜底 `catalog.deleteSlot(id)`）清理未发布的新建槽位，不调用会将 `.committing` 转正的 `reconcileDetailed(id)`。
- 若 `publishCommit(id)` 在 `existing != null`（更新已有实例）时失败且 `!published`，同样先确保旧槽位 `{id}` 从 `{id}.previous` 恢复后删除 `{id}.committing`，禁止未成功的 `publishCommit` 在 `finally` 或后续 `reconcileAll` 中把本次失败的新备份转正。
- 不变量：`backup` 向调用方抛出异常时，新建实例不得在磁盘上留下正式槽位或可被 `reconcileAll` 转正的 `.committing` 目录。
- 测试：在 `InstanceCatalogTest` 中新增用例，模拟新建实例的 `publishCommit` 因 `allowMove = false` 失败后执行失败清理与后续 `reconcileAll()`，断言最终不存在 `slot` 与 `slot.committing`。

**落地**（agent:instance-fixer，2026-11-07）：`InstanceCatalog` 新增 `discardCommit(id)`：删 `{id}.committing`，删不掉就把其中的 `meta-info.json` 改回 `meta-info.pending.json`，使 `reconcileDetailed` 只会把它当未完成的备份删除；返回 false 表示两步都失败。`InstanceStore.backup` 的 `finally` 在 `!published && ownsCommittingDir` 时先 `discardCommit(id)`（失败则不再收成，保留现场），新建实例（`existing == null`）再 `deleteSlot(id)`，之后才按原条件 `reconcileDetailed(id)`；更新失败因此回到 `{id}` 或 `.previous` 里的旧那一份。测试（`InstanceCatalogTest`，`MemoryFs` 加 `rejectMove`）：`failed publish of a new instance leaves no slot after reconcile`、`undeletable failed commit is demoted so reconcile cannot publish it`、`failed publish of an update keeps the old slot`。`backup` 本身依赖 `ArchiveMaker` 与 `SnapshotApp`，`finally` 的分支没有单测。进程在发布中途被杀时，下次收成仍会转正 `.committing`（没有调用方收到失败），`INSTANCE.md` 已写明。未做：真机验收。

## r04-6 `InstanceConfirmActivity` 确认后不把操作状态切到 `running`，且恢复期间若发生配置变更重建会泄漏进度弹窗并直接关闭页面

状态：成立。

**观察**（作者：agent:r04-reviewer，2026-11-06）

- 级别：P3
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmActivity.kt:20-33`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmActivity.kt:45-94`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmActivity.kt:111-116`
- 触发条件：用户在 `InstanceConfirmActivity` 点击「确认覆盖当前数据」开始恢复目标应用实例；在恢复执行期间（大型应用可能耗时数十秒至数分钟），外部调用方轮询 `getOperation`，或系统发生配置变更（切换深色模式、语言、字体大小、分屏/折叠屏尺寸变化）触发 Activity 重建。
- 影响：
  1. 点击确认后，`InstanceConfirmActivity` 只调用 `InstanceConfirmations.take(id)` 取走待确认项并启动后台恢复协程，未更新 `InstanceGateway` 中的操作状态，导致恢复进行期间外部调用方轮询 `getOperation` 仍一直收到 `state: "confirm", code: "CONFIRM_REQUIRED"`，无法区分「等待用户点确认」与「用户已确认、正在恢复」。
  2. `confirming` 仅为普通成员变量，未写入 `savedInstanceState`，且 `onDestroy()` 未关闭 `progress`（`ItemProgressDialog(this)`）。配置变更重建时，旧 Activity 销毁会造成 `WindowLeaked`，恢复结束后 `runOnUiThread` 还会在已销毁的旧实例上执行；而新创建的 Activity 在 `onCreate` 中调用 `InstanceConfirmations.peek(id)`，因 `id` 已被 `take(id)` 移除而拿到 `null`，立即 `finish()` 退出，用户界面与进度框直接消失。
- 修复方向：用户点击确认并通过 `stillAllowed(job)` 校验后，立即调用 `InstanceGateway.complete(id, "running", "", ExternalAccess.RUNNING)`（或专用状态更新方法）并调用 `InstanceConfirmations.dismiss(this, id)`；在 `onDestroy()` 中关闭当前 `progress` 对话框避免窗口泄漏，并记录正在执行恢复的 `id`（或通过 `savedInstanceState` / 内存运行表查询），使重建后的 `InstanceConfirmActivity` 能重新展示恢复进度并在完成时正常结束。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v04-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmActivity.kt:45-68` 在用户点击确认并通过 `stillAllowed(job)` 后，直接启动 `CoroutineScope(SupervisorJob() + Dispatchers.IO)` 执行 `InstanceStore.restore`，直到 `:68` 结束才调 `InstanceGateway.complete(id, "done", message)`，期间轮询 `getOperation` 一直停在 `InstanceGateway.kt:98` 写入的 `confirm`（`CONFIRM_REQUIRED`）。同时 `AndroidManifest.xml:76-80` 未声明 `configChanges`，`InstanceConfirmActivity.kt:20` 的 `confirming` 未存入 `savedInstanceState`，`:58-60` 显示的 `ItemProgressDialog(this)` 也未保存为成员变量并在 `onDestroy()`（`:111-116`）中关闭；配置变更重建时旧 Activity 会泄漏对话框窗口，新 Activity 在 `:29-33` 调 `InstanceConfirmations.peek(id)` 因 `:46` 已 `take(id)` 而拿到 `null` 并立即 `finish()`，级别维持 P3。 |

**方案**

- 在 `InstanceConfirmActivity.kt:55` 通过 `stillAllowed(job)` 后，立即调用 `InstanceGateway.complete(id, "running", "", ExternalAccess.RUNNING)` 和 `InstanceConfirmations.dismiss(this, id)`，将操作状态从 `confirm` 推进到 `running`。
- 将 `progress: ItemProgressDialog?` 存为 `InstanceConfirmActivity` 成员变量，在 `onDestroy()`（`:111-116`）中调用 `progress?.dismissItem()` 释放窗口；同时维护进程内正在恢复的确认项状态（或转发进度回调到当前活跃 Activity），使重建后的 `InstanceConfirmActivity` 在 `peek(id) == null` 但该 `id` 仍在恢复中时继续展示进度弹窗，并在恢复完成时自动 `finish()`。
- 不变量：用户点击确认后，`getOperation` 在恢复完成前必须返回 `state = "running"`、`code = "RUNNING"`；Activity 销毁时不得遗留未关闭的 `AlertDialog` 窗口。
- 测试：在 `ExternalAccessTest` 中补充确认通过后操作状态由 `confirm` 转为 `running` 再转为 `done` / `error` 的状态流转单测。

**落地**（agent:external-fixer，2026-11-07）：`InstanceConfirmations` 新增进程内的恢复表：`beginRestore(id, message)` 把操作写成 `running` / `RUNNING` 并登记一个 `RestoreProgress`，`restoring(id)` 查询，`endRestore(id)` 在主线程关闭已挂上的进度框后移出表。`RestoreProgress`（新文件）实现 `IItemProgressDialog`，交给 `InstanceStore.restore` 作进度，保存最近的文字与进度，在主线程转发给当前挂上的对话框，`attach` 时重放；恢复已结束再 `attach` 会立即回调关闭。`InstanceConfirmActivity` 复核通过后先 `dismiss` 通知、再 `beginRestore`，进度框存为成员，`onDestroy` 先 `detach` 再 `dismissItem`，不再泄漏窗口，也不再在已销毁的旧页面上 `runOnUiThread`；`onCreate` 先查 `restoring(id)`，恢复仍在进行时禁用按钮、重新显示进度并在结束时 `finish()`，不再因 `peek(id) == null` 直接关页。返回键回调提前注册，两条路径都拦住返回。测试（`ExternalAccessTest`）：`confirmed_switch_reports_running_until_result`（确认后轮询为 `RUNNING`，超过 10 分钟仍不被取消，`complete` 后为 `done`）。`INSTANCE.md` 操作流程补了 `running` 和重建后续显进度。未做：真机在恢复大应用期间切换深色模式或语言，确认进度框续显、无 `WindowLeaked`、结束后页面自动关闭；外部轮询在确认后立即看到 `RUNNING`。需求已补：AS-20.3（确认后为 `RUNNING`）、AS-20.4（重建后续显进度，人工验证），与 r04-2 合为一条（agent:spec-writer，2026-11-07）。
