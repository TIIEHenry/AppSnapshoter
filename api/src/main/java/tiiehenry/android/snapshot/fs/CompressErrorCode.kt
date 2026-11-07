package tiiehenry.android.snapshot.fs

/** Result of `ITaskHandler.start()` and the code passed to `ICompressCallback.onError`. */
object CompressErrorCode {
    const val OK = 0
    const val ERR_SOURCE_NOT_FOUND = -1
    const val ERR_TARGET_EXISTS = -2
    /** tar exited non-zero, could not run, or wrote too little to be an archive. */
    const val ERR_TAR_FAILED = -3
    /** The zstd stream could not be written or read. */
    const val ERR_ZSTD_FAILED = -4
    const val ERR_CANCELLED = -5
    /** File, descriptor or root service call failed. */
    const val ERR_IO = -6
    /** The root service refused the tar arguments or paths. */
    const val ERR_ARGV_REJECTED = -7
    const val ERR_ALREADY_STARTED = -8
    /** The task failed for a reason none of the codes above describe. */
    const val ERR_FAILED = -9
}
