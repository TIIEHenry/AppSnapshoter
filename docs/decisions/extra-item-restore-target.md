# 额外项目的路径只能落在本应用与当前用户共享存储的允许域内

状态：当前有效。范围：额外项目的恢复目标、制作时读取的源路径、配置编辑的校验。决策人：agent:fable，2026-11-06。

对应需求：AS-06。

来源：[r02-2](../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)、[待处理项](../../archive/dev/inbox/security/extra-item-restore-target.md)。

## 背景

额外项目是用户在单个应用的配置页里添加的任意路径（`ExtraItemsManager.kt:81` 把文件选择器的根设为公共下载目录，`ExtraItemEditBottomSheet.kt:150-160` 也允许直接输入任意绝对路径），用途是把 `data` / `user_de` / `obb` / `media` 之外的目录或单个文件一并打进快照，典型取值是 `/storage/emulated/0/Download/<目录>`、`/sdcard/<旧应用自建目录>` 这类共享存储路径。配置存在 `{全局根}/app_configs/<包名>/extra.json`（`AppConfig.kt:53-57`），全局根是 `/storage/emulated/0/Android/snapshot`（`SnapshotApp.kt:40-41`），README 要求用户把整个全局根交给 Syncthing 同步。

制作时 `ArchiveMaker.kt:147-175` 把启用的额外项目按路径压缩，并把 `"<名称>.json" -> 路径` 写进 `meta-info.json`。恢复时 `ArchivedApp.kt:125-139` 原样读出这张映射，`RestorePreflight.kt:67-72` 只检查它是绝对路径且有父目录，`DataRestorer.kt:119-208` 随后以 root 建父目录、把归档解压并整体替换到该路径、再按原上下文递归 `chcon`。r02-2 落地后这条路径不再经 shell 解析，但路径本身仍可指向 `/data/system`、`/data/adb`、其他应用的私有目录等任意位置。

威胁模型里的攻击者是没有 root 的本地应用（持有全部文件访问权，能改写共享存储上的快照和配置）和 Syncthing 对端。两者都能改写 meta 里的目标路径和对应的压缩包，md5 写在同一份 meta 里，预检拦不住。用户在界面上恢复时看不到和正常恢复有任何区别。同一条链反向也成立：对端改写同步过来的 `extra.json`，本机下一次制作快照时就会以 root 读取任意路径并把内容打进会同步回去的快照。

## 决定

额外项目的路径必须落在一个由本机决定、与快照内容无关的允许域内。制作、恢复预检和配置编辑三处用同一个纯函数判断，越界一律拒绝，不做提示后放行。

允许域（先 `normalize`，再按固定别名表归一；`u` 是分组用户，`pkg` 是被恢复应用的包名）：

- 当前用户的共享存储：`/storage/emulated/{u}/…`。别名 `/sdcard/…`、`/storage/self/primary/…`（仅 u=0）、`/data/media/{u}/…` 归一到它。其中排除：根本身；`Android`、`Android/data`、`Android/obb`、`Android/media` 四个容器目录本身；`Android/data/<x>` 与 `Android/obb/<x>` 当 `x != pkg`（Android 11 起无 root 应用写不到别的包的这两处，root 替它写就是提权）。
- 本应用的私有目录：`/data/user/{u}/{pkg}/…`、`/data/user_de/{u}/{pkg}/…`。别名 `/data/data/{pkg}/…`（仅 u=0）归一到前者。不允许等于目录本身，这两处整目录由数据项负责。
- 任何路径都不得等于或是当前存档目录、当前包目录的祖先（恢复不能覆盖自己的来源）。
- 别名表之外的任何前缀（`/data/system`、`/data/adb`、`/data/misc`、`/system`、`/vendor`、其他用户或其他包的目录等）一律拒绝。

三处接入：

1. 恢复预检：`RestorePreflight.prepare` 对每个被选中的额外项目调用该函数，越界抛 `ArchiveValidationException(目标路径)`，整次恢复按 AS-01 在改写任何目标之前失败，错误文案写出项目名和目标路径。不做「跳过并告警」：被篡改的快照应当响亮地失败，不是静默少恢复一项。
2. 制作：`ArchiveMaker.prepareExtraItemCompression` 对启用的额外项目做同一判断，越界的项目使这个应用的快照在压缩前失败，文案写出项目名和路径。和现有的重名门禁同一位置、同一行为。
3. 配置编辑：`ExtraItemEditBottomSheet.confirmEdit` 对路径做同一判断，越界时 `tilPath.error` 显示原因，不保存。

