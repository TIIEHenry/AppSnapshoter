package tiiehenry.android.snapshot.provider.service.handler

import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.fs.TarExtractResult
import tiiehenry.android.snapshot.provider.filesystem.STDERR_IN_MESSAGE

/**
 * Maps a `TarJNI` extraction result. -1 is the JNI path's "did not start, was killed by a
 * signal, or its output could not be published"; any other non-zero value is tar's exit code.
 */
internal fun tarExtractResult(exitCode: Int, stderr: String): TarExtractResult {
    if (exitCode == 0) return TarExtractResult.OK
    val reason = if (exitCode == -1) "tar could not run or was killed" else "tar exited with code $exitCode"
    val detail = stderr.trim().take(STDERR_IN_MESSAGE)
    return TarExtractResult(CompressErrorCode.ERR_TAR_FAILED, if (detail.isEmpty()) reason else "$reason: $detail")
}

internal fun extractRejected(reason: String?): TarExtractResult =
    TarExtractResult(CompressErrorCode.ERR_ARGV_REJECTED, "Root service rejected the extraction: $reason")
