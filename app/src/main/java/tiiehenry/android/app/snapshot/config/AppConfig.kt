package tiiehenry.android.app.snapshot.config

import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * 应用配置管理类
 * 配置保存在应用私有目录下的 JSON 文件中
 *
 * user 0 的读写目录每次按当前全局根计算。规范目录缺哪份文件、旧目录有哪份，就把缺的那几份补过去，
 * 再删旧目录；复制没完成就留着旧目录，并继续从旧目录读。规范目录里已经有的文件不动。
 */
class AppConfig(val packageName: String, val userId: Int = 0) : ConfigReadState {

    private val configFileNames = listOf(
        ConfigFiles.SHOT_CONFIG_FILE,
        ConfigFiles.EXCLUDE_CONFIG_FILE,
        ConfigFiles.ACTION_CONFIG_FILE,
        ConfigFiles.EXTRA_CONFIG_FILE,
    )

    // 配置对象
    var shotConfig: ShotConfig = ShotConfig()
        private set

    var excludeConfig: ExcludeConfig = ExcludeConfig()
        private set

    var actionConfig: ActionConfig = ActionConfig()

    private var extraItemsConfig: ExtraItemsConfig = ExtraItemsConfig()

    override var readFailed: Boolean = false
        private set

    override var readFailedFiles: List<String> = emptyList()
        private set

    private var loadedRoot: String? = null
    private var loadedDirPath: String? = null
    private val versions = HashMap<String, String?>()

    /**
     * 获取额外压缩项目列表
     */
    val extraItems: List<ExtraCompressItem>
        get() = extraItemsConfig.getItems()

    /**
     * 获取动作配置
     */
    val action: ActionConfig
        get() = actionConfig

    init {
        load()
    }

    private fun canonicalConfigDir(): File {
        return File(
            ConfigEnvironment.globalRootPath(),
            "app_configs/${AppConfigManager.configKey(packageName, userId)}",
        )
    }

    private fun legacyConfigDir(): File {
        return File(ConfigEnvironment.globalRootPath(), "app_configs/$packageName")
    }

    /** 旧目录还有规范目录里没有的配置文件时，继续从旧目录读。 */
    private fun legacyReadRequired(): Boolean {
        if (userId != 0) return false
        val legacy = legacyConfigDir()
        val canonical = canonicalConfigDir()
        return configFileNames.any { name ->
            File(legacy, name).isFile && !File(canonical, name).isFile
        }
    }

    private fun configDir(): File {
        if (legacyReadRequired()) return legacyConfigDir()
        return canonicalConfigDir()
    }

    /**
     * 只补规范目录里还不存在的那几份。按文件是否存在判断，不按目录是否存在。
     * 复制中途失败则保留旧目录。
     */
    private fun migrateLegacyConfigs() {
        if (userId != 0) return
        val legacy = legacyConfigDir()
        if (!legacy.isDirectory) return
        val canonical = canonicalConfigDir()
        val pending = configFileNames.filter { name ->
            File(legacy, name).isFile && !File(canonical, name).isFile
        }
        if (pending.isNotEmpty()) {
            if (!canonical.isDirectory && !canonical.mkdirs()) return
            for (name in pending) {
                val target = File(canonical, name)
                if (target.exists()) continue
                try {
                    Files.copy(File(legacy, name).toPath(), target.toPath())
                } catch (e: Exception) {
                    e.printStackTrace()
                    return
                }
            }
            if (configFileNames.any { name ->
                    File(legacy, name).isFile && !File(canonical, name).isFile
                }
            ) {
                return
            }
        }
        if (configFileNames.any { name -> File(legacy, name).isFile }) {
            legacy.deleteRecursively()
        }
    }

    /**
     * 从文件加载配置
     */
    fun load() {
        migrateLegacyConfigs()
        val dir = configDir()
        applyReads(
            dir,
            readFile(dir, ConfigFiles.SHOT_CONFIG_FILE) { ShotConfig.fromJson(it) },
            readFile(dir, ConfigFiles.EXCLUDE_CONFIG_FILE) { ExcludeConfig.fromJson(it) },
            readFile(dir, ConfigFiles.ACTION_CONFIG_FILE) { ActionConfig.fromJson(it) },
            readFile(dir, ConfigFiles.EXTRA_CONFIG_FILE) { ExtraItemsConfig.fromJson(it) },
        )
    }