恢复进度的额外项目行同时显示目标路径（`ArchiveRestorer.kt:505` 的 `"$itemName (额外)"` 后接路径），让单次恢复的用户看得到写去了哪里。

要守住的不变量：root 替额外项目写入或读取的路径，没有 root 的本地应用在同一台设备上也能写到或读到，或者就是本应用自己的私有目录。快照内容决定写进去什么，不决定写到哪里之外的地方。

## 拒绝的方案

- 不限制，只在恢复前披露目标路径。批量恢复、时间线批量和外部切换实例没有逐项披露的位置；即便有，用户也分不出 `/data/system/users/0` 和一个合法路径的差别。披露不改变「任意 root 写入点」这个事实。
- 恢复时以本机当前配置为准，meta 的路径必须与本机配置匹配。配置和快照放在同一个共享存储根下、一起同步，攻击者改一处就能改两处，所以没有安全增益；语义上也不对，快照记录的是内容来自哪里，用户后来改了配置路径不等于想把旧内容恢复到新位置。
- 恢复前弹确认框。只能覆盖单次恢复入口，增加一次每个用户都会点掉的确认，和上一条一样不能帮用户判断路径是否危险。
- 在 MMKV 里维护「本机确认过的路径表」，只信表里的路径。安全上成立，但引入一份和可见 JSON 配置分叉的隐藏状态，新设备同步配置后每个应用都要重新确认一遍，与「配置简单，存储透明」相悖；固定允许域已经能守住不变量。
- 整体禁用额外项目恢复或删掉功能。共享存储里的旧应用自建目录是这项功能的正当用途，不该为越界用例牺牲。
- 现在就在 root 侧实施。长期上同一规则应当下沉到 root 进程的解压目标校验（r02-3 的领域化收窄），让 app 进程的任何缺陷都无法让 root 写到域外；但 root 侧现在的解压入口是通用原语，不知道「分组用户」和「被恢复的包」，先在 app 侧预检落地，root 侧随新计划的 Root 表面收窄一起做。

## 影响

- 旧快照：目标在允许域内的不受影响。目标越界的旧快照（例如用户曾配置 `/data/misc/<x>`），普通恢复失败并写明原因；高级恢复里取消勾选该项仍可恢复其余内容。
- 现有配置：越界路径在下一次制作时让该应用的快照失败并提示；用户在配置页打开该项会看到同一条错误，只能改路径或删除。
- 文案：三种语言各增加「额外项目 %1$s 的路径 %2$s 不在允许范围」一条，复用在预检、制作和编辑三处。
- 安全文档：`docs/architecture/cross-cutting/security.md` 的威胁模型把「快照文件被篡改」改为「快照内容和共享存储上的配置是不可信输入」，攻击者写明是无 root 的本地应用和同步对端，缓解措施引用本篇和 r02-2。已改（2026-11-07）。
- 不涉及 AIDL 或 `api` 接口变化。

## 实施与验收

- 新增 `ExtraItemTargets`（落地时放在 `provider`，见下方实施记录）：纯函数 `check(path, userId, packageName, archiveDir)`，别名表写成一个常量。
- 接入 `RestorePreflight.prepare`（带 `archiveDir` 与 `packageDir`，预检已有这两个参数）、`ArchiveMaker.prepareExtraItemCompression`、`ExtraItemEditBottomSheet.confirmEdit`；`ArchiveRestorer.restoreItems` 的进度行加目标路径。
- `ExtraItemTargetsTest`：允许用例含 `/storage/emulated/0/Download/x`、`/sdcard/tencent/MicroMsg`、`/data/user/0/{pkg}/files/a`、`/data/data/{pkg}/shared_prefs`、`/storage/emulated/0/Android/data/{pkg}/files`、`/storage/emulated/0/Android/media/other/x`；拒绝用例含 `/data/system/users/0`、`/data/adb/modules`、`/storage/emulated/0`、`/storage/emulated/0/Android`、`/storage/emulated/0/Android/data/other`、`/storage/emulated/0/Android/obb/other`、u=0 时的 `/storage/emulated/1/Download`、`/data/user/0/other`、`/sdcard/../data/system`、当前存档目录的祖先。
- `RestorePreflightTest` 增加「额外项目目标越界时抛 `ArchiveValidationException`，`verifyFile` 未被调用」；`ExtraItemSnapshotGateTest` 增加「越界路径在压缩前失败」。
- 真机：把一份快照 meta 里的额外项目目标改成 `/data/local/tmp/as06`，恢复失败且该路径不出现；配置页输入 `/data/system` 不能保存。

