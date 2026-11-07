package tiiehenry.android.snapshot.provider.service.handler

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/** 验收：AS-13.2。 */
class TarIoPathsTest {

    private val sandbox = Files.createTempDirectory("tar-io").toFile()
    private val cache = File(sandbox, "cache").apply { mkdirs() }
    private val outside = File(sandbox, "outside").apply { mkdirs() }
    private val paths = TarIoPaths(cache, ::kindOf)

    @After fun cleanUp() {
        sandbox.deleteRecursively()
    }

    private fun kindOf(path: String): TarIoKind {
        val file = File(path).toPath()
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return TarIoKind.MISSING
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        return when {
            attributes.isRegularFile -> TarIoKind.REGULAR
            attributes.isOther -> TarIoKind.FIFO
            else -> TarIoKind.OTHER
        }
    }

    private fun mkfifo(file: File): File {
        assertEquals(0, ProcessBuilder("mkfifo", file.path).start().waitFor())
        return file
    }

    private fun rejectOutput(path: String) {
        assertThrows(path, IllegalArgumentException::class.java) { paths.requireOutput(path) }
    }

    private fun rejectInput(path: String) {
        assertThrows(path, IllegalArgumentException::class.java) { paths.requireInput(path) }
    }

    @Test fun `a fifo in the cache directory is accepted both ways`() {
        val fifo = mkfifo(File(cache, "fifo-1.tmp")).path
        assertEquals(fifo, paths.requireOutput(fifo))
        assertEquals(fifo, paths.requireInput(fifo))
    }

    @Test fun `a fifo in a cache subdirectory is accepted`() {
        val fifo = mkfifo(File(File(cache, "sub").apply { mkdirs() }, "fifo")).path
        paths.requireOutput(fifo)
    }

    @Test fun `a missing output is accepted but a missing input is not`() {
        val missing = File(cache, "tar-stderr.log").path
        paths.requireOutput(missing)
        rejectInput(missing)
    }

    @Test fun `an existing regular file may be read but not truncated`() {
        val file = File(cache, "list.txt").apply { writeText("x") }.path
        paths.requireInput(file)
        rejectOutput(file)
    }

    @Test fun `directories are rejected`() {
        val dir = File(cache, "dir").apply { mkdirs() }.path
        rejectOutput(dir)
        rejectInput(dir)
    }

    @Test fun `a symlink at the path is rejected even when it points inside`() {
        val fifo = mkfifo(File(cache, "fifo"))
        val link = File(cache, "link-in")
        Files.createSymbolicLink(link.toPath(), fifo.toPath())
        rejectOutput(link.path)
        rejectInput(link.path)
    }

    @Test fun `a symlink to a file outside is rejected`() {
        val target = File(outside, "secret").apply { writeText("s") }
        val link = File(cache, "link-out")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        rejectOutput(link.path)
        rejectInput(link.path)
    }

    @Test fun `a symlinked parent that leaves the cache is rejected`() {
        mkfifo(File(outside, "fifo"))
        val dirLink = File(cache, "dirlink")
        Files.createSymbolicLink(dirLink.toPath(), outside.toPath())
        rejectOutput(File(dirLink, "fifo").path)
        rejectInput(File(dirLink, "fifo").path)
        rejectOutput(File(dirLink, "new.log").path)
    }

    @Test fun `dot-dot segments that leave the cache are rejected`() {
        mkfifo(File(outside, "fifo"))
        rejectOutput("${cache.path}/../outside/fifo")
        rejectInput("${cache.path}/../outside/fifo")
        rejectOutput("${cache.path}/../outside/new.log")
    }

    @Test fun `paths outside the cache are rejected`() {
        listOf("/etc/passwd", "/data/local/tmp/x", "/data/system/packages.xml", "/").forEach {
            rejectOutput(it)
            rejectInput(it)
        }
    }

    @Test fun `a sibling sharing the cache prefix is rejected`() {
        val sibling = File(sandbox, "cache-evil").apply { mkdirs() }
        rejectOutput(File(sibling, "x.log").path)
    }

    @Test fun `the cache directory itself and relative paths are rejected`() {
        rejectOutput(cache.path)
        rejectOutput("${cache.path}/")
        rejectOutput("fifo-1.tmp")
        rejectOutput("")
        rejectOutput("${cache.path}/a\u0000b")
    }
}