    /** 全局根、活动目录或某份文件的内容摘要变了才重读。返回是否换过内存。 */
    fun reloadIfChanged(): Boolean {
        migrateLegacyConfigs()
        val root = ConfigEnvironment.globalRootPath()
        val dir = configDir()
        if (root != loadedRoot || dir.absolutePath != loadedDirPath) {
            load()
            return true
        }
        val shot = readFile(dir, ConfigFiles.SHOT_CONFIG_FILE) { ShotConfig.fromJson(it) }
        val exclude = readFile(dir, ConfigFiles.EXCLUDE_CONFIG_FILE) { ExcludeConfig.fromJson(it) }
        val action = readFile(dir, ConfigFiles.ACTION_CONFIG_FILE) { ActionConfig.fromJson(it) }
        val extra = readFile(dir, ConfigFiles.EXTRA_CONFIG_FILE) { ExtraItemsConfig.fromJson(it) }
        var changed = false
        if (slotChanged(ConfigFiles.SHOT_CONFIG_FILE, shot.version)) {
            shotConfig = shot.value ?: ShotConfig()
            changed = true
        }
        if (slotChanged(ConfigFiles.EXCLUDE_CONFIG_FILE, exclude.version)) {
            excludeConfig = exclude.value ?: ExcludeConfig()
            changed = true
        }
        if (slotChanged(ConfigFiles.ACTION_CONFIG_FILE, action.version)) {
            actionConfig = action.value ?: ActionConfig()
            changed = true
        }
        if (slotChanged(ConfigFiles.EXTRA_CONFIG_FILE, extra.version)) {
            extraItemsConfig = extra.value ?: ExtraItemsConfig()
            changed = true
        }
        if (!changed) return false
        readFailedFiles = failedNames(shot, exclude, action, extra)
        readFailed = readFailedFiles.isNotEmpty()
        rememberVersions(shot, exclude, action, extra)
        return true
    }

    /**
     * 保存配置到当前全局根下的活动目录。
     * 全局根或文件内容变了就先重读，避免用旧内存盖掉新内容。
     */
    fun save() {
        reloadIfChanged()
        ConfigReadGate.rejectIfUnreadable(this)
        val previousShot = shotConfig
        val previousExclude = excludeConfig
        val previousAction = actionConfig
        val previousExtra = extraItemsConfig
        try {
            writeAll(shotConfig, excludeConfig, actionConfig, extraItemsConfig)
        } catch (error: Exception) {
            shotConfig = previousShot
            excludeConfig = previousExclude
            actionConfig = previousAction
            extraItemsConfig = previousExtra
            versions.clear()
            throw error
        }
    }

    /**
     * 读失败则拒绝写入。四份文件都写成功后才换成这些对象。
     */
    fun saveContents(
        shot: ShotConfig,
        exclude: ExcludeConfig,
        action: ActionConfig,
        extraItems: List<ExtraCompressItem>,
    ) {
        reloadIfChanged()
        ConfigReadGate.rejectIfUnreadable(this)
        val previousShot = shotConfig
        val previousExclude = excludeConfig
        val previousAction = actionConfig
        val previousExtra = extraItemsConfig
        val extra = ExtraItemsConfig()
        extra.setItems(extraItems)
        try {
            writeAll(shot, exclude, action, extra)
        } catch (error: Exception) {
            shotConfig = previousShot
            excludeConfig = previousExclude
            actionConfig = previousAction
            extraItemsConfig = previousExtra
            versions.clear()
            throw error
        }
        shotConfig = shot
        excludeConfig = exclude
        actionConfig = action
        extraItemsConfig = extra
    }

    /**
     * 保存额外项目列表。迁移在建目录和写 extra.json 之前完成。
     * 只写 extra.json，不改写另外三份。
     */
    fun saveExtraItems(items: List<ExtraCompressItem>) {
        reloadIfChanged()
        ConfigReadGate.rejectIfUnreadable(this)
        val previous = extraItemsConfig
        val extra = ExtraItemsConfig()
        extra.setItems(items)
        try {
            val dir = ensureConfigDir()
            val json = extra.toJson()
            ConfigFileStore.write(File(dir, ConfigFiles.EXTRA_CONFIG_FILE), json)
            versions[ConfigFiles.EXTRA_CONFIG_FILE] = ConfigFileStore.digest(json)
            loadedRoot = ConfigEnvironment.globalRootPath()
            loadedDirPath = dir.absolutePath
        } catch (error: Exception) {
            extraItemsConfig = previous
            throw error
        }
        extraItemsConfig = extra
    }

