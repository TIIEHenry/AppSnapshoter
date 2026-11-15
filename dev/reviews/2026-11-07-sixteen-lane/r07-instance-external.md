# r07 固定实例与外部控制面

审查了 `app/src/main/java/tiiehenry/android/app/snapshot/instance/` 下 6 个源码文件、`app/src/main/java/tiiehenry/android/app/snapshot/external/` 下 13 个源码文件（含未提交的新文件 `RestoreProgress.kt`）、`app/src/main/AndroidManifest.xml`，以及 `app/src/test/java/tiiehenry/android/app/snapshot/instance/` 下 3 个、`app/src/test/java/tiiehenry/android/app/snapshot/external/` 下 2 个测试文件，共 25 个文件；本路前缀里 10 个有未提交改动的文件逐个看了改动。跳过的已登记问题：2026-11-06 项目审查 r04-1 至 r04-6（r04-2、r04-6 工作区正按方案修改，r04-2 方向里的通知 `deleteIntent` 也归它）及其引言里的两条低风险项、r06-5；2026-11-06 架构审查 r06-2（含缺 `INTERNET`、已同意调用方可不经确认改删未绑定实例）、r02-3、r05-4、r05-5、r11-2、r10-3、r09-1、r09-3；2026-10-24 r10-1 至 r10-5。因条数上限未单列的较轻观察：`InstanceConfirmations.take` 不检查 10 分钟有效期；异步写操作经 `InstanceGateway.resultOperation` 转写结果时丢掉 `AMBIGUOUS_CARD` 的 `groups`；确认页没有防遮挡触摸。本路共发现 5 条。

## r07-1 「同意待处理的调用方」在点击时整批放行存储里的全部待同意项，列表回到前台也不刷新，会同意用户没看到的调用方

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-07）

