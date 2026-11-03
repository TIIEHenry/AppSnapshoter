package tiiehenry.android.app.snapshot.main.settings.about

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.view.View
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import tiiehenry.android.app.snapshot.R

internal object AboutActions {

    fun perform(activity: Activity, anchor: View, item: AboutItem) {
        anchor.requestFocus()
        when (item.action) {
            AboutAction.None -> Unit
            AboutAction.Mail -> sendMail(activity, anchor, item.value)
            AboutAction.Url -> openUrl(activity, anchor, item.target, item.value)
            AboutAction.Copy -> copyWithFeedback(activity, anchor, item.value)
            AboutAction.Qr -> showQr(activity, anchor, item)
            AboutAction.JoinGroup -> joinGroup(activity, anchor, item.value)
            AboutAction.SubPage -> activity.startActivity(Intent(activity, OpenSourceActivity::class.java))
        }
    }

    private fun sendMail(activity: Activity, anchor: View, address: String) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$address"))
        if (!launch(activity, intent)) {
            failAndCopy(activity, anchor, address, R.string.about_mail_failed)
        }
    }

    private fun openUrl(activity: Activity, anchor: View, url: String, visibleValue: String) {
        if (!launch(activity, Intent(Intent.ACTION_VIEW, Uri.parse(url)))) {
            failAndCopy(activity, anchor, visibleValue.ifBlank { url }, R.string.about_link_failed)
        }
    }

    private fun joinGroup(activity: Activity, anchor: View, groupNumber: String) {
        val targets = try {
            AboutContent.joinGroupTargets(groupNumber)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
        val opened = targets.any { target ->
            launch(activity, Intent(Intent.ACTION_VIEW, Uri.parse(target)))
        }
        if (opened) return
        if (copyToClipboard(activity, groupNumber)) {
            toast(activity, activity.getString(R.string.about_join_group_manual, groupNumber))
        } else {
            toast(activity, R.string.about_copy_failed)
            showManualCopy(activity, anchor, groupNumber)
        }
    }

    private fun showQr(activity: Activity, anchor: View, item: AboutItem) {
        val qr = item.qr
        val value = item.target.ifBlank { item.value }
        val drawable = qr?.drawableRes()
        if (qr == null || drawable == null || !resourceExists(activity, drawable)) {
            copyWithFeedback(activity, anchor, value)
            return
        }
        showValueDialog(
            activity = activity,
            anchor = anchor,
            label = AboutText.row(activity, item).title,
            value = value,
            note = activity.getString(qr.noteRes()),
            imageRes = drawable,
        )
    }

    private fun copyWithFeedback(activity: Activity, anchor: View, value: String) {
        if (copyToClipboard(activity, value)) {
            toast(activity, R.string.about_copied)
        } else {
            toast(activity, R.string.about_copy_failed)
            showManualCopy(activity, anchor, value)
        }
    }

    private fun failAndCopy(activity: Activity, anchor: View, value: String, copiedMessage: Int) {
        if (copyToClipboard(activity, value)) {
            toast(activity, copiedMessage)
        } else {
            toast(activity, R.string.about_copy_failed)
            showManualCopy(activity, anchor, value)
        }
    }

    private fun showManualCopy(activity: Activity, anchor: View, value: String) {
        showValueDialog(
            activity = activity,
            anchor = anchor,
            label = "",
            value = value,
            note = activity.getString(R.string.about_copy_manual),
            imageRes = 0,
        )
    }

    private fun showValueDialog(
        activity: Activity,
        anchor: View,
        label: String,
        value: String,
        note: String,
        imageRes: Int,
    ) {
        val host = activity as? FragmentActivity ?: return
        if (host.isFinishing || host.supportFragmentManager.isStateSaved) return
        anchor.requestFocus()
        AboutValueDialog.show(host, label, value, note, imageRes)
    }

    private fun launch(activity: Activity, intent: Intent): Boolean =
        try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }

    internal fun copyToClipboard(context: Context, text: String): Boolean =
        try {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
            clipboard.setPrimaryClip(ClipData.newPlainText(text, text))
            true
        } catch (_: RuntimeException) {
            false
        }

    private fun resourceExists(context: Context, res: Int): Boolean =
        try {
            context.resources.getResourceName(res)
            true
        } catch (_: Resources.NotFoundException) {
            false
        }

    internal fun toast(context: Context, message: Int) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    internal fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    private fun AboutQr.drawableRes(): Int = when (this) {
        AboutQr.Wechat -> R.drawable.about_qr_wechat
        AboutQr.QqChannel -> R.drawable.about_qr_qq_channel
    }

    private fun AboutQr.noteRes(): Int = when (this) {
        AboutQr.Wechat -> R.string.about_qr_wechat_note
        AboutQr.QqChannel -> R.string.about_qr_qq_note
    }
}
