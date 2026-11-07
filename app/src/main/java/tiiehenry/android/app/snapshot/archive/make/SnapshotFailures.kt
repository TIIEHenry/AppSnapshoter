package tiiehenry.android.app.snapshot.archive.make

/** Why [ArchiveMaker.makeSnapshot] did not produce tasks; [message] is shown to the user. */
enum class SnapshotPrepareReason {
    /** The app is owned by another exclusive group; no package directory was created. */
    EXCLUSIVE_CONFLICT,
    EXTRA_ITEM_NAME,
    EXTRA_ITEM_PATH,
    APP_INFO_UNAVAILABLE,
    OTHER,
}

class SnapshotPrepareException(
    val reason: SnapshotPrepareReason,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** The caller cancelled while the snapshot was being prepared; nothing was left on disk. */
class SnapshotCancelledException : Exception("snapshot cancelled")

enum class SnapshotCommitStage {
    /** A payload task failed or a compress callback reported an error. */
    PAYLOAD,
    METADATA,
    VALIDATE,
    PUBLISH,
    /** Cancelled after the payload was complete, before publication. */
    CANCELLED,
}

/**
 * A snapshot that was not published. The pending directory and any shared APK it moved into
 * `apks/` are already cleaned up. [taskName] and [taskCode] (a `CompressErrorCode`) are set for a
 * failed payload task.
 */
class SnapshotCommitException(
    val stage: SnapshotCommitStage,
    val taskName: String? = null,
    val taskCode: Int? = null,
    cause: Throwable? = null,
) : Exception(cause?.message ?: taskName ?: stage.name, cause)
