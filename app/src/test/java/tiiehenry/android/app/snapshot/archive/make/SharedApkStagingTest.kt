package tiiehenry.android.app.snapshot.archive.make

import com.alibaba.fastjson2.JSON
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.instance.InstanceNames
import tiiehenry.android.app.snapshot.instance.InstancePaths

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
}
