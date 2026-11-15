package tiiehenry.android.app.snapshot.archive.make
// 验收：AS-53.1。

import com.alibaba.fastjson2.JSON
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.instance.InstanceNames
import tiiehenry.android.app.snapshot.instance.InstancePaths
import tiiehenry.android.snapshot.fs.IFileType

/** 验收：r03-6、AS-02.3。 */
class SharedApkStagingTest {
    private val fs = MemoryArchiveFs().install()
    private val packageDir = "/g/com.a"
    private val pending = "$packageDir/.snapshot-1.pending"
    private val staged = StagedSharedApk(
        stagingDir = "$pending/$APK_STAGING_DIR",
        apkDir = SharedApks.dir(packageDir, 7L),
        payloadName = "42-abc.tar.zst",
        descriptorName = "42-abc.json",
        versionCode = 7L,
        stem = "42-abc",
        size = 42L,
    )

    @After fun reset() = MetaInfoHelper.resetTextIo()

    private fun stage() {
        fs.mkdirs(staged.stagingDir)
        fs.write("${staged.stagingDir}/${staged.payloadName}", "payload")
        fs.write("${staged.stagingDir}/${staged.descriptorName}", "{}")
        fs.write("$pending/user.tar.zst", "user")
    }

    private fun publishedSnapshot(name: String, stemDigest: String?) {
        val pkg = MetaPackageInfo("A", "com.a", 7L, "1", 0L, 0, 0L, 42L).apply { apkDigest = stemDigest }
        fs.mkdirs("$packageDir/$name")
        fs.write("$packageDir/$name/${MetaInfoHelper.META_INFO_FILE_NAME}", JSON.toJSONString(MetaInfo().apply { packageInfo = pkg }))
    }

    @Test fun `a later task failure leaves nothing in the shared APK directory`() {
        stage()
        fs.delete(pending)
        ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, staged)
        assertFalse(fs.exists("$packageDir/${SharedApks.DIR_NAME}"))
    }

    @Test fun `metadata step publishes payload and descriptor and removes the staging directory`() {
        stage()
        fs.mkdirs(staged.apkDir)
        fs.write("${staged.apkDir}/${staged.descriptorName}", "stale")
        publishStagedSharedApk(fs, staged)
        assertEquals("payload", fs.read("${staged.apkDir}/${staged.payloadName}"))
        assertEquals("{}", fs.read("${staged.apkDir}/${staged.descriptorName}"))
        assertFalse(fs.exists(staged.stagingDir))
        assertTrue(fs.exists("$pending/user.tar.zst"))
    }

    @Test fun `failure after the APK was published removes it when nothing references it`() {
        stage()
        publishStagedSharedApk(fs, staged)
        fs.delete(pending)
        ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, staged)
        assertFalse(fs.exists("${staged.apkDir}/${staged.payloadName}"))
        assertFalse(fs.exists("${staged.apkDir}/${staged.descriptorName}"))
    }

    @Test fun `failure after the APK was published keeps it when a published snapshot uses it`() {
        publishedSnapshot("20260101", "abc")
        stage()
        publishStagedSharedApk(fs, staged)
        fs.delete(pending)
        ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, staged)
        assertTrue(fs.exists("${staged.apkDir}/${staged.payloadName}"))
        assertTrue(fs.exists("${staged.apkDir}/${staged.descriptorName}"))
    }

    @Test fun `failed instance backup keeps the APK while its committing slot remains and reclaims it after`() {
        val id = InstanceNames.newId()
        val committing = "$packageDir/${InstancePaths.ROOT_DIR}/$id${InstancePaths.COMMITTING_SUFFIX}"
        stage()
        publishStagedSharedApk(fs, staged)
        fs.mkdirs(committing)
        fs.write("$committing/${MetaInfoHelper.PENDING_META_INFO_FILE_NAME}", "{}")
        fs.delete(pending)
        ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, staged)
        assertTrue(fs.exists("${staged.apkDir}/${staged.payloadName}"))

        fs.delete(committing)
        ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, staged)
        assertFalse(fs.exists("${staged.apkDir}/${staged.payloadName}"))
    }

    @Test fun `snapshot without a new APK discards nothing`() {
        publishedSnapshot("20260101", "abc")
        fs.mkdirs(staged.apkDir)
        fs.write("${staged.apkDir}/${staged.payloadName}", "payload")
        ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, null)
        assertTrue(fs.exists("${staged.apkDir}/${staged.payloadName}"))
    }

    @Test fun `a valid payload of another algorithm is reused and does not stage a new apk`() {
        val stem = "42-abc"
        val apkDir = SharedApks.dir(packageDir, 7L)
        val bytes = "payload-bytes"
        fs.mkdirs(apkDir)
        fs.write("$apkDir/$stem.tar.zst", bytes)
        val descriptor = MetaDataItem("zstd", "apk", "$stem.tar.zst", 20, bytes.length.toLong(), "digest", 0, 0, 3)
        fs.write("$apkDir/$stem.json", JSON.toJSONString(descriptor))
        val saved = MetaInfoHelper.readDataItem(fs, "$stem.json", apkDir)
        val reused = SharedApks.reusablePayloadName(
            saved,
            apkDir,
            stem,
            { fs.fileType("$apkDir/$it") == IFileType.TYPE_FILE },
            { if (it == "$stem.tar.zst") bytes.length.toLong() else -1L },
            { if (it == "$stem.tar.zst") "digest" else null },
        )
        assertEquals("$stem.tar.zst", reused)
        assertFalse(fs.exists("$apkDir/$stem.tar"))
    }

    @Test fun `publishing a new payload removes other payloads of the same stem`() {
        val replacement = staged.copy(payloadName = "42-abc.tar")
        fs.mkdirs(replacement.apkDir)
        fs.write("${replacement.apkDir}/42-abc.tar.zst", "stale")
        fs.mkdirs(replacement.stagingDir)
        fs.write("${replacement.stagingDir}/42-abc.tar", "fresh")
        val descriptor = MetaDataItem("tar", "apk", "42-abc.tar", 5, 5, "abc", 0, 0, 3)
        fs.write("${replacement.stagingDir}/42-abc.json", JSON.toJSONString(descriptor))
        publishStagedSharedApk(fs, replacement)
        assertEquals(listOf("42-abc.json", "42-abc.tar"), fs.listDirOrNull(replacement.apkDir))
        assertEquals("fresh", fs.read("${replacement.apkDir}/42-abc.tar"))
        assertFalse(fs.exists("${replacement.apkDir}/42-abc.tar.zst"))
        assertFalse(fs.exists(replacement.stagingDir))
    }
}
