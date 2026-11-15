package tiiehenry.android.app.snapshot.group

import androidx.annotation.StringRes
import tiiehenry.android.app.snapshot.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程级占用：全局批任务 + 按 packageDir 的单应用快照/恢复/移动/删除/锁定/重命名。
 * SSOT；[tiiehenry.android.app.snapshot.SnapshotViewModel.isBatchRunning] 仅为 UI 门面。
 * 锁不可重入：已持有全局批处理或该目录的调用方传 `alreadyHeld`，不要再取。
 *
 * 读写应用数据的操作（单次恢复、快照、实例备份与恢复）另带 `appKey`（[appOpKey]）：同一应用可以
 * 同时在两个分组里，各有自己的 packageDir，只按目录互斥挡不住两边同时改写 `/data/data/{pkg}`。
 * 应用键总是和目录键在同一次 synchronized 里一起登记、一起移除。
 */
class PackageOpGuard {
    private val globalBatch = AtomicBoolean(false)
    private val packageOps = mutableSetOf<String>()
    private val appOps = mutableSetOf<String>()
    /** 带文件删除分组或分组集时占住的目录。与包级锁、全局批互斥。 */
    private val treeOps = mutableSetOf<String>()
    private val lock = Any()

    fun tryBeginGlobalBatch(): Boolean {
        synchronized(lock) {
            if (globalBatch.get()) return false
            // 允许在无 package 占用时开批；若已有单应用占用或子树删除则拒绝
            if (packageOps.isNotEmpty() || treeOps.isNotEmpty()) return false
            globalBatch.set(true)
            return true
        }
    }

    fun endGlobalBatch() {
        globalBatch.set(false)
    }

    fun tryBeginPackageOp(packageDir: String, appKey: String? = null): Boolean {
        val key = normalize(packageDir)
        synchronized(lock) {
            if (globalBatch.get() || treeBlocks(key) || !canTake(key, appKey)) return false
            take(key, appKey)
            return true
        }
    }

    /**
     * 全局批处理已经持有进程锁时，再占住某一个 packageDir（及可选的应用键）。
     * 全局批处理未开始，或目录/应用已被占用，则不占用并返回 false。
     * 释放仍走 [endPackageOp]。
     */
    fun tryBeginPackageOpWhileBatch(packageDir: String, appKey: String? = null): Boolean {
        val key = normalize(packageDir)
        synchronized(lock) {
            if (!globalBatch.get() || treeBlocks(key) || !canTake(key, appKey)) return false
            take(key, appKey)
            return true
        }
    }

    /**
     * 占住 [rootDir] 整棵目录，供带文件删除分组或分组集。
     * 全局批进行中、已有目录键落在其下（含根自己）、或已有子树与之重叠时返回 false，不残留登记。
     * 前缀按规范化路径加分隔符比较，`/a/b` 不挡住 `/a/bc`。
     */
    fun tryBeginTree(rootDir: String): Boolean {
        val root = normalize(rootDir)
        synchronized(lock) {
            if (globalBatch.get()) return false
            if (packageOps.any { covers(root, it) }) return false
            if (treeOps.any { covers(it, root) || covers(root, it) }) return false
            treeOps.add(root)
            return true
        }
    }

    fun endTree(rootDir: String) {
        val root = normalize(rootDir)
        synchronized(lock) {
            treeOps.remove(root)
        }
    }

    /** [path] 落在已登记的删除子树里（含子树根）。 */
    fun isBlockedByTree(path: String): Boolean {
        val key = normalize(path)
        synchronized(lock) {
            return treeBlocks(key)
        }
    }

    /** [appKey] 必须与取锁时传的一致。 */
    fun endPackageOp(packageDir: String, appKey: String? = null) {
        val key = normalize(packageDir)
        synchronized(lock) {
            packageOps.remove(key)
            if (appKey != null) appOps.remove(appKey)
        }
    }

    /**
     * 占住 [packageDir]（及 [appKey]）执行 [block]；全局批处理进行中或目录/应用已被占用时不执行，返回 [busy]。
     * 释放在 finally 里同步完成，不经过任何挂起点，调用方协程被取消也会释放。
     */
    suspend fun <T> withPackageOp(
        packageDir: String,
        busy: T,
        alreadyHeld: Boolean = false,
        appKey: String? = null,
        block: suspend () -> T,
    ): T {
        if (alreadyHeld) return block()
        if (!tryBeginPackageOp(packageDir, appKey)) return busy
        try {
            return block()
        } finally {
            endPackageOp(packageDir, appKey)
        }
    }

    private fun canTake(key: String, appKey: String?): Boolean =
        key !in packageOps && (appKey == null || appKey !in appOps)

    private fun take(key: String, appKey: String?) {
        packageOps.add(key)
        if (appKey != null) appOps.add(appKey)
    }

    fun isGlobalBatchRunning(): Boolean = globalBatch.get()

    fun isBusy(packageDir: String? = null): Boolean {
        synchronized(lock) {
            if (globalBatch.get()) return true
            if (packageDir == null) return packageOps.isNotEmpty()
            return normalize(packageDir) in packageOps
        }
    }

    fun isAppBusy(appKey: String): Boolean {
        synchronized(lock) {
            return globalBatch.get() || appKey in appOps
        }
    }

    private fun treeBlocks(path: String): Boolean = treeOps.any { covers(it, path) }

    /** [path] 等于 [root] 或在其下。兄弟目录（`/a/b` 与 `/a/bc`）不算。 */
    private fun covers(root: String, path: String): Boolean =
        path == root || path.startsWith(root + "/")

    private fun normalize(path: String): String =
        path.trimEnd('/').lowercase()
}

/** 应用级占用键：同一用户下的同一包名。 */
fun appOpKey(userId: Int, packageName: String): String = "$userId:$packageName"

/** 被占用的原因。界面按它选提示，不把单应用占用说成批量任务。 */
enum class BusyReason(@StringRes val messageRes: Int) {
    BATCH(R.string.batch_operation_in_progress),
    PACKAGE(R.string.package_operation_busy),
    /** 调用方挡的是任意一个目录的占用，不一定是要操作的这个应用。 */
    ANY_PACKAGE(R.string.package_operation_busy_any),
}

fun PackageOpGuard.busyReason(packageScoped: Boolean = true): BusyReason = when {
    isGlobalBatchRunning() -> BusyReason.BATCH
    packageScoped -> BusyReason.PACKAGE
    else -> BusyReason.ANY_PACKAGE
}

/** 取锁失败时给用户的提示：批处理占用与单应用占用分开说。 */
@StringRes
fun PackageOpGuard.busyMessageRes(): Int = busyReason().messageRes
