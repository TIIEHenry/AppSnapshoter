package tiiehenry.android.app.snapshot.archive
// 验收：AS-53.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.manage.sharedApksRemovable
import tiiehenry.android.app.snapshot.instance.InstancePaths
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType

/** 验收：AS-02.1、AS-02.2、AS-02.4。 */
class SharedApksTest {
    private fun meta(versionCode: Long, size: Long, digest: String? = null) = MetaInfo().apply {
        packageInfo = MetaPackageInfo().apply {
            this.versionCode = versionCode
            this.size = size
            apkDigest = digest
        }
    }

    private fun referenced(
        disk: Map<String, SnapshotManifest>,
        versionCode: Long = 7,
        stem: String,
        entries: () -> List<String>? = { disk.keys.toList() + SharedApks.DIR_NAME },
    ) = sharedApkReferencedOnDisk(entries, { disk.getValue(it) }, versionCode, stem)

    private fun fsWithType(type: Int): IFileSystem = object : IFileSystem by BatchTestStubFileSystem {
        override fun fileType(path: String) = type
    }

    @Test fun `legacy manifest without digest keeps the bare size name`() {
        assertEquals("123", SharedApks.stem(meta(7, 123).packageInfo))
        assertEquals("123.json", SharedApks.descriptorName(meta(7, 123).packageInfo))
    }

    @Test fun `same version and size with different content get different names`() {
        val a = SharedApks.stem(123, "AAAA")
        val b = SharedApks.stem(123, "bbbb")
        assertEquals("123-aaaa", a)
        assertNotEquals(a, b)
        assertNotEquals(SharedApks.stem(123, null), a)
    }

    @Test fun `content-keyed and legacy files never match each other's stem`() {
        assertTrue(SharedApks.belongsTo("123.tar.zst", "123"))
        assertTrue(SharedApks.belongsTo("123.json", "123"))
        assertFalse(SharedApks.belongsTo("123-aaaa.tar.zst", "123"))
        assertFalse(SharedApks.belongsTo("123.tar.zst", "123-aaaa"))
        assertFalse(SharedApks.belongsTo("1234.tar.zst", "123"))
    }

    @Test fun `content digest is unknown when any APK could not be hashed`() {
        assertNull(SharedApks.contentDigest(emptyList()))
        assertNull(SharedApks.contentDigest(listOf("abc", null)))
        assertNull(SharedApks.contentDigest(listOf("abc", "")))
    }

    @Test fun `content digest depends on every split and its order`() {
        val base = SharedApks.contentDigest(listOf("aa", "bb"))!!
        assertEquals(base, SharedApks.contentDigest(listOf("AA", "BB")))
        assertNotEquals(base, SharedApks.contentDigest(listOf("bb", "aa")))
        assertNotEquals(base, SharedApks.contentDigest(listOf("aa", "cc")))
        assertNotEquals(base, SharedApks.contentDigest(listOf("aa")))
    }

    @Test fun `stored payload is reused only when it matches its descriptor`() {
        val descriptor = MetaDataItem("zstd", "123-aa", "123-aa.tar.zst", 20, 10, "digest", 0, 0, 3)
        assertTrue(SharedApks.payloadReusable(descriptor, true, { 10 }, { "DIGEST" }))
        assertFalse(SharedApks.payloadReusable(null, true, { 10 }, { "digest" }))
        assertFalse(SharedApks.payloadReusable(descriptor, false, { 10 }, { "digest" }))
        assertFalse(SharedApks.payloadReusable(descriptor, true, { 11 }, { "digest" }))
        assertFalse(SharedApks.payloadReusable(descriptor, true, { 10 }, { "other" }))
        assertFalse(SharedApks.payloadReusable(descriptor, true, { 10 }, { null }))
        descriptor.md5 = ""
        assertFalse(SharedApks.payloadReusable(descriptor, true, { 10 }, { "" }))
    }

    @Test fun `recorded payload is reusable even when the current algorithm extension differs`() {
        val stem = "42-abc"
        val descriptor = MetaDataItem("zstd", "apk", "$stem.tar.zst", 20, 10, "digest", 0, 0, 3)
        val asked = mutableListOf<String>()
        assertEquals(
            "$stem.tar.zst",
            SharedApks.reusablePayloadName(
                descriptor,
                "/apks/7",
                stem,
                { asked += it; it == "$stem.tar.zst" },
                { 10 },
                { "digest" },
            ),
        )
        assertEquals(listOf("$stem.tar.zst"), asked)
        descriptor.md5 = "nope"
        assertNull(
            SharedApks.reusablePayloadName(
                descriptor, "/apks/7", stem, { true }, { 10 }, { "digest" },
            ),
        )
    }

    @Test fun `payload paths that escape or belong to another stem are not reusable`() {
        val stem = "42-abc"
        fun decide(file: String) = SharedApks.reusablePayloadName(
            MetaDataItem("zstd", "apk", file, 20, 10, "digest", 0, 0, 3),
            "/apks/7",
            stem,
            { error(file) },
            { error(file) },
            { error(file) },
        )
        listOf("../$stem.tar.zst", "/tmp/$stem.tar.zst", "other.tar", "foo/../$stem.tar.zst", "").forEach { file ->
            assertNull(file, decide(file))
        }
        assertNull(SharedApks.reusablePayloadName(null, "/apks/7", stem, { error("x") }, { error("x") }, { error("x") }))
    }

    @Test fun `snapshot on disk but missing from the loaded table keeps its APK`() {
        val disk = mapOf("synced-from-other-device" to SnapshotManifest.Read(meta(7, 123, "aa")))
        assertTrue(referenced(disk, stem = "123-aa"))
    }

