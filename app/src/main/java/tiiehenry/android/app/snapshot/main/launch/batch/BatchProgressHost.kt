package tiiehenry.android.app.snapshot.main.launch.batch

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.databinding.ItemErrorAppBinding
import tiiehenry.android.app.snapshot.databinding.ItemSuccessAppBinding
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.GroupItemsProgressDialog
import tiiehenry.android.app.snapshot.ui.loadAppIcon

/**
 * Shows [BatchProgressStore] as the batch progress dialog of [activity]. Collects only while the
 * Activity is started, so a result that finished in the background appears on return; closing the
 * result consumes it. Destroying the Activity drops the dialog without consuming it, and the next
 * Activity shows it again.
 */
class BatchProgressHost(
    private val activity: AppCompatActivity,
    private val store: BatchProgressStore = BatchProgressCenter.store,
) : DefaultLifecycleObserver {
    private var dialog: GroupItemsProgressDialog? = null
    private var dialogId = 0L

    fun attach() {
        activity.lifecycle.addObserver(this)
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                store.state.collect { render(it) }
            }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        close()
    }

    private fun render(state: BatchProgressState?) {
        if (state == null) {
            close()
            return
        }
        val shown = dialog?.takeIf { dialogId == state.id } ?: open(state.id)
        shown.setTotalProgress(state.total)
        shown.setProgress(state.position)
        val finished = state.finished
        when {
            finished != null -> {
                val seconds = finished.elapsedMs / 1000
                val time = if (seconds < 60) {
                    activity.getString(R.string.timeline_batch_time_seconds, seconds)
                } else {
                    activity.getString(R.string.timeline_batch_time_minutes, seconds / 60, seconds % 60)
                }
                shown.setLabel(
                    activity.getString(
                        if (finished.cancelled) R.string.timeline_batch_cancelled else R.string.timeline_batch_finished
                    )
                )
                shown.setCurrentItem(activity.getString(R.string.timeline_batch_total_time, time))
                shown.setItemMessage(activity.getString(R.string.timeline_batch_success_count, state.succeeded.size))
                shown.setItemStatus(activity.getString(R.string.timeline_batch_fail_count, state.failed.size))
                shown.setPackageName("")
                shown.setFinishButtonAsClose { shown.dismiss() }
            }
            else -> {
                shown.setLabel(
                    if (state.stopRequested) activity.getString(R.string.timeline_batch_cancelled) else state.label
                )
                shown.setPackageName(state.packageName)
                shown.setCurrentItem(state.currentItem)
                if (state.stopRequested) shown.setFinishButtonAsForceCancel { store.requestStop(state.id) }
            }
        }
    }

    private fun open(id: Long): GroupItemsProgressDialog {
        close()
        val created = GroupItemsProgressDialog(activity)
        created.setOnCancelListener { store.requestStop(id) }
        created.setOnFailListener {
            val failed = rowsOf(id) { it.failed }
            if (failed.isNotEmpty()) showFailed(failed)
            else Toast.makeText(activity, R.string.timeline_batch_no_errors, Toast.LENGTH_SHORT).show()
        }
        created.setOnSuccessListener {
            val succeeded = rowsOf(id) { it.succeeded }
            if (succeeded.isNotEmpty()) showSucceeded(succeeded)
            else Toast.makeText(activity, R.string.timeline_batch_no_success, Toast.LENGTH_SHORT).show()
        }
        created.setOnDismissListener { store.consume(id) }
        created.show()
        dialog = created
        dialogId = id
        return created
    }

    private fun close() {
        dialog?.let {
            it.setOnDismissListener(null)
            it.dismissItemQuietly()
        }
        dialog = null
    }

    private fun GroupItemsProgressDialog.dismissItemQuietly() {
        try {
            dismiss()
        } catch (_: Exception) {
        }
    }

    private fun rowsOf(id: Long, pick: (BatchProgressState) -> List<BatchResultRow>): List<BatchResultRow> =
        store.state.value?.takeIf { it.id == id }?.let(pick).orEmpty()

    private fun showFailed(rows: List<BatchResultRow>) {
        val adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val binding = convertView?.let(ItemErrorAppBinding::bind)
                    ?: ItemErrorAppBinding.inflate(LayoutInflater.from(activity), parent, false)
                val row = rows[position]
                loadIcon(row, binding.appIcon)
                binding.appLabel.text = row.label
                binding.packageName.text = row.error?.message ?: row.detail
                binding.errorIcon.setOnClickListener {
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(activity.getString(R.string.timeline_batch_error_detail_title, row.label))
                        .setMessage(row.error?.toString() ?: row.detail)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
                return binding.root
            }
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.timeline_batch_error_title, rows.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showSucceeded(rows: List<BatchResultRow>) {
        val adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val binding = ItemSuccessAppBinding.inflate(LayoutInflater.from(activity), parent, false)
                val row = rows[position]
                loadIcon(row, binding.appIcon)
                binding.appLabel.text = row.label
                binding.packageName.text = row.packageName
                binding.successInfo.text = row.detail
                return binding.root
            }
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.timeline_batch_success_title, rows.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun loadIcon(row: BatchResultRow, view: ImageView) {
        val app = row.app
        if (app == null) view.setImageResource(android.R.drawable.sym_def_app_icon) else view.loadAppIcon(app.appInfo)
    }
}
