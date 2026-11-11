package tiiehenry.android.app.snapshot.archive.make

import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.restore.PreflightCancelledException
import tiiehenry.android.app.snapshot.archive.restore.RestorePreflight
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.task.ITaskHandler
import java.io.IOException
import java.nio.file.Paths

internal sealed interface SnapshotCommitOutcome {
    data class Published(val warnings: List<SnapshotWarning>) : SnapshotCommitOutcome

    /** Cancelled at any step before publication; nothing was published or left behind. */
    data object Cancelled : SnapshotCommitOutcome
}

/**
 * Where a verified snapshot is published: [SnapshotTasks.dir] is renamed to
 * [SnapshotTasks.finalDir], then its pending manifest to `meta-info.json`.
 *
 * @property prepare makes the parent of `finalDir` exist; false fails the publication.
 * @property onMoved runs right after the directory rename.
 * @property afterManifest runs after the manifest rename; false fails the publication.
 * @property deleteMovedOnFailure delete `finalDir` when a step after the directory rename
 *   fails. False when [afterManifest]'s owner discards it, as the instance catalog does.
 */
internal class SnapshotPublishTarget(
    val prepare: () -> Boolean = { true },
    val onMoved: () -> Unit = {},
    val afterManifest: () -> Boolean = { true },
    val deleteMovedOnFailure: Boolean = true,
)

/**
 * The one commit protocol for every snapshot destination (AS-14, AS-02.3): run the payload
 * tasks, write the manifest, verify the payload against it, publish, and only then run the
 * uninstall task. A snapshot that is not published leaves neither its pending directory nor a
 * shared APK it moved into `apks/` that nothing on disk references.
 *
 * @param isCancelled checked before each payload task, before every commit step until
 *   publication, and between and inside the payload md5 checks of the validation; never after
 *   publication. True at any of these points, or a payload task that returns `ERR_CANCELLED`
 *   while it is true, ends the commit as [SnapshotCommitOutcome.Cancelled].
 * @param failed set by compress callbacks that report a failure the caller shows itself.
 * @param startTask runs one payload task, blocks until it ends and returns its code.
 * @param beforeTask progress hook, called with a 1-based index.
 */
