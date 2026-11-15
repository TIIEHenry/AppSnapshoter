package tiiehenry.android.app.snapshot.main.launch.group

import android.R as AndroidR
import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Spinner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.config.GroupConfig
import tiiehenry.android.app.snapshot.databinding.FragmentGroupSettingBinding
import tiiehenry.android.app.snapshot.group.GroupMembershipMode
import tiiehenry.android.app.snapshot.group.SetMembershipModeResult
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.userMessage
import tiiehenry.android.app.snapshot.repository.DeleteOutcome
import tiiehenry.android.app.snapshot.repository.PathRegistrationResult
import tiiehenry.android.app.snapshot.utils.GroupPathPickerHelper
import tiiehenry.android.snapshot.app.UserInfoHide
import android.widget.Toast

class GroupSettingFragment : BottomSheetDialogFragment() {

    private var _binding: FragmentGroupSettingBinding? = null
    private val binding get() = _binding!!
    private val snapshotViewModel: SnapshotViewModel get() = SnapshotApp.getViewModel()
    private lateinit var groupId: String
    private lateinit var groupConfig: GroupConfig
    private var groupName: String = ""
    private lateinit var userIdSpinner: Spinner
    private val userInfoList = mutableListOf<UserInfoHide>()
    private lateinit var userSelection: PendingUserSelection
    private var onConfigSavedListener: (() -> Unit)? = null

    private val pathPickerHelper = GroupPathPickerHelper(this) { absolutePath, uri ->
        binding.etRootPath.setText(absolutePath)
        GroupPathPickerHelper.takePersistablePermission(this, uri)
        GroupPathPickerHelper.autoFillGroupName(this, uri, absolutePath, binding.etGroupName)
        // 尝试从 group.json 自动解析 userId 并选中对应项
        val configData = GroupPathPickerHelper.readGroupConfigData(this, uri)
        if (configData != null) {
            val index = userSelection.onImported(configData.userId)
            if (userSelection.candidateIds != null) showUsers(index)
        }
    }

    companion object {
        private const val ARG_GROUP_ID = "group_id"

        fun newInstance(
            group: SnapGroup,
            onConfigSaved: (() -> Unit)? = null
        ): GroupSettingFragment {
            val fragment = GroupSettingFragment()
            val args = Bundle()
            args.putString(ARG_GROUP_ID, group.id)
            fragment.arguments = args
            fragment.groupConfig = group.config
            fragment.groupName = group.name
            fragment.onConfigSavedListener = onConfigSaved
            return fragment
        }
    }

    fun setOnConfigSavedListener(listener: () -> Unit) {
        onConfigSavedListener = listener
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pathPickerHelper.register()
        arguments?.let {
            groupId =
                it.getString(ARG_GROUP_ID) ?: throw IllegalArgumentException("groupId is required")
        }
        if (!this::groupConfig.isInitialized) {
            groupConfig = GroupConfig(groupId)
        }
        userSelection = PendingUserSelection(groupConfig.groupConfigData.userId)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentGroupSettingBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initViews()
        loadConfig()
    }


    private fun initViews() {
        binding.btnSave.setOnClickListener {
            saveConfig()
        }

        binding.btnDeleteGroup.setOnClickListener {
            showDeleteConfirmDialog()
        }

        val group = snapshotViewModel.resolveGroup(groupId)
        val isEmptyShell = group != null && group.apps.isEmpty()
        binding.btnUpgradeToSet.visibility = if (isEmptyShell) View.VISIBLE else View.GONE
        binding.btnUpgradeToSet.setOnClickListener {
            val name = binding.etGroupName.text.toString().trim().ifEmpty { group?.name.orEmpty() }
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.group_upgrade_to_set_title)
                .setMessage(getString(R.string.group_upgrade_to_set_message, name))
                .setPositiveButton(R.string.confirm) { _, _ ->
                    snapshotViewModel.upgradeEmptyGroupToSet(groupId, name) {
                        onConfigSavedListener?.invoke()
                        dismiss()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        // 设置 userIdSpinner

        userIdSpinner = binding.spinnerUserId
        lifecycleScope.launch {
            val users = withContext(Dispatchers.IO) {
                try {
                    SnapshotApp.getInstance().appManager.users ?: emptyList()
                } catch (e: Exception) {
                    e.printStackTrace()
                    emptyList()
                }
            }
            if (!isAdded) return@launch
            userInfoList.clear()
            userInfoList.addAll(users)
            val index = userSelection.onUsersLoaded(userInfoList.map { it.id })
            showUsers(index)
        }

        // 设置路径选择器点击监听
        binding.etRootPath.setOnClickListener {
            pathPickerHelper.launch()
        }

        binding.etRootPath.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                pathPickerHelper.launch()
            }
        }
    }

