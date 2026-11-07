package tiiehenry.android.snapshot.task;

// In-process only; see docs/decisions/in-process-compressor-aidl-types.md.
interface ITaskHandler {
    String id();
    // Blocks until the task has ended and returns CompressErrorCode.OK or a negative code.
    // When it returns, exactly one terminal callback (onDone, or onError with the same code)
    // has been delivered and no onProgress follows. If onDone throws, the task fails and
    // onError follows. A second call returns ERR_ALREADY_STARTED without any callback.
    int start();
    // Thread-safe, may be called before or during start(). A running start() returns
    // ERR_CANCELLED unless its result was already published; cancellation wins over any
    // other failure code.
    void cancel();
}
