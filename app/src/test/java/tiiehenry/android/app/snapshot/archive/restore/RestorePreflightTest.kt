package tiiehenry.android.app.snapshot.archive.restore

import org.junit.Assert.*
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPermission

/** 验收：AS-01.1、AS-01.2、AS-02.4、AS-03.2、AS-06.1、AS-08.2。预检失败时抛出 ArchiveValidationException，计划阶段不改写目标数据。 */
class RestorePreflightTest {
    private fun data(name: String) = MetaDataItem("zstd", name, "$name.tar.zst", 20, 10, "digest", 0, 0, 3)
    private fun meta(vararg names: String) = MetaInfo().apply {
        dataItems = names.toList()
        extraItems = emptyMap()
        packageInfo = MetaPackageInfo().apply { versionCode = 7; size = 123 }
    }
    private fun plan(
        meta: MetaInfo,
        descriptors: Map<String, MetaDataItem>,
        selected: Set<String>? = null,
        installApk: Boolean = false,
        allowLegacyApk: Boolean = false,
        verify: (MetaDataItem, String) -> Boolean = { _, _ -> true }
    ) = RestorePreflight.prepare(meta, "/group/pkg/snapshot", "/group/pkg", selected, installApk,
        { name, dir -> descriptors["$dir/$name"] ?: error("missing") }, verify, allowLegacyApk = allowLegacyApk)

    @Test fun `missing declared descriptor blocks restore rather than producing an empty success`() {
        assertThrows(ArchiveValidationException::class.java) { plan(meta("user.json"), emptyMap()) }
    }

    @Test fun `corrupt or missing compressed file blocks restore before any destination mutation`() {
        val metadata = meta("user.json")
        val descriptors = mapOf("/group/pkg/snapshot/user.json" to data("user"))
        assertThrows(ArchiveValidationException::class.java) { plan(metadata, descriptors, verify = { _, _ -> false }) }
    }

    @Test fun `media-only restore plan excludes internal data`() {
        val plan = plan(meta("user.json", "user_de.json", "media.json"),
            listOf("user", "user_de", "media").associate { "/group/pkg/snapshot/$it.json" to data(it) },
            selected = setOf("media"))
        assertEquals(listOf("media"), plan.dataItems.map { it.name })
    }

    @Test fun `legacy apk reference resolves shared APK metadata`() {
        val apk = data("123")
        val plan = plan(meta("apk.json"), mapOf("/group/pkg/apks/7/123.json" to apk),
            selected = setOf("apk"), installApk = true)
        assertEquals("apk", plan.dataItems.single().name)
    }

    @Test fun `deduplicated legacy snapshot with no apk reference can still install shared APK`() {
        val plan = plan(meta(), mapOf("/group/pkg/apks/7/123.json" to data("123")), installApk = true)
        assertEquals("apk", plan.dataItems.single().name)
    }

    @Test fun `missing extra descriptor is not silently discarded`() {
        val metadata = meta().apply { extraItems = mapOf("documents.json" to "/storage/emulated/0/Download/custom") }
        assertThrows(ArchiveValidationException::class.java) { plan(metadata, emptyMap()) }
    }

    @Test fun `extra json name shared with a data item fails preflight`() {
        val metadata = meta("user.json").apply { extraItems = mapOf("user.json" to "/storage/emulated/0/Download/custom") }
        val descriptors = mapOf("/group/pkg/snapshot/user.json" to data("user"))
        assertThrows(ArchiveValidationException::class.java) { plan(metadata, descriptors) }
    }

    @Test fun `extra json name that is not a data item stays in the restore plan`() {
        val metadata = meta("media.json").apply { extraItems = mapOf("documents.json" to "/storage/emulated/0/Download/custom") }
        val descriptors = mapOf(
            "/group/pkg/snapshot/media.json" to data("media"),
            "/group/pkg/snapshot/documents.json" to data("documents"),
        )
        val prepared = plan(metadata, descriptors)
        assertEquals(listOf("media"), prepared.dataItems.map { it.name })
        assertEquals(listOf("documents"), prepared.extraItems.keys.map { it.name })
    }

