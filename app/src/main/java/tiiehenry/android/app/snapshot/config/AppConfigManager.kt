package tiiehenry.android.app.snapshot.config

import java.util.concurrent.ConcurrentHashMap

/**
 * 全局应用配置管理器
 * 负责管理和复用 AppConfig 实例，避免重复创建
 */
class AppConfigManager private constructor() {

    // 使用 ConcurrentHashMap 保证线程安全
    private val configCache = ConcurrentHashMap<String, AppConfig>()

    /**
     * 获取指定包名与用户 ID 的应用配置
     * 如果缓存中不存在则创建新实例并缓存
     */
    fun getConfig(packageName: String, userId: Int): AppConfig {
        val config = configCache.getOrPut(configKey(packageName, userId)) {
            AppConfig(packageName, userId)
        }
        config.reloadIfChanged()
        return config
    }

    /**
     * 刷新指定应用的配置
     * 重新从文件加载配置并更新缓存
     */
    fun refreshConfig(packageName: String, userId: Int) {
        configCache[configKey(packageName, userId)]?.load()
    }

    /**
     * 清除指定应用的配置缓存
     */
    fun removeConfig(packageName: String, userId: Int) {
        configCache.remove(configKey(packageName, userId))
    }

    /**
     * 清除所有配置缓存
     */
    fun clearAllConfigs() {
        configCache.clear()
    }

    /**
     * 获取当前缓存的配置数量
     */
    fun getConfigCount(): Int {
        return configCache.size
    }

    companion object {
        @Volatile
        private var instance: AppConfigManager? = null

        fun configKey(packageName: String, userId: Int): String = "$packageName@$userId"

        /**
         * 获取单例实例
         */
        fun getInstance(): AppConfigManager {
            return instance ?: synchronized(this) {
                instance ?: AppConfigManager().also {
                    instance = it
                }
            }
        }
    }
}
