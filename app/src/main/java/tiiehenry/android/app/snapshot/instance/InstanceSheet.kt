package tiiehenry.android.app.snapshot.instance

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.PopupWindow
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SingletonViewModelFactory
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.databinding.BottomSheetInstancesBinding
import tiiehenry.android.app.snapshot.databinding.DialogInstanceConfirmBinding
import tiiehenry.android.app.snapshot.databinding.DialogInstanceFormBinding
import tiiehenry.android.app.snapshot.databinding.ItemInstanceBinding
import tiiehenry.android.app.snapshot.databinding.PopupInstanceActionsBinding
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.ItemProgressDialog
import java.text.DateFormat
import java.util.Date

class InstanceSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetInstancesBinding? = null
    private val binding get() = _binding!!
    private val snapshotViewModel: SnapshotViewModel by activityViewModels {
        SingletonViewModelFactory(SnapshotApp.getViewModel())
    }
    private val rows = InstanceRowAdapter(
        onRestore = { instance -> confirmRestore(instance) },
        onUpdate = { instance -> confirmUpdate(instance) },
        onMore = { anchor, instance -> showMore(anchor, instance) },
    )
    private var running = false
    private var reloadGeneration = 0
    private var activeProgress: ItemProgressDialog? = null
    private var cardDialog: Dialog? = null
    private var actionPopup: PopupWindow? = null

    override fun getTheme(): Int = R.style.ThemeOverlay_AppSnapshot_BottomSheet

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetInstancesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.tvTitle.text = titleOf(findApp())
        binding.instanceList.layoutManager = LinearLayoutManager(requireContext())
        binding.instanceList.adapter = rows
        binding.btnCreate.setOnClickListener { showForm(null) }
        reload()
    }

    override fun onDestroyView() {
        actionPopup?.dismiss()
        actionPopup = null
        cardDialog?.dismiss()
        cardDialog = null
        activeProgress?.dismissItem()
        activeProgress = null
        _binding = null
        super.onDestroyView()
    }

    private fun syncActions() {
        val current = _binding ?: return
        current.btnCreate.isEnabled = !running
        rows.setActionsEnabled(!running)
    }

    private fun reload() {
        val generation = ++reloadGeneration
        val app = findApp()
        if (app == null) {
            syncActions()
            return
        }
        val packageDir = app.packageDir
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    InstanceCatalog(SnapshotApp.getInstance().fileSystem, packageDir).list()
                }
            }
            if (_binding == null || generation != reloadGeneration) return@launch
            result.fold(
                onSuccess = { instances ->
                    val empty = instances.isEmpty()
                    binding.tvHint.visibility = if (empty) View.VISIBLE else View.GONE
                    binding.tvEmpty.visibility = if (empty) View.VISIBLE else View.GONE
                    resizeList(instances.size)
                    rows.submit(instances, actionsEnabled = !running)
                },
                onFailure = {
                    if (isAdded) toast(getString(R.string.error_unknown))
                },
            )
            syncActions()
        }
    }

    private fun resizeList(count: Int) {
        val list = binding.instanceList
        val params = list.layoutParams ?: return
        if (count == 0) {
            params.height = 0
            list.layoutParams = params
            return
        }
        params.height = ViewGroup.LayoutParams.WRAP_CONTENT
        list.layoutParams = params
        list.post {
            if (_binding == null || rows.itemCount != count) return@post
            val max = (resources.displayMetrics.heightPixels * 0.55f).toInt()
            if (list.height > max) {
                list.layoutParams.height = max
                list.requestLayout()
            }
        }
    }

    private fun confirmRestore(instance: AppInstance) {
        if (running) return
        confirm(
            title = getString(R.string.instance_restore_title, instance.name),
            message = getString(R.string.instance_restore_message),
            action = getString(R.string.instance_restore),
            destructive = false,
        ) {
            // Restore can outlive this sheet. A cancelled restore still finishes
            // the write so the app is not left half-restored.
            runOp(
                progressMessage = getString(R.string.instance_progress_restore, instance.name),
                detached = true,
            ) { restore(instance.id) }
        }
    }

    private fun confirmUpdate(instance: AppInstance) {
        if (running) return
        confirm(
            title = getString(R.string.instance_update_title, instance.name),
            message = getString(R.string.instance_update_message),
            action = getString(R.string.instance_update),
            destructive = false,
        ) {
            runOp(getString(R.string.instance_progress_save)) { update(instance.id) }
        }
    }

    private fun showMore(anchor: View, instance: AppInstance) {
        if (running) return
        actionPopup?.dismiss()
        val menu = PopupInstanceActionsBinding.inflate(layoutInflater)
        val window = PopupWindow(
            menu.root,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
        )
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.isOutsideTouchable = true
        window.elevation = 8f * resources.displayMetrics.density
        menu.actionEdit.setOnClickListener {
            window.dismiss()
            showForm(instance)
        }
        menu.actionDelete.setOnClickListener {
            window.dismiss()
            confirm(
                title = getString(R.string.instance_delete_title, instance.name),
                message = getString(R.string.instance_delete_message),
                action = getString(R.string.instance_delete),
                destructive = true,
            ) {
                runOp(getString(R.string.instance_progress_delete)) { delete(instance.id) }
            }
        }
        window.setOnDismissListener {
            if (actionPopup === window) actionPopup = null
        }
        actionPopup = window
        window.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    private fun showForm(existing: AppInstance?) {
        if (running || !isAdded) return
        val form = DialogInstanceFormBinding.inflate(layoutInflater)
        form.formTitle.setText(if (existing == null) R.string.instance_create else R.string.instance_edit)
        form.btnSave.setText(if (existing == null) R.string.instance_create else R.string.instance_save)
        if (existing != null) {
            form.etName.setText(existing.name)
            form.etAccount.setText(existing.account)
            form.etNote.setText(existing.note)
        }
        form.etName.doAfterTextChanged { form.tilName.error = null }
        form.etAccount.doAfterTextChanged { form.tilAccount.error = null }
        form.etNote.doAfterTextChanged { form.tilNote.error = null }
        val dialog = openBottomCard(form.root, showKeyboard = true)
        form.etName.requestFocus()
        form.btnCancel.setOnClickListener { dialog.dismiss() }
        form.btnSave.setOnClickListener {
            val name = form.etName.text?.toString().orEmpty()
            val account = form.etAccount.text?.toString().orEmpty()
            val note = form.etNote.text?.toString().orEmpty()
            val app = findApp()
            if (app == null) {
                toast(getString(R.string.apps_popup_group_gone))
                return@setOnClickListener
            }
            form.btnSave.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val check = withContext(Dispatchers.IO) {
                    runCatching {
                        val listed = InstanceCatalog(
                            SnapshotApp.getInstance().fileSystem,
                            app.packageDir,
                        ).list()
                        InstanceNames.check(
                            name,
                            account,
                            note,
                            listed,
                            existing?.id,
                            existing?.externalId.orEmpty(),
                        )
                    }.getOrNull()
                }
                if (!dialog.isShowing) return@launch
                form.btnSave.isEnabled = true
                when {
                    check == null -> toast(getString(R.string.error_unknown))
                    check is InstanceInfoCheck.Ok -> {
                        dialog.dismiss()
                        if (existing == null) {
                            runOp(getString(R.string.instance_progress_save)) {
                                create(check.info.name, check.info.account, check.info.note)
                            }
                        } else {
                            runOp(getString(R.string.instance_progress_edit)) {
                                edit(
                                    existing.id,
                                    check.info.name,
                                    check.info.account,
                                    check.info.note,
                                )
                            }
                        }
                    }
                    else -> showFieldError(form, check)
                }
            }
        }
    }

    private fun showFieldError(form: DialogInstanceFormBinding, check: InstanceInfoCheck) {
        form.tilName.error = null
        form.tilAccount.error = null
        form.tilNote.error = null
        when (check) {
            is InstanceInfoCheck.Ok -> Unit
            InstanceInfoCheck.NameInvalid ->
                form.tilName.error = getString(R.string.instance_name_invalid)
            InstanceInfoCheck.NameTaken ->
                form.tilName.error = getString(R.string.instance_name_taken)
            InstanceInfoCheck.AccountInvalid ->
                form.tilAccount.error = getString(R.string.instance_account_invalid)
            InstanceInfoCheck.AccountTaken ->
                form.tilAccount.error = getString(R.string.instance_account_taken)
            InstanceInfoCheck.NoteInvalid ->
                form.tilNote.error = getString(R.string.instance_note_invalid)
            InstanceInfoCheck.ExternalInvalid ->
                toast(getString(R.string.instance_external_invalid))
            InstanceInfoCheck.ExternalTaken ->
                toast(getString(R.string.instance_external_taken))
        }
    }

    private fun confirm(
        title: String,
        message: String,
        action: String,
        destructive: Boolean,
        onOk: () -> Unit,
    ) {
        if (!isAdded) return
        val card = DialogInstanceConfirmBinding.inflate(layoutInflater)
        card.confirmTitle.text = title
        card.confirmMessage.text = message
        card.btnConfirm.text = action
        if (destructive) {
            card.btnConfirm.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            card.btnConfirm.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_error))
            card.btnConfirm.elevation = 0f
        }
        val dialog = openBottomCard(card.root)
        card.btnCancel.setOnClickListener { dialog.dismiss() }
        card.btnConfirm.setOnClickListener {
            dialog.dismiss()
            onOk()
        }
    }

    @Suppress("DEPRECATION")
    private fun openBottomCard(content: View, showKeyboard: Boolean = false): Dialog {
        cardDialog?.dismiss()
        val theme = if (showKeyboard) {
            R.style.ThemeOverlay_AppSnapshot_BottomCardDialog_Input
        } else {
            R.style.ThemeOverlay_AppSnapshot_BottomCardDialog
        }
        val dialog = Dialog(requireContext(), theme)
        dialog.setContentView(content)
        val window = dialog.window
        window?.setGravity(Gravity.BOTTOM)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && window != null) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        window?.statusBarColor = Color.TRANSPARENT
        window?.navigationBarColor = Color.TRANSPARENT
        val side = (16 * resources.displayMetrics.density).toInt()
        (content.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            lp.leftMargin = side
            lp.rightMargin = side
            lp.bottomMargin = side
        }
        val listener = if (showKeyboard) {
            ViewTreeObserver.OnGlobalLayoutListener { placeFormAboveKeyboard(content, side) }
        } else {
            null
        }
        if (window != null && showKeyboard) {
            // 浮动窗会吃掉子 View 的输入法 inset。退出 edge-to-edge 后 adjustResize
            // 把窗口让到键盘上方；若仍被盖住，再用可见区域把卡片顶上去。
            WindowCompat.setDecorFitsSystemWindows(window, true)
            window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE,
            )
        } else if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime(),
                )
                (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    lp.leftMargin = side
                    lp.rightMargin = side
                    lp.bottomMargin = side + bars.bottom
                    view.layoutParams = lp
                }
                insets
            }
        }
        dialog.setOnShowListener {
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (listener != null) {
                content.viewTreeObserver.addOnGlobalLayoutListener(listener)
                placeFormAboveKeyboard(content, side)
            } else {
                ViewCompat.requestApplyInsets(content)
            }
        }
        dialog.setOnDismissListener {
            if (listener != null && content.viewTreeObserver.isAlive) {
                content.viewTreeObserver.removeOnGlobalLayoutListener(listener)
            }
            if (cardDialog === dialog) cardDialog = null
        }
        cardDialog = dialog
        dialog.show()
        return dialog
    }

    private fun placeFormAboveKeyboard(content: View, side: Int) {
        if (!content.isAttachedToWindow) return
        val decor = content.rootView
        val visible = Rect()
        decor.getWindowVisibleDisplayFrame(visible)
        if (visible.height() <= 0) return
        val location = IntArray(2)
        decor.getLocationOnScreen(location)
        val overlap = (location[1] + decor.height - visible.bottom).coerceAtLeast(0)
        val covered = if (overlap < 8) 0 else overlap
        val lp = content.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val bottom = side + covered
        if (lp.leftMargin != side || lp.rightMargin != side || lp.bottomMargin != bottom) {
            lp.leftMargin = side
            lp.rightMargin = side
            lp.bottomMargin = bottom
            content.layoutParams = lp
        }
        val scroll = content.findViewById<View>(R.id.form_scroll) ?: return
        val fields = (scroll as? ViewGroup)?.getChildAt(0) ?: return
        val title = content.findViewById<View>(R.id.form_title) ?: return
        val actions = content.findViewById<View>(R.id.form_actions) ?: return
        if (content.width == 0 || title.height == 0 || actions.height == 0 || fields.height == 0) return
        val available = (visible.bottom - visible.top - side).coerceAtLeast(0)
        val chrome = title.height + actions.height +
            content.paddingTop + content.paddingBottom +
            verticalMargin(scroll) + verticalMargin(actions)
        val maxScroll = (available - chrome).coerceAtLeast(0)
        val target = if (fields.height > maxScroll) {
            maxScroll
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        if (scroll.layoutParams.height != target) {
            scroll.layoutParams.height = target
            scroll.requestLayout()
        }
    }

    private fun verticalMargin(view: View): Int {
        val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return 0
        return lp.topMargin + lp.bottomMargin
    }

    private fun runOp(
        progressMessage: String,
        detached: Boolean = false,
        block: suspend InstanceStore.() -> String,
    ) {
        if (running) return
        val app = findApp()
        if (app == null) {
            toast(getString(R.string.apps_popup_group_gone))
            return
        }
        running = true
        isCancelable = false
        syncActions()
        val progress = ItemProgressDialog(requireContext())
        activeProgress = progress
        progress.setItemMessage(progressMessage)
        progress.setItemStatus(getString(R.string.ellipsis))
        progress.showItem()
        val host = requireActivity()
        val storeContext = if (detached) host.applicationContext else host
        val scope = if (detached) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO)
        } else {
            host.lifecycleScope
        }
        scope.launch {
            try {
                val message = withContext(Dispatchers.IO) {
                    InstanceStore(storeContext, app, progress).block()
                }
                withContext(Dispatchers.Main) {
                    if (isAdded) toast(message)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (isAdded) toast(e.message ?: getString(R.string.error_unknown))
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    runCatching { progress.dismissItem() }
                    if (activeProgress === progress) activeProgress = null
                    running = false
                    if (isAdded) isCancelable = true
                    syncActions()
                    if (_binding != null) reload()
                }
            }
        }
    }

    private fun titleOf(app: ArchivedApp?): String {
        if (app == null) return getString(R.string.instance_title)
        return try {
            app.appInfo.archiveLabel ?: app.appInfo.packageName
        } catch (e: UninitializedPropertyAccessException) {
            getString(R.string.instance_title)
        }
    }

    private fun findApp(): ArchivedApp? {
        val groupId = arguments?.getString(ARG_GROUP_ID) ?: return null
        val packageDir = arguments?.getString(ARG_PACKAGE_DIR) ?: return null
        val group = snapshotViewModel.resolveGroup(groupId) ?: return null
        return group.apps.firstOrNull { it.packageDir == packageDir }
    }

    private fun toast(message: String) {
        if (!isAdded) return
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val ARG_GROUP_ID = "groupId"
        private const val ARG_PACKAGE_DIR = "packageDir"

        fun show(fragmentManager: FragmentManager, groupId: String, packageDir: String) {
            InstanceSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_GROUP_ID, groupId)
                    putString(ARG_PACKAGE_DIR, packageDir)
                }
            }.show(fragmentManager, "instances")
        }
    }
}