    private val mediaAndDocuments = mapOf(
        "/group/pkg/snapshot/media.json" to data("media"),
        "/group/pkg/snapshot/documents.json" to data("documents"),
    )
    private fun withDocumentsAt(target: String) =
        meta("media.json").apply { extraItems = mapOf("documents.json" to target) }

    @Test fun `extra target outside the allowed domain fails preflight before any file is verified`() {
        listOf(
            "/data/local/tmp/as06",
            "/data/system/users/0",
            "/data/adb/modules",
            "/storage/emulated/0",
            "/storage/emulated/0/Android",
            "/storage/emulated/0/Android/data/other",
            "/storage/emulated/0/Android/obb/other",
            "/data/user/0/other/files",
            "/data/user/0/pkg",
            "/sdcard/../data/system",
            "/storage/emulated/1/Download",
        ).forEach { target ->
            var verified = false
            val e = assertThrows(target, ArchiveValidationException::class.java) {
                plan(withDocumentsAt(target), mediaAndDocuments, verify = { _, _ -> verified = true; true })
            }
            assertEquals(target, e.invalidPath)
            assertEquals("documents", e.extraItemName)
            assertFalse(target, verified)
        }
    }

    @Test fun `extra targets in shared storage and the package's own directories are restorable`() {
        listOf(
            "/sdcard/tencent/MicroMsg",
            "/data/media/0/Download/x",
            "/data/user/0/pkg/files/a",
            "/data/data/pkg/shared_prefs",
            "/data/user_de/0/pkg/databases",
            "/storage/emulated/0/Android/data/pkg/files",
        ).forEach { target ->
            val prepared = plan(withDocumentsAt(target), mediaAndDocuments)
            assertEquals(target, prepared.extraItems.values.single())
        }
    }

    @Test fun `deselected out-of-domain extra item does not block the other items`() {
        val prepared = plan(withDocumentsAt("/data/system/users/0"), mediaAndDocuments, selected = setOf("media"))
        assertEquals(listOf("media"), prepared.dataItems.map { it.name })
        assertTrue(prepared.extraItems.isEmpty())
    }

    @Test fun `extra target is judged against the restore user, not the manifest user`() {
        val metadata = withDocumentsAt("/storage/emulated/10/Download").apply { userId = 10 }
        assertThrows(ArchiveValidationException::class.java) {
            RestorePreflight.prepare(metadata, "/group/pkg/snapshot", "/group/pkg", null, false,
                { name, dir -> mediaAndDocuments["$dir/$name"] ?: error("missing") }, { _, _ -> true },
                targetUserId = 0)
        }
    }

    @Test fun `extra target that contains the archive directory fails preflight`() {
        val packageDir = "/storage/emulated/0/Android/snapshot/g/pkg"
        val archiveDir = "$packageDir/20261107_000000_000"
        listOf("/storage/emulated/0/Android/snapshot/g", packageDir, "/sdcard/Android/snapshot", archiveDir).forEach { target ->
            val metadata = withDocumentsAt(target)
            val e = assertThrows(target, ArchiveValidationException::class.java) {
                RestorePreflight.prepare(metadata, archiveDir, packageDir, null, false,
                    { name, _ -> data(name.removeSuffix(".json")) }, { _, _ -> true })
            }
            assertEquals("documents", e.extraItemName)
        }
    }

