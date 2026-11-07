# 快照清单的格式版本与原子更新

状态：当前有效。范围：已提交快照的 `meta-info.json` 怎样改写，`formatVersion` 的含义，以及读到更高版本清单时的处理。决策：用户 2026-11-07 在对话中同意本轮修改需求与决策；记录：agent:storage-fixer，2026-11-07。

对应需求：AS-29。

来源：[r05-2](../../dev/reviews/2026-11-06-architecture/r05-snapshot-domain.md)（锁定切换在界面里就地非原子重写清单）、[r10-2](../../dev/reviews/2026-11-06-architecture/r10-fix-archive.md)（旧版本整份重写新清单，丢掉 `apkDigest` 等字段）。

## 背景

快照提交后，清单里只有一个用户可改的字段 `locked`。原来的锁定切换在 `ArchiveItemAdapter` 里改内存中的 `MetaInfo`，再用 fastjson 把整个对象写回 `meta-info.json`：直接覆盖原文件，没有临时文件。写到一半失败或进程被杀，清单就被截断，这份存档会从存档页、时间线和保留策略里同时消失。整份序列化还有第二个问题：fastjson 只写 Java 类里有的字段。2026-11 加进清单的 `apkDigest`、`ssaidState`、`permissionsState`，在旧版本上锁定一次就会被抹掉，共享 APK 的引用随之退回 `{size}`。

快照目录经 Syncthing 在多台设备间同步，设备上的应用版本不一定相同。今天的新版本，明天就是别人眼里的旧版本，所以要在本版本就定下规则：以后的版本往清单里加字段或改语义时，本版本该怎么对待它。

`IFileSystem.move` 在目标已存在时返回 false，不能一步替换文件；Root 侧和 `api` 接口本轮不改。

## 决定

1. **清单带格式版本。** 新写的清单（`MetaInfoHelper.writePendingMetaInfo`）带 `formatVersion`，当前值是 `SnapshotManifests.FORMAT_VERSION = 1`；没有这个字段的旧清单视为 0。以后改变已有字段语义，或加入旧版本改写时必须一起维护的字段，就把版本加一。只新增可以被旧版本忽略的字段时不必加。
2. **更高版本的清单只读不写。** 本版本读到 `formatVersion` 高于自己的清单时，照常加载、恢复，但任何改写（目前只有锁定切换）都拒绝，返回 `ManifestUpdate.NewerFormat`，界面提示「这份快照由更新版本的应用创建，升级本应用后才能修改」。
3. **改写只改目标字段。** 对版本不高于自己的清单，改写读出原始 JSON 对象，只改目标键（锁定只改 `locked`），其余键原样写回，包括本版本不认识的键；不再经 `MetaInfo` 整份序列化。
4. **改写经一个入口，并且原子。** 提交后的清单只能经 `SnapshotManifests.update`（锁定用 `setLocked`）改写，调用方持包级锁；界面只调 `ArchiveManager.setArchiveLocked`。步骤：写同目录的 `meta-info.json.tmp` 并读回逐字节比对，把 `meta-info.json` 改名为 `meta-info.json.bak`，把临时文件改名为 `meta-info.json`，删除备份。第二次改名失败时把备份放回。进程死在两次改名之间，会留下只有备份的目录：加载时读备份照常列出，清扫入口或下一次改写调用 `SnapshotManifests.recover` 把它放回。`MetaInfoHelper.writeToArchive` 删除。
5. 加载时清单存在但解析失败，存档表标记为不完整（`archivesComplete = false`），不再当成「有意跳过」。

### 为什么选「只读不写」，而不是「只改已知字段并保留未知字段」

第 3 条已经保证本版本改写时不丢未知字段，所以问题只剩：读到更高版本时，要不要照样改。选择不改，理由是：

- 保留未知字段只能保证字段不丢，不能保证它们之间仍然一致。新版本可能把 `locked` 挪到别处、给清单加整体校验值，或者加入「改 `locked` 时必须同时改」的字段。旧版本不知道这些约束，改一个已知字段就可能造出新版本认为损坏的清单，而且这份清单会被同步到所有设备。
- 拒绝写的代价是混跑新旧版本时，旧设备不能锁定新快照，而且提示会直接告诉用户原因。这和现有的「共享目录的设备要一起升级」要求一致，不丢数据。
- 规则简单：旧版本只需要比较一个整数，不用理解新格式。

## 推翻的决定

- 锁定状态由界面适配器直接写清单（`ArchiveItemAdapter.toggleArchiveLock` 调 `MetaInfoHelper.writeToArchive`）。改为第 4 条的领域入口。

## 拒绝的方案

- **把锁定状态挪出清单，改成快照目录里的标记文件。** 清单就不再有提交后的改写。但旧版本只看清单里的 `locked`，看不到标记文件：新设备上锁定的快照，在旧设备上会被保留策略删掉，删除再经同步传回所有设备。为了不丢数据，锁定必须留在旧版本也读得到的位置。
- **读到更高版本时只改已知字段并保留未知字段。** 理由见上一节。
- **经 Root 服务新增一个能覆盖目标的原子替换接口。** 能去掉两次改名之间的窗口，但要改 `api`、`provider` 和所有 `IFileSystem` 实现；现有窗口由加载读备份和 `recover` 兜住，本轮不做。
- **给 `MetaInfo` 加一个保存未知字段的 Map 再整份写回。** 能保留字段，但仍然是整份重写，每个新调用方都要记得带上这张表；直接改 JSON 对象更难用错。

## 影响

- 存储格式：清单新增顶层字段 `formatVersion`；更新过程中快照目录里会短暂出现 `meta-info.json.tmp`、`meta-info.json.bak`。旧版本读新清单会忽略 `formatVersion`，不受影响。
- 本版本以前的旧版本不认识 `formatVersion`，仍会整份重写并丢字段，这一点改不了；多设备仍要一起升级，见 [快照系统](../systems/snapshot/INDEX.md) 的多设备说明。从本版本起，后续版本加字段时，本版本不会再抹掉它们。
- 读到更高版本的清单时，本版本仍会加载和恢复这份快照，只拒绝改写。恢复是否也应拒绝，留给真正提高版本号的那次改动决定。
- 包目录里的半成品清扫见 [存储策略](../architecture/cross-cutting/storage.md) 与 AS-30，和本篇共用 `SnapshotManifests.recover`。

## 现行入口

- 代码：`app/.../archive/SnapshotManifests.kt`、`ArchiveManager.setArchiveLocked`、`MetaInfoHelper.writePendingMetaInfo`
- [存储策略](../architecture/cross-cutting/storage.md)
- [快照系统](../systems/snapshot/INDEX.md)
- 需求 AS-29：[快照安全需求](../requirements/snapshot-safety.md)
