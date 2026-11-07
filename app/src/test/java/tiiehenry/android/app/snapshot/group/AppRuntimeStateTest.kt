package tiiehenry.android.app.snapshot.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem
import tiiehenry.android.app.snapshot.main.launch.group.item.PackageStatus
import tiiehenry.android.app.snapshot.utils.AppStatusHelper
import tiiehenry.android.app.snapshot.utils.InstallState
import tiiehenry.android.snapshot.app.IAppManager

/** 验收：AS-34.1、AS-34.4。界面读的运行状态是后台解析好的快照，读取不经 Root 服务。 */
class AppRuntimeStateTest {
    private val group = SnapGroup("g").detach("/g")

    private class CountingAppManager(
        private val installed: () -> Boolean,
        private val running: Boolean = false,
    ) : IAppManager by BatchTestStubAppManager {
        var calls = 0
        override fun isInstalled(packageName: String, userId: Int): Boolean {
            calls++
            return installed()
        }
        override fun isPackageRunning(packageName: String, userId: Int): Boolean {
            calls++
            return running
        }
        override fun loadLabel(packageName: String, userId: Int): String {
            calls++
            return "System A"
        }
        override fun getPackageInfo(packageName: String, flags: Int, userId: Int): android.content.pm.PackageInfo? {
            calls++
            return null
        }
    }

    private fun app(manager: IAppManager, archiveVersion: Long = 5L) =
        ArchivedApp(group, "/g/com.a", "/g/com.a.png").apply {
            appInfo = AppInfo(BatchTestStubFileSystem, manager, "com.a").apply { archiveLabel = "Archived A" }
            val meta = testMeta("com.a").apply { packageInfo.versionCode = archiveVersion }
            replaceArchives(mapOf("s" to ArchiveItem(meta, appInfo, "s", "/g/com.a/s", emptyList())))
        }

    @Test fun `an app not resolved yet shows as unknown, never as not installed`() {
        val item = app(CountingAppManager({ true }))
        assertEquals(AppRuntimeState.UNRESOLVED, item.runtime)
        assertEquals(PackageStatus.UNKNOWN, AppStatusHelper.packageStatusOf(item))
    }

    @Test fun `reading the published state, status and label makes no Root call`() {
        val manager = CountingAppManager({ error("must not be called") })
        val item = app(manager)
        item.replaceRuntime(AppRuntimeState(InstallState.INSTALLED, installedVersionCode = 4L, running = true))
        assertEquals(PackageStatus.CAN_UPDATE, AppStatusHelper.packageStatusOf(item))
        assertTrue(item.runtime.running)
        assertEquals("Archived A", item.appInfo.label)
        item.replaceRuntime(AppRuntimeState(InstallState.INSTALLED, installedVersionCode = 5L))
        assertEquals(PackageStatus.INSTALLED, AppStatusHelper.packageStatusOf(item))
        item.replaceRuntime(AppRuntimeState(InstallState.NOT_INSTALLED))
        assertEquals(PackageStatus.NOT_INSTALLED, AppStatusHelper.packageStatusOf(item))
        assertEquals(0, manager.calls)
    }

    @Test fun `a failed query publishes unknown and keeps the archive label until a later refresh`() {
        var reachable = false
        val manager = CountingAppManager({ if (reachable) true else throw IllegalStateException("reconnecting") }, running = true)
        val item = app(manager)
        assertEquals(InstallState.UNKNOWN, item.refreshRuntime().installState)
        assertFalse(item.runtime.running)
        assertEquals(PackageStatus.UNKNOWN, AppStatusHelper.packageStatusOf(item))
        assertEquals("Archived A", item.appInfo.label)

        reachable = true
        val resolved = item.refreshRuntime()
        assertEquals(InstallState.INSTALLED, resolved.installState)
        assertTrue(resolved.running)
        assertEquals("System A", item.appInfo.label)
    }

    @Test fun `a confirmed absent app is not asked whether it runs`() {
        val manager = CountingAppManager({ false }, running = true)
        val item = app(manager)
        assertEquals(AppRuntimeState(InstallState.NOT_INSTALLED), item.refreshRuntime())
        assertEquals(1, manager.calls)
        assertEquals("Archived A", item.appInfo.label)
    }
}