    @Test fun `missing checksum and paths outside archive are rejected`() {
        val item = data("user").apply { md5 = "" }
        assertThrows(ArchiveValidationException::class.java) {
            plan(meta("user.json"), mapOf("/group/pkg/snapshot/user.json" to item))
        }
        item.md5 = "digest"
        item.file = "../../other.tar.zst"
        assertThrows(ArchiveValidationException::class.java) {
            plan(meta("user.json"), mapOf("/group/pkg/snapshot/user.json" to item))
        }
    }
    @Test fun `selected APK is checked even when the installed version needs no reinstall`() {
        assertThrows(ArchiveValidationException::class.java) {
            plan(meta("apk.json"), emptyMap(), selected = setOf("apk"), installApk = false)
        }
    }

    @Test fun `missing manifest item list is not treated as an empty snapshot`() {
        assertThrows(ArchiveValidationException::class.java) { plan(MetaInfo(), emptyMap()) }
    }

    @Test fun `digest-keyed manifest resolves its own shared APK, not the legacy size name`() {
        val metadata = meta("apk.json").apply { packageInfo.apkDigest = "AA" }
        val legacyOnly = mapOf("/group/pkg/apks/7/123.json" to data("123"))
        assertThrows(ArchiveValidationException::class.java) {
            plan(metadata, legacyOnly, selected = setOf("apk"), installApk = true)
        }
        val prepared = plan(metadata, mapOf("/group/pkg/apks/7/123-aa.json" to data("123-aa")),
            selected = setOf("apk"), installApk = true)
        assertEquals("apk", prepared.dataItems.single().name)
    }

    /** 验收：AS-02.4。 */
    @Test fun `restore of an APK-less digest snapshot falls back to the legacy size APK of its version`() {
        val metadata = meta().apply { packageInfo.apkDigest = "AA" }
        val legacy = data("123")
        val prepared = plan(metadata, mapOf("/group/pkg/apks/7/123.json" to legacy), installApk = true, allowLegacyApk = true)
        assertSame(legacy, prepared.dataItems.single())
        assertEquals("apk", legacy.name)
        assertEquals("123.tar.zst", legacy.file)
        assertThrows(ArchiveValidationException::class.java) {
            plan(metadata, mapOf("/group/pkg/apks/7/123.json" to data("123")), installApk = true, allowLegacyApk = true,
                verify = { _, _ -> false })
        }
        assertThrows(ArchiveValidationException::class.java) {
            plan(metadata, mapOf("/group/pkg/apks/8/123.json" to data("123")), installApk = true, allowLegacyApk = true)
        }
        assertThrows(ArchiveValidationException::class.java) {
            plan(metadata, mapOf("/group/pkg/apks/7/124.json" to data("124")), installApk = true, allowLegacyApk = true)
        }
    }

    /** 验收：AS-02.4。 */
    @Test fun `digest-keyed APK wins over the legacy one when both exist`() {
        val metadata = meta().apply { packageInfo.apkDigest = "AA" }
        val keyed = data("123-aa")
        val prepared = plan(
            metadata,
            mapOf("/group/pkg/apks/7/123-aa.json" to keyed, "/group/pkg/apks/7/123.json" to data("123")),
            installApk = true, allowLegacyApk = true,
        )
        assertSame(keyed, prepared.dataItems.single())
    }

    private val permissionsPath = "/group/pkg/snapshot/permissions.json"
    private val camera = MetaPermission(true, 0, "CAMERA", 26)

    private fun permissionPlan(
        meta: MetaInfo,
        read: (String) -> List<MetaPermission>?,
        check: Boolean = true,
    ) = RestorePreflight.prepare(meta, "/group/pkg/snapshot", "/group/pkg", null, false,
        { _, _ -> error("unused") }, { _, _ -> true }, check, read)

    @Test fun `saved permissions state with a missing permissions file fails preflight`() {
        val metadata = meta().apply { permissionsState = MetaInfoHelper.SIDE_STATE_SAVED }
        val e = assertThrows(ArchiveValidationException::class.java) { permissionPlan(metadata, { null }) }
        assertEquals(permissionsPath, e.invalidPath)
    }

