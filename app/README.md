# app

主应用：界面、ViewModel、配置和快照编排。源码在 `app/src/main/java/tiiehenry/android/app/snapshot/`，单元测试在 `app/src/test/`。

改数据加载前先遵守 [AGENTS.md](../AGENTS.md) 里关于 `SnapshotViewModel` 和应用目录进度的两条规则。改主界面布局先读 [界面壳](../docs/guides/getting-started/ui-shell.md)。用户可见文案按 [国际化](../docs/guides/getting-started/i18n.md) 写进三份 `strings.xml`。

包和类的清单见 [模块明细](../docs/modules/app/INDEX.md)。跨模块行为从 [快照系统](../docs/systems/snapshot/INDEX.md) 和 [时间线](../docs/systems/timeline/INDEX.md) 进入。
