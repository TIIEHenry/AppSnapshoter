package tiiehenry.android.app.snapshot

import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData

import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.group.ArchiveRoot
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.group.SnapGroupSet
import tiiehenry.android.app.snapshot.group.busyMessageRes
import tiiehenry.android.app.snapshot.main.launch.ArchiveListItem
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.repository.DeleteOutcome
import tiiehenry.android.app.snapshot.repository.PathRegistrationResult
import tiiehenry.android.app.snapshot.repository.RootDeps
import tiiehenry.android.snapshot.app.UserInfoHide

/**
 * 进程级门面，由 [SnapshotApp] 创建并持有，界面经 [SnapshotApp.getViewModel] 取得。
 * 不继承 androidx `ViewModel`，也不放进任何 Activity 的 `ViewModelStore`：那样任一 Activity 结束都会清除这个单例。
 * 没有 `viewModelScope`；异步工作交给 [AppDataRepository] 的进程级作用域。
 */
class SnapshotViewModel {

    companion object {
        const val TAG = "SnapShotViewModel"
    }

    private val repository = AppDataRepository.getInstance()

    val groupList: MutableLiveData<List<SnapGroup>> get() = repository.groupList
    val groupSetList: MutableLiveData<List<SnapGroupSet>> get() = repository.groupSetList
    /** 存档 Tab SSOT；见 [AppDataRepository.archiveList]。 */
    val archiveList: MutableLiveData<List<ArchiveListItem>> get() = repository.archiveList
    val appsList: MutableLiveData<Map<UserInfoHide, List<AppInfo>>> get() = repository.appsList
    /** 应用 catalog 加载态；见 [AppDataRepository.isAppsLoading]。 */
    val isAppsLoading: LiveData<Boolean> get() = repository.isAppsLoading
    /** 是否已成功拉取过用户列表；见 [AppDataRepository.isAppsCatalogLoaded]。 */
    val isAppsCatalogLoaded: LiveData<Boolean> get() = repository.isAppsCatalogLoaded

    /** Event: timeline / apps 跳转存档 Tab 的分组 */
    val navigateToGroup = MutableLiveData<String?>(null)

    /** 与 [navigateToGroup] 配套：滚到组内该包名（可空） */
    @Volatile
    var pendingNavigatePackage: String? = null
        private set

    /** Event: scroll to SetHeader；不强制展开 */
    val navigateToGroupSet = MutableLiveData<String?>(null)

    /** Global mutex for batch archive/restore across archive and timeline tabs */
    val isBatchRunning = MutableLiveData(false)

    fun tryBeginBatchOperation(): Boolean {
        if (!repository.packageOpGuard.tryBeginGlobalBatch()) return false
        isBatchRunning.value = true
        return true
    }

    /** [tryBeginBatchOperation] 被拒时的提示：区分批处理在跑和单应用操作占用。 */
    @StringRes
    fun batchBusyMessageRes(): Int = repository.packageOpGuard.busyMessageRes()

