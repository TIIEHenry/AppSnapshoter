package tiiehenry.android.app.snapshot.main.settings.about

import android.content.Context
import androidx.annotation.DrawableRes
import tiiehenry.android.app.snapshot.R

internal enum class AboutTrailing { None, Open, Mail, Copy, Qr, Chevron }

internal data class AboutRowModel(
    val kind: AboutRowStyle,
    val title: String,
    val subtitle: String?,
    val trailing: AboutTrailing,
    val contentDescription: String,
    val enabled: Boolean,
)

internal object AboutText {

    fun row(context: Context, item: AboutItem): AboutRowModel {
        val value = value(context, item)
        return when (item.style) {
            AboutRowStyle.Headline -> AboutRowModel(
                kind = item.style,
                title = value,
                subtitle = null,
                trailing = AboutTrailing.None,
                contentDescription = value,
                enabled = false,
            )
            AboutRowStyle.Note -> AboutRowModel(
                kind = item.style,
                title = value,
                subtitle = null,
                trailing = AboutTrailing.None,
                contentDescription = value,
                enabled = false,
            )
            AboutRowStyle.Action -> {
                val label = label(context, item)
                AboutRowModel(
                    kind = item.style,
                    title = label,
                    subtitle = value.ifBlank { null },
                    trailing = trailing(item.action),
                    contentDescription = description(context, item, label, value),
                    enabled = item.action != AboutAction.None,
                )
            }
        }
    }

    fun attribution(context: Context, item: Attribution): AboutRowModel {
        val meta = context.getString(R.string.about_attribution_meta, item.author, item.license)
        return AboutRowModel(
            kind = AboutRowStyle.Action,
            title = item.name,
            subtitle = meta,
            trailing = AboutTrailing.None,
            contentDescription = context.getString(R.string.about_row_cd, item.name, meta),
            enabled = false,
        )
    }

    fun value(context: Context, item: AboutItem): String = when (item.id) {
        "bio" -> context.getString(R.string.about_developer_bio)
        "attributions" -> context.getString(R.string.about_attributions_value)
        else -> item.value
    }

    private fun label(context: Context, item: AboutItem): String = when (item.id) {
        "email" -> context.getString(R.string.about_email)
        "coolapk" -> context.getString(R.string.about_coolapk)
        "wechat" -> context.getString(R.string.about_wechat)
        "wechat_qr" -> context.getString(R.string.about_wechat_qr)
        "qq_group" -> context.getString(R.string.about_qq_group)
        "telegram" -> context.getString(R.string.about_telegram)
        "qq_channel" -> context.getString(R.string.about_qq_channel)
        "qq_channel_qr" -> context.getString(R.string.about_qq_channel_qr)
        "source" -> context.getString(R.string.about_source)
        "license" -> context.getString(R.string.about_license_label)
        "attributions" -> context.getString(R.string.about_attributions)
        else -> error("No label for ${item.id}")
    }

    private fun description(context: Context, item: AboutItem, label: String, value: String): String =
        when (item.action) {
            AboutAction.Url -> context.getString(R.string.about_row_link_cd, label, value)
            AboutAction.Mail -> context.getString(R.string.about_row_mail_cd, label, value)
            AboutAction.Copy -> context.getString(R.string.about_row_copy_cd, label, value)
            AboutAction.Qr -> context.getString(R.string.about_row_qr_cd, label)
            AboutAction.JoinGroup -> context.getString(R.string.about_row_join_cd, label, value)
            AboutAction.SubPage -> context.getString(R.string.about_row_page_cd, label, value)
            AboutAction.None -> context.getString(R.string.about_row_cd, label, value)
        }

    private fun trailing(action: AboutAction): AboutTrailing = when (action) {
        AboutAction.None -> AboutTrailing.None
        AboutAction.Mail -> AboutTrailing.Mail
        AboutAction.Url, AboutAction.JoinGroup -> AboutTrailing.Open
        AboutAction.Copy -> AboutTrailing.Copy
        AboutAction.Qr -> AboutTrailing.Qr
        AboutAction.SubPage -> AboutTrailing.Chevron
    }

    @DrawableRes
    fun trailingIcon(trailing: AboutTrailing): Int = when (trailing) {
        AboutTrailing.None -> 0
        AboutTrailing.Open -> R.drawable.ic_about_open
        AboutTrailing.Mail -> R.drawable.ic_about_mail
        AboutTrailing.Copy -> R.drawable.ic_about_copy
        AboutTrailing.Qr -> R.drawable.ic_about_qr
        AboutTrailing.Chevron -> R.drawable.ic_about_chevron
    }
}
