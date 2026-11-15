package tiiehenry.android.app.snapshot.main.apps

import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tiiehenry.android.app.snapshot.SnapshotViewModel

/**
 * 页面可见期间，目录还没加载成功就按 [AppsCatalogUi.nextCatalogEnsure] 退避请求。
 * 次数和协程在这一处，应用页和忽略页共用，协程挂在调用方传入的视图生命周期作用域上。
 */
class AppsCatalogEnsureLoop(
    private val scope: LifecycleCoroutineScope,
    private val snapshotViewModel: SnapshotViewModel,
) {
    private var ensureJob: Job? = null
    private var ensureAttempts = 0

    fun clearAttempts() {
        ensureAttempts = 0
    }

    fun start(resetAttempts: Boolean) {
        if (resetAttempts) {
            ensureAttempts = 0
        }
        if (ensureJob?.isActive == true && !resetAttempts) return
        ensureJob?.cancel()
        ensureJob = scope.launch {
            while (isActive) {
                val (step, nextAttempts) = AppsCatalogUi.nextCatalogEnsure(
                    catalogLoaded = snapshotViewModel.isAppsCatalogLoaded.value == true,
                    isAppsLoading = snapshotViewModel.isAppsLoading.value == true,
                    attemptsUsed = ensureAttempts,
                )
                ensureAttempts = nextAttempts
                when (step) {
                    AppsCatalogUi.CatalogEnsureStep.REQUEST -> {
                        snapshotViewModel.loadApps()
                        delay(AppsCatalogUi.retryDelayMs(ensureAttempts))
                    }
                    AppsCatalogUi.CatalogEnsureStep.WAIT -> {
                        delay(AppsCatalogUi.retryDelayMs(ensureAttempts))
                    }
                    AppsCatalogUi.CatalogEnsureStep.STOP -> return@launch
                }
            }
        }
    }
}
