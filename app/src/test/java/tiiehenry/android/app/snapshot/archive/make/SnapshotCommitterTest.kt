package tiiehenry.android.app.snapshot.archive.make

import android.os.IBinder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.restore.RestorePreflight
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.provider.filesystem.Md5CancelledException
import tiiehenry.android.snapshot.task.ITaskHandler

/** 验收：AS-28.1、AS-14.1、AS-02.3；r05-5 提交器两条调用路径共用的协议。 */
class SnapshotCommitterTest {
    private val fs = MemoryArchiveFs().install()
    private val packageDir = "/g/com.a"
    private val pending = "$packageDir/.snapshot-1.pending"
    private val finalDir = "$packageDir/20260101"
    private val staged = StagedSharedApk(
        stagingDir = "$pending/$APK_STAGING_DIR",
        apkDir = SharedApks.dir(packageDir, 7L),
        payloadName = "42-abc.tar.zst",
        descriptorName = "42-abc.json",
        versionCode = 7L,
        stem = "42-abc",
        size = 42L,
    )
    private val events = mutableListOf<String>()

    @After fun reset() = MetaInfoHelper.resetTextIo()

    private class FakeTask(private val code: Int = CompressErrorCode.OK, private val run: () -> Unit = {}) : ITaskHandler {
        override fun id() = "t"
        override fun start(): Int {
            run()
            return code
        }
        override fun cancel() {}
        override fun asBinder(): IBinder? = null
    }

    private fun dataTask(code: Int = CompressErrorCode.OK) = FakeTask(code) {
        events += "data"
        fs.write("$pending/data.tar.zst", "payload")
        MetaInfoHelper.saveDataItem(fs, MetaDataItem("zstd", "data", "data.tar.zst", 7, 7, "aa", 1, 1, 3), pending)
    }

    private fun metaTask(code: Int = CompressErrorCode.OK, publishApk: Boolean = false) = FakeTask(code) {
        events += "meta"
        if (code != CompressErrorCode.OK) return@FakeTask
        if (publishApk) publishStagedSharedApk(fs, staged)
        val pkg = MetaPackageInfo("A", "com.a", 7L, "1", 0L, 0, 0L, 42L).apply { apkDigest = "abc" }
        val meta = MetaInfo(pkg, 0, "", listOf("data.json"), emptyMap(), emptyList(), 1L, false)
        meta.permissionsState = MetaInfoHelper.SIDE_STATE_SAVED
        meta.ssaidState = MetaInfoHelper.SIDE_STATE_READ_FAILED
        MetaInfoHelper.writePendingMetaInfo(fs, meta, pending)
        MetaInfoHelper.writePermissions(fs, emptyList(), pending)
    }

    private fun tasks(
        data: ITaskHandler = dataTask(),
        meta: ITaskHandler = metaTask(),
        uninstall: ITaskHandler? = FakeTask { events += "uninstall" },
        stagedApk: StagedSharedApk? = null,
    ): SnapshotTasks {
        fs.mkdirs(pending)
        return SnapshotTasks(pending, linkedMapOf("data" to data), finalDir, stagedApk, meta, uninstall)
    }

    private fun stageApk() {
        fs.mkdirs(staged.stagingDir)
        fs.write("${staged.stagingDir}/${staged.payloadName}", "apk")
        fs.write("${staged.stagingDir}/${staged.descriptorName}", "{}")
    }

    private fun committer(
        verify: (MetaDataItem, String) -> Boolean = { item, dir -> fs.exists(RestorePreflight.childPath(dir, item.file)) },
        cancelled: () -> Boolean = { false },
        failed: () -> Boolean = { false },
    ) = SnapshotCommitter(fs, packageDir, isCancelled = cancelled, failed = failed, verifyFile = verify)

    private fun commitFailure(block: suspend () -> Unit): SnapshotCommitException = try {
        runBlocking { block() }
        fail("expected SnapshotCommitException")
        throw AssertionError()
    } catch (e: SnapshotCommitException) {
        e
    }

    @Test fun `verified payload is published and only then uninstalled`() = runBlocking {
        val outcome = committer().commit(tasks(), runUninstall = true)
        assertEquals(listOf("data", "meta", "uninstall"), events)
        assertTrue(fs.exists("$finalDir/${MetaInfoHelper.META_INFO_FILE_NAME}"))
        assertFalse(fs.exists("$finalDir/${MetaInfoHelper.PENDING_META_INFO_FILE_NAME}"))
        assertFalse(fs.exists(pending))
        assertEquals(SnapshotCommitOutcome.Published(listOf(SnapshotWarning.SSAID_READ_FAILED)), outcome)
    }

    @Test fun `instance path does not run the uninstall task`() = runBlocking {
        committer().commit(tasks(), runUninstall = false)
        assertEquals(listOf("data", "meta"), events)
    }

    @Test fun `failed validation does not rename and removes the pending directory`() {
        val e = commitFailure { committer(verify = { _, _ -> false }).commit(tasks(), runUninstall = true) }
        assertEquals(SnapshotCommitStage.VALIDATE, e.stage)
        assertFalse(fs.exists(finalDir))
        assertFalse(fs.exists(pending))
        assertFalse("uninstall" in events)
    }

    @Test fun `missing permissions file of a saved state fails validation`() {
        val meta = metaTask()
        val e = commitFailure {
            committer().commit(tasks(meta = FakeTask { meta.start(); fs.delete("$pending/${MetaInfoHelper.PERMISSIONS_FILE_NAME}") }))
        }
        assertEquals(SnapshotCommitStage.VALIDATE, e.stage)
    }