- 级别：高
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalAccessFragment.kt:46-52`、`app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalAccessFragment.kt:53-58`、`app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalAccessFragment.kt:62-66`、`app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalAccessFragment.kt:88-90`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:38-45`、`app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalAccess.kt:85-89`
- 症状：用户打开「对外实例服务」、打开总开关，切到 HarnessManager 发起一次调用，再回到这张底部表点「同意待处理的调用方」。`onResume` 只刷新通知提示，「待同意」列表仍是打开底部表时的内容（通常为空）；点击却把 MMKV 里此刻的全部待同意项并入已同意。这段时间里任何声明了 `CONTROL_INSTANCES`（normal 级，任何应用都能声明）并在总开关打开时调过一次 Service 或 Provider 的应用，都会被一起同意。即使列表是新的，也只能整批同意；想去掉其中一项只能「撤销全部调用方」，正当调用方和 MCP 一起被撤掉，而那个应用下一次调用又会回到待同意。
- 原因：按 `docs/architecture/cross-cutting/security.md`，`CONTROL_INSTANCES` 只证明调用方声明过，真正的门禁是按包名加证书逐个同意，`INSTANCE.md:221` 也写「用户点同意后，该调用方才能成功」。`InstanceGateway.authorize` 对每次未获同意的调用自动 `addPending`，名单随时在变；按钮读的是点击时的 `state.pending`，不是用户看到的那几项，界面也没有逐项同意或拒绝。被误同意的应用随后不经确认页就能列出未绑定实例的名称、账号和备注，并能用 `updateInstance` 覆盖、`deleteInstance` 删除任何未绑定实例，包括用户在应用内自建的。后两项是 `security.md` 已写明的残余风险（架构审查 r06-2）；本条的缺陷在于门禁本身放进了用户没有选的调用方。
- 方向：同意和拒绝按界面上显示的具体（包名，证书）逐项执行，并在 `onResume` 或待同意名单变化时重绘列表。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/external/ExternalAccessFragment.kt:46-52` 的同意按钮在 `access.update` 里把点击当时从 MMKV 读出的 `state.pending` 整体并入 `approved` 并清空 `pending`，不看界面上显示的是哪几项；名单只在 `render()`（`:77-90`）里画，而 `render()` 只在 `onViewCreated` 和两个按钮点击后调用，`onResume`（`:62-66`）与总开关监听（`:93-99`）只重画通知提示和 MCP 状态。`InstanceGateway.kt:38-45` 对每次得到 `CONSENT_REQUIRED` 的可识别调用方自动 `addPending`（`ExternalAccess.kt:85-89`，上限 32），`ExternalAccess.kt:48-50` 只在总开关打开时才返回这个码；Service 与 Provider 都把 Binder 调用方交给网关（`InstanceControlService.kt:13-16`、`InstanceProvider.kt:31-32`），`app/src/main/AndroidManifest.xml:20-22` 的 `CONTROL_INSTANCES` 是 `normal`。待同意项在 MMKV 里一直留到下一次同意或撤销，所以会被一起放行的不只是「这段时间」里调过的应用。`app/src/main/res/layout/fragment_external_access.xml:65-84` 只有一段 `callers` 文本和「同意待处理的调用方」「撤销全部调用方」两个按钮，没有逐项操作；撤销（`ExternalAccessFragment.kt:53-58`）同时清空两张表并关掉 MCP。这与 `docs/architecture/cross-cutting/security.md:91`「按包名加签名证书 SHA-256 记录，必须在本应用内被用户同意」和 `docs/systems/snapshot/INSTANCE.md:223`（观察写的 `:221`）不符。2026-11-06 两次审查、2026-10-24 r10、`dev/plans/` 和 `dev/inbox/` 里都没有这一条，本次其他各路也没有。级别维持高。 |

**方案**

- 问题类：同意门禁按点击当时存储里的待同意快照整批放行，不是按用户看到并逐项选中的调用方。
- 不变量：除随 MCP 开关一并同意的 `local.mcp` 外，进入 `approved` 的每个（包名，证书）都对应用户对界面上这一行的一次同意；点击时存储里新增、界面上没有的待同意项不会被同意；拒绝或撤销一项不改动其他调用方和 MCP；底部表回到前台时显示的名单与存储一致。
- 改动：`ExternalAccess` 增加纯函数 `approve(state, caller)`（只在 `caller` 仍在 `pending` 里时移入 `approved`，否则原样返回）、`reject(state, caller)`（只从 `pending` 删去）、`revoke(state, caller)`（只从 `approved` 删去，不处理 `mcpCaller`）。`ExternalAccessFragment` 删掉 `btnApprove` 的整批并入，把 `callers` 文本换成逐行列表：待同意行带「同意」「拒绝」，已同意行（不列 `local.mcp`，它由 MCP 开关管）带「撤销」，每个按钮只对本行绑定的 `CallerId` 调 `access.update`；把画名单的部分抽成 `renderCallers()`，`render()` 和 `onResume` 都调它。`fragment_external_access.xml` 换成列表容器并新增行布局，新文案同步进 `values`、`values-zh-rCN`、`values-en` 的 `strings.xml`。`docs/systems/snapshot/INSTANCE.md`「应用内同意」写明逐项同意、拒绝、撤销，以及回到页面时刷新。
- 不改：`InstanceGateway.authorize` 自动登记待同意和 `MAX_PENDING`；`decide`、`decideOperation`、`isCallerValid` 的门禁；MMKV 里 `approved`、`pending` 的格式；「撤销全部调用方」按钮（仍清空两张表并关 MCP）。不新增「拒绝后屏蔽」名单，被拒绝的应用再调用仍回到待同意，要不要屏蔽另议。r06-2 已登记的「已同意调用方可不经确认改删未绑定实例」不在本条。
- 验证：`ExternalAccessTest` 新增 `approve_moves_only_the_chosen_caller`（`pending` 为 A、B 时同意 A，`approved` 含 A 不含 B，`pending` 只剩 B）、`approve_ignores_caller_no_longer_pending`（A 已不在 `pending` 时状态不变）、`reject_removes_only_that_caller`、`revoke_keeps_other_callers_and_mcp`（撤销 A 后 B 和 `local.mcp` 仍在 `approved`，`mcpEnabled` 不变）。真机：打开总开关后不关底部表，切出去用两个声明了 `CONTROL_INSTANCES` 的测试应用各调一次 `listInstances`，切回后两行都已出现；只同意其中一个，另一个再调仍得到 `CONSENT_REQUIRED`；撤销单项后其余调用方和 MCP 照常可用。

**落地**（agent:external-consent-fixer，2026-11-12）：`ExternalAccess.approve`、`reject`、`revoke` 只改被点的 `CallerId`，`revoke` 不动 `local.mcp`。底部表改为逐行列表，待同意可同意或拒绝，已同意可撤销且不列出 `local.mcp`；`renderCallers()` 在 `render()` 和 `onResume` 都重画。新文案在三份 `strings_r07.xml`。「撤销全部调用方」仍清空两张表并关 MCP。单测已写，未跑；真机未做。

## r07-2 `externalId` 写入时套用实例名称的校验，文档格式 `xai/acct-1` 绑定和创建总是 `FAILED`，去首尾空白也只在写入时做

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceModels.kt:73-74`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceModels.kt:86-92`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:54-55`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:95-107`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:390-391`、`app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceStore.kt:362-369`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:53`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceGateway.kt:78`
- 症状：HarnessManager 按 `INSTANCE.md` 的写法用 `xai/acct-1` 调 `bindInstance`，或在 `createInstance` 里带上它，结果总是 `FAILED`，提示是「外部绑定不能超过 80 个字」，10 个字符的编号也一样。绑定建不起来，它的实例只能保持未绑定，所有已同意的调用方都能看到并改写、删除。另一面，带首尾空白的 `externalId`（例如 `" acct-1"`）能绑上，存进去的是去掉空白的值；之后用同一个原串调 `listInstances` 看不到这个实例，`switchInstance`、`updateInstance`、`deleteInstance` 都返回 `INSTANCE_NOT_FOUND`，只有 `unbindInstance` 能用。
- 原因：`InstanceNames.check` 对 `externalId` 用的是和名称同一个 `normalize`：先 `trim()`，再拒绝含 `/`、`\`、换行的文本，失败一律归为 `ExternalInvalid`，`requireInfo` 把它映射成 `instance_external_invalid`（「外部绑定不能超过 80 个字」）。`bind`（`InstanceStore.kt:105`）和 `create`（`InstanceStore.kt:55`）都走这条校验；列出、切换、更新、删除则拿请求里的原串直接比较（`InstanceGateway.kt:53`、`InstanceGateway.kt:78`，以及 `InstanceStore.kt:365` 经 `InstanceProtocol.ownsInstance`），只有 `unbind`（`InstanceStore.kt:112`）另外 `trim()`。`docs/systems/snapshot/INSTANCE.md:117` 写明 HarnessManager 的 `externalId` 是「提供者/账号 id」。`ExternalAccessTest.kt:200-214` 只用 `xai/acct-1` 测了纯函数 `ownsInstance` / `mayBind`，没有经过 `InstanceNames.check`，所以测试是绿的。r04-3 落地后的锁内 `bind` 沿用了这条校验。
- 方向：给 `externalId` 单独的校验（允许 `/`，只限长度和控制字符），并在协议入口对请求里的 `externalId` 统一做同样的规范化。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/instance/InstanceModels.kt:73-74` 对 `externalIdRaw` 用的是名称同款 `normalize`，`:86-92` 先 `trim()`，再对含 `/`、反斜杠或换行的文本返回 null，`xai/acct-1` 因而得到 `ExternalInvalid`；`InstanceStore.kt:390-391` 把它映射成 `instance_external_invalid`，默认文案是「外部绑定不能超过 80 个字」（`app/src/main/res/values/strings.xml:529`，另两种语言同义）。`bind`（`InstanceStore.kt:95-107`）在 `:105`、`create` 在 `:55` 都走 `requireInfo`；`InstanceGateway.kt:140-141` 把 `VALIDATION` 公开成 `FAILED` 并带出这句文案，`createInstance` 经 `begin` 之后轮询得到 `error`/`FAILED`。比较一侧：`InstanceProtocol.kt:58` 原样取请求里的 `externalId`，`InstanceGateway.kt:53` 的 `visibleInstances`、`:78` 的 `ownsInstance` 和 `InstanceStore.kt:365` 的 `requireOwned`（`update`、`delete` 都经过它）都按原串严格相等，只有 `bind`（`:96`）和 `unbind`（`:112`）做 `trim()`，所以 `" acct-1"` 绑定后存成 `acct-1`，同串列出看不到，切换、更新、删除得 `INSTANCE_NOT_FOUND`，只有解绑能用。MCP 的 `toolToRequest`（`McpInstanceServer.kt:238-251`）和 Provider（`InstanceProvider.kt:23-29`）同样原样透传。应用内表单（`InstanceSheet.kt:252-259`）和 `edit`（`InstanceStore.kt:82`）也把已存的 `externalId` 送进同一校验。`ExternalAccessTest.kt:200-222` 只测纯函数 `ownsInstance`、`mayBind`、`mayUnbind`，`InstanceInfoTest.kt:40-42` 只用不含 `/` 的 `acct-1`。格式依据是 `docs/systems/snapshot/INSTANCE.md:117`。没有已登记的同一问题。级别维持中。 |