    @Test fun `unparsable manifest keeps the APK`() {
        val disk = mapOf("broken" to SnapshotManifest.Unreadable)
        assertTrue(referenced(disk, stem = "123-aa"))
        assertTrue(referenced(disk, stem = "123"))
    }

    @Test fun `manifest reader throwing keeps the APK`() {
        val result = sharedApkReferencedOnDisk(
            entries = { listOf("snap", SharedApks.DIR_NAME) },
            manifestOf = { error("io") },
            versionCode = 7,
            stem = "123",
        )
        assertTrue(result)
    }

    @Test fun `listing failure keeps the APK`() {
        assertTrue(referenced(emptyMap(), stem = "123", entries = { error("permission denied") }))
    }

    @Test fun `manifest without package info keeps the APK`() {
        val disk = mapOf("odd" to SnapshotManifest.Read(MetaInfo()))
        assertTrue(referenced(disk, stem = "123"))
    }

    @Test fun `manifest without digest of the same version and size keeps content-keyed APKs too`() {
        val disk = mapOf("old" to SnapshotManifest.Read(meta(7, 123)))
        assertTrue(referenced(disk, stem = "123"))
        assertTrue(referenced(disk, stem = "123-aa"))
    }

    @Test fun `manifest without digest of another size or version does not keep content-keyed APKs`() {
        val disk = mapOf(
            "other-size" to SnapshotManifest.Read(meta(7, 12)),
            "other-version" to SnapshotManifest.Read(meta(8, 123)),
        )
        assertFalse(referenced(disk, stem = "123-aa"))
    }

    @Test fun `listing reported as failed keeps the APK`() {
        assertTrue(referenced(emptyMap(), stem = "123-aa", entries = { null }))
    }

    @Test fun `readable listing is trusted without the apks directory`() {
        val disk = mapOf("other-content" to SnapshotManifest.Read(meta(7, 123, "bb")))
        assertFalse(referenced(disk, stem = "123-aa", entries = { disk.keys.toList() }))
        assertFalse(referenced(emptyMap(), stem = "123-aa", entries = { emptyList() }))
    }

    @Test fun `entry reported as missing right after listing keeps the APK`() {
        val fs = fsWithType(IFileType.TYPE_NONE)
        assertEquals(SnapshotManifest.Unreadable, readSnapshotManifest(fs, "/group/pkg/snap"))
        val result = sharedApkReferencedOnDisk(
            entries = { listOf("snap", SharedApks.DIR_NAME) },
            manifestOf = { readSnapshotManifest(fs, "/group/pkg/$it") },
            versionCode = 7,
            stem = "123-aa",
        )
        assertTrue(result)
    }

    @Test fun `plain file next to snapshots is not a snapshot`() {
        assertEquals(SnapshotManifest.NotSnapshot, readSnapshotManifest(fsWithType(IFileType.TYPE_FILE), "/g/p/icon"))
    }

    @Test fun `clear-all removes apks only when the relisting shows apks and nothing else to keep out`() {
        val kept = setOf(SharedApks.DIR_NAME, InstancePaths.ROOT_DIR, "icon.png")
        assertTrue(sharedApksRemovable(listOf(SharedApks.DIR_NAME, "icon.png")) { it in kept })
        assertFalse(sharedApksRemovable(emptyList()) { it in kept })
        assertFalse(sharedApksRemovable(listOf("icon.png")) { it in kept })
        assertFalse(sharedApksRemovable(listOf(SharedApks.DIR_NAME, "synced-snap")) { it in kept })
    }

    @Test fun `other content, version or size does not keep the APK`() {
        val disk = mapOf(
            "other-content" to SnapshotManifest.Read(meta(7, 123, "bb")),
            "other-version" to SnapshotManifest.Read(meta(8, 123, "aa")),
            "other-size" to SnapshotManifest.Read(meta(7, 124, "aa")),
            "icon.png" to SnapshotManifest.NotSnapshot,
        )
        assertFalse(referenced(disk, stem = "123-aa"))
    }

    @Test fun `apks and instances directories are not snapshots`() {
        val disk = mapOf(
            SharedApks.DIR_NAME to SnapshotManifest.Unreadable,
            InstancePaths.ROOT_DIR to SnapshotManifest.Unreadable,
        )
        assertFalse(referenced(disk, stem = "123"))
    }

    /** 验收：AS-02.4。 */
    @Test fun `only an APK that is not the manifest's own digest stem is verified before install`() {
        val digested = meta(7, 123, "AB").packageInfo
        assertEquals("ab", SharedApks.digestToVerifyBeforeInstall(digested, "123.tar.zst"))
        assertNull(SharedApks.digestToVerifyBeforeInstall(digested, "123-ab.tar.zst"))
        assertNull(SharedApks.digestToVerifyBeforeInstall(meta(7, 123).packageInfo, "123.tar.zst"))
        assertEquals("123.json", SharedApks.legacyDescriptorName(digested))
    }

    /** 验收：AS-02.4。 */
    @Test fun `extracted APKs are hashed in the installed order, and any unreadable file fails the check`() {
        val md5s = mapOf(
            "/t/x/base.apk" to "b0",
            "/t/x/split_config.abc.apk" to "s1",
            "/t/x/split_config.apk" to "s0",
        )
        val installed = SharedApks.contentDigest(listOf("b0", "s0", "s1"))
        assertEquals(installed, SharedApks.extractedDigest(md5s.keys.toList()) { md5s[it] })
        assertNull(SharedApks.extractedDigest(md5s.keys.toList()) { if (it.endsWith("base.apk")) "" else md5s[it] })
        assertNull(SharedApks.extractedDigest(md5s.keys.toList()) { error("io") })
        assertNotEquals(installed, SharedApks.extractedDigest(md5s.keys.toList()) { md5s[it]!!.reversed() })
    }
}
