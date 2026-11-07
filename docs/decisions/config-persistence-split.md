# 配置持久化分工：MMKV 只存本机状态，可同步的配置用 JSON 文件

状态：当前有效。范围：哪些配置放 MMKV、哪些放快照目录里的 JSON 文件，以及新增配置时怎么选。决策：用户 2026-11-07 在对话中同意；记录：agent:spec-writer，2026-11-07。

对应需求：无。本篇修订设计原则的表述，使它与已有代码一致，不改变行为。

来源：[r06-5](../../dev/reviews/2026-11-06-architecture/r06-docs-drift.md)。被本篇修订的原则见「推翻的决定」。

## 背景

`DESIGN.md`「配置简单，存储透明」原来写「MMKV 作为唯一配置持久化」。代码早已不是这样：

- 分组的快照项、排除和快照后动作写在分组目录下的 `items.json`、`excludes.json`、`action.json`（`GroupConfig.kt`、`ConfigFiles.java`），分组本身的名称、用户和成员模式写在 `group.json`。
- 应用配置写在快照根的 `app_configs/{packageName@userId}/`（`AppConfig.kt`），额外项目另有 `extra.json`。
- 分组集写 `groupset.json`。
- MMKV 只剩本机状态：默认实例存分组登记表、顶层顺序、时间线筛选和待解除挂起的应用；`group:{id}` 只存 `rootPath`；`groupset:{id}` 存 `rootPath`、折叠状态和颜色；`external_instance_access` 存对外服务开关、同意名单和 MCP 令牌哈希。

README 要求用户把整个快照根交给 Syncthing 同步。放在快照目录里的 JSON 随快照一起到新设备，MMKV 在应用私有目录，不同步。原则页那句话会让人以为分组配置换设备就丢，也会让人拒绝或误判已经存在的 JSON 配置文件。各实例的键和文件布局以 [存储策略](../architecture/cross-cutting/storage.md) 为准。

## 决定

配置按「是否应当跟着快照走」分两类：

1. **可同步的配置放快照目录里的 JSON 文件。** 判断标准：换一台设备、同步过快照之后，用户期望这项设置还在，并且它描述的是快照内容本身（备份哪些项、排除什么、快照后做什么、分组叫什么、属于哪个用户）。这类配置和快照放在同一棵目录下，用户能直接查看和同步。
2. **本机状态放 MMKV。** 判断标准：它只对这台设备成立，或者同步过去反而有害。包括本机登记了哪些分组和分组集、自定义 `rootPath`（路径因设备而异）、界面状态（顺序、折叠、时间线筛选）、恢复过程中的临时记账（待解除挂起），以及对外服务的同意名单与令牌哈希（授权不能经同步对端扩散）。
3. 新增配置时按上面两条选位置，并同步改 [存储策略](../architecture/cross-cutting/storage.md) 的布局树、配置文件表或 MMKV 实例表。同一项设置不在两处各存一份；确实需要本机缓存时，以 JSON 为准，MMKV 只作缓存，读到 JSON 时覆盖缓存。

快照目录里的 JSON 是不可信输入：同步对端和持有全部文件访问权的本地应用都能改写它。读取 JSON 配置的代码要按 [安全策略](../architecture/cross-cutting/security.md) 和 [额外项目的路径允许域](extra-item-restore-target.md) 处理越界值，不能因为「这是配置」就信任它。

## 推翻的决定

- `DESIGN.md`「MMKV 作为唯一配置持久化（快、简单、可靠）」。保留它的目标（配置简单、不引入数据库），改为两类分工。原句从未与「快照文件平铺、支持 Syncthing 透明同步」同时成立：配置若只在 MMKV，同步过去的快照就没有对应的快照项和排除设置。

## 拒绝的方案

- 全部回到 MMKV，按原则改代码。分组配置会在换设备后丢失，用户得在每台设备上重新设一遍快照项和排除；这和「存储透明」「支持 Syncthing」直接冲突。
- 全部改成 JSON 文件，连本机状态也写进快照目录。自定义 `rootPath` 在另一台设备上未必存在，同意名单和令牌哈希经同步扩散等于把授权交给对端，界面顺序和折叠状态会在两台设备之间来回覆盖。
- 引入数据库统一存放。与「不使用数据库」的原则相悖，也不解决同步问题。

## 影响

- 不改代码、存储格式或 AIDL。旧快照和旧配置不受影响。
- 现行文档：`DESIGN.md` 第 3 条改为本篇的表述；[存储策略](../architecture/cross-cutting/storage.md) 已按这一分工写，是布局和键名的唯一权威；[现行权威表](../current-sources.md)「存储布局与配置持久化」一行指向它。
- 已知不一致：分组集颜色同时写在 `groupset.json` 和 `groupset:` 的 MMKV 里，MMKV 已有值时不再读 JSON，外部修改不生效。这违反第 3 条「以 JSON 为准」，由 [r05-5](../../dev/reviews/2026-11-06-project/r05-config-group.md) 跟踪。

## 现行入口

- [设计哲学](../../DESIGN.md)
- [存储策略](../architecture/cross-cutting/storage.md)
- [配置系统](../systems/config/INDEX.md)
