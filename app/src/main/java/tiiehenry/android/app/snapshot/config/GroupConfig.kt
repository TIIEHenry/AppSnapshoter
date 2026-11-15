package tiiehenry.android.app.snapshot.config

import com.tencent.mmkv.MMKV
import tiiehenry.android.app.snapshot.group.GroupMembershipMode
import java.io.File

/**
 * 分组配置管理类
 * 配置保存在 rootPath 目录下的 JSON 文件中
 */
class GroupConfig internal constructor(
    val groupId: String,
    private val prefs: ConfigPrefs,
) : ConfigReadState {
    constructor(groupId: String) : this(
        groupId,
        MmkvConfigPrefs(MMKV.mmkvWithID("group:$groupId")),
    )

    companion object {
        const val KEY_ROOT_PATH = "rootPath"

        private val trackedFiles = listOf(
            ConfigFiles.SHOT_CONFIG_FILE,
            ConfigFiles.EXCLUDE_CONFIG_FILE,
            ConfigFiles.ACTION_CONFIG_FILE,
            ConfigFiles.GROUP_CONFIG_FILE,
        )
    }

    val mmkv: MMKV
        get() = (prefs as MmkvConfigPrefs).mmkv

    /**
     * 空字符串和空白按未设置，回退当前全局根。
     * 变更后只重载目标目录，不在这里保存。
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
                load()
            }
        }

    private val shotConfigFile get() = File(rootPath, ConfigFiles.SHOT_CONFIG_FILE)
    private val excludeConfigFile get() = File(rootPath, ConfigFiles.EXCLUDE_CONFIG_FILE)
    private val actionConfigFile get() = File(rootPath, ConfigFiles.ACTION_CONFIG_FILE)
    private val groupConfigFile get() = File(rootPath, ConfigFiles.GROUP_CONFIG_FILE)

    // 配置对象
    var shotConfig: ShotConfig = ShotConfig()
        private set

    var excludeConfig: ExcludeConfig = ExcludeConfig()
        private set

    var actionConfig: ActionConfig = ActionConfig()
        private set

    var sortConfig: SortConfig
        get() = groupConfigData.sortConfig
        set(value) { groupConfigData.sortConfig = value }

    var groupConfigData: GroupConfigData = GroupConfigData()

    /** 只读；写入请走 [tiiehenry.android.app.snapshot.repository.AppDataRepository.setMembershipMode]。 */
    val membershipMode: GroupMembershipMode
        get() = GroupMembershipMode.fromStorage(groupConfigData.membershipMode)

    val isExclusive: Boolean
        get() = membershipMode == GroupMembershipMode.EXCLUSIVE

    override var readFailed: Boolean = false
        private set

    override var readFailedFiles: List<String> = emptyList()
        private set

    private var loadedPath: String? = null
    private val versions = HashMap<String, String?>()

    init {
        load()
    }

    /**
     * 从文件加载配置
     */
    fun load() {
        applyState(GroupConfigState.load(rootPath))
    }

    /** 只在某份文件的内容摘要变了时重读那一份。返回是否换过内存。 */
    fun reloadIfChanged(): Boolean {
        if (rootPath != loadedPath) {
            load()
            return true
        }
        val fresh = GroupConfigState.load(rootPath)
        if (sameVersions(fresh.versions)) return false
        if (slotChanged(ConfigFiles.SHOT_CONFIG_FILE, fresh.versions)) shotConfig = fresh.shot
        if (slotChanged(ConfigFiles.EXCLUDE_CONFIG_FILE, fresh.versions)) excludeConfig = fresh.exclude
        if (slotChanged(ConfigFiles.ACTION_CONFIG_FILE, fresh.versions)) actionConfig = fresh.action
        if (slotChanged(ConfigFiles.GROUP_CONFIG_FILE, fresh.versions)) groupConfigData = fresh.group
        readFailed = fresh.readFailed
        readFailedFiles = fresh.readFailedFiles
        versions.clear()
        versions.putAll(fresh.versions)
        loadedPath = rootPath
        return true
    }

    /** Register an existing directory without replacing its settings with defaults. */
    fun registerPath(path: String, name: String, userId: Int) {
        rootPath = path
        applyState(GroupConfigState.forRegistration(rootPath, name, userId))
        ConfigReadGate.rejectIfUnreadable(this)
        save()
    }

    private fun applyState(state: GroupConfigState) {
        shotConfig = state.shot
        excludeConfig = state.exclude
        actionConfig = state.action
        groupConfigData = state.group
        readFailed = state.readFailed
        readFailedFiles = state.readFailedFiles
        versions.clear()
        versions.putAll(state.versions)
        loadedPath = rootPath
    }

    /**
     * 保存配置到文件。路径或文件内容变了就先重读，再写出当前内存。
     * 调用前已经改在内存里的字段，只在对应文件没被别人改过时保留。
     */
    fun save() {
        saveShotOptions()
        saveGroupData()
    }

    /**
     * 只写快照项、排除规则和动作三份文件。
     * 先按需重读，再把调用时内存里的这三份写回去，不回退 group.json。
     */
    fun saveShotOptions() {
        val shot = cloneShot(shotConfig)
        val exclude = excludeConfig.copy()
        val action = cloneAction(actionConfig)
        updateShotOptions { dstShot, dstExclude, dstAction ->
            copyShotInto(dstShot, shot)
            dstExclude.setItemExcludePatternsMap(exclude.itemExcludePatternsMap)
            copyActionInto(dstAction, action)
        }
    }

    /** 只写 group.json。先按需重读；文件没变时，调用前改在内存里的分组数据会写回去。 */
    fun saveGroupData() {
        updateGroupData { }
    }

    /**
     * 先按需重读，再改 group.json。写盘成功后才换内存；失败则内存保持重读后的值。
     */
    fun updateGroupData(edit: (GroupConfigData) -> Unit) {
        reloadIfChanged()
        ConfigReadGate.rejectIfUnreadable(this)
        val previous = groupConfigData
        val working = cloneGroup(previous)
        edit(working)
        try {
            versions[ConfigFiles.GROUP_CONFIG_FILE] = writeGroupFile(working)
        } catch (error: Exception) {
            groupConfigData = previous
            versions.clear()
            throw error
        }
        groupConfigData = working
    }

    /**
     * 先按需重读，再改三份快照选项。写盘成功后才换内存；不写 group.json。
     */
    fun updateShotOptions(edit: (ShotConfig, ExcludeConfig, ActionConfig) -> Unit) {
        reloadIfChanged()
        ConfigReadGate.rejectIfUnreadable(this)
        val previousShot = shotConfig
        val previousExclude = excludeConfig
        val previousAction = actionConfig
        val shot = cloneShot(previousShot)
        val exclude = previousExclude.copy()
        val action = cloneAction(previousAction)
        try {
            edit(shot, exclude, action)
            versions.putAll(writeShotFiles(shot, exclude, action))
        } catch (error: Exception) {
            shotConfig = previousShot
            excludeConfig = previousExclude
            actionConfig = previousAction
            versions.clear()
            throw error
        }
        shotConfig = shot
        excludeConfig = exclude
        actionConfig = action
    }

    /**
     * 读失败则拒绝写入。四份文件都写成功后才换成这四份对象。
     */
    fun saveContents(
        groupData: GroupConfigData,
        shot: ShotConfig,
        exclude: ExcludeConfig,
        action: ActionConfig,
    ) {
        reloadIfChanged()
        ConfigReadGate.rejectIfUnreadable(this)
        val previousShot = shotConfig
        val previousExclude = excludeConfig
        val previousAction = actionConfig
        val previousGroup = groupConfigData
        try {
            versions.putAll(writeShotFiles(shot, exclude, action))
            versions[ConfigFiles.GROUP_CONFIG_FILE] = writeGroupFile(groupData)
        } catch (error: Exception) {
            shotConfig = previousShot
            excludeConfig = previousExclude
            actionConfig = previousAction
            groupConfigData = previousGroup
            versions.clear()
            throw error
        }
        shotConfig = shot
        excludeConfig = exclude
        actionConfig = action
        groupConfigData = groupData
    }

    /**
     * 重置配置
     */
    fun reset() {
        shotConfigFile.delete()
        excludeConfigFile.delete()
        actionConfigFile.delete()
        groupConfigFile.delete()
        load()
    }

    /**
     * 添加应用到锁定列表。写失败时内存里的锁定列表不变。
     */
    fun addToLockedList(packageName: String) {
        updateGroupData { data ->
            if (data.lockedList == null) data.lockedList = ArrayList()
            if (!data.lockedList.contains(packageName)) {
                data.lockedList.add(packageName)
            }
        }
    }

    /**
     * 从锁定列表中移除应用。写失败时内存里的锁定列表不变。
     */
    fun removeFromLockedList(packageName: String) {
        updateGroupData { data ->
            if (data.lockedList == null) data.lockedList = ArrayList()
            data.lockedList.remove(packageName)
        }
    }

    /**
     * 检查应用是否在锁定列表中
     */
    fun isLocked(packageName: String): Boolean {
        return groupConfigData.lockedList.contains(packageName)
    }

    private fun sameVersions(fresh: Map<String, String?>): Boolean {
        return trackedFiles.all { versions.containsKey(it) && versions[it] == fresh[it] }
    }

    private fun slotChanged(name: String, fresh: Map<String, String?>): Boolean {
        return !versions.containsKey(name) || versions[name] != fresh[name]
    }

    private fun writeShotFiles(
        shot: ShotConfig,
        exclude: ExcludeConfig,
        action: ActionConfig,
    ): Map<String, String> {
        val shotJson = shot.toJson()
        val excludeJson = exclude.toJson()
        val actionJson = action.toJson()
        ConfigFileStore.write(shotConfigFile, shotJson)
        ConfigFileStore.write(excludeConfigFile, excludeJson)
        ConfigFileStore.write(actionConfigFile, actionJson)
        return mapOf(
            ConfigFiles.SHOT_CONFIG_FILE to ConfigFileStore.digest(shotJson),
            ConfigFiles.EXCLUDE_CONFIG_FILE to ConfigFileStore.digest(excludeJson),
            ConfigFiles.ACTION_CONFIG_FILE to ConfigFileStore.digest(actionJson),
        )
    }

    private fun writeGroupFile(data: GroupConfigData): String {
        val json = data.toJson()
        ConfigFileStore.write(groupConfigFile, json)
        return ConfigFileStore.digest(json)
    }

    private fun cloneShot(source: ShotConfig): ShotConfig = ShotConfig.fromJson(source.toJson()) ?: ShotConfig()

    private fun cloneAction(source: ActionConfig): ActionConfig =
        ActionConfig.fromJson(source.toJson()) ?: ActionConfig()

    private fun cloneGroup(source: GroupConfigData): GroupConfigData = GroupConfigData.fromJson(source.toJson())

    private fun copyShotInto(target: ShotConfig, source: ShotConfig) {
        val cloned = cloneShot(source)
        target.enabled = cloned.enabled
        target.permission = cloned.permission
        target.items = cloned.items
        target.setVersionRetentionConfig(cloned.versionRetentionConfig)
    }

    private fun copyActionInto(target: ActionConfig, source: ActionConfig) {
        val cloned = cloneAction(source)
        target.setEnabled(cloned.isEnabled)
        target.setAutoSnapshot(cloned.isAutoSnapshot)
        target.setUninstallArchived(cloned.isUninstallArchived)
        target.setCompressAlgorithm(cloned.compressAlgorithm)
        target.setCompressLevel(cloned.compressLevel)
    }
}
