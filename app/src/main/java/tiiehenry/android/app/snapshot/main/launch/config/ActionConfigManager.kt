package tiiehenry.android.app.snapshot.main.launch.config

import android.content.Context
import android.view.View
import com.google.android.material.chip.Chip
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.config.ActionConfig
import tiiehenry.android.app.snapshot.databinding.IncludeActionConfigBinding

/**
 * 先限制在 1 到 9，再取最近的奇数。到两边距离相同则取较小的那个。
 * 验收：AS-77。
 */
internal fun snapCompressLevel(level: Int): Int {
    val clamped = level.coerceIn(1, 9)
    return if (clamped % 2 == 0) clamped - 1 else clamped
}

/**
 * 滑块只能表示 1、3、5、7、9。用户没拖动时保存仍写文件里的原值。
 */
internal class CompressLevelSelection(private val original: Int) {
    val sliderLevel: Int = snapCompressLevel(original)
    private var userAdjusted: Int? = null

    fun onUserChanged(level: Int) {
        userAdjusted = level
    }

    fun levelForSave(): Int = userAdjusted ?: original
}

/**
 * 动作配置管理器
 * 管理自动存档和打包算法的 UI 和配置
 *
 * [actionConfig] 是调用方的活引用，只在 [loadConfig] 读取；控件改动只在 [saveToActionConfig] 写回。
 */
class ActionConfigManager(
    private val binding: IncludeActionConfigBinding,
    private val context: Context,
    private val actionConfig: ActionConfig,
    private val showEnabledSwitch: Boolean = true
) {
    private var algorithmChips = mutableMapOf<String, Chip>()
    private var compressLevel = CompressLevelSelection(actionConfig.getCompressLevel())

    init {
        setupEnabledSwitch()
        setupListeners()
    }

    private fun setupEnabledSwitch() {
        if (!showEnabledSwitch) {
            binding.switchEnabled.visibility = View.GONE
            // 隐藏开关时，默认启用所有选项
            setEnabled(true)
        }
    }

    fun loadConfig() {
        setEnabled(actionConfig.enabled)
        setAutoSnapshot(actionConfig.isAutoSnapshot)
        setUninstallArchived(actionConfig.isUninstallArchived)
        setCompressAlgorithm(actionConfig.compressAlgorithm ?: "")
        setCompressLevel(actionConfig.getCompressLevel())
    }

    private fun setupListeners() {
        binding.switchEnabled.setOnCheckedChangeListener { _, isChecked ->
            updateViewsEnabled(isChecked)
        }

        binding.sliderCompressLevel.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                compressLevel.onUserChanged(value.toInt())
                updateCompressLevelLabel(value.toInt())
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        binding.switchEnabled.isChecked = enabled
        updateViewsEnabled(enabled)
    }

    fun getEnabled(): Boolean {
        return binding.switchEnabled.isChecked
    }

    private fun updateViewsEnabled(enabled: Boolean) {
        // 启用/禁用所有选项视图（当隐藏启用开关时，始终启用）
        val effectiveEnabled = if (showEnabledSwitch) enabled else true
        binding.cbAutoSnapshot.isEnabled = effectiveEnabled
        binding.cbUninstallArchived.isEnabled = effectiveEnabled
        for (i in 0 until binding.chipGroupCompressAlgorithm.childCount) {
            binding.chipGroupCompressAlgorithm.getChildAt(i).isEnabled = effectiveEnabled
        }
        binding.sliderCompressLevel.isEnabled = effectiveEnabled
        binding.tvCompressLevelLabel.isEnabled = effectiveEnabled
    }

    fun setAutoSnapshot(enabled: Boolean) {
        binding.cbAutoSnapshot.isChecked = enabled
    }
    
    fun setUninstallArchived(enabled: Boolean) {
        binding.cbUninstallArchived.isChecked = enabled
    }

    fun setCompressAlgorithm(algorithm: String) {
        algorithmChips[algorithm]?.isChecked = true
    }

    fun getAutoSnapshot(): Boolean {
        return binding.cbAutoSnapshot.isChecked
    }
    
    fun getUninstallArchived(): Boolean {
        return binding.cbUninstallArchived.isChecked
    }

    fun getCompressAlgorithm(): String {
        return algorithmChips.entries.find { it.value.isChecked }?.key ?: ""
    }

    fun saveToActionConfig(config: ActionConfig) {
        config.enabled = getEnabled()
        config.isAutoSnapshot = getAutoSnapshot()
        config.isUninstallArchived = getUninstallArchived()
        val selected = algorithmChips.entries.find { it.value.isChecked }?.key
        if (selected != null) {
            config.compressAlgorithm = selected
        }
        config.setCompressLevel(getCompressLevel())
    }

    fun getCompressLevel(): Int = compressLevel.levelForSave()

    private fun updateCompressLevelLabel(level: Int) {
        val ctx = binding.tvCompressLevelLabel.context
        val levelText = when (level) {
            1 -> ctx.getString(R.string.compress_level_1)
            3 -> ctx.getString(R.string.compress_level_3)
            5 -> ctx.getString(R.string.compress_level_5)
            7 -> ctx.getString(R.string.compress_level_7)
            9 -> ctx.getString(R.string.compress_level_9)
            else -> ctx.getString(R.string.compress_level_unknown)
        }
        binding.tvCompressLevelLabel.text = ctx.getString(R.string.compress_level_label, level, levelText)
    }

    fun setCompressLevel(level: Int) {
        compressLevel = CompressLevelSelection(level)
        binding.sliderCompressLevel.value = compressLevel.sliderLevel.toFloat()
        updateCompressLevelLabel(level)
    }

    /** 取不到算法列表时清空并禁用，保存将保留原来的 compressAlgorithm。 */
    fun setCompressAlgorithmsUnavailable() {
        binding.chipGroupCompressAlgorithm.removeAllViews()
        algorithmChips.clear()
        binding.chipGroupCompressAlgorithm.isEnabled = false
    }

    fun setCompressAlgorithmOptions(options: Array<String>) {
        val group = binding.chipGroupCompressAlgorithm
        group.isEnabled = true
        group.removeAllViews()
        algorithmChips.clear()

        val context = group.context
        for (option in options) {
            val chip = Chip(context).apply {
                text = option.uppercase()
                isCheckable = true
                isCheckedIconVisible = true
                id = View.generateViewId()
            }
            group.addView(chip)
            algorithmChips[option] = chip
        }

        if (options.isNotEmpty()) {
            algorithmChips[options.first()]?.isChecked = true
        }
        updateViewsEnabled(getEnabled())
    }
}
