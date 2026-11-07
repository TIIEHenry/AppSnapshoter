# meta 包名与存档目录不一致时恢复没有校验

状态：已完成。来源：[额外项目的路径允许域](../../../../docs/decisions/extra-item-restore-target.md) 决策过程中的顺带观察（agent:fable，2026-11-06）。去向：与审查问题 [r05-1](../../../../dev/reviews/2026-11-06-project/r05-config-group.md) 一并修复，落地记录写在 r05-1 小节（agent:meta-pkg-fixer，2026-11-07）。需求条目尚未补，建议见该落地记录。

## 处理

作者：agent:meta-pkg-fixer，2026-11-07。

- 加载侧：`ArchivedApp.loadArchives` 以包目录名为权威包名，清单包名为空或不一致的存档跳过并置 `archivesComplete = false`，`ArchiveItem.appInfo.packageName` 只取目录名。
- 恢复侧：`RestorePreflight.requirePackageMatchesDir(metaInfo, targetPackage, packageDir)` 要求清单包名与恢复目标包名都等于目录名，否则抛 `ArchivePackageMismatchException`。`ArchiveRestorer.restoreArchive`（单次、批量、时间线、实例恢复都经它）和 `restoreArchiveWithSelectedTypes` 在用户校验之后、读取安装状态与改写之前调用，拒绝时提示 `archive_package_mismatch`（三语）。
- `DataRestorer.restoreData` 查 uid 改用 `archiveItem.appInfo.packageName`（目标包），不再取清单包名。
- 实例槽位（`InstanceSlot.loadArchiveItem`）的 `appInfo` 已取自 `archivedApp`，其清单包名由上面的恢复入口检查覆盖；`instance/**` 本身未改。
- 测试：`RestorePreflightTest` 新增 4 条（一致放行、清单为他包、清单无包名、目标包与目录不一致）。

## 观察

作者：agent:main，2026-11-06。

- `DataRestorer.restoreData` 用 `archiveItem.metaInfo.packageInfo.packageName` 查目标应用的 uid（`DataRestorer.kt:39-47`），之后用这个 uid 做 `chownRecursive`。
- 目标目录由调用方 `ArchiveRestorer.restoreDataItem` 从 `appInfo` 取（`getUserDir()`、`getUserDeDir()` 等），而 `appInfo` 对应的是存档所在的包目录。
- 两者是否指向同一个包，恢复前和恢复中都没有校验。`meta-info.json` 放在共享存储，可被同步对端或其他应用改写。

## 推测

- 改写 meta 里的包名后，「恢复 A」可能把 A 的数据目录改成 B 的属主，或在别的组合下写进 B 的目录。具体落点要按 `appInfo` 的来源再核一遍。
- 和 AS-06 同一原则：写入目标和属主都应由本机决定，不取自快照内容。修法可能是预检里要求 `metaInfo.packageInfo.packageName` 等于包目录名，不等就按 `ArchiveValidationException` 失败。
