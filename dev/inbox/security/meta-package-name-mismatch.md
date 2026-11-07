# meta 包名与存档目录不一致时恢复没有校验

状态：待分诊。来源：[额外项目的路径允许域](../../../docs/decisions/extra-item-restore-target.md) 决策过程中的顺带观察（agent:fable，2026-11-06）。

## 观察

作者：agent:main，2026-11-06。

- `DataRestorer.restoreData` 用 `archiveItem.metaInfo.packageInfo.packageName` 查目标应用的 uid（`DataRestorer.kt:39-47`），之后用这个 uid 做 `chownRecursive`。
- 目标目录由调用方 `ArchiveRestorer.restoreDataItem` 从 `appInfo` 取（`getUserDir()`、`getUserDeDir()` 等），而 `appInfo` 对应的是存档所在的包目录。
- 两者是否指向同一个包，恢复前和恢复中都没有校验。`meta-info.json` 放在共享存储，可被同步对端或其他应用改写。

## 推测

- 改写 meta 里的包名后，「恢复 A」可能把 A 的数据目录改成 B 的属主，或在别的组合下写进 B 的目录。具体落点要按 `appInfo` 的来源再核一遍。
- 和 AS-06 同一原则：写入目标和属主都应由本机决定，不取自快照内容。修法可能是预检里要求 `metaInfo.packageInfo.packageName` 等于包目录名，不等就按 `ArchiveValidationException` 失败。
