package tiiehenry.android.app.snapshot.main.launch.app

import android.app.Dialog
import android.content.DialogInterface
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
import tiiehenry.android.app.snapshot.config.ActionConfig
import tiiehenry.android.app.snapshot.config.AppConfig
import tiiehenry.android.app.snapshot.config.AppConfigManager
import tiiehenry.android.app.snapshot.config.ConfigReadFailedException
import tiiehenry.android.app.snapshot.config.ShotConfig
import tiiehenry.android.app.snapshot.config.VersionRetentionConfig
import tiiehenry.android.app.snapshot.databinding.FragmentAppConfigBinding
import tiiehenry.android.app.snapshot.main.launch.config.ShotOptionsManager
import tiiehenry.android.app.snapshot.main.launch.config.VersionRetentionManager
import tiiehenry.android.app.snapshot.main.launch.config.ExcludePatternsManager
import tiiehenry.android.app.snapshot.main.launch.config.ExtraItemsManager
import tiiehenry.android.app.snapshot.main.launch.config.ActionConfigManager

class AppConfigFragment : BottomSheetDialogFragment() {

    private var _binding: FragmentAppConfigBinding? = null
    private val binding get() = _binding!!
    private lateinit var packageName: String
    private var userId: Int = 0
    private lateinit var appConfig: AppConfig

    private var dismissListener: (() -> Unit)? = null
    private lateinit var shotOptionsManager: ShotOptionsManager
    private lateinit var versionRetentionManager: VersionRetentionManager
    private lateinit var excludePatternsManager: ExcludePatternsManager
    private lateinit var extraItemsManager: ExtraItemsManager
    private lateinit var actionConfigManager: ActionConfigManager


    companion object {
        private const val ARG_PACKAGE_NAME = "package_name"
        private const val ARG_USER_ID = "user_id"

        fun newInstance(packageName: String, userId: Int = 0): AppConfigFragment {
            val fragment = AppConfigFragment()
            val args = Bundle()
            args.putString(ARG_PACKAGE_NAME, packageName)
            args.putInt(ARG_USER_ID, userId)
            fragment.arguments = args
            return fragment
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            packageName =
                it.getString(ARG_PACKAGE_NAME) ?: throw IllegalArgumentException("packageName is required")
            userId = it.getInt(ARG_USER_ID, 0)
        }
        appConfig = AppConfigManager.getInstance().getConfig(packageName, userId)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAppConfigBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        reloadQuietly()
        initViews()
        loadConfig()
        loadCompressAlgorithms(appConfig.action.compressAlgorithm ?: "")
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return BottomSheetDialog(requireContext(), theme).apply {
            // 设置全屏显示
            setOnShowListener {
                val bottomSheet =
                    findViewById<View>(MaterialR.id.design_bottom_sheet)
                bottomSheet?.let {
                    // 设置为全屏
                    val layoutParams = it.layoutParams
                    layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT
                    it.layoutParams = layoutParams
                }
            }
        }
    }

    private fun initViews() {
        // 初始化 TabLayout
        setupTabLayout()
        
        binding.btnSave.setOnClickListener {
            try {
                saveConfig()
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

        // 初始化截图选项管理器
        shotOptionsManager = ShotOptionsManager(
            binding.includeShotOptions,
            requireContext(),
            appConfig.shotConfig
        )

        // 初始化排除模式管理器（仅应用单独配置需要）
        excludePatternsManager = ExcludePatternsManager(
            binding.includeExcludePatterns,
            requireContext(),
            packageName,
            userId,
            appConfig.excludeConfig,
            childFragmentManager
        )

        // 初始化版本保留配置管理器
        val retention = VersionRetentionConfig.fromJson(
            appConfig.shotConfig.versionRetentionConfig.toJson()
        ) ?: VersionRetentionConfig()
        versionRetentionManager = VersionRetentionManager(
            binding.includeVersionRetention,
            retention,
        )

        // 初始化额外项目管理器
        extraItemsManager = ExtraItemsManager(
            binding.includeExtraItems,
            requireContext(),
            appConfig,
            packageName,
            userId,
            childFragmentManager
        )

        // 初始化动作配置管理器
        actionConfigManager = ActionConfigManager(
            binding.includeActionConfig,
            requireContext(),
            appConfig.action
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
            
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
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

    private fun loadConfig() {
        // 使用截图选项管理器加载配置
        shotOptionsManager.loadConfig()
        // 加载排除模式列表（从 ExcludeConfig 加载按压缩项目分类的排除模式）
        excludePatternsManager.loadFromExcludeConfig(appConfig.excludeConfig)
        // 使用版本保留管理器加载配置
        versionRetentionManager.loadConfig()
        // 加载额外项目列表
        extraItemsManager.loadConfig()
        // 加载动作配置
        actionConfigManager.loadConfig()
    }

    private fun saveConfig() {
        appConfig.reloadIfChanged()
        val shot = ShotConfig.fromJson(appConfig.shotConfig.toJson())
            ?: throw IOException("Failed to copy shot config")
        shot.enabled = shotOptionsManager.getEnabled()
        shot.permission = shotOptionsManager.getPermission()
        shot.items = shotOptionsManager.getCompressItems()
        shot.versionRetentionConfig = versionRetentionManager.saveToConfig()
        val exclude = appConfig.excludeConfig.copy()
        excludePatternsManager.saveToExcludeConfig(exclude)
        val action = ActionConfig.fromJson(appConfig.action.toJson())
            ?: throw IOException("Failed to copy action config")
        actionConfigManager.saveToActionConfig(action)
        val extraItems = extraItemsManager.saveToConfig()
        appConfig.saveContents(shot, exclude, action, extraItems)
    }

    private fun reloadQuietly() {
        try {
            appConfig.reloadIfChanged()
        } catch (_: ConfigReadFailedException) {
        } catch (_: IOException) {
        }
    }

    private fun resetConfig() {
        appConfig.reset()
        loadConfig()
        Toast.makeText(requireContext(), R.string.config_reset_done, Toast.LENGTH_SHORT).show()
    }

    fun setOnDismissListener(listener: () -> Unit) {
        this.dismissListener = listener
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        dismissListener?.invoke()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}