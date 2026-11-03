---
title: "当前开发状态"
type: progress
status: active
updated: 2026-10-25
summary: "审查后续三处已修：tar 可执行文件已在真机解出，缺失目录不再中断体积扫描，活的 instance.json 不再退回 .bak"
---

# 当前开发状态

状态：当前有效。执行进度以 [开发入口](../INDEX.md) 各计划标题下的状态行为准。下面的清单只保留当时的验证记录，不另记一套进度。

> 最后更新：2026-10-30

## 当前阶段

v1.3.x 稳定性加固；本轮修复已合入 `main`。

## 已完成功能

- [x] 一键存档/恢复
- [x] TAR + ZSTD 流式压缩管线
- [x] APK 智能去重
- [x] 多存档管理
- [x] 自定义压缩项
- [x] 分组管理（创建、排序、配置）
- [x] 时间线视图（v1.2）
- [x] 批量恢复/删除/导出
- [x] Syncthing 同步支持
- [x] 文档系统建设（docs/ + dev/ 两层体系）
- [x] 主界面 UI 焕新（Fluent 2 主题、紧凑顶栏、悬浮毛玻璃底栏、可折叠搜索）
- [x] 应用 Tab 筛选行图标化（系统/用户切换 + 标签展开/收起）
- [x] 崩溃修复批次（标签 LayoutParams、AppTag NPE、JNI 泄漏、Root 服务空指针、Timeline 观察者泄漏等）
- [x] 应用 catalog loading SSOT（`isAppsLoading` + `isAppsCatalogLoaded`；未拉取保持 loading；可见时有限次退避重试）
- [x] 分组 body 三态可见性（空组优先加号；有应用才折/展）
- [x] 分组集（`archiveList` 投影、集折叠块、两级排序、底栏长按快跳含拖选）
- [x] 分组集强调色（预设 + 自定义；投影快照刷新）
- [x] 选择应用 BottomSheet：打开重置过滤、「未分组」开关
- [x] 统一添加分组/集 BottomSheet；集内色条与一键折叠
- [x] 存档列表打磨：SetHeader 吸顶 overlay、整行按压无 ripple、组内网格超过 3 行自滚

- [x] 分组集折展性能 Phase A（`loadedGroups`/`loadedSets` 工作集；折展/一键折叠只再投影，不扫盘）
- [x] 快照安全发布：暂存目录、元数据写入失败传播、内容校验、发布后卸载
- [x] 恢复预检与选择性目录恢复；共享 APK 高级恢复；额外普通文件暂存与精确替换
- [x] 删除分组保留原始路径、删除失败保留登记；重新登记现有目录保留配置
- [x] Root 目录清理保留远程文件语义并检查结果；删除失败保留共享 APK
- [x] ZSTD 恢复改用可靠匿名管道；JNI 描述符关闭；Root 文件服务断连后重新解析服务
- [x] 分组刷新转 repository IO；时间线本地日期与夏令时边界；程序化 Chip 同步不弹日期选择器
- [x] 十六路审查修复：权限/AppOps 失败传播、设置文件截断与 fallback 原子替换、实例列表按 `externalId` 隔离、实例恢复脱离页面生命周期、实例清单读取未决不回退正式槽、确认页展示失败即结束、批量存档取消收尾
- [x] 审查后续：`useLegacyPackaging` 使 `libtar-cli.so` 解到 `nativeLibraryDir` 再 exec；缺失根目录的树大小为 0，单目录失败不中断整次扫描；压缩体积统计失败走 `onError`；活的 `instance.json` 读失败不采用 `.bak`

## 本轮验证（2026-10-25）

- 单元测试：`:app:testDebugUnitTest` 与 `:provider:testDebugUnitTest` 合计 304 项，0 失败、0 错误、0 跳过。
- 原生：`:io-tar:externalNativeBuildDebug`、`:io-nativefs:externalNativeBuildDebug` 通过。合并清单 `android:extractNativeLibs="true"`。
- 设备：debug 已装到 `23078RKD5C`。`extractNativeLibs=true`，`lib/arm64/libtar-cli.so` 为 `rwxr-xr-x`，`libtar-cli.so --version` 输出 GNU tar 1.35。
- 仪器测试：`ANDROID_SERIAL=SG4P9PPFDEDM9TXS ./gradlew :provider:connectedDebugAndroidTest` 在 `23078RKD5C` 上跑完 `ReliablePipeTransferTest` 8 项，0 失败、0 错误、0 跳过（1.718s）。只使用测试包缓存，不绑定 root。结束后设备上没有 `snapshot.provider.appmanager.test`。
- 未跑：一次真实备份/恢复。`:app` 的 `ExampleInstrumentedTest` 未跑。

## 上一轮验证（2026-10-24）

- 单元测试：`:app:testDebugUnitTest` 269 项、`:provider:testDebugUnitTest` 29 项通过，0 失败、0 跳过（`--rerun-tasks`）。
- 本轮新增回归用例：`InstanceCatalogTest`（7 项）、`PermissionRestoreTest` 的 `false` 结果分支、实例列表隔离、`removeFromLockedList` 读失败保护。
- 构建：本轮已通过 `:app:assembleDebug`（含 arm64-v8a / x86_64 原生库）、`:provider:compileDebugKotlin`、`:systemapi:compileDebugJavaWithJavac`。
- 设备测试：本轮未跑。上一轮的 8 项隔离设备测试结果仍只覆盖当时的代码。
- 静态检查：本轮未重跑 lint。

设备用例直接通过 `adb shell am instrument` 执行，仅使用 `snapshot.provider.appmanager.test` 的缓存目录；测试结束后已卸载该隔离测试包。

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :provider:assembleDebugAndroidTest
adb install -r -t provider/build/outputs/apk/androidTest/debug/provider-debug-androidTest.apk
adb shell am instrument -w -r -e class tiiehenry.android.snapshot.provider.filesystem.ReliablePipeTransferTest snapshot.provider.appmanager.test/androidx.test.runner.AndroidJUnitRunner
adb uninstall snapshot.provider.appmanager.test
```

## 进行中

没有正在执行的计划。

## 已知问题

- 恢复预检后的设备写入失败不提供整组应用数据事务回滚，见 [快照破坏性操作的安全顺序](../../docs/decisions/snapshot-operation-safety.md)。
- Root 服务死亡后重连的完整应用端到端验收仍待 Root 设备验证；当前设备用例使用隔离测试进程验证描述符管线。
- 分组批量恢复已接入存档 Tab。恢复前不会 `forceStopPackage`，对话框选项也不会记住。见 [分组批量恢复](../../docs/systems/snapshot/GROUP_BATCH_RESTORE.md)。

## 下一步

- [架构加固](../plans/2026-08-arch-hardening.md) 为阻塞：任务取消契约、压缩侧 FIFO 失败退出和 root 边界仍未做。发现见 [架构审查报告 2026-08](../reviews/2026-08-architecture/README.md)。恢复侧已改用匿名管道。
- 应用 Tab 加入集内组已由 `joinTargets` 落地，候选含集内组。
- （可选）时间线条目显示「集名 / 分组名」；折展 Phase B（展开绑定）若真机仍掉帧再开
- 真机验：时间线跳转折叠集内分组（`requestNavigateToGroup`）