    @Test fun `unparsable permissions file fails preflight instead of becoming an empty list`() {
        val corrupt: (String) -> List<MetaPermission>? = { error("bad json") }
        val saved = meta().apply { permissionsState = MetaInfoHelper.SIDE_STATE_SAVED }
        assertThrows(ArchiveValidationException::class.java) { permissionPlan(saved, corrupt) }
    }

    @Test fun `legacy manifest with a corrupt permissions file restores with a warning`() {
        val prepared = permissionPlan(meta(), { error("bad json") })
        assertNull(prepared.permissions)
        assertEquals(listOf(RestoreWarning.PERMISSIONS_UNREADABLE), prepared.warnings)
    }

    @Test fun `saved permissions are handed to the restore plan`() {
        val metadata = meta().apply { permissionsState = MetaInfoHelper.SIDE_STATE_SAVED }
        val prepared = permissionPlan(metadata, { path -> listOf(camera).takeIf { path == permissionsPath } })
        assertEquals(listOf("CAMERA"), prepared.permissions!!.map { it.name })
        assertTrue(prepared.warnings.isEmpty())
    }

    @Test fun `legacy manifest without permissions file restores with a warning`() {
        val prepared = permissionPlan(meta(), { null })
        assertNull(prepared.permissions)
        assertEquals(listOf(RestoreWarning.PERMISSIONS_MISSING), prepared.warnings)
    }

    @Test fun `legacy manifest with permissions file restores them`() {
        val prepared = permissionPlan(meta(), { listOf(camera) })
        assertEquals(1, prepared.permissions!!.size)
        assertTrue(prepared.warnings.isEmpty())
    }

    @Test fun `permissions or SSAID unread at backup produce warnings without reading the file`() {
        val metadata = meta().apply {
            permissionsState = MetaInfoHelper.SIDE_STATE_READ_FAILED
            ssaidState = MetaInfoHelper.SIDE_STATE_READ_FAILED
        }
        val prepared = permissionPlan(metadata, { error("must not read") })
        assertNull(prepared.permissions)
        assertEquals(
            listOf(RestoreWarning.PERMISSIONS_NOT_BACKED_UP, RestoreWarning.SSAID_NOT_BACKED_UP),
            prepared.warnings,
        )
    }

    @Test fun `restore without permission step does not require the permissions file`() {
        val metadata = meta().apply { permissionsState = MetaInfoHelper.SIDE_STATE_SAVED }
        val prepared = permissionPlan(metadata, { error("must not read") }, check = false)
        assertNull(prepared.permissions)
        assertTrue(prepared.warnings.isEmpty())
    }

    private fun named(packageName: String?) = meta().apply { packageInfo.packageName = packageName }

    @Test fun `manifest naming the archive directory's package may restore`() {
        RestorePreflight.requirePackageMatchesDir(named("com.example"), "com.example", "/group/com.example")
    }

    @Test fun `manifest naming another package blocks restore`() {
        val e = assertThrows(ArchivePackageMismatchException::class.java) {
            RestorePreflight.requirePackageMatchesDir(named("com.evil"), "com.example", "/group/com.example")
        }
        assertEquals("com.evil", e.foundPackage)
        assertEquals("com.example", e.directoryPackage)
    }

    @Test fun `manifest without a package name blocks restore`() {
        assertThrows(ArchivePackageMismatchException::class.java) {
            RestorePreflight.requirePackageMatchesDir(named(null), "com.example", "/group/com.example")
        }
        assertThrows(ArchivePackageMismatchException::class.java) {
            RestorePreflight.requirePackageMatchesDir(MetaInfo(), "com.example", "/group/com.example")
        }
    }

    @Test fun `restore target that differs from the archive directory blocks restore`() {
        val e = assertThrows(ArchivePackageMismatchException::class.java) {
            RestorePreflight.requirePackageMatchesDir(named("com.example"), "com.evil", "/group/com.example")
        }
        assertEquals("com.evil", e.foundPackage)
    }
}