**方案**

- 问题类：调用方的外部绑定编号套用了给人看的名称字段的字符规则，写入和比较两侧的规范化也不一致。
- 不变量：文档格式的编号（含 `/`，如 `xai/acct-1`）能经 `bindInstance`、`createInstance` 写入；同一个请求串在列出、切换、更新、删除、绑定、解绑、创建上先按同一规则规范化再比较或写入，存下的值和之后比较用的值相同；被拒时的提示与实际原因一致。AS-11 的归属语义不变。
- 改动：`InstanceModels.kt` 的 `InstanceNames` 增加 `normalizeExternalId`：去首尾空白，空串返回空，超过 80 个字符或含控制字符（`Char.isISOControl`，含换行）返回 null，不再拒绝 `/` 和反斜杠；`check` 对 `externalIdRaw` 改用它，名称、账号、备注仍走原来的 `normalize`。`InstanceProtocol.request` 对 `externalId` 只做同样的去首尾空白（不判合法性：不合法的串比较时本来匹配不到已存值，写入时由 `check` 拒绝），Service、Provider、MCP 三个入口因此拿到同一个值；`InstanceStore.bind`、`unbind` 里的 `trim()` 保留也无妨。`instance_external_invalid` 三种语言的文案改为同时说明长度和字符限制。`docs/systems/snapshot/INSTANCE.md` 的 `externalId` 条写明允许的字符、长度和去空白规则。
- 不改：名称、账号、备注的字符规则；80 个字符的上限；`ownsInstance`、`mayBind`、`mayUnbind`、`visibleInstances` 的严格相等比较；已存的绑定值（此前写入的都已去空白且不含 `/`，不用迁移）；对外错误码仍是 `FAILED`。
- 验证：`InstanceInfoTest` 新增：`InstanceNames.check("生活", "", "", emptyList(), null, "xai/acct-1")` 为 `Ok` 且 `externalId` 是 `xai/acct-1`；`" xai/acct-1 "` 得到同一个值；含换行、`\u0000` 或 81 个字符时为 `ExternalInvalid`；名称含 `/` 仍为 `NameInvalid`；已有实例绑定 `xai/acct-1` 时另一实例用同值为 `ExternalTaken`。`ExternalAccessTest` 新增：`InstanceProtocol.request` 解析 `externalId` 为 `" xai/acct-1 "` 的请求得到 `xai/acct-1`。真机：`adb forward tcp:47331 tcp:47331` 后带令牌经 MCP 调 `bind_instance`（`xai/acct-1`）成功，再用同串和带首尾空白的同串调 `list_instances` 都能看到该实例，`switch_instance` 能弹出确认页。

