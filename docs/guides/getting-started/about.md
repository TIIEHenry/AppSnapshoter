---
title: "关于页"
type: guide
status: active
updated: 2026-10-30
summary: "设置里的关于页：应用身份、开发者、社区、应用信息，引用开源为二级页"
---

# 关于页

路径是 **设置 → 关于**。关于页是竖屏 `AboutActivity`，沿用设置页的顶栏、灰底和 16dp 圆角白卡片。「引用开源」进入 `OpenSourceActivity`，不把依赖清单铺在关于页上。

顺序固定为：应用身份头 → 开发者 → 社区 → 应用信息。版本只展示，格式 `vX.Y.Z (Build N)`。本应用没有检查更新，设置里也不放这一项。

渠道值只写在 `AboutContent`。本应用没有 QQ 群号，社区组不显示群聊行。填上纯数字群号后才会出现；打开顺序是 `mqqapi://`、`mqq://`，仅当 `qqGroupWebUrl` 非空时再打开 https，全部失败后复制群号。公众号和 QQ 频道各两行：一行复制名称或频道号，下一行打开随包二维码。二维码和复制失败时的手动复制都走 `AboutValueDialog`，配置变更后弹窗还在；说明和二维码在中间滚动，关闭和复制留在底部。二维码来自 UniverseSoftware 的 `assets/qr/wechat.jpg` 与 `assets/qr/qq-channel.jpg`，打包为 `drawable-nodpi/about_qr_wechat.jpg`、`about_qr_qq_channel.jpg`。网页上的图换了，这里要一起换。

开源许可只显示名称 `GPL-3.0`。依赖按名称排序。

## 相关文件

| 文件 | 职责 |
|------|------|
| `main/settings/about/AboutContent.kt` | 唯一渠道来源：条目、顺序、链接、群号、依赖 |
| `main/settings/about/AboutText.kt` | 行文案、无障碍描述、尾部图标 |
| `main/settings/about/AboutActions.kt` | 邮件、外链、复制、加群、打开二维码弹窗、进入引用开源 |
| `main/settings/about/AboutValueDialog.kt` | 二维码和手动复制弹窗，随 Activity 保存 |
| `main/settings/about/AboutRows.kt` | 行内边距、按压前景、分隔线 |
| `main/settings/about/AboutChrome.kt` | 与设置页相同的顶栏和系统栏 inset |
| `main/settings/about/AboutActivity.kt` | 关于页 |
| `main/settings/about/OpenSourceActivity.kt` | 引用开源 |
| `res/layout/activity_about.xml` | 顶栏、`about_identity`、单个 `about_sections`。三个分组由 `addSection()` 灌入 `item_about_section.xml` |
| `res/layout/activity_open_source.xml` | 引用开源；`fillViewport=false`，白卡片只包住依赖行 |
| `res/layout/item_about_section.xml` | 分组标题和白卡片 |
| `res/layout/item_about_row.xml` | 单行：标题、值、尾部图标 |
| `res/layout/dialog_about_qr.xml` | 二维码弹窗 |
| `res/drawable/about_row_pressed.xml` | 按下与焦点的灰色遮罩 |
| `res/drawable-nodpi/about_qr_wechat.jpg` | 公众号二维码 |
| `res/drawable-nodpi/about_qr_qq_channel.jpg` | QQ 频道二维码 |
| `test/.../about/AboutContentTest.kt` | 顺序、空群号省略、加群链接、依赖排序 |
