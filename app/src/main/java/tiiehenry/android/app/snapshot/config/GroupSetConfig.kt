package tiiehenry.android.app.snapshot.config

import com.tencent.mmkv.MMKV
import java.io.File

/**
 * 分组集本机配置（MMKV）+ 可同步 [groupset.json]。
 */
class GroupSetConfig internal constructor(
    val setId: String,
    private val prefs: ConfigPrefs,
) : ConfigReadState {
    constructor(setId: String) : this(
        setId,
        MmkvConfigPrefs(MMKV.mmkvWithID("groupset:$setId")),
    )

    companion object {
        const val KEY_ROOT_PATH = "rootPath"
        const val KEY_IS_COLLAPSED = "isCollapsed"
        const val KEY_ACCENT_COLOR = "accentColor"
    }

    val mmkv: MMKV
        get() = (prefs as MmkvConfigPrefs).mmkv

    /**
     * 空字符串和空白按未设置，回退当前全局根。
     * 路径变了就清掉强调色键并重载目标目录，不在这里保存。
     */
    var rootPath: String
        get() {
            val stored = prefs.decodeString(KEY_ROOT_PATH)
            if (stored.isNullOrBlank()) return ConfigEnvironment.globalRootPath()
            return stored
        }
        set(value) {
            val before = rootPath
            prefs.encode(KEY_ROOT_PATH, value)
            if (rootPath != before) {
                prefs.removeValueForKey(KEY_ACCENT_COLOR)
                load()
            }
        }

    /** 本机记过的根路径不是空白。没记或只有空白时为 false，不把全局根当成已保存的路径。 */
    val hasStoredRootPath: Boolean
        get() = !prefs.decodeString(KEY_ROOT_PATH).isNullOrBlank()

    /** 新建默认折叠 */
    var isCollapsed: Boolean
        get() = prefs.decodeBool(KEY_IS_COLLAPSED, true)
        set(value) {
            prefs.encode(KEY_IS_COLLAPSED, value)
        }

    /**
     * 强调色：MMKV 优先 → groupset.json → 按 setId 默认。
     * 写入时双写 MMKV 与 [GroupSetConfigData.accentColor]；[load] 读到文件时以文件为准刷新 MMKV。
     */
    var accentColor: Int
        get() {
            if (prefs.containsKey(KEY_ACCENT_COLOR)) {
                return prefs.decodeInt(KEY_ACCENT_COLOR, ConfigEnvironment.defaultAccentColor(setId))
            }
            ConfigEnvironment.parseAccentColor(data.accentColor)?.let { return it }
            return ConfigEnvironment.defaultAccentColor(setId)
        }
        set(value) {
            prefs.encode(KEY_ACCENT_COLOR, value)
            data.accentColor = ConfigEnvironment.formatAccentColor(value)
        }

    private val configFile get() = File(rootPath, ConfigFiles.GROUP_SET_CONFIG_FILE)

    var data: GroupSetConfigData = GroupSetConfigData()

    override var readFailed: Boolean = false
        private set

    override var readFailedFiles: List<String> = emptyList()
        private set

    private var cleared = false
    private var loadedPath: String? = null
    private var fileVersion: String? = null
    private var versionReady = false

    init {
        load()
    }

    fun load() {
        applyRead(ConfigFileStore.read(configFile) { GroupSetConfigData.fromJson(it) })
    }

    /** 文件内容摘要变了，或路径变了，才重读。返回是否换过内存。 */
    fun reloadIfChanged(): Boolean {
        if (!versionReady || rootPath != loadedPath) {
            load()
            return true
        }
        val result = ConfigFileStore.read(configFile) { GroupSetConfigData.fromJson(it) }
        if (result.version == fileVersion) return false
        applyRead(result)
        return true
    }

    /**
     * 先按需重读，再改 [data]。写盘成功后才换内存。
     * 已 clearLocal 且还没重读时拒绝，避免把空内存写回去。
     */
    fun update(edit: (GroupSetConfigData) -> Unit) {
        if (cleared) {
            throw IllegalStateException("Refusing to save cleared group set $setId before reload")
        }
        reloadIfChanged()
        if (cleared) {
            throw IllegalStateException("Refusing to save cleared group set $setId before reload")
        }
        ConfigReadGate.rejectIfUnreadable(this)
        val previous = data
        val working = GroupSetConfigData.fromJson(previous.toJson())
        edit(working)
        try {
            val json = working.toJson()
            ConfigFileStore.write(configFile, json)
            fileVersion = ConfigFileStore.digest(json)
            versionReady = true
        } catch (error: Exception) {
            data = previous
            throw error
        }
        data = working
    }

    fun save() {
        update { }
    }

    fun clearLocal() {
        prefs.clearAll()
        data = GroupSetConfigData()
        cleared = true
        readFailed = false
        readFailedFiles = emptyList()
        loadedPath = null
        fileVersion = null
        versionReady = false
    }

    private fun applyRead(result: ConfigRead<GroupSetConfigData>) {
        cleared = false
        readFailed = result.failed
        readFailedFiles = if (result.failed) listOf(ConfigFiles.GROUP_SET_CONFIG_FILE) else emptyList()
        data = result.value ?: GroupSetConfigData()
        loadedPath = rootPath
        fileVersion = result.version
        versionReady = true
        if (readFailed || result.value == null) return
        val parsed = ConfigEnvironment.parseAccentColor(data.accentColor)
        if (parsed != null) {
            prefs.encode(KEY_ACCENT_COLOR, parsed)
        } else {
            prefs.removeValueForKey(KEY_ACCENT_COLOR)
        }
    }
}
