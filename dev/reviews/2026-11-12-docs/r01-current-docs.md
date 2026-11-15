# r01 现行文档与代码

读了 [现行权威表](../../../docs/current-sources.md)、[快照系统](../../../docs/systems/snapshot/INDEX.md)、[分组批量恢复](../../../docs/systems/snapshot/GROUP_BATCH_RESTORE.md) 及其第 2、6 章、[恢复取消](../../../docs/decisions/restore-cancellation.md)、[存储策略](../../../docs/architecture/cross-cutting/storage.md)、[主界面壳层](../../../docs/guides/getting-started/ui-shell.md)、`README.md`、`README_EN.md`、[快速开始](../../../docs/guides/getting-started/quickstart.md)，并对照恢复编排、分组网格点击和顶栏菜单。共 3 条。

## r01-1 权威页仍把恢复前强停写成未做，现状章仍把第一步写成清数据

状态：待核对。

**观察**（作者：agent:docs-reviewer，2026-11-12）

- 级别：P1
- 文档：`docs/systems/snapshot/GROUP_BATCH_RESTORE.md:13` 写还没做的是「恢复前 `forceStopPackage`」和记住上次对话框选项，并声明各章未勾选的项以这一段为准。`docs/current-sources.md:13` 规定未做项只以总览里的这两条例外为准。`docs/systems/snapshot/INDEX.md:148` 复述「恢复前 `forceStopPackage` 还没有做」。`docs/systems/snapshot/group-batch-restore/02-current-state.md:54-59` 把单条恢复写成：已安装则 `clearAppData`，再装 APK，再解压，再写权限。同文件第 48 行写点击应用行就走 `restoreLatest`。`06-quality-roadmap.md:24,109` 写「当前 `restoreArchive` 仅 `clearAppData`」，强停仍未勾选。
- 代码：`ArchiveRestorer.restoreArchive` 与 `restoreArchiveWithSelectedTypes` 在预检之后调用 `stopBeforeRestore`（`ArchiveRestorer.kt:286,391`）。`stopBeforeRestore`（`ArchiveRestorer.kt:461-474`）在已安装且本次要替换数据项或额外项目时调用 `forceStopPackage`，失败则中止。全仓库生产代码没有调用 `clearAppData`：该方法仍在 `ISnapShotRootService` 和 `AppManagerImpl.kt:245` 上，恢复路径不走它。点击已安装应用是启动，未安装才恢复最新（`GroupItemAdapter.kt:204-210`）。`GroupBatchRestoreDialog` 没有把上次范围或策略写入 MMKV。
- 现象：按权威表去补「还没做的强停」，会在已经强停的路径上再加一次，或按第 2 章把 `pm clear` 加回恢复开头。只恢复 OBB、媒体或 APK、没有数据项和额外项目时，代码确实不强停；文档把整条能力写成未做，这两件事不是一回事。[恢复取消](../../../docs/decisions/restore-cancellation.md) 已把改写起点定在预检之后、`forceStopPackage` 之前，和代码一致，和总览的「未做」相反。记住对话框选项这一条例外仍然成立。
- 复发机制：总览用「未做项以这里两条例外为准」把后面各章收成历史，强停落地后没有改这一句，第 2 章和第 6 章的旧流程就继续被引用。`docs/systems/snapshot/INDEX.md` 的相关文档又把总览的原句抄了一遍。
- 关联：新问题。取消语义的现行正文是恢复取消决策，不是本条要改的对象。

**方案**

- `GROUP_BATCH_RESTORE.md` 的未做项只留「记住上次对话框选项」。强停改成：已安装且本次包含数据项或额外项目时，`stopBeforeRestore` 在替换前调用 `forceStopPackage`；没有这两类项时不强停，也不调用 `clearAppData`。
- `docs/current-sources.md` 那一行改成未做项只剩记住对话框选项。`docs/systems/snapshot/INDEX.md:148` 同步。
- `02-current-state.md` 的恢复顺序和「点击应用行即恢复最新」改成上面的代码，或在节首写明这是落地前的记录、现行顺序见快照系统页。`06-quality-roadmap.md:24,109` 勾掉强停，删掉「仍只 `clearAppData`」。

**落地**（agent:docs-reviewer，2026-11-13）：`GROUP_BATCH_RESTORE.md` 的未做项只留记住上次对话框选项，并写明强停的条件。`current-sources.md` 与 `INDEX.md` 的相关文档一行同步。`02-current-state.md` 改了单击手势和四步恢复顺序，并注明 2.4 之后的界面描述是落地前的。`06-quality-roadmap.md` 勾上强停。`multi-user-adaptation.md` 恢复链路里的 `clearAppData` / `pm clear` 改成按用户强停。记住对话框选项未做。

## r01-2 用户指南把建分组、配置和快照指到另一套界面

状态：待核对。

**观察**（作者：agent:docs-reviewer，2026-11-12）

