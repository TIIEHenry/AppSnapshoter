package tiiehenry.android.snapshot.file;

import android.os.ParcelFileDescriptor;

import java.util.List;

import tiiehenry.android.snapshot.fs.TarExtractResult;

public interface IFileSystem {
    /**
     * @param path
     * @return 0:file 1:dir 2:unknown
     */
    int fileType(String path);

    List<String> listDir(String path);

    /**
     * Unlike {@link #listDir}, a path that cannot be listed (missing, not a directory, or a
     * remote I/O failure) returns null; only a readable empty directory returns an empty list.
     */
    List<String> listDirOrNull(String path);

    long calculateSize(String path);

    boolean mkdirs(String path);

    boolean delete(String path);

    boolean exists(String path);

    String getParent(String path);

    long length(String path);

    long getLastModifiedTime(String path);

    boolean setLastModifiedTime(String path, long time);

    String md5(String file);

    int getUid(String path);

    boolean setUid(String path, int uid);

    int getGid(String path);

    boolean setGid(String path, int gid);

    /**
     * Sets the owner of every entry under {@code path} without following symlinks.
     *
     * @return empty on success, otherwise the failure reason
     */
    String chownRecursive(String path, int uid, int gid);

    /** @return the SELinux label of {@code path} itself, or empty when it cannot be read */
    String getFileSecurityContext(String path);

    /**
     * Relabels {@code path} (and its tree when {@code recursive}) without following symlinks.
     *
     * @return empty on success, otherwise the failure reason
     */
    String setFileSecurityContext(String path, String context, boolean recursive);

    ParcelFileDescriptor openFile(String path, int mode);

    ParcelFileDescriptor openInputStream(String path);

    ParcelFileDescriptor openOutputStream(String path);

    String createTempFile(String prefix, String suffix);

    void createTarArchive(String sourceDir, String targetFile, List<String> excludes, List<String> excludeFiles, String stdErr, String stdOut);

    void createTarArchiveForMultiple(List<String> files, String targetFile, String stdErr, String stdOut);

    /**
     * Ends the root-side tar started with {@code stdOut} as its stdout, even while tar is not
     * writing (e.g. blocked reading a source). Called before that tar starts, the start is
     * refused instead. Never blocks on tar exiting.
     */
    void stopTar(String stdOut);

    IFileCompressor getCompressor();

    // FIFO管道操作
    boolean mkfifo(String path, int mode);

    boolean isFifo(String path);

    boolean extractTar(String tarFifo, String targetDir);

    /**
     * Extract a tar stream from an already-open descriptor; the caller retains its copy.
     * The root side refuses a target outside the extraction domain with ERR_ARGV_REJECTED.
     */
    TarExtractResult extractTarFromFd(ParcelFileDescriptor input, String targetDir);

    boolean cleanDir(String path);

    // 移动/重命名操作
    boolean move(String sourcePath, String targetPath);

    /**
     * {@link #move} for publishing extracted output: the root side refuses unless both paths,
     * as given and with their parent directories' symlinks resolved, lie in the extraction domain.
     */
    boolean moveExtracted(String sourcePath, String targetPath);

    /**
     * Delete a directory an interrupted restore left next to a data directory. The root side
     * refuses any name other than {@code .{package}.extract-{uuid}} and any path outside the
     * extraction domain; symlinks are removed, not followed.
     */
    boolean deleteExtractScratch(String path);

    // 递归复制
    boolean copyRecursively(String source, String target, boolean overwrite);
}
