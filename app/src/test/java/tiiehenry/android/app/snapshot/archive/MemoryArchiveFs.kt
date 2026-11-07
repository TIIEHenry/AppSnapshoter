package tiiehenry.android.app.snapshot.archive

import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Paths

/**
 * Files that exist only behind [IFileSystem], as in a group directory the app process cannot
 * open itself. [install] routes [MetaInfoHelper] text I/O here; call
 * [MetaInfoHelper.resetTextIo] afterwards.
 */
internal class MemoryArchiveFs : IFileSystem by BatchTestStubFileSystem {
    val files = linkedMapOf<String, String>()
    val dirs = mutableSetOf("/")
    /** Last-modified times by path; missing paths report [defaultMtime]. */
    val mtimes = mutableMapOf<String, Long>()
    var defaultMtime = 0L

    private fun norm(path: String) = Paths.get(path).normalize().toString()

    override fun getLastModifiedTime(path: String): Long = mtimes[norm(path)] ?: defaultMtime
    private fun under(path: String, root: String) = path == root || path.startsWith("$root/")

    fun install(): MemoryArchiveFs = apply {
        MetaInfoHelper.readText = { _, path -> read(path) }
        MetaInfoHelper.writeText = { _, path, text -> write(path, text) }
    }

    fun read(path: String): String = files[norm(path)] ?: throw FileNotFoundException(path)

    fun write(path: String, text: String) {
        val p = norm(path)
        val parent = Paths.get(p).parent?.toString() ?: "/"
        if (parent !in dirs || p in dirs) throw IOException(path)
        files[p] = text
    }

    override fun fileType(path: String): Int = when (norm(path)) {
        in files -> IFileType.TYPE_FILE
        in dirs -> IFileType.TYPE_DIR
        else -> IFileType.TYPE_NONE
    }

    override fun exists(path: String) = fileType(path) != IFileType.TYPE_NONE

    override fun mkdirs(path: String): Boolean {
        if (exists(path)) return false
        var p = Paths.get(norm(path))
        while (p != null) {
            if (p.toString() in files) return false
            p = p.parent
        }
        p = Paths.get(norm(path))
        while (p != null) {
            dirs += p.toString()
            p = p.parent
        }
        return true
    }

    override fun delete(path: String): Boolean {
        val p = norm(path)
        if (!exists(p)) return false
        files.keys.removeIf { under(it, p) }
        dirs.removeIf { under(it, p) }
        return true
    }

    override fun move(sourcePath: String, targetPath: String): Boolean {
        val src = norm(sourcePath)
        val dst = norm(targetPath)
        val dstParent = Paths.get(dst).parent?.toString() ?: "/"
        if (!exists(src) || exists(dst) || dstParent !in dirs) return false
        files.keys.filter { under(it, src) }.forEach { files[dst + it.removePrefix(src)] = files.remove(it)!! }
        dirs.filter { under(it, src) }.forEach { dirs.remove(it); dirs += dst + it.removePrefix(src) }
        return true
    }

    override fun listDir(path: String): MutableList<String> = listDirOrNull(path) ?: mutableListOf()

    override fun listDirOrNull(path: String): MutableList<String>? {
        val p = norm(path)
        if (p !in dirs) return null
        return (files.keys + dirs).filter { it != p && Paths.get(it).parent?.toString() == p }
            .map { Paths.get(it).fileName.toString() }.sorted().toMutableList()
    }

    override fun getParent(path: String): String = Paths.get(norm(path)).parent?.toString() ?: ""
}