    /**
     * 任意线程可调。锁在调用线程同步释放；[isBatchRunning] 在主线程按 guard 当时的状态刷新，
     * 避免晚到的 false 覆盖紧接着开始的新批处理。
     */
    fun endBatchOperation() {
        repository.packageOpGuard.endGlobalBatch()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            isBatchRunning.value = repository.packageOpGuard.isGlobalBatchRunning()
        } else {
            Handler(Looper.getMainLooper()).post {
                isBatchRunning.value = repository.packageOpGuard.isGlobalBatchRunning()
            }
        }
    }

    /** 从 groupList 解析当前 SnapGroup，避免 ViewHolder 闭包持有 stale 实例 */
    fun resolveGroup(groupId: String, fallback: SnapGroup? = null): SnapGroup? =
        groupList.value?.find { it.id == groupId } ?: fallback

    fun resolveGroupSet(setId: String, fallback: SnapGroupSet? = null): SnapGroupSet? =
        groupSetList.value?.find { it.id == setId } ?: fallback

    /** Providers 在仓库作用域里由 [RootDeps.resolve] 解析；这里在主线程调用也不会触发重连检查。 */
    private fun rootDeps() = RootDeps(
        context = SnapshotApp.getContext(),
        fileSystem = { SnapshotApp.getInstance().fileSystem },
        appManager = { SnapshotApp.getInstance().appManager },
    )

    fun loadData() {
        repository.loadData(rootDeps())
    }

    fun loadGroups() {
        repository.scheduleLoadGroups(rootDeps())
    }

    fun refreshGroup(groupId: String) {
        repository.refreshGroup(rootDeps(), groupId)
    }

    fun loadApps() {
        repository.scheduleLoadApps(rootDeps())
    }

    fun uninstallApp(
        packageName: String,
        userId: Int,
        onComplete: (tiiehenry.android.app.snapshot.group.UninstallAppResult) -> Unit,
    ) {
        repository.uninstallInstalledApp(
            deps = rootDeps(),
            packageName = packageName,
            userId = userId,
            onComplete = onComplete,
        )
    }

    fun addGroup(
        name: String,
        path: String,
        userId: Int = 0,
        onComplete: ((PathRegistrationResult) -> Unit)? = null,
    ) {
        repository.addGroup(rootDeps(), name, path, userId, onComplete)
    }

    fun addGroupSet(
        name: String,
        path: String,
        onComplete: ((PathRegistrationResult) -> Unit)? = null,
    ) {
        repository.addGroupSet(rootDeps(), name, path, onComplete)
    }

    fun refreshGroupSet(setId: String, onComplete: ((Int) -> Unit)? = null) {
        repository.refreshGroupSet(rootDeps(), setId, onComplete)
    }

    fun deleteGroupSet(
        setId: String,
        mode: AppDataRepository.DeleteGroupSetMode = AppDataRepository.DeleteGroupSetMode.SET_ONLY,
        onComplete: ((DeleteOutcome) -> Unit)? = null,
    ) {
        repository.deleteGroupSet(rootDeps(), setId, mode, onComplete)
    }

    fun setGroupSetCollapsed(setId: String, collapsed: Boolean) {
        repository.setGroupSetCollapsed(setId, collapsed)
    }

    fun collapseAllArchive() {
        repository.collapseAllArchive()
    }

    fun saveArchiveRootsOrder(roots: List<ArchiveRoot>, onComplete: (() -> Unit)? = null) {
        repository.saveArchiveRootsOrder(rootDeps(), roots, onComplete)
    }

    fun saveGroupSetOrder(setId: String, basenames: List<String>, onComplete: (() -> Unit)? = null) {
        repository.saveGroupSetOrder(rootDeps(), setId, basenames, onComplete)
    }

    fun updateGroupPath(
        groupId: String,
        newPath: String,
        newName: String? = null,
        userId: Int? = null,
        onComplete: ((PathRegistrationResult) -> Unit)? = null,
    ) {
        repository.updateGroupPath(rootDeps(), groupId, newPath, newName, userId, onComplete)
    }

    fun updateGroupSetPath(
        setId: String,
        newPath: String,
        newName: String? = null,
        accentColor: Int? = null,
        onComplete: ((PathRegistrationResult) -> Unit)? = null,
    ) {
        repository.updateGroupSetPath(rootDeps(), setId, newPath, newName, accentColor, onComplete)
    }

    fun upgradeEmptyGroupToSet(groupId: String, setName: String, onComplete: ((Int) -> Unit)? = null) {
        repository.upgradeEmptyGroupToSet(rootDeps(), groupId, setName, onComplete)
    }

    fun addAppsToGroup(
        groupId: String,
        appInfos: List<AppInfo>,
        callback: (tiiehenry.android.app.snapshot.group.AddAppsResult) -> Unit,
    ) {
        repository.addAppsToGroup(
            deps = rootDeps(),
            groupId = groupId,
            appInfos = appInfos,
            onComplete = callback,
        )
    }

    fun moveAppBetweenGroups(
        fromGroupId: String,
        toGroupId: String,
        packageName: String,
        callback: (tiiehenry.android.app.snapshot.group.MoveAppResult) -> Unit,
    ) {
        repository.moveAppBetweenGroups(rootDeps(), fromGroupId, toGroupId, packageName, callback)
    }

    fun setMembershipMode(
        groupId: String,
        mode: tiiehenry.android.app.snapshot.group.GroupMembershipMode,
        callback: (tiiehenry.android.app.snapshot.group.SetMembershipModeResult) -> Unit,
    ) {
        repository.setMembershipMode(rootDeps(), groupId, mode, callback)
    }

    fun deleteGroup(
        groupId: String,
        deleteFiles: Boolean = false,
        onComplete: ((DeleteOutcome) -> Unit)? = null,
    ) {
        repository.deleteGroup(
            deps = rootDeps(),
            groupId = groupId,
            deleteFiles = deleteFiles,
            onComplete = onComplete,
        )
    }

    /**
     * 时间线/应用 Tab 跳转。锁内展开所属集和分组并生成列表后，
     * 主线程先写 [archiveList]，再写 [navigateToGroup]。
     */
    fun requestNavigateToGroup(groupId: String, packageName: String? = null) {
        pendingNavigatePackage = packageName
        repository.expandArchiveForNavigation(groupId) { id ->
            navigateToGroup.value = id
        }
    }

    fun consumePendingNavigatePackage(): String? {
        val pkg = pendingNavigatePackage
        pendingNavigatePackage = null
        return pkg
    }
}