实施记录（agent:extra-target-fixer，2026-11-07）：

- 判断函数放在 `provider/.../filesystem/ExtraItemTargets.kt`，不在 `app`，因为 Root 进程的解压入口也要用它；`app` 依赖 `provider`。`check(path, userId, packageName, archiveDir)` 返回 `null` 或拒绝原因。和上文的差别：路径里有 `.` 或 `..` 分量直接拒绝，不先 `normalize`，因为内核先跟随符号链接再处理 `..`，按字面折叠可能放行另一个文件；共享存储在 `/data/media` 上大小写不敏感，`Android` 容器、包名和存档目录祖先都按大小写不敏感比较。`/sdcard` 按分组用户归一，`/storage/self/primary` 与 `/data/data` 只在 u=0 时有效。
- 三处接入：`RestorePreflight.prepare` 新增 `targetUserId`（`ArchiveRestorer` 传目标应用的用户，其余调用默认用 meta 的用户），对选中的额外项目判断，越界抛带 `extraItemName` 的 `ArchiveValidationException`，在 md5 校验之前；`prepareExtraItemCompression` 新增 `requireAllowedPath`，`ArchiveMaker` 把越界转成带文案的 `ArchiveFailedException`；`ExtraItemEditBottomSheet` 在打开已有项、从选择器选回路径和 `confirmEdit` 三个时刻判断，`confirmEdit` 越界不保存。恢复进度的额外项目行显示 `名称（额外）→ 路径`。
- Root 侧（上文「拒绝的方案」最后一条的后续）：Root 不知道分组用户和被恢复的包，所以用 `checkExtractionTarget` 取并集：任一用户的共享存储（不含根与四个容器本身）或 `/data/user/{u}/<x>/…`、`/data/user_de/{u}/<x>/…`；数据项解压用的同级临时目录 `/data/user/{u}/.{pkg}.extract-…` 也落在这里。`TarArgvValidator` 要求解包形状必须带 `-C` 且目录在并集内；`FileSystemHandler` 的 `extractTar`、`extractTarFromFd` 与 `callTarCli` 的解包形状再经 `RootExtractTargets`，原路径和 `canonicalPath` 都要通过，建目录前后各判断一次。这一层挡得住 `/data/system`、`/data/adb`、`/data/local/tmp`，挡不住写进别的包的私有目录；解压后的 `move` 也不在校验之内（已由下一条实施记录补上）。
- 测试：`ExtraItemTargetsTest`、`RootExtractTargetsTest`、`TarArgvValidatorTest`（解包形状）、`RestorePreflightTest`、`ExtraItemSnapshotGateTest`、`FilePickerPathsTest`。真机三项未做。

实施记录（agent:tar-fixer，2026-11-07）：上一条记录留下的两个缺口补上，规则仍是同一个并集。

- 解压后的改名：`IFileSystem.moveExtracted` 转到 Root 侧 `FileSystemHandler.moveExtracted`，源和目标都经 `RootExtractTargets.requireEntry`，原路径和「父目录解析符号链接、末端保持原样」的路径都要过 `checkExtractionTarget`，因为 `rename` 不跟随末端符号链接；建目标父目录之后再判断一次。两个解压器的 `publishExtractedDirectory` 与额外项目单文件恢复的 `replaceRestoredFile` 改用它（AS-06.8）。其他调用方的 `IFileSystem.move`（提交快照、清单改名、实例槽位）不变。
- 打包入口：`callTarCli` 的打包形状按 `TarArgvValidator.createMembers` 得到每个成员的绝对路径，经 `RootArchiveSources` 判断，范围是这个并集加已安装 APK（AS-06.7）。现网打包源只有 `ArchiveMaker` 的三类：数据项目录（`/data/user`、`/data/user_de`、`/data/media/{u}/Android/data|obb|media` 下的包目录）、额外项目（已过按包的 `check`，是并集的子集）、已安装 APK（`/data/app/…/*.apk`，系统应用在 `/system`、`/product` 等分区下）；快照存放根不是任何打包或改名的源。
- 测试：`RootArchiveSourcesTest`、`RootExtractTargetsTest`（改名部分）。真机未做：系统应用、二级用户、外置存储上的应用各存档和恢复一次，确认不误拒。

## 现行入口

- [AS-06](../requirements/snapshot-safety.md)
- [快照破坏性操作的安全顺序](snapshot-operation-safety.md)
- [快照系统](../systems/snapshot/INDEX.md)
- [安全策略](../architecture/cross-cutting/security.md)
