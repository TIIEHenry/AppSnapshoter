package tiiehenry.android.snapshot.file;

interface ICompressCallback {
    void onStart();
    void onProgress(long bytesWritten, long bytesPerS);
    void onDone(long originSize, long targetSize, String md5);
    // code is a negative CompressErrorCode, the same value ITaskHandler.start() returns.
    void onError(int code, String msg);
}
