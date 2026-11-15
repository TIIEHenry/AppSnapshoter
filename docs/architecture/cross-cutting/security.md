---
title: "安全策略"
type: architecture
status: active
updated: 2026-11-07
summary: "Root 通道与权限管理、IPC 安全、对外控制面、数据安全和威胁模型"
---

# 安全策略

## 威胁模型

| 威胁 | 风险等级 | 缓解措施 |
|------|---------|----------|
| Root 权限滥用 | 高 | AIDL 只暴露已声明的方法，Root 进程内的系统命令一律是显式 argv，不经 `sh`。`callTarCli` 交给内嵌 GNU tar 的 argv 先过 `TarArgvValidator` 白名单，`-I` / `--use-compress-program`、`--to-command`、`--checkpoint-action` 等能执行外部程序的选项一律拒绝；它的 stdout、stderr、stdin 路径必须落在本应用缓存目录内。解包只收 `tar -xpf - -C <目录>`，目录要在额外项目允许域对所有包和用户取并集的范围内，root 进程在解压入口再按解析符号链接后的真实路径判断一次；解压后替换目标的改名经 `moveExtracted`，源和目标同样限定在这个并集内。打包时 tar 要读的每个成员限定在同一个并集或已安装 APK 之内，原路径和 tar 实际打开的路径都要通过。主服务的每次调用都在 `onTransact` 校验调用方 uid 是本应用 uid。其余按路径工作的文件方法（含 libsu-nio 的通用 `move`）仍接受任意路径 |
| IPC 数据泄露 | 中 | Root 服务运行在独立进程，`ParcelFileDescriptor` 传递文件数据 |
| 快照内容与共享存储上的配置是不可信输入 | 高 | 攻击者是没有 root 的本地应用（持有全部文件访问权，能改写共享存储上的快照和配置）和 Syncthing 同步对端；快照里的 md5 写在同一份 meta 里，挡不住篡改。快照内容进入 root 命令时一律是显式 argv，不经 shell 解析（[r02-2](../../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)）。额外项目的路径在制作、恢复预检和配置编辑三处用同一个 `ExtraItemTargets` 判断，只能落在分组用户的共享存储（排除根、`Android` 四个容器目录和其他包的 `Android/data`、`Android/obb`）或本应用的 `user`、`user_de` 目录内，越界即失败，见 [额外项目的路径允许域](../../decisions/extra-item-restore-target.md)。恢复前校验清单包名与存档目录一致。残余：快照的数据项内容本身仍会原样写进目标应用的数据目录 |
| 中途 Root 权限被撤销 | 中 | 服务连接断开，操作中止，下次使用需重新授权 |
| 恶意应用伪造请求 | 中 | 两个 Root 服务的 binder 只交给本应用，主服务另外拒绝本应用 uid 以外的调用方。但本应用导出 `InstanceControlService`、`InstanceProvider`，并在本机回环上开 MCP 端口，门禁是 app 进程里的运行时同意，见 [对外控制面](#对外控制面) |

## Root 权限管理

### 授权流程

1. `SnapshotApp.onCreate()` 先调用 `AppShell.initMainShell`，把 libsu 默认 shell 设成 `su` 加 `FLAG_MOUNT_MASTER`，初始化时 `nsenter --mount=/proc/1/ns/mnt sh` 进入全局挂载命名空间；随后创建 `ProvidersImpl`，再由 `RootSession` 在后台线程检查 `Shell.getShell().isRoot`，为真才把 `bindRootService()` 投递到主线程
2. 首次启动通过 libsu 请求 Root 权限
3. 拒绝后所有 Root 功能不可用，UI 提示用户授权；检查弹窗里重试经 `rootSession.check()` 重新判断，授权后不重启进程即可绑定
4. 支持 Magisk、KernelSU、APatch 三种 Root 方案

### Root 方案差异

| 方案 | 权限管理 | 特点 |
|------|---------|------|
| Magisk | Magisk Manager 授权弹窗 | 最广泛，systemless 模式 |
| KernelSU | KernelSU Manager 授权 | 内核级，更深层控制 |
| APatch | APatch Manager 授权 | 内核补丁方案 |

三种方案对 AppSnapshoter 透明 — libsu 统一处理 Shell 获取。

### Shell 生命周期

- app 进程里有一条常驻的 libsu 主 shell（`AppShell.initMainShell` 配置，超时 30 秒）。界面代码只用它判断 `isRoot`；libsu 也经它启动两个 Root 服务进程。业务 Root 操作不走这条 shell，只经 `Providers` 进入两个 Root 服务
- `RootService.bind()`/`unbind()` 控制两个 Root 服务的生命周期
- Root 进程内的命令经 `RootCommand` 带超时运行：`forceStopPackage`、`suspendPackage` 30 秒，`clearAppData` 60 秒，安装 1800 秒，见 [Root 服务架构](../root-service.md)。压缩侧 `callTarCli` 启动的 tar 没有超时，但 app 能经 `stopTar` 按 stdout 路径结束它（只接受本应用 uid 的调用），见 [压缩管线](../compression-pipeline.md)
- Root 服务死亡后的绑定与重绑以 [Root 服务架构 · 连接生命周期](../root-service.md#连接生命周期) 为准：两个服务都在下一次调用时重绑

### 中途撤销 Root

- Root 权限被用户或管理器撤销后，Root 服务的连接被丢弃，`Providers.isRootServiceConnected()` 变为 false；之后的调用尝试重绑，连不上时等待 15 秒后抛 `IllegalStateException`
- 后续 Root 操作通过 `safeCall`/`safeRun` 捕获异常，UI 显示错误
- 已打开的存档文件句柄不受影响（`ParcelFileDescriptor` 已传递到 App 进程）

## IPC 安全

### 进程隔离

```
App 进程 (UID: app)          Root 进程 (UID: root)
──────────────              ──────────────
ProvidersImpl ←── AIDL ──→ SnapshotRootService.Impl
```

- 两个 Root 服务运行在独立 root 进程。界面代码的 Root 操作只经 `Providers` 进入它们；恢复后的属主与 SELinux 还原也是 `IFileSystem` 方法，在 Root 进程执行。app 进程另有 libsu 主 shell，只用于 root 检测和启动 Root 服务（见上文「Shell 生命周期」）
- 这条边界目前没有机械检查：`app` 依赖 `provider`，`provider` 的内部类型对 `app` 可见。`internal` 化与 `BoundaryImportTest` 是加固第二期第 4 批的任务
- Root 进程崩溃不影响 UI 进程
- AIDL 只暴露已声明的方法。`callTarCli` 只接受白名单 argv，规则见 [Root 服务架构 · 安全隔离](../root-service.md#安全隔离)

### ParcelFileDescriptor 安全

- 压缩和解压的字节流用 `ParcelFileDescriptor` 传递
- 一部分 AIDL 仍接收路径并在 Root 侧打开，例如 `openFile`、`readText`、`extractTar`。`callTarCli` 的三个路径限定在本应用缓存目录内；`extractTar`、`extractTarFromFd` 的目标目录由 `RootExtractTargets` 按原路径和解析后的真实路径各判断一次，`moveExtracted` 的源和目标、`deleteExtractScratch` 的路径（另要求名字严格是 `.{包名}.extract-{uuid}`）、`callTarCli` 打包形状的每个成员也各判断一次（AS-06.7、AS-06.8、AS-38.3）
- `extractTarFromFd` 和 `writeText` 的内容使用调用方已经打开的描述符

### Handler 领域隔离

Root 服务内 4 个 Handler 各自封装一个领域。应用管理会通过 `NativeFileSystem.calculateTreeSize` 统计目录大小。文件系统 Handler 不碰运行时权限和 AppOps，但负责恢复后的属主与 SELinux 上下文还原。SSAID Handler 改写的 `settings_ssaid.xml` 里有派生 SSAID 用的 `userkey`：写回经临时文件原子替换，替换前临时文件已带上原文件的属主、权限位和 SELinux 标签（原文件缺失或为 root 属主时用 system:system 0600），不会让它对更多进程可读，也不妨碍 system_server 原地改写（AS-03.7）。

## 对外控制面

除了自己的界面，本应用还有三个可被其他进程调用的入口。它们最终都驱动 `InstanceStore` 做备份、恢复和删除，也就是经 Root 服务改动其他应用的数据。门禁和协议以 [固定实例](../../systems/snapshot/INSTANCE.md) 为准，这里只列安全评估要知道的部分。

| 入口 | 暴露方式 |
|---|---|
| `InstanceControlService` | 导出的 Service，要求 `CONTROL_INSTANCES` |
| `InstanceProvider` | 导出的只读 Provider，要求 `CONTROL_INSTANCES` |
| `McpInstanceServer` | 只绑定 `127.0.0.1` 的 MCP JSON-RPC 端口，本机任何进程都能连接 |

`CONTROL_INSTANCES` 的 `protectionLevel` 是 `normal`，任何应用声明即可获得，只证明调用方声明过它，不是门禁。真正的门禁在 app 进程运行时：

1. 对外服务总开关，默认关闭；关闭时三个入口一律拒绝。
2. 调用方按包名加签名证书 SHA-256 记录，必须在本应用内被用户同意。
3. `switchInstance` 不直接覆盖数据，先弹本应用的确认页，用户点确认后才恢复。
4. MCP 另有子开关（默认关闭）和访问令牌，本地只存令牌的 SHA-256。

残余风险：

- 门禁全在 app 进程，背后按路径工作的 Root 文件方法（`openFile`、`copyRecursively`、`deleteRecursively`、`writeText`、`setUid` 等）仍接受任意路径；`callTarCli` 已收窄为白名单 argv 加缓存目录内的 I/O 路径，打包的源限定在允许域并集加已安装 APK 之内，解压目标和解压后的改名限定在额外项目允许域的并集内。打包的源校验与 tar 真正打开之间、改名校验与 `rename` 之间都有竞态窗口，能在共享存储上换符号链接的应用可以利用；打包一侧被利用时，tar 读到的域外文件会进入共享存储上的快照。Root 侧不知道正在恢复哪个包，所以这一层挡得住 `/data/system`、`/data/adb` 这类位置，挡不住写进别的包的私有目录；按包的判断在 app 侧。收窄见 [r02-3](../../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md) 与加固第二期第 3 批。
- 已同意的调用方可以不经确认页更新或删除任何未绑定的实例，包括用户在应用内自建的。是否也要确认属于产品取舍，尚未决定，见 [r06-2](../../../dev/reviews/2026-11-06-architecture/r06-docs-drift.md)。
- `app` 为 MCP 声明了 `android.permission.INTERNET`（没有它连回环 socket 都建不出来）。这个权限也允许对外联网，应用自身代码除 MCP 监听外没有网络调用；新增网络代码要回到这里评估。MCP 能否真正监听尚未在真机确认，设置页会显示监听失败及原因。

## 数据安全

### 快照存储

- 快照文件存储在 `/storage/emulated/0/Android/snapshot/`
- **不加密存储** — 设备 Root 后加密无实际意义，且影响 Syncthing 同步
- 每个分组目录里的 `.nomedia` 文件防止图库扫描快照目录

### 配置存储

- MMKV 只存本机状态，位于应用私有目录 (`{filesDir}/mmkv/`)，其他应用无法访问（标准 Android 沙箱），不进入系统备份与设备迁移（AS-68）
- 分组的快照项、排除和动作配置，以及应用配置，是快照目录里的 JSON 文件，和快照一样在共享存储上，任何有存储权限的应用都能改。清单见 [存储策略](storage.md)
- Root 进程不读配置。app 读出配置后，把路径和参数作为调用参数交给 Root 服务
- 这些 JSON 和快照一样按不可信输入处理：额外项目路径越出允许域时，制作在压缩前失败，配置页不能保存，见上文威胁模型

### 应用签名

- 未实现签名验证或防篡改检测
- 项目开源（GPLv3），完整性可通过源码审计保证

## 权限模型

| 权限 | 用途 | 获取方式 |
|------|------|---------|
| Root (su) | 读取/写入其他应用数据目录 | libsu 请求 |
| 存储权限 | 访问快照文件输出目录 | Android 运行时权限 |
