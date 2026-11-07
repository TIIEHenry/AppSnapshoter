package tiiehenry.android.app.snapshot.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.config.ActionConfig
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.config.ExcludeConfig
import tiiehenry.android.app.snapshot.config.ShotConfig

/** 验收：r05-8（有效配置解析与数据项计划构建可单测）。 */
class DataItemPlanTest {
    private fun shot(enabled: Boolean, vararg items: String, retention: Boolean = false) = ShotConfig().apply {
        this.enabled = enabled
        this.items = items.toHashSet()
        versionRetention.enabled = retention
    }

    private fun action(enabled: Boolean) = ActionConfig().apply { this.enabled = enabled }

    private fun exclude(item: String, vararg patterns: String) = ExcludeConfig().apply {
        setExcludePatternsForItem(item, patterns.toList())
    }

    @Test fun `app shot config overrides items and excludes only when enabled`() {
        val groupExclude = exclude("data", "cache/*")
        val appExclude = exclude("data", "files/big")
        val off = resolveSnapshotConfig(
            shot(false, "data", "obb"), action(false), groupExclude,
            shot(false, "user"), action(false), appExclude,
        )
        assertEquals(setOf("data", "obb"), off.items)
        assertEquals(listOf("cache/*"), off.excludePatterns["data"])

        val on = resolveSnapshotConfig(
            shot(false, "data", "obb"), action(false), groupExclude,
            shot(true, "user"), action(false), appExclude,
        )
        assertEquals(setOf("user"), on.items)
        assertEquals(listOf("files/big"), on.excludePatterns["data"])
    }

    @Test fun `action config falls back on its own switch`() {
        val groupAction = action(false)
        val appAction = action(true)
        assertSame(appAction, resolveSnapshotConfig(shot(false), groupAction, ExcludeConfig(), shot(false), appAction, ExcludeConfig()).action)
        val appOff = action(false)
        assertSame(groupAction, resolveSnapshotConfig(shot(false), groupAction, ExcludeConfig(), shot(true), appOff, ExcludeConfig()).action)
    }

    @Test fun `retention follows its own switch, not the shot switch`() {
        val group = shot(false, retention = false)
        val app = shot(false, retention = true)
        assertSame(app.versionRetention, resolveSnapshotConfig(group, action(false), ExcludeConfig(), app, action(false), ExcludeConfig()).retention)
        val appShotOnly = shot(true, retention = false)
        assertSame(group.versionRetention, resolveSnapshotConfig(group, action(false), ExcludeConfig(), appShotOnly, action(false), ExcludeConfig()).retention)
    }

    @Test fun `plan keeps the built-in order and skips missing sources and unknown names`() {
        val plan = planSnapshotItems(
            items = setOf("media", "obb", "user", "apk", "data", "bogus"),
            excludePatterns = mapOf("user" to listOf("cache")),
            sourceOf = { "/src/$it" },
            exists = { it != "/src/obb" },
        )
        assertEquals(listOf("apk", "data", "user", "media"), plan.map { it.item })
        assertEquals(PlannedSnapshotItem.Apk, plan[0])
        assertEquals(PlannedSnapshotItem.Directory("user", "/src/user", listOf("cache")), plan[2])
        assertEquals(emptyList<String>(), (plan[1] as PlannedSnapshotItem.Directory).excludes)
    }

    @Test fun `directory items exclude the APK and external items take the directory gid`() {
        assertEquals(CompressItems.all - CompressItems.COMPRESS_ITEM_APK, DataItemKinds.directoryItems.toSet())
        assertEquals(setOf("data", "obb", "media"), DataItemKinds.externalItems)
    }

    @Test fun `installed APK matches only on version code and size`() {
        assertTrue(installedApkMatches(7, 42, 7, 42))
        assertFalse(installedApkMatches(7, 42, 8, 42))
        assertFalse(installedApkMatches(7, 42, 7, 43))
        assertFalse(installedApkMatches(7, 42, null, null))
    }

    @Test fun `full restore installs when the APK differs and always restores permissions`() {
        assertEquals(RestoreSelection(needInstallApk = false, restorePermissions = true, appMissingForData = false),
            planRestoreSelection(null, installed = true, installedApkMatches = true))
        assertEquals(RestoreSelection(needInstallApk = true, restorePermissions = true, appMissingForData = false),
            planRestoreSelection(null, installed = true, installedApkMatches = false))
        assertEquals(RestoreSelection(needInstallApk = true, restorePermissions = true, appMissingForData = false),
            planRestoreSelection(null, installed = false, installedApkMatches = true))
    }

    @Test fun `advanced restore installs only a selected and different APK`() {
        val apkAndData = setOf("apk", "data")
        assertTrue(planRestoreSelection(apkAndData, installed = true, installedApkMatches = false).needInstallApk)
        assertFalse(planRestoreSelection(apkAndData, installed = true, installedApkMatches = true).needInstallApk)
        assertFalse(planRestoreSelection(setOf("data"), installed = true, installedApkMatches = false).needInstallApk)
    }

    @Test fun `advanced restore writes permissions back only with an install or internal data`() {
        assertTrue(planRestoreSelection(setOf("user"), true, true).restorePermissions)
        assertTrue(planRestoreSelection(setOf("user_de"), true, true).restorePermissions)
        assertTrue(planRestoreSelection(setOf("apk"), true, false).restorePermissions)
        assertFalse(planRestoreSelection(setOf("obb", "media", "notes"), true, true).restorePermissions)
    }

    @Test fun `advanced restore of data into a missing app without the APK is refused`() {
        assertTrue(planRestoreSelection(setOf("data"), installed = false, installedApkMatches = false).appMissingForData)
        assertFalse(planRestoreSelection(setOf("apk", "data"), installed = false, installedApkMatches = false).appMissingForData)
        assertFalse(planRestoreSelection(setOf("apk"), installed = false, installedApkMatches = false).appMissingForData)
    }
}
