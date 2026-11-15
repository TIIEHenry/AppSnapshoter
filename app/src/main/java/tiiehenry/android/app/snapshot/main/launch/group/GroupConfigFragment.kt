package tiiehenry.android.app.snapshot.main.launch.group

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.R as MaterialR
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.tabs.TabLayout
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.config.ActionConfig
import tiiehenry.android.app.snapshot.config.ConfigReadFailedException
import tiiehenry.android.app.snapshot.config.GroupConfig
import tiiehenry.android.app.snapshot.config.GroupConfigData
import tiiehenry.android.app.snapshot.config.ShotConfig
import tiiehenry.android.app.snapshot.config.VersionRetentionConfig
import tiiehenry.android.app.snapshot.databinding.FragmentGroupConfigBinding
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.config.ActionConfigManager
import tiiehenry.android.app.snapshot.main.launch.config.ExcludePatternsManager
import tiiehenry.android.app.snapshot.main.launch.config.ShotOptionsManager
import tiiehenry.android.app.snapshot.main.launch.config.VersionRetentionManager

class GroupConfigFragment : BottomSheetDialogFragment() {

    private var _binding: FragmentGroupConfigBinding? = null
    private val binding get() = _binding!!
    private val snapshotViewModel: SnapshotViewModel get() = SnapshotApp.getViewModel()
    private lateinit var groupId: String
    private lateinit var shotOptionsManager: ShotOptionsManager
    private lateinit var versionRetentionManager: VersionRetentionManager
    private lateinit var excludePatternsManager: ExcludePatternsManager
    private lateinit var actionConfigManager: ActionConfigManager

    companion object {
        /** 保存成功后按分组 id 回传。监听方要用打开弹窗的同一个 FragmentManager。 */
        const val REQUEST_KEY = "group_config_saved"
        const val RESULT_GROUP_ID = "group_id"
        private const val ARG_GROUP_ID = "group_id"

        fun newInstance(groupId: String): GroupConfigFragment {
            val fragment = GroupConfigFragment()
            fragment.arguments = Bundle().apply { putString(ARG_GROUP_ID, groupId) }
            return fragment
        }

        /**
         * 只取 id。回调不进字段：重建后闭包会丢，刷新走 [REQUEST_KEY]。
         */
        @Suppress("UNUSED_PARAMETER")
        fun newInstance(
            group: SnapGroup,
            onConfigSaved: (() -> Unit)? = null,
        ): GroupConfigFragment = newInstance(group.id)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        groupId = arguments?.getString(ARG_GROUP_ID)
            ?: throw IllegalArgumentException("groupId is required")
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentGroupConfigBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val config = resolveGroupConfig(reportMissing = true) ?: return
        reloadQuietly(config)
        initViews(config)
        loadConfig(config)
        loadCompressAlgorithms(config.actionConfig.compressAlgorithm ?: "")
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return BottomSheetDialog(requireContext(), theme).apply {
            setOnShowListener {
                val bottomSheet =
                    findViewById<View>(MaterialR.id.design_bottom_sheet)
                bottomSheet?.let {
                    val layoutParams = it.layoutParams
                    layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT
                    it.layoutParams = layoutParams
                }
            }
        }
    }

    private fun initViews(config: GroupConfig) {
        setupTabLayout()

        binding.btnSave.setOnClickListener {
            try {
                if (!saveConfig()) return@setOnClickListener
                parentFragmentManager.setFragmentResult(
                    REQUEST_KEY,
                    Bundle().apply { putString(RESULT_GROUP_ID, groupId) },
                )
                dismiss()
            } catch (_: ConfigReadFailedException) {
                Toast.makeText(requireContext(), R.string.config_save_read_failed, Toast.LENGTH_SHORT)
                    .show()
            } catch (_: IOException) {
                Toast.makeText(requireContext(), R.string.config_write_failed, Toast.LENGTH_SHORT)
                    .show()
            }
        }
        binding.btnSave.contentDescription = getString(R.string.save)

        shotOptionsManager = ShotOptionsManager(
            binding.includeShotOptions,
            requireContext(),
            config.shotConfig,
            showEnabledSwitch = false
        )

        excludePatternsManager = ExcludePatternsManager(
            binding.includeExcludePatterns,
            requireContext(),
            "",
            config.groupConfigData.userId,
            config.excludeConfig,
            childFragmentManager
        )

        val retention = VersionRetentionConfig.fromJson(
            config.shotConfig.versionRetentionConfig.toJson()
        ) ?: VersionRetentionConfig()
        versionRetentionManager = VersionRetentionManager(
            binding.includeVersionRetention,
            retention,
            showEnabledSwitch = false
        )

        actionConfigManager = ActionConfigManager(
            binding.includeActionConfig,
            requireContext(),
            config.actionConfig,
            showEnabledSwitch = false
        )
    }

