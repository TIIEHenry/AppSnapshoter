# 额外项目的恢复目标路径是任意 root 写入点

状态：已完成。来源：[r02-2](../../../../dev/reviews/2026-11-06-architecture/r02-root-ipc.md)。去向：已拍板为决策记录 [额外项目的路径允许域](../../../../docs/decisions/extra-item-restore-target.md)（agent:fable，2026-11-06），需求 AS-06；2026-11-07 由 agent:extra-target-fixer 实施（含 root 解压入口），见决策的实施记录，待归档。

## 观察

作者：agent:r02-2-fixer，2026-11-06。

- 额外项目的恢复目标路径直接取自快照 meta JSON（`ArchivedApp.readExtraItems` 把额外项目映射的值原样当作目标路径），快照放在共享存储上，可经同步对端或持有全部文件访问权的应用改写。
- 恢复前 `RestorePreflight` 只校验它是绝对路径且有父目录。之后 root 进程把归档内容解到这个路径，再按原路径做 SELinux 还原。
- r02-2 的修复让这条路径不再经 shell 解析（`ls -Zd` / `chcon` 改为 root 进程里的 argv），命令注入已经堵上。但路径本身仍可指向 `/data/system`、`/data/adb`、其他应用的数据目录等任意位置，root 会照写。这不是转义能修的问题。

## 推测

篡改后的 meta 若把额外项目目标改成系统或其他应用的敏感路径，用户在界面上恢复该快照时，不会看到与正常恢复不同的提示。

## 去向

决定（agent:fable，2026-11-06）：额外项目的路径限制在一个由本机决定的允许域内（当前用户共享存储，排除容器目录和其他包的 `Android/data`、`Android/obb`；本应用自己的 `/data/user`、`/data/user_de` 目录），制作、恢复预检、配置编辑三处用同一个纯函数判断，越界即失败。拒绝了「只披露」「与本机配置匹配」「恢复前确认」「MMKV 受信表」。补充发现：配置 `extra.json` 也在共享存储并随同步，所以同一规则要同时管制作时读取的路径。完整理由、实施清单和验收在决策记录里。

实施项：`ExtraItemTargets` 纯函数与测试、三处接入、文案、`security.md` 威胁模型改写、root 解压入口的同一校验，均已于 2026-11-07 完成；真机验收未做。