    /**
     * 重置配置。规范目录和 user 0 的旧目录一起删掉。
     */
    fun reset() {
        deleteConfigTree(canonicalConfigDir())
        if (userId == 0) {
            deleteConfigTree(legacyConfigDir())
        }
        shotConfig = ShotConfig()
        excludeConfig = ExcludeConfig()
        actionConfig = ActionConfig()
        extraItemsConfig = ExtraItemsConfig()
        readFailed = false
        readFailedFiles = emptyList()
        loadedRoot = ConfigEnvironment.globalRootPath()
        loadedDirPath = configDir().absolutePath
        versions.clear()
        configFileNames.forEach { versions[it] = null }
    }

    private fun deleteConfigTree(dir: File) {
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    private fun applyReads(
        dir: File,
        shot: ConfigRead<ShotConfig>,
        exclude: ConfigRead<ExcludeConfig>,
        action: ConfigRead<ActionConfig>,
        extra: ConfigRead<ExtraItemsConfig>,
    ) {
        shotConfig = shot.value ?: ShotConfig()
        excludeConfig = exclude.value ?: ExcludeConfig()
        actionConfig = action.value ?: ActionConfig()
        extraItemsConfig = extra.value ?: ExtraItemsConfig()
        readFailedFiles = failedNames(shot, exclude, action, extra)
        readFailed = readFailedFiles.isNotEmpty()
        loadedRoot = ConfigEnvironment.globalRootPath()
        loadedDirPath = dir.absolutePath
        versions.clear()
        rememberVersions(shot, exclude, action, extra)
    }

    private fun rememberVersions(
        shot: ConfigRead<ShotConfig>,
        exclude: ConfigRead<ExcludeConfig>,
        action: ConfigRead<ActionConfig>,
        extra: ConfigRead<ExtraItemsConfig>,
    ) {
        versions[ConfigFiles.SHOT_CONFIG_FILE] = shot.version
        versions[ConfigFiles.EXCLUDE_CONFIG_FILE] = exclude.version
        versions[ConfigFiles.ACTION_CONFIG_FILE] = action.version
        versions[ConfigFiles.EXTRA_CONFIG_FILE] = extra.version
    }

    private fun failedNames(
        shot: ConfigRead<*>,
        exclude: ConfigRead<*>,
        action: ConfigRead<*>,
        extra: ConfigRead<*>,
    ): List<String> = buildList {
        if (shot.failed) add(ConfigFiles.SHOT_CONFIG_FILE)
        if (exclude.failed) add(ConfigFiles.EXCLUDE_CONFIG_FILE)
        if (action.failed) add(ConfigFiles.ACTION_CONFIG_FILE)
        if (extra.failed) add(ConfigFiles.EXTRA_CONFIG_FILE)
    }

    private fun slotChanged(name: String, version: String?): Boolean {
        return !versions.containsKey(name) || versions[name] != version
    }

    private fun <T> readFile(dir: File, name: String, parser: (String) -> T?): ConfigRead<T> {
        return ConfigFileStore.read(File(dir, name), parser)
    }

    private fun ensureConfigDir(): File {
        migrateLegacyConfigs()
        val dir = configDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Failed to create ${dir.path}")
        }
        return dir
    }

    private fun writeAll(
        shot: ShotConfig,
        exclude: ExcludeConfig,
        action: ActionConfig,
        extra: ExtraItemsConfig,
    ) {
        val dir = ensureConfigDir()
        val files = listOf(
            ConfigFiles.SHOT_CONFIG_FILE to shot.toJson(),
            ConfigFiles.EXCLUDE_CONFIG_FILE to exclude.toJson(),
            ConfigFiles.ACTION_CONFIG_FILE to action.toJson(),
            ConfigFiles.EXTRA_CONFIG_FILE to extra.toJson(),
        )
        for ((name, json) in files) {
            ConfigFileStore.write(File(dir, name), json)
        }
        for ((name, json) in files) {
            versions[name] = ConfigFileStore.digest(json)
        }
        loadedRoot = ConfigEnvironment.globalRootPath()
        loadedDirPath = dir.absolutePath
    }
}