- 级别：P1
- 文档：`README.md:53-65` 与 `README_EN.md:53-65`、`docs/guides/getting-started/quickstart.md:29-47` 写：右下角齿轮进入分组设置并创建分组；点击应用进入配置页；长按应用即开始快照；再切换到「存档」标签查看带时间戳、文件名和大小的快照文件。`README.md:20` 与 `README_EN.md:20` 的特性列表同样把长按写成直接创建快照。
- 代码：设置是顶栏 `menu_main.xml` 的 `menu_settings`（`showAsAction="always"`），`MainActivity.kt:149-151` 打开 `SettingsActivity`。设置页只有忽略应用、对外服务、关于（`SettingsActivity.kt:85-108`）。[主界面壳层](../../../docs/guides/getting-started/ui-shell.md) 写的是右上角设置。创建分组是存档 Tab 顶栏 `menu_launcher.xml` 的 `menu_add_group`（文件夹图标，`showAsAction="always"`），`LauncherFragment.kt:99-102` 打开 `AddGroupBottomSheet`。网格单击已安装应用会启动，未安装才恢复最新（`GroupItemAdapter.kt:204-210`）；长按只打开弹层（`GroupItemAdapter.kt:249-256`）。弹层里齿轮打开 `AppConfigFragment`（`ArchiveItemPopupMenu.kt:205-210`），存档图标在应用已安装时才可点，点击后才 `onCreateSnapshot`（`ArchiveItemPopupMenu.kt:221,238-239`，`GroupItemAdapter.kt:409-422`）。存档 Tab 是分组和申请图标网格。快照名字在弹层列表的 `archive_name`（`item_archive.xml` 只有这一行文字）；时间戳和大小在存档信息对话框里，来自 `metaInfo.makeTime` 和数据项尺寸（`ArchiveItemAdapter.kt:193-199`），不是标签页上的文件列表。
- 现象：按 README 或快速开始操作，会进设置页找分组，点应用图标时期望打开配置或开始快照，实际启动了应用。长按之后出现菜单，快照不会自己开始。壳层文档是对的，三份入口文档与它相反。
- 复发机制：`ui-shell.md` 随界面改过，README 和快速开始仍是 2026-06 的操作顺序，没有被提醒覆盖。
- 关联：新问题。

**方案**

- 三份入口改成同一条路径：存档 Tab 顶栏「添加分组」创建分组；长按应用打开弹层，齿轮进配置，存档图标制作快照（未安装不能制作）；弹层列表里点某一条恢复，单击已安装图标是启动。删掉「右下角齿轮」和「切换到存档标签查看快照文件」。
- 中英文一起改。`quickstart.md` 的「构建开发版本」不用动。

**落地**（agent:docs-reviewer，2026-11-13）：`README.md`、`README_EN.md`、`quickstart.md` 改成存档页顶栏文件夹图标添加分组，长按后用齿轮配置、用存档图标制作快照，在菜单里查看和恢复。单击已安装图标写成启动。构建命令未改。

## r01-3 快照系统页仍用平铺的 tar.zst 文件名当作时间戳

状态：待核对。

**观察**（作者：agent:docs-reviewer，2026-11-12）

- 级别：P2
- 文档：`docs/systems/snapshot/INDEX.md:109` 写时间戳来自文件名 `2026-01-01_120000.tar.zst`。同表第 112 行写内容项是「嵌入存档或独立文件」的 `MetaInfo`。同页第 127 行把快照流程编排算在 `provider`。
- 代码：`ArchiveMaker.kt:364,421` 用当前时间写入清单的 `makeTime`，目录名是 `yyyyMMdd_HHmmss_SSS`。`storage.md:27-30,60` 已是这个布局：目录内有 `meta-info.json` 和各项 `.tar.zst`，清单是目录里的独立文件，不嵌进压缩包。排序和保留用的是 `metaInfo.makeTime`（`ArchiveManager.kt:243`、`RetentionPolicyExecutor.kt:185`）。创建、提交和恢复的编排类都在 `app`（同页第 43-49、73-77 行已经这么写）。
- 现象：按这一表找存档，会去包目录下找带连字符的单个 `.tar.zst`。存储页是布局的权威，系统页给出相反的文件名。编排归属在同一页前后两套说法。
- 复发机制：存储页在 2026-11-07 重写过布局，系统页的元数据表留着更早的平铺文件名。
- 关联：对应 [r06-5](../2026-11-06-architecture/r06-docs-drift.md) 改存储页时没有改到的系统页表格。不是把 r06-5 再开一遍。

**方案**

- 时间戳一行改为：目录名 `yyyyMMdd_HHmmss_SSS` 是制作时的本地时间，清单字段 `makeTime` 是毫秒时间戳，界面和保留策略读清单。内容项一行改为目录里的 `meta-info.json`。
- 涉及模块表里，流程编排只留在 `app` 那一行；`provider` 一行只保留 Root 服务调用。

**落地**（agent:docs-reviewer，2026-11-13）：`docs/systems/snapshot/INDEX.md` 的元数据表改为目录名加清单 `makeTime`，内容项改为目录里的 `meta-info.json`；`provider` 一行只留 Root 服务调用。
