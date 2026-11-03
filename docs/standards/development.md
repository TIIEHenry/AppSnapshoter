# 开发规范

范围：本仓库的修改、验证和文档维护。状态：当前有效。

硬规则以 [AGENTS.md](../../AGENTS.md) 为准。本页说明怎样验证、怎样记录，不把界面尺寸和调用顺序再写一遍。

## 修改与验证

修改前先写清目标、适用约束、实现位置和验证方式。小修复可以沿用已有计划或提交记录。新的用户可见行为、跨模块契约、数据或权限边界，要有对应的需求和设计。

命令和运行目录只登记在 `docs/wiki.json` 的 `verify` 里。统一入口：

```bash
python3 scripts/wiki/wiki.py verify --root .
```

任一登记命令退出码不为 0 就是失败。

| 改动范围 | 通过条件 |
|---|---|
| 只改文档 | `verify` 输出中的 `check` 退出码为 0 |
| Kotlin、Java 或原生代码 | `verify` 输出中的 `check` 与 `unit-tests` 退出码都为 0 |
| 需要真机的行为 | 另外运行 `./gradlew connectedAndroidTest`；这条不在 `verify` 里，因为没有设备时无法执行 |

已知失败要写明命令、复现方式和退出条件。暂不处理时写进对应计划或 `dev/inbox/`。

## 协作

只暂存本次工作相关的文件。不要为了干净的工作区还原其他人或其他 Agent 的未提交改动。两边都改过的文件做三方合并。

## 文档

当前知识原位更新，普通修订交给 Git。整篇不再承担当前职责，或一项工作已经结束时，用 `archive` 命令归档到根 `archive/`。

路线图写方向和顺序，计划写步骤和验收，决策记录写取舍。三处不互相复制执行流水。

状态行、需求条目和审查问题的格式以 `scripts/wiki/formats.md` 为准。2026-06 那版强制 frontmatter 的规范已经停用，见 [DOCS-SPEC.md](../../archive/docs/DOCS-SPEC.md)。[决策模板](../templates/decision-template.md)、[计划模板](../templates/plan-template.md) 和 [功能设计模板](../templates/feature-template.md) 只作旧格式参考。新文档按状态行写，文件名用主题，不申请全局序号。

同一主题有多篇时，先看 [现行权威表](../current-sources.md)。

用户能感知的行为变化写进根目录的变更记录（本仓库若还没有 `CHANGELOG.md`，发布流程建立时再加，不在这里预写空文件）。

计划里的验证记录用 `verify` 的输出，不手写命令结果和哈希。

## 提交检查

每个 clone 执行一次：

```bash
git config core.hooksPath scripts/wiki/hooks
```

`doctor` 能看出当前副本的钩子是否已启用。没有启用时，提交不会自动跑 `check --staged` 和 `remind --staged`。
