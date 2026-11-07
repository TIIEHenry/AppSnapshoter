package tiiehenry.android.app.snapshot.external

import android.os.Handler
import android.os.Looper
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.IItemProgressDialog

/**
 * Progress of a confirmed external switch. The restore outlives the confirm page,
 * so the page attaches its dialog here and a recreated page reattaches; the
 * latest text is replayed on attach. State is only touched on the main thread.
 */
class RestoreProgress(private var message: String) : IItemProgressDialog {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var status = ""
    private var progress = 0
    private var item = ""
    private var finished = false
    private var target: IItemProgressDialog? = null
    private var onFinish: (() -> Unit)? = null

    /** [onFinish] runs once the restore ends, immediately if it already has. */
    fun attach(dialog: IItemProgressDialog, onFinish: () -> Unit) = onMain {
        target = dialog
        this.onFinish = onFinish
        dialog.setItemMessage(message)
        dialog.setItemStatus(status)
        dialog.setItemProgress(progress)
        dialog.setCurrentItem(item)
        dialog.showItem()
        if (finished) close()
    }

    fun detach(dialog: IItemProgressDialog) = onMain {
        if (target === dialog) {
            target = null
            onFinish = null
        }
    }

    internal fun finish(afterClose: () -> Unit) = onMain {
        finished = true
        close()
        afterClose()
    }

    private fun close() {
        val dialog = target
        val callback = onFinish
        target = null
        onFinish = null
        dialog?.dismissItem()
        callback?.invoke()
    }

    override fun setItemMessage(message: String) = onMain {
        this.message = message
        target?.setItemMessage(message)
    }

    override fun setItemStatus(message: String) = onMain {
        status = message
        target?.setItemStatus(message)
    }

    override fun setItemProgress(progress: Int) = onMain {
        this.progress = progress
        target?.setItemProgress(progress)
    }

    override fun setCurrentItem(item: String) = onMain {
        this.item = item
        target?.setCurrentItem(item)
    }

    override fun showItem() {}

    override fun post(runnable: Runnable) {
        main.post(runnable)
    }

    override fun dismissItem() {}

    override fun setItemException(e: Exception) = onMain {
        target?.setItemException(e)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }
}
