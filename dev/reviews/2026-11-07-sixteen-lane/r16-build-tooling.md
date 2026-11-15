# r16 构建、发布与文档工具

审查了本路前缀下 32 个文件：根目录的 `build.gradle.kts`、`settings.gradle.kts`、`gradle.properties`，`gradle/libs.versions.toml` 与 wrapper 配置，9 个模块的 `build.gradle.kts`，`app/proguard-rules.pro` 与 7 个 `consumer-rules.pro`，`.github/` 下的两个工作流和发布 prompt，`scripts/extract-changelog.sh`，以及 `scripts/wiki/` 下的 `wiki.py`、两个钩子和 `README.md`；`gradlew`、`gradlew.bat` 只核对了是标准脚本。为核实产物，把 GitHub 上 v1.2.0、v1.2.1、v1.3.0 的 arm64 发布 APK 下载到 `/tmp`，比对了签名证书和 ELF 段对齐，又在 `/tmp` 里用本地克隆、临时 worktree 和临时 wiki 试了钩子与解析行为，仓库本身没有改动。R8 规则这次不报：`app/build.gradle.kts:26` 关着 app 的混淆；`io-nativefs`、`io-tar` 的库自身开了混淆，但 `build/outputs/mapping/release/` 显示 `NativeFileSystem`、`TarJNI` 连同全部 native 方法都保留原名；发布 APK 的 dex 里也没有残留的 `*Hidden` 引用，说明 Refine 改写生效。`hiddenapi/consumer-rules.pro:5-11` 写的包名并不存在，这和 `app/proguard-rules.pro:32` 是同一类问题，混淆关着，所以没有实际影响。跳过的已登记问题：2026-11-06 架构审查的 r01-5（含 `app/proguard-rules.pro:32`）、r01-7、r03-6（已落地），以及 r06-5 核对里关于 `wiki.py` 使用 `fnmatchcase` 的说明。本路共发现 5 条。

## r16-1 发布 APK 用 CI 每次新生成的调试密钥签名，各版本证书不同，GitHub 发布版之间无法覆盖升级

状态：成立。

**观察**（作者：agent:r16-reviewer，2026-11-07）