    private fun loadCompressAlgorithms(currentAlgorithm: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val algorithms = withContext(Dispatchers.IO) {
                runCatching {
                    SnapshotApp.getInstance().fileSystem.compressor.supportedAlgorithms()
                }.getOrNull()
            }
            if (_binding == null || !isAdded) return@launch
            if (algorithms == null) {
                Toast.makeText(
                    requireContext(),
                    R.string.config_algorithms_unavailable,
                    Toast.LENGTH_SHORT,
                ).show()
                actionConfigManager.setCompressAlgorithmsUnavailable()
                return@launch
            }
            actionConfigManager.setCompressAlgorithmOptions(algorithms.toTypedArray())
            actionConfigManager.setCompressAlgorithm(currentAlgorithm)
        }
    }

    private fun setupTabLayout() {
        binding.tabLayout.apply {
            addTab(newTab().setText(R.string.config_tab_items))
            addTab(newTab().setText(R.string.config_tab_actions))
            addTab(newTab().setText(R.string.config_tab_retention))

            addOnTabSelectedListener(object :
                TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    when (tab.position) {
                        0 -> {
                            binding.tabBasic.visibility = View.VISIBLE
                            binding.tabAction.visibility = View.GONE
                            binding.tabRetention.visibility = View.GONE
                        }

                        1 -> {
                            binding.tabBasic.visibility = View.GONE
                            binding.tabAction.visibility = View.VISIBLE
                            binding.tabRetention.visibility = View.GONE
                        }

                        2 -> {
                            binding.tabBasic.visibility = View.GONE
                            binding.tabAction.visibility = View.GONE
                            binding.tabRetention.visibility = View.VISIBLE
                        }
                    }
                }

                override fun onTabUnselected(tab: TabLayout.Tab) {}
                override fun onTabReselected(tab: TabLayout.Tab) {}
            })
        }
    }

    private fun loadConfig(config: GroupConfig) {
        shotOptionsManager.loadConfig()
        excludePatternsManager.loadFromExcludeConfig(config.excludeConfig)
        versionRetentionManager.loadConfig()
        actionConfigManager.loadConfig()
    }

    private fun saveConfig(): Boolean {
        val config = snapshotViewModel.resolveGroup(groupId)?.config
        if (config == null) {
            if (isAdded) {
                Toast.makeText(requireContext(), R.string.group_config_missing, Toast.LENGTH_SHORT)
                    .show()
                dismiss()
            }
            return false
        }
        config.reloadIfChanged()
        val groupData = GroupConfigData.fromJson(config.groupConfigData.toJson())
        val shot = ShotConfig.fromJson(config.shotConfig.toJson())
            ?: throw IOException("Failed to copy shot config")
        shot.permission = shotOptionsManager.getPermission()
        shot.items = shotOptionsManager.getCompressItems()
        shot.versionRetentionConfig = versionRetentionManager.saveToConfig()
        val exclude = config.excludeConfig.copy()
        excludePatternsManager.saveToExcludeConfig(exclude)
        val action = ActionConfig.fromJson(config.actionConfig.toJson())
            ?: throw IOException("Failed to copy action config")
        actionConfigManager.saveToActionConfig(action)
        config.saveContents(groupData, shot, exclude, action)
        return true
    }

    private fun resolveGroupConfig(reportMissing: Boolean): GroupConfig? {
        val config = snapshotViewModel.resolveGroup(groupId)?.config
        if (config != null) return config
        if (reportMissing && isAdded) {
            Toast.makeText(requireContext(), R.string.group_config_missing, Toast.LENGTH_SHORT)
                .show()
            dismiss()
        }
        return null
    }

    private fun reloadQuietly(config: GroupConfig) {
        try {
            config.reloadIfChanged()
        } catch (_: ConfigReadFailedException) {
        } catch (_: IOException) {
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
