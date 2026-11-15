package tiiehenry.android.app.snapshot.external

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.group.ArchivedApp
import java.util.concurrent.ConcurrentHashMap

object InstanceConfirmations {
    data class Pending(
        val caller: CallerId,
        val packageName: String,
        val userId: Int,
        val groupId: String,
        val instanceId: String,
        val instanceName: String,
        val account: String,
        val externalId: String,
        val card: ArchivedApp,
        val createdAt: Long = System.currentTimeMillis(),
    )

    private val pending = ConcurrentHashMap<String, Pending>()
    private val restoring = ConcurrentHashMap<String, RestoreProgress>()
    private val lock = Any()

    /** Keep confirmation prompts bounded so an external caller cannot exhaust memory. */
    private const val MAX_PENDING = 16
    internal const val PENDING_TTL_MS = 10 * 60 * 1000L

    /** @return false when the bounded prompt queue is full. */
    fun put(context: Context, id: String, item: Pending): Boolean =
        putAt(id, item, System.currentTimeMillis()) { expired -> runCatching { dismiss(context, expired) } }

    internal fun putAt(id: String, item: Pending, now: Long, onExpired: (String) -> Unit): Boolean {
        // Size check and insertion must be atomic; two callers can otherwise
        // both observe a free slot and exceed the bound.
        synchronized(lock) {
            prune(now, onExpired)
            if (pending.size >= MAX_PENDING) return false
            pending[id] = item
            return true
        }
    }

    fun peek(id: String, now: Long = System.currentTimeMillis()): Pending? {
        val item = pending[id] ?: return null
        if (expired(item, now)) {
            if (pending.remove(id, item)) {
                // Do not leave the caller polling a prompt that can no longer be confirmed.
                InstanceGateway.complete(id, "error", "", ExternalAccess.CANCELLED)
            }
            return null
        }
        return item
    }

    fun take(id: String): Pending? = pending.remove(id)

    fun cancel(id: String, state: String, message: String, code: String) {
        if (take(id) == null) return
        InstanceGateway.complete(id, state, message, code)
    }

    private fun expired(item: Pending, now: Long): Boolean = now - item.createdAt > PENDING_TTL_MS

    private fun prune(now: Long, onExpired: (String) -> Unit) {
        pending.entries.removeIf { (id, item) ->
            if (!expired(item, now)) return@removeIf false
            onExpired(id)
            InstanceGateway.complete(id, "error", "", ExternalAccess.CANCELLED)
            true
        }
    }

    /**
     * Marks a confirmed switch as running and keeps its progress reachable by id,
     * so a confirm page recreated mid-restore can show it again.
     */
    fun beginRestore(id: String, message: String): RestoreProgress {
        val progress = RestoreProgress(message)
        restoring[id] = progress
        InstanceGateway.complete(id, "running", "", ExternalAccess.RUNNING)
        return progress
    }

    fun restoring(id: String): RestoreProgress? = restoring[id]

    /** Call after the operation result is recorded; any attached page closes on the main thread. */
    fun endRestore(id: String) {
        val progress = restoring[id] ?: return
        progress.finish { restoring.remove(id, progress) }
    }

    /** @return true when at least one prompt (notification or activity) was shown. */
    fun ask(context: Context, id: String, instanceName: String, account: String, packageName: String): Boolean {
        val appContext = context.applicationContext
        val intent = Intent(appContext, InstanceConfirmActivity::class.java)
            .setData(Uri.parse(confirmData(id)))
            .putExtra(EXTRA_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = runCatching {
            PendingIntent.getActivity(appContext, id.hashCode(), intent, flags)
        }.getOrNull()
        ensureChannel(appContext)
        val who = if (account.isEmpty()) instanceName else "$instanceName · $account"
        val notification = NotificationCompat.Builder(appContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(appContext.getString(R.string.instance_confirm_title))
            .setContentText(appContext.getString(R.string.instance_confirm_notification, who, packageName))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // notify() and a blocked background startActivity() both return normally,
        // so neither call's success says the user can actually see a prompt.
        var notified = false
        if (open != null && canNotify(appContext)) {
            try {
                NotificationManagerCompat.from(appContext).notify(id.hashCode(), notification)
                notified = true
            } catch (e: SecurityException) {
                // 通知权限在检查后被收回
            }
        }
        val visible = appVisible()
        var started = false
        if (notified || visible) {
            try {
                appContext.startActivity(intent)
                started = true
            } catch (e: Exception) {
                // 用户仍可点通知进入确认页
            }
        }
        val shown = promptReachable(notified, started, visible)
        if (!shown) {
            cancel(id, "error", "", ExternalAccess.FAILED)
        }
        return shown
    }

    /** A background activity start may be dropped without an error; only a visible app's start counts. */
    internal fun promptReachable(notified: Boolean, started: Boolean, appVisible: Boolean): Boolean =
        notified || (started && appVisible)

    /** Whether the confirm notification would reach the user: app notifications and its channel are on. */
    fun canNotify(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) return false
        val channel = appContext.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(CHANNEL)
            ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun appVisible(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun dismiss(context: Context, id: String) {
        NotificationManagerCompat.from(context.applicationContext).cancel(id.hashCode())
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.instance_confirm_title), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    const val EXTRA_ID = "confirmId"
    private const val CHANNEL = "instance_confirm"

    /**
     * 每个确认请求的 data。同一 id 结果不变，不同 id 结果不同，
     * 用来让启动 Intent 的过滤条件互不相同。确认页仍从 extra [EXTRA_ID] 读 id。
     */
    internal fun confirmData(id: String): String = "snapshot-instance-confirm://request/$id"
}