**落地**（agent:external-consent-fixer，2026-11-12）：`InstanceNames.normalizeExternalId` 去首尾空白，空串视为未绑定，超过 80 或含 ISO 控制字符则无效，允许 `/` 和反斜杠。`check` 的外部编号改走它。`InstanceProtocol.request` 对 `externalId` 只做 `trim`。`instance_external_invalid` 三语同时说明长度和字符限制。未改 `InstanceStore`。单测已写，未跑；真机未做。

## r07-3 MCP 的 `initialize` 只回 `protocolVersion`，缺规范必填的 `capabilities` 和 `serverInfo`，标准 MCP 客户端在握手阶段就失败

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-07）

- 级别：中
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:189`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:207-217`
- 症状：清单补上 `INTERNET`（工作区未提交改动）以后 MCP 能监听，但用 MCP 客户端连接时，`initialize` 的结果只有 `{"protocolVersion":"2024-11-05"}`。按规范校验结果的客户端（例如官方 TypeScript、Python SDK）在握手阶段就报错断开，`tools/list`、`tools/call` 都到不了。即使客户端不校验，也拿不到 `capabilities.tools`；8 个工具的 `inputSchema` 都只有 `{"type":"object"}`，没有声明 `packageName`、`userId`、`groupId`、`instanceId`、`externalId`、`operationId` 等参数，客户端无从知道该传什么。
- 原因：MCP 规范从 2024-11-05 版起，`InitializeResult` 的必填字段是 `protocolVersion`、`capabilities` 和 `serverInfo`。`answer()` 的 `initialize` 分支只放了 `protocolVersion`，`tool()` 只写了名字和空的 object schema。`McpInstanceServerTest` 只断言 `tools/list` 的名单和 `tools/call` 的文本，没有按协议检查握手结果。
- 方向：`initialize` 返回 `capabilities`（至少含 `tools`）和 `serverInfo`，并在各工具的 `inputSchema` 里声明参数。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:189` 的 `initialize` 只回 `{"protocolVersion":"2024-11-05"}`；`:207-217` 的 8 个工具都只有 `name` 和 `{"type":"object"}`。规范依据为 MCP 2024-11-05，本次联网读了 `modelcontextprotocol/modelcontextprotocol` 仓库的 `schema/2024-11-05/schema.ts`：`InitializeResult` 的 `protocolVersion`、`capabilities: ServerCapabilities`、`serverInfo: Implementation` 都不是可选字段，`Implementation` 要求 `name` 和 `version`；`Tool.inputSchema` 只要求 `type: "object"`，`properties`、`required` 可选，所以工具 schema 合法但不说明参数。官方 Python SDK v1.9.0 `mcp/types.py` 的 `InitializeResult` 对这两个字段没有默认值，TypeScript SDK 1.12.0 `src/types.ts` 的 `InitializeResultSchema` 也是必填，客户端用它们校验握手结果，缺字段就失败；TypeScript SDK 的 `SUPPORTED_PROTOCOL_VERSIONS` 含 `2024-11-05`，版本号不是障碍。另外读到两点：本实现是「每个 POST 直接回 `application/json`」（`:107-132`），这是 2025-03-26 起 Streamable HTTP 的形态，2024-11-05 的 HTTP 传输是 HTTP+SSE，旧版 SSE 客户端先发的 GET 没有 `Content-Length`，会被直接关掉（`:110-115`）；不带 `id` 的 `notifications/initialized` 得到 200 加 `unknown method` 错误体（`:203`），Streamable HTTP 要求回 202 无正文。`McpInstanceServerTest.kt:47-100` 只断言工具名单和 `tools/call` 文本。没有已登记的同一问题。级别维持中。 |

**方案**

- 问题类：MCP 握手结果缺规范必填的结构，工具也不声明参数，标准客户端连不上，连上也不知道怎么调。
- 不变量：`initialize` 的结果始终含字符串 `protocolVersion`、对象 `capabilities.tools`、字符串 `serverInfo.name` 与 `serverInfo.version`（MCP 2024-11-05 起的必填结构）；`tools/list` 里每个工具的 `inputSchema.properties` 覆盖 `toolToRequest` 交给网关的字段，并用 `required` 标出该方法的必填项；令牌校验、只听回环、8 个工具名和网关语义不变。
- 改动：`McpInstanceServer.answer` 的 `initialize` 分支补 `capabilities`（`tools` 为空对象）和 `serverInfo`；服务名与版本作为 `McpInstanceServer` 的构造参数，由 `ExternalRuntime.refresh` 传入应用名和 `versionName`。`tool()` 改为按工具给出 `description` 和带 `properties`、`required` 的 `inputSchema`，字段取自 `packageName`、`userId`、`groupId`、`instanceId`、`name`、`account`、`note`、`externalId`、`operationId`，按 `INSTANCE.md` 方法表各取所需。`serveClient` 对不带 `id` 的通知（如 `notifications/initialized`）回 `202 Accepted` 无正文。`docs/systems/snapshot/INSTANCE.md` 的 MCP 小节写明传输是「每个 POST 直接回 JSON」，不支持 2024-11-05 的 HTTP+SSE 客户端。
- 不改：`protocolVersion` 仍回 `2024-11-05`（TypeScript SDK 的支持表含它）；Bearer 令牌与只存哈希；只绑定 `127.0.0.1`；工具名和 `toolToRequest` 到 AIDL 方法的映射；`tools/call` 把网关 JSON 当文本内容返回。不实现服务端推送、SSE 流和 `Mcp-Session-Id`。
- 验证：`McpInstanceServerTest` 新增 `initialize_returns_required_fields`（带令牌发 `initialize`，`result` 含字符串 `protocolVersion`、对象 `capabilities.tools`、字符串 `serverInfo.name` 和 `serverInfo.version`）、`tools_declare_parameters`（`switch_instance` 的 `properties` 含 `packageName`、`userId`、`instanceId`、`externalId`，`required` 含 `packageName`、`instanceId`；`get_operation` 要求 `operationId`）、`notification_gets_202_without_body`（经 `serveClient` 发 `notifications/initialized`，响应以 `HTTP/1.1 202` 开头且没有正文）。真机：`adb forward tcp:47331 tcp:47331` 后用 MCP Inspector 或官方 SDK 的 Streamable HTTP 客户端带 `Authorization: Bearer <令牌>` 连接，握手成功并列出 8 个带参数的工具，`list_instances` 能返回结果。

**落地**（agent:external-consent-fixer，2026-11-12）：`initialize` 补 `capabilities.tools` 空对象和 `serverInfo`；应用名与 `versionName` 由 `ExternalRuntime.refresh` 传入。八个工具补 `description` 和带 `properties`、`required` 的 `inputSchema`。不带 `id` 的通知回 `202` 且无正文。单测已写，未跑；真机未做。

## r07-4 MCP 的 10 秒只是单次读超时，鉴权前慢速发送就能长期占住 4 个工作线程，本机应用不需要令牌就能让 MCP 停摆

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:39-45`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:54-58`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:95`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:109`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:122-123`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:146-148`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:168-169`、`app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:230-232`
- 症状：MCP 打开后，本机任意有 `INTERNET` 权限的应用不带令牌连上 `127.0.0.1:47331`，开 4 条连接，每条每隔不到 10 秒发 1 个字节的请求头，再开 16 条空连接占满排队。此后正常 MCP 客户端的每个新连接都会因 `RejectedExecutionException` 被立刻关掉。一条慢连接最多可读 16 KB 请求头加 1 MB 请求体，每读到一个字节就重新计时，可以拖住几十个小时。
- 原因：`socket.soTimeout` 是每次 `read` 的超时，不是整条连接的期限；`readHeader` 逐字节读，`readExactly` 每次读到至少 1 字节就返回，都会重新计时。令牌在 `answer()` 里才校验，也就是读完整个请求之后。r04-1 的修复把每连接一线程改成 4 个线程加 16 个排队名额的有界池，慢连接因此从「多占线程」变成「占满全部名额」，这是那次修复带出的新问题。`INSTANCE.md:240` 写的是「单个连接的超时（10 秒）」。
- 方向：读请求头和请求体共用一个从接受连接起算的总期限，到期就关闭连接。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/external/McpInstanceServer.kt:39-45` 是 4 个线程加 `ArrayBlockingQueue(16)` 的池，`:54-58` 遇 `RejectedExecutionException` 直接关掉新连接；`soTimeout` 只在 `handle`（`:95`）里设一次，是每次 `read` 的超时。`readHeader`（`:143-163`）逐字节 `input.read()`，最多 16 KB；`readExactly`（`:165-174`）每次读到至少 1 字节就返回，`MAX_BODY_BYTES` 是 1 MB（`:229`）；令牌到 `answer()`（`:176-181`）才比对，排在读完请求之后（`:109-123`）。排队中的连接还没进 `handle`，不受任何超时约束。我在 `/tmp` 用 JDK 21 写了照搬这个池和读头循环的小程序（`soTimeout` 缩成 1 秒，用完已删）：4 条连接每 0.7 秒滴 1 字节、再开 16 条空连接后，第 3.2 秒时池内 4 个在跑、16 个排队，新来的完整请求立刻读到 EOF；慢连接各占了约 5.6 秒，停滴 1 秒后才超时。按 10 秒推算，单条连接光读头就能占约 16384×10 秒，约 45 小时，加上请求体更久。r04-1 的落地记录只计划用空连接验证，没有覆盖滴流。`docs/systems/snapshot/INSTANCE.md:243`（观察写的 `:240`）写的是「单个连接的超时（10 秒）」。没有已登记的同一问题。只影响 MCP 可用性，且要本机有 `INTERNET` 权限的应用，级别维持低。 |

**方案**

- 问题类：MCP 连接只有单次读超时，没有整次请求的期限，鉴权前慢速发送就能长期占住有界工作池。
- 不变量：从接受连接起算，一个连接最多用 10 秒读完请求头和请求体，到期即关闭，不论期间收到多少字节；在队列里等待的时间也算在内；令牌不对的连接读完请求头就结束，不进入读请求体。
- 改动：`McpInstanceServer` 在 `accept` 后记下接受时刻并随任务交给 `handle`；`serveClient` 增加截止时刻和可注入的时钟，`readHeader`、`readExactly` 每次读之前把剩余时间设为 `soTimeout`（经一个包装输入流或回调），剩余不大于 0 就返回失败；取出时已过期的排队连接直接关闭。读完请求头立即用 `tokenHash` 校验 `Authorization`，不通过就写回现有的 `unauthorized` 错误并关闭，不再读请求体。`docs/systems/snapshot/INSTANCE.md` 的 MCP 小节把「单个连接的超时（10 秒）」改成「从接受连接起 10 秒内必须收完请求」，并写明令牌在读请求体之前校验。
- 不改：4 个线程、16 个排队名额、16 KB 请求头和 1 MB 请求体上限；只听回环；写回不加期限（未鉴权连接只收到很短的错误响应）。不做按来源限流：本机应用持续重连仍能挤占名额，属于本机拒绝服务的残余。
- 验证：`McpInstanceServerTest` 新增 `slow_header_hits_total_deadline`（输入流每读 1 字节把注入的时钟推进 9 秒，`serveClient` 返回 false，且读取次数不超过 2）、`unauthorized_header_skips_body`（请求头带错误令牌，请求体部分的读取一被调用就抛异常，断言仍写回 `unauthorized`，且没有读请求体）、`expired_queue_entry_is_closed`（把「取出时是否已过期」抽成纯函数后测它）。现有 `client_read_timeout_does_not_escape` 等用例保持通过。真机：在 `adb shell` 里起 4 个每 5 秒向 `127.0.0.1:47331` 写 1 字节的连接，再开 16 条空连接，确认 10 秒内带令牌的正常请求能拿到响应，应用不崩。

**落地**（agent:external-consent-fixer，2026-11-12）：从 `accept` 记下时刻，每次读之前把剩余时间设为 `soTimeout`，剩余不大于 0 则不再读。排队取出时已过期的连接直接关闭。读完请求头就校验 `Authorization`，失败写回 `unauthorized` 且不读请求体。单测已写，未跑；真机未做。

## r07-5 确认页成为任务根时，第二个切换请求的确认页打不开，点通知也只会把第一页带到前台

状态：成立。

**观察**（作者：agent:r07-reviewer，2026-11-07）

- 级别：低
- 代码：`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:106-112`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:119-120`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:133-143`、`app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:151-152`、`app/src/main/AndroidManifest.xml:78-82`
- 症状：本应用没有现成任务时（只当后台服务用，或已从最近任务里划掉），用户点第一条确认通知，系统新建一个以 `InstanceConfirmActivity`（请求 id1）为根的任务。这一页还开着时（等用户决定，或确认后显示恢复进度，大应用可能要几分钟），调用方再发第二个 `switchInstance`，例如同一个账号分别切浏览器和官方客户端：`ask()` 里直接 `startActivity`，以及用户点第二条通知，都只会把 id1 那一页带到前台，id2 的确认页不出现；第二条通知因 `setAutoCancel(true)` 点一下就消失。`ask()` 仍按「已通知」或「可见且已启动」算作可达，调用方停在 `CONFIRM_REQUIRED`，10 分钟后变成 `CANCELLED`。
- 原因：两次确认用的 Intent 只有 extra `confirmId` 不同，组件相同，都带 `FLAG_ACTIVITY_NEW_TASK`，清单里的确认页也没有 `documentLaunchMode` 之类总是新建实例的配置。系统按 `Intent.filterEquals`（不比较 extras）判断：已有任务的根就是同组件、同过滤条件的这一页，于是只把该任务移到前台，不新建实例。PendingIntent 用 `id.hashCode()` 作 request code，只决定 PendingIntent 本身是否复用，不影响启动时的任务复用。r04-2 修复后的 `promptReachable` 察觉不到这种情况。本应用已有以 `MainActivity` 为根的任务时，确认页会压在它上面，不受影响。
- 方向：让每个确认请求的 Intent 在过滤条件上互不相同（例如带上含 id 的 data，API 29 起也可用 `setIdentifier`），或给确认页配置每次都新建实例的启动方式。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v07-verifier | 成立 | `app/src/main/java/tiiehenry/android/app/snapshot/external/InstanceConfirmations.kt:106-108` 的 Intent 只有组件、extra `confirmId` 和 `FLAG_ACTIVITY_NEW_TASK`，没有 data、action 或 identifier；`:111` 的 request code 只区分 PendingIntent；`:120` 设了 `setAutoCancel(true)`；`:133-143` 在已发通知或本应用可见时直接 `startActivity`，`:151-152` 据此算作可达。`app/src/main/AndroidManifest.xml:78-82` 的确认页没有 `launchMode`、`documentLaunchMode` 或 `taskAffinity`，`InstanceConfirmActivity.kt` 也没有 `onNewIntent`。对照 AOSP 源码（联网读取 android14-release 与 pie-release）：`RootWindowContainer` 的 `FindTaskResult.test` 先按任务根组件 `realActivity` 找到以确认页为根的任务（非文档 Intent 不比 data）；`ActivityStarter.complyActivityFlags`（Android 9 为 `setTaskFromIntentActivity`）在启动组件等于任务根且不是 singleTop 时，只有 `Task.isSameIntentFilter` 为 false 才把新实例压上去，该方法用 `Intent.filterEquals`，不比 extras，否则只把任务带到前台。所以 id1 的确认页还在时，id2 的直接启动和点通知都只会带回 id1；方向里「过滤条件互不相同」可行，`setIdentifier` 要 API 29，minSdk 28 需用 data。已有 `MainActivity` 根任务时走亲和性匹配和 `!resetTask` 分支，会压一个新页，观察对这一情形的判断也对。未在真机复现。r04-2 的落地只改了可达判定；没有已登记的同一问题。级别维持低。 |

**方案**

- 问题类：不同确认请求的启动 Intent 过滤条件相同，系统把后来的请求当成「把已有确认页的任务带到前台」。
- 不变量：每个待确认请求都能打开显示它自己的确认页：无论本应用当前有没有以确认页为根的任务，`ask()` 的直接启动和点该请求的通知都显示这个 id 的页面；同一 id 再次打开不另起第二页。
- 改动：`InstanceConfirmations.ask` 构造 Intent 时加上按 id 唯一的 data（自定义 scheme 加 id 的 `Uri`），通知的 `PendingIntent` 和直接启动用同一个 Intent；「由 id 生成 data」抽成纯函数。`InstanceConfirmActivity` 仍从 extra `confirmId` 读 id。清单不加 intent-filter，`exported` 保持 false。`docs/systems/snapshot/INSTANCE.md` 操作流程补一句：多个切换请求并存时各有一页，后来的压在前一页上面。
- 不改：`FLAG_ACTIVITY_NEW_TASK`、`promptReachable` 的判定、通知渠道、`setAutoCancel`、通知 id 和 request code 取 `id.hashCode()`；不改 `launchMode`，也不用 `documentLaunchMode`（那会让每个确认页在最近任务里各占一项）。
- 验证：`ExternalAccessTest` 对生成 data 的纯函数断言两个 id 结果不同、同一 id 结果不变；项目单测没有 Robolectric，`Intent.filterEquals` 和任务复用在 JVM 里测不了。真机：从最近任务划掉本应用，外部发起切换 A，点通知打开确认页 A 不操作；再发起切换 B，确认页 B 直接出现（本应用可见时）或点通知 B 后出现，处理完 B 回到 A；A 确认后在恢复进度期间发起 C，C 的确认页同样能打开；本应用可见时发起切换 D 后再点通知 D，只有一页 D。

**落地**（agent:external-consent-fixer，2026-11-12）：`confirmData(id)` 按 id 生成 data 字符串，通知和直接启动共用带这个 data 的同一个 Intent。确认页仍从 extra `confirmId` 读 id。清单未加 intent-filter，`exported` 仍为 false。纯函数单测已写，未跑；任务复用未在 JVM 里测，真机未做。