    private fun loadConfig() {
        binding.etGroupName.setText(groupName)
        binding.etRootPath.setText(groupConfig.rootPath)
        binding.switchAllowShared.isChecked = !groupConfig.isExclusive
    }

    private fun saveConfig() {
        val name = binding.etGroupName.text.toString().trim()
        val path = binding.etRootPath.text.toString().trim()
        val userId = userSelection.resolve(userIdSpinner.selectedItemPosition)
        groupName = name
        val desiredMode =
            if (binding.switchAllowShared.isChecked) GroupMembershipMode.SHARED
            else GroupMembershipMode.EXCLUSIVE

        fun finishSave() {
            snapshotViewModel.updateGroupPath(
                groupId = groupId,
                newPath = path,
                newName = name,
                userId = userId,
            ) { result ->
                when (result) {
                    is PathRegistrationResult.Ok -> {
                        onConfigSavedListener?.invoke()
                        dismiss()
                    }
                    is PathRegistrationResult.MembershipConflict -> {
                        AlertDialog.Builder(requireContext())
                            .setTitle(R.string.group_membership_conflict_title)
                            .setMessage(
                                getString(
                                    R.string.group_membership_switch_blocked_message,
                                    result.packageNames.joinToString(", "),
                                )
                            )
                            .setPositiveButton(R.string.confirm, null)
                            .show()
                    }
                    else -> {
                        result.userMessage(requireContext())?.let {
                            Toast.makeText(requireContext(), it, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        if (desiredMode == groupConfig.membershipMode) {
            finishSave()
            return
        }

        snapshotViewModel.setMembershipMode(groupId, desiredMode) { result ->
            when (result) {
                is SetMembershipModeResult.Ok -> finishSave()
                is SetMembershipModeResult.Conflict -> {
                    AlertDialog.Builder(requireContext())
                        .setTitle(R.string.group_membership_switch_blocked_title)
                        .setMessage(
                            getString(
                                R.string.group_membership_switch_blocked_message,
                                result.packageNames.joinToString(", ")
                            )
                        )
                        .setPositiveButton(R.string.confirm, null)
                        .show()
                    binding.switchAllowShared.isChecked = !groupConfig.isExclusive
                }
                is SetMembershipModeResult.Error -> {
                    AlertDialog.Builder(requireContext())
                        .setMessage(result.message)
                        .setPositiveButton(R.string.confirm, null)
                        .show()
                    binding.switchAllowShared.isChecked = !groupConfig.isExclusive
                }
            }
        }
    }

    private fun showUsers(selectedIndex: Int?) {
        if (!this::userIdSpinner.isInitialized || !isAdded) return
        val labels = userSelection.spinnerLabels(userInfoList) { id ->
            getString(R.string.group_user_not_on_device, id)
        } ?: return
        val userAdapter =
            ArrayAdapter(requireContext(), AndroidR.layout.simple_spinner_item, labels)
        userAdapter.setDropDownViewResource(AndroidR.layout.simple_spinner_dropdown_item)
        userIdSpinner.adapter = userAdapter
        if (selectedIndex != null && selectedIndex in labels.indices) {
            userIdSpinner.setSelection(selectedIndex)
        }
    }

    private fun showDeleteOutcome(outcome: DeleteOutcome) {
        if (!isAdded) return
        val message = when (outcome) {
            DeleteOutcome.Success -> R.string.group_delete_success
            DeleteOutcome.Failed -> R.string.group_delete_failed
            DeleteOutcome.Busy -> R.string.group_delete_in_use
        }
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
        if (outcome == DeleteOutcome.Success) dismiss()
    }

    private fun showDeleteConfirmDialog() {
        val context = requireContext()
        val group = snapshotViewModel.groupList.value?.find { it.id == groupId }

        if (group != null) {
            AlertDialog.Builder(context)
                .setTitle(R.string.group_delete_title)
                .setMessage(getString(R.string.group_delete_message, group.name, groupId))
                .setPositiveButton(R.string.group_delete_config_only) { _, _ ->
                    snapshotViewModel.deleteGroup(groupId, deleteFiles = false) { outcome ->
                        showDeleteOutcome(outcome)
                    }
                }
                .setNeutralButton(R.string.group_delete_with_files) { _, _ ->
                    snapshotViewModel.deleteGroup(groupId, deleteFiles = true) { outcome ->
                        showDeleteOutcome(outcome)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}