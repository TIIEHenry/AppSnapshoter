package tiiehenry.android.app.snapshot.main.launch.config

import android.content.Context
import android.view.View
import com.google.android.material.chip.Chip
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.config.ShotConfig
import tiiehenry.android.app.snapshot.databinding.IncludeShotOptionsBinding

/**
 * [shotConfig] 是调用方的活引用（分组配置或 [tiiehenry.android.app.snapshot.config.AppConfigManager] 缓存），
 * 只在 [loadConfig] 读取；控件改动留在界面上，由调用方保存时经 [getCompressItems] 等写回。
 */
class ShotOptionsManager(
    private val binding: IncludeShotOptionsBinding,
    private val context: Context,
    private val shotConfig: ShotConfig,
    private val showEnabledSwitch: Boolean = true
) {
    private var algorithmChips = mutableMapOf<String, Chip>()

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
        setEnabled(shotConfig.enabled)
        setCompressItems(shotConfig.items)
    }

    private fun setupListeners() {
        binding.switchEnabled.setOnCheckedChangeListener { _, isChecked ->
            updateViewsEnabled(isChecked)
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
        binding.chipApk.isEnabled = effectiveEnabled
        binding.chipData.isEnabled = effectiveEnabled
        binding.chipUser.isEnabled = effectiveEnabled
        binding.chipUserDe.isEnabled = effectiveEnabled
        binding.chipObb.isEnabled = effectiveEnabled
        binding.chipMedia.isEnabled = effectiveEnabled
    }

    fun setCompressItems(items: Set<String>) {
        binding.chipApk.isChecked = CompressItems.COMPRESS_ITEM_APK in items
        binding.chipData.isChecked = CompressItems.COMPRESS_ITEM_DATA in items
        binding.chipUser.isChecked = CompressItems.COMPRESS_ITEM_USER in items
        binding.chipUserDe.isChecked = CompressItems.COMPRESS_ITEM_USER_DE in items
        binding.chipObb.isChecked = CompressItems.COMPRESS_ITEM_OBB in items
        binding.chipMedia.isChecked = CompressItems.COMPRESS_ITEM_MEDIA in items
    }

    fun setCompressAlgorithm(algorithm: String) {
        algorithmChips[algorithm]?.isChecked = true
    }

    fun getPermission(): Boolean = true  // 默认保存权限

    fun getCompressItems(): Set<String> {
        val items = mutableSetOf<String>()
        if (binding.chipApk.isChecked) items.add(CompressItems.COMPRESS_ITEM_APK)
        if (binding.chipData.isChecked) items.add(CompressItems.COMPRESS_ITEM_DATA)
        if (binding.chipUser.isChecked) items.add(CompressItems.COMPRESS_ITEM_USER)
        if (binding.chipUserDe.isChecked) items.add(CompressItems.COMPRESS_ITEM_USER_DE)
        if (binding.chipObb.isChecked) items.add(CompressItems.COMPRESS_ITEM_OBB)
        if (binding.chipMedia.isChecked) items.add(CompressItems.COMPRESS_ITEM_MEDIA)
        return items
    }

    fun getCompressAlgorithm(): String {
        return ""  // ShotOptionsManager 不再管理压缩算法
    }

    fun setCompressAlgorithmOptions(options: Array<String>) {
        // ShotOptionsManager 不再管理压缩算法
    }
}