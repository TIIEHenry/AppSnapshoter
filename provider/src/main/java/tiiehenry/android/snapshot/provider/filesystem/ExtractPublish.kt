package tiiehenry.android.snapshot.provider.filesystem

import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.fs.TarExtractResult
import java.io.IOException

internal data class ExtractScratch(val temp: String, val backup: String)

/** Sibling directories of [targetDir], never children of it. */
internal fun extractScratch(targetDir: String, token: String): ExtractScratch {
    val normalized = targetDir.trimEnd('/').ifEmpty { "/" }
    val slash = normalized.lastIndexOf('/')
    val parent = if (slash <= 0) "/" else normalized.substring(0, slash)
    val name = normalized.substring(slash + 1).ifEmpty { "root" }
    return ExtractScratch(
        temp = "$parent/${ExtractScratchNames.temp(name, token)}",
        backup = "$parent/${ExtractScratchNames.backup(name, token)}"
    )
}

/**
 * Names [extractScratch] gives the sibling directories of an extraction target.
 *
 * Only an exact `.{package}.extract-{uuid}` counts as a leftover of a data-directory restore and may
 * be swept. `.backup-` directories are never swept: between the two renames of
 * [publishExtractedDirectory] the backup is the only copy of the app's previous data.
 */
object ExtractScratchNames {
    private const val EXTRACT = ".extract-"
    private const val BACKUP = ".backup-"
    private val LEFTOVER = Regex(
        "\\.([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+)\\.extract-" +
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    )

    fun temp(targetName: String, token: String): String = ".$targetName$EXTRACT$token"

    fun backup(targetName: String, token: String): String = ".$targetName$BACKUP$token"

    /** The package whose extraction left [name] behind; null unless [name] is exactly `.{package}.extract-{uuid}`. */
    fun leftoverOwner(name: String): String? = LEFTOVER.matchEntire(name)?.groupValues?.get(1)
}

internal fun shouldCommitExtract(cancelled: Boolean, extracted: Boolean): Boolean =
    !cancelled && extracted

/** Turns a root extraction failure into the task's [CompressFailure] with the root's code and reason. */
internal fun requireExtracted(result: TarExtractResult) {
    if (result.isOk) return
    val code = result.code.takeIf { it < 0 } ?: CompressErrorCode.ERR_TAR_FAILED
    throw CompressFailure(code, result.message.ifEmpty { "Tar extraction failed" })
}

/**
 * [replaced] is true when the extracted tree is now at the target path.
 * [backupRemoved] is meaningful only then: false when the previous tree's backup delete did not finish.
 */
internal data class ExtractPublishResult(val replaced: Boolean, val backupRemoved: Boolean)

/**
 * Publish [temp] onto [target]. On failure the previous [target] tree is moved
 * back from [backup] and [temp] is removed. A backup that cannot be deleted does
 * not undo a replacement that already happened.
 */
internal fun publishExtractedDirectory(
    temp: String,
    target: String,
    backup: String,
    exists: (String) -> Boolean,
    move: (String, String) -> Boolean,
    delete: (String) -> Boolean
): ExtractPublishResult {
    val hadOriginal = exists(target)
    if (hadOriginal && !move(target, backup)) {
        delete(temp)
        return ExtractPublishResult(replaced = false, backupRemoved = true)
    }
    if (!move(temp, target)) {
        val restored = !hadOriginal || move(backup, target)
        delete(temp)
        if (!restored) {
            throw IOException("Failed to publish $target and restore $backup")
        }
        return ExtractPublishResult(replaced = false, backupRemoved = true)
    }
    val backupRemoved = if (!hadOriginal) {
        true
    } else {
        try {
            delete(backup)
        } catch (_: Exception) {
            false
        }
    }
    return ExtractPublishResult(replaced = true, backupRemoved = backupRemoved)
}

/** Outcome after it is known whether the target directory was replaced. */
internal data class PublishedExtract(val complete: Boolean, val targetSize: Long)

/**
 * A cancel fails the task only before the target is replaced. Afterwards the
 * task stays complete, and a failed size measurement is reported as -1.
 */
internal fun publishedExtract(
    committed: Boolean,
    cancelled: Boolean,
    measurement: Result<Long>,
): PublishedExtract = when {
    committed -> PublishedExtract(complete = true, targetSize = measurement.getOrElse { -1L })
    // Not committed: an error whether or not this attempt was cancelled.
    cancelled -> PublishedExtract(complete = false, targetSize = 0L)
    else -> PublishedExtract(complete = false, targetSize = 0L)
}

/** Calls [TaskEvents.done] only when [publishedExtract] says the task completed. */
internal fun reportPublishedExtract(
    committed: Boolean,
    cancelled: Boolean,
    measurement: Result<Long>,
    sourceSize: Long,
    events: TaskEvents,
) {
    val finish = publishedExtract(committed, cancelled, measurement)
    if (finish.complete) events.done(sourceSize, finish.targetSize, "")
}