- 级别：中
- 代码：`app/build.gradle.kts:31`、`.github/workflows/release.yml:26-27`、`.github/workflows/release.yml:47-52`
- 症状：用户装着 v1.2.1，再装 GitHub 上的 v1.3.0，系统会因签名不一致拒绝覆盖安装（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`），只能先卸载。卸载会清掉 `{filesDir}/mmkv/` 里的本机状态：分组登记表 `groups`、存档 Tab 顶层顺序、分组和分组集的自定义 `rootPath`、对外服务开关与同意名单、MCP 令牌哈希，Root 授权也要重新给。快照文件在共享存储上，不受影响。每次发版用的随机密钥随 runner 一起销毁，已发布的版本以后也无法再用同一证书更新。
- 原因：release 构建类型直接用 `signingConfigs.getByName("debug")`。发布工作流只跑 `./gradlew assembleRelease`，不提供任何 keystore，于是 AGP 在每台全新的 runner 上自动生成一个随机的 `~/.android/debug.keystore`，而 `setup-gradle` 不缓存 `~/.android`。实测三个发布资产 `app-arm64-v8a-release.apk` 的证书都是 `CN=Android Debug`，但 SHA-256 各不相同：v1.2.0 为 `f6856b74…`，v1.2.1 为 `0abaacb4…`，v1.3.0 为 `7fcb3481…`。从 v1.0 到 v1.3.0，每个 tag 的 `app/build.gradle.kts` 都是这套配置。发布指南和发布 prompt 都没有提签名，README 和 CHANGELOG 也没有写「升级前需卸载」。
- 方向：建一把固定的发布密钥，经仓库 Secrets 在工作流里还原 keystore，并接到 release 签名配置上；缺少密钥时让发布任务失败，不要退回调试签名。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v16-verifier | 成立 | `app/build.gradle.kts:31` 的 release 仍用 `signingConfigs.getByName("debug")`（核对期间落地的 `ec486b5` 只在依赖区加了一行），`git show` 六个 tag（`v1.0` 到 `v1.3.0`）的同一行都相同；`.github/workflows/release.yml:23-27` 只有 `setup-gradle` 和 `./gradlew assembleRelease`，六个 tag 的工作流都没有 keystore、Secrets 或签名步骤，`:47-52` 原样上传 `app/build/outputs/apk/release/*.apk`。我把 GitHub 上 v1.1.1、v1.2.0、v1.2.1、v1.3.0 的 `app-arm64-v8a-release.apk` 下载到 `/tmp`，用 build-tools 36.1.0 的 `apksigner verify --print-certs` 只看证书：四个都只有 v2 签名，DN 都是 `C=US, O=Android, CN=Android Debug`，证书 SHA-256 分别以 `68325d0d`、`f6856b74`、`0abaacb4`、`7fcb3481` 开头，后三个与作者一致，v1.1.1 又是另一把，可见每次发布用的都是 runner 上新生成的调试密钥。`README.md`、`README_EN.md`、`CHANGELOG.md`、`docs/guides/getting-started/release.md`、`.github/prompts/release.md` 都没有提签名或「升级前先卸载」，`dev/`、`docs/decisions/` 里也没有把调试签名定为有意选择的记录。本机状态在 `app/…/SnapshotApp.kt:43` 的 `MMKV.initialize(this)` 默认目录（应用私有的 `files/mmkv`）里，卸载即清空；快照在共享存储上，不受影响。 |

**方案**

- 问题类：发布产物的签名身份由 CI runner 临时生成，不受仓库控制，各版本之间不稳定。
- 不变量：每个 GitHub Release 中两个 ABI 的 APK 都用同一把发布密钥签名，证书 SHA-256 等于发布文档里登记的指纹；发布工作流在缺少密钥或证书不符时失败，任何情况下都不产出、不上传调试签名的 APK。
- 改动：`app/build.gradle.kts` 新增 `release` 签名配置，keystore 路径、两个口令和别名从环境变量（或 Gradle 属性）读取，不入库；`release` 构建类型改用它，不再引用 `debug`；本地没配这些值时 release 构建不签名，不回退到调试密钥。`.github/workflows/release.yml` 在构建前加一步：四个 Secrets 缺任一个就 `exit 1`，把 base64 的 keystore 解码到 `$RUNNER_TEMP`；构建后用 build-tools 的 `apksigner verify --print-certs` 逐个核对 APK 的证书 SHA-256 等于登记值，通过后才交给 `softprops/action-gh-release`。`docs/guides/getting-started/release.md` 加「签名」一节（Secrets 名称、证书指纹、密钥的保管与备份、本地签发布包的方法），`.github/prompts/release.md` 的自检清单加一条证书核对。第一个用固定密钥的版本在 `CHANGELOG.md` 写明：从 1.3.0 及更早版本升级要先卸载一次，列出卸载会丢的本机设置（分组登记、对外服务开关与同意名单等 MMKV 状态），并说明快照文件不受影响；`README.md`、`README_EN.md` 的安装说明同步一句。
- 不改：`debug` 构建类型和 `./gradlew :app:installDebug` 流程；`.github/workflows/build.yml` 的调试包构建；ABI 拆分、`useLegacyPackaging` 和 `applicationId`。不把 keystore、口令或其 base64 写进仓库、日志或 Gradle 输出。旧版本的调试密钥已随 runner 销毁，不尝试 APK Signature Scheme v3 的密钥轮换（轮换需要旧私钥签名）。
- 验证：工作流里的证书核对步骤就是验收：在没有 Secrets 的 fork 上推 tag，任务在构建前失败、不创建 Release；正常发布后两个 ABI 的 APK 证书 SHA-256 都等于登记值，DN 不再是 `CN=Android Debug`。真机：装上第一个固定密钥的版本，建一个分组、打开对外服务开关，再 `adb install -r` 同一密钥签的下一个版本（或 versionCode 加一的测试包），安装成功，分组和开关仍在；在装着 v1.3.0 的设备上 `adb install -r` 新版本，应得到 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，与 CHANGELOG 里的升级说明一致。

**落地**（agent:build-fixer，2026-11-12）：`app/build.gradle.kts` 的 release 只在 `SNAPSHOT_RELEASE_STORE_FILE`、`SNAPSHOT_RELEASE_STORE_PASSWORD`、`SNAPSHOT_RELEASE_KEY_ALIAS`、`SNAPSHOT_RELEASE_KEY_PASSWORD` 四个环境变量或 Gradle 属性都有值时签名；缺任何一个则不签名，不再引用 debug。`.github/workflows/release.yml` 在构建前检查 `RELEASE_KEYSTORE_BASE64`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`，缺一即失败；keystore 只解码到 `RUNNER_TEMP`。构建后 `apksigner verify --print-certs`。`EXPECTED_CERT_SHA256` 现为占位说明「未登记：固定发布密钥还没有生成，这里不是证书指纹。」，不是指纹，核对会失败且不创建 Release。`docs/guides/getting-started/release.md` 增加签名一节，`.github/prompts/release.md` 自检清单增加证书核对。`CHANGELOG.md` 的 Unreleased、`README.md`、`README_EN.md` 写明从 1.3.0 及更早升级要先卸载，卸载会丢本机 MMKV 状态，快照文件不受影响。未写需求 AS-78：现行需求只在 `docs/requirements/snapshot-safety.md`，该文件禁止修改，新建需求页也不在允许路径。未跑 Gradle。没有编造指纹。

## r16-2 原生库和 `libtar-cli.so` 按 4 KB 对齐，在 16 KB 页大小的内核上无法执行和加载

状态：成立。

**观察**（作者：agent:r16-reviewer，2026-11-07）

- 级别：中
- 代码：`gradle/libs.versions.toml:3`、`io-tar/build.gradle.kts:26-30`、`io-nativefs/build.gradle.kts:26-30`、`io-zstd/build.gradle.kts:39-43`
- 症状：在 16 KB 页内核的 arm64 设备上（例如 Pixel 开发者选项里的 16 KB 模式，或以 16 KB 页出厂的设备），Root 进程 `execve` `libtar-cli.so` 会失败，快照打包和解包全部失败。`libtar-jni.so`、`libnative-filesystem.so`、`libzstd-jni-*.so` 由 bionic 链接器加载时，也会因为段对齐小于页大小被拒，表现为 `UnsatisfiedLinkError`，除非系统给该进程开了页大小兼容模式。
- 原因：NDK 固定为 25.2.9519653，这个版本默认按 4 KB 链接；各模块传给 CMake 的参数只有 `-DANDROID_PLATFORM=28`，没有 `-Wl,-z,max-page-size=16384` 之类的设置，对应的 `CMakeLists.txt` 里也没有。`llvm-readelf -l` 显示：v1.3.0 发布 APK 里的 `libtar-jni.so`、`libnative-filesystem.so`、`libzstd-jni-1.5.7-5.so`，以及本地 2026-11-06 release 合并产物里的 `libtar-cli.so`，`LOAD` 段对齐都是 `0x1000`；同一 APK 里预编译的 `libmmkv.so` 则是 `0x4000`。`libtar-cli.so` 第二个 `LOAD` 段的文件偏移是 `0x07b8e0`、虚拟地址是 `0x07c8e0`，两者模 16 KB 不同余，内核按 16 KB 页无法映射这个段。
- 方向：升级到默认按 16 KB 对齐的 NDK（r28 起），或者留在现有 NDK，给共享库和 `tar-cli` 可执行文件都加上 `max-page-size=16384`，并在构建里检查 APK 中每个 `.so` 的段对齐。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v16-verifier | 成立 | `gradle/libs.versions.toml:3` 仍是 `25.2.9519653`；`io-tar/build.gradle.kts:28`、`io-nativefs/build.gradle.kts:28`、`io-zstd/build.gradle.kts:41` 只传 `-DANDROID_PLATFORM=28`；`io-tar/src/main/jni/CMakeLists.txt:17-30`、`io-nativefs/src/main/jni/CMakeLists.txt:14-20`、`io-zstd/src/main/jni/CMakeLists.txt:18-24` 的 `add_link_options` 里没有 `max-page-size`，上游源码之外全仓也搜不到 `max-page-size`、`16384` 或 `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES`。`readelf -lW` 复测：v1.3.0 发布 APK 里 `libtar-jni.so`、`libnative-filesystem.so`、`libzstd-jni-1.5.7-5.so` 的三个 `LOAD` 段对齐都是 `0x1000`，`libmmkv.so` 是 `0x4000`；本地 `app/build/intermediates/merged_native_libs/release/` 下 2026-11-06 的 `libtar-cli.so` 第二段 offset `0x07b8e0`、vaddr `0x07c8e0`、对齐 `0x1000`，与作者一致，今天 11:24 的 debug 产物也全是 `0x1000`。按 16 KB 页，内核为这一段算出的文件偏移 `0x07b000` 不是 16 KB 的整数倍，`mmap` 会拒绝。失败点在 Root 进程：`provider/…/service/handler/FileSystemHandler.kt:107`、`:165` 在 Root 侧加载 `libnative-filesystem.so`、`libtar-jni.so`，同文件 `:133` 和 `io-tar/src/main/jni/jni.cpp:359-367` 直接 `execve` 解出的 `libtar-cli.so`；Root 进程由 libsu 经 `app_process` 启动、不经 zygote，按应用下发的页大小兼容模式覆盖不到它，可执行文件的段又由内核映射，bionic 的兼容模式也帮不上。`app/build.gradle.kts:49-53` 的 `useLegacyPackaging = true` 让库解压到磁盘，只免掉了 APK 内 zip 条目的 16 KB 对齐，ELF 段对齐的要求不变。级别维持中：多数设备仍是 4 KB 页，但在 16 KB 页内核上快照和恢复全部失败。 |

**方案**

- 问题类：原生 ELF 按 4 KB 页链接，段对齐与 16 KB 页内核不兼容，构建和发布流程也不检查产物的段对齐。
- 不变量：arm64-v8a 与 x86_64 两个 APK 里的每个 `.so`（包括可执行的 `libtar-cli.so` 和预编译的 `libmmkv.so`），每个 `PT_LOAD` 段的 `p_align` 不小于 `0x4000`，且 `p_offset` 与 `p_vaddr` 模 `0x4000` 同余；有一步机器检查守住它，违反即失败。
- 改动：留在 NDK r25 时，在 `io-tar/src/main/jni/CMakeLists.txt`、`io-nativefs/src/main/jni/CMakeLists.txt`、`io-zstd/src/main/jni/CMakeLists.txt` 的 `add_link_options` 里加 `-Wl,-z,max-page-size=16384`（目录级选项，对其后定义的 `tar-cli` 可执行文件同样生效）。若选择升级到 r28 及以上（默认按 16 KB 链接），改 `gradle/libs.versions.toml:3`，同步 `AGENTS.md` 构建行和 `docs/guides/getting-started/build.md:17` 的 NDK 版本，并确认 GNU tar 的 `tar-config/` 在新 NDK 下仍能编译。另在 `scripts/` 下加一个检查脚本：解开每个 APK，用 NDK 的 `llvm-readelf -lW` 按上面的不变量检查所有 `.so`，在 `.github/workflows/build.yml` 的 `assembleDebug` 和 `release.yml` 的 `assembleRelease` 之后各跑一次。改动落在 `docs/wiki.json` 的 `native` 监视区，同次提交按提醒更新模块文档。
- 不改：`useLegacyPackaging = true`（`libtar-cli.so` 要解压到磁盘才能 `execve`）；ABI 列表和 `-DANDROID_PLATFORM=28`；上游 `tar/`、`zstd-jni/` 源码；`libtar-cli.so` 的命名和 `TarCliLaunch.kt` 的路径解析。
- 验证：新检查脚本对修复前的产物报出四个自建库为 `0x1000`，修复后两个 ABI 全部通过。设备：在 Android 15 及以上的 16 KB 页模拟器镜像（SDK Manager 里标明 16 KB page size 的系统镜像，`adb shell getconf PAGE_SIZE` 输出 `16384`）上跑 `./gradlew :provider:connectedAndroidTest`，其中 `ReliablePipeTransferTest` 经 `TarJNI.callCli` 加载 `libtar-jni.so` 并 `execve` `libtar-cli.so`，修复前失败、修复后通过。真机：Pixel 8 及以上在开发者选项里改用 16 KB 页启动，装好 root 后对一个应用做一次快照和恢复，logcat 里没有 `UnsatisfiedLinkError`，tar 退出码为 0。

**落地**（agent:build-fixer，2026-11-12）：三个模块的 `jni/CMakeLists.txt` 在 `add_link_options` 加入 `-Wl,-z,max-page-size=16384`。NDK 仍是 25.2.9519653，未改 `useLegacyPackaging`。新增 `scripts/check-elf-page-align.py`：解开 APK 的 `lib/<abi>/*.so`，用 NDK 的 `llvm-readelf -lW` 检查每个 LOAD 段 Align ≥ 0x4000，且文件偏移与虚拟地址模 0x4000 同余；找不到 NDK 时退出码 1 并说明原因。`build.yml` 在 `assembleDebug` 之后、`release.yml` 在 `assembleRelease` 之后调用它。未改模块 README 和 `docs/modules/`（不在允许路径；`docs/modules/io-nativefs/INDEX.md` 另有未提交改动）。未编译，脚本未对真实 APK 跑过。native 监视区的文档提醒留到提交时处理。

## r16-3 两个 Git 钩子以 100644 提交，新克隆和新 worktree 按文档配置后，钩子被 Git 跳过且提交照常成功

状态：成立。

**观察**（作者：agent:r16-reviewer，2026-11-07）

- 级别：低
- 代码：`scripts/wiki/hooks/pre-commit:1`、`scripts/wiki/hooks/commit-msg:1`、`scripts/wiki/README.md:52-56`、`scripts/wiki/wiki.py:2336-2337`
- 症状：新克隆后照 README 和 AGENTS.md 执行 `git config core.hooksPath scripts/wiki/hooks`，提交时 Git 只打印一行提示，说钩子没有设为可执行、已被忽略，提交照常成功。`check --staged` 和 `remind --staged` 都没有运行，断链、审查格式错误，以及 `[user]` 和 `[agent]` 提醒全部漏过。`core.hooksPath` 是相对路径，每个 worktree 用的是自己检出的那份钩子，所以即使主副本里有可执行位，新 worktree 里的钩子也不会运行。
- 原因：`git ls-tree HEAD scripts/wiki/hooks/` 显示两个文件都是 `100644`，是 `72e0af2` 以 `create mode 100644` 加进来的。本仓库的本地配置是 `core.fileMode=false`，工作区里的可执行位没有进索引，所以当前副本看起来一切正常。在 `/tmp` 做的本地克隆里配置 `core.hooksPath` 后提交，两个钩子都被跳过，提交成功；在这个克隆里设 `core.fileMode=false` 并给主副本加上可执行位，再 `git worktree add`，新 worktree 里的钩子仍是 `-rw-`，提交同样跳过钩子。`doctor` 能报出 `not executable`，但工作流里没有要求运行它。`scripts/extract-changelog.sh` 早先也是同样的原因，在 `f745ba4` 补过可执行位。
- 方向：用 `git update-index --chmod=+x` 把两个钩子在索引里改成 `100755`，并让 `verify` 或 `doctor` 检查索引里钩子的文件模式。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v16-verifier | 成立 | `git ls-files -s scripts/wiki/hooks` 两个钩子都是 `100644`，`git show --summary 72e0af2` 为 `create mode 100644`；当前副本 `core.fileMode=false`，磁盘上是 `-rwxrwxr-x`，所以只有这个副本的钩子在跑。`/tmp` 本地克隆检出为 `-rw-rw-r--`，按 `scripts/wiki/README.md:52-56` 和 `docs/standards/development.md:47-51` 设 `core.hooksPath` 后，暂存一个含断链的新文档提交：Git 只提示钩子没有设为可执行、已被忽略，提交成功。在该克隆设 `core.fileMode=false`、给钩子加 `+x` 后 `git worktree add`，新 worktree 里仍是 `-rw-`，提交同样跳过两个钩子，`doctor` 在那里报 `hook-not-installed … not executable`（`scripts/wiki/wiki.py:2336-2337`，警告级）。`docs/standards/development.md:53` 只说 `doctor` 能看出钩子是否启用，没有要求运行，`AGENTS.md` 也只要求设 `core.hooksPath`。`f745ba4` 曾为 `scripts/extract-changelog.sh` 做过同样的 `100644 => 100755`。 |

**方案**

- 问题类：需要执行位的脚本以 `100644` 入库，钩子能否生效取决于各副本的文件系统状态和 `core.fileMode`。
- 不变量：两个钩子在索引里是 `100755`；任何新 clone 或新 worktree 只执行一次 `git config core.hooksPath scripts/wiki/hooks`，提交时就会运行 `check --staged` 和 `remind --staged`。
- 改动：用 `git update-index --chmod=+x scripts/wiki/hooks/pre-commit scripts/wiki/hooks/commit-msg` 改索引模式后提交（本副本 `core.fileMode=false`，`chmod` 不会进索引）。`scripts/wiki/` 是从 ProjectWiki 复制来的：在上游仓库同样改模式，并让 `doctor` 再读 `git ls-files -s`，钩子在索引里不是 `100755` 就报警告，再复制回来，避免两边分叉。`docs/standards/development.md` 的「提交检查」加一句：设好 `core.hooksPath` 后运行一次 `doctor`，确认两个钩子都是 `installed`。
- 不改：两个钩子的内容；`core.hooksPath` 用相对路径（每个 worktree 用自己检出的钩子是期望行为）；`doctor` 现有的磁盘可执行位检查；本机的 `core.fileMode` 配置。
- 验证：在 `/tmp` 新克隆里 `git ls-files -s scripts/wiki/hooks` 两行都是 `100755`、检出为 `-rwx`；设 `core.hooksPath` 后暂存一个含断链的已登记文档，`git commit` 被 pre-commit 以退出码 1 拦下；`git worktree add` 出的新 worktree 同样被拦；`doctor` 报两个钩子 `installed`。上游 ProjectWiki 的 `tests/` 加一例：索引模式为 `100644` 时 `doctor` 给出警告。

**落地**（agent:build-fixer，2026-11-12）：已对 `scripts/wiki/hooks/pre-commit` 和 `scripts/wiki/hooks/commit-msg` 执行 `git update-index --chmod=+x`，索引模式改为 100755；没有 `git add` 其他文件，没有提交。`doctor` 在钩子目录能读到时再读 `git ls-files -s`，索引模式不是 100755 就报 `hook-index-mode` 警告；磁盘可执行位检查保留。`docs/standards/development.md` 的提交检查加了运行 doctor、确认两个钩子都是 `installed` 的一句。上游 ProjectWiki 在 `/home/clarence/Projects/ProjectWiki`，不在本工作区，未同步；`scripts/wiki/reference.md` 未登记新规则名（不在允许路径）。本仓库 `scripts/wiki/tests/test_r16_hook_index_mode.py` 覆盖索引模式为 100644 时的警告，未运行。

## r16-4 commit-msg 钩子先删掉所有 `#` 行再解析尾注，`git commit -v` 时读不到 `Docs-Reviewed`

状态：收窄。

**观察**（作者：agent:r16-reviewer，2026-11-07）

- 级别：低
- 代码：`scripts/wiki/wiki.py:2081-2088`、`scripts/wiki/wiki.py:2246-2247`、`scripts/wiki/wiki.py:2257-2274`、`scripts/wiki/hooks/commit-msg:10`
- 症状：用 `git commit -v` 提交，或配置了 `commit.verbose=true` 时，即使最后一段写了 `Docs-Reviewed: provider <理由>`，`remind --staged` 仍报 `docs-not-updated`，计数也不清零。某个监视区已到 `block_at`（30 次提交）而本次又改了它的代码时，`docs-review-overdue` 记为错误，提交被拦下，文档给出的豁免写法不起作用。
- 原因：commit-msg 钩子拿到的是 Git 清理之前的消息文件；verbose 模式下，注释后面跟着剪刀线和不带 `#` 前缀的 diff。`message_trailers` 先删掉所有以 `#` 开头的行，剪刀线也一起删了，`git interpret-trailers --parse` 找不到截断点，只能在 diff 的 `--- a/…` 处截断，最后一段于是变成 `diff --git …` 和 `index …`，尾注块不成立。在 `/tmp` 的临时仓库里用真实的 `git commit -v` 验证：commit-msg 收到的文件末尾是剪刀线加 diff，`message_trailers` 对它返回空列表，而最终提交的消息里保留着这条尾注；把同一份原始文件直接交给 `git interpret-trailers --parse`，能取到 `Docs-Reviewed`。
- 方向：不要自行删 `#` 行，把原始消息直接交给 `git interpret-trailers`，由它按 `core.commentChar` 和剪刀线处理注释与 diff。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v16-verifier | 收窄 | 代码属实：`scripts/wiki/wiki.py:2081` 先删掉所有以 `#` 开头的行，`:2082` 再交给 `git interpret-trailers --parse`；`:2246-2247` 用它算出 `reviewed`，`:2257-2274` 据此报 `docs-not-updated` 和 `docs-review-overdue`（`docs/wiki.json` 的 `block_at` 为 30 次提交，错误时命令退出码为 1，见 `:2647`）；`scripts/wiki/hooks/commit-msg:10` 传的是 Git 清理之前的消息文件。`/tmp` 克隆里用脚本编辑器真跑 `git commit -v`（git 2.34.1）：钩子收到的文件第 17 行是剪刀线，后面是 `diff --git`、`index`、`--- a/…`；`message_trailers` 对它返回空列表，同一文件直接交给 `git interpret-trailers --parse` 能取到 `Docs-Reviewed: provider …`；remind 报 `docs-not-updated provider` 和 `WATCH provider: 1 commits`，最终提交消息里尾注还在。编辑器提交加 `-c commit.verbose=true` 结果相同。不成立的部分：只有 Git 打开编辑器时才把剪刀线和 diff 写进消息文件。`git commit -v -m …` 和 `-c commit.verbose=true commit -m …` 都实测过，文件里只有消息本身，尾注被识别、计数清零；`-F` 同样不开编辑器。所以「配置了 `commit.verbose=true` 就读不到」说宽了，Agent 常用的 `-m`、`-F` 提交不受影响。另外 `history_debt`（`:2099`）从已提交的消息读尾注，这次提交落地后的计数是对的，错的只是这一次钩子的判断；到 `block_at` 时它会拦下用编辑器写的提交，改用 `-m` 或 `-F` 可以绕过。级别仍为低。 |

**方案**

- 问题类：钩子在 Git 清理消息之前读取消息文件，却用「删掉 `#` 行」自行近似 Git 的清理，把剪刀线也删了，尾注解析落到 verbose diff 上。
- 不变量：对 commit-msg 收到的任何消息文件（含注释、剪刀线加 verbose diff、自定义 `core.commentChar`），`message_trailers` 取到的 `Docs-Reviewed` 值与这次提交最终消息里 `%(trailers:key=Docs-Reviewed,valueonly)` 的结果一致。
- 改动：`scripts/wiki/wiki.py` 的 `message_trailers` 去掉逐行删 `#` 的那一行，把原始文本交给 `git interpret-trailers --parse`，由 Git 按 `core.commentChar` 跳过注释、在剪刀线处截断（git 2.34.1 上已验证原始文件能取到尾注）。如需兼容不认剪刀线的旧 Git，可先按 `core.commentChar` 找到剪刀线截断再交给 Git，但不再删注释行。先在上游 ProjectWiki 改并加测试，再复制回 `scripts/wiki/`。
- 不改：`scripts/wiki/hooks/commit-msg` 的调用方式和参数；`review_marks` 对「名称加理由」的要求；`history_debt` 从提交历史读尾注的方式；`threshold`、`block_at` 的数值。
- 验证：上游 `tests/` 加用例：在临时仓库里构造消息文件（标题、正文、`Docs-Reviewed: provider 理由`、空行、`#` 注释、剪刀线、带 `--- a/…` 的 diff），断言 `message_trailers` 返回该值；再加 `core.commentChar=;` 一例；普通 `-m` 消息的结果不变。手工：在 `/tmp` 克隆里用脚本编辑器跑 `git commit -v`，remind 对该监视区输出 `0 commits … since this commit`，不再报 `docs-not-updated`。

**落地**（agent:build-fixer，2026-11-12）：`message_trailers` 不再删除 `#` 行。按 `core.commentString` / `core.commentChar`（`auto` 时按单字符前缀）在剪刀线处截断，再把剩余原文交给 `git interpret-trailers --parse`。钩子内容和 `history_debt` 未改。测试在 `scripts/wiki/tests/test_r16_message_trailers.py`（verbose diff、`core.commentChar=;`、普通消息），未运行。上游未同步。

## r16-5 `markdown_links` 遇到未闭合的 `[` 就停止解析整篇剩余内容，`check` 漏报断链，`archive` 漏改入链

状态：成立。

**观察**（作者：agent:r16-reviewer，2026-11-07）

- 级别：低
- 代码：`scripts/wiki/wiki.py:830-838`、`scripts/wiki/wiki.py:1019-1036`、`scripts/wiki/wiki.py:1658-1660`、`scripts/wiki/wiki.py:1985-1986`
- 症状：正文里只要出现一个没有配对的 `[`（例如半开区间 `[0, n)`，或写在代码格式之外的正则片段），这一处之后的链接就全部不会被提取。`check`（包括 pre-commit 的 `check --staged`）不再报这些链接的断链和断锚。`archive` 预览不会列出其中指向被归档页的入链，`--apply` 不会改它们，归档后留下断链；归档后的复查用的是同一个解析器，结果仍然通过。
- 原因：方括号匹配从 `[` 一直向后扫到全文末尾，`depth` 回不到 0 时直接 `break`，退出整篇的链接循环，而不是跳过这个字符继续扫描。用临时 wiki 实测：`docs/other.md` 先写一句 `下标范围 [0, n) 之内。`，下一段写 `[旧页](old.md)`，`markdown_links` 对它返回空列表；对 `docs/old.md` 做 `archive` 预览，只列出入口页的入链，漏掉了 `docs/other.md:5`。用简单正则对照当前仓库所有已登记的文档，暂时没有被漏掉的链接，所以目前是潜在漏报。
- 方向：`depth` 回不到 0 时只跳过这个 `[`，继续往后扫，并限定标签不跨段落。

**核对**

| 轮次 | 核对人 | 判定 | 依据 |
|---|---|---|---|
| 1 | agent:v16-verifier | 成立 | `scripts/wiki/wiki.py:830-838` 从 `[` 一直扫到全文末尾，`depth` 不归零就 `break`，退出整篇的循环；`check` 在 `:1019` 逐条处理它的结果，断链和断锚在 `:1034-1042` 报出；`archive` 预览在 `:1660` 用它找入链；`--apply` 之后 `:1985-1986` 的复查走的仍是 `check`，盲区相同。`/tmp` 临时 wiki 复现：`docs/other.md` 先写 `下标范围 [0, n) 之内。`，后面三段分别链到 `old.md`、不存在的 `missing.md` 和 `old.md#no-such-heading`，`markdown_links` 返回空列表（去掉那个 `[` 后返回三条），`check --root .` 显示 `passed (0 errors, 0 warnings)`，`archive docs/old.md` 预览只列出 `docs/INDEX.md:5`。同源的另一种情形也成立：未配对的 `[` 之后隔几段又出现未配对的 `]`，`:862` 的 `i = end` 把中间整段跳过，实测中间两段的链接都没提取到。用简单正则对照当前 174 篇已登记文档的 835 条行内链接，没有漏掉的，所以目前是潜在漏报，级别维持低。 |

**方案**

- 问题类：手写的方括号匹配在括号未闭合时放弃整篇，又允许标签跨段落，链接提取会静默缺失；`check`、`archive` 预览和归档后复查共用这一个解析器，漏掉的链接不会被任何一步发现。
- 不变量：一个未配对的 `[` 或 `]` 只影响它所在的那一处，不改变同一文档其他段落的链接提取；对不含这类字符的文档，`markdown_links` 的结果不变。
- 改动：`scripts/wiki/wiki.py` 的 `markdown_links`：方括号扫描遇到空行（段落边界）或文末仍未闭合时，把这个 `[` 当普通字符，`i = start + 1` 后继续，替换 `:837-838` 的 `break`；标签扫描不跨空行，避免 `:862` 的 `i = end` 吞掉中间段落的链接。先在上游 ProjectWiki 改并加测试，再复制回来。
- 不改：`without_code` 对代码块与行内代码的剔除；引用式定义、`target_part`、`resolve_link`；各规则的级别；`archive --apply` 的改写、回滚和复查流程。
- 验证：上游 `tests/` 加三例：`[0, n)` 之后一段的断链被 `check` 报为 `broken-link`；`[x` 与 `y]` 分在两段时，中间段落的链接仍被提取；被归档页的这类入链出现在 `archive` 预览里，`--apply` 后被改写。本仓库：改动前后对全部已登记文档各跑一遍 `markdown_links`，逐篇结果相同。

**落地**（agent:build-fixer，2026-11-12）：`markdown_links` 的标签扫描遇到空行或文末仍未闭合时，把这个 `[` 当普通字符并从下一个字符继续，不再中断整篇；引用标签同样不跨空行。`without_code` 和归档流程未改。测试在 `scripts/wiki/tests/test_r16_markdown_links.py`（断链、跨段、`archive` 预览与 `--apply`），未运行。未对全部已登记文档重跑 `markdown_links`。上游未同步。