private class InstanceRowAdapter(
    private val onRestore: (AppInstance) -> Unit,
    private val onUpdate: (AppInstance) -> Unit,
    private val onMore: (View, AppInstance) -> Unit,
) : RecyclerView.Adapter<InstanceRowAdapter.Holder>() {

    private var items: List<AppInstance> = emptyList()
    private var actionsEnabled = true
    private val timeFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)

    fun submit(items: List<AppInstance>, actionsEnabled: Boolean) {
        this.items = items
        this.actionsEnabled = actionsEnabled
        notifyDataSetChanged()
    }

    fun setActionsEnabled(enabled: Boolean) {
        if (actionsEnabled == enabled) return
        actionsEnabled = enabled
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemInstanceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val instance = items[position]
        val context = holder.binding.root.context
        holder.binding.instanceName.text = instance.name
        val whenText = timeFormat.format(Date(instance.updatedAt))
        val bits = mutableListOf<String>()
        if (instance.account.isNotEmpty()) bits += instance.account
        if (instance.externalId.isNotEmpty()) {
            bits += context.getString(R.string.instance_bound, instance.externalId)
        }
        bits += whenText
        holder.binding.instanceDetail.text = bits.joinToString(" · ")
        holder.binding.btnRestore.isEnabled = actionsEnabled
        holder.binding.btnUpdate.isEnabled = actionsEnabled
        holder.binding.btnMore.isEnabled = actionsEnabled
        holder.binding.btnRestore.setOnClickListener { onRestore(instance) }
        holder.binding.btnUpdate.setOnClickListener { onUpdate(instance) }
        holder.binding.btnMore.setOnClickListener { onMore(it, instance) }
    }

    class Holder(val binding: ItemInstanceBinding) : RecyclerView.ViewHolder(binding.root)
}
