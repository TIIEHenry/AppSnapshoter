package tiiehenry.android.app.snapshot.main.settings.about

/**
 * 关于页的唯一渠道来源。文案标签在 strings.xml，这里只放不随语言变的值和顺序。
 * QQ 群号留空时社区组不放群聊行。网页加群需要分享链接，未配置时不生成网页目标。
 */
object AboutContent {

    const val developerName = "Clarence Henry"
    const val email = "anyvoid@qq.com"
    const val coolapkUrl = "https://www.coolapk.com/u/469700"
    const val coolapkDisplay = "coolapk.com/u/469700"
    const val wechatAccount = "超越观"
    const val telegramUrl = "https://t.me/universesoftware"
    const val telegramDisplay = "t.me/universesoftware"
    const val qqChannel = "pd72903491"
    const val sourceUrl = "https://github.com/TIIEHenry/AppSnapshoter"
    const val sourceDisplay = "github.com/TIIEHenry/AppSnapshoter"
    const val licenseName = "GPL-3.0"

    const val qqGroupNumber = ""
    const val qqGroupWebUrl = ""

    fun versionText(versionName: String, versionCode: Int): String =
        "v$versionName (Build $versionCode)"

    fun developer(): List<AboutItem> = listOf(
        AboutItem("name", AboutRowStyle.Headline, AboutAction.None, developerName),
        AboutItem("bio", AboutRowStyle.Note, AboutAction.None),
        AboutItem("email", AboutRowStyle.Action, AboutAction.Mail, email, "mailto:$email"),
        AboutItem("coolapk", AboutRowStyle.Action, AboutAction.Url, coolapkDisplay, coolapkUrl),
        AboutItem("wechat", AboutRowStyle.Action, AboutAction.Copy, wechatAccount),
        AboutItem("wechat_qr", AboutRowStyle.Action, AboutAction.Qr, target = wechatAccount, qr = AboutQr.Wechat),
    )

    fun community(): List<AboutItem> = communityItems(qqGroupNumber)

    fun communityItems(groupNumber: String): List<AboutItem> = buildList {
        val group = groupNumber.trim()
        if (group.isNotEmpty()) {
            add(AboutItem("qq_group", AboutRowStyle.Action, AboutAction.JoinGroup, group, group))
        }
        add(AboutItem("telegram", AboutRowStyle.Action, AboutAction.Url, telegramDisplay, telegramUrl))
        add(AboutItem("qq_channel", AboutRowStyle.Action, AboutAction.Copy, qqChannel))
        add(
            AboutItem(
                "qq_channel_qr",
                AboutRowStyle.Action,
                AboutAction.Qr,
                target = qqChannel,
                qr = AboutQr.QqChannel,
            )
        )
    }

    fun appInfo(): List<AboutItem> = listOf(
        AboutItem("source", AboutRowStyle.Action, AboutAction.Url, sourceDisplay, sourceUrl),
        AboutItem("license", AboutRowStyle.Action, AboutAction.None, licenseName),
        AboutItem("attributions", AboutRowStyle.Action, AboutAction.SubPage),
    )

    val attributions: List<Attribution> = listOf(
        Attribution("libsu", "topjohnwu", "Apache-2.0"),
        Attribution("MMKV", "Tencent", "BSD-3-Clause"),
        Attribution("FastJSON2", "Alibaba", "Apache-2.0"),
        Attribution("Glide", "bumptech", "BSD-2-Clause"),
        Attribution("Kotlin Coroutines", "JetBrains", "Apache-2.0"),
        Attribution("AndroidX", "Google", "Apache-2.0"),
        Attribution("Material Components", "Google", "Apache-2.0"),
        Attribution("GNU Tar", "FSF", "GPL-3.0"),
        Attribution("Zstandard", "Facebook", "BSD-3-Clause"),
    ).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    fun joinGroupTargets(groupNumber: String, webUrl: String = qqGroupWebUrl): List<String> {
        val number = groupNumber.trim()
        require(number.isNotEmpty() && number.all(Char::isDigit)) {
            "QQ group number must be digits"
        }
        val targets = mutableListOf(
            "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$number&card_type=group&source=qrcode",
            "mqq://card/show_pslcard?src_type=internal&version=1&uin=$number&card_type=group&source=qrcode",
        )
        if (webUrl.isNotEmpty()) {
            require(webUrl.startsWith("https://")) { "QQ group web url must be https" }
            targets += webUrl
        }
        return targets
    }
}

enum class AboutRowStyle { Headline, Note, Action }

enum class AboutAction { None, Mail, Url, Copy, JoinGroup, Qr, SubPage }

enum class AboutQr { Wechat, QqChannel }

data class AboutItem(
    val id: String,
    val style: AboutRowStyle,
    val action: AboutAction,
    val value: String = "",
    val target: String = "",
    val qr: AboutQr? = null,
)

data class Attribution(
    val name: String,
    val author: String,
    val license: String,
)