    @Test fun `failed manifest rename deletes the renamed directory`() {
        val e = commitFailure {
            committer().commit(
                tasks(meta = FakeTask { metaTask().start(); fs.write("$pending/${MetaInfoHelper.META_INFO_FILE_NAME}", "{}") }),
                runUninstall = true,
            )
        }
        assertEquals(SnapshotCommitStage.PUBLISH, e.stage)
        assertFalse(fs.exists(finalDir))
        assertFalse(fs.exists(pending))
        assertFalse("uninstall" in events)
    }

    @Test fun `failed uninstall after publication is a warning and keeps the snapshot`() = runBlocking {
        val outcome = committer().commit(
            tasks(uninstall = FakeTask(CompressErrorCode.ERR_FAILED)),
            runUninstall = true,
        ) as SnapshotCommitOutcome.Published
        assertTrue(SnapshotWarning.UNINSTALL_FAILED in outcome.warnings)
        assertTrue(fs.exists("$finalDir/${MetaInfoHelper.META_INFO_FILE_NAME}"))
    }

    @Test fun `failed payload task stops before metadata and names the task`() {
        val e = commitFailure { committer().commit(tasks(data = dataTask(CompressErrorCode.ERR_TAR_FAILED))) }
        assertEquals(SnapshotCommitStage.PAYLOAD, e.stage)
        assertEquals("data", e.taskName)
        assertEquals(CompressErrorCode.ERR_TAR_FAILED, e.taskCode)
        assertEquals(listOf("data"), events)
        assertFalse(fs.exists(pending))
    }

    @Test fun `callback failure fails the payload even when the task reports success`() {
        var failed = false
        val e = commitFailure {
            committer(failed = { failed }).commit(tasks(data = FakeTask { failed = true }))
        }
        assertEquals(SnapshotCommitStage.PAYLOAD, e.stage)
        assertFalse(fs.exists(pending))
    }

    @Test fun `cancel before the payload ends quietly and leaves nothing`() = runBlocking {
        val outcome = committer(cancelled = { true }).commit(tasks(), runUninstall = true)
        assertEquals(SnapshotCommitOutcome.Cancelled, outcome)
        assertTrue(events.isEmpty())
        assertFalse(fs.exists(pending))
    }

    /** 验收：AS-25.1。 */
    @Test fun `cancel after the manifest is written ends as not created and reclaims the new APK`() = runBlocking {
        stageApk()
        var cancelled = false
        val outcome = committer(
            cancelled = { cancelled },
            verify = { _, _ -> cancelled = true; true },
        ).commit(tasks(meta = metaTask(publishApk = true), stagedApk = staged), runUninstall = true)
        assertEquals(SnapshotCommitOutcome.Cancelled, outcome)
        assertFalse(fs.exists(finalDir))
        assertFalse(fs.exists(pending))
        assertFalse(fs.exists("${staged.apkDir}/${staged.payloadName}"))
        assertFalse(fs.exists("${staged.apkDir}/${staged.descriptorName}"))
        assertFalse("uninstall" in events)
    }

    /** 验收：AS-25.1。 */
    @Test fun `cancel right after the metadata task ends as not created`() = runBlocking {
        var cancelled = false
        val meta = metaTask()
        val outcome = committer(cancelled = { cancelled })
            .commit(tasks(meta = FakeTask { meta.start(); cancelled = true }), runUninstall = true)
        assertEquals(SnapshotCommitOutcome.Cancelled, outcome)
        assertFalse(fs.exists(finalDir))
        assertFalse(fs.exists(pending))
    }

    /** 验收：AS-25.6。 */
    @Test fun `a cancel during the payload md5 ends as not created`() = runBlocking {
        stageApk()
        var cancelled = false
        val outcome = committer(
            cancelled = { cancelled },
            verify = { _, _ -> cancelled = true; throw Md5CancelledException() },
        ).commit(tasks(meta = metaTask(publishApk = true), stagedApk = staged), runUninstall = true)
        assertEquals(SnapshotCommitOutcome.Cancelled, outcome)
        assertFalse(fs.exists(finalDir))
        assertFalse(fs.exists(pending))
        assertFalse(fs.exists("${staged.apkDir}/${staged.payloadName}"))
        assertFalse("uninstall" in events)
    }

    @Test fun `shared APK moved in by the metadata step is reclaimed when the snapshot is not published`() {
        stageApk()
        commitFailure {
            committer(verify = { _, _ -> false }).commit(tasks(meta = metaTask(publishApk = true), stagedApk = staged))
        }
        assertFalse(fs.exists("${staged.apkDir}/${staged.payloadName}"))
        assertFalse(fs.exists("${staged.apkDir}/${staged.descriptorName}"))
    }

    @Test fun `shared APK of a published snapshot stays`() = runBlocking {
        stageApk()
        committer().commit(tasks(meta = metaTask(publishApk = true), stagedApk = staged))
        assertTrue(fs.exists("${staged.apkDir}/${staged.payloadName}"))
    }

    @Test fun `destination that owns the moved directory keeps it and cleans up before the APK check`() {
        stageApk()
        val order = mutableListOf<String>()
        commitFailure {
            committer().commit(
                tasks(meta = metaTask(publishApk = true), stagedApk = staged),
                target = SnapshotPublishTarget(
                    onMoved = { order += "moved" },
                    afterManifest = { false },
                    deleteMovedOnFailure = false,
                ),
                beforeApkDiscard = {
                    order += "cleanup"
                    assertTrue(fs.exists(finalDir))
                    assertTrue(fs.exists("${staged.apkDir}/${staged.payloadName}"))
                    fs.delete(finalDir)
                },
            )
        }
        assertEquals(listOf("moved", "cleanup"), order)
        assertFalse(fs.exists("${staged.apkDir}/${staged.payloadName}"))
    }
}