internal class SnapshotCommitter(
    private val fs: IFileSystem,
    private val packageDir: String,
    private val isCancelled: () -> Boolean = { false },
    private val failed: () -> Boolean = { false },
    private val startTask: (ITaskHandler) -> Int = { it.start() },
    private val beforeTask: suspend (index: Int, total: Int, name: String) -> Unit = { _, _, _ -> },
    private val verifyFile: (MetaDataItem, String) -> Boolean = RestorePreflight.verifyOnDisk(fs, isCancelled),
) {
    /**
     * @param afterMetadata writes destination files into the pending directory after the
     *   manifest, such as an instance's `instance.json`.
     * @param runUninstall run [SnapshotTasks.uninstall] after publication.
     * @param beforeApkDiscard on failure, after the pending directory is removed and before the
     *   shared APK is reclaimed. Its own failure is ignored.
     * @throws SnapshotCommitException when the snapshot was not published.
     */
    suspend fun commit(
        tasks: SnapshotTasks,
        target: SnapshotPublishTarget = SnapshotPublishTarget(),
        afterMetadata: () -> Unit = {},
        runUninstall: Boolean = false,
        beforeApkDiscard: () -> Unit = {},
    ): SnapshotCommitOutcome {
        var moved = false
        var published = false
        try {
            val total = tasks.tasks.size
            for ((index, entry) in tasks.tasks.entries.withIndex()) {
                if (failed()) throw SnapshotCommitException(SnapshotCommitStage.PAYLOAD)
                if (isCancelled()) return SnapshotCommitOutcome.Cancelled
                beforeTask(index + 1, total, entry.key)
                if (failed()) throw SnapshotCommitException(SnapshotCommitStage.PAYLOAD)
                val code = startTask(entry.value)
                if (code == CompressErrorCode.ERR_CANCELLED && isCancelled()) return SnapshotCommitOutcome.Cancelled
                if (failed() || code != CompressErrorCode.OK) {
                    throw SnapshotCommitException(SnapshotCommitStage.PAYLOAD, entry.key, code)
                }
            }
            if (failed()) throw SnapshotCommitException(SnapshotCommitStage.PAYLOAD)
            if (isCancelled()) return SnapshotCommitOutcome.Cancelled

            var warnings = emptyList<SnapshotWarning>()
            try {
                commitSnapshot(
                    writeMetadata = {
                        checkCancelled()
                        stage(SnapshotCommitStage.METADATA) {
                            val code = tasks.meta.start()
                            if (failed() || code != CompressErrorCode.OK) {
                                throw IOException("metadata task failed (code=$code)")
                            }
                            afterMetadata()
                        }
                    },
                    validate = {
                        checkCancelled()
                        warnings = try {
                            stage(SnapshotCommitStage.VALIDATE) { validate(tasks) }
                        } catch (e: SnapshotCommitException) {
                            if (e.cause is PreflightCancelledException) throw CancelledBeforePublish()
                            throw e
                        }
                    },
                    publish = {
                        checkCancelled()
                        stage(SnapshotCommitStage.PUBLISH) {
                            if (!target.prepare() || !fs.move(tasks.dir, tasks.finalDir)) {
                                throw IOException(tasks.finalDir)
                            }
                            moved = true
                            target.onMoved()
                            val pending = Paths.get(tasks.finalDir, MetaInfoHelper.PENDING_META_INFO_FILE_NAME).toString()
                            val manifest = Paths.get(tasks.finalDir, MetaInfoHelper.META_INFO_FILE_NAME).toString()
                            if (!fs.move(pending, manifest)) throw IOException(manifest)
                            if (!target.afterManifest()) throw IOException(tasks.finalDir)
                        }
                        published = true
                    },
                    afterCommit = {
                        if (runUninstall) {
                            warnings = warnings + afterSnapshotPublished(
                                tasks.uninstall?.let { task ->
                                    { task.start() == CompressErrorCode.OK }
                                }
                            )
                        }
                    },
                )
            } catch (_: CancelledBeforePublish) {
                return SnapshotCommitOutcome.Cancelled
            }
            return SnapshotCommitOutcome.Published(warnings)
        } finally {
            if (!published) {
                if (!moved) {
                    runCatching { fs.delete(tasks.dir) }
                } else if (target.deleteMovedOnFailure) {
                    runCatching { fs.delete(tasks.finalDir) }
                }
                runCatching(beforeApkDiscard)
                ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, tasks.stagedApk)
            }
        }
    }

    private fun validate(tasks: SnapshotTasks): List<SnapshotWarning> {
        val pending = Paths.get(tasks.dir, MetaInfoHelper.PENDING_META_INFO_FILE_NAME).toString()
        val meta = MetaInfoHelper.read(fs, pending) ?: throw IOException(pending)
        RestorePreflight.prepare(
            meta, tasks.dir, packageDir, null,
            meta.dataItems.orEmpty().contains("${CompressItems.COMPRESS_ITEM_APK}${MetaInfoHelper.DATA_ITEM_FILE_EXTENSION}"),
            readItem = { name, dir -> MetaInfoHelper.readDataItem(fs, name, dir) },
            verifyFile = verifyFile,
            checkPermissions = true,
            readPermissions = { path -> MetaInfoHelper.readPermissions(fs, path) },
            isCancelled = isCancelled,
        )
        return snapshotWarnings(meta)
    }

    private fun checkCancelled() {
        if (isCancelled()) throw CancelledBeforePublish()
    }

    private class CancelledBeforePublish : Exception()

    private inline fun <T> stage(stage: SnapshotCommitStage, block: () -> T): T = try {
        block()
    } catch (e: SnapshotCommitException) {
        throw e
    } catch (e: Exception) {
        throw SnapshotCommitException(stage, cause = e)
    }
}
